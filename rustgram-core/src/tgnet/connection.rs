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
use tokio::net::TcpStream;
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
static SHARED_RUNTIME: std::sync::OnceLock<Runtime> = std::sync::OnceLock::new();

pub fn tgnet_runtime() -> &'static Runtime {
    SHARED_RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .thread_name("rustgram-tgnet")
            .build()
            .expect("failed to build tgnet tokio runtime")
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
    outbound_tx: Option<mpsc::UnboundedSender<OutboundPacket>>,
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

    pub fn spawn_socket(
        &mut self,
        params: ConnectParams,
        event_tx: mpsc::UnboundedSender<ConnectionEvent>,
    ) {
        self.drop_socket();

        let effective_secret = params
            .proxy
            .as_ref()
            .filter(|p| p.is_active() && !p.secret.is_empty())
            .map(|p| p.secret.as_slice())
            .unwrap_or(&params.dc_secret);
        self.protocol_type = ProtocolType::from_secret(effective_secret);

        let (outbound_tx, outbound_rx) = mpsc::unbounded_channel();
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
        if tx
            .send(OutboundPacket {
                data: buffer,
                report_ack,
                encrypted_mtproto,
            })
            .is_err()
        {
            self.outbound_tx = None;
            return false;
        }
        self.first_packet_sent = true;
        true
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
    event_tx: mpsc::UnboundedSender<ConnectionEvent>,
    mut outbound_rx: mpsc::UnboundedReceiver<OutboundPacket>,
    mut cancel_rx: watch::Receiver<bool>,
) {
    let gen = params.generation;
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

    let connect_addr = match resolve_endpoint(&params, &event_tx, gen).await {
        Ok(addr) => addr,
        Err(_) => {
            let _ = event_tx.send(ConnectionEvent::Disconnected {
                generation: gen,
                reason: 1,
                error: -1,
                tls_hash_mismatch: false,
            });
            return;
        }
    };

    let mut stream = match tokio::select! {
        res = tokio::time::timeout(connect_timeout, TcpStream::connect(connect_addr)) => res,
        _ = cancel_rx.changed() => return,
    } {
        Ok(Ok(s)) => {
            let _ = s.set_nodelay(true);
            s
        }
        Ok(Err(e)) => {
            let _ = event_tx.send(ConnectionEvent::Disconnected {
                generation: gen,
                reason: 1,
                error: e.raw_os_error().unwrap_or(-1),
                tls_hash_mismatch: false,
            });
            return;
        }
        Err(_) => {
            let _ = event_tx.send(ConnectionEvent::Disconnected {
                generation: gen,
                reason: 2,
                error: 0,
                tls_hash_mismatch: false,
            });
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
                let _ = event_tx.send(ConnectionEvent::Disconnected {
                    generation: gen,
                    reason: 1,
                    error: -1,
                    tls_hash_mismatch: false,
                });
                return;
            }
        }
    }

    // If FakeTLS (`0xee...`) secret is active, complete TLS ClientHello / ServerHello HMAC check.
    let mut pending_plain_rx = Vec::new();
    if let Some((ref mut framer, ref domain)) = tls_setup {
        let hello = framer.build_client_hello(domain, params.current_time_sec);
        if stream.write_all(&hello).await.is_err() {
            let _ = event_tx.send(ConnectionEvent::Disconnected {
                generation: gen,
                reason: 1,
                error: -1,
                tls_hash_mismatch: false,
            });
            return;
        }
        let mut tmp = [0u8; 4096];
        loop {
            let n = match tokio::select! {
                res = tokio::time::timeout(connect_timeout, stream.read(&mut tmp)) => res,
                _ = cancel_rx.changed() => return,
            } {
                Ok(Ok(0)) | Ok(Err(_)) | Err(_) => {
                    let _ = event_tx.send(ConnectionEvent::Disconnected {
                        generation: gen,
                        reason: 1,
                        error: -1,
                        tls_hash_mismatch: false,
                    });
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
                                let _ = event_tx.send(ConnectionEvent::Disconnected {
                                    generation: gen,
                                    reason: 1,
                                    error: -1,
                                    tls_hash_mismatch: false,
                                });
                                return;
                            }
                        }
                    }
                    break;
                }
                Ok(None) => continue,
                Err(e) => {
                    let mismatch = matches!(e, TgNetError::Protocol(ref msg) if msg.contains("HMAC"));
                    let _ = event_tx.send(ConnectionEvent::Disconnected {
                        generation: gen,
                        reason: 1,
                        error: -1,
                        tls_hash_mismatch: mismatch,
                    });
                    return;
                }
            }
        }
    }

    let token = next_connection_token();
    let _ = event_tx.send(ConnectionEvent::Connected {
        generation: gen,
        token,
    });

    let mut transport = ObfuscatedTransport::new(
        protocol,
        effective_secret,
        params.dc_id,
        is_media_connection_type(params.connection_type),
        params.test_backend,
    );

    if !pending_plain_rx.is_empty() {
        if dispatch_decoded_frames(&mut transport, &pending_plain_rx, gen, &event_tx).is_err() {
            let _ = event_tx.send(ConnectionEvent::Disconnected {
                generation: gen,
                reason: 1,
                error: -1,
                tls_hash_mismatch: false,
            });
            return;
        }
    }

    let (mut reader, mut writer) = stream.into_split();
    let mut read_buf = vec![0u8; READ_BUFFER_SIZE.min(64 * 1024)];
    let mut tls_framer = tls_setup.map(|(f, _)| f);

    loop {
        tokio::select! {
            _ = cancel_rx.changed() => {
                return;
            }
            maybe_pkt = outbound_rx.recv() => {
                let Some(pkt) = maybe_pkt else {
                    return;
                };
                let mut payload = pkt.data.as_remaining_slice().to_vec();
                let mut wire = transport.encode_packet(&mut payload, pkt.report_ack, pkt.encrypted_mtproto);
                if let Some(ref mut framer) = tls_framer {
                    wire = framer.wrap_outgoing(&wire);
                }
                if writer.write_all(&wire).await.is_err() {
                    let _ = event_tx.send(ConnectionEvent::Disconnected {
                        generation: gen,
                        reason: 1,
                        error: -1,
                        tls_hash_mismatch: false,
                    });
                    return;
                }
                let _ = event_tx.send(ConnectionEvent::BytesSent {
                    amount: wire.len() as i32,
                    network_type: net_type,
                });
            }
            read_res = reader.read(&mut read_buf) => {
                match read_res {
                    Ok(0) => {
                        let _ = event_tx.send(ConnectionEvent::Disconnected {
                            generation: gen,
                            reason: 1,
                            error: 0,
                            tls_hash_mismatch: false,
                        });
                        return;
                    }
                    Ok(n) => {
                        let _ = event_tx.send(ConnectionEvent::BytesReceived {
                            amount: n as i32,
                            network_type: net_type,
                        });
                        let plain_bytes = if let Some(ref mut framer) = tls_framer {
                            match framer.unwrap_incoming(&read_buf[..n]) {
                                Ok(app) => app,
                                Err(_) => {
                                    let _ = event_tx.send(ConnectionEvent::Disconnected {
                                        generation: gen,
                                        reason: 1,
                                        error: -1,
                                        tls_hash_mismatch: false,
                                    });
                                    return;
                                }
                            }
                        } else {
                            read_buf[..n].to_vec()
                        };
                        if !plain_bytes.is_empty()
                            && dispatch_decoded_frames(&mut transport, &plain_bytes, gen, &event_tx).is_err()
                        {
                            let _ = event_tx.send(ConnectionEvent::Disconnected {
                                generation: gen,
                                reason: 1,
                                error: -1,
                                tls_hash_mismatch: false,
                            });
                            return;
                        }
                    }
                    Err(e) => {
                        let _ = event_tx.send(ConnectionEvent::Disconnected {
                            generation: gen,
                            reason: 1,
                            error: e.raw_os_error().unwrap_or(-1),
                            tls_hash_mismatch: false,
                        });
                        return;
                    }
                }
            }
        }
    }
}

fn dispatch_decoded_frames(
    transport: &mut ObfuscatedTransport,
    bytes: &[u8],
    generation: u32,
    event_tx: &mpsc::UnboundedSender<ConnectionEvent>,
) -> Result<(), TgNetError> {
    for frame in transport.feed_received(bytes)? {
        match frame {
            DecodedFrame::QuickAck(ack_id) => {
                let _ = event_tx.send(ConnectionEvent::QuickAck { generation, ack_id });
            }
            DecodedFrame::Packet(buffer) => {
                let _ = event_tx.send(ConnectionEvent::Packet { generation, buffer });
            }
        }
    }
    Ok(())
}

async fn resolve_endpoint(
    params: &ConnectParams,
    event_tx: &mpsc::UnboundedSender<ConnectionEvent>,
    generation: u32,
) -> Result<SocketAddr, TgNetError> {
    if let Some(ref proxy) = params.proxy {
        if proxy.is_active() {
            if let Some(addr) = parse_socket_addr(&proxy.address, proxy.port) {
                return Ok(addr);
            }
            // Ask Java delegate first if hostname is not literal IP.
            let (tx, rx) = oneshot::channel();
            if event_tx
                .send(ConnectionEvent::NeedHostResolve {
                    generation,
                    host: proxy.address.clone(),
                    reply: tx,
                })
                .is_ok()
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
    let mut tail = vec![0u8; tail_len];
    stream
        .read_exact(&mut tail)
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
