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
use std::sync::Arc;
use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::time::Duration;

use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpSocket, TcpStream};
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
pub fn tgnet_runtime() -> Result<&'static tokio::runtime::Runtime, &'static std::io::Error> {
    if let Ok(runtime) = crate::runtime::tokio_runtime() {
        return Ok(runtime);
    }

    // These tasks are detached, so a current-thread runtime would leave them
    // idle unless another caller happened to drive it with block_on.
    static FALLBACK: std::sync::OnceLock<std::io::Result<tokio::runtime::Runtime>> =
        std::sync::OnceLock::new();
    FALLBACK
        .get_or_init(|| {
            tokio::runtime::Builder::new_multi_thread()
                .worker_threads(2)
                .enable_all()
                .thread_name("rustgram-tgnet")
                .build()
        })
        .as_ref()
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
    byte_permit: Option<OutboundBytePermit>,
}

impl OutboundPacket {
    #[cfg(test)]
    fn untracked(data: PooledBuffer, report_ack: bool, encrypted_mtproto: bool) -> Self {
        Self {
            data,
            report_ack,
            encrypted_mtproto,
            byte_permit: None,
        }
    }
}

/// Lock-free byte-budget accounting shared by a connection handle and its queued packets.
/// Ensures slow sockets under heavy video upload bursts cannot accumulate hundreds of MiB
/// even when the packet count stays below `OUTBOUND_QUEUE_CAPACITY`.
#[derive(Debug)]
pub(super) struct OutboundByteBudget {
    queued_bytes: AtomicUsize,
    max_bytes: usize,
    control_reserve_bytes: usize,
}

impl OutboundByteBudget {
    pub(super) fn new(max_bytes: usize, control_reserve_bytes: usize) -> Arc<Self> {
        Arc::new(Self {
            queued_bytes: AtomicUsize::new(0),
            max_bytes,
            control_reserve_bytes: control_reserve_bytes.min(max_bytes),
        })
    }

    pub(super) fn queued_bytes(&self) -> usize {
        self.queued_bytes.load(Ordering::Acquire)
    }

    fn try_reserve(self: &Arc<Self>, bytes: usize) -> Option<OutboundBytePermit> {
        let charge = bytes.max(1);
        let is_control = bytes <= CONTROL_PACKET_MAX_BYTES;
        let limit = if is_control {
            self.max_bytes
        } else {
            self.max_bytes.saturating_sub(self.control_reserve_bytes)
        };
        let mut current = self.queued_bytes.load(Ordering::Acquire);
        loop {
            let next = current.checked_add(charge)?;
            // Allow a single packet onto an otherwise empty queue so valid large
            // RPCs/chunks are never permanently starved when limit < packet size.
            if current > 0 && next > limit {
                return None;
            }
            match self.queued_bytes.compare_exchange_weak(
                current,
                next,
                Ordering::AcqRel,
                Ordering::Acquire,
            ) {
                Ok(_) => {
                    return Some(OutboundBytePermit {
                        budget: Arc::clone(self),
                        bytes: charge,
                    });
                }
                Err(actual) => current = actual,
            }
        }
    }
}

#[derive(Debug)]
struct OutboundBytePermit {
    budget: Arc<OutboundByteBudget>,
    bytes: usize,
}

impl Drop for OutboundBytePermit {
    fn drop(&mut self) {
        self.budget.queued_bytes.fetch_sub(self.bytes, Ordering::Release);
    }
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
        generation: u32,
        amount: i32,
        network_type: i32,
    },
    BytesReceived {
        generation: u32,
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

pub const OUTBOUND_QUEUE_CAPACITY: usize = 512;
pub const MAX_OUTBOUND_QUEUE_BYTES: usize = 16 * 1024 * 1024;
pub const CONTROL_PACKET_MAX_BYTES: usize = 4 * 1024;
pub const CONTROL_QUEUE_RESERVE_BYTES: usize = 2 * 1024 * 1024;
const MAX_WRITE_BATCH_BYTES: usize = 256 * 1024;
const IDLE_WRITE_BUF_CAP: usize = 64 * 1024;
const SHRINK_WRITE_BUF_THRESHOLD: usize = 256 * 1024;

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
    fn try_emit(
        &self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        event: ConnectionEvent,
    ) {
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
        // changed() only reports versions not yet seen by this receiver. Once
        // cancellation was observed by another stage it must remain terminal.
        if *cancel_rx.borrow() || cancel_rx.has_changed().is_err() {
            return false;
        }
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
    // This is a lifecycle transition, not best-effort traffic accounting.
    // Dropping it on a congested actor queue leaves the slot marked connected
    // forever. Cancellation or actor shutdown still terminates this await.
    let _ = sink.emit_cancelable(
        params.dc_id,
        params.connection_type,
        params.connection_num,
        ev,
        cancel_rx,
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
    pub handshake_sent_at_ms: Option<i64>,
    pub has_some_data_since_last_connect: bool,
    pub is_trying_next_port: bool,
    pub was_connected: bool,
    pub useful_data: bool,
    pub useful_data_receive_time_ms: i64,
    pub is_media_connection: bool,
    pub reconnect_at_ms: Option<i64>,
    next_reconnect_delay_ms: u32,
    pub current_timeout_secs: u64,
    pub received_data_amount: usize,
    pub override_proxy: Option<ProxyConfig>,
    outbound_tx: Option<mpsc::Sender<OutboundPacket>>,
    outbound_budget: Option<Arc<OutboundByteBudget>>,
    cancel_tx: Option<watch::Sender<bool>>,
}

impl Connection {
    #[cfg(test)]
    pub(super) fn test_outbound_queue(&mut self, capacity: usize) -> mpsc::Receiver<OutboundPacket> {
        self.test_outbound_queue_with_budget(
            capacity,
            MAX_OUTBOUND_QUEUE_BYTES,
            CONTROL_QUEUE_RESERVE_BYTES,
        )
    }

    #[cfg(test)]
    pub(super) fn test_outbound_queue_with_budget(
        &mut self,
        capacity: usize,
        max_bytes: usize,
        control_reserve_bytes: usize,
    ) -> mpsc::Receiver<OutboundPacket> {
        let (tx, rx) = mpsc::channel(capacity);
        self.outbound_tx = Some(tx);
        self.outbound_budget = Some(OutboundByteBudget::new(max_bytes, control_reserve_bytes));
        rx
    }

    pub fn queued_bytes(&self) -> usize {
        self.outbound_budget
            .as_ref()
            .map_or(0, |b| b.queued_bytes())
    }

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
            handshake_sent_at_ms: None,
            has_some_data_since_last_connect: false,
            is_trying_next_port: false,
            was_connected: false,
            useful_data: false,
            useful_data_receive_time_ms: 0,
            is_media_connection: false,
            reconnect_at_ms: None,
            next_reconnect_delay_ms: 0,
            current_timeout_secs: 4,
            received_data_amount: 0,
            override_proxy: None,
            outbound_tx: None,
            outbound_budget: None,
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
            self.reset_backoff();
        }
    }

    pub(super) fn reset_backoff(&mut self) {
        self.next_reconnect_delay_ms = 0;
        self.reconnect_at_ms = None;
    }

    pub(super) fn schedule_reconnect(&mut self, now_ms: i64, floor_ms: u32) {
        // An isolated EOF can retry on the next queue drain. Repeated accepts
        // followed by an immediate close must back off just like connect errors.
        let delay = self.next_reconnect_delay_ms.max(floor_ms);
        self.reconnect_at_ms = (delay > 0).then(|| now_ms.saturating_add(i64::from(delay)));
        self.next_reconnect_delay_ms = delay.saturating_mul(2).clamp(100, 8_000);
    }

    pub fn allows_custom_padding(&self) -> bool {
        self.protocol_type.allows_custom_padding()
    }

    pub fn spawn_socket(&mut self, params: ConnectParams, event_tx: ConnectionEventSink) {
        self.drop_socket();
        let Ok(runtime) = tgnet_runtime() else {
            log::error!("Unable to start tgnet socket: runtime unavailable");
            return;
        };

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
        self.outbound_budget = Some(OutboundByteBudget::new(
            MAX_OUTBOUND_QUEUE_BYTES,
            CONTROL_QUEUE_RESERVE_BYTES,
        ));
        self.cancel_tx = Some(cancel_tx);

        runtime.spawn(run_connection_task(
            params,
            event_tx,
            outbound_rx,
            cancel_rx,
        ));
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
        let packet_bytes = buffer.remaining();
        let byte_permit = match self.outbound_budget.as_ref() {
            Some(budget) => match budget.try_reserve(packet_bytes) {
                Some(permit) => Some(permit),
                None => {
                    log::warn!(
                        "tgnet dc={} outbound byte budget full ({} / {} bytes, rejected {}), applying backpressure",
                        self.dc_id,
                        budget.queued_bytes(),
                        budget.max_bytes,
                        packet_bytes
                    );
                    return false;
                }
            },
            None => None,
        };
        match tx.try_send(OutboundPacket {
            data: buffer,
            report_ack,
            encrypted_mtproto,
            byte_permit,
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
                self.outbound_budget = None;
                false
            }
        }
    }

    pub fn drop_socket(&mut self) {
        self.handshake_sent_at_ms = None;
        if let Some(tx) = self.cancel_tx.take() {
            let _ = tx.send(true);
        }
        self.outbound_tx = None;
        self.outbound_budget = None;
    }

    pub fn suspend(&mut self, idle: bool) {
        self.useful_data = false;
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
    outbound_rx: mpsc::Receiver<OutboundPacket>,
    mut cancel_rx: watch::Receiver<bool>,
) {
    let gen = params.generation;
    let dc_id = params.dc_id;
    let conn_type = params.connection_type;
    let conn_num = params.connection_num;
    // DNS (including its system fallback), TCP and proxy setup share one
    // connection budget. Restarting the full timer at each step stalls retries.
    let connect_timeout = Duration::from_secs(params.timeout_secs.max(4));
    let connect_deadline = tokio::time::Instant::now() + connect_timeout;
    let resolver_budget = (connect_timeout / 3).min(Duration::from_secs(10));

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

    let connect_addr = match tokio::time::timeout_at(
        connect_deadline,
        resolve_endpoint(&params, &event_tx, &mut cancel_rx, resolver_budget),
    ).await {
        Ok(Ok(addr)) => addr,
        Err(_) => {
            emit_disconnect(&event_tx, &params, 2, 0, false, &mut cancel_rx).await;
            return;
        }
        Ok(Err(_)) => {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
    };

    let is_media = is_media_connection_type(conn_type);
    let mut stream = match tokio::select! {
        res = tokio::time::timeout_at(connect_deadline, connect_tuned_tcp(connect_addr, is_media)) => res,
        _ = cancel_rx.changed() => return,
    } {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => {
            emit_disconnect(
                &event_tx,
                &params,
                1,
                e.raw_os_error().unwrap_or(-1),
                false,
                &mut cancel_rx,
            )
            .await;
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
            let result = tokio::select! {
                result = socks5_handshake(
                    &mut stream,
                    proxy,
                    &params.target_ip,
                    params.target_port,
                    connect_deadline.saturating_duration_since(tokio::time::Instant::now()),
                ) => result,
                _ = cancel_rx.changed() => return,
            };
            if result.is_err() {
                emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                return;
            }
        }
    }

    // If FakeTLS (`0xee...`) secret is active, complete TLS ClientHello / ServerHello HMAC check.
    let mut pending_plain_rx = Vec::new();
    if let Some((ref mut framer, ref domain)) = tls_setup {
        let hello = framer.build_client_hello(domain, params.current_time_sec);
        if tokio::select! {
            result = tokio::time::timeout_at(connect_deadline, stream.write_all(&hello)) => !matches!(result, Ok(Ok(()))),
            _ = cancel_rx.changed() => return,
        } {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
        let mut tmp = [0u8; 4096];
        loop {
            let n = match tokio::select! {
                res = tokio::time::timeout_at(connect_deadline, stream.read(&mut tmp)) => res,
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
                                emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx)
                                    .await;
                                return;
                            }
                        }
                    }
                    break;
                }
                Ok(None) => continue,
                Err(e) => {
                    let mismatch =
                        matches!(e, TgNetError::Protocol(ref msg) if msg.contains("HMAC"));
                    emit_disconnect(&event_tx, &params, 1, -1, mismatch, &mut cancel_rx).await;
                    return;
                }
            }
        }
    }

    let token = next_connection_token();
    if !event_tx
        .emit_cancelable(
            dc_id,
            conn_type,
            conn_num,
            ConnectionEvent::Connected {
                generation: gen,
                token,
            },
            &mut cancel_rx,
        )
        .await
    {
        return;
    }

    let transport = ObfuscatedTransport::new(
        protocol,
        effective_secret,
        dc_id,
        is_media,
        params.test_backend,
    );
    drive_connection(
        stream.into_split(), params, event_tx, outbound_rx, cancel_rx, transport,
        tls_setup.map(|(framer, _)| framer), pending_plain_rx,
    ).await;
}

// Keep the real TCP halves independent. Tests can provide a bounded duplex
// stream to exercise backpressure without relying on OS socket buffer sizes.
async fn drive_connection<R, W>(
    (mut reader, mut writer): (R, W),
    params: ConnectParams,
    event_tx: ConnectionEventSink,
    mut outbound_rx: mpsc::Receiver<OutboundPacket>,
    mut cancel_rx: watch::Receiver<bool>,
    mut transport: ObfuscatedTransport,
    mut tls_framer: Option<FakeTlsFramer>,
    pending_plain_rx: Vec<u8>,
) where
    R: tokio::io::AsyncRead + Unpin,
    W: tokio::io::AsyncWrite + Unpin,
{
    let dc_id = params.dc_id;
    let conn_type = params.connection_type;
    let conn_num = params.connection_num;
    let net_type = params.network_type;
    let is_media = is_media_connection_type(conn_type);
    let write_timeout = Duration::from_secs(params.timeout_secs.max(4));
    let mut frames_scratch = Vec::with_capacity(8);
    if !pending_plain_rx.is_empty() {
        if dispatch_decoded_frames(
            &mut transport,
            &pending_plain_rx,
            &params,
            &event_tx,
            &mut frames_scratch,
            &mut cancel_rx,
        )
        .await
        .is_err()
        {
            emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
            return;
        }
    }

    let buf_cap = if is_media {
        128 * 1024
    } else {
        READ_BUFFER_SIZE.min(64 * 1024)
    };
    let mut read_buf = vec![0u8; buf_cap];
    let mut write_buf = Vec::with_capacity(16 * 1024);
    let mut tls_write_buf = Vec::with_capacity(if tls_framer.is_some() { 16 * 1024 } else { 0 });
    let mut tls_read_buf = Vec::with_capacity(if tls_framer.is_some() { 16 * 1024 } else { 0 });
    let mut write_pos = 0;
    // Reads can repeatedly cancel the write future in select!. Only forward
    // write progress should extend the deadline for an unsent batch, including
    // handshake packets and control traffic on the generic connection.
    let mut write_deadline = tokio::time::Instant::now();

    loop {
        if *cancel_rx.borrow() {
            return;
        }
        let write_len = if tls_framer.is_some() {
            tls_write_buf.len()
        } else {
            write_buf.len()
        };
        tokio::select! {
            _ = cancel_rx.changed() => {
                return;
            }
            maybe_pkt = outbound_rx.recv(), if write_pos == write_len => {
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
                // Coalesce small packets without encrypting a whole upload queue
                // before the socket gets a chance to receive or cancel.
                for _ in 0..15 {
                    if write_buf.len() >= MAX_WRITE_BATCH_BYTES {
                        break;
                    }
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
                if let Some(ref mut framer) = tls_framer {
                    tls_write_buf.clear();
                    framer.wrap_outgoing_into(&write_buf, &mut tls_write_buf);
                }
                // Keep partially written bytes until the socket becomes writable.
                // The select loop can still receive replies and cancellation.
                write_pos = 0;
                write_deadline = tokio::time::Instant::now() + write_timeout;
            }
            write_res = async {
                let pending = if tls_framer.is_some() { &tls_write_buf } else { &write_buf };
                let write = writer.write(&pending[write_pos..]);
                tokio::time::timeout_at(write_deadline, write).await
            }, if write_pos < write_len => {
                match write_res {
                    Err(_) => {
                        emit_disconnect(&event_tx, &params, 2, 0, false, &mut cancel_rx).await;
                        return;
                    }
                    Ok(Ok(0)) | Ok(Err(_)) => {
                        emit_disconnect(&event_tx, &params, 1, -1, false, &mut cancel_rx).await;
                        return;
                    }
                    Ok(Ok(n)) => {
                        write_pos += n;
                        if write_pos < write_len {
                            write_deadline = tokio::time::Instant::now() + write_timeout;
                        } else if outbound_rx.is_empty() {
                            if write_buf.capacity() > SHRINK_WRITE_BUF_THRESHOLD {
                                write_buf.clear();
                                write_buf.shrink_to(IDLE_WRITE_BUF_CAP);
                            }
                            if tls_write_buf.capacity() > SHRINK_WRITE_BUF_THRESHOLD {
                                tls_write_buf.clear();
                                tls_write_buf.shrink_to(IDLE_WRITE_BUF_CAP);
                            }
                        }
                        event_tx.try_emit(dc_id, conn_type, conn_num, ConnectionEvent::BytesSent {
                            generation: params.generation,
                            amount: n as i32,
                            network_type: net_type,
                        });
                    }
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
                                generation: params.generation,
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
            .emit_cancelable(
                params.dc_id,
                params.connection_type,
                params.connection_num,
                ev,
                cancel_rx,
            )
            .await
        {
            return Err(TgNetError::Io(
                "connection cancelled or actor stopped".into(),
            ));
        }
    }
    Ok(())
}

async fn resolve_endpoint(
    params: &ConnectParams,
    event_tx: &ConnectionEventSink,
    cancel_rx: &mut watch::Receiver<bool>,
    resolver_budget: Duration,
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
                .emit_cancelable(
                    params.dc_id,
                    params.connection_type,
                    params.connection_num,
                    ev,
                    cancel_rx,
                )
                .await
            {
                let resolved = tokio::select! {
                    result = tokio::time::timeout(resolver_budget, rx) => result,
                    _ = cancel_rx.changed() => return Err(TgNetError::Io("connection cancelled".into())),
                };
                if let Ok(Ok(Some(resolved))) = resolved {
                    if let Ok(ip) = resolved.parse::<IpAddr>() {
                        return Ok(SocketAddr::new(ip, proxy.port));
                    }
                }
            } else {
                return Err(TgNetError::Io(
                    "connection cancelled or actor stopped".into(),
                ));
            }
            // Fallback to OS async resolver if delegate did not answer.
            let resolved = tokio::select! {
                result = tokio::time::timeout(
                    resolver_budget,
                    tokio::net::lookup_host((proxy.address.as_str(), proxy.port)),
                ) => result,
                _ = cancel_rx.changed() => return Err(TgNetError::Io("connection cancelled".into())),
            };
            if let Ok(Ok(mut addrs)) = resolved {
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
    tokio::time::timeout(
        timeout,
        socks5_negotiate(stream, proxy, target_ip, target_port),
    )
    .await
    .map_err(|_| TgNetError::Io("socks5 handshake timeout".into()))?
}

async fn socks5_negotiate(
    stream: &mut TcpStream,
    proxy: &ProxyConfig,
    target_ip: &str,
    target_port: u16,
) -> Result<(), TgNetError> {
    let greeting = build_socks5_greeting();
    stream
        .write_all(&greeting)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    let mut resp = [0u8; 2];
    stream
        .read_exact(&mut resp)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    if resp[0] != 0x05 {
        return Err(TgNetError::Protocol("invalid socks5 version".into()));
    }
    match resp[1] {
        0x00 => {}
        0x02 => {
            let auth = build_socks5_auth(&proxy.username, &proxy.password);
            stream
                .write_all(&auth)
                .await
                .map_err(|e| TgNetError::Io(e.to_string()))?;
            let mut auth_resp = [0u8; 2];
            stream
                .read_exact(&mut auth_resp)
                .await
                .map_err(|e| TgNetError::Io(e.to_string()))?;
            if auth_resp != [0x01, 0x00] {
                return Err(TgNetError::Protocol("socks5 auth failed".into()));
            }
        }
        _ => {
            return Err(TgNetError::Protocol(
                "socks5 unsupported auth method".into(),
            ))
        }
    }

    let req = build_socks5_connect(target_ip, target_port)?;
    stream
        .write_all(&req)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;

    let mut connect_hdr = [0u8; 4];
    stream
        .read_exact(&mut connect_hdr)
        .await
        .map_err(|e| TgNetError::Io(e.to_string()))?;
    if connect_hdr[0] != 0x05 || connect_hdr[2] != 0x00 {
        return Err(TgNetError::Protocol("invalid socks5 connect header".into()));
    }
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
        _ => return Err(TgNetError::Protocol("invalid socks5 address type".into())),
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

#[cfg(test)]
mod regression_tests {
    use super::*;
    use tokio::net::TcpListener;

    fn proxy(port: u16) -> ProxyConfig {
        ProxyConfig {
            address: "127.0.0.1".into(),
            port,
            username: String::new(),
            password: String::new(),
            secret: Vec::new(),
        }
    }

    fn peer_params(connection_type: ConnectionType, target_port: u16) -> ConnectParams {
        ConnectParams {
            dc_id: 2,
            connection_type,
            connection_num: 1,
            generation: 7,
            target_ip: "127.0.0.1".into(),
            target_port,
            dc_secret: Vec::new(),
            test_backend: false,
            network_type: 1,
            current_time_sec: 1700000000,
            timeout_secs: 4,
            proxy: None,
        }
    }

    async fn download_peer(
        payload_len: usize,
        event_capacity: usize,
    ) -> (
        TcpStream,
        mpsc::Receiver<TaggedConnectionEvent>,
        mpsc::Sender<OutboundPacket>,
        watch::Sender<bool>,
    ) {
        let socket = TcpSocket::new_v4().unwrap();
        socket.set_recv_buffer_size(1024).unwrap();
        socket.bind("127.0.0.1:0".parse().unwrap()).unwrap();
        let listener = socket.listen(1).unwrap();
        let params = peer_params(ConnectionType::Download, listener.local_addr().unwrap().port());
        let (tx, rx) = mpsc::channel(event_capacity);
        let (packets, outbound) = mpsc::channel(1);
        let (cancel, cancelled) = watch::channel(false);
        packets
            .try_send(OutboundPacket::untracked(
                make_packet_buffer(&vec![0; payload_len]),
                false,
                true,
            ))
            .unwrap();
        tokio::spawn(run_connection_task(
            params,
            ConnectionEventSink::Tagged(tx),
            outbound,
            cancelled,
        ));
        let (peer, _) = listener.accept().await.unwrap();
        (peer, rx, packets, cancel)
    }

    fn reply_cipher(header: &[u8]) -> super::super::transport::Aes256CtrStream {
        let reversed: Vec<_> = header[8..56].iter().rev().copied().collect();
        super::super::transport::Aes256CtrStream::new(
            reversed[..32].try_into().unwrap(),
            reversed[32..].try_into().unwrap(),
        )
    }

    #[tokio::test]
    async fn generic_times_out_on_blocked_write_despite_incoming_data() {
        stalled_write_with_incoming_data(ConnectionType::Generic).await;
    }

    #[tokio::test]
    async fn download_times_out_on_blocked_write_despite_incoming_data() {
        stalled_write_with_incoming_data(ConnectionType::Download).await;
    }

    #[tokio::test]
    async fn upload_times_out_on_blocked_write_despite_incoming_data() {
        stalled_write_with_incoming_data(ConnectionType::Upload).await;
    }

    async fn stalled_write_with_incoming_data(conn_type: ConnectionType) {
        tokio::time::timeout(Duration::from_secs(12), async {
            const PAYLOAD_LEN: usize = 16 * 1024;
            let start = tokio::time::Instant::now();
            let (client, mut peer) = tokio::io::duplex(1024);
            let params = peer_params(conn_type, 0);
            let (tx, mut events) = mpsc::channel(64);
            let (packets, outbound) = mpsc::channel(1);
            let (_cancel, cancelled) = watch::channel(false);
            packets.try_send(OutboundPacket::untracked(
                make_packet_buffer(&vec![0; PAYLOAD_LEN]),
                false,
                true,
            )).unwrap();
            let transport = ObfuscatedTransport::new(
                ProtocolType::Ef, None, params.dc_id, is_media_connection_type(conn_type), false,
            );
            let task = tokio::spawn(drive_connection(
                tokio::io::split(client), params, ConnectionEventSink::Tagged(tx), outbound,
                cancelled, transport, None, Vec::new(),
            ));
            // The peer leaves the rest of the batch blocked while sending acks.
            let mut header = [0; 64];
            peer.read_exact(&mut header).await.unwrap();
            // Force select! to recreate its write future during the stall.
            let mut cipher = reply_cipher(&header);
            let mut replies = tokio::time::interval(Duration::from_millis(500));
            let mut acks = 0;
            let mut sent = 0;
            loop {
                let tag = tokio::select! {
                    event = events.recv() => event.expect("missing media disconnect"),
                    _ = replies.tick() => {
                        let mut ack = [0x80, 0, 0, 1];
                        cipher.apply_keystream(&mut ack);
                        // A final tick can race the socket closing on timeout.
                        let _ = peer.write_all(&ack).await;
                        continue;
                    }
                };
                assert_eq!((tag.dc_id, tag.conn_type, tag.conn_num), (2, conn_type, 1));
                match tag.event {
                    ConnectionEvent::BytesSent { amount, .. } => sent += amount as usize,
                    ConnectionEvent::BytesReceived { .. } => {}
                    ConnectionEvent::QuickAck { generation: 7, ack_id: 1 } => acks += 1,
                    ConnectionEvent::Disconnected {
                        generation: 7, reason: 2, error: 0, tls_hash_mismatch: false,
                    } => break,
                    event => panic!("unexpected media event: {event:?}"),
                }
            }
            assert!(start.elapsed() >= Duration::from_secs(4));
            assert!(acks >= 2, "reads must continue while the write is blocked");
            assert!(sent >= header.len() && sent < PAYLOAD_LEN, "expected a partial write");
            task.await.unwrap();
            assert!(events.recv().await.is_none());
        })
        .await
        .expect("a blocked writer must not keep the same token indefinitely");
    }

    #[tokio::test]
    async fn download_delivers_last_packet_before_half_close_under_actor_pressure() {
        tokio::time::timeout(Duration::from_secs(5), async {
            // Connected occupies the only event slot while the peer sends its reply.
            let (mut peer, mut events, _packets, _cancel) = download_peer(4, 1).await;
            let mut request = [0; 69];
            peer.read_exact(&mut request).await.unwrap();
            let mut cipher = reply_cipher(&request);
            let mut reply = [1, 1, 2, 3, 4];
            cipher.apply_keystream(&mut reply);
            peer.write_all(&reply).await.unwrap();
            peer.shutdown().await.unwrap();
            assert!(matches!(events.recv().await.unwrap().event, ConnectionEvent::Connected { .. }));
            let mut received = false;
            while let Some(tag) = events.recv().await {
                match tag.event {
                    ConnectionEvent::BytesSent { .. } | ConnectionEvent::BytesReceived { .. } => {}
                    ConnectionEvent::Packet { generation: 7, buffer } if !received => {
                        assert_eq!(buffer.as_bytes(), &[1, 2, 3, 4]);
                        received = true;
                    }
                    ConnectionEvent::Disconnected { generation: 7, reason: 1, error: 0, .. } if received => {
                        assert!(events.recv().await.is_none());
                        return;
                    }
                    event => panic!("unexpected event before EOF: {event:?}"),
                }
            }
            panic!("missing disconnect after FIN");
        })
        .await
        .expect("a half-close must wake the download actor");
    }

    #[tokio::test]
    async fn already_observed_cancellation_prevents_more_events() {
        let (events_tx, mut events_rx) = mpsc::channel(1);
        let sink = ConnectionEventSink::Direct(events_tx);
        let (cancel_tx, mut cancel_rx) = watch::channel(false);
        cancel_tx.send(true).unwrap();
        cancel_rx.changed().await.unwrap();
        assert!(
            !sink
                .emit_cancelable(
                    2,
                    ConnectionType::Generic,
                    0,
                    ConnectionEvent::Connected {
                        generation: 1,
                        token: 1
                    },
                    &mut cancel_rx,
                )
                .await
        );
        assert!(events_rx.try_recv().is_err());
    }

    #[tokio::test]
    async fn disconnected_event_survives_actor_queue_congestion_and_remains_cancelable() {
        let params = ConnectParams {
            dc_id: 2,
            connection_type: ConnectionType::Generic,
            connection_num: 0,
            generation: 7,
            target_ip: "127.0.0.1".into(),
            target_port: 443,
            dc_secret: Vec::new(),
            test_backend: false,
            network_type: 1,
            current_time_sec: 1700000000,
            timeout_secs: 4,
            proxy: None,
        };
        let (events_tx, mut events_rx) = mpsc::channel(1);
        let sink = ConnectionEventSink::Direct(events_tx);
        let (cancel_tx, mut cancel_rx) = watch::channel(false);
        for cancel in [false, true] {
            sink.try_emit(2, ConnectionType::Generic, 0,
                ConnectionEvent::BytesReceived { generation: 7, amount: 1, network_type: 1 });
            let pending = emit_disconnect(&sink, &params, 1, -1, false, &mut cancel_rx);
            tokio::pin!(pending);
            // Lifecycle events must wait beyond the previous 200 ms cutoff.
            assert!(tokio::time::timeout(Duration::from_millis(250), &mut pending).await.is_err());
            if cancel {
                cancel_tx.send(true).unwrap();
                tokio::time::timeout(Duration::from_secs(1), &mut pending).await.unwrap();
                assert!(matches!(events_rx.recv().await, Some(ConnectionEvent::BytesReceived { .. })));
                assert!(events_rx.try_recv().is_err(), "canceled socket must not deliver stale lifecycle events");
            } else {
                assert!(matches!(events_rx.recv().await, Some(ConnectionEvent::BytesReceived { .. })));
                tokio::time::timeout(Duration::from_secs(1), &mut pending).await.unwrap();
                assert!(matches!(events_rx.recv().await,
                    Some(ConnectionEvent::Disconnected { generation: 7, reason: 1, error: -1, .. })));
            }
        }
    }

    #[tokio::test]
    async fn queued_upload_bytes_survive_interleaved_reads() {
        use super::super::transport::Aes256CtrStream;

        const PACKET_BYTES: usize = 1024 * 1024;
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut init = [0u8; 64];
            socket.read_exact(&mut init).await.unwrap();
            let mut decrypt = Aes256CtrStream::new(
                init[8..40].try_into().unwrap(),
                init[40..56].try_into().unwrap(),
            );
            decrypt.apply_keystream(&mut [0; 64]);
            let reversed: Vec<u8> = init[8..56].iter().rev().copied().collect();
            let mut encrypt = Aes256CtrStream::new(
                reversed[..32].try_into().unwrap(),
                reversed[32..].try_into().unwrap(),
            );
            let mut chunk = [0u8; 1023];
            for packet_index in 0..4u8 {
                let mut header = [0; 4];
                socket.read_exact(&mut header).await.unwrap();
                decrypt.apply_keystream(&mut header);
                assert_eq!(
                    u32::from_le_bytes(header),
                    ((PACKET_BYTES as u32 / 4) << 8) | 0x7f
                );
                let mut reply = [1, packet_index, 1, 2, 3];
                encrypt.apply_keystream(&mut reply);
                socket.write_all(&reply).await.unwrap();
                let mut offset = 0;
                while offset < PACKET_BYTES {
                    let remaining = (PACKET_BYTES - offset).min(chunk.len());
                    let count = socket.read(&mut chunk[..remaining]).await.unwrap();
                    assert_ne!(count, 0);
                    decrypt.apply_keystream(&mut chunk[..count]);
                    for (index, byte) in chunk[..count].iter().enumerate() {
                        assert_eq!(*byte, packet_index.wrapping_add((offset + index) as u8));
                    }
                    offset += count;
                }
            }
        });
        let params = ConnectParams {
            dc_id: 2,
            connection_type: ConnectionType::Generic,
            connection_num: 0,
            generation: 1,
            target_ip: "127.0.0.1".into(),
            target_port: address.port(),
            dc_secret: Vec::new(),
            test_backend: false,
            network_type: 1,
            current_time_sec: 1700000000,
            timeout_secs: 4,
            proxy: None,
        };
        let (events_tx, mut events_rx) = mpsc::channel(64);
        let (packets_tx, packets_rx) = mpsc::channel(16);
        for packet_index in 0..4u8 {
            let payload: Vec<u8> = (0..PACKET_BYTES)
                .map(|i| packet_index.wrapping_add(i as u8))
                .collect();
            packets_tx
                .send(OutboundPacket::untracked(
                    make_packet_buffer(&payload),
                    false,
                    true,
                ))
                .await
                .unwrap();
        }
        let (_cancel_tx, cancel_rx) = watch::channel(false);
        let task = tokio::spawn(run_connection_task(
            params,
            ConnectionEventSink::Direct(events_tx),
            packets_rx,
            cancel_rx,
        ));
        // This is a byte-integrity test, including 4 MiB of debug-build AES and
        // per-byte assertions on a single-threaded runtime. Allow slower Android
        // hosts to finish; the separate backpressure test checks reply latency.
        tokio::time::timeout(Duration::from_secs(30), async {
            let mut replies = 0;
            while let Some(event) = events_rx.recv().await {
                if let ConnectionEvent::Packet { buffer, .. } = event {
                    assert_eq!(buffer.as_bytes(), &[replies, 1, 2, 3]);
                    replies += 1;
                }
            }
            assert_eq!(replies, 4);
            task.await.unwrap();
            server.await.unwrap();
        })
        .await
        .expect("full duplex upload must finish without dropped or repeated bytes");
    }

    #[tokio::test]
    async fn socks5_incomplete_address_tail_times_out() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let (release_tx, release_rx) = oneshot::channel::<()>();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut greeting = [0; 4];
            socket.read_exact(&mut greeting).await.unwrap();
            socket.write_all(&[5, 0]).await.unwrap();
            let mut request = [0; 10];
            socket.read_exact(&mut request).await.unwrap();
            // Valid CONNECT header, but the proxy never sends its domain length.
            socket.write_all(&[5, 0, 0, 3]).await.unwrap();
            let _ = release_rx.await;
        });
        let mut stream = TcpStream::connect(address).await.unwrap();
        let result = tokio::time::timeout(
            Duration::from_secs(2),
            socks5_handshake(
                &mut stream,
                &proxy(address.port()),
                "127.0.0.1",
                443,
                Duration::from_millis(100),
            ),
        )
        .await
        .expect("handshake must not hang on a partial reply");
        assert!(matches!(result, Err(TgNetError::Io(message)) if message.contains("timeout")));
        let _ = release_tx.send(());
        server.await.unwrap();
    }

    #[tokio::test]
    async fn socks5_rejects_invalid_version() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut greeting = [0; 4];
            socket.read_exact(&mut greeting).await.unwrap();
            socket.write_all(&[4, 0]).await.unwrap();
        });
        let mut stream = TcpStream::connect(address).await.unwrap();
        assert!(
            matches!(socks5_handshake(&mut stream, &proxy(address.port()), "127.0.0.1", 443, Duration::from_secs(1)).await,
            Err(TgNetError::Protocol(message)) if message.contains("version"))
        );
        server.await.unwrap();
    }

    #[tokio::test]
    async fn reply_is_received_while_large_upload_is_backpressured() {
        // Restrict the peer's receive window rather than relying on a platform's
        // default socket buffers to backpressure eight queued megabyte packets.
        let socket = TcpSocket::new_v4().unwrap();
        socket.set_recv_buffer_size(1024).unwrap();
        socket.bind("127.0.0.1:0".parse().unwrap()).unwrap();
        let listener = socket.listen(1).unwrap();
        let address = listener.local_addr().unwrap();
        let (release_tx, release_rx) = oneshot::channel::<()>();
        let (ready_tx, ready_rx) = oneshot::channel::<()>();
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut init = [0; 64];
            socket.read_exact(&mut init).await.unwrap();
            let reversed: Vec<u8> = init[8..56].iter().rev().copied().collect();
            let mut cipher = super::super::transport::Aes256CtrStream::new(
                reversed[..32].try_into().unwrap(),
                reversed[32..].try_into().unwrap(),
            );
            let mut reply = [1, b'P', b'O', b'N', b'G'];
            cipher.apply_keystream(&mut reply);
            socket.write_all(&reply).await.unwrap();
            let _ = ready_tx.send(());
            // Stop reading: the upload cannot finish until the reply is dispatched.
            let _ = release_rx.await;
        });
        let params = ConnectParams {
            dc_id: 2,
            // Media sockets use a bounded 256 KiB send buffer, below the packet.
            connection_type: ConnectionType::Download,
            connection_num: 0,
            generation: 1,
            target_ip: "127.0.0.1".into(),
            target_port: address.port(),
            dc_secret: Vec::new(),
            test_backend: false,
            network_type: 1,
            current_time_sec: 1700000000,
            timeout_secs: 4,
            proxy: None,
        };
        let (events_tx, mut events_rx) = mpsc::channel(64);
        let (packets_tx, packets_rx) = mpsc::channel(16);
        packets_tx
            .send(OutboundPacket::untracked(
                make_packet_buffer(&vec![0; 1024 * 1024]),
                false,
                true,
            ))
            .await
            .unwrap();
        let (cancel_tx, cancel_rx) = watch::channel(false);
        let task = tokio::spawn(run_connection_task(
            params,
            ConnectionEventSink::Direct(events_tx),
            packets_rx,
            cancel_rx,
        ));
        // Start the latency deadline after the first encryption/connect work.
        // There is only one batch, so debug AES on a single-thread Android host
        // cannot consume this deadline while encoding additional queued uploads.
        let setup = tokio::time::timeout(Duration::from_secs(30), ready_rx).await;
        let received = if matches!(setup, Ok(Ok(()))) {
            tokio::time::timeout(Duration::from_secs(5), async {
                while let Some(event) = events_rx.recv().await {
                    if let ConnectionEvent::Packet { buffer, .. } = event {
                        assert_eq!(buffer.as_bytes(), b"PONG");
                        return true;
                    }
                }
                false
            })
            .await
        } else {
            // Release and join both tasks on setup failure as well.
            Ok(false)
        };
        let _ = cancel_tx.send(true);
        // Keep the peer blocked until the socket exits on cancellation alone.
        tokio::time::timeout(Duration::from_secs(2), task)
            .await
            .expect("cancellation must interrupt a backpressured writer")
            .unwrap();
        let _ = release_tx.send(());
        tokio::time::timeout(Duration::from_secs(2), server)
            .await
            .expect("peer must exit after release")
            .unwrap();
        while let Ok(event) = events_rx.try_recv() {
            assert!(!matches!(event, ConnectionEvent::Disconnected { .. }));
        }
        assert!(matches!(setup, Ok(Ok(()))), "upload test setup did not reach the reply handshake");
        assert!(received.expect("upload must not block reading the reply"));
    }

    #[test]
    fn outbound_byte_budget_caps_bulk_uploads_and_reserves_control_headroom() {
        let mut conn = Connection::new(2, ConnectionType::Upload, 0);
        // Packet count capacity is generous (64), byte budget is tight (256 KiB, 64 KiB reserve).
        let mut rx = conn.test_outbound_queue_with_budget(64, 256 * 1024, 64 * 1024);

        let bulk_chunk = vec![1u8; 96 * 1024];
        // Two 96 KiB chunks fit inside the 192 KiB bulk ceiling.
        assert!(conn.send_packet(make_packet_buffer(&bulk_chunk), false, true));
        assert!(conn.send_packet(make_packet_buffer(&bulk_chunk), false, true));
        assert_eq!(conn.queued_bytes(), 192 * 1024);

        // Third bulk chunk exceeds bulk ceiling even though 62 packet slots remain free.
        assert!(!conn.send_packet(make_packet_buffer(&bulk_chunk), false, true));
        assert_eq!(conn.queued_bytes(), 192 * 1024);

        // Small control packets (<= 4 KiB) still succeed inside the reserved 64 KiB headroom.
        let control = vec![2u8; 1024];
        assert!(conn.send_packet(make_packet_buffer(&control), false, false));
        assert_eq!(conn.queued_bytes(), 192 * 1024 + 1024);

        // Dequeueing and dropping releases every byte via RAII.
        let first = rx.try_recv().unwrap();
        assert_eq!(conn.queued_bytes(), 192 * 1024 + 1024);
        drop(first);
        assert_eq!(conn.queued_bytes(), 96 * 1024 + 1024);

        // Now another bulk chunk fits again.
        assert!(conn.send_packet(make_packet_buffer(&vec![3u8; 64 * 1024]), false, true));
        drop(rx);
        assert_eq!(conn.queued_bytes(), 0);
    }

    #[test]
    fn outbound_byte_budget_allows_single_oversized_packet_on_empty_queue() {
        let mut conn = Connection::new(2, ConnectionType::Upload, 0);
        let rx = conn.test_outbound_queue_with_budget(8, 64 * 1024, 16 * 1024);

        let large = vec![9u8; 128 * 1024];
        assert!(conn.send_packet(make_packet_buffer(&large), false, true));
        assert_eq!(conn.queued_bytes(), 128 * 1024);

        // Second packet is rejected while the oversized one occupies the queue.
        assert!(!conn.send_packet(make_packet_buffer(&vec![8u8; 512]), false, false));
        drop(rx);
        assert_eq!(conn.queued_bytes(), 0);
    }

    #[test]
    fn outbound_byte_budget_releases_on_closed_receiver() {
        let mut conn = Connection::new(2, ConnectionType::Generic, 0);
        let rx = conn.test_outbound_queue_with_budget(8, 64 * 1024, 16 * 1024);
        drop(rx);

        assert!(!conn.send_packet(make_packet_buffer(&vec![4u8; 2048]), false, false));
        assert_eq!(conn.queued_bytes(), 0);
        assert!(conn.is_disconnected());
    }
}
