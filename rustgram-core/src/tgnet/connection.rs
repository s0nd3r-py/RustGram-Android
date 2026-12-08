//! Async `tokio::net::TcpStream` connection runner + `Connection` state machine
//! replacing `TMessagesProj/jni/tgnet/ConnectionSocket.cpp` and `Connection.cpp`.
//!
//! Replaces manual `epoll_create` / `epoll_wait` / `eventfd` / `O_NONBLOCK` state
//! machines with clean per-socket `tokio` tasks supporting:
//! - Direct IPv4 / IPv6 `TcpStream` connect with configurable timeout
//! - SOCKS5 proxy greeting + username/password auth + CONNECT (with async delegate DNS)
//! - FakeTLS (`0xee...`) signed ClientHello, ServerHello HMAC-SHA256 verification, and TLS record framing
//! - Bidirectional Obfuscated2 AES-256-CTR (`EF` / `EE` / `DD` / `TLS`) framing + QuickAck detection

use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicU32, Ordering};
use std::time::Duration;

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpSocket, TcpStream};
use tokio::runtime::Runtime;
use tokio::sync::{mpsc, oneshot, watch};

use super::buffers::{BuffersStorage, PooledBuffer};
use super::defines::{ConnectionType, READ_BUFFER_SIZE};
use super::session::ConnectionSession;
use super::transport::{
    build_socks5_auth, build_socks5_connect, build_socks5_greeting, is_media_connection_type,
    parse_socket_addr, DecodedFrame, FakeTlsFramer, ObfuscatedTransport, ProtocolType,
};
use super::TgNetError;

static LAST_CONNECTION_TOKEN: AtomicU32 = AtomicU32::new(1);
static FALLBACK_RUNTIME: std::sync::OnceLock<Runtime> = std::sync::OnceLock::new();

pub fn tgnet_runtime() -> &'static Runtime {
    if let Ok(rt) = crate::runtime::tokio_runtime() {
        return rt;
    }
    FALLBACK_RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .thread_name("rustgram-tgnet")
            .build()
            .unwrap_or_else(|_| {
                tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                    .unwrap()
            })
    })
}

pub fn next_connection_token() -> u32 {
    LAST_CONNECTION_TOKEN.fetch_add(1, Ordering::Relaxed)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TcpConnectionState {
    Idle,
    Connecting,
    Reconnecting,
    Connected,
    Suspended,
}

#[derive(Clone, Debug)]
pub struct ProxyConfig {
    pub address: String,
    pub port: u16,
    pub username: String,
    pub password: String,
    pub secret: Vec<u8>,
}

impl ProxyConfig {
    pub fn is_active(&self) -> bool {
        !self.address.is_empty()
    }
}

#[derive(Clone, Debug)]
pub struct ConnectParams {
    pub dc_id: u32,
    pub connection_type: ConnectionType,
    pub connection_num: u8,
    pub generation: u32,
    pub target_ip: String,
    pub target_port: u16,
    pub dc_secret: Vec<u8>,
    pub test_backend: bool,
    pub network_type: i32,
    pub current_time_sec: i32,
    pub timeout_secs: u64,
    pub proxy: Option<ProxyConfig>,
}

pub struct OutboundPacket {
    pub data: PooledBuffer,
    pub report_ack: bool,
    pub encrypted_mtproto: bool,
}

#[derive(Debug)]
pub enum ConnectionEvent {
    Connected {
        generation: u32,
        token: u32,
    },
    Packet {
        generation: u32,
        buffer: PooledBuffer,
    },
    QuickAck {
        generation: u32,
        ack_id: i32,
    },
    BytesSent {
        amount: i32,
        network_type: i32,
    },
    BytesReceived {
        amount: i32,
        network_type: i32,
    },
    Disconnected {
        generation: u32,
        reason: i32,
        error: i32,
        tls_hash_mismatch: bool,
    },
    NeedHostResolve {
        generation: u32,
        host: String,
        reply: oneshot::Sender<Option<String>>,
    },
}

pub const OUTBOUND_QUEUE_CAPACITY: usize = 256;

#[derive(Debug)]
pub struct TaggedConnectionEvent {
    pub dc_id: u32,
    pub conn_type: ConnectionType,
    pub conn_num: u8,
    pub event: ConnectionEvent,
}

#[derive(Clone)]
pub enum ConnectionEventSink {
    Direct(mpsc::Sender<ConnectionEvent>),
    Tagged(mpsc::Sender<TaggedConnectionEvent>),
}

impl ConnectionEventSink {
    #[inline]
    fn try_emit(&self, dc_id: u32, conn_type: ConnectionType, conn_num: u8, event: ConnectionEvent) {
        match self {
            Self::Direct(tx) => {
                let _ = tx.try_send(event);
            }
            Self::Tagged(tx) => {
                let _ = tx.try_send(TaggedConnectionEvent {
                    dc_id,
                    conn_type,
                    conn_num,
                    event,
                });
            }
        }
    }

    async fn emit_cancelable(
        &self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        event: ConnectionEvent,
        cancel_rx: &mut watch::Receiver<bool>,
    ) -> bool {
        match self {
            Self::Direct(tx) => {
                tokio::select! {
                    biased;
                    _ = cancel_rx.changed() => false,
                    res = tx.send(event) => res.is_ok(),
                }
            }
            Self::Tagged(tx) => {
                let tagged = TaggedConnectionEvent {
                    dc_id,
                    conn_type,
                    conn_num,
                    event,
                };
                tokio::select! {
                    biased;
                    _ = cancel_rx.changed() => false,
                    res = tx.send(tagged) => res.is_ok(),
                }
            }
        }
    }
}

#[inline]
async fn emit_disconnect(
    sink: &ConnectionEventSink,
    params: &ConnectParams,
    reason: i32,
    error: i32,
    tls_hash_mismatch: bool,
    cancel_rx: &mut watch::Receiver<bool>,
) {
    let ev = ConnectionEvent::Disconnected {
        generation: params.generation,
        reason,
        error,
        tls_hash_mismatch,
    };
    let _ = tokio::time::timeout(
        Duration::from_millis(200),
        sink.emit_cancelable(params.dc_id, params.connection_type, params.connection_num, ev, cancel_rx),
    )
    .await;
}

/// Manages one logical DC/slot connection lifecycle + its spawned tokio socket task.
pub struct Connection {
    pub session: ConnectionSession,
    pub dc_id: u32,
    pub connection_type: ConnectionType,
    pub connection_num: u8,
    pub state: TcpConnectionState,
    pub connection_token: u32,
    pub generation: u32,
    pub protocol_type: ProtocolType,
    pub host_address: String,
    pub host_port: u16,
    pub secret: Vec<u8>,
    pub current_address_flags: u32,
    pub failed_connection_count: u16,
    pub will_retry_connect_count: u32,
    pub first_packet_sent: bool,
    pub has_some_data_since_last_connect: bool,
    pub is_trying_next_port: bool,
    pub was_connected: bool,
    pub useful_data: bool,
    pub useful_data_receive_time_ms: i64,
    pub force_next_port: bool,
    pub is_media_connection: bool,
    pub wait_for_reconnect_timer: bool,
    pub reconnect_at_ms: Option<i64>,
    pub last_reconnect_timeout_ms: u32,
    pub current_timeout_secs: u64,
    pub received_data_amount: usize,
    pub override_proxy: Option<ProxyConfig>,
    outbound_tx: Option<mpsc::Sender<OutboundPacket>>,
    cancel_tx: Option<watch::Sender<bool>>,
}

impl Connection {
    pub fn new(dc_id: u32, connection_type: ConnectionType, connection_num: u8) -> Self {
        Self {
            session: ConnectionSession::new(),
            dc_id,
            connection_type,
            connection_num,
            state: TcpConnectionState::Idle,
            connection_token: 0,
            generation: 0,
            protocol_type: ProtocolType::Ee,
            host_address: String::new(),
            host_port: 443,
            secret: Vec::new(),
            current_address_flags: 0,
            failed_connection_count: 0,
            will_retry_connect_count: 5,
            first_packet_sent: false,
            has_some_data_since_last_connect: false,
            is_trying_next_port: false,
            was_connected: false,
            useful_data: false,
            useful_data_receive_time_ms: 0,
            force_next_port: false,
            is_media_connection: false,
            wait_for_reconnect_timer: false,
            reconnect_at_ms: None,
            last_reconnect_timeout_ms: 100,
            current_timeout_secs: 4,
            received_data_amount: 0,
            override_proxy: None,
            outbound_tx: None,
            cancel_tx: None,
        }
    }

    pub fn is_disconnected(&self) -> bool {
        self.outbound_tx.is_none()
    }

    pub fn is_suspended(&self) -> bool {
        self.state == TcpConnectionState::Suspended
    }

    pub fn has_useful_data(&self, now_ms: i64) -> bool {
        if self.useful_data && (now_ms - self.useful_data_receive_time_ms).abs() < 4_000 {
            return false;
        }
        self.useful_data
    }

    pub fn set_has_useful_data(&mut self, now_ms: i64) {
        if !self.useful_data {
            self.useful_data_receive_time_ms = now_ms;
            self.useful_data = true;
            self.last_reconnect_timeout_ms = 50;
        }
    }

    pub fn allows_custom_padding(&self) -> bool {
        self.protocol_type.allows_custom_padding()
    }

    pub fn spawn_socket(&mut self, params: ConnectParams, event_tx: ConnectionEventSink) {
        self.drop_socket();

        let effective_secret = params
            .proxy
            .as_ref()
            .filter(|p| p.is_active() && !p.secret.is_empty())
            .map(|p| p.secret.as_slice())
            .unwrap_or(&params.dc_secret);
        self.protocol_type = ProtocolType::from_secret(effective_secret);

        let (outbound_tx, outbound_rx) = mpsc::channel(OUTBOUND_QUEUE_CAPACITY);
        let (cancel_tx, cancel_rx) = watch::channel(false);
        self.outbound_tx = Some(outbound_tx);
        self.cancel_tx = Some(cancel_tx);

        tgnet_runtime().spawn(run_connection_task(params, event_tx, outbound_rx, cancel_rx));
    }

    pub fn send_packet(
        &mut self,
        mut buffer: PooledBuffer,
        report_ack: bool,
        encrypted_mtproto: bool,
    ) -> bool {
        buffer.rewind();
        let Some(ref tx) = self.outbound_tx else {
            return false;
        };
        match tx.try_send(OutboundPacket {
            data: buffer,
            report_ack,
            encrypted_mtproto,
        }) {
            Ok(()) => {
                self.first_packet_sent = true;
                true
            }
            Err(mpsc::error::TrySendError::Full(_)) => {
                log::warn!(
                    "tgnet dc={} outbound queue full ({} packets), applying backpressure",
                    self.dc_id,
                    OUTBOUND_QUEUE_CAPACITY
                );
                false
            }
            Err(mpsc::error::TrySendError::Closed(_)) => {
                self.outbound_tx = None;
                false
            }
        }
    }

    pub fn drop_socket(&mut self) {
        if let Some(tx) = self.cancel_tx.take() {
            let _ = tx.send(true);
        }
        self.outbound_tx = None;
    }

    pub fn suspend(&mut self, idle: bool) {
        self.wait_for_reconnect_timer = false;
        self.reconnect_at_ms = None;
        if self.state == TcpConnectionState::Idle || self.state == TcpConnectionState::Suspended {
            return;
        }
        self.state = if idle {
            TcpConnectionState::Idle
        } else {
            TcpConnectionState::Suspended
        };
        self.drop_socket();
        self.generation = self.generation.wrapping_add(1);
        self.first_packet_sent = false;
        self.connection_token = 0;
        self.was_connected = false;
    }
}

async fn run_connection_task(
    params: ConnectParams,
    event_tx: ConnectionEventSink,
    mut outbound_rx: mpsc::Receiver<OutboundPacket>,
    mut cancel_rx: watch::Receiver<bool>,
) {
    let gen = params.generation;
    let dc_id = params.dc_id;
    let conn_type = params.connection_type;
    let conn_num = params.connection_num;
    let net_type = params.network_type;
    let connect_timeout = Duration::from_secs(params.timeout_secs.max(4));

    let effective_secret: Option<&[u8]> = params
        .proxy
        .as_ref()
        .filter(|p| p.is_active() && !p.secret.is_empty())
        .map(|p| p.secret.as_slice())
        .or_else(|| {
            if params.dc_secret.is_empty() {
                None
            } else {
                Some(params.dc_secret.as_slice())
            }
        });

    let protocol = effective_secret.map_or(ProtocolType::Ef, ProtocolType::from_secret);
    let mut tls_setup = effective_secret.and_then(FakeTlsFramer::from_secret);

    let connect_addr = match resolve_endpoint(&params, &event_tx, &mut cancel_rx).await {
        Ok(addr) => addr,
        Err(_) => {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
    };

    let is_media = is_media_connection_type(conn_type);
    let mut stream = match tokio::select! {
        res = tokio::time::timeout(connect_timeout, connect_tuned_tcp(connect_addr, is_media)) => res,
        _ = cancel_rx.changed() => return,
    } {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => {
            emit_disconnect(&event_tx, &params, 1, e.raw_os_error().unwrap_or(-1), false, &mut cancel_rx).await;
            return;
        }
        Err(_) => {
            emit_disconnect(&event_tx, &params, 2, 0, false, &mut cancel_rx).await;
            return;
        }
    };

    // If SOCKS5 proxy without MTProto secret is configured, run SOCKS5 CONNECT first.
    if let Some(ref proxy) = params.proxy {
        if proxy.is_active() && proxy.secret.is_empty() {
            if socks5_handshake(
                &mut stream,
                proxy,
                &params.target_ip,
                params.target_port,
                connect_timeout,
            )
            .await
            .is_err()
            {
                emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                return;
            }
        }
    }

    // If FakeTLS (`0xee...`) secret is active, complete TLS ClientHello / ServerHello HMAC check.
    let mut pending_plain_rx = Vec::new();
    if let Some((ref mut framer, ref domain)) = tls_setup {
        let hello = framer.build_client_hello(domain, params.current_time_sec);
        if stream.write_all(&hello).await.is_err() {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
        let mut tmp = [0u8; 4096];
        loop {
            let n = match tokio::select! {
                res = tokio::time::timeout(connect_timeout, stream.read(&mut tmp)) => res,
                _ = cancel_rx.changed() => return,
            } {
                Ok(Ok(0)) | Ok(Err(_)) | Err(_) => {
                    emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                    return;
                }
                Ok(Ok(n)) => n,
            };
            match framer.feed_server_hello(&tmp[..n]) {
                Ok(Some(leftover)) => {
                    if !leftover.is_empty() {
                        match framer.unwrap_incoming(&leftover) {
                            Ok(app) => pending_plain_rx.extend_from_slice(&app),
                            Err(_) => {
                                emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                                return;
                            }
                        }
                    }
                    break;
                }
                Ok(None) => continue,
                Err(e) => {
                    let mismatch = matches!(e, TgNetError::Protocol(ref msg) if msg.contains("HMAC"));
                    emit_disconnect(&event_tx, &params, 1, -1, mismatch, &mut cancel_rx).await;
                    return;
                }
            }
        }
    }

    let token = next_connection_token();
    if !event_tx
        .emit_cancelable(dc_id, conn_type, conn_num, ConnectionEvent::Connected { generation: gen, token }, &mut cancel_rx)
        .await
    {
        return;
    }

    let mut transport = ObfuscatedTransport::new(
        protocol,
        effective_secret,
        dc_id,
        is_media,
        params.test_backend,
    );

    let mut frames_scratch = Vec::with_capacity(8);
    if !pending_plain_rx.is_empty() {
        if dispatch_decoded_frames(&mut transport, &pending_plain_rx, &params, &event_tx, &mut frames_scratch, &mut cancel_rx)
            .await
            .is_err()
        {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
    }

    let (mut reader, mut writer) = stream.into_split();
    let buf_cap = if is_media { 128 * 1024 } else { READ_BUFFER_SIZE.min(64 * 1024) };
    let mut read_buf = vec![0u8; buf_cap];
    let mut write_buf = Vec::with_capacity(16 * 1024);
    let mut tls_write_buf = Vec::with_capacity(if tls_setup.is_some() { 16 * 1024 } else { 0 });
    let mut tls_read_buf = Vec::with_capacity(if tls_setup.is_some() { 16 * 1024 } else { 0 });
    let mut tls_framer = tls_setup.map(|(f, _)| f);

    loop {
        tokio::select! {
            biased;
            _ = cancel_rx.changed() => {
                return;
            }
            maybe_pkt = outbound_rx.recv() => {
                let Some(first_pkt) = maybe_pkt else {
                    return;
                };
                write_buf.clear();
                transport.encode_packet_into(
                    first_pkt.data.as_remaining_slice(),
                    &mut write_buf,
                    first_pkt.report_ack,
                    first_pkt.encrypted_mtproto,
                );
                // Coalesce up to 15 additional ready packets into one write syscall.
                for _ in 0..15 {
                    match outbound_rx.try_recv() {
                        Ok(next_pkt) => {
                            transport.encode_packet_into(
                                next_pkt.data.as_remaining_slice(),
                                &mut write_buf,
                                next_pkt.report_ack,
                                next_pkt.encrypted_mtproto,
                            );
                        }
                        Err(_) => break,
                    }
                }
                let to_send: &[u8] = if let Some(ref mut framer) = tls_framer {
                    tls_write_buf.clear();
                    framer.wrap_outgoing_into(&write_buf, &mut tls_write_buf);
                    &tls_write_buf
                } else {
                    &write_buf
                };
                if writer.write_all(to_send).await.is_err() {
                    emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                    return;
                }
                event_tx.try_emit(
                    dc_id,
                    conn_type,
                    conn_num,
                    ConnectionEvent::BytesSent {
                        amount: to_send.len() as i32,
                        network_type: net_type,
                    },
                );
                if write_buf.capacity() > 256 * 1024 {
                    write_buf.shrink_to(32 * 1024);
                }
            }
            read_res = reader.read(&mut read_buf) => {
                match read_res {
                    Ok(0) => {
                        emit_disconnect(&event_tx, &params, 1, 0, false, &mut cancel_rx).await;
                        return;
                    }
                    Ok(n) => {
                        event_tx.try_emit(
                            dc_id,
                            conn_type,
                            conn_num,
                            ConnectionEvent::BytesReceived {
                                amount: n as i32,
                                network_type: net_type,
                            },
                        );
                        let plain_slice: &[u8] = if let Some(ref mut framer) = tls_framer {
                            if framer.unwrap_incoming_into(&read_buf[..n], &mut tls_read_buf).is_err() {
                                emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                                return;
                            }
                            &tls_read_buf
                        } else {
                            &read_buf[..n]
                        };
                        if !plain_slice.is_empty()
                            && dispatch_decoded_frames(&mut transport, plain_slice, &params, &event_tx, &mut frames_scratch, &mut cancel_rx)
                                .await
                                .is_err()
                        {
                            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                            return;
                        }
                    }
                    Err(e) => {
                        emit_disconnect(&event_tx, &params, 1, e.raw_os_error().unwrap_or(-1), false, &mut cancel_rx).await;
                        return;
                    }
                }
            }
        }
    }
}

async fn connect_tuned_tcp(addr: SocketAddr, is_media: bool) -> std::io::Result<TcpStream> {
    let sock = match addr {
        SocketAddr::V4(_) => TcpSocket::new_v4()?,
        SocketAddr::V6(_) => TcpSocket::new_v6()?,
    };
    let _ = sock.set_nodelay(true);
    let _ = sock.set_keepalive(true);
    if is_media {
        let _ = sock.set_recv_buffer_size(256 * 1024);
        let _ = sock.set_send_buffer_size(256 * 1024);
    }
    let stream = sock.connect(addr).await?;
    let _ = stream.set_nodelay(true);
    Ok(stream)
}

async fn dispatch_decoded_frames(
    transport: &mut ObfuscatedTransport,
    bytes: &[u8],
    params: &ConnectParams,
    event_tx: &ConnectionEventSink,
    frames_scratch: &mut Vec<DecodedFrame>,
    cancel_rx: &mut watch::Receiver<bool>,
) -> Result<(), TgNetError> {
    transport.feed_received_into(bytes, frames_scratch)?;
    for frame in frames_scratch.drain(..) {
        let ev = match frame {
            DecodedFrame::QuickAck(ack_id) => ConnectionEvent::QuickAck {
                generation: params.generation,
                ack_id,
            },
            DecodedFrame::Packet(buffer) => ConnectionEvent::Packet {
                generation: params.generation,
                buffer,
            },
        };
        if !event_tx
            .emit_cancelable(params.dc_id, params.connection_type, params.connection_num, ev, cancel_rx)
            .await
        {
            return Err(TgNetError::Io("connection cancelled or actor stopped".into()));
        }
    }
    Ok(())
}

async fn resolve_endpoint(
    params: &ConnectParams,
    event_tx: &ConnectionEventSink,
    cancel_rx: &mut watch::Receiver<bool>,
) -> Result<SocketAddr, TgNetError> {
    if let Some(ref proxy) = params.proxy {
        if proxy.is_active() {
            if let Some(addr) = parse_socket_addr(&proxy.address, proxy.port) {
                return Ok(addr);
            }
            // Ask Java delegate first if hostname is not literal IP.
            let (tx, rx) = oneshot::channel();
            let ev = ConnectionEvent::NeedHostResolve {
                generation: params.generation,
                host: proxy.address.clone(),
                reply: tx,
            };
            if event_tx
                .emit_cancelable(params.dc_id, params.connection_type, params.connection_num, ev, cancel_rx)
                .await
            {
                if let Ok(Ok(Some(resolved))) =
                    tokio::time::timeout(Duration::from_secs(10), rx).await
                {
                    if let Ok(ip) = resolved.parse::<IpAddr>() {
                        return Ok(SocketAddr::new(ip, proxy.port));
                    }
                }
            }
            // Fallback to OS async resolver if delegate did not answer.
            if let Ok(mut addrs) = tokio::net::lookup_host((proxy.address.as_str(), proxy.port)).await
            {
                if let Some(first) = addrs.next() {
                    return Ok(first);
                }
            }
            return Err(TgNetError::Io("unable to resolve proxy host".into()));
        }
    }

    parse_socket_addr(&params.target_ip, params.target_port)
        .ok_or_else(|| TgNetError::Protocol(format!("invalid DC address: {}", params.target_ip)))
}

async fn socks5_handshake(
    stream: &mut TcpStream,
    proxy: &ProxyConfig,
    target_ip: &str,
    target_port: u16,
    timeout: Duration,
) -> Result<(), TgNetError> {
    let greeting = build_socks5_greeting();
    stream
        .write_all(&greeting)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    let mut resp = [0u8; 2];
    tokio::time::timeout(timeout, stream.read_exact(&mut resp))
        .await
        .map_err(|_| TgNetError::Io("socks5 greeting timeout".into()))?
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    match resp[1] {
        0x00 => {}
        0x02 => {
            let auth = build_socks5_auth(&proxy.username, &proxy.password);
            stream
                .write_all(&auth)
                .await
                .map_err(|e| TgNetError::Io(e.to_string()))?;
            let mut auth_resp = [0u8; 2];
            tokio::time::timeout(timeout, stream.read_exact(&mut auth_resp))
                .await
                .map_err(|_| TgNetError::Io("socks5 auth timeout".into()))?
                .map_err(|e| TgNetError::Io(e.to_string()))?;
            if auth_resp[1] != 0x00 {
                return Err(TgNetError::Protocol("socks5 auth failed".into()));
            }
        }
        _ => return Err(TgNetError::Protocol("socks5 unsupported auth method".into())),
    }

    let req = build_socks5_connect(target_ip, target_port)?;
    stream
        .write_all(&req)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    let mut connect_hdr = [0u8; 4];
    tokio::time::timeout(timeout, stream.read_exact(&mut connect_hdr))
        .await
        .map_err(|_| TgNetError::Io("socks5 connect timeout".into()))?
        .map_err(|e| TgNetError::Io(e.to_string()))?;
    if connect_hdr[1] != 0x00 {
        return Err(TgNetError::Protocol(format!(
            "socks5 connect status 0x{:02x}",
            connect_hdr[1]
        )));
    }
    let tail_len = match connect_hdr[3] {
        0x01 => 4 + 2,
        0x04 => 16 + 2,
        0x03 => {
            let mut len_b = [0u8; 1];
            stream
                .read_exact(&mut len_b)
                .await
                .map_err(|e| TgNetError::Io(e.to_string()))?;
            usize::from(len_b[0]) + 2
        }
        _ => 4 + 2,
    };
    let mut tail = [0u8; 260];
    let n = tail_len.min(tail.len());
    let tail_slice = &mut tail[..n];
    stream
        .read_exact(tail_slice)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;
    Ok(())
}

pub fn make_packet_buffer(data: &[u8]) -> PooledBuffer {
    let mut b = BuffersStorage::global().get_free_buffer(data.len());
    let _ = b.write_bytes(data);
    b.flip();
    b
}
