//! Core async `ConnectionsManager` engine mirrored from
//! `TMessagesProj/jni/tgnet/ConnectionsManager.cpp` (4,070 lines).
//!
//! Each account (`0..MAX_ACCOUNT_COUNT`) owns a single-writer actor task inside
//! `tgnet_runtime()`, while fast read getters (`getCurrentTime*`, `getConnectionState`,
//! `getCurrentDatacenterId`, `getCurrentAuthKeyId`, `isTestBackend`) read lock-free atomics.

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicI64, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use rand::RngCore;
use tokio::sync::mpsc;

use super::api_scheme::{
    AuthAuthorization, TlAccountRegisterDevice, TlAuthExportAuthorization,
    TlAuthExportedAuthorization, TlAuthImportAuthorization, TlBool, TlCdnConfig, TlConfig,
};
use super::buffers::{BuffersStorage, NativeByteBuffer, PooledBuffer, TlObject};
use super::config::Config;
use super::connection::{
    tgnet_runtime, ConnectParams, ConnectionEvent, ConnectionEventSink, ProxyConfig,
    TaggedConnectionEvent, TcpConnectionState,
};
use super::datacenter::{decode_simple_config, Datacenter};
use super::defines::{
    char2int, request_flag, tcp_address_flag, ConnectionState, ConnectionType,
    DownloadRequestBudget, HandshakeType, TcpAddress, CONNECTION_BACKGROUND_KEEP_TIME,
    DC_UPDATE_TIME, DEFAULT_DATACENTER_ID, MAX_ACCOUNT_COUNT, NETWORK_TYPE_WIFI, PFS_ENABLED,
    PROXY_CONNECTIONS_COUNT, USE_IPV4_IPV6_RANDOM, USE_IPV4_ONLY,
    USE_IPV6_ONLY,
};
use super::handshake::{
    CdnKeyStore, HandshakeStage, HandshakeStateMachine, HandshakeStepAction,
};
use super::mtproto_scheme::{
    deserialize_server_message, BadMsgNotification, IpPort, MsgDetailedInfo,
    ParsedMtprotoObject, TlDestroySession, TlError, TlFutureSalt, TlGetFutureSalts,
    TlGzipPacked, TlInputClientProxy, TlJsonObjectValue, TlMessageHeader, TlMsgResendReq,
    TlMsgsAck, TlPing, TlPingDelayDisconnect, TlResPq, TlRpcDropAnswer,
    JsonValue, ServerDhParams, SetClientDhParamsAnswer,
};
use super::request::{
    InternalRequestKind, JavaRequestLease, JavaRequestUsage, ProxyCheckInfo, Request, RequestCallback, RpcPayload,
};
use super::TgNetError;

const CONFIG_VERSION: u32 = 5;
const MAX_CAPTCHA_CHECKS: i32 = 5;
const MAX_GENERAL_REQUESTS: usize = 60 * 8;
const MAX_DOWNLOAD_REQUESTS_CANCELS: usize = 24 * 2;
const MAX_DOWNLOAD_REQUESTS_PREMIUM: usize = 32 * 4;
const MAX_DOWNLOAD_REQUESTS: usize = 16 * 4;
const MAX_UPLOAD_REQUESTS: usize = 10 * 4;
const RPC_SLOT_IDLE_MS: i64 = 60_000;
const HANDSHAKE_RESPONSE_TIMEOUT_MS: i64 = 30_000;
const MAX_QUEUED_PROXY_CHECKS: usize = 256;
const PROXY_QUEUE_TIMEOUT_MS: i64 = 60_000;
const PROXY_CHECK_TIMEOUT_MS: i64 = 15_000;

/// Delegate interface bridging `ConnectionsManager` events out to Android JNI (or test mocks).
pub trait ConnectionsManagerDelegate: Send + Sync {
    fn on_update(&self, instance_num: i32);
    fn on_session_created(&self, instance_num: i32);
    fn on_connection_state_changed(&self, state: ConnectionState, instance_num: i32);
    fn on_unparsed_message_received(
        &self,
        req_message_id: i64,
        buffer: PooledBuffer,
        connection_type: u32,
        instance_num: i32,
    );
    fn on_logout(&self, instance_num: i32);
    fn on_update_config(&self, config: &TlConfig, instance_num: i32);
    fn on_internal_push_received(&self, instance_num: i32);
    fn on_bytes_sent(&self, amount: i32, network_type: i32, instance_num: i32);
    fn on_bytes_received(&self, amount: i32, network_type: i32, instance_num: i32);
    fn on_request_new_server_ip_and_port(&self, second: i32, instance_num: i32);
    fn on_proxy_error(&self, instance_num: i32);
    fn get_host_by_name(&self, domain: &str, instance_num: i32, address_token: i64);
    fn get_init_flags(&self, instance_num: i32) -> i32;
    fn on_premium_flood_wait(&self, instance_num: i32, request_token: i32, is_upload: bool);
    fn on_integrity_check_classic(
        &self,
        instance_num: i32,
        request_token: i32,
        project: &str,
        nonce: &str,
    );
    fn on_captcha_check(
        &self,
        instance_num: i32,
        request_token: i32,
        generation: i32,
        action: &str,
        key_id: &str,
    );
    fn on_request_complete(
        &self,
        instance_num: i32,
        token: i32,
        response: Option<PooledBuffer>,
        error_code: i32,
        error_text: Option<&str>,
        network_type: i32,
        timestamp: i64,
        request_msg_id: i64,
        dc_id: i32,
    );
    fn on_request_quick_ack(&self, instance_num: i32, token: i32);
    fn on_request_write_to_socket(&self, instance_num: i32, token: i32);
    fn on_request_clear(&self, instance_num: i32, token: i32, time: bool);
    fn on_proxy_check_result(&self, callback_id: u64, request_time: i64);
}

pub struct AtomicManagerSnapshot {
    pub test_backend: AtomicBool,
    pub time_difference: AtomicI32,
    pub current_ping_time_live: AtomicI32,
    pub current_datacenter_id: AtomicU32,
    pub current_auth_key_id: AtomicI64,
    pub connection_state: AtomicI32,
    pub start_monotonic: Instant,
}

impl Default for AtomicManagerSnapshot {
    fn default() -> Self {
        Self {
            test_backend: AtomicBool::new(false),
            time_difference: AtomicI32::new(0),
            current_ping_time_live: AtomicI32::new(0),
            current_datacenter_id: AtomicU32::new(DEFAULT_DATACENTER_ID),
            current_auth_key_id: AtomicI64::new(0),
            connection_state: AtomicI32::new(ConnectionState::Connecting as i32),
            start_monotonic: Instant::now(),
        }
    }
}

#[derive(Clone)]
pub struct InitParams {
    pub version: u32,
    pub layer: i32,
    pub api_id: i32,
    pub device_model: String,
    pub system_version: String,
    pub app_version: String,
    pub lang_code: String,
    pub system_lang_code: String,
    pub config_path: String,
    pub log_path: String,
    pub reg_id: String,
    pub cert_fingerprint: String,
    pub installer_id: String,
    pub package_id: String,
    pub timezone_offset: i32,
    pub user_id: i64,
    pub user_premium: bool,
    pub is_paused: bool,
    pub enable_push_connection: bool,
    pub has_network: bool,
    pub network_type: i32,
    pub performance_class: i32,
}

type TransportStats = [i64; 10];

enum ManagerCmd {
    TransportStats { token: i32, reply: std::sync::mpsc::SyncSender<TransportStats> },
    SetDelegate(Arc<dyn ConnectionsManagerDelegate>),
    Init(InitParams),
    SendJavaRequest {
        lease: JavaRequestLease,
        request_generation: u64,
        object_bytes: Vec<u8>,
        flags: u32,
        datacenter_id: u32,
        connection_type_raw: u32,
        immediate: bool,
        request_token: i32,
        download_size: u32,
    },
    CancelRequest {
        token: i32,
        notify_server: bool,
    },
    CleanUp {
        reset_keys: bool,
        datacenter_id: i32,
        request_generation: Option<u64>,
    },
    CancelRequestsForGuid(i32),
    BindRequestToGuid {
        request_token: i32,
        guid: i32,
    },
    ApplyDatacenterAddress {
        datacenter_id: u32,
        ip: String,
        port: i32,
    },
    SetProxySettings {
        address: String,
        port: u16,
        username: String,
        password: String,
        secret: String,
    },
    SetUserId(i64),
    SetUserPremium(bool),
    SwitchBackend(bool),
    PauseNetwork,
    ResumeNetwork(bool),
    UpdateDcSettings(u32, bool, bool),
    MoveToDatacenter(u32),
    SetIpStrategy(u8),
    SetNetworkAvailable {
        available: bool,
        network_type: i32,
        slow: bool,
    },
    SetPushConnectionEnabled(bool),
    SetLangCode(String),
    SetRegId(String),
    SetSystemLangCode(String),
    ApplyDnsConfig {
        data: Vec<u8>,
        phone: String,
        date: i32,
    },
    CheckProxy {
        address: String,
        port: u16,
        username: String,
        password: String,
        secret: String,
        ping_id: i64,
        callback_id: u64,
    },
    OnHostNameResolved {
        host: String,
        token: i64,
        ip: String,
    },
    DiscardConnection {
        dc_id: u32,
        connection_type: u32,
    },
    FailNotRunningRequest(i32),
    ReceivedIntegrityCheckClassic {
        request_token: i32,
        nonce: String,
        token: String,
    },
    ReceivedCaptchaResult {
        request_token: i32,
        generation: i32,
        token: String,
    },
}

type TaggedSocketEvent = TaggedConnectionEvent;

const ACTOR_CMD_CAPACITY: usize = 1024;
const ACTOR_SOCK_CAPACITY: usize = 2048;

#[derive(Default)]
struct CommandAdmission {
    overflow: VecDeque<ManagerCmd>,
    draining: bool,
    pending_sends: HashSet<i32>,
    accepted_java_requests: i64,
    request_usage: Arc<Mutex<JavaRequestUsage>>,
}

/// Public thread-safe handle to a per-account async `ConnectionsManager` actor.
pub struct ConnectionsManagerHandle {
    pub instance_num: i32,
    pub snapshot: Arc<AtomicManagerSnapshot>,
    last_request_token: AtomicI32,
    last_ping_proxy_id: AtomicI32,
    request_generation: Arc<AtomicU64>,
    admission: Arc<Mutex<CommandAdmission>>,
    cmd_tx: mpsc::Sender<ManagerCmd>,
}

static INSTANCES: OnceLock<[OnceLock<Arc<ConnectionsManagerHandle>>; MAX_ACCOUNT_COUNT]> =
    OnceLock::new();

pub fn get_instance(mut instance_num: i32) -> Arc<ConnectionsManagerHandle> {
    if instance_num < 0 {
        instance_num = 0;
    } else if instance_num >= MAX_ACCOUNT_COUNT as i32 {
        instance_num = (MAX_ACCOUNT_COUNT - 1) as i32;
    }
    let table = INSTANCES.get_or_init(|| std::array::from_fn(|_| OnceLock::new()));
    let slot = &table[instance_num as usize];
    Arc::clone(slot.get_or_init(|| ConnectionsManagerHandle::spawn(instance_num)))
}

impl ConnectionsManagerHandle {
    pub fn spawn(instance_num: i32) -> Arc<Self> {
        let snapshot = Arc::new(AtomicManagerSnapshot::default());
        let (cmd_tx, cmd_rx) = mpsc::channel(ACTOR_CMD_CAPACITY);
        let (sock_tx, sock_rx) = mpsc::channel(ACTOR_SOCK_CAPACITY);
        let actor_snap = Arc::clone(&snapshot);
        let request_generation = Arc::new(AtomicU64::new(0));
        let actor_request_generation = Arc::clone(&request_generation);
        let admission = Arc::new(Mutex::new(CommandAdmission::default()));
        let actor_admission = Arc::clone(&admission);

        match tgnet_runtime() {
            Ok(runtime) => {
                runtime.spawn(async move {
                    let mut actor = ConnectionsManagerActor::new(
                        instance_num, actor_snap, sock_tx, actor_request_generation, actor_admission);
                    actor.run(cmd_rx, sock_rx).await;
                });
            }
            Err(error) => log::error!("Unable to start tgnet actor: {error}"),
        }

        Arc::new(Self {
            instance_num,
            snapshot,
            last_request_token: AtomicI32::new(50_000_000),
            last_ping_proxy_id: AtomicI32::new(2_000_000),
            request_generation,
            admission,
            cmd_tx,
        })
    }

    #[inline]
    fn send_cmd(&self, cmd: ManagerCmd) -> bool {
        let mut admission = self.admission.lock().unwrap();
        self.send_cmd_locked(cmd, &mut admission)
    }

    fn send_cmd_locked(&self, cmd: ManagerCmd, admission: &mut CommandAdmission) -> bool {
        if self.cmd_tx.is_closed() || (admission.overflow.len() >= ACTOR_CMD_CAPACITY
            && matches!(cmd, ManagerCmd::CheckProxy { .. } | ManagerCmd::SendJavaRequest { .. }))
        {
            return false;
        }
        let cmd = if admission.draining {
            cmd
        } else {
            match self.cmd_tx.try_send(cmd) {
                Ok(()) => return true,
                Err(mpsc::error::TrySendError::Full(cmd)) => cmd,
                Err(mpsc::error::TrySendError::Closed(_)) => return false,
            }
        };
        if admission.draining {
            admission.overflow.push_back(cmd);
            return true;
        }
        let Ok(runtime) = tgnet_runtime() else {
            return false;
        };
        admission.overflow.push_back(cmd);
        admission.draining = true;
        let tx = self.cmd_tx.clone();
        let shared = Arc::clone(&self.admission);
        // One FIFO drain preserves lifecycle order through channel saturation.
        runtime.spawn(async move {
            loop {
                let cmd = {
                    let mut state = shared.lock().unwrap();
                    match state.overflow.pop_front() {
                        Some(cmd) => cmd,
                        None => {
                            state.draining = false;
                            break;
                        }
                    }
                };
                if tx.send(cmd).await.is_err() {
                    let mut state = shared.lock().unwrap();
                    state.overflow.clear();
                    state.pending_sends.clear();
                    state.draining = false;
                    break;
                }
            }
        });
        true
    }

    pub fn current_time_millis(&self) -> i64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0)
    }

    pub fn current_time_monotonic_millis(&self) -> i64 {
        self.snapshot.start_monotonic.elapsed().as_millis() as i64
    }

    pub fn current_time(&self) -> i32 {
        (self.current_time_millis() / 1000) as i32
            + self.snapshot.time_difference.load(Ordering::Relaxed)
    }

    pub fn current_ping_time(&self) -> i32 {
        self.snapshot.current_ping_time_live.load(Ordering::Relaxed)
    }

    pub fn current_datacenter_id(&self) -> u32 {
        self.snapshot.current_datacenter_id.load(Ordering::Relaxed)
    }

    pub fn current_auth_key_id(&self) -> i64 {
        self.snapshot.current_auth_key_id.load(Ordering::Relaxed)
    }

    pub fn is_test_backend(&self) -> bool {
        self.snapshot.test_backend.load(Ordering::Relaxed)
    }

    pub fn time_difference(&self) -> i32 {
        self.snapshot.time_difference.load(Ordering::Relaxed)
    }

    pub fn connection_state(&self) -> i32 {
        self.snapshot.connection_state.load(Ordering::Relaxed)
    }

    /// Instrumentation only. Request a consistent actor snapshot without
    /// scanning queues on every packet. Never wait on a callback or UI thread.
    pub(super) fn transport_stats(&self, token: i32) -> Option<TransportStats> {
        let (reply, rx) = std::sync::mpsc::sync_channel(1);
        let admission = self.admission.lock().ok()?;
        // Diagnostics must never add to the overflow queue or jump a lifecycle command.
        if admission.draining {
            return None;
        }
        self.cmd_tx.try_send(ManagerCmd::TransportStats { token, reply }).ok()?;
        drop(admission);
        rx.recv_timeout(Duration::from_millis(750)).ok()
    }

    pub fn set_delegate(&self, delegate: Arc<dyn ConnectionsManagerDelegate>) {
        self.send_cmd(ManagerCmd::SetDelegate(delegate));
    }

    pub fn init(&self, params: InitParams) {
        self.send_cmd(ManagerCmd::Init(params));
    }

    pub fn send_java_request_checked(
        &self,
        object_bytes: Vec<u8>,
        flags: u32,
        datacenter_id: u32,
        connection_type_raw: u32,
        immediate: bool,
        mut request_token: i32,
        download_size: u32,
    ) -> Result<i32, &'static str> {
        // Push traffic and proxy probes use dedicated state machines. They
        // cannot complete an ordinary Java RPC or own its callback token.
        if matches!(ConnectionType::base_type(connection_type_raw),
            Some(ConnectionType::Push | ConnectionType::Proxy))
        {
            log::warn!(
                "tgnet acct={} send_java_request reject=bad_conn_type token={request_token} ct={connection_type_raw:#x}",
                self.instance_num
            );
            return Err("bad_conn_type");
        }
        if request_token == 0 {
            request_token = self.last_request_token.fetch_add(1, Ordering::Relaxed);
        }
        let mut admission = self.admission.lock().unwrap_or_else(|e| e.into_inner());
        let lease = match JavaRequestLease::reserve_with_reason(
            &admission.request_usage, request_token, object_bytes.len(), flags,
        ) {
            Ok(l) => l,
            Err(reason) => {
                log::warn!(
                    "tgnet acct={} send_java_request reject={reason} token={request_token} len={} flags={flags:#x} dc={datacenter_id} ct={connection_type_raw:#x}",
                    self.instance_num, object_bytes.len()
                );
                return Err(reason);
            }
        };
        if !self.send_cmd_locked(ManagerCmd::SendJavaRequest {
            lease,
            request_generation: self.request_generation.load(Ordering::Acquire),
            object_bytes,
            flags,
            datacenter_id,
            connection_type_raw,
            immediate,
            request_token,
            download_size,
        }, &mut admission) {
            let reason = if self.cmd_tx.is_closed() { "actor_closed" } else { "overflow_full" };
            log::warn!(
                "tgnet acct={} send_java_request reject={reason} token={request_token} overflow_len={} draining={} closed={} dc={datacenter_id} ct={connection_type_raw:#x}",
                self.instance_num, admission.overflow.len(), admission.draining, self.cmd_tx.is_closed()
            );
            return Err(reason);
        }
        // The actor takes this same lock before clearing the pending marker.
        admission.pending_sends.insert(request_token);
        admission.accepted_java_requests = admission.accepted_java_requests.saturating_add(1);
        Ok(request_token)
    }

    pub fn send_java_request(
        &self,
        object_bytes: Vec<u8>,
        flags: u32,
        datacenter_id: u32,
        connection_type_raw: u32,
        immediate: bool,
        request_token: i32,
        download_size: u32,
    ) -> i32 {
        self.send_java_request_checked(
            object_bytes,
            flags,
            datacenter_id,
            connection_type_raw,
            immediate,
            request_token,
            download_size,
        )
        .unwrap_or(0)
    }

    pub fn cancel_request(&self, token: i32, notify_server: bool) {
        if token != 0 {
            self.send_cmd(ManagerCmd::CancelRequest {
                token,
                notify_server,
            });
        }
    }

    pub fn clean_up(&self, reset_keys: bool, datacenter_id: i32) {
        let mut admission = self.admission.lock().unwrap();
        // Reserve the boundary before returning to Java or accepting a fresh send.
        let request_generation = (datacenter_id == -1).then(||
            self.request_generation.fetch_add(1, Ordering::AcqRel).wrapping_add(1));
        self.send_cmd_locked(ManagerCmd::CleanUp {
            reset_keys,
            datacenter_id,
            request_generation,
        }, &mut admission);
    }

    pub fn cancel_requests_for_guid(&self, guid: i32) {
        self.send_cmd(ManagerCmd::CancelRequestsForGuid(guid));
    }

    pub fn bind_request_to_guid(&self, request_token: i32, guid: i32) {
        self.send_cmd(ManagerCmd::BindRequestToGuid {
            request_token,
            guid,
        });
    }

    pub fn apply_datacenter_address(&self, datacenter_id: u32, ip: String, port: i32) {
        self.send_cmd(ManagerCmd::ApplyDatacenterAddress {
            datacenter_id,
            ip,
            port,
        });
    }

    pub fn set_proxy_settings(
        &self,
        address: String,
        port: u16,
        username: String,
        password: String,
        secret: String,
    ) {
        self.send_cmd(ManagerCmd::SetProxySettings {
            address,
            port,
            username,
            password,
            secret,
        });
    }

    pub fn set_user_id(&self, user_id: i64) {
        self.send_cmd(ManagerCmd::SetUserId(user_id));
    }

    pub fn set_user_premium(&self, premium: bool) {
        self.send_cmd(ManagerCmd::SetUserPremium(premium));
    }

    pub fn switch_backend(&self, restart: bool) {
        self.send_cmd(ManagerCmd::SwitchBackend(restart));
    }

    pub fn pause_network(&self) {
        self.send_cmd(ManagerCmd::PauseNetwork);
    }

    pub fn resume_network(&self, partial: bool) {
        self.send_cmd(ManagerCmd::ResumeNetwork(partial));
    }

    pub fn update_dc_settings(&self, dc_id: u32, workaround: bool, if_loading_try_again: bool) {
        self.send_cmd(ManagerCmd::UpdateDcSettings(
            dc_id,
            workaround,
            if_loading_try_again,
        ));
    }

    pub fn move_to_datacenter(&self, dc_id: u32) {
        self.send_cmd(ManagerCmd::MoveToDatacenter(dc_id));
    }

    pub fn set_ip_strategy(&self, strategy: u8) {
        self.send_cmd(ManagerCmd::SetIpStrategy(strategy));
    }

    pub fn set_network_available(&self, available: bool, network_type: i32, slow: bool) {
        self.send_cmd(ManagerCmd::SetNetworkAvailable {
            available,
            network_type,
            slow,
        });
    }

    pub fn set_push_connection_enabled(&self, enabled: bool) {
        self.send_cmd(ManagerCmd::SetPushConnectionEnabled(enabled));
    }

    pub fn set_lang_code(&self, lang_code: String) {
        self.send_cmd(ManagerCmd::SetLangCode(lang_code));
    }

    pub fn set_reg_id(&self, reg_id: String) {
        self.send_cmd(ManagerCmd::SetRegId(reg_id));
    }

    pub fn set_system_lang_code(&self, lang_code: String) {
        self.send_cmd(ManagerCmd::SetSystemLangCode(lang_code));
    }

    pub fn apply_dns_config(&self, data: Vec<u8>, phone: String, date: i32) {
        self.send_cmd(ManagerCmd::ApplyDnsConfig { data, phone, date });
    }

    pub fn check_proxy(
        &self,
        address: String,
        port: u16,
        username: String,
        password: String,
        secret: String,
        callback_id: u64,
    ) -> i64 {
        let ping_id = i64::from(self.last_ping_proxy_id.fetch_add(1, Ordering::Relaxed) + 1);
        if !self.send_cmd(ManagerCmd::CheckProxy {
            address,
            port,
            username,
            password,
            secret,
            ping_id,
            callback_id,
        }) {
            return 0;
        }
        ping_id
    }

    pub fn on_host_name_resolved(&self, host: String, token: i64, ip: String) {
        self.send_cmd(ManagerCmd::OnHostNameResolved { host, token, ip });
    }

    pub fn discard_connection(&self, dc_id: u32, connection_type: u32) {
        self.send_cmd(ManagerCmd::DiscardConnection {
            dc_id,
            connection_type,
        });
    }

    pub fn fail_not_running_request(&self, token: i32) {
        if token != 0 {
            self.send_cmd(ManagerCmd::FailNotRunningRequest(token));
        }
    }

    pub fn received_integrity_check_classic(
        &self,
        request_token: i32,
        nonce: String,
        token: String,
    ) {
        self.send_cmd(ManagerCmd::ReceivedIntegrityCheckClassic {
            request_token,
            nonce,
            token,
        });
    }

    pub fn received_captcha_result(&self, request_token: i32, generation: i32, token: String) {
        self.send_cmd(ManagerCmd::ReceivedCaptchaResult {
            request_token,
            generation,
            token,
        });
    }
}

struct ConnectionsManagerActor {
    instance_num: i32,
    snapshot: Arc<AtomicManagerSnapshot>,
    request_generation: Arc<AtomicU64>,
    active_request_generation: u64,
    admission: Arc<Mutex<CommandAdmission>>,
    sock_tx: mpsc::Sender<TaggedSocketEvent>,
    delegate: Option<Arc<dyn ConnectionsManagerDelegate>>,

    initialized: bool,
    config_path: String,
    cdn_keys: CdnKeyStore,
    datacenters: BTreeMap<u32, Datacenter>,
    last_rpc_progress: HashMap<(u32, ConnectionType, u8), i64>,
    rpc_recovery_barrier: Option<usize>,
    socket_generation: u32,

    ping_time: i32,
    ping_time_ms: i64,
    test_backend: bool,
    client_blocked: bool,
    last_init_system_langcode: String,
    next_internal_token: i32,
    current_datacenter_id: u32,
    moving_to_datacenter_id: u32,
    push_session_id: i64,
    current_ping_time: i32,
    current_ping_time_live: i32,
    registering_for_push: bool,
    last_push_ping_time: i64,
    next_ping_time_offset: i64,
    pending_push_ping: Option<i64>,
    // Latest generic ping ID and time of the first unanswered ping.
    pending_ping: Option<(i64, i64)>,
    updating_dc_settings: bool,
    updating_dc_settings_again: bool,
    updating_dc_settings_workaround: bool,
    disconnect_timeout_amount: i32,
    requesting_second_address_by_tls_mismatch: bool,
    requesting_second_address: i32,
    updating_dc_start_time: i32,
    last_dc_update_time: i32,
    last_ping_time: i64,
    network_paused: bool,
    next_sleep_timeout: i64,
    last_pause_time: i64,
    last_monotonic_pause_time: i64,
    last_system_pause_time: i32,
    connection_state: ConnectionState,
    moving_authorization: Option<Vec<u8>>,
    sessions_to_destroy: Vec<i64>,
    last_destroy_session_request_time: i32,

    requests_by_guids: HashMap<i32, Vec<i32>>,
    guids_by_requests: HashMap<i32, i32>,
    resend_requests: HashMap<i64, i64>,
    requesting_salts_for_dc: Vec<u32>,
    tokens_to_be_cancelled: HashSet<i32>,
    waiting_login_requests: Vec<Request>,
    requests_queue: Vec<Request>,
    running_requests: Vec<Request>,

    proxy_user: String,
    proxy_password: String,
    proxy_address: String,
    proxy_secret: Vec<u8>,
    proxy_port: u16,
    proxy_check_queue: VecDeque<ProxyCheckInfo>,
    proxy_active_checks: Vec<ProxyCheckInfo>,

    pending_host_resolves: HashMap<i64, (String, tokio::sync::oneshot::Sender<Option<String>>)>,
    next_host_resolve_token: i64,

    time_difference: i32,
    last_outgoing_message_id: i64,
    network_available: bool,
    network_slow: bool,
    ip_strategy: i32,
    last_protocol_is_ipv6: bool,
    last_protocol_useful_data: bool,
    last_ping_id: i64,
    last_invoke_after_message_id: i64,
    // A retry of the same message must serialize the original dependency,
    // even after another ordered request has entered the queue.
    invoke_after_by_token: HashMap<i32, (i64, i64)>,

    current_network_type: i32,
    current_version: u32,
    current_layer: i32,
    current_api_id: i32,
    current_device_model: String,
    current_system_version: String,
    current_app_version: String,
    current_lang_code: String,
    current_reg_id: String,
    cert_fingerprint: String,
    installer: String,
    package: String,
    current_device_timezone: i32,
    current_system_lang_code: String,
    current_user_id: i64,
    current_user_premium: bool,
    registered_for_internal_push: bool,
    push_connection_enabled: bool,
    current_performance_class: i32,
    loading_cdn_keys: bool,
    cdn_waiting_dcs: Vec<u32>,
}

impl ConnectionsManagerActor {
    fn new(
        instance_num: i32,
        snapshot: Arc<AtomicManagerSnapshot>,
        sock_tx: mpsc::Sender<TaggedSocketEvent>,
        request_generation: Arc<AtomicU64>,
        admission: Arc<Mutex<CommandAdmission>>,
    ) -> Self {
        Self {
            instance_num,
            snapshot,
            request_generation,
            active_request_generation: 0,
            admission,
            sock_tx,
            delegate: None,
            initialized: false,
            config_path: String::new(),
            cdn_keys: CdnKeyStore::default(),
            datacenters: BTreeMap::new(),
            last_rpc_progress: HashMap::new(),
            rpc_recovery_barrier: None,
            socket_generation: 0,
            ping_time: 0,
            ping_time_ms: 0,
            test_backend: false,
            client_blocked: true,
            last_init_system_langcode: String::new(),
            next_internal_token: 100_000_000,
            current_datacenter_id: 0,
            moving_to_datacenter_id: DEFAULT_DATACENTER_ID,
            push_session_id: 0,
            current_ping_time: 0,
            current_ping_time_live: 0,
            registering_for_push: false,
            last_push_ping_time: 0,
            next_ping_time_offset: 60_000 * 3,
            pending_push_ping: None,
            pending_ping: None,
            updating_dc_settings: false,
            updating_dc_settings_again: false,
            updating_dc_settings_workaround: false,
            disconnect_timeout_amount: 0,
            requesting_second_address_by_tls_mismatch: false,
            requesting_second_address: 0,
            updating_dc_start_time: 0,
            last_dc_update_time: 0,
            last_ping_time: 0,
            network_paused: false,
            next_sleep_timeout: CONNECTION_BACKGROUND_KEEP_TIME,
            last_pause_time: 0,
            last_monotonic_pause_time: 0,
            last_system_pause_time: 0,
            connection_state: ConnectionState::Connecting,
            moving_authorization: None,
            sessions_to_destroy: Vec::new(),
            last_destroy_session_request_time: 0,
            requests_by_guids: HashMap::new(),
            guids_by_requests: HashMap::new(),
            resend_requests: HashMap::new(),
            requesting_salts_for_dc: Vec::new(),
            tokens_to_be_cancelled: HashSet::new(),
            waiting_login_requests: Vec::new(),
            requests_queue: Vec::new(),
            running_requests: Vec::new(),
            proxy_user: String::new(),
            proxy_password: String::new(),
            proxy_address: String::new(),
            proxy_secret: Vec::new(),
            proxy_port: 1080,
            proxy_check_queue: VecDeque::new(),
            proxy_active_checks: Vec::new(),
            pending_host_resolves: HashMap::new(),
            next_host_resolve_token: 1,
            time_difference: 0,
            last_outgoing_message_id: 0,
            network_available: true,
            network_slow: false,
            ip_strategy: USE_IPV4_ONLY,
            last_protocol_is_ipv6: false,
            last_protocol_useful_data: false,
            last_ping_id: 0,
            last_invoke_after_message_id: 0,
            invoke_after_by_token: HashMap::new(),
            current_network_type: NETWORK_TYPE_WIFI,
            current_version: 1,
            current_layer: 34,
            current_api_id: 6,
            current_device_model: String::new(),
            current_system_version: String::new(),
            current_app_version: String::new(),
            current_lang_code: String::new(),
            current_reg_id: String::new(),
            cert_fingerprint: String::new(),
            installer: String::new(),
            package: String::new(),
            current_device_timezone: 0,
            current_system_lang_code: String::new(),
            current_user_id: 0,
            current_user_premium: false,
            registered_for_internal_push: false,
            push_connection_enabled: true,
            current_performance_class: -1,
            loading_cdn_keys: false,
            cdn_waiting_dcs: Vec::new(),
        }
    }

    async fn run(
        &mut self,
        mut cmd_rx: mpsc::Receiver<ManagerCmd>,
        mut sock_rx: mpsc::Receiver<TaggedSocketEvent>,
    ) {
        let mut tick = tokio::time::interval(Duration::from_millis(1000));
        tick.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

        loop {
            tokio::select! {
                // Commands, socket replies and retry timers must all make progress
                // while Java continuously queues upload/download work.
                maybe_cmd = cmd_rx.recv() => {
                    let Some(cmd) = maybe_cmd else { break; };
                    self.handle_command_batch(cmd, &mut cmd_rx);
                    self.sync_snapshot();
                }
                maybe_sock = sock_rx.recv() => {
                    let Some(ev) = maybe_sock else { continue; };
                    self.handle_socket_event(ev);
                    for _ in 0..64 {
                        match sock_rx.try_recv() {
                            Ok(more) => self.handle_socket_event(more),
                            Err(_) => break,
                        }
                    }
                    self.sync_snapshot();
                }
                _ = tick.tick() => {
                    if self.initialized {
                        self.on_periodic_tick();
                        self.sync_snapshot();
                    }
                }
            }
        }
    }

    fn handle_command_batch(&mut self, first: ManagerCmd, commands: &mut mpsc::Receiver<ManagerCmd>) {
        // One queue scan per burst of immediate Java sends. Flush before every
        // other command so cancellation, deferred sends and network switches
        // retain their old ordering. Do not wait for a batch to fill.
        let mut first = Some(first);
        let mut pending_flush = false;
        let mut payload_bytes = 0usize;
        for _ in 0..=64 {
            let Some(mut cmd) = first.take().or_else(|| commands.try_recv().ok()) else { break };
            let immediate = match &mut cmd {
                ManagerCmd::SendJavaRequest { object_bytes, immediate, .. } => {
                    payload_bytes = payload_bytes.saturating_add(object_bytes.len());
                    std::mem::take(immediate)
                }
                _ => false,
            };
            if !immediate && pending_flush {
                self.process_request_queue(0, 0, None);
                pending_flush = false;
            }
            let queued = self.requests_queue.len();
            self.handle_cmd(cmd);
            pending_flush |= immediate && self.network_available && self.requests_queue.len() > queued;
            // Give socket replies and timers a turn even with large uploads.
            if payload_bytes >= 2 * 1024 * 1024 {
                break;
            }
        }
        if pending_flush {
            self.process_request_queue(0, 0, None);
        }
    }

    fn sync_snapshot(&self) {
        self.snapshot.test_backend.store(self.test_backend, Ordering::Relaxed);
        self.snapshot.time_difference.store(self.time_difference, Ordering::Relaxed);
        self.snapshot
            .current_ping_time_live
            .store(self.current_ping_time_live, Ordering::Relaxed);
        self.snapshot
            .connection_state
            .store(self.connection_state as i32, Ordering::Relaxed);
        let dc_id = if self.current_datacenter_id != 0 {
            self.current_datacenter_id
        } else {
            DEFAULT_DATACENTER_ID
        };
        let key_id = self
            .datacenters
            .get(&self.current_datacenter_id)
            .map_or(0, |dc| dc.auth_key_perm_id);
        self.snapshot.current_datacenter_id.store(dc_id, Ordering::Relaxed);
        self.snapshot.current_auth_key_id.store(key_id, Ordering::Relaxed);
    }

    fn now_millis(&self) -> i64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0)
    }

    fn now_monotonic_millis(&self) -> i64 {
        self.snapshot.start_monotonic.elapsed().as_millis() as i64
    }

    fn sanitize_time_difference(&self, candidate: i32) -> i32 {
        sanitize_time_diff_secs(self.now_millis() / 1000, candidate)
    }

    fn set_time_difference_checked(&mut self, candidate: i32) {
        let sys_now = self.now_millis() / 1000;
        let checked = sanitize_time_diff_secs(sys_now, candidate);
        if checked == candidate || candidate == 0 {
            self.time_difference = checked;
        }
    }

    fn current_time(&self) -> i32 {
        let sys_now = (self.now_millis() / 1000) as i32;
        let t = sys_now.saturating_add(self.time_difference);
        if sys_now >= 1_600_000_000 && t < 1_600_000_000 {
            sys_now
        } else {
            t
        }
    }

    fn generate_message_id(&mut self) -> i64 {
        let mut msg_id = (((self.now_millis() as f64) + (self.time_difference as f64) * 1000.0)
            * 4_294_967_296.0
            / 1000.0) as i64;
        if msg_id <= self.last_outgoing_message_id {
            msg_id = self.last_outgoing_message_id + 1;
        }
        while msg_id % 4 != 0 {
            msg_id += 1;
        }
        self.last_outgoing_message_id = msg_id;
        msg_id
    }

    fn alloc_internal_token(&mut self) -> i32 {
        self.next_internal_token += 1;
        self.next_internal_token
    }

    fn transport_stats(&self, token: i32) -> TransportStats {
        let (accepted, live, leased) = {
            let admission = self.admission.lock().unwrap_or_else(|e| e.into_inner());
            let usage = admission.request_usage.lock().unwrap_or_else(|e| e.into_inner());
            let (live, leased) = usage.diagnostics(token);
            (admission.accepted_java_requests, live, leased)
        };
        let contains = |requests: &[Request]| {
            requests.iter().any(|r| r.request_token == token && r.java_lease.is_some())
        };
        // Per-token bits distinguish an outstanding lease from its queue. The
        // actor may still be draining sends accepted from another Java thread.
        let token_state = i64::from(leased)
            | (i64::from(contains(&self.requests_queue)) << 1)
            | (i64::from(contains(&self.running_requests)) << 2)
            | (i64::from(contains(&self.waiting_login_requests)) << 3);
        let retries = self.datacenters.values().flat_map(|dc| dc.connections.iter_all())
            .filter(|c| c.reconnect_at_ms.is_some()).count();
        [
            i64::from(self.network_available), i64::from(self.current_network_type),
            i64::from(self.socket_generation), accepted, live, token_state,
            self.requests_queue.len() as i64, self.running_requests.len() as i64,
            self.waiting_login_requests.len() as i64, retries as i64,
        ]
    }

    fn handle_cmd(&mut self, cmd: ManagerCmd) {
        match cmd {
            ManagerCmd::TransportStats { token, reply } => {
                let _ = reply.try_send(self.transport_stats(token));
            }
            ManagerCmd::SetDelegate(d) => self.delegate = Some(d),
            ManagerCmd::Init(p) => self.init(p),
            ManagerCmd::SendJavaRequest {
                lease,
                request_generation,
                object_bytes,
                flags,
                datacenter_id,
                connection_type_raw,
                immediate,
                request_token,
                download_size,
            } => {
                self.admission.lock().unwrap().pending_sends.remove(&request_token);
                if self.tokens_to_be_cancelled.remove(&request_token) {
                    self.remove_request_from_guid(request_token);
                    if let Some(ref d) = self.delegate {
                        d.on_request_clear(self.instance_num, request_token, true);
                    }
                    return;
                }
                // Overflow delivery may cross a full cleanup. Complete old
                // login-required commands instead of admitting them to a new user.
                if request_generation != self.active_request_generation
                    && (flags & request_flag::WITHOUT_LOGIN) == 0
                {
                    self.remove_request_from_guid(request_token);
                    if let Some(ref d) = self.delegate {
                        d.on_request_complete(self.instance_num, request_token, None,
                            -1000, Some(""), 0, 0, 0, self.resolve_dc_id(datacenter_id) as i32);
                    }
                    return;
                }
                self.enqueue_request(
                    RpcPayload::ApiRaw(object_bytes),
                    RequestCallback::Java {
                        on_complete: true,
                        on_quick_ack: (flags & request_flag::NEED_QUICK_ACK) != 0,
                        on_write_to_socket: true,
                    },
                    flags,
                    datacenter_id,
                    connection_type_raw,
                    immediate,
                    request_token,
                    download_size,
                    Some(lease),
                );
            }
            ManagerCmd::CancelRequest {
                token,
                notify_server,
            } => {
                self.cancel_request_internal(token, 0, notify_server, true);
            }
            ManagerCmd::CleanUp {
                reset_keys,
                datacenter_id,
                request_generation,
            } => self.clean_up_generation(reset_keys, datacenter_id, request_generation),
            ManagerCmd::CancelRequestsForGuid(guid) => self.cancel_requests_for_guid(guid),
            ManagerCmd::BindRequestToGuid {
                request_token,
                guid,
            } => {
                self.requests_by_guids
                    .entry(guid)
                    .or_default()
                    .push(request_token);
                self.guids_by_requests.insert(request_token, guid);
            }
            ManagerCmd::ApplyDatacenterAddress {
                datacenter_id,
                ip,
                port,
            } => {
                let mut save = false;
                let mut is_hs = false;
                if let Some(dc) = self.datacenters.get_mut(&datacenter_id) {
                    dc.connections.iter_all_mut().for_each(|c| c.suspend(false));
                    dc.replace_addresses(vec![TcpAddress::new(ip, port, 0, "")], 0);
                    dc.reset_address_and_port_num();
                    is_hs = dc.is_handshaking_any();
                    save = true;
                }
                if save {
                    self.save_config();
                    if is_hs {
                        self.begin_handshake(datacenter_id, HandshakeType::Current, true);
                    }
                    self.update_dc_settings(datacenter_id, false, false);
                }
            }
            ManagerCmd::SetProxySettings {
                address,
                port,
                username,
                password,
                secret,
            } => self.set_proxy_settings(address, port, username, password, &secret),
            ManagerCmd::SetUserId(user_id) => self.set_user_id(user_id),
            ManagerCmd::SetUserPremium(premium) => self.current_user_premium = premium,
            ManagerCmd::SwitchBackend(restart) => {
                self.abort_proxy_checks();
                self.pending_host_resolves.clear();
                self.current_datacenter_id = 1;
                self.test_backend = !self.test_backend;
                self.datacenters.clear();
                self.last_rpc_progress.clear();
                self.init_datacenters();
                self.save_config();
                if restart {
                    std::process::exit(1);
                }
            }
            ManagerCmd::PauseNetwork => {
                if self.last_pause_time == 0 {
                    let mono = self.now_monotonic_millis();
                    self.last_monotonic_pause_time = mono;
                    self.last_pause_time = mono;
                    self.last_system_pause_time = self.current_time();
                    self.save_config();
                }
            }
            ManagerCmd::ResumeNetwork(partial) => self.resume_network(partial),
            ManagerCmd::UpdateDcSettings(dc_id, workaround, if_loading) => {
                self.update_dc_settings(dc_id, workaround, if_loading);
            }
            ManagerCmd::MoveToDatacenter(dc_id) => self.move_to_datacenter(dc_id),
            ManagerCmd::SetIpStrategy(val) => {
                self.last_protocol_useful_data = false;
                self.ip_strategy = i32::from(val);
            }
            ManagerCmd::SetNetworkAvailable {
                available,
                network_type,
                slow,
            } => self.set_network_available(available, network_type, slow),
            ManagerCmd::SetPushConnectionEnabled(enabled) => {
                self.push_connection_enabled = enabled;
                if !enabled {
                    self.pending_push_ping = None;
                    if let Some(dc) = self.datacenters.get_mut(&self.current_datacenter_id) {
                        if let Some(c) = dc.connections.push.as_mut() {
                            c.suspend(false);
                        }
                    }
                } else if let Some(dc) = self.datacenters.get_mut(&self.current_datacenter_id) {
                    if let Some(c) = dc.connections.get_or_create(self.current_datacenter_id, ConnectionType::Push, 0) {
                        c.session.set_session_id(self.push_session_id);
                    }
                    self.send_ping(self.current_datacenter_id, true);
                }
            }
            ManagerCmd::SetLangCode(lang) => {
                if self.current_lang_code != lang {
                    self.current_lang_code = lang;
                    for dc in self.datacenters.values_mut() {
                        dc.last_init_version = 0;
                        dc.last_init_media_version = 0;
                    }
                    self.save_config();
                }
            }
            ManagerCmd::SetRegId(reg_id) => {
                if self.current_reg_id != reg_id {
                    self.current_reg_id = reg_id;
                    for dc in self.datacenters.values_mut() {
                        dc.last_init_version = 0;
                        dc.last_init_media_version = 0;
                    }
                    self.update_dc_settings(0, false, true);
                    self.save_config();
                }
            }
            ManagerCmd::SetSystemLangCode(lang) => {
                if self.current_system_lang_code != lang {
                    self.last_init_system_langcode = lang.clone();
                    self.current_system_lang_code = lang;
                    for dc in self.datacenters.values_mut() {
                        dc.last_init_version = 0;
                        dc.last_init_media_version = 0;
                    }
                    self.save_config();
                    self.update_dc_settings(0, false, false);
                }
            }
            ManagerCmd::ApplyDnsConfig { data, phone, date } => {
                self.apply_dns_config(&data, &phone, date);
            }
            ManagerCmd::CheckProxy {
                address,
                port,
                username,
                password,
                secret,
                ping_id,
                callback_id,
            } => {
                let info = ProxyCheckInfo {
                    dc_id: self.current_datacenter_id,
                    deadline_ms: self.now_monotonic_millis() + PROXY_QUEUE_TIMEOUT_MS,
                    connection_num: 0,
                    request_token: 0,
                    address,
                    port,
                    username,
                    password,
                    secret: decode_secret(&secret),
                    ping_id,
                    instance_num: self.instance_num,
                    callback_id,
                };
                if self.proxy_check_queue.len() >= MAX_QUEUED_PROXY_CHECKS {
                    self.report_proxy_result(callback_id, -1);
                } else {
                    self.proxy_check_queue.push_back(info);
                    self.service_proxy_checks(self.now_monotonic_millis());
                }
            }
            ManagerCmd::OnHostNameResolved { host, token, ip } => {
                if self.pending_host_resolves.get(&token).is_some_and(|(name, _)| name == &host) {
                    if let Some((_, reply)) = self.pending_host_resolves.remove(&token) {
                        let _ = reply.send(if ip.is_empty() { None } else { Some(ip) });
                    }
                }
            }
            ManagerCmd::DiscardConnection {
                dc_id,
                connection_type,
            } => {
                if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                    if let Some(base) = ConnectionType::base_type(connection_type) {
                        let num = ((connection_type >> 16) & 0xff) as u8;
                        if let Some(c) = dc.connections.get_mut(base, num) {
                            c.suspend(true);
                        }
                        Self::mark_handshake_disconnected(dc, base);
                        if base == ConnectionType::Proxy {
                            self.fail_proxy_slot(dc_id, num);
                        }
                    }
                }
            }
            ManagerCmd::FailNotRunningRequest(token) => self.fail_not_running_request(token),
            ManagerCmd::ReceivedIntegrityCheckClassic {
                request_token,
                nonce,
                token,
            } => {
                for req in &mut self.running_requests {
                    if req.request_token == request_token {
                        let prev = std::mem::replace(&mut req.payload, RpcPayload::HelpGetConfig);
                        req.payload = RpcPayload::InvokeWithGooglePlayIntegrity {
                            nonce,
                            token,
                            query: Box::new(prev),
                        };
                        req.serialized_length = req.payload.get_object_size().unwrap_or(0);
                        req.awaiting_integrity_check = false;
                        req.request_flags &= !request_flag::FAIL_ON_SERVER_ERRORS;
                        let ct = req.connection_type_raw;
                        let dc = req.datacenter_id;
                        self.process_request_queue(ct, dc, None);
                        break;
                    }
                }
            }
            ManagerCmd::ReceivedCaptchaResult {
                request_token,
                generation,
                token,
            } => {
                for req in &mut self.running_requests {
                    if req.request_token == request_token
                        && !req.cancelled
                        && !req.completed
                        && req.awaiting_captcha_check
                        && req.captcha_check_generation == generation
                    {
                        let prev = std::mem::replace(&mut req.payload, RpcPayload::HelpGetConfig);
                        let cleaned = prev.remove_captcha_wrappers();
                        req.payload = RpcPayload::InvokeWithReCaptcha {
                            token,
                            query: Box::new(cleaned),
                        };
                        req.serialized_length = req.payload.get_object_size().unwrap_or(0);
                        req.awaiting_captcha_check = false;
                        req.request_flags &= !request_flag::FAIL_ON_SERVER_ERRORS;
                        let ct = req.connection_type_raw;
                        let dc = req.datacenter_id;
                        self.process_request_queue(ct, dc, None);
                        break;
                    }
                }
            }
        }
    }

    fn init(&mut self, params: InitParams) {
        self.current_version = params.version;
        self.current_layer = params.layer;
        self.current_api_id = params.api_id;
        self.config_path = if !params.config_path.is_empty() && !params.config_path.ends_with('/') {
            format!("{}/", params.config_path)
        } else {
            params.config_path
        };
        self.current_device_model = params.device_model;
        self.current_system_version = params.system_version;
        self.current_app_version = params.app_version;
        self.current_lang_code = params.lang_code;
        self.current_reg_id = params.reg_id;
        self.cert_fingerprint = params.cert_fingerprint;
        self.installer = params.installer_id;
        self.package = params.package_id;
        self.current_device_timezone = params.timezone_offset;
        self.current_system_lang_code = params.system_lang_code.clone();
        self.current_user_id = params.user_id;
        self.current_user_premium = params.user_premium;
        self.push_connection_enabled = params.enable_push_connection;
        self.current_network_type = params.network_type;
        self.network_available = params.has_network;
        self.notify_reconnecting();
        self.current_performance_class = params.performance_class;
        if params.is_paused {
            self.last_pause_time = self.now_monotonic_millis();
        }
        self.last_ping_time = self.now_monotonic_millis();

        self.load_config();

        let mut need_load_config = false;
        if params.system_lang_code != self.last_init_system_langcode {
            self.last_init_system_langcode = params.system_lang_code;
            for dc in self.datacenters.values_mut() {
                dc.last_init_version = 0;
                dc.last_init_media_version = 0;
            }
            need_load_config = true;
            self.save_config();
        }
        if !need_load_config && self.current_user_id != 0 {
            if let Some(dc) = self.datacenters.get(&self.current_datacenter_id) {
                if dc.last_init_version != self.current_version {
                    need_load_config = true;
                }
            }
        }

        if self.current_user_id != 0 && self.push_connection_enabled {
            let push_sid = self.push_session_id;
            if let Some(dc) = self.datacenters.get_mut(&self.current_datacenter_id) {
                if let Some(c) = dc.connections.get_or_create(self.current_datacenter_id, ConnectionType::Push, 0) {
                    c.session.set_session_id(push_sid);
                }
            }
            self.send_ping(self.current_datacenter_id, true);
        }

        self.initialized = true;
        if need_load_config {
            self.update_dc_settings(0, false, false);
        }
    }

    fn init_datacenters(&mut self) {
        let mut insert_dc = |id: u32, ip4: &str, ip4_2: Option<&str>, ip6: &str| {
            self.datacenters.entry(id).or_insert_with(|| {
                let mut dc = Datacenter::new(self.instance_num, id, &self.config_path);
                dc.add_address_and_port(ip4, 443, 0, "");
                if let Some(alt) = ip4_2 {
                    dc.add_address_and_port(alt, 443, 0, "");
                }
                dc.add_address_and_port(ip6, 443, tcp_address_flag::IPV6, "");
                dc
            });
        };

        if !self.test_backend {
            insert_dc(1, "149.154.175.50", None, "2001:b28:f23d:f001:0000:0000:0000:000a");
            insert_dc(2, "149.154.167.51", Some("95.161.76.100"), "2001:67c:4e8:f002:0000:0000:0000:000a");
            insert_dc(3, "149.154.175.100", None, "2001:b28:f23d:f003:0000:0000:0000:000a");
            insert_dc(4, "149.154.167.91", None, "2001:67c:4e8:f004:0000:0000:0000:000a");
            insert_dc(5, "149.154.171.5", None, "2001:b28:f23f:f005:0000:0000:0000:000a");
        } else {
            insert_dc(1, "149.154.175.40", None, "2001:b28:f23d:f001:0000:0000:0000:000e");
            insert_dc(2, "149.154.167.40", None, "2001:67c:4e8:f002:0000:0000:0000:000e");
            insert_dc(3, "149.154.175.117", None, "2001:b28:f23d:f003:0000:0000:0000:000e");
        }
    }

    fn load_config(&mut self) {
        if self.config_path.is_empty() {
            self.init_datacenters();
            return;
        }
        let cfg = Config::new(&self.config_path, "tgnet.dat");
        if let Some(mut buf) = cfg.read_config() {
            let version = buf.read_uint32().unwrap_or(u32::MAX);
            if version <= CONFIG_VERSION {
                self.test_backend = buf.read_bool().unwrap_or(false);
                if version >= 3 {
                    self.client_blocked = buf.read_bool().unwrap_or(true);
                }
                if version >= 4 {
                    self.last_init_system_langcode = buf.read_string().unwrap_or_default();
                }
                if buf.read_bool().unwrap_or(false) {
                    self.current_datacenter_id = buf.read_uint32().unwrap_or(0);
                    let raw_td = buf.read_int32().unwrap_or(0);
                    self.time_difference = self.sanitize_time_difference(raw_td);
                    self.last_dc_update_time = buf.read_int32().unwrap_or(0);
                    self.push_session_id = buf.read_int64().unwrap_or(0);
                    if version >= 2 {
                        self.registered_for_internal_push = buf.read_bool().unwrap_or(false);
                    }
                    if version >= 5 {
                        let last_server_time = buf.read_int32().unwrap_or(0);
                        let cur_time = self.current_time();
                        if cur_time > self.time_difference && cur_time < last_server_time {
                            let next_td = self.time_difference.saturating_add(last_server_time - cur_time);
                            self.set_time_difference_checked(next_td);
                        }
                    }
                    let sess_count = buf.read_uint32().unwrap_or(0) as usize;
                    for _ in 0..sess_count.min(256) {
                        if let Ok(sid) = buf.read_int64() {
                            self.sessions_to_destroy.push(sid);
                        }
                    }
                    let dc_count = buf.read_uint32().unwrap_or(0) as usize;
                    for _ in 0..dc_count.min(32) {
                        if let Ok(mut dc) = Datacenter::from_stream(self.instance_num, &self.config_path, &mut buf) {
                            if dc.is_cdn_datacenter && !dc.has_permanent_auth_key() {
                                dc.clear_auth_key(HandshakeType::Perm);
                            }
                            self.datacenters.insert(dc.datacenter_id, dc);
                        }
                    }
                }
            }
        }

        if self.current_datacenter_id != 0 && self.current_user_id != 0 {
            let valid = self
                .datacenters
                .get(&self.current_datacenter_id)
                .map_or(false, |dc| dc.has_permanent_auth_key());
            if !valid {
                log::warn!(
                    "tgnet logout trigger=missing_perm_auth_key instance={} dc={}",
                    self.instance_num,
                    self.current_datacenter_id
                );
                self.current_datacenter_id = 0;
                self.datacenters.clear();
                if let Some(ref d) = self.delegate {
                    d.on_logout(self.instance_num);
                }
            }
        }

        self.init_datacenters();
        if (!self.datacenters.is_empty() && self.current_datacenter_id == 0) || self.push_session_id == 0 {
            if self.push_session_id == 0 {
                let mut r = [0u8; 8];
                rand::thread_rng().fill_bytes(&mut r);
                self.push_session_id = i64::from_le_bytes(r);
            }
            if self.current_datacenter_id == 0 {
                self.current_datacenter_id = 2;
            }
            self.save_config();
        }
        self.moving_to_datacenter_id = DEFAULT_DATACENTER_ID;
    }

    fn save_config(&self) {
        if self.config_path.is_empty() {
            return;
        }
        let cfg = Config::new(&self.config_path, "tgnet.dat");
        let mut calc = NativeByteBuffer::new_size_calculator();
        let _ = self.serialize_config_into(&mut calc);
        let mut buf = BuffersStorage::global().get_free_buffer(calc.capacity());
        if self.serialize_config_into(&mut buf).is_ok() {
            cfg.write_buffer(&buf);
        }
    }

    fn serialize_config_into(&self, buf: &mut NativeByteBuffer) -> Result<(), TgNetError> {
        buf.write_uint32(CONFIG_VERSION)?;
        buf.write_bool(self.test_backend)?;
        buf.write_bool(self.client_blocked)?;
        buf.write_string(&self.last_init_system_langcode)?;
        let cur_dc = self.datacenters.get(&self.current_datacenter_id);
        buf.write_bool(cur_dc.is_some())?;
        if let Some(dc) = cur_dc {
            buf.write_uint32(self.current_datacenter_id)?;
            buf.write_int32(self.time_difference)?;
            buf.write_int32(self.last_dc_update_time)?;
            buf.write_int64(self.push_session_id)?;
            buf.write_bool(self.registered_for_internal_push)?;
            buf.write_int32(self.current_time())?;
            let sessions: Vec<i64> = dc.connections.iter_all().map(|c| c.session.get_session_id()).collect();
            buf.write_int32(sessions.len() as i32)?;
            for s in sessions {
                buf.write_int64(s)?;
            }
            buf.write_int32(self.datacenters.len() as i32)?;
            for d in self.datacenters.values() {
                d.serialize_to_stream(buf)?;
            }
        }
        Ok(())
    }

    fn recover_stalled_rpc_slots(&mut self, now: i64) {
        if !self.network_available {
            return;
        }
        // Let replies already queued at this tick arrive before inferring an idle
        // socket. Later traffic on other sockets must not defer recovery forever.
        let pending = self.sock_tx.max_capacity() - self.sock_tx.capacity();
        if pending != 0 && *self.rpc_recovery_barrier.get_or_insert(pending) > 0 {
            return;
        }
        self.rpc_recovery_barrier = None;
        let mut stalled = Vec::new();
        // The initial handshake and idle keepalives have no Java RPC waiter.
        // A silent peer can leave either socket open without ever replying.
        for (&id, dc) in &self.datacenters {
            for hs in &dc.handshakes {
                let ct = Self::handshake_channel(hs);
                if dc.connections.get(ct, 0).is_some_and(|c| {
                    c.state == TcpConnectionState::Connected
                        && c.handshake_sent_at_ms.is_some_and(|sent| now - sent >= HANDSHAKE_RESPONSE_TIMEOUT_MS)
                }) {
                    stalled.push((id, ct, 0));
                }
            }
        }
        let primary = (self.current_datacenter_id, ConnectionType::Generic, 0);
        if self.pending_ping.is_some_and(|(_, first)| now - first >= RPC_SLOT_IDLE_MS)
            && self.last_rpc_progress.get(&primary).is_none_or(|last| now - *last >= RPC_SLOT_IDLE_MS)
            && self.datacenters.get(&primary.0).is_some_and(|dc| {
                !dc.is_handshaking(false) && dc.connections.get(primary.1, 0)
                    .is_some_and(|c| c.state == TcpConnectionState::Connected)
            })
        {
            stalled.push(primary);
        }
        for req in &self.running_requests {
            let ct = req.base_connection_type();
            let is_bind = req.internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey);
            if !matches!(ct, ConnectionType::Generic | ConnectionType::GenericMedia | ConnectionType::Download | ConnectionType::Upload)
                || req.cancelled || req.completed || req.awaiting_integrity_check || req.awaiting_captcha_check
                || (!is_bind && !matches!(req.callback, RequestCallback::Java { .. }))
            {
                continue;
            }
            let id = self.resolve_dc_id(req.datacenter_id);
            let num = req.connection_num();
            let Some(dc) = self.datacenters.get(&id) else { continue; };
            let Some(c) = dc.connections.get(ct, num) else { continue; };
            let media = ct.is_media() && dc.has_media_address(self.ip_strategy);
            if c.state != TcpConnectionState::Connected || (!is_bind && dc.is_handshaking(media)) {
                continue;
            }
            let slot = (id, ct, num);
            let silent = req.connection_token != 0 && req.connection_token == c.connection_token
                && now - req.start_time_millis >= RPC_SLOT_IDLE_MS
                && self.last_rpc_progress.get(&slot).is_none_or(|last| now - *last >= RPC_SLOT_IDLE_MS);
            if (c.is_disconnected() || silent) && !stalled.contains(&slot) {
                stalled.push(slot);
            }
        }
        for (id, ct, num) in stalled {
            // Retire the generation first. The normal Connected event retries
            // the original message IDs once, on the replacement writer only.
            self.on_connection_disconnected(id, ct, num, 2, 0, false);
        }
    }

    fn on_periodic_tick(&mut self) {
        let now = self.now_monotonic_millis();
        // Retention ends even while paused or without a usable current-DC key,
        // when the normal request-queue drain is skipped below.
        self.expire_cancelled_requests((now / 1000) as i32);
        self.service_proxy_checks(now);

        // The socket can be cancelled, time out or use the system resolver
        // without ever receiving its asynchronous Android DNS callback.
        self.pending_host_resolves.retain(|_, (_, reply)| !reply.is_closed());

        // Check reconnect timers & handshake resends across DCs.
        let dc_ids: Vec<u32> = self.datacenters.keys().copied().collect();
        for dc_id in dc_ids {
            let mut to_connect = Vec::new();
            if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                for conn in dc.connections.iter_all_mut() {
                    if conn.reconnect_at_ms.is_some_and(|at| now >= at) {
                        conn.reconnect_at_ms = None;
                        // The request queue reopens secondary and media sockets on
                        // demand. A cancelled transfer must not leave a retry loop.
                        if matches!(conn.connection_type, ConnectionType::Generic | ConnectionType::GenericMedia) {
                            to_connect.push((conn.connection_type, conn.connection_num));
                        }
                    }
                }
            }
            for (ct, cn) in to_connect {
                let primary = ct == ConnectionType::Generic
                    && (dc_id == self.current_datacenter_id || dc_id == self.moving_to_datacenter_id);
                let handshaking = self.datacenters.get(&dc_id)
                    .is_some_and(|dc| dc.is_handshaking(ct == ConnectionType::GenericMedia));
                if !self.network_paused && (primary || handshaking) {
                    self.connect_slot(dc_id, ct, cn);
                }
            }
        }

        if self.network_available && self.push_connection_enabled {
            if self.pending_push_ping.is_some() && now - self.last_push_ping_time >= 30_000 {
                self.on_connection_disconnected(self.current_datacenter_id, ConnectionType::Push, 0, 2, 0, false);
            }
            if self.pending_push_ping.is_none() && now - self.last_push_ping_time >= self.next_ping_time_offset {
                self.send_ping(self.current_datacenter_id, true);
            }
        }

        if self.last_pause_time != 0 && (now - self.last_pause_time).abs() >= self.next_sleep_timeout {
            let dont_sleep = !self.requesting_salts_for_dc.is_empty()
                || self.running_requests.iter().any(|r| {
                    matches!(
                        r.base_connection_type(),
                        ConnectionType::Download | ConnectionType::Upload
                    )
                })
                || self.requests_queue.iter().any(|r| {
                    matches!(
                        r.base_connection_type(),
                        ConnectionType::Download | ConnectionType::Upload
                    )
                });
            if !dont_sleep {
                if !self.network_paused {
                    self.suspend_transports(false);
                }
                self.network_paused = true;
                return;
            } else {
                self.last_pause_time = now;
            }
        }

        if self.network_paused {
            self.network_paused = false;
            self.restore_transports();
        }

        if let Some(ref d) = self.delegate {
            d.on_update(self.instance_num);
        }

        if !self.network_available {
            return;
        }

        let cur_dc_id = self.current_datacenter_id;
        let has_key = self
            .datacenters
            .get(&cur_dc_id)
            .map_or(false, |dc| dc.has_auth_key(ConnectionType::Generic, 1, self.ip_strategy));
        let handshaking = self
            .datacenters
            .get(&cur_dc_id)
            .is_some_and(|dc| dc.is_handshaking(false));

        self.recover_stalled_rpc_slots(now);
        if has_key {
            // Rotate an unanswered config RPC only from the timer. Applying a
            // config response can itself drain the queue before its RPC is removed.
            let now_sec = (now / 1000) as i32;
            if self.updating_dc_settings && self.network_available
                && now_sec - self.updating_dc_start_time >= 60
            {
                if let Some(idx) = self.running_requests.iter().position(|req| {
                    req.internal_kind == Some(InternalRequestKind::HelpGetConfig)
                        && (req.request_flags & request_flag::TRY_DIFFERENT_DC) != 0
                        && req.connection_token != 0 && !req.cancelled && !req.completed
                        && !req.awaiting_integrity_check && !req.awaiting_captcha_check
                        && now_sec >= req.min_start_time
                        && self.datacenters.iter().any(|(&id, d)| id != req.datacenter_id && !d.is_cdn_datacenter)
                }) {
                    self.requests_queue.push(self.running_requests.remove(idx));
                }
            }
            let ping_interval = if self.test_backend { 2000 } else { 19000 };
            if (now - self.last_ping_time).abs() >= ping_interval {
                self.send_ping(cur_dc_id, false);
            }
            if ((now / 1000) as i32 - self.last_dc_update_time).abs() >= DC_UPDATE_TIME {
                self.update_dc_settings(0, false, false);
            }
            self.process_request_queue(0, 0, None);
        } else if !handshaking && self.datacenters.contains_key(&cur_dc_id) {
            self.begin_handshake(cur_dc_id, HandshakeType::All, true);
        }
    }

    fn resolve_dc_id(&self, dc_id: u32) -> u32 {
        if dc_id == DEFAULT_DATACENTER_ID {
            self.current_datacenter_id
        } else {
            dc_id
        }
    }

    fn active_proxy_config(&self) -> Option<ProxyConfig> {
        if self.proxy_address.is_empty() {
            return None;
        }
        Some(ProxyConfig {
            address: self.proxy_address.clone(),
            port: self.proxy_port,
            username: self.proxy_user.clone(),
            password: self.proxy_password.clone(),
            secret: self.proxy_secret.clone(),
        })
    }

    fn handshake_channel(hs: &HandshakeStateMachine) -> ConnectionType {
        if hs.handshake_type == HandshakeType::MediaTemp {
            ConnectionType::GenericMedia
        } else {
            ConnectionType::Generic
        }
    }

    fn mark_handshake_disconnected(dc: &mut Datacenter, channel: ConnectionType) {
        for hs in &mut dc.handshakes {
            // The bind is already owned by the RPC queue. Beginning it again here
            // would detach the queued request from its pending key and message ID.
            if Self::handshake_channel(hs) == channel
                && !matches!(hs.stage, HandshakeStage::Idle | HandshakeStage::BindingTempKey)
            {
                hs.need_resend_on_connect = true;
            }
        }
    }

    fn connect_handshaking_datacenters(&mut self) {
        let targets: Vec<_> = self.datacenters.iter().flat_map(|(&dc_id, dc)| {
            dc.handshakes.iter().map(move |hs| (dc_id, Self::handshake_channel(hs)))
        }).collect();
        for (dc_id, ct) in targets {
            self.connect_slot(dc_id, ct, 0);
        }
    }

    fn select_endpoint(
        dc: &mut Datacenter,
        conn_type: ConnectionType,
        ipv6: i32,
        is_static: i32,
    ) -> (i32, Option<TcpAddress>) {
        if conn_type == ConnectionType::Temp {
            return (tcp_address_flag::TEMP, dc.get_current_address(tcp_address_flag::TEMP));
        }
        // Keep host, port and the next retry cursor on the same address list.
        // Fall back to IPv4 only if there is no suitable IPv6 endpoint.
        let mut flags = is_static | ipv6;
        loop {
            if conn_type.is_media() {
                let download = flags | tcp_address_flag::DOWNLOAD;
                if let Some(addr) = dc.get_current_address(download) {
                    return (download, Some(addr));
                }
            }
            let addr = dc.get_current_address(flags);
            if addr.is_some() || flags == is_static {
                return (flags, addr);
            }
            flags = is_static;
        }
    }

    fn connect_slot(&mut self, dc_id: u32, conn_type: ConnectionType, conn_num: u8) {
        let proxy = self.active_proxy_config();
        let ip_strategy = self.ip_strategy;
        let test_backend = self.test_backend;
        let network_type = self.current_network_type;
        let current_time_sec = self.current_time();
        let network_available = self.network_available;
        let network_slow = self.network_slow;

        let Some(dc) = self.datacenters.get_mut(&dc_id) else {
            return;
        };

        let Some(conn_ro) = dc.connections.get_or_create(dc_id, conn_type, conn_num) else {
            return;
        };
        if conn_ro.reconnect_at_ms.is_some() {
            return;
        }
        if !network_available {
            return;
        }
        if conn_ro.state == TcpConnectionState::Connected
            || conn_ro.state == TcpConnectionState::Connecting
        {
            return;
        }
        let proxy = conn_ro.override_proxy.clone().or(proxy);

        let ipv6 = if ip_strategy == USE_IPV6_ONLY {
            tcp_address_flag::IPV6
        } else if ip_strategy == USE_IPV4_IPV6_RANDOM {
            if self.last_protocol_useful_data {
                if self.last_protocol_is_ipv6 {
                    tcp_address_flag::IPV6
                } else {
                    0
                }
            } else {
                let mut val = [0u8; 1];
                rand::thread_rng().fill_bytes(&mut val);
                let flag = if val[0] % 3 == 0 {
                    tcp_address_flag::IPV6
                } else {
                    0
                };
                self.last_protocol_is_ipv6 = flag != 0;
                flag
            }
        } else {
            0
        };
        if ip_strategy == USE_IPV4_IPV6_RANDOM && conn_type == ConnectionType::Generic {
            self.last_protocol_useful_data = false;
        }

        let is_static = if conn_type == ConnectionType::Proxy || !self.proxy_address.is_empty() {
            tcp_address_flag::STATIC
        } else {
            0
        };
        let (cur_flags, tcp_addr) = Self::select_endpoint(dc, conn_type, ipv6, is_static);
        let is_media_conn = (cur_flags & tcp_address_flag::DOWNLOAD) != 0;

        let target_port = if is_static != 0 {
            tcp_addr.as_ref().map_or(443, |a| a.port) as u16
        } else {
            dc.get_current_port(cur_flags) as u16
        };
        let (target_ip, dc_secret) = match tcp_addr {
            Some(a) => (a.address, a.secret.into_bytes()),
            None => (String::new(), Vec::new()),
        };

        let conn = dc.connections.get_or_create(dc_id, conn_type, conn_num).unwrap();
        conn.state = TcpConnectionState::Connecting;
        conn.is_media_connection = is_media_conn;
        conn.current_address_flags = cur_flags as u32;
        conn.host_address = target_ip.clone();
        conn.host_port = target_port;
        conn.secret = dc_secret.clone();
        // A backend switch can recreate the whole datacenter while the old
        // socket still has events queued. Do not reuse its generation.
        self.socket_generation = self.socket_generation.wrapping_add(1).max(1);
        conn.generation = self.socket_generation;
        conn.first_packet_sent = false;
        conn.was_connected = false;
        conn.has_some_data_since_last_connect = false;

        let adaptive_timeout = conn.current_timeout_secs.max(0) as u64;
        let timeout_secs: u64 = match conn_type {
            ConnectionType::Proxy => adaptive_timeout.clamp(6, 10),
            ConnectionType::Push => {
                if conn.is_trying_next_port { adaptive_timeout.max(20).min(30) } else { 30 }
            }
            ConnectionType::Upload => {
                if network_slow { 40 } else { adaptive_timeout.clamp(25, 40) }
            }
            _ => {
                if network_slow { 24 } else { adaptive_timeout.clamp(12, 20) }
            }
        };

        let params = ConnectParams {
            dc_id,
            connection_type: conn_type,
            connection_num: conn_num,
            generation: conn.generation,
            target_ip,
            target_port,
            dc_secret,
            test_backend,
            network_type,
            current_time_sec,
            timeout_secs,
            proxy,
        };

        conn.spawn_socket(params, ConnectionEventSink::Tagged(self.sock_tx.clone()));
    }

    fn send_handshake_packet(&mut self, dc_id: u32, channel: ConnectionType, packet: PooledBuffer) {
        let now = self.now_monotonic_millis();
        let Some(dc) = self.datacenters.get_mut(&dc_id) else {
            return;
        };
        if let Some(conn) = dc.connections.get_mut(channel, 0) {
            if conn.send_packet(packet, false, false) {
                conn.handshake_sent_at_ms = Some(now);
                return;
            }
            // A rejected handshake packet has no RPC timeout to trigger a retry.
            if self.network_available && conn.reconnect_at_ms.is_none() {
                conn.suspend(false);
                conn.schedule_reconnect(now, 1_000);
            }
        }
        Self::mark_handshake_disconnected(dc, channel);
    }

    fn restart_channel_handshake(&mut self, dc_id: u32, channel: ConnectionType) {
        let msg_id = self.generate_message_id();
        let packet = self.datacenters.get_mut(&dc_id)
            .and_then(|dc| dc.handshakes.iter_mut().find(|hs| Self::handshake_channel(hs) == channel))
            .and_then(|hs| {
                if hs.stage == HandshakeStage::BindingTempKey {
                    log::warn!("tgnet dc={dc_id} ct={channel:?} restart_channel_handshake resetting BindingTempKey pending_id={:#x}", hs.temp_pending_key_id);
                }
                hs.begin(msg_id).ok()
            });
        if let Some(packet) = packet {
            self.send_handshake_packet(dc_id, channel, packet);
        }
    }

    fn begin_handshake(&mut self, dc_id: u32, htype: HandshakeType, reconnect: bool) {
        let test_backend = self.test_backend;
        let msg_id = self.generate_message_id();
        let ip_strategy = self.ip_strategy;

        let Some(dc) = self.datacenters.get_mut(&dc_id) else {
            return;
        };

        let mut packets_to_send: Vec<(ConnectionType, PooledBuffer)> = Vec::new();
        if htype == HandshakeType::Current {
            for hs in &mut dc.handshakes {
                if hs.stage == HandshakeStage::BindingTempKey {
                    log::warn!("tgnet dc={dc_id} begin_handshake(Current) resetting BindingTempKey pending_id={:#x}", hs.temp_pending_key_id);
                }
                if let Ok(pkt) = hs.begin(msg_id) {
                    packets_to_send.push((Self::handshake_channel(hs), pkt));
                }
            }
        } else if dc.auth_key_perm.is_none() {
            if !dc.is_handshaking_type(HandshakeType::Perm) {
                let mut hs = HandshakeStateMachine::new(dc_id, HandshakeType::Perm, test_backend, dc.is_cdn_datacenter);
                if let Ok(pkt) = hs.begin(msg_id) {
                    dc.handshakes.push(hs);
                    packets_to_send.push((ConnectionType::Generic, pkt));
                }
            }
        } else if PFS_ENABLED {
            if (htype == HandshakeType::All || htype == HandshakeType::Temp)
                && !dc.is_handshaking_type(HandshakeType::Temp)
            {
                let mut hs = HandshakeStateMachine::new(dc_id, HandshakeType::Temp, test_backend, dc.is_cdn_datacenter);
                if let Ok(pkt) = hs.begin(msg_id) {
                    dc.handshakes.push(hs);
                    packets_to_send.push((ConnectionType::Generic, pkt));
                }
            }
            if (htype == HandshakeType::All || htype == HandshakeType::MediaTemp)
                && dc.has_media_address(ip_strategy)
                && !dc.is_handshaking_type(HandshakeType::MediaTemp)
            {
                let mut hs = HandshakeStateMachine::new(dc_id, HandshakeType::MediaTemp, test_backend, dc.is_cdn_datacenter);
                if let Ok(pkt) = hs.begin(msg_id) {
                    dc.handshakes.push(hs);
                    packets_to_send.push((ConnectionType::GenericMedia, pkt));
                }
            }
        }

        for (ct, pkt) in packets_to_send {
            if reconnect {
                if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                    if let Some(c) = dc.connections.get_mut(ct, 0) {
                        c.suspend(false);
                    }
                }
                self.connect_slot(dc_id, ct, 0);
            } else {
                let disconnected = self
                    .datacenters
                    .get(&dc_id)
                    .and_then(|d| d.connections.get(ct, 0))
                    .map_or(true, |c| c.is_disconnected());
                if disconnected {
                    self.connect_slot(dc_id, ct, 0);
                }
            }
            self.send_handshake_packet(dc_id, ct, pkt);
        }
    }

    fn handle_socket_event(&mut self, tagged: TaggedSocketEvent) {
        if let Some(remaining) = self.rpc_recovery_barrier.as_mut() {
            *remaining = remaining.saturating_sub(1);
        }
        let TaggedSocketEvent {
            dc_id,
            conn_type,
            conn_num,
            event,
        } = tagged;

        let current_gen = self
            .datacenters
            .get(&dc_id)
            .and_then(|dc| dc.connections.get(conn_type, conn_num))
            .map(|c| c.generation);
        let Some(cur_gen) = current_gen else {
            return;
        };

        // Byte counters also cover partial frames. A periodic generic ping
        // going out proves nothing about progress from the peer.
        let progress = match &event {
            ConnectionEvent::BytesReceived { generation, .. } => *generation == cur_gen,
            ConnectionEvent::BytesSent { generation, .. } => *generation == cur_gen
                && matches!(conn_type, ConnectionType::Upload | ConnectionType::Download),
            ConnectionEvent::Packet { generation, .. } | ConnectionEvent::QuickAck { generation, .. } => *generation == cur_gen,
            _ => false,
        };
        if progress {
            self.last_rpc_progress.insert((dc_id, conn_type, conn_num), self.now_monotonic_millis());
        }

        match event {
            ConnectionEvent::BytesSent { amount, network_type, .. } => {
                if let Some(ref d) = self.delegate {
                    d.on_bytes_sent(amount, network_type, self.instance_num);
                }
            }
            ConnectionEvent::BytesReceived { amount, network_type, .. } => {
                if let Some(ref d) = self.delegate {
                    d.on_bytes_received(amount, network_type, self.instance_num);
                }
            }
            ConnectionEvent::NeedHostResolve {
                generation,
                host,
                reply,
            } => {
                if generation != cur_gen || reply.is_closed() {
                    return;
                }
                let Some(d) = &self.delegate else { return; };
                let token = self.next_host_resolve_token;
                self.next_host_resolve_token += 1;
                self.pending_host_resolves.insert(token, (host.clone(), reply));
                d.get_host_by_name(&host, self.instance_num, token);
            }
            ConnectionEvent::Connected { generation, token } => {
                if generation != cur_gen {
                    return;
                }
                self.on_connection_connected(dc_id, conn_type, conn_num, token);
            }
            ConnectionEvent::QuickAck { generation, ack_id } => {
                if generation != cur_gen {
                    return;
                }
                self.on_connection_quick_ack_received(dc_id, conn_type, conn_num, ack_id);
            }
            ConnectionEvent::Packet { generation, buffer } => {
                if generation != cur_gen {
                    return;
                }
                self.on_connection_data_received(dc_id, conn_type, conn_num, buffer);
            }
            ConnectionEvent::Disconnected {
                generation,
                reason,
                error,
                tls_hash_mismatch,
            } => {
                if generation != cur_gen {
                    return;
                }
                if matches!(conn_type, ConnectionType::Generic | ConnectionType::GenericMedia) {
                    log::warn!(
                        "tgnet disconnect dc={dc_id} ct={conn_type:?} reason={reason} err={error} tls_mismatch={tls_hash_mismatch}"
                    );
                }
                self.on_connection_disconnected(
                    dc_id,
                    conn_type,
                    conn_num,
                    reason,
                    error,
                    tls_hash_mismatch,
                );
            }
        }
    }

    fn on_connection_connected(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        token: u32,
    ) {
        let mut notify_hs = false;
        let now = self.now_monotonic_millis();
        self.last_rpc_progress.remove(&(dc_id, conn_type, conn_num));
        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                conn.state = TcpConnectionState::Connected;
                conn.connection_token = token;
                conn.was_connected = true;
                if conn.handshake_sent_at_ms.is_some() {
                    conn.handshake_sent_at_ms = Some(now);
                }
            }
            // GenericMedia may use a generic endpoint as a fallback. Match the
            // logical channel so a reconnect never resets its sibling handshake.
            notify_hs = dc.handshakes.iter().any(|hs| {
                hs.need_resend_on_connect && Self::handshake_channel(hs) == conn_type
            });
        }
        if notify_hs {
            self.restart_channel_handshake(dc_id, conn_type);
            return;
        }
        let has_key = self
            .datacenters
            .get(&dc_id)
            .map_or(false, |dc| dc.has_auth_key(conn_type, 1, self.ip_strategy));
        if has_key {
            if conn_type == ConnectionType::Push {
                self.pending_push_ping = None;
                self.send_ping(dc_id, true);
            } else {
                if conn_type == ConnectionType::Generic && dc_id == self.current_datacenter_id {
                    self.pending_ping = None;
                }
                if self.network_paused && self.last_pause_time != 0 {
                    self.last_pause_time = self.now_monotonic_millis();
                }
                self.process_request_queue(conn_type as u32, dc_id, Some(conn_num));
            }
        }
    }

    fn on_connection_disconnected(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        reason: i32,
        error: i32,
        tls_hash_mismatch: bool,
    ) {
        if reason == 1 {
            self.last_protocol_useful_data = false;
        }
        let now = self.now_monotonic_millis();
        self.last_rpc_progress.remove(&(dc_id, conn_type, conn_num));

        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
            let cur_addr_flags = dc
                .connections
                .get(conn_type, conn_num)
                .map_or(0, |c| c.current_address_flags as i32);
            let switch_to_next_port = reason == 2
                && dc.connections.get(conn_type, conn_num).map_or(false, |c| {
                    c.was_connected && (!c.has_some_data_since_last_connect || dc.is_custom_port(cur_addr_flags))
                });

            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                conn.drop_socket();
                conn.generation = conn.generation.wrapping_add(1);
                conn.first_packet_sent = false;
                conn.received_data_amount = 0;

                if matches!(
                    conn_type,
                    ConnectionType::Generic | ConnectionType::Temp | ConnectionType::GenericMedia
                ) && conn.was_connected
                    && reason == 2
                    && conn.current_timeout_secs < 16
                {
                    conn.current_timeout_secs += 2;
                }

                if !conn.is_suspended()
                    && (self.proxy_address.is_empty() || tls_hash_mismatch)
                    && conn_type == ConnectionType::Generic
                    && dc_id == self.current_datacenter_id
                {
                    if reason == 2 {
                        self.disconnect_timeout_amount += conn.current_timeout_secs as i32;
                    } else {
                        self.disconnect_timeout_amount += 4;
                    }
                    let max_t = if self.client_blocked { 5 } else { 20 };
                    if self.disconnect_timeout_amount >= max_t {
                        if !conn.has_useful_data(now) {
                            self.requesting_second_address_by_tls_mismatch = tls_hash_mismatch;
                            self.requesting_second_address = if tls_hash_mismatch { 1 } else { 0 };
                            if let Some(ref d) = self.delegate {
                                d.on_request_new_server_ip_and_port(
                                    self.requesting_second_address,
                                    self.instance_num,
                                );
                            }
                        }
                        self.disconnect_timeout_amount = 0;
                    }
                }

                conn.was_connected = false;
                conn.connection_token = 0;
                if conn.state != TcpConnectionState::Suspended && conn.state != TcpConnectionState::Idle {
                    conn.state = TcpConnectionState::Idle;
                }
                if conn.state == TcpConnectionState::Idle {
                    conn.state = TcpConnectionState::Reconnecting;
                    conn.failed_connection_count = conn.failed_connection_count.saturating_add(1);
                    if conn.failed_connection_count == 1 {
                        conn.will_retry_connect_count = if conn.has_useful_data(now) { 3 } else { 1 };
                    }
                }
                conn.useful_data = false;
            }

            if self.network_available && conn_type != ConnectionType::Proxy {
                let rotate = dc.connections.get(conn_type, conn_num).map_or(false, |c| {
                    c.failed_connection_count as u32 > c.will_retry_connect_count || switch_to_next_port
                });
                if let Some(c) = dc.connections.get_mut(conn_type, conn_num) {
                    c.is_trying_next_port = true;
                }
                if rotate {
                    dc.next_address_or_port(cur_addr_flags);
                    if dc.repeat_checking_addresses {
                        dc.repeat_checking_addresses = false;
                        // Keep explicit IPv4-only strategy from Android instead of randomly
                        // probing IPv6 on networks where IPv6 stalls or lacks download endpoints.
                    }
                    if let Some(c) = dc.connections.get_mut(conn_type, conn_num) {
                        c.failed_connection_count = 0;
                    }
                }
            }

            let media_conn = conn_type == ConnectionType::GenericMedia;
            let dc_hs = dc.is_handshaking(media_conn);
            Self::mark_handshake_disconnected(dc, conn_type);

            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                if !matches!(conn_type, ConnectionType::Proxy | ConnectionType::Push) {
                    let proactive = (conn_type == ConnectionType::GenericMedia && dc_hs)
                        || (conn_type == ConnectionType::Generic
                            && (dc_hs || dc_id == self.current_datacenter_id || dc_id == self.moving_to_datacenter_id));
                    let floor = if proactive { 1_000 } else if error != 0 { 100 } else { 0 };
                    conn.schedule_reconnect(now, floor);
                }
            }
        }

        if conn_type == ConnectionType::Generic && dc_id == self.current_datacenter_id {
            self.pending_ping = None;
            self.last_ping_time = now - 19_000;
            self.notify_reconnecting();
        } else if conn_type == ConnectionType::Push {
            self.pending_push_ping = None;
            self.last_push_ping_time = now - self.next_ping_time_offset + 4000;
        } else if conn_type == ConnectionType::Proxy {
            self.fail_proxy_slot(dc_id, conn_num);
            return;
        }
    }

    fn on_connection_quick_ack_received(&mut self, dc_id: u32, ct: ConnectionType, num: u8, ack: i32) {
        // Only generic batches request a QuickAck. An identical id from a
        // different DC or a new socket cannot confirm an earlier write.
        if ct != ConnectionType::Generic || num != 0 {
            return;
        }
        let Some(conn) = self.datacenters.get(&dc_id).and_then(|dc| dc.connections.get(ct, num)) else {
            return;
        };
        let expected = Some((dc_id, conn.generation, ack));
        for req in &mut self.running_requests {
            if req.pending_quick_ack != expected {
                continue;
            }
            req.pending_quick_ack = None;
            // A later resend must not notify Java twice for the same RPC.
            req.request_flags &= !request_flag::NEED_QUICK_ACK;
            if !req.cancelled && matches!(req.callback, RequestCallback::Java { on_quick_ack: true, .. }) {
                if let Some(ref d) = self.delegate {
                    d.on_request_quick_ack(self.instance_num, req.request_token);
                }
            }
        }
    }

    fn on_connection_data_received(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        mut buffer: PooledBuffer,
    ) {
        let length = buffer.limit();
        let now_mono = self.now_monotonic_millis();

        // Update useful-data stats & adaptive timeouts.
        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
            let has_some = dc
                .connections
                .get(conn_type, conn_num)
                .map_or(false, |c| c.has_some_data_since_last_connect);
            if !has_some {
                dc.store_current_address_and_port_num();
            }
            if let Some(c) = dc.connections.get_mut(conn_type, conn_num) {
                c.failed_connection_count = 0;
                c.has_some_data_since_last_connect = true;
                c.is_trying_next_port = false;
                if matches!(
                    conn_type,
                    ConnectionType::Generic | ConnectionType::Temp | ConnectionType::GenericMedia
                ) {
                    c.received_data_amount += length;
                    if c.received_data_amount >= 512 * 1024 {
                        if c.current_timeout_secs > 4 {
                            c.current_timeout_secs -= 2;
                        }
                        c.received_data_amount = 0;
                    }
                }
            }
        }

        if length <= 24 + 32 {
            let Ok(code) = buffer.read_int32() else {
                return;
            };
            if code == 0 {
                return;
            } else if code == -1 {
                if let Ok(ack_id) = buffer.read_int32() {
                    self.on_connection_quick_ack_received(dc_id, conn_type, conn_num, ack_id & !(1 << 31));
                }
                return;
            }
            let is_cdn = self.datacenters.get(&dc_id).map_or(false, |dc| dc.is_cdn_datacenter);
            let is_media = self.datacenters.get(&dc_id).map_or(false, |dc| {
                !dc.is_cdn_datacenter
                    && dc.has_media_address(self.ip_strategy)
                    && dc.connections
                        .get(conn_type, conn_num)
                        .map_or(matches!(conn_type, ConnectionType::GenericMedia | ConnectionType::Download), |c| c.is_media_connection)
            });
            if code == -444
                && conn_type == ConnectionType::Generic
                && !self.proxy_address.is_empty()
                && !self.proxy_secret.is_empty()
            {
                if let Some(ref d) = self.delegate {
                    d.on_proxy_error(self.instance_num);
                }
            } else if code == -404 && (is_cdn || PFS_ENABLED) {
                log::warn!("tgnet dc={dc_id} ct={conn_type:?} got -404, restarting temp handshake");
                let hs_type = if is_media {
                    HandshakeType::MediaTemp
                } else {
                    HandshakeType::Temp
                };
                if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                    if !dc.is_handshaking(is_media) || dc.is_cdn_datacenter {
                        dc.clear_auth_key(hs_type);
                        self.begin_handshake(dc_id, hs_type, true);
                    }
                }
            } else {
                log::warn!("tgnet dc={dc_id} ct={conn_type:?} transport error code={code}, reconnecting");
                self.reconnect_slot(dc_id, conn_type, conn_num);
            }
            return;
        }

        let Ok(key_id) = buffer.read_int64() else {
            self.reconnect_slot(dc_id, conn_type, conn_num);
            return;
        };

        if self.connection_state != ConnectionState::Connected
            && conn_type == ConnectionType::Generic
            && dc_id == self.current_datacenter_id
        {
            self.connection_state = ConnectionState::Connected;
            if let Some(ref d) = self.delegate {
                d.on_connection_state_changed(ConnectionState::Connected, self.instance_num);
            }
        }

        if key_id == 0 {
            let Ok(message_id) = buffer.read_int64() else {
                self.reconnect_slot(dc_id, conn_type, conn_num);
                return;
            };
            let already = self
                .datacenters
                .get(&dc_id)
                .and_then(|dc| dc.connections.get(conn_type, conn_num))
                .map_or(false, |c| c.session.is_message_id_processed(message_id) != 0);
            if already {
                return;
            }
            let Ok(msg_len) = buffer.read_uint32() else {
                self.reconnect_slot(dc_id, conn_type, conn_num);
                return;
            };
            let allows_pad = self
                .datacenters
                .get(&dc_id)
                .and_then(|dc| dc.connections.get(conn_type, conn_num))
                .map_or(false, |c| c.allows_custom_padding());
            let msg_len = msg_len as usize;
            if msg_len < 4 || msg_len % 4 != 0 || msg_len > buffer.remaining()
                || (!allows_pad && msg_len != buffer.remaining())
            {
                self.reconnect_slot(dc_id, conn_type, conn_num);
                return;
            }
            // DD/FakeTLS padding belongs to the transport, not to the TL
            // handshake. A truncated object must never borrow bytes from it.
            let message_end = buffer.position() + msg_len;
            buffer.set_limit(message_end);
            self.process_unencrypted_handshake_response(dc_id, conn_type, conn_num, message_id, &mut buffer, now_mono);
            return;
        }

        // Encrypted MTProto packet.
        let mut enc_len = length;
        let allows_pad = self
            .datacenters
            .get(&dc_id)
            .and_then(|dc| dc.connections.get(conn_type, conn_num))
            .map_or(false, |c| c.allows_custom_padding());
        if allows_pad {
            let padding = (enc_len - 24) % 16;
            if padding != 0 {
                enc_len -= padding;
            }
        }
        if enc_len < 24 + 32 || (!allows_pad && (enc_len - 24) % 16 != 0) {
            self.reconnect_slot(dc_id, conn_type, conn_num);
            return;
        }

        let mut msg_key = [0u8; 16];
        msg_key.copy_from_slice(&buffer.as_full_bytes()[8..24]);
        let decrypt_res: Result<(), (&'static str, i64, i64, i64, usize, String)> = if let Some(dc) = self.datacenters.get(&dc_id) {
            let perm_id = dc.auth_key_perm_id;
            let temp_id = dc.auth_key_temp_id;
            let hs_cnt = dc.handshakes.len();
            let hs_desc = dc.handshakes.first().map(|h| {
                format!("{:?}/{:?}/{}/{:#x}", h.handshake_type, h.stage, h.temp_pending_key.is_some(), h.temp_pending_key_id)
            }).unwrap_or_else(|| "none".to_string());
            if let Some((auth_key, expected_key_id)) = dc.get_auth_key(conn_type, false, 1, self.ip_strategy) {
                dc.decrypt_server_response_reason(
                    auth_key,
                    expected_key_id,
                    key_id,
                    &msg_key,
                    &mut buffer.as_full_bytes_mut()[24..enc_len],
                ).map_err(|reason| (reason, expected_key_id, perm_id, temp_id, hs_cnt, hs_desc))
            } else {
                Err(("no_key", 0, perm_id, temp_id, hs_cnt, hs_desc))
            }
        } else {
            Err(("no_dc", 0, 0, 0, 0, "no_dc".to_string()))
        };
        if let Err((reason, exp_id, perm_id, temp_id, hs_cnt, hs_desc)) = decrypt_res {
            log::warn!("tgnet dc={dc_id} ct={conn_type:?} decrypt failed reason={reason} len={enc_len} key_id={key_id:#x} exp_id={exp_id:#x} perm_id={perm_id:#x} temp_id={temp_id:#x} hs={hs_cnt} hs0={hs_desc}");
            self.reconnect_slot(dc_id, conn_type, conn_num);
            return;
        }

        buffer.set_limit(enc_len);
        buffer.set_position(24);
        let Ok(message_salt) = buffer.read_int64() else { return; };
        let Ok(message_session_id) = buffer.read_int64() else { return; };
        let expected_sid = self
            .datacenters
            .get(&dc_id)
            .and_then(|dc| dc.connections.get(conn_type, conn_num))
            .map_or(0, |c| c.session.get_session_id());
        if message_session_id != expected_sid {
            return;
        }
        let Ok(message_id) = buffer.read_int64() else { return; };
        let Ok(message_seq_no) = buffer.read_int32() else { return; };
        let Ok(message_len) = buffer.read_uint32() else { return; };

        let processed_status = {
            let Some(dc) = self.datacenters.get_mut(&dc_id) else { return; };
            let Some(conn) = dc.connections.get_mut(conn_type, conn_num) else { return; };
            if message_seq_no % 2 != 0 {
                conn.session.add_message_to_confirm(message_id);
            }
            conn.session.is_message_id_processed(message_id)
        };

        if processed_status != 0 {
            if processed_status == 2 {
                let parsed = deserialize_server_message(&mut buffer, message_len as usize, 0);
                if matches!(parsed, Err(_) | Ok(ParsedMtprotoObject::Unparsed(_))) {
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.session.recreate_session();
                        }
                    }
                    self.reconnect_slot(dc_id, conn_type, conn_num);
                    return;
                }
            }
            self.send_ack_only_if_needed(dc_id, conn_type, conn_num);
            return;
        }

        match deserialize_server_message(&mut buffer, message_len as usize, 0) {
            Ok(ParsedMtprotoObject::Unparsed(raw)) => {
                if let Some(ref d) = self.delegate {
                    d.on_unparsed_message_received(message_id, raw, conn_type as u32, self.instance_num);
                }
            }
            Ok(parsed) => {
                self.last_protocol_useful_data = true;
                if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                    if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                        conn.set_has_useful_data(now_mono);
                        conn.session.add_processed_message_id(message_id);
                    }
                }
                self.process_parsed_server_object(
                    parsed,
                    dc_id,
                    conn_type,
                    conn_num,
                    message_id,
                    message_seq_no,
                    message_salt,
                    0,
                    0,
                );
                if conn_type == ConnectionType::Push {
                    self.send_ack_only_if_needed(dc_id, conn_type, conn_num);
                }
            }
            Err(err) => {
                log::warn!("tgnet dc={dc_id} ct={conn_type:?} deserialize failed: {err:?}");
                self.reconnect_slot(dc_id, conn_type, conn_num);
            }
        }
    }

    fn process_unencrypted_handshake_response(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        message_id: i64,
        buffer: &mut NativeByteBuffer,
        now_mono: i64,
    ) {
        let Ok(ctor) = buffer.read_uint32() else {
            return;
        };
        let is_media = matches!(conn_type, ConnectionType::GenericMedia | ConnectionType::Download);
        let now_millis = self.now_millis();
        // HandshakeStateMachine::on_server_dh_answer adds its own time_difference;
        // pass raw UTC seconds so the offset is never applied twice.
        let now_sec = (now_millis / 1000) as i32;
        let next_msg_id = self.generate_message_id();

        let action = {
            let Some(dc) = self.datacenters.get_mut(&dc_id) else {
                return;
            };
            let perm_key = dc.auth_key_perm.clone();
            let perm_key_id = dc.auth_key_perm_id;
            let temp_sid = dc
                .connections
                .get(conn_type, conn_num)
                .map_or(0, |c| c.session.get_session_id());
            let Some(hs) = dc.handshakes.iter_mut().find(|h| {
                (is_media && h.handshake_type == HandshakeType::MediaTemp)
                    || (!is_media && h.handshake_type != HandshakeType::MediaTemp)
            }) else {
                return;
            };
            let res = match ctor {
                TlResPq::CONSTRUCTOR => TlResPq::deserialize(buffer, ctor).and_then(|msg| {
                    hs.on_res_pq(&msg, message_id, next_msg_id, &self.cdn_keys)
                }),
                ServerDhParams::OK_CONSTRUCTOR | ServerDhParams::FAIL_CONSTRUCTOR => {
                    ServerDhParams::deserialize(buffer, ctor).and_then(|msg| {
                        hs.on_server_dh_params(&msg, message_id, next_msg_id, now_millis)
                    })
                }
                SetClientDhParamsAnswer::OK_CONSTRUCTOR
                | SetClientDhParamsAnswer::RETRY_CONSTRUCTOR
                | SetClientDhParamsAnswer::FAIL_CONSTRUCTOR => {
                    SetClientDhParamsAnswer::deserialize(buffer, ctor).and_then(|msg| {
                        let perm_slice = perm_key.as_deref();
                        hs.on_server_dh_answer(
                            &msg,
                            message_id,
                            next_msg_id,
                            perm_key_id,
                            temp_sid,
                            now_sec,
                            |inner, temp_key, temp_key_id| {
                                let inner_len = inner.get_object_size()?;
                                let mut ibuf = BuffersStorage::global().get_free_buffer(inner_len);
                                inner.serialize_to_stream(&mut ibuf)?;
                                let _ = (perm_slice, temp_key_id);
                                // Encrypt inner bind message under perm key? Actually MTProto binds using permanent key!
                                let perm_k = perm_slice.unwrap_or(temp_key);
                                // Handshake encrypt helper via dummy encrypt_packet (MTProto v1):
                                let dc_ro = Datacenter::new(0, dc_id, "");
                                let (enc_buf, _) = dc_ro.encrypt_packet(
                                    perm_k,
                                    perm_key_id,
                                    0,
                                    0,
                                    next_msg_id,
                                    0,
                                    ibuf.as_written_slice(),
                                    true,
                                )?;
                                Ok(enc_buf.as_bytes().to_vec())
                            },
                        )
                    })
                }
                _ => return,
            };
            let Ok(act) = res else { return; };
            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                conn.set_has_useful_data(now_mono);
                if !matches!(&act, HandshakeStepAction::None) {
                    conn.handshake_sent_at_ms = None;
                }
            }
            act
        };
        self.last_protocol_useful_data = true;

        match action {
            HandshakeStepAction::None => {}
            HandshakeStepAction::Restart => {
                log::warn!("tgnet dc={dc_id} ct={conn_type:?} handshake restart (media={is_media})");
                let channel = if is_media { ConnectionType::GenericMedia } else { ConnectionType::Generic };
                self.restart_channel_handshake(dc_id, channel);
            }
            HandshakeStepAction::NeedCdnConfig => self.load_cdn_config(dc_id),
            HandshakeStepAction::SendUnencrypted { ack_msg_id, packet } => {
                if let Some(ack_id) = ack_msg_id {
                    let ack_msg_id_gen = self.generate_message_id();
                    if let Ok(ack_pkt) = super::handshake::encode_unencrypted_handshake_packet(
                        &TlMsgsAck { msg_ids: vec![ack_id] },
                        ack_msg_id_gen,
                    ) {
                        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                                conn.send_packet(ack_pkt, false, false);
                            }
                        }
                    }
                }
                let channel = if is_media { ConnectionType::GenericMedia } else { ConnectionType::Generic };
                self.send_handshake_packet(dc_id, channel, packet);
            }
            HandshakeStepAction::Completed { ack_msg_id, completed } => {
                let ack_msg_id_gen = self.generate_message_id();
                if let Ok(ack_pkt) = super::handshake::encode_unencrypted_handshake_packet(
                    &TlMsgsAck { msg_ids: vec![ack_msg_id] },
                    ack_msg_id_gen,
                ) {
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.send_packet(ack_pkt, false, false);
                        }
                    }
                }
                self.finish_handshake(dc_id, completed);
            }
            HandshakeStepAction::StartBindTempKey {
                ack_msg_id,
                completed,
                bind_request,
                bind_msg_id,
            } => {
                let ack_msg_id_gen = self.generate_message_id();
                if let Ok(ack_pkt) = super::handshake::encode_unencrypted_handshake_packet(
                    &TlMsgsAck { msg_ids: vec![ack_msg_id] },
                    ack_msg_id_gen,
                ) {
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        dc.clear_server_salts(is_media);
                        dc.add_server_salt(completed.initial_salt, is_media);
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.send_packet(ack_pkt, false, false);
                        }
                    }
                }
                log::warn!(
                    "tgnet dc={dc_id} ct={conn_type:?} start bind {:?} temp_id={:#x} perm_id={:#x} msg_id={bind_msg_id:#x} exp={} enc_len={}",
                    completed.handshake_type,
                    completed.key_id,
                    bind_request.perm_auth_key_id,
                    bind_request.expires_at,
                    bind_request.encrypted_message.len()
                );
                let tok = self.alloc_internal_token();
                // Dispatch bind request through standard internal queue; handled cleanly in `handle_internal_rpc_success`.
                let mut req = Request::new(
                    self.instance_num,
                    tok,
                    conn_type as u32,
                    request_flag::WITHOUT_LOGIN
                        | request_flag::ENABLE_UNAUTHORIZED
                        | request_flag::USE_UNBOUND_KEY,
                    dc_id,
                    0,
                    RpcPayload::AuthBindTempAuthKey(bind_request),
                    RequestCallback::None,
                );
                req.message_id = bind_msg_id;
                self.requests_queue.push(req);
                self.process_request_queue(0, 0, None);
            }
        }
    }

    fn finish_handshake(&mut self, dc_id: u32, completed: super::handshake::HandshakeCompleted) {
        let hs_type = completed.handshake_type;
        let time_diff = completed.time_difference;
        let salt = completed.initial_salt;
        let media = hs_type == HandshakeType::MediaTemp;
        let mut start_pfs = false;

        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
            dc.clear_server_salts(media);
            dc.add_server_salt(salt, media);
            let is_cdn = dc.is_cdn_datacenter;
            dc.on_handshake_complete(completed);
            if hs_type == HandshakeType::Perm && !is_cdn && PFS_ENABLED {
                start_pfs = true;
            }
        }
        if start_pfs {
            self.begin_handshake(dc_id, HandshakeType::All, false);
        }
        self.save_config();
        if dc_id == self.current_datacenter_id
            || dc_id == self.moving_to_datacenter_id
            || self.updating_dc_settings_workaround
            || self.updating_dc_settings
        {
            self.set_time_difference_checked(time_diff);
            self.recreate_dc_sessions(dc_id, hs_type);
            self.clear_requests_for_datacenter(dc_id, hs_type);
        }
        self.process_request_queue(ConnectionType::ALL_CONNECTION_TYPES, dc_id, None);
        if hs_type == HandshakeType::Temp {
            self.service_proxy_checks(self.now_monotonic_millis());
        }
    }

    fn recreate_dc_sessions(&mut self, dc_id: u32, htype: HandshakeType) {
        let Some(dc) = self.datacenters.get_mut(&dc_id) else { return; };
        if matches!(htype, HandshakeType::All | HandshakeType::Temp | HandshakeType::Perm) {
            dc.connections.generic.iter_mut().for_each(|c| c.session.recreate_session());
            dc.connections.temp.iter_mut().for_each(|c| c.session.recreate_session());
            dc.connections.upload.iter_mut().flatten().for_each(|c| c.session.recreate_session());
            dc.connections.proxy.iter_mut().flatten().for_each(|c| c.session.recreate_session());
        }
        if matches!(htype, HandshakeType::All | HandshakeType::MediaTemp | HandshakeType::Perm) {
            dc.connections.download.iter_mut().flatten().for_each(|c| c.session.recreate_session());
            dc.connections.generic_media.iter_mut().for_each(|c| c.session.recreate_session());
        }
    }

    fn process_parsed_server_object(
        &mut self,
        obj: ParsedMtprotoObject,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        message_id: i64,
        message_seq_no: i32,
        message_salt: i64,
        inner_msg_id: i64,
        container_msg_id: i64,
    ) {
        let effective_mid = if message_id != 0 { message_id } else { inner_msg_id };
        let time_message = ((effective_mid as f64) / 4_294_967_296.0 * 1000.0) as i64;

        match obj {
            ParsedMtprotoObject::MsgsAck(_) => {}
            ParsedMtprotoObject::NewSessionCreated(created) => {
                let processed = self
                    .datacenters
                    .get(&dc_id)
                    .and_then(|dc| dc.connections.get(conn_type, conn_num))
                    .map_or(false, |c| c.session.is_session_processed(created.unique_id));
                if !processed {
                    let cur_time = self.current_time();
                    let salt = TlFutureSalt {
                        valid_since: cur_time,
                        valid_until: cur_time + 30 * 60,
                        salt: created.server_salt,
                    };
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        let is_media = dc
                            .connections
                            .get(conn_type, conn_num)
                            .map_or(conn_type.is_media() && dc.has_media_address(self.ip_strategy), |c| c.is_media_connection);
                        dc.add_server_salt(salt, is_media);
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.session.add_processed_session(created.unique_id);
                        }
                    }
                    let cur_dc = self.current_datacenter_id;
                    for req in &mut self.running_requests {
                        let req_dc = if req.datacenter_id == DEFAULT_DATACENTER_ID {
                            cur_dc
                        } else {
                            req.datacenter_id
                        };
                        let same_slot = !matches!(conn_type, ConnectionType::Download | ConnectionType::Upload)
                            || req.connection_num() == conn_num;
                        // No outstanding message exists while a server retry gate is active.
                        if same_slot && req.message_id != 0
                            && req.message_id < created.first_msg_id
                            && (req.connection_type_raw & (conn_type as u32)) != 0
                            && req_dc == dc_id
                        {
                            req.clear(true);
                        }
                    }
                    self.save_config();
                    if dc_id == self.current_datacenter_id && self.current_user_id != 0 {
                        if conn_type == ConnectionType::Push {
                            self.register_for_internal_push_updates();
                        } else if conn_type == ConnectionType::Generic {
                            if let Some(ref d) = self.delegate {
                                d.on_session_created(self.instance_num);
                            }
                        }
                    }
                }
            }
            ParsedMtprotoObject::MsgContainer(messages) => {
                for inner in messages {
                    let inner_mid = inner.msg_id;
                    let status = {
                        let Some(dc) = self.datacenters.get_mut(&dc_id) else { break; };
                        let Some(conn) = dc.connections.get_mut(conn_type, conn_num) else { break; };
                        if inner.seqno % 2 != 0 {
                            conn.session.add_message_to_confirm(inner_mid);
                        }
                        conn.session.is_message_id_processed(inner_mid)
                    };
                    if status == 2 {
                        if matches!(inner.body, ParsedMtprotoObject::Unparsed(_)) {
                            if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                                if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                                    conn.session.recreate_session();
                                }
                            }
                            self.reconnect_slot(dc_id, conn_type, conn_num);
                            return;
                        }
                    } else if status != 0 {
                        continue;
                    }
                    match inner.body {
                        ParsedMtprotoObject::Unparsed(raw) => {
                            if let Some(ref d) = self.delegate {
                                d.on_unparsed_message_received(
                                    inner_mid,
                                    raw,
                                    conn_type as u32,
                                    self.instance_num,
                                );
                            }
                        }
                        other => {
                            self.process_parsed_server_object(
                                other,
                                dc_id,
                                conn_type,
                                conn_num,
                                0,
                                inner.seqno,
                                message_salt,
                                inner_mid,
                                message_id,
                            );
                        }
                    }
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.session.add_processed_message_id(inner_mid);
                        }
                    }
                }
            }
            ParsedMtprotoObject::Pong(pong) => {
                if conn_type == ConnectionType::Push {
                    if dc_id != self.current_datacenter_id || self.pending_push_ping != Some(pong.ping_id) {
                        return;
                    }
                    if !self.registered_for_internal_push {
                        self.register_for_internal_push_updates();
                    }
                    let diff = (self.now_monotonic_millis() - self.last_push_ping_time) as i32;
                    self.current_ping_time_live = (diff + self.current_ping_time_live) / 2;
                    self.pending_push_ping = None;
                } else if conn_type == ConnectionType::Proxy {
                    if let Some(pos) = self.proxy_active_checks.iter().position(|p| {
                        p.dc_id == dc_id && p.connection_num == usize::from(conn_num) && p.ping_id == pong.ping_id
                    }) {
                        let now = self.now_monotonic_millis();
                        self.finish_proxy_check(pos, Some(now));
                        self.service_proxy_checks(now);
                    }
                } else if conn_type == ConnectionType::Generic && dc_id == self.current_datacenter_id
                    && self.pending_ping.is_some_and(|(id, _)| id == pong.ping_id)
                {
                    let now_mono = self.now_monotonic_millis();
                    let diff = (now_mono / 1000) as i32 - self.ping_time;
                    self.current_ping_time_live =
                        ((now_mono - self.ping_time_ms) as i32 + self.current_ping_time_live) / 2;
                    if diff.abs() < 10 {
                        self.current_ping_time = (diff + self.current_ping_time) / 2;
                        if effective_mid != 0 {
                            let cand = ((time_message - self.now_millis()) / 1000) as i32
                                - self.current_ping_time / 2;
                            self.set_time_difference_checked(cand);
                        }
                    }
                    self.pending_ping = None;
                }
            }
            ParsedMtprotoObject::FutureSalts(salts) => {
                let req_mid = salts.req_msg_id;
                if let Some(pos) = self.running_requests.iter().position(|r| r.responds_to_message_id(req_mid)) {
                    let req = self.running_requests.remove(pos);
                    let base_media = matches!(req.base_connection_type(), ConnectionType::GenericMedia | ConnectionType::Download);
                    let now_sec = self.current_time();
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        let media = base_media && dc.has_media_address(self.ip_strategy);
                        dc.merge_server_salts(&salts, media, now_sec);
                    }
                    self.save_config();
                    self.requesting_salts_for_dc.retain(|&id| (id & 0x3fff_ffff) != dc_id);
                }
            }
            ParsedMtprotoObject::DestroySessionRes(_) => {}
            ParsedMtprotoObject::BadMsgNotification(notif) => match notif {
                BadMsgNotification::Notification {
                    bad_msg_id,
                    bad_msg_seqno,
                    error_code,
                } => {
                    log::warn!("tgnet dc={dc_id} ct={conn_type:?} bad_msg_notification code={error_code} bad_msg_id={bad_msg_id:#x} bad_msg_seqno={bad_msg_seqno}");
                    if matches!(error_code, 16 | 17 | 19 | 32 | 33 | 64) {
                        let real_id = if message_id != 0 {
                            message_id
                        } else if container_msg_id != 0 {
                            container_msg_id
                        } else {
                            inner_msg_id
                        };
                        if real_id != 0 {
                            let t = (((real_id as u64) >> 32) as i64) * 1000;
                            let cand =
                                ((t - self.now_millis()) / 1000) as i32 - self.current_ping_time / 2;
                            self.set_time_difference_checked(cand);
                        }
                        self.recreate_dc_sessions(dc_id, HandshakeType::All);
                        self.save_config();
                        self.last_outgoing_message_id = 0;
                        self.clear_requests_for_datacenter(dc_id, HandshakeType::All);
                    } else if error_code == 20 {
                        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                            if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                                conn.session.add_message_to_confirm(bad_msg_id);
                            }
                        }
                        if let Some(req) = self
                            .running_requests
                            .iter_mut()
                            .find(|r| r.responds_to_message_id(bad_msg_id) && !r.completed)
                        {
                            req.clear(true);
                        }
                    }
                }
                BadMsgNotification::BadServerSalt { bad_msg_id, .. } => {
                    let media = self.datacenters.get(&dc_id).map_or(false, |dc| {
                        dc.connections
                            .get(conn_type, conn_num)
                            .map_or(conn_type.is_media() && dc.has_media_address(self.ip_strategy), |c| c.is_media_connection)
                    });
                    self.request_salts_for_datacenter(dc_id, media, conn_type == ConnectionType::Temp);
                    let real_id = if message_id != 0 {
                        message_id
                    } else if container_msg_id != 0 {
                        container_msg_id
                    } else {
                        inner_msg_id
                    };
                    if real_id != 0 {
                        let t = (((real_id as u64) >> 32) as i64) * 1000;
                        let cand =
                            ((t - self.now_millis()) / 1000) as i32 - self.current_ping_time / 2;
                        self.set_time_difference_checked(cand);
                        if real_id > self.last_outgoing_message_id {
                            self.last_outgoing_message_id = real_id;
                        }
                    }
                    let contains = self
                        .datacenters
                        .get(&dc_id)
                        .map_or(false, |dc| dc.contains_server_salt(message_salt, media));
                    if (conn_type as u32 & ConnectionType::Download as u32) == 0 || !contains {
                        if bad_msg_id != 0 {
                            let mut re_hs = false;
                            let cur_dc = self.current_datacenter_id;
                            for req in &mut self.running_requests {
                                if !re_hs
                                    && req.datacenter_id == dc_id
                                    && req.internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey)
                                    && req.responds_to_message_id(bad_msg_id)
                                {
                                    re_hs = true;
                                }
                                let req_dc = if req.datacenter_id == DEFAULT_DATACENTER_ID {
                                    cur_dc
                                } else {
                                    req.datacenter_id
                                };
                                if (req.connection_type_raw & ConnectionType::Download as u32) != 0
                                    && req_dc == dc_id
                                {
                                    req.retry_count = 0;
                                    req.failed_by_salt = true;
                                }
                            }
                            if re_hs {
                                self.begin_handshake(dc_id, HandshakeType::Current, false);
                            }
                        }
                        let cur_time = self.current_time();
                        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                            dc.clear_server_salts(media);
                            dc.add_server_salt(
                                TlFutureSalt {
                                    valid_since: cur_time,
                                    valid_until: cur_time + 30 * 60,
                                    salt: message_salt,
                                },
                                media,
                            );
                        }
                        self.save_config();
                        if self
                            .datacenters
                            .get(&dc_id)
                            .map_or(false, |dc| dc.has_auth_key(ConnectionType::Generic, 1, self.ip_strategy))
                        {
                            self.process_request_queue(ConnectionType::ALL_CONNECTION_TYPES, dc_id, None);
                        }
                    }
                }
            },
            ParsedMtprotoObject::MsgsStateInfo(info) => {
                if let Some(orig_id) = self.resend_requests.remove(&info.req_msg_id) {
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.session.add_message_to_confirm(orig_id);
                        }
                    }
                    if let Some(req) = self
                        .running_requests
                        .iter_mut()
                        .find(|r| r.responds_to_message_id(orig_id) && !r.completed)
                    {
                        req.clear(true);
                    }
                }
            }
            ParsedMtprotoObject::MsgDetailedInfo(info) => {
                let (answer_msg_id, request_resend, confirm) = match info {
                    MsgDetailedInfo::DetailedInfo {
                        msg_id,
                        answer_msg_id,
                        ..
                    } => {
                        let now_sec = (self.now_monotonic_millis() / 1000) as i32;
                        let mut do_resend = false;
                        let mut do_confirm = true;
                        if let Some(req) = self
                            .running_requests
                            .iter_mut()
                            .find(|r| r.responds_to_message_id(msg_id) && !r.completed)
                        {
                            if !req.cancelled
                                && (req.last_resend_time == 0
                                    || (now_sec - req.last_resend_time).abs() >= 60)
                            {
                                req.last_resend_time = now_sec;
                                do_resend = true;
                            } else {
                                do_confirm = false;
                            }
                        }
                        (answer_msg_id, do_resend, do_confirm)
                    }
                    MsgDetailedInfo::NewDetailedInfo { answer_msg_id, .. } => {
                        let processed = self
                            .datacenters
                            .get(&dc_id)
                            .and_then(|dc| dc.connections.get(conn_type, conn_num))
                            .map_or(false, |c| c.session.is_message_id_processed(message_id) != 0);
                        (answer_msg_id, !processed, true)
                    }
                };
                if request_resend {
                    let resend = TlMsgResendReq {
                        msg_ids: vec![answer_msg_id],
                    };
                    let mid = self.generate_message_id();
                    self.resend_requests.insert(mid, answer_msg_id);
                    if let Ok(len) = resend.get_object_size() {
                        let mut body = BuffersStorage::global().get_free_buffer(len);
                        if resend.serialize_to_stream(&mut body).is_ok() {
                            body.flip();
                            self.send_raw_single_control_message(dc_id, conn_type, conn_num, mid, body.as_bytes());
                        }
                    }
                } else if confirm {
                    if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                        if let Some(conn) = dc.connections.get_mut(conn_type, conn_num) {
                            conn.session.add_message_to_confirm(answer_msg_id);
                        }
                    }
                }
            }
            ParsedMtprotoObject::GzipPacked(packed) => {
                if let Ok(decompressed) = TlGzipPacked::decompress(packed.as_bytes(), 16 * 1024 * 1024) {
                    let mut dec_buf = BuffersStorage::global().get_free_buffer(decompressed.len());
                    dec_buf.as_bytes_mut()[..decompressed.len()].copy_from_slice(&decompressed);
                    let len = dec_buf.limit();
                    match deserialize_server_message(&mut dec_buf, len, 0) {
                        Ok(ParsedMtprotoObject::Unparsed(raw)) => {
                            if let Some(ref d) = self.delegate {
                                d.on_unparsed_message_received(
                                    message_id,
                                    raw,
                                    conn_type as u32,
                                    self.instance_num,
                                );
                            }
                        }
                        Ok(inner) => {
                            self.process_parsed_server_object(
                                inner,
                                dc_id,
                                conn_type,
                                conn_num,
                                message_id,
                                message_seq_no,
                                message_salt,
                                inner_msg_id,
                                container_msg_id,
                            );
                        }
                        Err(_) => {}
                    }
                }
            }
            ParsedMtprotoObject::UpdatesTooLong(_) => {
                if conn_type == ConnectionType::Push {
                    if self.network_paused || self.last_pause_time != 0 {
                        self.last_pause_time = self.now_monotonic_millis();
                    }
                    if let Some(ref d) = self.delegate {
                        d.on_internal_push_received(self.instance_num);
                    }
                } else if let Some(ref d) = self.delegate {
                    let mut b = BuffersStorage::global().get_free_buffer(4);
                    let _ = b.write_uint32(0xe317af7e);
                    b.set_position(0);
                    d.on_unparsed_message_received(message_id, b, conn_type as u32, self.instance_num);
                }
            }
            ParsedMtprotoObject::Error(err) => {
                let _ = err;
            }
            ParsedMtprotoObject::RpcError(err) => {
                let _ = err;
            }
            ParsedMtprotoObject::RpcResult {
                req_msg_id,
                mut raw_payload,
                ..
            } => {
                self.handle_rpc_result(dc_id, conn_type, req_msg_id, time_message, &mut raw_payload);
            }
            ParsedMtprotoObject::Unparsed(_) => {}
        }
    }

    fn handle_rpc_result(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        req_msg_id: i64,
        time_message: i64,
        raw_payload: &mut NativeByteBuffer,
    ) {
        // Retired replies cannot change the active account's DC or consume decompression work.
        if req_msg_id == 0 {
            return;
        }
        let Some(pos) = self.running_requests.iter().position(|r| r.responds_to_message_id(req_msg_id)) else {
            return;
        };
        let now_mono = self.now_monotonic_millis();
        if self.running_requests[pos].cancellation_expired((now_mono / 1000) as i32) {
            let req = self.running_requests.remove(pos);
            self.clear_cancelled_request(req);
            return;
        }
        if req_msg_id == self.last_invoke_after_message_id {
            self.last_invoke_after_message_id = 0;
        }

        // Unpack gzipped rpc_result if wrapped in TL_gzip_packed.
        let mut unpacked_opt: Option<PooledBuffer> = None;
        raw_payload.set_position(0);
        if raw_payload.remaining() >= 4 {
            let ctor = raw_payload.read_uint32().unwrap_or(0);
            if ctor == TlGzipPacked::CONSTRUCTOR {
                if let Ok(compressed) = TlGzipPacked::read_packed(raw_payload) {
                    if let Ok(bytes) = TlGzipPacked::decompress(compressed.as_bytes(), 16 * 1024 * 1024) {
                        let mut b = BuffersStorage::global().get_free_buffer(bytes.len());
                        b.as_bytes_mut()[..bytes.len()].copy_from_slice(&bytes);
                        b.set_position(0);
                        unpacked_opt = Some(b);
                    }
                }
            } else {
                raw_payload.set_position(0);
            }
        }
        let payload_buf: &mut NativeByteBuffer = match unpacked_opt.as_deref_mut() {
            Some(b) => b,
            None => raw_payload,
        };

        payload_buf.set_position(0);
        let top_ctor = payload_buf.read_uint32().unwrap_or(0);

        // Check if this is TL_rpc_error / TL_rpc_req_error / TL_error.
        let rpc_err: Option<(i32, String)> = match top_ctor {
            c if c == super::mtproto_scheme::TlRpcError::CONSTRUCTOR => {
                super::mtproto_scheme::TlRpcError::read_rpc_error(payload_buf)
                    .ok()
                    .map(|e| (e.error_code, e.error_message))
            }
            c if c == super::mtproto_scheme::TlRpcError::REQ_CONSTRUCTOR => {
                super::mtproto_scheme::TlRpcError::read_rpc_req_error(payload_buf)
                    .ok()
                    .map(|e| (e.error_code, e.error_message))
            }
            c if c == TlError::CONSTRUCTOR => TlError::deserialize(payload_buf, c)
                .ok()
                .map(|e| (e.code, e.text)),
            _ => None,
        };

        if let Some((303, ref msg)) = rpc_err {
            // FILE_MIGRATE belongs to FileLoadOperation and only changes that file's route.
            if !self.running_requests[pos].cancelled {
                for prefix in ["NETWORK_MIGRATE_", "PHONE_MIGRATE_", "USER_MIGRATE_"] {
                    if let Some(target_dc) = msg.strip_prefix(prefix).and_then(|n| n.parse::<u32>().ok()) {
                        if (1..DEFAULT_DATACENTER_ID).contains(&target_dc) && target_dc != self.current_datacenter_id {
                            self.move_to_datacenter(target_dc);
                            return;
                        }
                    }
                }
            }
        }

        let mut discard_response = false;
        let mut is_error = false;
        let mut allow_init_connection = true;
        let mut need_logout = false;
        let mut cleanup_target: Option<(bool, i32)> = None;
        let mut rehandshake: Option<HandshakeType> = None;
        let mut retry_requests_from_dc: Option<(u32, u32)> = None;

        let (is_bind_temp, req_token, raw_dc_id, req_message_id, req_flags, req_internal_kind, cb_on_complete) = {
            let req = &self.running_requests[pos];
            (
                req.internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey),
                req.request_token,
                req.datacenter_id,
                req.message_id,
                req.request_flags,
                req.internal_kind.clone(),
                matches!(req.callback, RequestCallback::Java { on_complete: true, .. }),
            )
        };
        let req_dc = self.resolve_dc_id(raw_dc_id);
        let req = &mut self.running_requests[pos];

        if let Some((code, ref err_text)) = rpc_err {
            log::warn!("tgnet rpc_error dc={dc_id} ct={conn_type:?} code={code} text={err_text}");
            allow_init_connection = false;
            if code == 401 && err_text.contains("AUTH_KEY_PERM_EMPTY") {
                discard_response = true;
                req.min_start_time = (now_mono / 1000) as i32 + 1;
                req.start_time = 0;
                let has_media = self.datacenters.get(&dc_id).map_or(false, |dc| {
                    !dc.is_cdn_datacenter && dc.has_media_address(self.ip_strategy)
                });
                let conn_media = self.datacenters.get(&dc_id).and_then(|dc| {
                    dc.connections.get(conn_type, req.connection_num()).map(|c| c.is_media_connection)
                });
                let media = has_media && conn_media.unwrap_or_else(|| req.is_media_request());
                rehandshake = Some(if media { HandshakeType::MediaTemp } else { HandshakeType::Temp });
            } else if code == 403 && err_text.contains("INTEGRITY_CHECK_CLASSIC_") {
                discard_response = true;
                let rest = &err_text["INTEGRITY_CHECK_CLASSIC_".len()..];
                if let Some(us) = rest.find('_') {
                    let project = &rest[..us];
                    let nonce = &rest[us + 1..];
                    req.awaiting_integrity_check = true;
                    req.awaiting_captcha_check = false;
                    req.start_time = 0;
                    req.start_time_millis = 0;
                    if let Some(ref d) = self.delegate {
                        d.on_integrity_check_classic(self.instance_num, req_token, project, nonce);
                    }
                }
            } else if code == 403
                && err_text.contains("RECAPTCHA_CHECK_")
                && req.captcha_check_generation < MAX_CAPTCHA_CHECKS
                && self.delegate.is_some()
            {
                discard_response = true;
                let rest = &err_text["RECAPTCHA_CHECK_".len()..];
                if let Some((us, sep_len)) = rest.find("__").map(|i| (i, 2)).or_else(|| rest.find('_').map(|i| (i, 1))) {
                    let action = &rest[..us];
                    let key_id = rest.get(us + sep_len..).unwrap_or("");
                    req.awaiting_integrity_check = false;
                    req.awaiting_captcha_check = true;
                    req.captcha_check_generation += 1;
                    req.start_time = 0;
                    req.start_time_millis = 0;
                    let gen = req.captcha_check_generation;
                    if let Some(ref d) = self.delegate {
                        d.on_captcha_check(self.instance_num, req_token, gen, action, key_id);
                    }
                }
            } else {
                let process_even_failed = code == 500 && err_text.contains("AUTH_RESTART");
                let is_worker_busy = code == 500 && err_text.contains("WORKER_BUSY_TOO_LONG_RETRY");
                let fail_server_errors =
                    (req.request_flags & request_flag::FAIL_ON_SERVER_ERRORS) == 0 || process_even_failed;
                let except_flood_wait =
                    (req.request_flags & request_flag::FAIL_ON_SERVER_ERRORS_EXCEPT_FLOOD_WAIT) != 0;

                if fail_server_errors && (code == 500 || code < 0) {
                    if err_text.contains("MSG_WAIT_FAILED") {
                        req.start_time = 0;
                        req.start_time_millis = 0;
                        req.request_flags |= request_flag::RESEND_AFTER;
                    } else {
                        req.min_start_time = if is_worker_busy {
                            0
                        } else {
                            req.start_time + req.server_failure_count.min(10) as i32
                        };
                        req.server_failure_count += 1;
                    }
                    discard_response = true;
                } else if fail_server_errors && code == -504 {
                    discard_response = (req.request_flags & request_flag::IGNORE_FLOOD_WAIT) == 0;
                    req.failed_by_flood_wait = 2;
                    req.start_time = 0;
                    req.start_time_millis = 0;
                    req.min_start_time = (now_mono / 1000) as i32 + 2;
                } else if (fail_server_errors || except_flood_wait)
                    && code == 420
                    && (req.request_flags & request_flag::IGNORE_FLOOD_WAIT) == 0
                    && !err_text.contains("STORY_SEND_FLOOD")
                {
                    let mut wait_time = 2;
                    let mut is_premium_fw = false;
                    discard_response = true;
                    if let Some(idx) = err_text.find("FLOOD_PREMIUM_WAIT_") {
                        is_premium_fw = true;
                        wait_time = err_text[idx + "FLOOD_PREMIUM_WAIT_".len()..].parse::<i32>().unwrap_or(2).max(2);
                    } else if let Some(idx) = err_text.find("FLOOD_WAIT_") {
                        wait_time = err_text[idx + "FLOOD_WAIT_".len()..].parse::<i32>().unwrap_or(2).max(2);
                    } else if let Some(idx) = err_text.find("SLOWMODE_WAIT_") {
                        wait_time = err_text[idx + "SLOWMODE_WAIT_".len()..].parse::<i32>().unwrap_or(2).max(2);
                        discard_response = false;
                    }
                    req.premium_flood_wait = is_premium_fw;
                    req.failed_by_flood_wait = wait_time;
                    req.start_time = 0;
                    req.start_time_millis = 0;
                    req.min_start_time = (now_mono / 1000) as i32 + wait_time;
                    if is_premium_fw {
                        let is_up = (req.connection_type_raw & ConnectionType::Upload as u32) != 0;
                        if let Some(ref d) = self.delegate {
                            d.on_premium_flood_wait(self.instance_num, req_token, is_up);
                        }
                    }
                } else if fail_server_errors && code == 400 {
                    if err_text.contains("MSG_WAIT_TIMEOUT") || err_text.contains("MSG_WAIT_FAILED") {
                        discard_response = true;
                        req.start_time = 0;
                        req.start_time_millis = 0;
                        req.request_flags |= request_flag::RESEND_AFTER;
                    } else if err_text.contains("ENCRYPTED_MESSAGE_INVALID") && is_bind_temp {
                        let exp = match &req.payload {
                            RpcPayload::AuthBindTempAuthKey(b) => b.expires_at,
                            _ => 0,
                        };
                        log::warn!(
                            "tgnet bind ENCRYPTED_MESSAGE_INVALID dc={dc_id} ct={conn_type:?} msg_id={req_message_id:#x} time_diff={} expires_at={exp}",
                            self.time_difference
                        );
                        let is_default_dc = dc_id == self.current_datacenter_id;
                        need_logout = is_default_dc;
                        cleanup_target = Some((true, if is_default_dc { -1 } else { dc_id as i32 }));
                    }
                }
            }

            if !discard_response && code == 401
                && !err_text.contains("SESSION_PASSWORD_NEEDED")
                && dc_id != self.current_datacenter_id
                && dc_id != self.moving_to_datacenter_id
            {
                // Authorization recovery retains the original Java callback.
                // Classify it before any terminal completion is delivered.
                discard_response = true;
                req.retry_count = 0;
                if (req.connection_type_raw & (ConnectionType::Download as u32 | ConnectionType::Upload as u32)) != 0 {
                    retry_requests_from_dc = Some((req.connection_type_raw, dc_id));
                }
                if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                    dc.authorized = false;
                    dc.exporting_authorization = false;
                }
                self.save_config();
            } else if !discard_response {
                if let Some(ref kind) = req_internal_kind {
                    match kind {
                        InternalRequestKind::AuthExportAuthorization(target_dc_id) => {
                            if let Some(d) = self.datacenters.get_mut(target_dc_id) {
                                d.exporting_authorization = false;
                            }
                        }
                        InternalRequestKind::AuthImportAuthorization => {
                            if let Some(d) = self.datacenters.get_mut(&dc_id) {
                                d.exporting_authorization = false;
                            }
                        }
                        InternalRequestKind::HelpGetConfig => {
                            self.updating_dc_settings = false;
                            self.updating_dc_settings_workaround = false;
                        }
                        InternalRequestKind::HelpGetCdnConfig => {
                            self.loading_cdn_keys = false;
                        }
                        InternalRequestKind::AccountRegisterDevice => {
                            self.registering_for_push = false;
                        }
                        _ => {}
                    }
                }
                is_error = true;
                if let RequestCallback::Java { on_complete: true, .. } = req.callback {
                    if let Some(ref d) = self.delegate {
                        d.on_request_complete(
                            self.instance_num,
                            req_token,
                            None,
                            code,
                            Some(err_text),
                            self.current_network_type,
                            time_message,
                            req.message_id,
                            req_dc as i32,
                        );
                    }
                }
                req.completed_sent = true;

                if code == 401 {
                    if err_text.contains("SESSION_PASSWORD_NEEDED") {
                        // ignored
                    } else if dc_id == self.current_datacenter_id || dc_id == self.moving_to_datacenter_id {
                        if (req.connection_type_raw & ConnectionType::Generic as u32) != 0
                            && (req.request_flags & (request_flag::ENABLE_UNAUTHORIZED | request_flag::WITHOUT_LOGIN)) == 0
                            && self.current_user_id != 0
                        {
                            log::warn!(
                                "tgnet logout trigger=http_401 instance={} dc={} moving_dc={} err={}",
                                self.instance_num,
                                dc_id,
                                self.moving_to_datacenter_id,
                                err_text
                            );
                            self.current_user_id = 0;
                            self.current_user_premium = false;
                            need_logout = true;
                            cleanup_target = Some((false, -1));
                        }
                    }
                } else if self.current_user_id == 0 && code == 406 && err_text.contains("AUTH_KEY_DUPLICATED") {
                    cleanup_target = Some((true, dc_id as i32));
                }
            }
        } else {
            // A delayed dropped_running reply never extends the original cancellation deadline.
            if !discard_response {
                if let Some(kind) = req_internal_kind {
                    payload_buf.set_position(4);
                    self.handle_internal_rpc_success(dc_id, conn_type, req_msg_id, kind, top_ctor, payload_buf);
                } else if cb_on_complete {
                    let total_len = payload_buf.limit();
                    let mut resp_buf = BuffersStorage::global().get_free_buffer(total_len);
                    resp_buf.as_bytes_mut()[..total_len].copy_from_slice(payload_buf.as_bytes());
                    resp_buf.set_position(0);
                    resp_buf.set_limit(total_len);
                    if let Some(ref d) = self.delegate {
                        d.on_request_complete(
                            self.instance_num,
                            req_token,
                            Some(resp_buf),
                            0,
                            None,
                            self.current_network_type,
                            time_message,
                            req_message_id,
                            req_dc as i32,
                        );
                    }
                }
                if let Some(cur_pos) = self
                    .running_requests
                    .get(pos)
                    .filter(|r| r.request_token == req_token)
                    .map(|_| pos)
                    .or_else(|| self.running_requests.iter().position(|r| r.request_token == req_token))
                {
                    self.running_requests[cur_pos].completed_sent = true;
                }
            }
        }

        let _ = req_flags;
        if let Some(hs_t) = rehandshake {
            let is_cur_hs = self.datacenters.get(&dc_id).map_or(false, |d| {
                d.is_handshaking(hs_t == HandshakeType::MediaTemp)
            });
            if !is_cur_hs {
                if let Some(d) = self.datacenters.get_mut(&dc_id) {
                    d.clear_auth_key(hs_t);
                }
                self.save_config();
                self.begin_handshake(dc_id, hs_t, false);
            }
        }

        // handle_internal_rpc_success (e.g. AuthBindTempAuthKey -> finish_handshake ->
        // clear_requests_for_datacenter) may remove or reorder running_requests.
        let cur_pos = self
            .running_requests
            .get(pos)
            .filter(|r| r.request_token == req_token)
            .map(|_| pos)
            .or_else(|| self.running_requests.iter().position(|r| r.request_token == req_token));
        if !discard_response {
            if allow_init_connection && !is_error {
                if let Some(p) = cur_pos {
                    let (is_init_req, is_init_media_req) = {
                        let req_ro = &self.running_requests[p];
                        (req_ro.is_init_request, req_ro.is_init_media_request)
                    };
                    let mut save = false;
                    if let Some(d) = self.datacenters.get_mut(&dc_id) {
                        if is_init_req && d.last_init_version != self.current_version {
                            d.last_init_version = self.current_version;
                            save = true;
                        } else if is_init_media_req && d.last_init_media_version != self.current_version {
                            d.last_init_media_version = self.current_version;
                            save = true;
                        }
                    }
                    if save {
                        self.save_config();
                    }
                }
            }
            if let Some(p) = cur_pos {
                self.running_requests[p].completed = true;
                self.running_requests.remove(p);
            }
            self.remove_request_from_guid(req_token);
        } else if let Some(p) = cur_pos {
            let req_mut = &mut self.running_requests[p];
            req_mut.clear(false);
        }

        if need_logout {
            if let Some(ref d) = self.delegate {
                d.on_logout(self.instance_num);
            }
        }
        if let Some((reset, tid)) = cleanup_target {
            self.clean_up(reset, tid);
        }

        if let Some((ct, target_dc)) = retry_requests_from_dc {
            self.process_request_queue(ct, target_dc, None);
        } else {
            self.process_request_queue(0, 0, None);
        }
    }

    fn handle_internal_rpc_success(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        req_msg_id: i64,
        kind: InternalRequestKind,
        ctor: u32,
        stream: &mut NativeByteBuffer,
    ) {
        match kind {
            InternalRequestKind::HelpGetConfig => {
                let workaround = self.updating_dc_settings_workaround;
                if self.updating_dc_settings_again && !workaround {
                    self.updating_dc_settings = false;
                    self.updating_dc_settings_again = false;
                    for d in self.datacenters.values_mut() {
                        d.last_init_version = 0;
                        d.last_init_media_version = 0;
                    }
                    self.update_dc_settings(0, false, false);
                    return;
                }
                if let Ok(cfg) = TlConfig::deserialize(stream, ctor) {
                    self.apply_tl_config(&cfg, workaround);
                    if let Some(ref d) = self.delegate {
                        d.on_update_config(&cfg, self.instance_num);
                    }
                }
                if workaround {
                    self.updating_dc_settings_workaround = false;
                } else {
                    self.updating_dc_settings = false;
                }
            }
            InternalRequestKind::HelpGetCdnConfig => {
                if let Ok(cfg) = TlCdnConfig::deserialize(stream, ctor) {
                    self.cdn_keys.apply_cdn_config(&cfg);
                    self.cdn_keys.save(&self.config_path);
                    let dcs = std::mem::take(&mut self.cdn_waiting_dcs);
                    for wait_dc in dcs {
                        self.begin_handshake(wait_dc, HandshakeType::Current, false);
                    }
                }
                self.loading_cdn_keys = false;
            }
            InternalRequestKind::AccountRegisterDevice => {
                self.registered_for_internal_push = ctor == TlBool::TRUE_CONSTRUCTOR;
                self.save_config();
                self.registering_for_push = false;
            }
            InternalRequestKind::AuthExportAuthorization(target_dc_id) => {
                if let Ok(res) = TlAuthExportedAuthorization::deserialize(stream, ctor) {
                    let imp = TlAuthImportAuthorization {
                        id: res.id,
                        bytes: res.bytes,
                    };
                    let tok = self.alloc_internal_token();
                    self.enqueue_request(
                        RpcPayload::AuthImportAuthorization(imp),
                        RequestCallback::None,
                        request_flag::ENABLE_UNAUTHORIZED | request_flag::WITHOUT_LOGIN,
                        target_dc_id,
                        ConnectionType::Generic as u32,
                        true,
                        tok,
                        0,
                        None,
                    );
                } else if let Some(d) = self.datacenters.get_mut(&target_dc_id) {
                    d.exporting_authorization = false;
                }
            }
            InternalRequestKind::AuthImportAuthorization => {
                if let Ok(_auth) = AuthAuthorization::deserialize(stream, ctor) {
                    if let Some(d) = self.datacenters.get_mut(&dc_id) {
                        d.authorized = true;
                        d.exporting_authorization = false;
                    }
                    self.save_config();
                    self.process_request_queue(ConnectionType::ALL_CONNECTION_TYPES, dc_id, None);
                } else if let Some(d) = self.datacenters.get_mut(&dc_id) {
                    d.exporting_authorization = false;
                }
                if self.moving_to_datacenter_id == dc_id {
                    self.moving_authorization = None;
                    self.current_datacenter_id = dc_id;
                    self.moving_to_datacenter_id = DEFAULT_DATACENTER_ID;
                    self.save_config();
                    self.process_request_queue(0, 0, None);
                }
            }
            InternalRequestKind::AuthBindTempAuthKey => {
                let is_media = conn_type.is_media();
                let target_hs_type = if is_media {
                    HandshakeType::MediaTemp
                } else {
                    HandshakeType::Temp
                };
                if ctor == TlBool::TRUE_CONSTRUCTOR {
                    let completed = self.datacenters.get(&dc_id).and_then(|d| {
                        let idx = d
                            .handshakes
                            .iter()
                            .position(|h| {
                                h.stage == HandshakeStage::BindingTempKey
                                    && h.pending_bind_msg_id == req_msg_id
                            })
                            .or_else(|| {
                                d.handshakes.iter().position(|h| {
                                    h.stage == HandshakeStage::BindingTempKey
                                        && h.handshake_type == target_hs_type
                                })
                            })?;
                        let hs = &d.handshakes[idx];
                        let key = hs.temp_pending_key?;
                        let key_id = hs.temp_pending_key_id;
                        let ht = hs.handshake_type;
                        let td = hs.time_difference;
                        let salt = hs.initial_salt.unwrap_or(TlFutureSalt {
                            valid_since: 0,
                            valid_until: 0,
                            salt: 0,
                        });
                        Some(super::handshake::HandshakeCompleted {
                            handshake_type: ht,
                            key_id,
                            auth_key: key,
                            time_difference: td,
                            initial_salt: salt,
                        })
                    });
                    if let Some(c) = completed {
                        log::warn!("tgnet dc={dc_id} ct={conn_type:?} bound temp key {:?} ok", c.handshake_type);
                        self.finish_handshake(dc_id, c);
                    } else {
                        log::warn!("tgnet dc={dc_id} ct={conn_type:?} bind ok but no matching BindingTempKey handshake");
                    }
                } else {
                    log::warn!("tgnet dc={dc_id} ct={conn_type:?} bind temp key returned ctor={ctor:#x}, restarting {target_hs_type:?}");
                    if let Some(d) = self.datacenters.get_mut(&dc_id) {
                        d.handshakes.retain(|h| h.handshake_type != target_hs_type);
                    }
                    self.begin_handshake(dc_id, target_hs_type, true);
                }
            }
            _ => {}
        }
    }

    fn apply_tl_config(&mut self, cfg: &TlConfig, workaround: bool) {
        self.client_blocked = (cfg.flags & 256) != 0;
        if !workaround {
            let mut update_in = cfg.expires - self.current_time();
            if update_in <= 0 {
                update_in = 120;
            }
            self.last_dc_update_time =
                (self.now_monotonic_millis() / 1000) as i32 - DC_UPDATE_TIME + update_in;
        }

        #[derive(Default)]
        struct Acc {
            v4: Vec<TcpAddress>,
            v6: Vec<TcpAddress>,
            v4_dl: Vec<TcpAddress>,
            v6_dl: Vec<TcpAddress>,
            is_cdn: bool,
        }
        let mut by_dc: BTreeMap<u32, Acc> = BTreeMap::new();
        for opt in &cfg.dc_options {
            let entry = by_dc.entry(opt.id as u32).or_default();
            if opt.cdn {
                entry.is_cdn = true;
            }
            let list = match (opt.media_only, opt.ipv6) {
                (true, true) => &mut entry.v6_dl,
                (true, false) => &mut entry.v4_dl,
                (false, true) => &mut entry.v6,
                (false, false) => &mut entry.v4,
            };
            if !list.iter().any(|a| a.address == opt.ip_address && a.port == opt.port) {
                let secret = opt
                    .secret
                    .as_deref()
                    .map(|s| String::from_utf8_lossy(s).into_owned())
                    .unwrap_or_default();
                let addr = TcpAddress::new(opt.ip_address.clone(), opt.port, opt.flags, secret);
                if opt.this_port_only {
                    list.insert(0, addr);
                } else {
                    list.push(addr);
                }
            }
        }
        if !by_dc.is_empty() {
            for (dc_id, acc) in by_dc {
                let cdn_bit = if acc.is_cdn { tcp_address_flag::CDN } else { 0 };
                let dc = self.datacenters.entry(dc_id).or_insert_with(|| {
                    Datacenter::new(self.instance_num, dc_id, &self.config_path)
                });
                dc.replace_addresses(acc.v4, cdn_bit);
                dc.replace_addresses(acc.v6, cdn_bit | tcp_address_flag::IPV6);
                dc.replace_addresses(acc.v4_dl, cdn_bit | tcp_address_flag::DOWNLOAD);
                dc.replace_addresses(acc.v6_dl, cdn_bit | tcp_address_flag::DOWNLOAD | tcp_address_flag::IPV6);
                if dc_id == self.moving_to_datacenter_id {
                    self.moving_to_datacenter_id = DEFAULT_DATACENTER_ID;
                    self.move_to_datacenter(dc_id);
                }
            }
            self.save_config();
            self.process_request_queue(ConnectionType::ALL_CONNECTION_TYPES, 0, None);
        }
    }

    fn enqueue_request(
        &mut self,
        raw_payload: RpcPayload,
        callback: RequestCallback,
        flags: u32,
        datacenter_id: u32,
        connection_type_raw: u32,
        immediate: bool,
        request_token: i32,
        download_size: u32,
        java_lease: Option<JavaRequestLease>,
    ) {
        if self.tokens_to_be_cancelled.remove(&request_token) {
            self.remove_request_from_guid(request_token);
            if matches!(callback, RequestCallback::Java { .. }) {
                if let Some(ref d) = self.delegate {
                    d.on_request_clear(self.instance_num, request_token, true);
                }
            }
            return;
        }
        let mut req = Request::new(
            self.instance_num,
            request_token,
            connection_type_raw,
            flags,
            datacenter_id,
            download_size,
            raw_payload,
            callback,
        );
        req.java_lease = java_lease;
        if req.internal_kind == Some(InternalRequestKind::RpcDropAnswer) {
            req.arm_cancel_timeout((self.now_monotonic_millis() / 1000) as i32);
        }
        self.wrap_request_in_layer(&mut req);
        if self.current_user_id == 0 && (flags & request_flag::WITHOUT_LOGIN) == 0 {
            self.waiting_login_requests.push(req);
        } else {
            self.requests_queue.push(req);
            if immediate {
                self.process_request_queue(0, 0, None);
            }
        }
    }

    fn wrap_request_in_layer(&mut self, req: &mut Request) {
        // Queue drains revisit the same payload while the DC is unavailable.
        // is_need_layer() also sees the API request inside an existing wrapper.
        if req.has_init_flag() || !req.payload.is_need_layer() {
            return;
        }
        let dc_id = self.resolve_dc_id(req.datacenter_id);
        let (has_media, last_init, last_init_media, is_cdn) = match self.datacenters.get(&dc_id) {
            Some(dc) => (
                dc.has_media_address(self.ip_strategy),
                dc.last_init_version,
                dc.last_init_media_version,
                dc.is_cdn_datacenter,
            ),
            None => return, // Wait for the DC's media and CDN settings before wrapping.
        };
        if req.need_init_request(has_media, last_init, last_init_media, self.current_version) {
            if dc_id == self.current_datacenter_id {
                self.register_for_internal_push_updates();
            }
            let media = PFS_ENABLED && req.is_media_request() && has_media;
            if media {
                req.is_init_media_request = true;
            } else {
                req.is_init_request = true;
            }
            let mut flags = self
                .delegate
                .as_ref()
                .map_or(0, |d| d.get_init_flags(self.instance_num));
            flags |= 2;
            let mut proxy = None;
            if !self.proxy_address.is_empty() && !self.proxy_secret.is_empty() {
                flags |= 1;
                proxy = Some(TlInputClientProxy {
                    address: self.proxy_address.clone(),
                    port: i32::from(self.proxy_port),
                });
            }

            let is_official_api = self.current_api_id == 4 || self.current_api_id == 6;
            let mut params = Vec::new();
            if !self.current_reg_id.is_empty() && !self.current_reg_id.starts_with("__") {
                params.push(TlJsonObjectValue {
                    key: "device_token".to_string(),
                    value: JsonValue::String(self.current_reg_id.clone()),
                });
            }
            if is_official_api && !self.cert_fingerprint.is_empty() {
                params.push(TlJsonObjectValue {
                    key: "data".to_string(),
                    value: JsonValue::String(self.cert_fingerprint.clone()),
                });
            }
            if is_official_api {
                params.push(TlJsonObjectValue {
                    key: "installer".to_string(),
                    value: JsonValue::String(self.installer.clone()),
                });
            }
            params.push(TlJsonObjectValue {
                key: "package_id".to_string(),
                value: JsonValue::String(self.package.clone()),
            });
            params.push(TlJsonObjectValue {
                key: "tz_offset".to_string(),
                value: JsonValue::Number(f64::from(self.current_device_timezone)),
            });
            if self.current_performance_class != -1 {
                params.push(TlJsonObjectValue {
                    key: "perf_cat".to_string(),
                    value: JsonValue::Number(f64::from(self.current_performance_class + 1)),
                });
            }

            let (device_model, system_version, lang_code, app_version, lang_pack) =
                sanitize_init_connection_fields(
                    is_cdn,
                    &self.current_device_model,
                    &self.current_system_version,
                    &self.current_app_version,
                    &self.current_lang_code,
                );

            let inner = std::mem::replace(&mut req.payload, RpcPayload::HelpGetConfig);
            let init_conn = RpcPayload::InitConnection {
                flags,
                api_id: self.current_api_id,
                device_model,
                system_version,
                app_version,
                system_lang_code: self.current_system_lang_code.clone(),
                lang_pack,
                lang_code,
                proxy,
                params,
                query: Box::new(inner),
            };
            req.payload = RpcPayload::InvokeWithLayer {
                layer: self.current_layer,
                query: Box::new(init_conn),
            };
        }
    }

    fn fail_local_request(&mut self, req: Request, dc_id: u32, code: i32, text: &'static str) {
        self.remove_request_from_guid(req.request_token);
        if self.last_invoke_after_message_id == req.message_id {
            self.last_invoke_after_message_id = 0;
        }
        if req.completed_sent {
            return;
        }
        match req.callback {
            RequestCallback::Java { on_complete: true, .. } => {
                if let Some(ref delegate) = self.delegate {
                    delegate.on_request_complete(
                        self.instance_num, req.request_token, None, code, Some(text),
                        self.current_network_type, 0, req.message_id, dc_id as i32,
                    );
                }
            }
            RequestCallback::Internal(Some(callback)) => {
                callback(Err(TlError::new(code, text)), self.current_network_type, 0, req.message_id, dc_id);
            }
            _ => {}
        }
    }

    fn process_request_queue(
        &mut self,
        connection_types: u32,
        target_dc: u32,
        connected_num: Option<u8>,
    ) {
        let now_millis = self.now_monotonic_millis();
        let current_time = (now_millis / 1000) as i32;

        let mut has_invoke_after_message = false;
        let mut has_invoke_wait_message = false;

        let mut generic_batches: BTreeMap<u32, Vec<(i64, i32, i32, bool, bool, bool, PooledBuffer)>> =
            BTreeMap::new();
        let mut media_batches: BTreeMap<u32, Vec<(i64, i32, i32, bool, bool, bool, PooledBuffer)>> =
            BTreeMap::new();
        let mut temp_batches: BTreeMap<u32, Vec<(i64, i32, i32, bool, bool, bool, PooledBuffer)>> =
            BTreeMap::new();
        let mut direct_sends: Vec<(u32, ConnectionType, u8, i64, i32, i32, bool, PooledBuffer, bool)> =
            Vec::new();
        let mut unknown_dcs: Vec<u32> = Vec::new();
        let mut needed_dcs: Vec<(u32, ConnectionType)> = Vec::new();
        let mut unauth_dcs: Vec<u32> = Vec::new();

        // A request can leave the running set only once per pass. Record the
        // terminal result so GUID, invoke-after and callbacks are retired together.
        enum RunningChange {
            Requeue,
            Cancelled,
            Failed(u32, i32, &'static str),
        }
        let mut changes = Vec::new();
        for idx in 0..self.running_requests.len() {
            let req = &self.running_requests[idx];
            if req.cancellation_expired(current_time) {
                changes.push((idx, RunningChange::Cancelled));
                continue;
            }
            if req.cancelled {
                continue;
            }
            let (
                raw_dc_id,
                req_flags,
                base_ct,
                cnum,
                req_start_time,
                req_internal_kind,
                need_init_res,
                has_init_flag,
                is_need_layer,
            ) = {
                let dc_id_preview = if req.datacenter_id == DEFAULT_DATACENTER_ID {
                    self.current_datacenter_id
                } else {
                    req.datacenter_id
                };
                let (has_media, last_iv, last_imv) = self
                    .datacenters
                    .get(&dc_id_preview)
                    .map_or((false, 0, 0), |d| {
                        (
                            d.has_media_address(self.ip_strategy),
                            d.last_init_version,
                            d.last_init_media_version,
                        )
                    });
                (
                    req.datacenter_id,
                    req.request_flags,
                    req.base_connection_type(),
                    req.connection_num(),
                    req.start_time,
                    req.internal_kind.clone(),
                    req.need_init_request(has_media, last_iv, last_imv, self.current_version),
                    req.has_init_flag(),
                    req.payload.is_need_layer(),
                )
            };

            let dc_id = if raw_dc_id == DEFAULT_DATACENTER_ID {
                if self.moving_to_datacenter_id != DEFAULT_DATACENTER_ID {
                    continue;
                }
                self.current_datacenter_id
            } else {
                raw_dc_id
            };
            if (req_flags & request_flag::RESEND_AFTER) != 0 {
                has_invoke_wait_message = true;
                if has_invoke_after_message {
                    continue;
                }
            }
            if !has_invoke_after_message && (req_flags & request_flag::INVOKE_AFTER) != 0 {
                has_invoke_after_message = true;
            }

            if (req_flags & request_flag::TRY_DIFFERENT_DC) != 0
                && req_internal_kind != Some(InternalRequestKind::HelpGetConfig)
                && req_start_time != 0 && (current_time - req_start_time).abs() >= 30
            {
                changes.push((idx, RunningChange::Requeue));
                continue;
            }

            let is_bind_temp = req_internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey);
            let allow_unbound = if (req_flags & request_flag::USE_UNBOUND_KEY) != 0 && is_bind_temp { 1 } else { 0 };
            let Some((is_cdn, has_key, authorized, needs_connect)) = self.datacenters.get(&dc_id).map(|dc| {
                (
                    dc.is_cdn_datacenter,
                    dc.has_auth_key(base_ct, allow_unbound, self.ip_strategy),
                    dc.authorized,
                    // EOF, discard or a timer expiring offline can leave running
                    // RPCs without a writer. Push and proxy have separate lifecycles.
                    dc.connections.get(base_ct, cnum).map_or(true, |c| {
                        !matches!(base_ct, ConnectionType::Push | ConnectionType::Proxy)
                            && c.is_disconnected() && !self.network_paused
                    }),
                )
            }) else {
                if !unknown_dcs.contains(&dc_id) {
                    unknown_dcs.push(dc_id);
                }
                continue;
            };
            if is_cdn {
                self.running_requests[idx].request_flags |= request_flag::ENABLE_UNAUTHORIZED;
            }
            let effective_flags = self.running_requests[idx].request_flags;
            if need_init_res && !has_init_flag && is_need_layer {
                changes.push((idx, RunningChange::Requeue));
                continue;
            }
            if !has_key {
                if !needed_dcs.contains(&(dc_id, base_ct)) {
                    needed_dcs.push((dc_id, base_ct));
                }
                continue;
            } else if (effective_flags & request_flag::ENABLE_UNAUTHORIZED) == 0
                && !authorized
                && raw_dc_id != DEFAULT_DATACENTER_ID
                && raw_dc_id != self.current_datacenter_id
            {
                if !unauth_dcs.contains(&dc_id) {
                    unauth_dcs.push(dc_id);
                }
                continue;
            }

            if needs_connect {
                self.connect_slot(dc_id, base_ct, cnum);
            }
            let conn_tok = self
                .datacenters
                .get(&dc_id)
                .and_then(|d| d.connections.get(base_ct, cnum))
                .map_or(0, |c| c.connection_token);
            if !self.network_available || conn_tok == 0 {
                continue;
            }

            let force_this = (connection_types & (base_ct as u32)) != 0
                && dc_id == target_dc
                && connected_num.map_or(true, |n| n == cnum);
            let (timed_out, retry_allowed) = {
                let req = &self.running_requests[idx];
                let max_timeout = if base_ct == ConnectionType::Generic { 8 } else { 30 };
                // Queue rejection is not a dispatched RPC timeout. Retry on
                // the next drain, including the first seconds after startup.
                let due = req.connection_token == 0 && req.start_time == 0
                    || (current_time - req.start_time).abs() > max_timeout;
                let allowed = current_time >= req.min_start_time
                    || (req.failed_by_flood_wait != 0
                        && (req.min_start_time - current_time) > req.failed_by_flood_wait)
                    || (req.failed_by_flood_wait == 0
                        && (current_time - req.min_start_time).abs() >= 60);
                (due, allowed)
            };
            let awaiting_gate = {
                let req = &self.running_requests[idx];
                req.awaiting_integrity_check || req.awaiting_captcha_check
            };
            if (force_this || timed_out) && retry_allowed && !awaiting_gate {
                // Preserve the original response ID until a salt retry is due.
                // Clearing it on every scan makes a startup send at t=0 look rejected.
                if req_internal_kind == Some(InternalRequestKind::GetFutureSalts) {
                    let req = &mut self.running_requests[idx];
                    if req.connection_token != 0 && req.message_id != 0 {
                        req.add_respond_message_id(req.message_id);
                        req.clear(false);
                    }
                }
                if !force_this
                    && self.running_requests[idx].connection_token > 0
                    && self.running_requests[idx].connection_token == conn_tok
                {
                    continue;
                }
                {
                    let req = &mut self.running_requests[idx];
                    if req.connection_token != 0 && req.connection_token != conn_tok {
                        req.last_resend_time = 0;
                        req.is_resending = true;
                    }
                    let was_dispatched = req.connection_token != 0;
                    if was_dispatched {
                        req.retry_count += 1;
                    }
                    if !req.failed_by_salt {
                        if base_ct == ConnectionType::Download && was_dispatched && (req.failed_by_flood_wait == 0 || !timed_out) {
                            let retry_max = if (req.request_flags & request_flag::FORCE_DOWNLOAD) != 0 {
                                20
                            } else {
                                12
                            };
                            if req.retry_count >= retry_max && !req.premium_flood_wait {
                                changes.push((idx, RunningChange::Failed(dc_id, -123, "RETRY_LIMIT")));
                                continue;
                            }
                        }
                    } else {
                        req.failed_by_salt = false;
                    }
                }

                if self.running_requests[idx].message_seq_no == 0 {
                    let is_not_proxy = (self.running_requests[idx].connection_type_raw
                        & ConnectionType::Proxy as u32)
                        == 0;
                    let seq = self
                        .datacenters
                        .get_mut(&dc_id)
                        .and_then(|d| d.connections.get_mut(base_ct, cnum))
                        .map_or(0, |c| c.session.generate_message_seq_no(is_not_proxy))
                        as i32;
                    let mid = self.generate_message_id();
                    let req = &mut self.running_requests[idx];
                    req.message_seq_no = seq;
                    if req.message_id == 0 {
                        req.message_id = mid;
                    }
                }
                let req = &mut self.running_requests[idx];
                req.start_time = current_time;
                req.start_time_millis = now_millis;
                req.connection_token = conn_tok;
                req.pending_quick_ack = None;
                let after_id = self.invoke_after_by_token.get(&req.request_token)
                    .filter(|(mid, _)| *mid == req.message_id)
                    .map(|&(_, after)| after);
                if let Ok(body_buf) = req.payload.serialize_with_invoke_after(after_id) {
                    req.serialized_length = body_buf.limit();
                    let invoke_after = (req.request_flags & request_flag::INVOKE_AFTER) != 0
                        && (req.request_flags & request_flag::RESEND_AFTER) == 0;
                    let quick_ack = (req.request_flags & request_flag::NEED_QUICK_ACK) != 0;
                    let item = (
                        req.message_id,
                        req.message_seq_no,
                        req.request_token,
                        invoke_after,
                        quick_ack,
                        req.is_resending,
                        body_buf,
                    );
                    match base_ct {
                        ConnectionType::Generic => generic_batches.entry(dc_id).or_default().push(item),
                        ConnectionType::GenericMedia => media_batches.entry(dc_id).or_default().push(item),
                        ConnectionType::Temp => temp_batches.entry(dc_id).or_default().push(item),
                        ConnectionType::Proxy | ConnectionType::Download | ConnectionType::Upload => {
                            let notify_write = base_ct != ConnectionType::Proxy && matches!(
                                req.callback, RequestCallback::Java { on_write_to_socket: true, .. }
                            );
                            direct_sends.push((
                                dc_id,
                                base_ct,
                                cnum,
                                item.0,
                                item.1,
                                item.2,
                                item.5,
                                item.6,
                                notify_write,
                            ));
                        }
                        _ => {}
                    }
                } else {
                    changes.push((idx, RunningChange::Failed(dc_id, -1003, "SERIALIZATION_FAILED")));
                }
            }
        }

        let requeued_start = self.requests_queue.len();
        for (idx, change) in changes.into_iter().rev() {
            let req = self.running_requests.remove(idx);
            match change {
                RunningChange::Requeue => self.requests_queue.push(req),
                RunningChange::Cancelled => self.clear_cancelled_request(req),
                RunningChange::Failed(dc, code, text) => self.fail_local_request(req, dc, code, text),
            }
        }
        self.requests_queue[requeued_start..].reverse();

        // Rebuild quotas after removals so retries never charge a slot twice.
        // Sized chunks have byte budgets (large/small), legacy downloads use a
        // count, and cancellation control messages have their own DC quota.
        let mut generic_running_count = 0usize;
        let mut upload_running_count = 0usize;
        let mut dl_running_count: HashMap<u32, usize> = HashMap::new();
        let mut dl_cancel_count: HashMap<u32, usize> = HashMap::new();
        let mut dl_budget = DownloadRequestBudget::new(self.current_user_premium);
        for req in &self.running_requests {
            if req.cancelled {
                continue;
            }
            match req.base_connection_type() {
                ConnectionType::Generic | ConnectionType::GenericMedia if req.failed_by_flood_wait == 0 => {
                    generic_running_count += 1;
                }
                ConnectionType::Upload => upload_running_count += 1,
                ConnectionType::Download => {
                    let dc_id = self.resolve_dc_id(req.datacenter_id);
                    if req.is_cancel_request() {
                        *dl_cancel_count.entry(dc_id).or_default() += 1;
                    } else if req.download_size == 0 {
                        *dl_running_count.entry(dc_id).or_default() += 1;
                    } else {
                        dl_budget.account(dc_id, (req.request_flags & request_flag::SMALL_DOWNLOAD) != 0,
                            req.download_size);
                    }
                }
                _ => {}
            }
        }

        // 2. Drain requestsQueue.
        let old_queue = std::mem::take(&mut self.requests_queue);
        for mut req in old_queue {
            if req.cancelled || req.cancellation_expired(current_time) {
                self.clear_cancelled_request(req);
                continue;
            }
            // Other downloads eventually release their quota, but this part
            // could never fit even in an empty lane. Retire its callback now.
            if req.base_connection_type() == ConnectionType::Download
                && !req.is_cancel_request() && !dl_budget.can_fit(req.download_size)
            {
                let dc_id = self.resolve_dc_id(req.datacenter_id);
                self.fail_local_request(req, dc_id, -1004, "DOWNLOAD_SIZE_EXCEEDS_BUDGET");
                continue;
            }
            if has_invoke_wait_message
                && (req.request_flags & request_flag::INVOKE_AFTER) != 0
                && (req.request_flags & request_flag::RESEND_AFTER) == 0
            {
                req.request_flags |= request_flag::RESEND_AFTER;
            }
            if has_invoke_after_message && (req.request_flags & request_flag::RESEND_AFTER) != 0 {
                self.requests_queue.push(req);
                continue;
            }
            if !has_invoke_after_message && (req.request_flags & request_flag::INVOKE_AFTER) != 0 {
                has_invoke_after_message = true;
            }
            let mut dc_id = req.datacenter_id;
            if dc_id == DEFAULT_DATACENTER_ID {
                if self.moving_to_datacenter_id != DEFAULT_DATACENTER_ID {
                    self.requests_queue.push(req);
                    continue;
                }
                dc_id = self.current_datacenter_id;
            }

            if (req.request_flags & request_flag::TRY_DIFFERENT_DC) != 0 {
                let expired = if self.updating_dc_settings && req.internal_kind == Some(InternalRequestKind::HelpGetConfig) {
                    // Zero is a valid monotonic start during application startup.
                    current_time - self.updating_dc_start_time >= 60
                } else {
                    let req_start = req.start_time;
                    req.start_time = 0;
                    req.start_time_millis = 0;
                    req_start != 0 && (current_time - req_start).abs() >= 30
                };
                if expired {
                    let all_dc: Vec<u32> = self
                        .datacenters
                        .iter()
                        .filter(|(&id, d)| id != dc_id && !d.is_cdn_datacenter)
                        .map(|(&id, _)| id)
                        .collect();
                    if !all_dc.is_empty() {
                        let mut b = [0u8; 1];
                        rand::thread_rng().fill_bytes(&mut b);
                        dc_id = all_dc[usize::from(b[0]) % all_dc.len()];
                        if req.internal_kind == Some(InternalRequestKind::HelpGetConfig) {
                            self.updating_dc_start_time = current_time;
                            req.datacenter_id = dc_id;
                        } else {
                            self.current_datacenter_id = dc_id;
                        }
                    }
                }
            }

            let is_bind_temp = req.internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey);
            let allow_unbound = if (req.request_flags & request_flag::USE_UNBOUND_KEY) != 0 && is_bind_temp { 1 } else { 0 };
            if !self.datacenters.contains_key(&dc_id) {
                if !unknown_dcs.contains(&dc_id) {
                    unknown_dcs.push(dc_id);
                }
                self.requests_queue.push(req);
                continue;
            }

            // Re-wrap if initConnection is needed now.
            self.wrap_request_in_layer(&mut req);

            let base_ct = req.base_connection_type();
            let cnum = req.connection_num();
            let (has_key, is_authorized) = {
                let dc = self.datacenters.get(&dc_id).unwrap();
                (
                    dc.has_auth_key(base_ct, allow_unbound, self.ip_strategy),
                    dc.authorized,
                )
            };
            if !has_key {
                if !needed_dcs.contains(&(dc_id, base_ct)) {
                    needed_dcs.push((dc_id, base_ct));
                }
                self.requests_queue.push(req);
                continue;
            } else if (req.request_flags & request_flag::ENABLE_UNAUTHORIZED) == 0
                && !is_authorized
                && req.datacenter_id != DEFAULT_DATACENTER_ID
                && req.datacenter_id != self.current_datacenter_id
            {
                if !unauth_dcs.contains(&dc_id) {
                    unauth_dcs.push(dc_id);
                }
                self.requests_queue.push(req);
                continue;
            }

            if self
                .datacenters
                .get(&dc_id)
                .and_then(|d| d.connections.get(base_ct, cnum))
                .map_or(true, |c| c.is_disconnected())
            {
                self.connect_slot(dc_id, base_ct, cnum);
            }
            let conn_tok = self
                .datacenters
                .get(&dc_id)
                .and_then(|d| d.connections.get(base_ct, cnum))
                .map_or(0, |c| c.connection_token);

            // Connecting sockets already have a writer, but no token. Sending
            // there would dispatch the same RPC again on the Connected event.
            if conn_tok == 0 {
                self.requests_queue.push(req);
                continue;
            }

            match base_ct {
                ConnectionType::Generic | ConnectionType::GenericMedia => {
                    if allow_unbound == 0 && generic_running_count >= MAX_GENERAL_REQUESTS {
                        self.requests_queue.push(req);
                        continue;
                    }
                    generic_running_count += 1;
                }
                ConnectionType::Download => {
                    if !self.network_available {
                        self.requests_queue.push(req);
                        continue;
                    }
                    if !req.is_cancel_request() && req.download_size != 0 {
                        if !dl_budget.acquire(dc_id, (req.request_flags & request_flag::SMALL_DOWNLOAD) != 0,
                            req.download_size)
                        {
                            self.requests_queue.push(req);
                            continue;
                        }
                    } else {
                        let (counts, limit) = if req.is_cancel_request() {
                            (&mut dl_cancel_count, MAX_DOWNLOAD_REQUESTS_CANCELS)
                        } else if self.current_user_premium {
                            (&mut dl_running_count, MAX_DOWNLOAD_REQUESTS_PREMIUM)
                        } else {
                            (&mut dl_running_count, MAX_DOWNLOAD_REQUESTS)
                        };
                        let used = counts.entry(dc_id).or_default();
                        if *used >= limit {
                            self.requests_queue.push(req);
                            continue;
                        }
                        *used += 1;
                    }
                }
                ConnectionType::Proxy | ConnectionType::Temp => {
                    if !self.network_available {
                        self.requests_queue.push(req);
                        continue;
                    }
                }
                ConnectionType::Upload => {
                    if !self.network_available || upload_running_count >= MAX_UPLOAD_REQUESTS {
                        self.requests_queue.push(req);
                        continue;
                    }
                    upload_running_count += 1;
                }
                ConnectionType::Push => {}
            }

            if req.message_id == 0 {
                req.message_id = self.generate_message_id();
            }
            if (req.request_flags & request_flag::CAN_COMPRESS) != 0 {
                req.request_flags &= !request_flag::CAN_COMPRESS;
                let _ = req.payload.try_compress_if_smaller();
            }
            req.message_seq_no = self
                .datacenters
                .get_mut(&dc_id)
                .and_then(|d| d.connections.get_mut(base_ct, cnum))
                .map_or(0, |c| {
                    c.session
                        .generate_message_seq_no((req.connection_type_raw & ConnectionType::Proxy as u32) == 0)
                }) as i32;
            if is_bind_temp {
                let sid = self.datacenters.get(&dc_id)
                    .and_then(|d| d.connections.get(base_ct, cnum))
                    .map_or(0, |c| c.session.get_session_id());
                log::warn!("tgnet dc={dc_id} ct={base_ct:?} dispatch bind msg_id={:#x} seq_no={} sid={sid:#x}", req.message_id, req.message_seq_no);
            }
            req.start_time = current_time;
            req.start_time_millis = now_millis;
            req.connection_token = conn_tok;
            req.pending_quick_ack = None;

            let invoke_after = (req.request_flags & request_flag::INVOKE_AFTER) != 0
                && (req.request_flags & request_flag::RESEND_AFTER) == 0;
            let quick_ack = (req.request_flags & request_flag::NEED_QUICK_ACK) != 0;

            let after_id = if invoke_after && base_ct == ConnectionType::Generic {
                self.compute_invoke_after_msg_id(&generic_batches, dc_id, req.message_id)
            } else {
                None
            };
            let Ok(body_buf) = req.payload.serialize_with_invoke_after(after_id) else {
                self.fail_local_request(req, dc_id, -1003, "SERIALIZATION_FAILED");
                continue;
            };
            if invoke_after && base_ct == ConnectionType::Generic {
                self.last_invoke_after_message_id = req.message_id;
            }
            if let Some(after) = after_id {
                self.invoke_after_by_token.insert(req.request_token, (req.message_id, after));
            }
            req.serialized_length = body_buf.limit();

            let msg_item = (
                req.message_id,
                req.message_seq_no,
                req.request_token,
                invoke_after,
                quick_ack,
                req.is_resending,
                body_buf,
            );
            self.running_requests.push(req);

            match base_ct {
                ConnectionType::Generic => generic_batches.entry(dc_id).or_default().push(msg_item),
                ConnectionType::GenericMedia => media_batches.entry(dc_id).or_default().push(msg_item),
                ConnectionType::Temp => temp_batches.entry(dc_id).or_default().push(msg_item),
                ConnectionType::Proxy | ConnectionType::Download | ConnectionType::Upload => {
                    direct_sends.push((
                        dc_id,
                        base_ct,
                        cnum,
                        msg_item.0,
                        msg_item.1,
                        msg_item.2,
                        msg_item.5,
                        msg_item.6,
                        false, // The existing Java write callback is for retries.
                    ));
                }
                _ => {}
            }
        }

        // Destroy stale sessions if generic connection ready.
        let cur_dc = self.current_datacenter_id;
        let generic_ready = self
            .datacenters
            .get(&cur_dc)
            .and_then(|d| d.connections.generic.as_ref())
            .map_or(false, |c| c.connection_token != 0);
        if generic_ready && !self.sessions_to_destroy.is_empty() && (current_time - self.last_destroy_session_request_time).abs() > 2 {
            self.last_destroy_session_request_time = current_time;
            let sid = self.sessions_to_destroy.remove(0);
            let destroy = TlDestroySession { session_id: sid };
            if let Ok(len) = destroy.get_object_size() {
                let mut b = BuffersStorage::global().get_free_buffer(len);
                if destroy.serialize_to_stream(&mut b).is_ok() {
                    b.flip();
                    let mid = self.generate_message_id();
                    let seq = self
                        .datacenters
                        .get_mut(&cur_dc)
                        .and_then(|d| d.connections.generic.as_mut())
                        .map_or(0, |c| c.session.generate_message_seq_no(false)) as i32;
                    generic_batches
                        .entry(cur_dc)
                        .or_default()
                        .push((mid, seq, 0, false, false, false, b));
                }
            }
        }

        // Ensure ack-only slots flush even when no outgoing requests exist.
        let dc_ids: Vec<u32> = self.datacenters.keys().copied().collect();
        for did in dc_ids {
            if let Some(d) = self.datacenters.get(&did) {
                if !generic_batches.contains_key(&did)
                    && d.connections.generic.as_ref().map_or(false, |c| c.connection_token != 0 && c.session.has_messages_to_confirm())
                {
                    generic_batches.insert(did, Vec::new());
                }
                if !media_batches.contains_key(&did)
                    && d.connections.generic_media.as_ref().map_or(false, |c| c.connection_token != 0 && c.session.has_messages_to_confirm())
                {
                    media_batches.insert(did, Vec::new());
                }
                if !temp_batches.contains_key(&did)
                    && d.connections.temp.as_ref().map_or(false, |c| c.connection_token != 0 && c.session.has_messages_to_confirm())
                {
                    temp_batches.insert(did, Vec::new());
                }
            }
        }

        for (did, msgs) in generic_batches {
            self.send_batch_to_connection(did, ConnectionType::Generic, 0, msgs, true, true);
        }
        for (did, msgs) in temp_batches {
            self.send_batch_to_connection(did, ConnectionType::Temp, 0, msgs, false, true);
        }
        for (did, msgs) in media_batches {
            self.send_batch_to_connection(did, ConnectionType::GenericMedia, 0, msgs, false, true);
        }
        for (did, ct, cnum, mid, seq, rid, fc, buf, notify_write) in direct_sends {
            let accepted = self.send_batch_to_connection(
                did,
                ct,
                cnum,
                vec![(mid, seq, rid, false, false, fc, buf)],
                false,
                ct != ConnectionType::Proxy,
            );
            if accepted && notify_write {
                if let Some(ref d) = self.delegate {
                    d.on_request_write_to_socket(self.instance_num, rid);
                }
            }
        }

        if !unknown_dcs.is_empty() {
            self.update_dc_settings(0, false, false);
        }
        for (did, ct) in needed_dcs {
            let is_media = matches!(ct, ConnectionType::GenericMedia | ConnectionType::Download)
                && self.datacenters.get(&did).map_or(false, |d| d.has_media_address(self.ip_strategy));
            let hs_type = if is_media { HandshakeType::MediaTemp } else { HandshakeType::Temp };
            let should_start = did != self.moving_to_datacenter_id
                && self.datacenters.get(&did).map_or(false, |d| {
                    !d.is_handshaking(is_media) && !d.has_auth_key(ct, 1, self.ip_strategy)
                });
            if should_start {
                self.begin_handshake(did, hs_type, true);
            }
        }
        if self.current_user_id != 0 {
            for did in unauth_dcs {
                if did != self.current_datacenter_id
                    && did != self.moving_to_datacenter_id
                    && self.datacenters.get(&did).map_or(false, |d| !d.exporting_authorization)
                {
                    self.export_authorization(did);
                }
            }
        }
    }

    fn compute_invoke_after_msg_id(
        &self,
        _batches: &BTreeMap<u32, Vec<(i64, i32, i32, bool, bool, bool, PooledBuffer)>>,
        _dc_id: u32,
        current_msg_id: i64,
    ) -> Option<i64> {
        let mut max_id = 0i64;
        if self.last_invoke_after_message_id != 0 {
            let time_msg = (self.last_invoke_after_message_id as f64 / 4_294_967_296.0) as i32;
            if self.current_time() - time_msg <= 5 {
                max_id = self.last_invoke_after_message_id;
            }
        }
        for req in &self.running_requests {
            if (req.request_flags & request_flag::INVOKE_AFTER) != 0 && req.message_id > max_id {
                max_id = req.message_id;
            }
        }
        if max_id != 0 && max_id != current_msg_id {
            Some(max_id)
        } else {
            None
        }
    }

    /// Whether all RPCs entered the writer queue. ACKs have separate rollback.
    fn send_batch_to_connection(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        mut messages: Vec<(i64, i32, i32, bool, bool, bool, PooledBuffer)>,
        report_ack: bool,
        with_confirmation: bool,
    ) -> bool {
        let mut pending_ack_ids = Vec::new();
        let mut ack_message_id = None;
        if with_confirmation {
            let ack_ids = self
                .datacenters
                .get_mut(&dc_id)
                .and_then(|d| d.connections.get_mut(conn_type, conn_num))
                .map(|c| c.session.take_messages_to_confirm())
                .unwrap_or_default();
            if !ack_ids.is_empty() {
                let ack = TlMsgsAck { msg_ids: ack_ids };
                if let Ok(len) = ack.get_object_size() {
                    let mut b = BuffersStorage::global().get_free_buffer(len);
                    if ack.serialize_to_stream(&mut b).is_ok() {
                        b.flip();
                        let mid = self.generate_message_id();
                        ack_message_id = Some(mid);
                        let seq = self
                            .datacenters
                            .get_mut(&dc_id)
                            .and_then(|d| d.connections.get_mut(conn_type, conn_num))
                            .map_or(0, |c| c.session.generate_message_seq_no(false)) as i32;
                        messages.push((mid, seq, 0, false, false, false, b));
                    }
                }
                pending_ack_ids = ack.msg_ids;
            }
        }
        let cur_time_ms = self.now_millis() + i64::from(self.time_difference) * 1000;
        let now_sec = self.current_time();

        // Chunk messages (~3 KB per MTProto frame/container).
        let mut chunk = Vec::new();
        let mut chunk_size = 0usize;
        let mut req_ids = Vec::new();
        let total = messages.len();
        let mut message_iter = messages.into_iter().enumerate();
        let mut unsent_request_ids = Vec::new();
        while let Some((idx, item)) = message_iter.next() {
            chunk_size += item.6.limit();
            chunk.push(item);
            if chunk_size >= 3 * 1024 || idx == total - 1 {
                req_ids.clear();
                req_ids.extend(chunk.iter().filter(|m| m.2 != 0).map(|m| m.2));
                let request_ack = report_ack && chunk.iter().any(|m| m.4);
                let contains_ack = chunk.iter().any(|m| Some(m.0) == ack_message_id);
                let encrypted_res = (|| {
                    let container_mid = self.generate_message_id();
                    let (container_seq, sid, is_media) = {
                        let dc = self.datacenters.get_mut(&dc_id)?;
                        let c = dc.connections.get_mut(conn_type, conn_num)?;
                        (
                            c.session.generate_message_seq_no(false) as i32,
                            c.session.get_session_id(),
                            c.is_media_connection,
                        )
                    };
                    let (frame_mid, frame_seq, frame_body) = if chunk.len() == 1 {
                        let single = chunk.pop().unwrap();
                        let msg_time = ((single.0 as f64) / 4_294_967_296.0 * 1000.0) as i64;
                        if single.5 || msg_time < cur_time_ms - 30_000 || msg_time > cur_time_ms + 25_000 {
                            let wrapped = wrap_in_container(std::iter::once((single.0, single.1, &single.6)));
                            (container_mid, container_seq, wrapped)
                        } else {
                            (single.0, single.1, single.6)
                        }
                    } else {
                        let wrapped = wrap_in_container(chunk.iter().map(|m| (m.0, m.1, &m.6)));
                        (container_mid, container_seq, wrapped)
                    };

                    let dc = self.datacenters.get_mut(&dc_id)?;
                    let salt = dc.get_server_salt(is_media, now_sec);
                    let (auth_key, auth_key_id) = dc.get_auth_key_for_media(is_media, false, 1)?;
                    dc.encrypt_packet(
                        auth_key,
                        auth_key_id,
                        salt,
                        sid,
                        frame_mid,
                        frame_seq,
                        frame_body.as_bytes(),
                        false,
                    ).ok()
                })();
                let mut sent = false;
                if let Some((pkt, quick_ack_id)) = encrypted_res {
                    if let Some(conn) = self.datacenters.get_mut(&dc_id)
                        .and_then(|dc| dc.connections.get_mut(conn_type, conn_num))
                    {
                        sent = conn.send_packet(pkt, request_ack, true);
                        if sent && contains_ack {
                            pending_ack_ids.clear();
                        }
                        if sent && request_ack {
                            req_ids.sort_unstable();
                            for req in &mut self.running_requests {
                                if req.request_flags & request_flag::NEED_QUICK_ACK != 0
                                    && req_ids.binary_search(&req.request_token).is_ok()
                                {
                                    req.pending_quick_ack = Some((dc_id, conn.generation, quick_ack_id));
                                }
                            }
                        }
                    }
                }
                if !sent {
                    // Requests are staged as running before this batch is sent.
                    // Leave only accepted packets bound to the connection token;
                    // otherwise the retry loop waits forever for a reconnect.
                    unsent_request_ids.extend(req_ids);
                    unsent_request_ids.extend(message_iter.filter_map(|(_, m)| (m.2 != 0).then_some(m.2)));
                    break;
                }
                chunk.clear();
                chunk_size = 0;
            }
        }
        if !unsent_request_ids.is_empty() {
            unsent_request_ids.sort_unstable();
            for request in &mut self.running_requests {
                if unsent_request_ids.binary_search(&request.request_token).is_ok() {
                    request.connection_token = 0;
                    request.pending_quick_ack = None;
                    request.start_time = 0;
                    request.start_time_millis = 0;
                }
            }
        }
        // A saturated/closed socket queue, missing auth key or encoding failure
        // must not discard confirmations before they have entered the writer.
        if !pending_ack_ids.is_empty() {
            if let Some(conn) = self.datacenters.get_mut(&dc_id)
                .and_then(|dc| dc.connections.get_mut(conn_type, conn_num))
            {
                for id in pending_ack_ids {
                    conn.session.add_message_to_confirm(id);
                }
            }
        }
        unsent_request_ids.is_empty()
    }

    fn send_raw_single_control_message(
        &mut self,
        dc_id: u32,
        conn_type: ConnectionType,
        conn_num: u8,
        msg_id: i64,
        body: &[u8],
    ) -> bool {
        let now_sec = self.current_time();
        let ip_strategy = self.ip_strategy;
        let (seq, sid, is_media) = match self.datacenters.get_mut(&dc_id) {
            Some(d) => match d.connections.get_mut(conn_type, conn_num) {
                Some(c) => (
                    c.session.generate_message_seq_no(false) as i32,
                    c.session.get_session_id(),
                    c.is_media_connection,
                ),
                None => return false,
            },
            None => return false,
        };
        let Some(dc) = self.datacenters.get_mut(&dc_id) else { return false; };
        let salt = dc.get_server_salt(is_media, now_sec);
        let Some((ak, ak_id)) = dc.get_auth_key(conn_type, false, 1, ip_strategy) else { return false; };
        if let Ok((pkt, _)) = dc.encrypt_packet(ak, ak_id, salt, sid, msg_id, seq, body, false) {
            if let Some(c) = dc.connections.get_mut(conn_type, conn_num) {
                return c.send_packet(pkt, false, true);
            }
        }
        false
    }

    fn send_ack_only_if_needed(&mut self, dc_id: u32, conn_type: ConnectionType, conn_num: u8) {
        self.send_batch_to_connection(dc_id, conn_type, conn_num, Vec::new(), false, true);
    }

    fn send_ping(&mut self, dc_id: u32, use_push: bool) {
        if !self.network_available || (use_push && self.current_user_id == 0) {
            return;
        }
        let conn_type = if use_push { ConnectionType::Push } else { ConnectionType::Generic };
        let has_key = self
            .datacenters
            .get(&dc_id)
            .map_or(false, |d| d.has_auth_key(conn_type, 0, self.ip_strategy));
        if !has_key {
            return;
        }
        if self
            .datacenters
            .get(&dc_id)
            .and_then(|d| d.connections.get(conn_type, 0))
            .map_or(true, |c| c.is_disconnected())
        {
            self.connect_slot(dc_id, conn_type, 0);
        }
        let tok = self
            .datacenters
            .get(&dc_id)
            .and_then(|d| d.connections.get(conn_type, 0))
            .map_or(0, |c| c.connection_token);
        if tok == 0 {
            return;
        }
        let ping_id = self.last_ping_id.wrapping_add(1);
        let ping = TlPingDelayDisconnect {
            ping_id,
            disconnect_delay: if use_push { 60 * 7 } else if self.test_backend { 10 } else { 35 },
        };
        let Ok(len) = ping.get_object_size() else { return; };
        let mut b = BuffersStorage::global().get_free_buffer(len);
        if ping.serialize_to_stream(&mut b).is_err() {
            return;
        }
        b.flip();
        let mid = self.generate_message_id();
        if !self.send_raw_single_control_message(dc_id, conn_type, 0, mid, b.as_bytes()) {
            return;
        }
        // A connecting or backpressured writer has not sent a ping. Only start
        // timing once it accepts the packet, independently on each channel.
        self.last_ping_id = ping_id;
        let now = self.now_monotonic_millis();
        if use_push {
            self.last_push_ping_time = now;
            self.pending_push_ping = Some(ping_id);
            let mut offset = [0u8; 1];
            rand::thread_rng().fill_bytes(&mut offset);
            self.next_ping_time_offset = 60_000 * 3 + i64::from(offset[0] % 40) - 20;
        } else {
            self.last_ping_time = now;
            self.ping_time_ms = now;
            self.ping_time = (now / 1000) as i32;
            let first = self.pending_ping.map_or(now, |(_, first)| first);
            self.pending_ping = Some((ping_id, first));
        }
    }

    fn request_salts_for_datacenter(&mut self, dc_id: u32, media: bool, use_temp: bool) {
        let mut key = dc_id;
        if use_temp {
            key |= 0x8000_0000;
        }
        if media {
            key |= 0x4000_0000;
        }
        if self.requesting_salts_for_dc.contains(&key) {
            return;
        }
        self.requesting_salts_for_dc.push(key);
        let ct = if media {
            ConnectionType::GenericMedia
        } else if use_temp {
            ConnectionType::Temp
        } else {
            ConnectionType::Generic
        };
        let tok = self.alloc_internal_token();
        self.enqueue_request(
            RpcPayload::GetFutureSalts(TlGetFutureSalts { num: 32 }),
            RequestCallback::None,
            request_flag::WITHOUT_LOGIN
                | request_flag::ENABLE_UNAUTHORIZED
                | request_flag::USE_UNBOUND_KEY,
            dc_id,
            ct as u32,
            true,
            tok,
            0,
            None,
        );
    }

    fn clear_requests_for_datacenter(&mut self, dc_id: u32, htype: HandshakeType) {
        let mut stale_bind_handshakes: Vec<HandshakeType> = Vec::new();
        if let Some(dc) = self.datacenters.get_mut(&dc_id) {
            dc.exporting_authorization = false;
            dc.handshakes.retain(|h| {
                let matches_hs = matches!(htype, HandshakeType::Perm | HandshakeType::All)
                    || h.handshake_type == htype;
                if matches_hs && h.stage == HandshakeStage::BindingTempKey {
                    log::warn!("tgnet dc={dc_id} clear_requests_for_datacenter({htype:?}) dropping BindingTempKey pending_id={:#x}", h.temp_pending_key_id);
                    stale_bind_handshakes.push(h.handshake_type);
                    return false;
                }
                true
            });
        }
        let mut i = 0;
        while i < self.running_requests.len() {
            let r_dc = self.resolve_dc_id(self.running_requests[i].datacenter_id);
            if r_dc != dc_id {
                i += 1;
                continue;
            }
            let r_media = self.running_requests[i].is_media_request();
            if matches!(htype, HandshakeType::Perm | HandshakeType::All)
                || (htype == HandshakeType::MediaTemp && r_media)
                || (htype == HandshakeType::Temp && !r_media)
            {
                if self.running_requests[i].internal_kind == Some(InternalRequestKind::AuthBindTempAuthKey) {
                    // Sessions were recreated; the signed temp_session_id inside
                    // encrypted_message is stale and would fail with ENCRYPTED_MESSAGE_INVALID.
                    self.running_requests.remove(i);
                    let r_hs = if r_media { HandshakeType::MediaTemp } else { HandshakeType::Temp };
                    if !stale_bind_handshakes.contains(&r_hs) {
                        stale_bind_handshakes.push(r_hs);
                    }
                    continue;
                }
                if let Some(kind) = self.running_requests[i].internal_kind.clone() {
                    match kind {
                        InternalRequestKind::HelpGetConfig => {
                            self.updating_dc_settings = false;
                            self.updating_dc_settings_workaround = false;
                        }
                        InternalRequestKind::HelpGetCdnConfig => {
                            self.loading_cdn_keys = false;
                        }
                        InternalRequestKind::AccountRegisterDevice => {
                            self.registering_for_push = false;
                        }
                        InternalRequestKind::AuthExportAuthorization(target_dc) => {
                            if let Some(d) = self.datacenters.get_mut(&target_dc) {
                                d.exporting_authorization = false;
                            }
                        }
                        _ => {}
                    }
                }
                self.running_requests[i].clear(true);
            }
            i += 1;
        }
        let cur_dc = self.current_datacenter_id;
        self.requests_queue.retain(|r| {
            if r.internal_kind != Some(InternalRequestKind::AuthBindTempAuthKey) {
                return true;
            }
            let r_dc = if r.datacenter_id == DEFAULT_DATACENTER_ID {
                cur_dc
            } else {
                r.datacenter_id
            };
            if r_dc != dc_id {
                return true;
            }
            let r_media = r.is_media_request();
            let drop_it = matches!(htype, HandshakeType::Perm | HandshakeType::All)
                || (htype == HandshakeType::MediaTemp && r_media)
                || (htype == HandshakeType::Temp && !r_media);
            if drop_it {
                let r_hs = if r_media { HandshakeType::MediaTemp } else { HandshakeType::Temp };
                if !stale_bind_handshakes.contains(&r_hs) {
                    stale_bind_handshakes.push(r_hs);
                }
            }
            !drop_it
        });
        for hs_type in stale_bind_handshakes {
            self.begin_handshake(dc_id, hs_type, false);
        }
    }

    fn register_for_internal_push_updates(&mut self) {
        if self.registering_for_push || self.current_user_id == 0 {
            return;
        }
        self.registered_for_internal_push = false;
        self.registering_for_push = true;
        let tok = self.alloc_internal_token();
        let reg = TlAccountRegisterDevice {
            token_type: 7,
            token: (self.push_session_id as u64).to_string(),
        };
        self.enqueue_request(
            RpcPayload::AccountRegisterDevice(reg),
            RequestCallback::None,
            0,
            DEFAULT_DATACENTER_ID,
            ConnectionType::Generic as u32,
            true,
            tok,
            0,
            None,
        );
    }

    fn export_authorization(&mut self, target_dc_id: u32) {
        if let Some(d) = self.datacenters.get_mut(&target_dc_id) {
            if d.exporting_authorization || d.is_cdn_datacenter {
                return;
            }
            d.exporting_authorization = true;
        } else {
            return;
        }
        let tok = self.alloc_internal_token();
        self.enqueue_request(
            RpcPayload::AuthExportAuthorization(TlAuthExportAuthorization {
                dc_id: target_dc_id as i32,
            }),
            RequestCallback::None,
            0,
            DEFAULT_DATACENTER_ID,
            ConnectionType::Generic as u32,
            true,
            tok,
            0,
            None,
        );
    }

    fn move_to_datacenter(&mut self, dc_id: u32) {
        if self.moving_to_datacenter_id == dc_id {
            return;
        }
        self.moving_to_datacenter_id = dc_id;
        self.clear_requests_for_datacenter(self.current_datacenter_id, HandshakeType::All);
        if !self.datacenters.contains_key(&dc_id) {
            self.update_dc_settings(0, false, false);
            return;
        }
        self.recreate_dc_sessions(dc_id, HandshakeType::All);
        self.clear_requests_for_datacenter(dc_id, HandshakeType::All);
        let need_hs = self.datacenters.get(&dc_id).map_or(false, |d| {
            !d.has_auth_key(ConnectionType::Generic, 0, self.ip_strategy) && !d.is_handshaking_any()
        });
        if need_hs {
            if let Some(d) = self.datacenters.get_mut(&dc_id) {
                d.clear_server_salts(false);
                d.clear_server_salts(true);
            }
            self.begin_handshake(dc_id, HandshakeType::All, true);
        }
        if let Some(auth_bytes) = self.moving_authorization.take() {
            let tok = self.alloc_internal_token();
            self.enqueue_request(
                RpcPayload::AuthImportAuthorization(TlAuthImportAuthorization {
                    id: self.current_user_id,
                    bytes: auth_bytes,
                }),
                RequestCallback::None,
                request_flag::WITHOUT_LOGIN,
                dc_id,
                ConnectionType::Generic as u32,
                true,
                tok,
                0,
                None,
            );
        } else {
            self.current_datacenter_id = dc_id;
            self.moving_to_datacenter_id = DEFAULT_DATACENTER_ID;
            self.save_config();
            self.process_request_queue(0, 0, None);
        }
    }

    fn update_dc_settings(&mut self, dc_num: u32, workaround: bool, if_loading_try_again: bool) {
        if workaround {
            if self.updating_dc_settings_workaround {
                return;
            }
            self.updating_dc_settings_workaround = true;
        } else {
            if self.updating_dc_settings {
                if if_loading_try_again {
                    self.updating_dc_settings_again = true;
                }
                return;
            }
            self.updating_dc_settings = true;
            self.updating_dc_start_time = (self.now_monotonic_millis() / 1000) as i32;
        }
        let tok = self.alloc_internal_token();
        let dc = if dc_num == 0 { self.current_datacenter_id } else { dc_num };
        let ct = if workaround { ConnectionType::Temp } else { ConnectionType::Generic };
        let flags = request_flag::ENABLE_UNAUTHORIZED
            | request_flag::WITHOUT_LOGIN
            | request_flag::USE_UNBOUND_KEY
            | if workaround { 0 } else { request_flag::TRY_DIFFERENT_DC };
        self.enqueue_request(
            RpcPayload::HelpGetConfig,
            RequestCallback::None,
            flags,
            dc,
            ct as u32,
            true,
            tok,
            0,
            None,
        );
    }

    fn load_cdn_config(&mut self, dc_id: u32) {
        if !self.cdn_waiting_dcs.contains(&dc_id) {
            self.cdn_waiting_dcs.push(dc_id);
        }
        if self.loading_cdn_keys {
            return;
        }
        self.loading_cdn_keys = true;
        let tok = self.alloc_internal_token();
        self.enqueue_request(
            RpcPayload::HelpGetCdnConfig,
            RequestCallback::None,
            request_flag::ENABLE_UNAUTHORIZED | request_flag::WITHOUT_LOGIN,
            DEFAULT_DATACENTER_ID,
            ConnectionType::Generic as u32,
            true,
            tok,
            0,
            None,
        );
    }

    fn report_proxy_result(&self, callback_id: u64, result: i64) {
        if let Some(ref d) = self.delegate {
            d.on_proxy_check_result(callback_id, result);
        }
    }

    fn finish_proxy_check(&mut self, index: usize, pong_at: Option<i64>) {
        let info = self.proxy_active_checks.swap_remove(index);
        let mut elapsed = -1;
        // A failed connect may leave the ping waiting for a token. Remove it
        // from both queues before the numbered slot can be used by another host.
        for queue in [&mut self.requests_queue, &mut self.running_requests] {
            queue.retain(|req| {
                if req.request_token != info.request_token || req.base_connection_type() != ConnectionType::Proxy {
                    return true;
                }
                if let Some(now) = pong_at {
                    if req.connection_token != 0 && now < info.deadline_ms {
                        elapsed = (now - req.start_time_millis).max(0);
                    }
                }
                false
            });
        }
        if let Some(conn) = self.datacenters.get_mut(&info.dc_id)
            .and_then(|dc| dc.connections.get_mut(ConnectionType::Proxy, info.connection_num as u8))
        {
            conn.suspend(false);
            conn.override_proxy = None;
        }
        self.report_proxy_result(info.callback_id, elapsed);
    }

    fn fail_proxy_slot(&mut self, dc_id: u32, conn_num: u8) {
        if let Some(pos) = self.proxy_active_checks.iter().position(|p| {
            p.dc_id == dc_id && p.connection_num == usize::from(conn_num)
        }) {
            self.finish_proxy_check(pos, None);
            self.service_proxy_checks(self.now_monotonic_millis());
        }
    }

    fn abort_proxy_checks(&mut self) {
        while let Some(info) = self.proxy_check_queue.pop_front() {
            self.report_proxy_result(info.callback_id, -1);
        }
        while !self.proxy_active_checks.is_empty() {
            self.finish_proxy_check(0, None);
        }
    }

    fn service_proxy_checks(&mut self, now: i64) {
        for i in (0..self.proxy_active_checks.len()).rev() {
            if self.proxy_active_checks[i].deadline_ms <= now {
                self.finish_proxy_check(i, None);
            }
        }
        while self.proxy_check_queue.front().is_some_and(|p| p.deadline_ms <= now) {
            if let Some(info) = self.proxy_check_queue.pop_front() {
                self.report_proxy_result(info.callback_id, -1);
            }
        }
        if self.proxy_check_queue.is_empty() || !self.network_available || self.network_paused {
            return;
        }
        let dc_id = self.current_datacenter_id;
        let Some(dc) = self.datacenters.get(&dc_id) else { return; };
        if !dc.has_auth_key(ConnectionType::Proxy, 0, self.ip_strategy) {
            if !dc.is_handshaking(false) {
                self.begin_handshake(dc_id, HandshakeType::Temp, false);
            }
            return;
        }
        for slot in 0..PROXY_CONNECTIONS_COUNT {
            if self.proxy_active_checks.iter().any(|p| p.connection_num == slot) {
                continue;
            }
            let Some(mut info) = self.proxy_check_queue.pop_front() else { break; };
            let Some(conn) = self.datacenters.get_mut(&dc_id)
                .and_then(|dc| dc.connections.get_or_create(dc_id, ConnectionType::Proxy, slot as u8))
            else {
                self.report_proxy_result(info.callback_id, -1);
                continue;
            };
            conn.suspend(false);
            conn.override_proxy = Some(ProxyConfig {
                address: std::mem::take(&mut info.address),
                port: info.port,
                username: std::mem::take(&mut info.username),
                password: std::mem::take(&mut info.password),
                secret: std::mem::take(&mut info.secret),
            });
            let tok = self.alloc_internal_token();
            info.dc_id = dc_id;
            info.connection_num = slot;
            info.request_token = tok;
            info.deadline_ms = info.deadline_ms.min(now + PROXY_CHECK_TIMEOUT_MS);
            let ct_raw = (ConnectionType::Proxy as u32) | ((slot as u32) << 16);
            let ping_id = info.ping_id;
            self.proxy_active_checks.push(info);
            self.enqueue_request(
                RpcPayload::Ping(TlPing { ping_id }),
                RequestCallback::None,
                request_flag::ENABLE_UNAUTHORIZED | request_flag::WITHOUT_LOGIN,
                dc_id,
                ct_raw,
                true,
                tok,
                0,
                None,
            );
        }
    }

    fn cancel_requests_for_guid(&mut self, guid: i32) {
        if let Some(tokens) = self.requests_by_guids.remove(&guid) {
            for tok in tokens {
                self.cancel_request_internal(tok, 0, true, false);
                self.guids_by_requests.remove(&tok);
            }
        }
    }

    fn remove_request_from_guid(&mut self, request_token: i32) {
        self.invoke_after_by_token.remove(&request_token);
        if let Some(guid) = self.guids_by_requests.remove(&request_token) {
            if let Some(list) = self.requests_by_guids.get_mut(&guid) {
                list.retain(|&t| t != request_token);
                if list.is_empty() {
                    self.requests_by_guids.remove(&guid);
                }
            }
        }
    }

    fn cancel_request_internal(
        &mut self,
        token: i32,
        msg_id: i64,
        notify_server: bool,
        remove_guid: bool,
    ) -> bool {
        let now = (self.now_monotonic_millis() / 1000) as i32;
        if let Some(pos) = self.requests_queue.iter().position(|r| {
            (token != 0 && r.request_token == token) || (msg_id != 0 && r.responds_to_message_id(msg_id))
        }) {
            let mut request = self.requests_queue.remove(pos);
            request.mark_cancelled(now);
            self.clear_cancelled_request(request);
            return true;
        }
        if let Some(pos) = self.waiting_login_requests.iter().position(|r| {
            (token != 0 && r.request_token == token) || (msg_id != 0 && r.responds_to_message_id(msg_id))
        }) {
            let mut request = self.waiting_login_requests.remove(pos);
            request.mark_cancelled(now);
            self.clear_cancelled_request(request);
            return true;
        }
        if let Some(pos) = self.running_requests.iter().position(|r| {
            (token != 0 && r.request_token == token) || (msg_id != 0 && r.responds_to_message_id(msg_id))
        }) {
            if self.running_requests[pos].cancelled {
                // LISTEN_AFTER_CANCEL keeps the request alive for a late reply.
                // A second cancel must not enqueue another rpc_drop_answer.
                return true;
            }
            let listen_after = (self.running_requests[pos].request_flags & request_flag::LISTEN_AFTER_CANCEL) != 0;
            let req_mid = self.running_requests[pos].message_id;
            let req_dc = self.running_requests[pos].datacenter_id;
            let req_ct = self.running_requests[pos].connection_type_raw;
            self.running_requests[pos].mark_cancelled(now);
            if !listen_after {
                let request = self.running_requests.remove(pos);
                self.clear_cancelled_request(request);
            }
            if notify_server && req_mid != 0 {
                let tok = self.alloc_internal_token();
                self.enqueue_request(
                    RpcPayload::RpcDropAnswer(TlRpcDropAnswer { req_msg_id: req_mid }),
                    RequestCallback::None,
                    request_flag::ENABLE_UNAUTHORIZED
                        | request_flag::WITHOUT_LOGIN
                        | request_flag::FAIL_ON_SERVER_ERRORS
                        | request_flag::IS_CANCEL,
                    req_dc,
                    req_ct,
                    true,
                    tok,
                    0,
                    None,
                );
            }
            if remove_guid {
                self.remove_request_from_guid(token);
            }
            return true;
        }
        if token != 0 && self.admission.lock().unwrap().pending_sends.contains(&token) {
            // A saturated channel may delay admission even while connected.
            // Retain only tokens with an actual outstanding send command.
            self.tokens_to_be_cancelled.insert(token);
        }
        false
    }

    fn clear_cancelled_request(&mut self, mut request: Request) {
        if self.last_invoke_after_message_id == request.message_id {
            self.last_invoke_after_message_id = 0;
        }
        let token = request.request_token;
        self.remove_request_from_guid(token);
        if !request.completed_sent && !request.disable_clear_callback
            && matches!(&request.callback, RequestCallback::Java { .. })
        {
            if let Some(ref d) = self.delegate {
                d.on_request_clear(self.instance_num, token, true);
            }
        }
        if let Some(on_cancel_done) = request.on_cancel_done.take() {
            on_cancel_done();
        }
    }

    fn expire_cancelled_requests(&mut self, now: i32) {
        // Pending drop answers own no Java callbacks or GUIDs. While offline they
        // must expire here even when the regular request queue never drains.
        self.requests_queue.retain(|req| !req.cancellation_expired(now));
        for idx in (0..self.running_requests.len()).rev() {
            if self.running_requests[idx].cancellation_expired(now) {
                let request = self.running_requests.remove(idx);
                self.clear_cancelled_request(request);
            }
        }
    }

    fn fail_not_running_request(&mut self, token: i32) {
        if let Some(pos) = self.requests_queue.iter().position(|r| r.request_token == token) {
            let req = self.requests_queue.remove(pos);
            let dc_id = self.resolve_dc_id(req.datacenter_id);
            if let RequestCallback::Java { on_complete: true, .. } = req.callback {
                if let Some(ref d) = self.delegate {
                    d.on_request_complete(
                        self.instance_num,
                        token,
                        None,
                        -2000,
                        Some("CANCELLED_REQUEST"),
                        0,
                        0,
                        req.message_id,
                        dc_id as i32,
                    );
                }
            }
            self.remove_request_from_guid(token);
        }
    }

    fn clean_up(&mut self, reset_keys: bool, target_dc_id: i32) {
        self.clean_up_generation(reset_keys, target_dc_id, None);
    }

    fn clean_up_generation(&mut self, reset_keys: bool, target_dc_id: i32, generation: Option<u64>) {
        if target_dc_id == -1 {
            let admission = self.admission.lock().unwrap();
            // Handle cleanup carries its reserved epoch; RPC-triggered cleanup
            // reserves one here. An older queued cleanup cannot rewind it.
            let generation = generation.unwrap_or_else(||
                self.request_generation.fetch_add(1, Ordering::AcqRel).wrapping_add(1));
            self.active_request_generation = self.active_request_generation.max(generation);
            self.tokens_to_be_cancelled.retain(|token| admission.pending_sends.contains(token));
        }
        let mut fail_list = Vec::new();
        let cur_dc = self.current_datacenter_id;
        for queue in [&mut self.waiting_login_requests, &mut self.requests_queue, &mut self.running_requests] {
            let drained = std::mem::take(queue);
            for r in drained {
                let dc_id = if r.datacenter_id == DEFAULT_DATACENTER_ID {
                    cur_dc
                } else {
                    r.datacenter_id
                };
                if (target_dc_id != -1 && dc_id as i32 != target_dc_id)
                    || (r.request_flags & request_flag::WITHOUT_LOGIN) != 0
                {
                    queue.push(r);
                } else {
                    fail_list.push((r, dc_id as i32));
                }
            }
        }
        for (r, dc_id) in fail_list {
            self.remove_request_from_guid(r.request_token);
            if r.cancelled {
                self.clear_cancelled_request(r);
                continue;
            }
            if !r.completed_sent && matches!(&r.callback, RequestCallback::Java { on_complete: true, .. }) {
                if let Some(ref d) = self.delegate {
                    d.on_request_complete(
                        self.instance_num,
                        r.request_token,
                        None,
                        -1000,
                        Some(""),
                        0,
                        0,
                        r.message_id,
                        dc_id,
                    );
                }
            }
        }
        let dc_ids: Vec<u32> = self.datacenters.keys().copied().collect();
        let mut stale_bind_handshakes: Vec<(u32, HandshakeType)> = Vec::new();
        for id in dc_ids {
            if target_dc_id != -1 && id as i32 != target_dc_id {
                continue;
            }
            if reset_keys {
                if let Some(dc) = self.datacenters.get_mut(&id) {
                    dc.clear_auth_key(HandshakeType::All);
                }
            } else if let Some(dc) = self.datacenters.get_mut(&id) {
                for hs in &dc.handshakes {
                    if hs.stage == HandshakeStage::BindingTempKey {
                        stale_bind_handshakes.push((id, hs.handshake_type));
                    }
                }
                dc.handshakes.retain(|h| h.stage != HandshakeStage::BindingTempKey);
            }
            self.recreate_dc_sessions(id, HandshakeType::All);
            if let Some(dc) = self.datacenters.get_mut(&id) {
                dc.authorized = false;
                dc.exporting_authorization = false;
            }
        }
        // recreate_dc_sessions(All) and reset_keys invalidate every queued/running
        // AuthBindTempAuthKey for cleaned-up DCs; keeping one causes an infinite
        // 400 ENCRYPTED_MESSAGE_INVALID -> clean_up(true, -1) -> on_logout loop.
        let mut dropped_binds = 0usize;
        for queue in [&mut self.requests_queue, &mut self.running_requests] {
            let before = queue.len();
            queue.retain(|r| {
                if r.internal_kind != Some(InternalRequestKind::AuthBindTempAuthKey) {
                    return true;
                }
                let r_dc = if r.datacenter_id == DEFAULT_DATACENTER_ID {
                    cur_dc
                } else {
                    r.datacenter_id
                };
                target_dc_id != -1 && r_dc as i32 != target_dc_id
            });
            dropped_binds += before - queue.len();
        }
        if dropped_binds > 0 || !stale_bind_handshakes.is_empty() {
            log::warn!(
                "tgnet cleanup(reset_keys={reset_keys}) dropped {dropped_binds} stale bind RPC(s), invalidated {} BindingTempKey handshake(s)",
                stale_bind_handshakes.len()
            );
            if !reset_keys {
                for (id, hs_type) in stale_bind_handshakes {
                    self.begin_handshake(id, hs_type, false);
                }
            }
        }
        if target_dc_id == -1 {
            self.sessions_to_destroy.clear();
            self.current_user_id = 0;
            self.current_user_premium = false;
            self.registered_for_internal_push = false;
        }
        self.save_config();
    }

    fn set_user_id(&mut self, user_id: i64) {
        let old = self.current_user_id;
        self.current_user_id = user_id;
        if old == user_id && user_id != 0 {
            self.register_for_internal_push_updates();
        }
        if old != user_id && user_id != 0 {
            self.update_dc_settings(0, false, false);
        }
        if user_id != 0 && self.push_connection_enabled {
            let sid = self.push_session_id;
            let dc_id = self.current_datacenter_id;
            if let Some(dc) = self.datacenters.get_mut(&dc_id) {
                if let Some(c) = dc.connections.get_or_create(dc_id, ConnectionType::Push, 0) {
                    c.session.set_session_id(sid);
                }
            }
            self.send_ping(dc_id, true);
        }
        if user_id != 0 && !self.waiting_login_requests.is_empty() {
            let moved = std::mem::take(&mut self.waiting_login_requests);
            self.requests_queue.extend(moved);
            self.process_request_queue(0, 0, None);
        }
    }

    fn set_proxy_settings(
        &mut self,
        address: String,
        port: u16,
        username: String,
        password: String,
        secret: &str,
    ) {
        let new_secret = decode_secret(secret);
        let secret_changed = self.proxy_secret != new_secret;
        let reconnect = self.proxy_address != address
            || self.proxy_port != port
            || username != self.proxy_user
            || password != self.proxy_password
            || secret_changed;
        self.proxy_address = address;
        self.proxy_port = port;
        self.proxy_user = username;
        self.proxy_password = password;
        self.proxy_secret = new_secret;

        if secret_changed {
            if let Some(d) = self.datacenters.get_mut(&self.current_datacenter_id) {
                d.last_init_version = 0;
                d.last_init_media_version = 0;
            }
        }
        if reconnect {
            self.suspend_transports(true);
            self.notify_reconnecting();
            self.restore_transports();
        }
    }

    fn resume_network(&mut self, partial: bool) {
        let was_paused = self.network_paused;
        if self.last_monotonic_pause_time != 0 {
            let diff = (self.now_monotonic_millis() - self.last_monotonic_pause_time) / 1000;
            let sys_diff = i64::from(self.current_time() - self.last_system_pause_time);
            if sys_diff < 0 || (sys_diff - diff).abs() > 2 {
                let next_td = self.time_difference.saturating_sub((sys_diff - diff) as i32);
                self.set_time_difference_checked(next_td);
            }
        }
        if partial {
            if self.network_paused || self.last_pause_time != 0 {
                let m = self.now_monotonic_millis();
                self.last_monotonic_pause_time = m;
                self.last_pause_time = m;
                self.last_system_pause_time = self.current_time();
                self.network_paused = false;
            }
        } else {
            self.last_pause_time = 0;
            self.last_monotonic_pause_time = 0;
            self.last_system_pause_time = 0;
            self.network_paused = false;
        }
        if was_paused && !self.network_paused {
            self.restore_transports();
        }
    }

    fn notify_reconnecting(&mut self) {
        let state = if !self.network_available {
            ConnectionState::WaitingForNetwork
        } else if self.proxy_address.is_empty() {
            ConnectionState::Connecting
        } else {
            ConnectionState::ConnectingViaProxy
        };
        if self.connection_state != state {
            self.connection_state = state;
            if let Some(ref d) = self.delegate {
                d.on_connection_state_changed(state, self.instance_num);
            }
        }
    }

    fn suspend_transports(&mut self, include_push: bool) {
        self.last_rpc_progress.clear();
        self.rpc_recovery_barrier = None;
        self.pending_ping = None;
        if include_push {
            self.pending_push_ping = None;
        }
        for dc in self.datacenters.values_mut() {
            for conn in dc.connections.iter_all_mut() {
                // Probe sockets have a per-check proxy and their own deadline.
                if conn.connection_type != ConnectionType::Proxy
                    && (include_push || conn.connection_type != ConnectionType::Push)
                {
                    conn.suspend(false);
                    conn.reset_backoff();
                }
            }
            Self::mark_handshake_disconnected(dc, ConnectionType::Generic);
            Self::mark_handshake_disconnected(dc, ConnectionType::GenericMedia);
        }
    }

    fn restore_transports(&mut self) {
        if !self.network_available {
            return;
        }
        let dc_id = self.current_datacenter_id;
        if self.push_connection_enabled && self.current_user_id != 0
            && self.datacenters.get(&dc_id).is_some_and(|dc| {
                dc.connections.push.as_ref().is_none_or(|c| c.is_disconnected())
            })
        {
            self.send_ping(dc_id, true);
        }
        if self.network_paused {
            return;
        }
        self.connect_handshaking_datacenters();
        if let Some(dc) = self.datacenters.get(&dc_id) {
            if dc.has_auth_key(ConnectionType::Generic, 1, self.ip_strategy) {
                if dc.connections.generic.as_ref().is_none_or(|c| c.is_disconnected()) {
                    self.connect_slot(dc_id, ConnectionType::Generic, 0);
                    self.last_ping_time = self.now_monotonic_millis() - 19_000;
                }
            } else if !dc.is_handshaking(false) {
                self.begin_handshake(dc_id, HandshakeType::All, false);
            }
        }
        // Keep the original RPC IDs, cancellation flags and FLOOD_WAIT deadlines.
        self.process_request_queue(0, 0, None);
    }

    fn set_network_available(&mut self, available: bool, network_type: i32, slow: bool) {
        let retire = self.network_available && (!available || self.current_network_type != network_type);
        let reconnect = available && (!self.network_available || retire);
        self.network_available = available;
        self.current_network_type = network_type;
        self.network_slow = slow;
        if retire {
            self.abort_proxy_checks();
            self.suspend_transports(true);
            self.pending_host_resolves.clear();
            self.last_protocol_useful_data = false;
        }
        if !available || reconnect {
            self.notify_reconnecting();
        }
        if reconnect {
            self.restore_transports();
            self.service_proxy_checks(self.now_monotonic_millis());
        }
    }

    fn apply_dns_config(&mut self, data: &[u8], phone: &str, date: i32) {
        let mut buf = NativeByteBuffer::from_slice(data);
        let cfg = decode_simple_config(&mut buf);
        let current_date = self.current_time();
        let mut real_date = date;
        if let Some(ref c) = cfg {
            if real_date == 0 {
                real_date = c.date;
            }
        }
        if let Some(cfg) = cfg {
            if cfg.date <= current_date && current_date <= cfg.expires {
                if real_date > 0 && self.requesting_second_address_by_tls_mismatch {
                    let next_td = self.time_difference.saturating_add(real_date - current_date);
                    self.set_time_difference_checked(next_td);
                    self.requesting_second_address_by_tls_mismatch = false;
                }
                for rule in cfg.rules {
                    if !check_phone_by_prefix_rules(phone, &rule.phone_prefix_rules) {
                        continue;
                    }
                    let mut addresses = Vec::new();
                    for ip in rule.ips {
                        match ip {
                            IpPort::Plain { ipv4, port } => {
                                addresses.push(TcpAddress::new(ipv4, port as i32, 0, ""));
                            }
                            IpPort::Secret { ipv4, port, secret } => {
                                addresses.push(TcpAddress::new(
                                    ipv4,
                                    port as i32,
                                    0,
                                    String::from_utf8_lossy(&secret).into_owned(),
                                ));
                            }
                        }
                    }
                    if !addresses.is_empty() && self.datacenters.contains_key(&rule.dc_id) {
                        let hs_any = {
                            let d = self.datacenters.get_mut(&rule.dc_id).unwrap();
                            d.replace_addresses(addresses, tcp_address_flag::TEMP);
                            if let Some(t) = d.connections.temp.as_mut() {
                                t.suspend(false);
                            }
                            d.is_handshaking_any()
                        };
                        if hs_any {
                            self.begin_handshake(rule.dc_id, HandshakeType::Current, true);
                        }
                        self.update_dc_settings(rule.dc_id, true, false);
                    }
                }
                return;
            }
        }

        if self.requesting_second_address == 1 {
            self.requesting_second_address = 2;
            if let Some(ref d) = self.delegate {
                d.on_request_new_server_ip_and_port(2, self.instance_num);
            }
        } else if self.requesting_second_address == 0 {
            self.requesting_second_address = 1;
            if let Some(ref d) = self.delegate {
                d.on_request_new_server_ip_and_port(1, self.instance_num);
            }
        } else {
            self.requesting_second_address = 0;
        }
    }

    fn reconnect_slot(&mut self, dc_id: u32, conn_type: ConnectionType, conn_num: u8) {
        if conn_type == ConnectionType::Proxy {
            if let Some(d) = self.datacenters.get_mut(&dc_id) {
                if let Some(c) = d.connections.get_mut(conn_type, conn_num) {
                    c.suspend(false);
                }
            }
            self.fail_proxy_slot(dc_id, conn_num);
        } else {
            let now = self.now_monotonic_millis();
            let mut rotate_flags = None;
            if let Some(d) = self.datacenters.get_mut(&dc_id) {
                Self::mark_handshake_disconnected(d, conn_type);
                if let Some(c) = d.connections.get_mut(conn_type, conn_num) {
                    log::warn!(
                        "tgnet reconnect_slot dc={dc_id} ct={conn_type:?} addr={}:{}",
                        c.host_address,
                        c.host_port
                    );
                    rotate_flags = Some(c.current_address_flags as i32);
                    c.suspend(true);
                    if conn_type != ConnectionType::Push {
                        c.schedule_reconnect(now, 0);
                    }
                }
                if let Some(flags) = rotate_flags {
                    d.next_address_or_port(flags);
                }
            }
            self.connect_slot(dc_id, conn_type, conn_num);
        }
    }
}

fn wrap_in_container<'a>(
    items: impl ExactSizeIterator<Item = (i64, i32, &'a PooledBuffer)> + Clone,
) -> PooledBuffer {
    // Borrow each body directly: one final container allocation/copy, without
    // acquiring and copying N temporary pooled buffers first.
    let count = items.len();
    let total_inner: usize = items.clone().map(|(_, _, b)| 16 + b.limit()).sum();
    let mut out = BuffersStorage::global().get_free_buffer(8 + total_inner);
    let _ = out.write_uint32(TlMessageHeader::MSG_CONTAINER_CONSTRUCTOR);
    let _ = out.write_int32(count as i32);
    for (mid, seq, body) in items {
        let _ = out.write_int64(mid);
        let _ = out.write_int32(seq);
        let _ = out.write_int32(body.limit() as i32);
        let _ = out.write_bytes(body.as_bytes());
    }
    out.flip();
    out
}

pub fn check_phone_by_prefix_rules(phone: &str, rules: &str) -> bool {
    if rules.is_empty() || phone.is_empty() {
        return true;
    }
    let mut found = false;
    for prefix in rules.split(',') {
        if prefix.is_empty() {
            found = true;
        } else if let Some(rest) = prefix.strip_prefix('+') {
            if phone.starts_with(rest) {
                found = true;
            }
        } else if let Some(rest) = prefix.strip_prefix('-') {
            if phone.starts_with(rest) {
                return false;
            }
        }
    }
    found
}

pub fn decode_secret(secret: &str) -> Vec<u8> {
    if !secret.is_empty() && secret.bytes().all(|b| b.is_ascii_hexdigit()) {
        let b = secret.as_bytes();
        let mut out = Vec::with_capacity(b.len() / 2);
        for pair in b.chunks_exact(2) {
            out.push((char2int(pair[0]) * 16 + char2int(pair[1])) as u8);
        }
        return out;
    }
    base64_url_decode(secret)
}

fn base64_url_decode(input: &str) -> Vec<u8> {
    let trimmed = input.trim_end_matches('=');
    let pad = input.len() - trimmed.len();
    if pad >= 3 || (pad > 0 && input.len() % 4 != 0) || (trimmed.len() % 4 == 1) {
        return Vec::new();
    }
    let mut vals = Vec::with_capacity(trimmed.len());
    for b in trimmed.bytes() {
        let v = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'-' => 62,
            b'_' => 63,
            _ => return Vec::new(),
        };
        vals.push(v);
    }
    let mut out = Vec::with_capacity((vals.len() * 3) / 4);
    for chunk in vals.chunks(4) {
        match chunk.len() {
            4 => {
                let c = ((chunk[0] as u32) << 18)
                    | ((chunk[1] as u32) << 12)
                    | ((chunk[2] as u32) << 6)
                    | (chunk[3] as u32);
                out.push((c >> 16) as u8);
                out.push((c >> 8) as u8);
                out.push(c as u8);
            }
            3 => {
                let c = ((chunk[0] as u32) << 18) | ((chunk[1] as u32) << 12) | ((chunk[2] as u32) << 6);
                if (c & 0xff) != 0 {
                    return Vec::new();
                }
                out.push((c >> 16) as u8);
                out.push((c >> 8) as u8);
            }
            2 => {
                let c = ((chunk[0] as u32) << 18) | ((chunk[1] as u32) << 12);
                if (c & 0xffff) != 0 {
                    return Vec::new();
                }
                out.push((c >> 16) as u8);
            }
            _ => return Vec::new(),
        }
    }
    out
}

fn sanitize_init_connection_fields(
    is_cdn: bool,
    raw_device: &str,
    raw_system: &str,
    raw_app_version: &str,
    raw_lang_code: &str,
) -> (String, String, String, String, String) {
    let dev = raw_device.trim();
    let device_model = if is_cdn {
        "n/a".to_string()
    } else if dev.is_empty() || dev.to_ascii_lowercase().contains("desktop") {
        "Android Device".to_string()
    } else {
        dev.to_string()
    };

    let sys = raw_system.trim();
    let system_version = if is_cdn {
        "n/a".to_string()
    } else if sys.is_empty() || sys.to_ascii_lowercase().contains("desktop") {
        // Extract trailing SDK number if e.g. "Desktop, SDK 36" was ever supplied.
        let sdk_part = sys
            .split(',')
            .map(str::trim)
            .find(|p| p.to_ascii_uppercase().starts_with("SDK "))
            .unwrap_or("SDK 35");
        sdk_part.to_string()
    } else {
        sys.to_string()
    };

    let lang_code = if raw_lang_code.trim().is_empty() {
        "en".to_string()
    } else {
        raw_lang_code.trim().to_string()
    };
    let app_version = if raw_app_version.trim().is_empty() {
        "13.2.2 (7304)".to_string()
    } else {
        raw_app_version.trim().to_string()
    };
    (device_model, system_version, lang_code, app_version, "android".to_string())
}

fn sanitize_time_diff_secs(sys_now: i64, candidate: i32) -> i32 {
    const MIN_VALID_UNIX_SEC: i64 = 1_600_000_000;
    const MAX_OFFSET_SEC: i64 = 86_400 * 365 * 5;
    let cand_i64 = i64::from(candidate);
    if cand_i64.abs() > MAX_OFFSET_SEC {
        return 0;
    }
    if sys_now >= MIN_VALID_UNIX_SEC && (sys_now + cand_i64) < MIN_VALID_UNIX_SEC {
        return 0;
    }
    candidate
}

#[cfg(test)]
mod init_connection_tests {
    use super::{sanitize_init_connection_fields, sanitize_time_diff_secs};

    #[test]
    fn sanitize_uses_android_lang_pack_and_strips_desktop() {
        let (dev, sys, lang, app, pack) = sanitize_init_connection_fields(
            false,
            "Xiaomi 25062RN2DE",
            "Desktop, SDK 36",
            "13.2.2 (73510)",
            "ru",
        );
        assert_eq!(dev, "Xiaomi 25062RN2DE");
        assert_eq!(sys, "SDK 36");
        assert_eq!(lang, "ru");
        assert_eq!(app, "13.2.2 (73510)");
        assert_eq!(pack, "android");
    }

    #[test]
    fn sanitize_time_difference_rejects_1970_epoch_underflow() {
        let now_2026 = 1_796_000_000i64;
        assert_eq!(sanitize_time_diff_secs(now_2026, -1_796_000_000), 0);
        assert_eq!(sanitize_time_diff_secs(now_2026, 120), 120);
        assert_eq!(sanitize_time_diff_secs(now_2026, -3600), -3600);
    }
}

#[cfg(test)]
mod container_tests {
    use super::*;

    #[test]
    fn borrowed_container_bodies_roundtrip_without_mutation() {
        let mut bodies = Vec::new();
        for size in [4usize, 64, 65_536] {
            let mut body = BuffersStorage::global().get_free_buffer(size);
            body.write_uint32(0x11223344).unwrap();
            body.write_bytes(&vec![0x5a; size - 4]).unwrap();
            body.flip();
            bodies.push(body);
        }
        for count in [1usize, 3] {
            let mut container = wrap_in_container(bodies[..count].iter().enumerate()
                .map(|(i, body)| (101 + i as i64 * 2, 1 + i as i32 * 2, body)));
            let bytes = container.limit();
            let ParsedMtprotoObject::MsgContainer(messages) =
                deserialize_server_message(&mut container, bytes, 0).unwrap()
            else { panic!("expected container") };
            assert_eq!(messages.len(), count);
            for (i, message) in messages.into_iter().enumerate() {
                assert_eq!(message.msg_id, 101 + i as i64 * 2);
                assert_eq!(message.seqno, 1 + i as i32 * 2);
                let ParsedMtprotoObject::Unparsed(body) = message.body
                else { panic!("expected raw API body") };
                assert_eq!(body.as_bytes(), bodies[i].as_bytes());
                assert_eq!(bodies[i].position(), 0);
            }
        }
    }
}

#[cfg(test)]
mod lifecycle_tests {
    use super::*;
    use super::super::connection::{make_packet_buffer, OutboundPacket};
    use super::super::mtproto_scheme::TlRpcError;

    #[derive(Clone, Debug, PartialEq, Eq)]
    struct Completion {
        token: i32,
        code: i32,
        dc: i32,
        response: Option<Vec<u8>>,
    }

    #[derive(Default)]
    struct RecordingDelegate {
        completions: Mutex<Vec<Completion>>,
        clears: Mutex<Vec<(i32, bool)>>,
        writes: Mutex<Vec<i32>>,
        quick_acks: Mutex<Vec<i32>>,
        states: Mutex<Vec<ConnectionState>>,
        proxy_results: Mutex<Vec<(u64, i64)>>,
        logouts: AtomicI32,
    }

    impl ConnectionsManagerDelegate for RecordingDelegate {
        fn on_update(&self, _: i32) {}
        fn on_session_created(&self, _: i32) {}
        fn on_connection_state_changed(&self, state: ConnectionState, _: i32) {
            self.states.lock().unwrap().push(state);
        }
        fn on_unparsed_message_received(&self, _: i64, _: PooledBuffer, _: u32, _: i32) {}
        fn on_logout(&self, _: i32) { self.logouts.fetch_add(1, Ordering::Relaxed); }
        fn on_update_config(&self, _: &TlConfig, _: i32) {}
        fn on_internal_push_received(&self, _: i32) {}
        fn on_bytes_sent(&self, _: i32, _: i32, _: i32) {}
        fn on_bytes_received(&self, _: i32, _: i32, _: i32) {}
        fn on_request_new_server_ip_and_port(&self, _: i32, _: i32) {}
        fn on_proxy_error(&self, _: i32) {}
        fn get_host_by_name(&self, _: &str, _: i32, _: i64) {}
        fn get_init_flags(&self, _: i32) -> i32 { 0 }
        fn on_premium_flood_wait(&self, _: i32, _: i32, _: bool) {}
        fn on_integrity_check_classic(&self, _: i32, _: i32, _: &str, _: &str) {}
        fn on_captcha_check(&self, _: i32, _: i32, _: i32, _: &str, _: &str) {}
        fn on_request_complete(&self, _: i32, token: i32, response: Option<PooledBuffer>,
            code: i32, _: Option<&str>, _: i32, _: i64, _: i64, dc: i32) {
            self.completions.lock().unwrap().push(Completion {
                token, code, dc, response: response.map(|b| b.as_bytes().to_vec()),
            });
        }
        fn on_request_quick_ack(&self, _: i32, token: i32) {
            self.quick_acks.lock().unwrap().push(token);
        }
        fn on_request_write_to_socket(&self, _: i32, token: i32) {
            self.writes.lock().unwrap().push(token);
        }
        fn on_request_clear(&self, _: i32, token: i32, cancelled: bool) {
            self.clears.lock().unwrap().push((token, cancelled));
        }
        fn on_proxy_check_result(&self, id: u64, time: i64) {
            self.proxy_results.lock().unwrap().push((id, time));
        }
    }

    struct Fixture {
        actor: ConnectionsManagerActor,
        delegate: Arc<RecordingDelegate>,
        handle: ConnectionsManagerHandle,
        commands: mpsc::Receiver<ManagerCmd>,
    }

    impl Fixture {
        fn new() -> Self {
            let snapshot = Arc::new(AtomicManagerSnapshot::default());
            let request_generation = Arc::new(AtomicU64::new(0));
            let admission = Arc::new(Mutex::new(CommandAdmission::default()));
            let (socket_tx, _) = mpsc::channel(16);
            let (cmd_tx, commands) = mpsc::channel(16);
            let mut actor = ConnectionsManagerActor::new(0, Arc::clone(&snapshot), socket_tx,
                Arc::clone(&request_generation), Arc::clone(&admission));
            let delegate = Arc::new(RecordingDelegate::default());
            actor.delegate = Some(delegate.clone());
            actor.current_datacenter_id = 2;
            // No actor task, configured addresses, persistence, or real sockets.
            actor.network_available = false;
            actor.push_connection_enabled = false;
            actor.updating_dc_settings = true;
            Self {
                actor, delegate, commands,
                handle: ConnectionsManagerHandle {
                    instance_num: 0, snapshot, request_generation, admission,
                    last_request_token: AtomicI32::new(50_000_000),
                    last_ping_proxy_id: AtomicI32::new(2_000_000), cmd_tx,
                },
            }
        }

        fn command(&mut self, token: i32, flags: u32, dc: u32) -> ManagerCmd {
            self.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                flags, dc, ConnectionType::Generic as u32, false, token, 0);
            self.commands.try_recv().unwrap()
        }

        fn admit(&mut self, token: i32, flags: u32, dc: u32) {
            let command = self.command(token, flags, dc);
            self.actor.handle_cmd(command);
        }

        fn bind(&mut self, token: i32) {
            self.actor.handle_cmd(ManagerCmd::BindRequestToGuid { request_token: token, guid: 99 });
        }

        fn completions(&self) -> Vec<Completion> {
            self.delegate.completions.lock().unwrap().clone()
        }

        fn at_second(&mut self, secs: u64) {
            self.actor.snapshot = Arc::new(AtomicManagerSnapshot {
                start_monotonic: Instant::now() - Duration::from_secs(secs),
                ..AtomicManagerSnapshot::default()
            });
            self.actor.last_ping_time = self.actor.now_monotonic_millis();
        }
    }

    fn running_request(token: i32, flags: u32, dc: u32) -> Request {
        let mut request = Request::new(0, token, ConnectionType::Generic as u32, flags, dc, 0,
            RpcPayload::ApiRaw(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec()),
            RequestCallback::Java { on_complete: true, on_quick_ack: false, on_write_to_socket: false });
        request.message_id = 101;
        request.connection_token = 42;
        request
    }

    fn ready_dc(actor: &mut ConnectionsManagerActor, id: u32, ct: ConnectionType) -> mpsc::Receiver<OutboundPacket> {
        let mut dc = Datacenter::new(0, id, "");
        dc.auth_key_temp = Some(vec![0x5a; 256]);
        dc.auth_key_temp_id = 123;
        dc.authorized = true;
        dc.last_init_version = actor.current_version;
        let conn = dc.connections.get_or_create(id, ct, 0).unwrap();
        conn.state = TcpConnectionState::Connected;
        conn.connection_token = 42;
        let receiver = conn.test_outbound_queue(16);
        actor.datacenters.insert(id, dc);
        receiver
    }

    fn rpc_error(text: &str) -> NativeByteBuffer {
        rpc_error_code(401, text)
    }

    fn rpc_error_code(code: i32, text: &str) -> NativeByteBuffer {
        let mut buffer = NativeByteBuffer::new(128);
        buffer.write_uint32(TlRpcError::CONSTRUCTOR).unwrap();
        buffer.write_int32(code).unwrap();
        buffer.write_string(text).unwrap();
        buffer.flip();
        buffer
    }

    fn outbound_rpc(mut packet: OutboundPacket) -> (i64, Vec<u8>) {
        assert!(packet.encrypted_mtproto);
        let len = packet.data.limit();
        packet.data.set_position(0);
        assert_eq!(packet.data.read_int64().unwrap(), 123);
        let msg_key: [u8; 16] = packet.data.as_bytes()[8..24].try_into().unwrap();
        let (key, mut iv) = super::super::datacenter::generate_message_key(&[0x5a; 256], &msg_key, false, 2);
        assert!(crate::jni_utilities::aes_ige_in_place(
            &mut packet.data.as_full_bytes_mut()[24..len], &key, &mut iv, false));
        packet.data.set_position(40);
        let message_id = packet.data.read_int64().unwrap();
        let _seq_no = packet.data.read_int32().unwrap();
        let body_len = usize::try_from(packet.data.read_int32().unwrap()).unwrap();
        let bytes = packet.data.read_bytes_vec(body_len).unwrap();
        let mut body = NativeByteBuffer::from_slice(&bytes);
        // A delayed frame may wrap its sole RPC in an MTProto msg_container.
        if body.read_uint32().unwrap() == 0x73f1_f8dc {
            assert_eq!(body.read_int32().unwrap(), 1);
            let inner_id = body.read_int64().unwrap();
            let _inner_seq_no = body.read_int32().unwrap();
            let inner_len = usize::try_from(body.read_int32().unwrap()).unwrap();
            let inner = body.read_bytes_vec(inner_len).unwrap();
            assert_eq!(body.remaining(), 0);
            (inner_id, inner)
        } else {
            (message_id, bytes)
        }
    }

    #[test]
    fn accepted_prelogin_requests_are_released_by_initial_login() {
        let mut f = Fixture::new();
        f.admit(11, 0, DEFAULT_DATACENTER_ID);
        assert_eq!(f.actor.waiting_login_requests[0].request_token, 11);
        f.actor.handle_cmd(ManagerCmd::SetUserId(7));
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(f.actor.requests_queue.iter().any(|r| r.request_token == 11));
        assert!(f.completions().is_empty());
        assert_eq!(f.handle.request_generation.load(Ordering::Acquire), 0);
    }

    #[test]
    fn full_cleanup_fails_prelogin_queued_and_running_requests_without_relogin_replay() {
        let mut f = Fixture::new();
        f.admit(11, 0, DEFAULT_DATACENTER_ID);
        f.actor.requests_queue.push(running_request(12, 0, 3));
        f.actor.running_requests.push(running_request(13, 0, 2));
        f.admit(14, request_flag::WITHOUT_LOGIN, 2);
        for token in [11, 12, 13, 14] { f.bind(token); }
        f.actor.handle_cmd(ManagerCmd::CleanUp { reset_keys: false, datacenter_id: -1, request_generation: None });
        let mut completed = f.completions();
        completed.sort_by_key(|c| c.token);
        assert_eq!(completed.iter().map(|c| (c.token, c.code, c.dc)).collect::<Vec<_>>(),
            [(11, -1000, 2), (12, -1000, 3), (13, -1000, 2)]);
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(f.actor.running_requests.is_empty());
        assert_eq!(f.actor.requests_queue.iter().map(|r| r.request_token).collect::<Vec<_>>(), [14]);
        assert_eq!(f.actor.requests_by_guids[&99], [14]);
        assert_eq!(f.actor.guids_by_requests.len(), 1);
        f.actor.handle_cmd(ManagerCmd::SetUserId(8));
        assert!(f.actor.waiting_login_requests.is_empty());
        assert_eq!(f.actor.requests_queue.iter().map(|r| r.request_token).collect::<Vec<_>>(), [14]);
        assert_eq!(f.completions().len(), 3);
    }

    #[test]
    fn cleanup_rejects_delayed_old_generation_commands_but_accepts_new_and_without_login_work() {
        let mut f = Fixture::new();
        // Hold real handle commands to model overflow delivery after cleanup.
        let stale = f.command(11, 0, 2);
        let allowed = f.command(12, request_flag::WITHOUT_LOGIN, 2);
        f.bind(11);
        f.handle.clean_up(false, -1);
        let cleanup = f.commands.try_recv().unwrap();
        f.actor.handle_cmd(cleanup);
        f.actor.handle_cmd(allowed);
        // New-generation work may wait for the next login normally.
        f.admit(13, 0, 2);
        assert_eq!(f.actor.waiting_login_requests[0].request_token, 13);
        f.actor.handle_cmd(ManagerCmd::SetUserId(8));
        f.actor.handle_cmd(stale);
        f.admit(14, 0, 2);
        assert_eq!(f.completions(), [Completion { token: 11, code: -1000, dc: 2, response: None }]);
        assert_eq!(f.actor.requests_queue.iter().map(|r| r.request_token).collect::<Vec<_>>(), [12, 13, 14]);
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(!f.actor.guids_by_requests.contains_key(&11));
    }

    #[test]
    fn handle_cleanup_reserves_the_epoch_before_fresh_sends_without_actor_drain() {
        let mut f = Fixture::new();
        let stale = f.command(11, 0, 2);
        let allowed = f.command(12, request_flag::WITHOUT_LOGIN, 2);
        f.handle.clean_up(false, -1);
        f.handle.send_java_request(vec![1, 2, 3, 4], 0, 2,
            ConnectionType::Generic as u32, false, 13, 0);
        // Both commands are selected before the actor sees cleanup.
        let cleanup = f.commands.try_recv().unwrap();
        let fresh = f.commands.try_recv().unwrap();
        f.actor.handle_cmd(cleanup);
        f.actor.handle_cmd(fresh);
        f.actor.handle_cmd(stale);
        f.actor.handle_cmd(allowed);
        assert_eq!(f.actor.waiting_login_requests.iter().map(|r| r.request_token).collect::<Vec<_>>(), [13]);
        f.actor.handle_cmd(ManagerCmd::SetUserId(8));
        assert!(f.actor.waiting_login_requests.is_empty());
        assert_eq!(f.actor.requests_queue.iter().map(|r| r.request_token).collect::<Vec<_>>(), [12, 13]);
        assert_eq!(f.completions(), [Completion { token: 11, code: -1000, dc: 2, response: None }]);
    }

    #[test]
    fn saturated_handle_keeps_cleanup_before_its_fresh_send() {
        tgnet_runtime().expect("test runtime").block_on(async {
            let mut f = Fixture::new();
            // Match the fixture's actual bounded channel capacity.
            for _ in 0..16 {
                f.handle.send_cmd(ManagerCmd::PauseNetwork);
            }
            f.handle.clean_up(false, -1);
            f.handle.send_java_request(vec![1, 2, 3, 4], 0, 2,
                ConnectionType::Generic as u32, false, 13, 0);
            for _ in 0..16 {
                assert!(matches!(f.commands.recv().await.unwrap(), ManagerCmd::PauseNetwork));
            }
            let cleanup = tokio::time::timeout(Duration::from_secs(10), f.commands.recv())
                .await.unwrap().unwrap();
            assert!(matches!(&cleanup, ManagerCmd::CleanUp { .. }));
            f.actor.handle_cmd(cleanup);
            let fresh = tokio::time::timeout(Duration::from_secs(10), f.commands.recv())
                .await.unwrap().unwrap();
            assert!(matches!(&fresh, ManagerCmd::SendJavaRequest { request_token: 13, .. }));
            f.actor.handle_cmd(fresh);
            f.actor.handle_cmd(ManagerCmd::SetUserId(8));
            assert!(f.completions().is_empty());
            assert_eq!(f.actor.requests_queue[0].request_token, 13);
        });
    }

    #[test]
    fn actor_cleanup_cannot_be_rewound_by_an_older_reserved_handle_epoch() {
        let mut f = Fixture::new();
        f.handle.clean_up(false, -1);
        let reserved_cleanup = f.commands.try_recv().unwrap();
        let stale = f.command(11, 0, 2);
        // An RPC-triggered cleanup wins while the handle cleanup is still queued.
        f.actor.clean_up(false, -1);
        let fresh = f.command(12, 0, 2);
        f.actor.handle_cmd(reserved_cleanup);
        f.actor.handle_cmd(stale);
        f.actor.handle_cmd(fresh);
        f.actor.handle_cmd(ManagerCmd::SetUserId(8));
        assert_eq!(f.actor.active_request_generation, 2);
        assert_eq!(f.completions(), [Completion { token: 11, code: -1000, dc: 2, response: None }]);
        assert_eq!(f.actor.requests_queue[0].request_token, 12);
    }

    #[test]
    fn targeted_cleanup_only_fails_matching_prelogin_requests() {
        let mut f = Fixture::new();
        f.admit(11, 0, DEFAULT_DATACENTER_ID);
        f.admit(12, 0, 3);
        f.admit(13, request_flag::WITHOUT_LOGIN, 2);
        for token in [11, 12, 13] { f.bind(token); }
        f.actor.handle_cmd(ManagerCmd::CleanUp { reset_keys: false, datacenter_id: 2, request_generation: None });
        assert_eq!(f.completions(), [Completion { token: 11, code: -1000, dc: 2, response: None }]);
        assert_eq!(f.actor.waiting_login_requests.iter().map(|r| r.request_token).collect::<Vec<_>>(), [12]);
        assert_eq!(f.actor.requests_queue[0].request_token, 13);
        assert_eq!(f.actor.requests_by_guids[&99], [12, 13]);
        assert_eq!(f.handle.request_generation.load(Ordering::Acquire), 0);
    }

    #[test]
    fn quick_ack_is_scoped_to_the_accepted_frame_dc_and_socket() {
        let mut f = Fixture::new();
        let mut writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        let _other_dc = ready_dc(&mut f.actor, 3, ConnectionType::Generic);
        let mut messages = Vec::new();
        for (token, wants_ack, len) in [(11, false, 4), (12, true, 4096), (13, false, 8)] {
            let flags = if wants_ack { request_flag::NEED_QUICK_ACK } else { 0 };
            let mut req = running_request(token, flags, 2);
            req.callback = RequestCallback::Java {
                on_complete: true, on_quick_ack: wants_ack, on_write_to_socket: false,
            };
            f.actor.running_requests.push(req);
            messages.push((f.actor.generate_message_id(), 1, token, false, wants_ack, false,
                make_packet_buffer(&vec![0x44; len])));
        }
        assert!(f.actor.send_batch_to_connection(2, ConnectionType::Generic, 0, messages, true, true));
        assert!(writer.try_recv().unwrap().report_ack);
        assert!(!writer.try_recv().unwrap().report_ack);
        assert!(f.actor.running_requests[0].pending_quick_ack.is_none());
        assert!(f.actor.running_requests[2].pending_quick_ack.is_none());
        let (dc_id, generation, ack_id) = f.actor.running_requests[1].pending_quick_ack.unwrap();
        assert_eq!(dc_id, 2);
        let ack = |dc_id, generation| TaggedSocketEvent {
            dc_id, conn_type: ConnectionType::Generic, conn_num: 0,
            event: ConnectionEvent::QuickAck { generation, ack_id },
        };
        f.actor.handle_socket_event(ack(3, generation));
        f.actor.handle_socket_event(ack(2, generation + 1));
        assert!(f.delegate.quick_acks.lock().unwrap().is_empty());
        f.actor.handle_socket_event(ack(2, generation));
        f.actor.handle_socket_event(ack(2, generation));
        assert_eq!(*f.delegate.quick_acks.lock().unwrap(), [12]);
        assert!(f.actor.running_requests[1].pending_quick_ack.is_none());
        assert_eq!(f.actor.running_requests[1].request_flags & request_flag::NEED_QUICK_ACK, 0);
    }

    #[test]
    fn transport_probe_observes_each_offline_queue_and_terminal_release() {
        let mut f = Fixture::new();
        let baseline = f.actor.transport_stats(0);
        assert_eq!(baseline[0], 0);
        assert_eq!(&baseline[2..], &[0; 8]);
        f.admit(11, 0, 2);
        f.admit(12, request_flag::WITHOUT_LOGIN, 2);
        let (reply, rx) = std::sync::mpsc::sync_channel(1);
        f.actor.handle_cmd(ManagerCmd::TransportStats { token: 11, reply });
        assert_eq!(&rx.try_recv().unwrap()[2..], &[0, 2, 2, 9, 1, 0, 1, 0]);
        assert_eq!(f.actor.transport_stats(12)[5], 3);
        let request = f.actor.requests_queue.pop().unwrap();
        f.actor.running_requests.push(request);
        assert_eq!(f.actor.transport_stats(12)[5], 5);
        for token in [11, 12] {
            f.handle.cancel_request(token, false);
            f.actor.handle_cmd(f.commands.try_recv().unwrap());
            assert_eq!(f.actor.transport_stats(token)[5], 0);
        }
        assert_eq!(&f.actor.transport_stats(0)[2..], &[0, 2, 0, 0, 0, 0, 0, 0]);
        f.commands.close();
        assert!(f.handle.transport_stats(12).is_none());
    }

    #[test]
    fn cancellation_clears_prelogin_queued_running_and_guid_requests_once() {
        let mut f = Fixture::new();
        f.admit(11, 0, 2);
        f.actor.requests_queue.push(running_request(12, 0, 2));
        f.actor.running_requests.push(running_request(13, 0, 2));
        f.admit(14, 0, 2);
        f.actor.running_requests[0].pending_quick_ack = Some((2, 1, 101));
        for token in [11, 12, 13, 14] { f.bind(token); }
        for token in [11, 12, 13] {
            f.actor.handle_cmd(ManagerCmd::CancelRequest { token, notify_server: false });
            f.actor.handle_cmd(ManagerCmd::CancelRequest { token, notify_server: false });
        }
        f.actor.handle_cmd(ManagerCmd::CancelRequestsForGuid(99));
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true), (12, true), (13, true), (14, true)]);
        assert!(f.completions().is_empty());
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(f.actor.requests_queue.is_empty());
        assert!(f.actor.running_requests.is_empty());
        assert!(f.actor.guids_by_requests.is_empty());
        assert!(f.actor.requests_by_guids.is_empty());
        assert!(f.delegate.quick_acks.lock().unwrap().is_empty());
    }

    #[test]
    fn admission_consuming_a_cancellation_tombstone_clears_the_java_token() {
        let mut f = Fixture::new();
        let deferred = f.command(11, 0, 2);
        f.actor.connection_state = ConnectionState::WaitingForNetwork;
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        f.actor.handle_cmd(deferred);
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(!f.actor.tokens_to_be_cancelled.contains(&11));
    }

    #[test]
    fn connected_cancel_before_deferred_admission_clears_once_without_dispatch() {
        let mut f = Fixture::new();
        f.actor.connection_state = ConnectionState::Connected;
        f.actor.current_user_id = 7;
        f.actor.network_available = true;
        let mut outbound = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        // Hold a real handle command, modeling a send awaiting overflow admission.
        let deferred = f.command(11, request_flag::LISTEN_AFTER_CANCEL, 2);
        f.bind(11);
        f.handle.cancel_request(11, true);
        let cancellation = f.commands.try_recv().unwrap();
        f.actor.handle_cmd(cancellation);
        // Unknown terminal tokens must not erase another pending cancellation.
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 99, notify_server: false });
        f.actor.handle_cmd(deferred);
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: true });
        f.actor.process_request_queue(0, 0, None);
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        assert!(f.completions().is_empty());
        assert!(f.actor.requests_queue.is_empty());
        assert!(f.actor.running_requests.is_empty());
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(f.actor.tokens_to_be_cancelled.is_empty());
        assert!(!f.actor.guids_by_requests.contains_key(&11));
        assert!(outbound.try_recv().is_err());
    }

    #[test]
    fn consecutive_sends_share_a_frame_but_do_not_flush_a_trailing_deferred_send() {
        let mut f = Fixture::new();
        f.actor.current_user_id = 7;
        f.actor.network_available = true;
        let mut writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        for token in 11..=13 {
            f.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                request_flag::NEED_QUICK_ACK, 2, ConnectionType::Generic as u32, token != 13, token, 0);
        }
        let first = f.commands.try_recv().unwrap();
        f.actor.handle_command_batch(first, &mut f.commands);
        assert!(writer.try_recv().is_ok());
        assert!(writer.try_recv().is_err());
        assert_eq!(f.actor.running_requests.iter().map(|r| r.request_token).collect::<Vec<_>>(), [11, 12]);
        let ack = f.actor.running_requests[0].pending_quick_ack;
        assert!(ack.is_some());
        assert_eq!(f.actor.running_requests[1].pending_quick_ack, ack);
        assert_eq!(f.actor.requests_queue.len(), 1);
        assert_eq!(f.actor.requests_queue[0].request_token, 13);
    }

    #[test]
    fn cancellation_separates_immediate_send_batches() {
        let mut f = Fixture::new();
        f.actor.current_user_id = 7;
        f.actor.network_available = true;
        let mut writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        for token in [11, 12] {
            f.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                0, 2, ConnectionType::Generic as u32, true, token, 0);
            if token == 11 {
                f.handle.cancel_request(token, false);
            }
        }
        let first = f.commands.try_recv().unwrap();
        f.actor.handle_command_batch(first, &mut f.commands);
        assert!(writer.try_recv().is_ok());
        assert!(writer.try_recv().is_ok());
        assert!(writer.try_recv().is_err());
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        assert_eq!(f.actor.running_requests.len(), 1);
        assert_eq!(f.actor.running_requests[0].request_token, 12);
    }

    #[test]
    fn large_offline_send_yields_to_other_events_and_preserves_requests() {
        let mut f = Fixture::new();
        f.actor.current_user_id = 7;
        f.actor.network_available = false;
        for (token, size) in [(11, 2 * 1024 * 1024), (12, 4)] {
            f.handle.send_java_request(vec![0; size], 0, 2, ConnectionType::Upload as u32, true, token, 0);
        }
        let first = f.commands.try_recv().unwrap();
        f.actor.handle_command_batch(first, &mut f.commands);
        assert_eq!(f.actor.requests_queue.len(), 1);
        let next = f.commands.try_recv().unwrap();
        f.actor.handle_command_batch(next, &mut f.commands);
        assert_eq!(f.actor.requests_queue.iter().map(|r| r.request_token).collect::<Vec<_>>(), [11, 12]);
        assert!(f.actor.running_requests.is_empty());
    }

    #[test]
    fn oversized_download_fails_once_but_can_fit_a_premium_lane() {
        let ct = ConnectionType::Download;
        for premium in [false, true] {
            let mut f = Fixture::new();
            f.actor.current_user_id = 7;
            f.actor.current_user_premium = premium;
            f.actor.network_available = true;
            let mut writer = ready_dc(&mut f.actor, 2, ct);
            f.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                request_flag::DOWNLOAD_BYTE_BUDGET, 2, ct as u32, true, 11, 8 * 1024 * 1024 + 1);
            f.bind(11);
            f.actor.handle_cmd(f.commands.try_recv().unwrap());
            f.actor.process_request_queue(0, 0, None);
            assert!(f.actor.requests_queue.is_empty());
            assert_eq!(writer.try_recv().is_ok(), premium);
            if premium {
                assert!(f.completions().is_empty());
                assert_eq!(f.actor.running_requests.len(), 1);
            } else {
                assert_eq!(f.completions(), [Completion { token: 11, code: -1004, dc: 2, response: None }]);
                assert!(!f.actor.guids_by_requests.contains_key(&11));
                assert!(f.actor.running_requests.is_empty());
            }
        }
    }

    #[test]
    fn control_channels_reject_java_rpc_before_reserving_a_token() {
        let mut f = Fixture::new();
        for ct in [ConnectionType::Push, ConnectionType::Proxy] {
            assert_eq!(f.handle.send_java_request(vec![0; 4], 0, 2, ct as u32, true, 11, 0), 0);
        }
        assert!(f.commands.try_recv().is_err());
        assert_eq!(f.handle.send_java_request(vec![0; 4], 0, 2, ConnectionType::Generic as u32, true, 11, 0), 11);
    }

    #[test]
    fn download_cancel_and_legacy_quotas_are_independent_in_both_directions() {
        let ct = ConnectionType::Download;
        for (flags, limit) in [(0, MAX_DOWNLOAD_REQUESTS), (request_flag::IS_CANCEL, MAX_DOWNLOAD_REQUESTS_CANCELS)] {
            let mut f = Fixture::new();
            f.actor.network_available = true;
            let mut writer = ready_dc(&mut f.actor, 2, ct);
            for token in 1..=limit as i32 {
                let mut req = running_request(token, flags, 2);
                req.connection_type_raw = ct as u32;
                f.actor.running_requests.push(req);
            }
            for (token, queued_flags) in [(101, flags), (102, flags ^ request_flag::IS_CANCEL)] {
                let mut req = running_request(token, queued_flags, 2);
                req.clear(true);
                req.connection_type_raw = ct as u32;
                f.actor.requests_queue.push(req);
            }
            f.actor.process_request_queue(0, 0, None);
            assert_eq!(f.actor.requests_queue.len(), 1);
            assert_eq!(f.actor.requests_queue[0].request_token, 101);
            assert_eq!(f.actor.running_requests.last().unwrap().request_token, 102);
            assert!(writer.try_recv().is_ok());
            assert!(writer.try_recv().is_err());
        }
    }

    #[test]
    fn retry_limit_releases_guid_and_download_slot_in_the_same_drain() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        f.actor.network_available = true;
        let _writer = ready_dc(&mut f.actor, 2, ct);
        let mut req = running_request(11, 0, 2);
        req.connection_type_raw = ct as u32;
        req.retry_count = 11;
        req.download_size = 8 * 1024 * 1024;
        f.actor.running_requests.push(req);
        f.bind(11);
        f.actor.invoke_after_by_token.insert(11, (101, 99));
        let mut next = running_request(12, 0, 2);
        next.connection_type_raw = ct as u32;
        next.clear(true);
        next.download_size = 128 * 1024;
        f.actor.requests_queue.push(next);
        f.actor.process_request_queue(ct as u32, 2, Some(0));
        assert_eq!(f.completions(), [Completion { token: 11, code: -123, dc: 2, response: None }]);
        assert!(f.actor.guids_by_requests.is_empty());
        assert!(f.actor.requests_by_guids.is_empty());
        assert!(f.actor.invoke_after_by_token.is_empty());
        assert!(f.actor.requests_queue.is_empty());
        assert_eq!(f.actor.running_requests.len(), 1);
        assert_eq!(f.actor.running_requests[0].request_token, 12);
    }

    #[test]
    fn file_migration_is_delivered_once_without_moving_the_account() {
        let mut f = Fixture::new();
        f.actor.current_datacenter_id = 2;
        let mut req = running_request(11, 0, 2);
        req.connection_type_raw = ConnectionType::Download as u32;
        f.actor.running_requests.push(req);
        f.bind(11);
        for text in ["FILE_MIGRATE_12", "USER_MIGRATE_3"] {
            f.actor.handle_rpc_result(2, ConnectionType::Download, 101, 0,
                &mut rpc_error_code(303, text));
        }
        assert_eq!(f.completions(), [Completion { token: 11, code: 303, dc: 2, response: None }]);
        assert!(f.actor.guids_by_requests.is_empty());
        assert_eq!(f.actor.current_datacenter_id, 2);
        assert_eq!(f.actor.moving_to_datacenter_id, DEFAULT_DATACENTER_ID);
    }

    #[test]
    fn invalid_or_cancelled_migration_cannot_redirect_the_account() {
        for (text, cancelled) in [("USER_MIGRATE_3", true), ("PHONE_MIGRATE_0", false),
                ("X_NETWORK_MIGRATE_12", false), ("USER_MIGRATE_2147483647", false)] {
            let mut f = Fixture::new();
            f.actor.current_datacenter_id = 2;
            f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
            if cancelled {
                f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
            }
            f.actor.handle_rpc_result(2, ConnectionType::Generic, 101, 0, &mut rpc_error_code(303, text));
            assert_eq!(f.completions(), [Completion { token: 11, code: 303, dc: 2, response: None }]);
            assert_eq!(f.actor.current_datacenter_id, 2);
            assert_eq!(f.actor.moving_to_datacenter_id, DEFAULT_DATACENTER_ID);
        }
    }

    #[test]
    fn unsent_or_unanswered_drop_expires_offline_with_its_listener() {
        for sent in [false, true] {
            let mut f = Fixture::new();
            f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
            f.actor.last_invoke_after_message_id = 101;
            f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: true });
            assert_eq!(f.actor.requests_queue.len(), 1);
            let expiry = f.actor.requests_queue[0].clear_after;
            assert!(expiry >= 25);
            if sent {
                let drop_request = f.actor.requests_queue.pop().unwrap();
                f.actor.running_requests.push(drop_request);
            }
            // The flag alone does not imply an internal, disposable drop answer.
            f.admit(12, request_flag::IS_CANCEL | request_flag::WITHOUT_LOGIN, 2);
            f.actor.expire_cancelled_requests(expiry);
            assert!(f.actor.running_requests.is_empty());
            assert_eq!(f.actor.requests_queue.len(), 1);
            assert_eq!(f.actor.requests_queue[0].request_token, 12);
            assert_eq!(f.actor.last_invoke_after_message_id, 0);
            assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        }
    }

    #[test]
    fn delayed_drop_response_does_not_renew_retention_or_deliver_an_expired_reply() {
        let mut f = Fixture::new();
        f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: true });
        let mut drop_request = f.actor.requests_queue.pop().unwrap();
        drop_request.message_id = 105;
        f.actor.running_requests.push(drop_request);
        let deadline = f.actor.running_requests[0].clear_after;
        f.at_second(20);
        let bytes = super::super::mtproto_scheme::RpcDropAnswer::DROPPED_RUNNING_CONSTRUCTOR.to_le_bytes();
        f.actor.handle_rpc_result(2, ConnectionType::Generic, 105, 0, &mut NativeByteBuffer::from_slice(&bytes));
        assert_eq!(f.actor.running_requests.len(), 1);
        assert_eq!(f.actor.running_requests[0].clear_after, deadline);
        f.at_second(deadline as u64);
        f.actor.handle_rpc_result(2, ConnectionType::Generic, 101, 0,
            &mut NativeByteBuffer::from_slice(&TlBool::TRUE_CONSTRUCTOR.to_le_bytes()));
        assert!(f.actor.running_requests.is_empty());
        assert!(f.completions().is_empty());
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
    }

    #[test]
    fn repeated_cancel_for_late_listener_dispatches_only_one_drop_answer() {
        let mut f = Fixture::new();
        f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
        for _ in 0..2 {
            f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: true });
        }
        assert_eq!(f.actor.requests_queue.len(), 1);
        assert!(f.actor.requests_queue[0].is_cancel_request());
        assert_eq!(f.actor.running_requests.len(), 1);
        assert!(f.actor.running_requests[0].cancelled);
    }

    #[test]
    fn cancelled_late_listener_expires_without_a_server_answer() {
        let mut f = Fixture::new();
        f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
        f.bind(11);
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        let deadline = f.actor.running_requests[0].clear_after;
        assert!(deadline > (f.actor.now_monotonic_millis() / 1000) as i32);
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        assert_eq!(f.actor.running_requests[0].clear_after, deadline);
        f.actor.process_request_queue(0, 0, None);
        assert_eq!(f.actor.running_requests.len(), 1);
        assert!(f.delegate.clears.lock().unwrap().is_empty());
        f.actor.running_requests[0].clear_after = (f.actor.now_monotonic_millis() / 1000) as i32 - 1;
        f.actor.process_request_queue(0, 0, None);
        f.actor.process_request_queue(0, 0, None);
        assert!(f.actor.running_requests.is_empty());
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        assert!(f.actor.guids_by_requests.is_empty());
    }

    #[test]
    fn cancelled_late_listener_can_complete_once_before_expiry() {
        let mut f = Fixture::new();
        f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        let bytes = TlBool::TRUE_CONSTRUCTOR.to_le_bytes();
        for _ in 0..2 {
            f.actor.handle_rpc_result(2, ConnectionType::Generic, 101, 0,
                &mut NativeByteBuffer::from_slice(&bytes));
        }
        f.actor.process_request_queue(0, 0, None);
        assert_eq!(f.completions(), [Completion { token: 11, code: 0, dc: 2, response: Some(bytes.to_vec()) }]);
        assert!(f.actor.running_requests.is_empty());
        assert!(f.delegate.clears.lock().unwrap().is_empty());
    }

    #[test]
    fn periodic_tick_expires_cancelled_listeners_without_keys_or_while_paused() {
        for paused in [false, true] {
            let mut f = Fixture::new();
            f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
            f.bind(11);
            f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
            f.actor.running_requests[0].clear_after = -1;
            if paused {
                f.actor.last_pause_time = -100_000;
                f.actor.next_sleep_timeout = 0;
            }
            f.actor.on_periodic_tick();
            f.actor.on_periodic_tick();
            assert!(f.actor.running_requests.is_empty());
            assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
            assert!(f.actor.guids_by_requests.is_empty());
            assert!(f.completions().is_empty());
            assert_eq!(f.actor.network_paused, paused);
        }
    }

    #[test]
    fn cleanup_clears_cancelled_listeners_without_terminal_completion_or_relogin_replay() {
        let mut f = Fixture::new();
        f.actor.running_requests.push(running_request(11, request_flag::LISTEN_AFTER_CANCEL, 2));
        f.bind(11);
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        f.actor.handle_cmd(ManagerCmd::CleanUp { reset_keys: false, datacenter_id: -1, request_generation: None });
        f.actor.handle_cmd(ManagerCmd::CleanUp { reset_keys: false, datacenter_id: -1, request_generation: None });
        f.actor.handle_cmd(ManagerCmd::SetUserId(8));
        assert!(f.actor.running_requests.is_empty());
        assert!(f.actor.requests_queue.is_empty());
        assert!(f.actor.waiting_login_requests.is_empty());
        assert!(f.actor.guids_by_requests.is_empty());
        assert_eq!(*f.delegate.clears.lock().unwrap(), [(11, true)]);
        assert!(f.completions().is_empty());
    }

    #[test]
    fn repeated_early_disconnects_back_off_until_progress_or_network_change() {
        let mut conn = super::super::connection::Connection::new(3, ConnectionType::Download, 0);
        conn.schedule_reconnect(1_000, 0);
        assert_eq!(conn.reconnect_at_ms, None);
        for delay in [100, 200, 400, 800, 1_600, 3_200, 6_400, 8_000, 8_000] {
            conn.schedule_reconnect(1_000, 0);
            assert_eq!(conn.reconnect_at_ms, Some(1_000 + delay));
        }
        conn.set_has_useful_data(10_000);
        conn.schedule_reconnect(11_000, 100);
        assert_eq!(conn.reconnect_at_ms, Some(11_100));
        conn.reset_backoff();
        conn.schedule_reconnect(12_000, 1_000);
        assert_eq!(conn.reconnect_at_ms, Some(13_000));
        conn.schedule_reconnect(13_000, 1_000);
        assert_eq!(conn.reconnect_at_ms, Some(15_000));
    }

    #[test]
    fn expired_reconnect_does_not_reopen_a_transfer_without_work() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        let _writer = ready_dc(&mut f.actor, 3, ct);
        f.actor.network_available = true;
        f.actor.on_connection_disconnected(3, ct, 0, 1, 111, false);
        let slot = f.actor.datacenters[&3].connections.get(ct, 0).unwrap();
        assert!(slot.reconnect_at_ms.is_some());
        let generation = slot.generation;
        f.at_second(2);
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters[&3].connections.get(ct, 0).unwrap();
        assert_eq!(slot.reconnect_at_ms, None);
        assert_eq!(slot.generation, generation);
        assert!(slot.is_disconnected());
    }

    #[test]
    fn running_download_reopens_its_slot_after_eof_or_discard() {
        let ct = ConnectionType::Download;
        let numbered = ct as u32 | (1 << 16);
        for discard in [false, true] {
            let mut f = Fixture::new();
            let mut other = ready_dc(&mut f.actor, 3, ct);
            let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.get_or_create(3, ct, 1).unwrap();
            slot.state = TcpConnectionState::Connected;
            slot.connection_token = 42;
            let _old_writer = slot.test_outbound_queue(1);
            let mut request = running_request(11, request_flag::LISTEN_AFTER_CANCEL, 3);
            request.connection_type_raw = numbered;
            f.actor.running_requests.push(request);
            f.actor.network_available = true;
            if discard {
                f.actor.handle_cmd(ManagerCmd::DiscardConnection { dc_id: 3, connection_type: numbered });
            } else {
                f.actor.on_connection_disconnected(3, ct, 1, 1, 0, false);
            }

            // No queued work can reopen slot 1. The fixture has no DC addresses,
            // so endpoint parsing stops before TCP and we supply the new writer.
            f.actor.process_request_queue(0, 0, None);
            let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.get_mut(ct, 1).unwrap();
            assert_eq!(slot.state, TcpConnectionState::Connecting);
            slot.drop_socket();
            let mut writer = slot.test_outbound_queue(2);
            f.actor.on_connection_connected(3, ct, 1, 43);
            f.actor.process_request_queue(0, 0, None);
            let bytes = TlBool::TRUE_CONSTRUCTOR.to_le_bytes();
            assert_eq!(outbound_rpc(writer.try_recv().unwrap()), (101, bytes.to_vec()));
            assert!(writer.try_recv().is_err() && other.try_recv().is_err());
            assert_eq!(f.actor.running_requests[0].retry_count, 1);
            f.actor.handle_rpc_result(3, ct, 101, 0, &mut NativeByteBuffer::from_slice(&bytes));
            assert_eq!(f.completions(), [Completion { token: 11, code: 0, dc: 3, response: Some(bytes.to_vec()) }]);
            assert!(f.actor.running_requests.is_empty());
        }
    }

    #[test]
    fn upload_eof_recovers_only_the_failed_writer_and_ignores_stale_events() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Upload;
        let mut sibling = ready_dc(&mut f.actor, 2, ct);
        let slot = f.actor.datacenters.get_mut(&2).unwrap().connections.get_or_create(2, ct, 1).unwrap();
        slot.state = TcpConnectionState::Connected;
        slot.connection_token = 41;
        let mut old = slot.test_outbound_queue(1);
        f.actor.current_user_id = 7;
        f.actor.network_available = true;
        let bytes = TlBool::TRUE_CONSTRUCTOR.to_le_bytes();
        for num in [0, 1] {
            f.handle.send_java_request(bytes.to_vec(), 0, DEFAULT_DATACENTER_ID,
                ct as u32 | (num << 16), true, 11 + num as i32, 0);
            f.actor.handle_cmd(f.commands.try_recv().unwrap());
        }
        let sibling_id = outbound_rpc(sibling.try_recv().unwrap()).0;
        let original = outbound_rpc(old.try_recv().unwrap());
        let eof = || TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 1,
            event: ConnectionEvent::Disconnected { generation: 0, reason: 1, error: 0, tls_hash_mismatch: false },
        };
        f.actor.handle_socket_event(eof());
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters.get_mut(&2).unwrap().connections.get_mut(ct, 1).unwrap();
        assert_eq!(slot.state, TcpConnectionState::Connecting);
        let generation = slot.generation;
        slot.drop_socket();
        let mut writer = slot.test_outbound_queue(2);
        f.actor.handle_socket_event(TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 1,
            event: ConnectionEvent::Connected { generation, token: 43 },
        });
        f.actor.handle_socket_event(eof());
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()), original);

        // The server's first message for slot 1 says nothing about slot 0.
        let created = super::super::mtproto_scheme::TlNewSessionCreated {
            first_msg_id: original.0, unique_id: 27, server_salt: 19,
        };
        f.actor.process_parsed_server_object(ParsedMtprotoObject::NewSessionCreated(created),
            2, ct, 1, 0, 0, 0, 0, 0);
        f.actor.on_periodic_tick();
        assert_eq!(f.actor.running_requests[0].message_id, sibling_id);
        assert_eq!(f.actor.running_requests[0].retry_count, 0);
        assert_eq!(f.actor.running_requests[1].retry_count, 1);
        assert!(sibling.try_recv().is_err() && writer.try_recv().is_err());
        for _ in 0..2 {
            f.actor.handle_rpc_result(2, ct, original.0, 0, &mut NativeByteBuffer::from_slice(&bytes));
        }
        assert_eq!(f.completions(), [Completion { token: 12, code: 0, dc: 2, response: Some(bytes.to_vec()) }]);
    }

    #[test]
    fn secondary_rpc_reopens_after_offline_eof_without_bypassing_backoff_or_flood_wait() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Generic;
        let _primary = ready_dc(&mut f.actor, 2, ct);
        let _old = ready_dc(&mut f.actor, 3, ct);
        f.actor.running_requests.push(running_request(11, 0, 3));
        let mut waiting = running_request(12, 0, 3);
        waiting.clear(true);
        waiting.failed_by_flood_wait = 120;
        waiting.min_start_time = 120;
        f.actor.running_requests.push(waiting);
        f.actor.on_connection_disconnected(3, ct, 0, 1, 0, false);
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.generic.as_mut().unwrap();
        assert_eq!(slot.state, TcpConnectionState::Reconnecting);
        slot.reconnect_at_ms = Some(i64::MAX);
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI, false);
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.generic.as_mut().unwrap();
        assert_eq!(slot.state, TcpConnectionState::Reconnecting);
        // A timer can expire offline. Only running work remains to reopen the slot.
        f.actor.network_available = false;
        slot.reconnect_at_ms = Some(0);
        f.actor.on_periodic_tick();
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI, false);
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.generic.as_mut().unwrap();
        assert_eq!(slot.state, TcpConnectionState::Connecting);
        slot.drop_socket();
        let mut writer = slot.test_outbound_queue(2);
        f.actor.on_connection_connected(3, ct, 0, 43);
        let created = super::super::mtproto_scheme::TlNewSessionCreated {
            first_msg_id: 101, unique_id: 29, server_salt: 23,
        };
        f.actor.process_parsed_server_object(ParsedMtprotoObject::NewSessionCreated(created),
            3, ct, 0, 0, 0, 0, 0, 0);
        f.actor.on_periodic_tick();
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()).0, 101);
        assert_eq!(f.actor.running_requests[1].connection_token, 0);
        assert_eq!(f.actor.running_requests[1].min_start_time, 120);
        assert!(writer.try_recv().is_err());
    }

    #[test]
    fn closed_writer_releases_rejected_rpc_even_without_a_disconnect_event() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Generic;
        let _primary = ready_dc(&mut f.actor, 2, ct);
        drop(ready_dc(&mut f.actor, 3, ct));
        f.actor.network_available = true;
        f.actor.current_user_id = 7;
        f.admit(11, 0, 3);
        f.actor.process_request_queue(0, 0, None);
        let mid = f.actor.running_requests[0].message_id;
        assert_eq!(f.actor.running_requests[0].connection_token, 0);
        f.actor.on_periodic_tick();
        let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.generic.as_mut().unwrap();
        assert_eq!(slot.state, TcpConnectionState::Connecting);
        slot.drop_socket();
        let mut writer = slot.test_outbound_queue(2);
        f.actor.on_connection_connected(3, ct, 0, 43);
        f.actor.on_periodic_tick();
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()).0, mid);
        assert!(writer.try_recv().is_err());
        assert_eq!(f.actor.running_requests[0].retry_count, 0);
    }

    #[test]
    fn saturated_admission_rejects_sends_without_starving_cleanup_or_leaking_reservations() {
        let mut f = Fixture::new();
        let send = |handle: &ConnectionsManagerHandle, token| {
            handle.send_java_request(vec![1, 2, 3, 4], 0, 2, ConnectionType::Generic as u32, false, token, 0)
        };
        assert_eq!(send(&f.handle, 11), 11);
        assert_eq!(send(&f.handle, 11), 0);
        let cmd = f.commands.try_recv().unwrap();
        f.actor.handle_cmd(cmd);
        assert!(f.handle.admission.lock().unwrap().pending_sends.is_empty());
        // The actor has received the command but is still holding it for login.
        assert_eq!(send(&f.handle, 11), 0);
        f.actor.handle_cmd(ManagerCmd::CancelRequest { token: 11, notify_server: false });
        assert_eq!(send(&f.handle, 11), 11);
        f.actor.handle_cmd(f.commands.try_recv().unwrap());
        {
            let mut state = f.handle.admission.lock().unwrap();
            // Model a blocked drain without spawning a task.
            state.draining = true;
            state.overflow.extend((0..ACTOR_CMD_CAPACITY).map(|_| ManagerCmd::PauseNetwork));
        }
        assert_eq!(send(&f.handle, 13), 0);
        assert_eq!(f.handle.check_proxy("proxy.invalid".into(), 1080, String::new(),
            String::new(), String::new(), 4), 0);
        f.handle.clean_up(false, -1);
        let state = f.handle.admission.lock().unwrap();
        assert!(matches!(state.overflow.back(), Some(ManagerCmd::CleanUp { .. })));
        assert!(state.pending_sends.is_empty());
        let usage = Arc::clone(&state.request_usage);
        drop(state);
        f.commands.close();
        assert_eq!(send(&f.handle, 14), 0);
        // Both the saturated and closed send paths must return capacity.
        assert!(JavaRequestLease::reserve(&usage, 13, 4, 0).is_some());
        assert!(JavaRequestLease::reserve(&usage, 14, 4, 0).is_some());
    }

    fn queue_proxy_check(f: &mut Fixture, id: u64) {
        f.actor.handle_cmd(ManagerCmd::CheckProxy {
            address: "proxy.invalid".into(),
            port: 1080,
            username: String::new(),
            password: String::new(),
            secret: String::new(),
            ping_id: 2_000_000 + id as i64,
            callback_id: id,
        });
    }

    fn arm_test_proxy(f: &mut Fixture) -> mpsc::Receiver<OutboundPacket> {
        queue_proxy_check(f, 17);
        let mut info = f.actor.proxy_check_queue.pop_front().unwrap();
        info.request_token = 123;
        let writer = ready_dc(&mut f.actor, 2, ConnectionType::Proxy);
        let conn = f.actor.datacenters.get_mut(&2).unwrap()
            .connections.get_mut(ConnectionType::Proxy, 0).unwrap();
        conn.state = TcpConnectionState::Connecting;
        conn.connection_token = 0;
        conn.override_proxy = Some(ProxyConfig {
            address: info.address.clone(), port: info.port, username: String::new(),
            password: String::new(), secret: Vec::new(),
        });
        f.actor.requests_queue.push(Request::new(
            0, info.request_token, ConnectionType::Proxy as u32,
            request_flag::ENABLE_UNAUTHORIZED | request_flag::WITHOUT_LOGIN, 2, 0,
            RpcPayload::Ping(TlPing { ping_id: info.ping_id }), RequestCallback::None,
        ));
        f.actor.proxy_active_checks.push(info);
        writer
    }

    #[test]
    fn expired_and_disconnected_proxy_checks_release_the_callback_and_unsent_ping_once() {
        let mut f = Fixture::new();
        queue_proxy_check(&mut f, 15);
        f.actor.proxy_check_queue[0].deadline_ms = 0;
        f.actor.on_periodic_tick();
        f.actor.on_periodic_tick();
        assert_eq!(*f.delegate.proxy_results.lock().unwrap(), [(15, -1)]);
        for expire in [false, true] {
            let mut f = Fixture::new();
            let writer = arm_test_proxy(&mut f);
            if expire {
                f.actor.proxy_active_checks[0].deadline_ms = 0;
                f.actor.on_periodic_tick();
            } else {
                f.actor.on_connection_disconnected(2, ConnectionType::Proxy, 0, 1, 0, false);
            }
            f.actor.on_periodic_tick();
            assert!(f.actor.requests_queue.is_empty());
            assert!(f.actor.running_requests.is_empty());
            assert!(f.actor.proxy_active_checks.is_empty());
            assert!(writer.is_closed());
            let conn = f.actor.datacenters[&2].connections.get(ConnectionType::Proxy, 0).unwrap();
            assert!(conn.override_proxy.is_none());
            assert_eq!(*f.delegate.proxy_results.lock().unwrap(), [(17, -1)]);
        }
    }

    #[test]
    fn proxy_ping_waits_for_a_live_token_and_only_its_own_pong_completes_it_once() {
        let mut f = Fixture::new();
        let mut writer = arm_test_proxy(&mut f);
        f.actor.network_available = true;
        f.actor.process_request_queue(0, 0, None);
        assert!(writer.try_recv().is_err());
        assert_eq!(f.actor.requests_queue.len(), 1);
        f.actor.on_connection_connected(2, ConnectionType::Proxy, 0, 71);
        assert!(writer.try_recv().is_ok());
        assert!(writer.try_recv().is_err());
        let pong = super::super::mtproto_scheme::TlPong { msg_id: 101, ping_id: 2_000_017 };
        for num in [1, 0, 0] {
            f.actor.process_parsed_server_object(ParsedMtprotoObject::Pong(pong),
                2, ConnectionType::Proxy, num, 0, 0, 0, 0, 0);
            if num == 1 {
                assert!(f.delegate.proxy_results.lock().unwrap().is_empty());
            }
        }
        let results = f.delegate.proxy_results.lock().unwrap();
        assert_eq!(results.len(), 1);
        assert_eq!(results[0].0, 17);
        assert!(results[0].1 >= 0);
        assert!(writer.is_closed());
        assert!(f.actor.running_requests.is_empty());
    }

    #[test]
    fn repeated_network_notifications_preserve_writers_but_offline_retires_them_once() {
        let mut f = Fixture::new();
        let mut old = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        f.actor.network_available = true;
        f.actor.current_network_type = NETWORK_TYPE_WIFI;
        f.actor.connection_state = ConnectionState::Connected;
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI, true);
        assert!(f.actor.network_slow);
        assert!(!old.is_closed());
        assert!(f.delegate.states.lock().unwrap().is_empty());
        f.actor.set_network_available(false, NETWORK_TYPE_WIFI, false);
        f.actor.set_network_available(false, NETWORK_TYPE_WIFI, false);
        assert!(old.is_closed());
        assert!(old.try_recv().is_err());
        let slot = f.actor.datacenters[&2].connections.generic.as_ref().unwrap();
        assert_eq!(slot.generation, 1);
        assert_eq!(slot.connection_token, 0);
        assert!(slot.is_suspended());
        f.actor.network_paused = true;
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI, false);
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI, false);
        assert!(f.actor.datacenters[&2].connections.generic.as_ref().unwrap().is_suspended());
        assert_eq!(*f.delegate.states.lock().unwrap(), [
            ConnectionState::WaitingForNetwork, ConnectionState::Connecting,
        ]);
    }

    #[test]
    fn online_network_switch_invalidates_old_media_and_rearms_handshake_while_paused() {
        let mut f = Fixture::new();
        let old = ready_dc(&mut f.actor, 2, ConnectionType::GenericMedia);
        f.actor.network_available = true;
        f.actor.current_network_type = NETWORK_TYPE_WIFI;
        f.actor.network_paused = true;
        f.actor.proxy_address = "proxy.invalid".to_string();
        f.actor.connection_state = ConnectionState::Connected;
        let mut hs = HandshakeStateMachine::new(2, HandshakeType::MediaTemp, false, false);
        hs.stage = HandshakeStage::SentReqPq;
        f.actor.datacenters.get_mut(&2).unwrap().handshakes.push(hs);
        let (reply, mut rx) = tokio::sync::oneshot::channel();
        f.actor.pending_host_resolves.insert(17, ("test.invalid".into(), reply));
        f.actor.set_network_available(true, NETWORK_TYPE_WIFI + 1, false);
        assert!(old.is_closed());
        assert!(rx.try_recv().is_err());
        assert!(f.actor.pending_host_resolves.is_empty());
        assert!(f.actor.datacenters[&2].handshakes[0].need_resend_on_connect);
        assert_eq!(f.actor.connection_state, ConnectionState::ConnectingViaProxy);
    }

    #[test]
    fn reconnect_retries_only_the_affected_handshake_even_on_a_fallback_endpoint() {
        let mut f = Fixture::new();
        let mut generic = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        let slot = dc.connections.get_or_create(2, ConnectionType::GenericMedia, 0).unwrap();
        slot.is_media_connection = false;
        let mut media = slot.test_outbound_queue(2);
        for ty in [HandshakeType::Temp, HandshakeType::MediaTemp] {
            let mut hs = HandshakeStateMachine::new(2, ty, false, false);
            hs.stage = HandshakeStage::SentReqPq;
            hs.need_resend_on_connect = true;
            dc.handshakes.push(hs);
        }

        f.actor.on_connection_connected(2, ConnectionType::GenericMedia, 0, 52);
        assert!(media.try_recv().is_ok());
        assert!(generic.try_recv().is_err());
        assert!(f.actor.datacenters[&2].handshakes[0].need_resend_on_connect);
        assert!(!f.actor.datacenters[&2].handshakes[1].need_resend_on_connect);
        f.actor.on_connection_connected(2, ConnectionType::Generic, 0, 53);
        assert!(generic.try_recv().is_ok());
        assert!(media.try_recv().is_err());
    }

    #[test]
    fn silent_first_handshake_retries_before_any_key_is_available() {
        let mut f = Fixture::new();
        let mut writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        f.actor.network_available = true;
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        dc.auth_key_temp = None;
        let mut hs = HandshakeStateMachine::new(2, HandshakeType::Perm, false, false);
        hs.stage = HandshakeStage::SentReqPq;
        dc.handshakes.push(hs);
        f.actor.send_handshake_packet(2, ConnectionType::Generic, make_packet_buffer(b"TEST"));
        assert!(writer.try_recv().is_ok());
        f.at_second(5);
        f.actor.on_periodic_tick();
        assert!(!writer.is_closed());
        f.at_second(35);
        f.actor.on_periodic_tick();
        assert!(writer.is_closed());
        let dc = &f.actor.datacenters[&2];
        assert!(dc.handshakes[0].need_resend_on_connect);
        assert!(dc.connections.get(ConnectionType::Generic, 0).unwrap().reconnect_at_ms.is_some());
    }

    #[test]
    fn generic_and_push_pongs_complete_only_their_own_ping() {
        let mut f = Fixture::new();
        let _writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        f.actor.network_available = true;
        f.actor.current_user_id = 7;
        f.actor.registered_for_internal_push = true;
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        let push = dc.connections.get_or_create(2, ConnectionType::Push, 0).unwrap();
        push.state = TcpConnectionState::Connected;
        push.connection_token = 43;
        let _push_writer = push.test_outbound_queue(2);
        f.actor.send_ping(2, false);
        f.actor.send_ping(2, true);
        let generic_id = f.actor.pending_ping.unwrap().0;
        let push_id = f.actor.pending_push_ping.unwrap();
        assert_ne!(generic_id, push_id);
        let pong = |actor: &mut ConnectionsManagerActor, ct, ping_id| {
            let payload = super::super::mtproto_scheme::TlPong { msg_id: 101, ping_id };
            actor.process_parsed_server_object(ParsedMtprotoObject::Pong(payload), 2, ct, 0, 0, 0, 0, 0, 0);
        };
        pong(&mut f.actor, ConnectionType::Push, generic_id);
        pong(&mut f.actor, ConnectionType::Generic, push_id);
        assert_eq!(f.actor.pending_push_ping, Some(push_id));
        assert_eq!(f.actor.pending_ping.unwrap().0, generic_id);
        pong(&mut f.actor, ConnectionType::Generic, generic_id);
        assert!(f.actor.pending_ping.is_none());
        assert_eq!(f.actor.pending_push_ping, Some(push_id));
        pong(&mut f.actor, ConnectionType::Push, push_id);
        assert!(f.actor.pending_push_ping.is_none());
    }

    #[test]
    fn rejected_ping_never_arms_timeout_and_repeated_pings_cannot_hide_a_silent_peer() {
        let mut f = Fixture::new();
        drop(ready_dc(&mut f.actor, 2, ConnectionType::Generic));
        f.actor.network_available = true;
        f.actor.last_ping_time = -19_000;
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        let conn = dc.connections.get_mut(ConnectionType::Generic, 0).unwrap();
        let mut writer = conn.test_outbound_queue(1);
        assert!(conn.send_packet(make_packet_buffer(b"FULL"), false, false));
        f.actor.send_ping(2, false);
        assert!(f.actor.pending_ping.is_none());
        assert_eq!(f.actor.last_ping_time, -19_000);
        assert!(writer.try_recv().is_ok());
        f.actor.send_ping(2, false);
        let (old_id, first) = f.actor.pending_ping.unwrap();
        assert!(writer.try_recv().is_ok());
        f.at_second(90);
        f.actor.send_ping(2, false);
        let (new_id, since) = f.actor.pending_ping.unwrap();
        assert_ne!(new_id, old_id);
        assert_eq!(first, since);
        f.actor.recover_stalled_rpc_slots(90_000);
        assert!(writer.is_closed());
        assert!(f.actor.pending_ping.is_none());
    }

    #[test]
    fn closed_handshake_writer_schedules_retry_and_preserves_pending_bind() {
        let mut f = Fixture::new();
        drop(ready_dc(&mut f.actor, 2, ConnectionType::Generic));
        f.actor.network_available = true;
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        let mut hs = HandshakeStateMachine::new(2, HandshakeType::Temp, false, false);
        hs.stage = HandshakeStage::SentReqPq;
        dc.handshakes.push(hs);
        f.actor.restart_channel_handshake(2, ConnectionType::Generic);
        let dc = f.actor.datacenters.get_mut(&2).unwrap();
        let slot = dc.connections.get_mut(ConnectionType::Generic, 0).unwrap();
        assert!(slot.reconnect_at_ms.is_some());
        assert!(dc.handshakes[0].need_resend_on_connect);
        dc.handshakes[0].stage = HandshakeStage::BindingTempKey;
        dc.handshakes[0].need_resend_on_connect = false;
        ConnectionsManagerActor::mark_handshake_disconnected(dc, ConnectionType::Generic);
        assert!(!dc.handshakes[0].need_resend_on_connect);
    }

    #[test]
    fn old_io_events_cannot_extend_the_deadline_of_a_replacement_writer() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Upload;
        let _writer = ready_dc(&mut f.actor, 2, ct);
        let slot = (2, ct, 0);
        f.actor.datacenters.get_mut(&2).unwrap().connections.get_mut(ct, 0).unwrap().generation = 9;
        for event in [
            ConnectionEvent::BytesSent { generation: 8, amount: 64, network_type: NETWORK_TYPE_WIFI },
            ConnectionEvent::BytesReceived { generation: 8, amount: 128, network_type: NETWORK_TYPE_WIFI },
        ] {
            f.actor.handle_socket_event(TaggedSocketEvent { dc_id: 2, conn_type: ct, conn_num: 0, event });
        }
        assert!(!f.actor.last_rpc_progress.contains_key(&slot));
        f.actor.handle_socket_event(TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 0,
            event: ConnectionEvent::BytesSent { generation: 9, amount: 64, network_type: NETWORK_TYPE_WIFI },
        });
        assert!(f.actor.last_rpc_progress.contains_key(&slot));
    }

    #[test]
    fn dns_waiters_survive_mismatched_replies_and_expire_after_cancellation() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Proxy;
        let _writer = ready_dc(&mut f.actor, 2, ct);
        let lookup = |reply| TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 0,
            event: ConnectionEvent::NeedHostResolve { generation: 0, host: "proxy.example".into(), reply },
        };
        let (tx, mut rx) = tokio::sync::oneshot::channel();
        f.actor.handle_socket_event(lookup(tx));
        let token = *f.actor.pending_host_resolves.keys().next().unwrap();
        let answer = |host: &str| ManagerCmd::OnHostNameResolved {
            token, host: host.to_string(), ip: "192.0.2.1".into(),
        };
        f.actor.handle_cmd(answer("other.example"));
        assert!(f.actor.pending_host_resolves.contains_key(&token));
        f.actor.handle_cmd(answer("proxy.example"));
        assert_eq!(rx.try_recv().unwrap().as_deref(), Some("192.0.2.1"));
        let (tx, rx) = tokio::sync::oneshot::channel();
        f.actor.handle_socket_event(lookup(tx));
        assert_eq!(f.actor.pending_host_resolves.len(), 1);
        drop(rx);
        f.actor.on_periodic_tick();
        assert!(f.actor.pending_host_resolves.is_empty());
        let (tx, mut rx) = tokio::sync::oneshot::channel();
        f.actor.delegate = None;
        f.actor.handle_socket_event(lookup(tx));
        assert!(rx.try_recv().is_err());
        assert!(f.actor.pending_host_resolves.is_empty());
    }

    #[test]
    fn out_of_range_media_slot_never_recurses_or_replaces_a_valid_connection() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Upload;
        let _writer = ready_dc(&mut f.actor, 2, ct);
        f.actor.connect_slot(2, ct, u8::MAX);
        assert_eq!(f.actor.datacenters[&2].connections.get(ct, 0).unwrap().connection_token, 42);
    }

    #[test]
    fn stalled_rpc_retires_only_a_silent_writer_after_the_last_progress() {
        for ct in [ConnectionType::Generic, ConnectionType::Upload, ConnectionType::Download] {
            let mut f = Fixture::new();
            let _primary = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
            let mut old = ready_dc(&mut f.actor, 3, ct);
            f.actor.current_user_id = 7;
            f.actor.network_available = true;
            f.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                0, 3, ct as u32, true, 11, 0);
            f.actor.handle_cmd(f.commands.try_recv().unwrap());
            let original = outbound_rpc(old.try_recv().unwrap());
            // A partial reply, including a large slow download, is still progress.
            f.at_second(55);
            f.actor.handle_socket_event(TaggedSocketEvent {
                dc_id: 3, conn_type: ct, conn_num: 0,
                event: ConnectionEvent::BytesReceived { generation: 0, amount: 16, network_type: NETWORK_TYPE_WIFI },
            });
            f.at_second(75);
            f.actor.on_periodic_tick();
            assert_eq!(f.actor.datacenters[&3].connections.get(ct, 0).unwrap().connection_token, 42);
            assert!(old.try_recv().is_err());
            f.at_second(120);
            f.actor.on_periodic_tick();
            let slot = f.actor.datacenters.get_mut(&3).unwrap().connections.get_mut(ct, 0).unwrap();
            assert_eq!(slot.state, TcpConnectionState::Connecting);
            assert_eq!(slot.connection_token, 0);
            slot.drop_socket();
            let mut writer = slot.test_outbound_queue(2);
            f.actor.on_connection_connected(3, ct, 0, 43);
            f.actor.on_periodic_tick();
            assert_eq!(outbound_rpc(writer.try_recv().unwrap()), original);
            assert!(writer.try_recv().is_err());
            assert_eq!(f.actor.running_requests[0].retry_count, 1);
        }
    }

    #[test]
    fn busy_sibling_cannot_starve_recovery_of_a_silent_download() {
        let mut f = Fixture::new();
        let _primary = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        let ct = ConnectionType::Download;
        let writer = ready_dc(&mut f.actor, 3, ct);
        let mut req = running_request(11, 0, 3);
        req.connection_type_raw = ct as u32;
        f.actor.running_requests.push(req);
        f.actor.network_available = true;
        let (tx, mut rx) = mpsc::channel(1);
        f.actor.sock_tx = tx;
        let traffic = || TaggedSocketEvent {
            dc_id: 2, conn_type: ConnectionType::Generic, conn_num: 0,
            event: ConnectionEvent::BytesReceived { generation: 0, amount: 4, network_type: NETWORK_TYPE_WIFI },
        };
        f.actor.sock_tx.try_send(traffic()).unwrap();
        f.at_second(90);
        f.actor.recover_stalled_rpc_slots(90_000);
        assert!(!writer.is_closed());
        f.actor.handle_socket_event(rx.try_recv().unwrap());
        f.actor.sock_tx.try_send(traffic()).unwrap();
        f.actor.recover_stalled_rpc_slots(91_000);
        assert!(writer.is_closed());
        assert_eq!(f.actor.datacenters[&2].connections.get(ConnectionType::Generic, 0).unwrap().connection_token, 42);
    }

    #[test]
    fn a_recreated_datacenter_rejects_the_old_socket_generation() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        f.actor.network_available = true;
        f.actor.datacenters.insert(2, Datacenter::new(0, 2, ""));
        f.actor.connect_slot(2, ct, 0);
        let old = f.actor.datacenters[&2].connections.get(ct, 0).unwrap().generation;
        f.actor.datacenters.insert(2, Datacenter::new(0, 2, ""));
        f.actor.connect_slot(2, ct, 0);
        f.actor.handle_socket_event(TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 0,
            event: ConnectionEvent::Connected { generation: old, token: 44 },
        });
        let replacement = f.actor.datacenters[&2].connections.get(ct, 0).unwrap();
        assert_ne!(old, replacement.generation);
        assert_eq!(replacement.state, TcpConnectionState::Connecting);
        assert_eq!(replacement.connection_token, 0);
    }

    #[test]
    fn ipv6_connect_and_retry_use_the_selected_address_family() {
        let v6 = tcp_address_flag::IPV6;
        for ct in [ConnectionType::Generic, ConnectionType::Download] {
            let mut dc = Datacenter::new(0, 2, "");
            let class = if ct.is_media() { tcp_address_flag::DOWNLOAD } else { 0 };
            dc.add_address_and_port("192.0.2.1", 444, class, "");
            let (fallback, addr) = ConnectionsManagerActor::select_endpoint(&mut dc, ct, v6, 0);
            assert_eq!(fallback, class);
            assert_eq!(addr.unwrap().address, "192.0.2.1");
            dc.add_address_and_port("2001:db8::1", 8443, class | v6, "");
            let (flags, addr) = ConnectionsManagerActor::select_endpoint(&mut dc, ct, v6, 0);
            assert_eq!(flags, class | v6);
            assert_eq!(addr.unwrap().address, "2001:db8::1");
            assert_eq!(dc.get_current_port(flags), 8443);
            dc.next_address_or_port(flags);
            assert_eq!(dc.get_current_port(flags), 443);
            assert_eq!(dc.get_current_port(class), 444);
        }
    }

    #[test]
    fn pending_reply_precedes_idle_recovery_and_completed_slot_stays_open() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        let mut writer = ready_dc(&mut f.actor, 2, ct);
        f.actor.network_available = true;
        let mut req = running_request(11, 0, 2);
        req.connection_type_raw = ct as u32;
        f.actor.running_requests.push(req);
        let (tx, mut rx) = mpsc::channel(1);
        f.actor.sock_tx = tx;
        f.actor.sock_tx.try_send(TaggedSocketEvent {
            dc_id: 2, conn_type: ct, conn_num: 0,
            event: ConnectionEvent::BytesReceived { generation: 0, amount: 4, network_type: NETWORK_TYPE_WIFI },
        }).unwrap();
        f.at_second(90);
        f.actor.on_periodic_tick();
        assert_eq!(f.actor.datacenters[&2].connections.get(ct, 0).unwrap().connection_token, 42);
        f.actor.handle_socket_event(rx.try_recv().unwrap());
        f.actor.handle_rpc_result(2, ct, 101, 0,
            &mut NativeByteBuffer::from_slice(&TlBool::TRUE_CONSTRUCTOR.to_le_bytes()));
        f.at_second(180);
        f.actor.on_periodic_tick();
        assert_eq!(f.completions().len(), 1);
        assert!(writer.try_recv().is_err());
        assert_eq!(f.actor.datacenters[&2].connections.get(ct, 0).unwrap().connection_token, 42);
    }

    #[test]
    fn startup_salt_request_is_not_redispatched_by_each_queue_drain() {
        let mut f = Fixture::new();
        let mut writer = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
        f.actor.network_available = true;
        f.actor.request_salts_for_datacenter(2, false, false);
        let first_id = outbound_rpc(writer.try_recv().unwrap()).0;
        f.actor.running_requests[0].start_time = 0;
        for _ in 0..3 {
            f.actor.process_request_queue(0, 0, None);
        }
        assert!(writer.try_recv().is_err());
        assert_eq!(f.actor.running_requests[0].message_id, first_id);
        f.at_second(10);
        f.actor.process_request_queue(0, 0, None);
        let next_id = outbound_rpc(writer.try_recv().unwrap()).0;
        assert_ne!(next_id, first_id);
        assert!(f.actor.running_requests[0].responds_to_message_id(first_id));
        assert!(writer.try_recv().is_err());
    }

    #[test]
    fn upload_queue_rejection_never_reports_a_write_or_repeats_accepted_work() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Upload;
        let _old = ready_dc(&mut f.actor, 2, ct);
        let mut writer = f.actor.datacenters.get_mut(&2).unwrap().connections.get_mut(ct, 0).unwrap()
            .test_outbound_queue(1);
        f.actor.current_user_id = 7;
        f.actor.network_available = true;
        for token in [11, 12] {
            f.handle.send_java_request(TlBool::TRUE_CONSTRUCTOR.to_le_bytes().to_vec(),
                0, 2, ct as u32, true, token, 0);
            f.actor.handle_cmd(f.commands.try_recv().unwrap());
        }
        for _ in 0..3 {
            f.actor.process_request_queue(0, 0, None);
        }
        assert!(!f.delegate.writes.lock().unwrap().contains(&12));
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()).0, f.actor.running_requests[0].message_id);
        f.actor.process_request_queue(0, 0, None);
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()).0, f.actor.running_requests[1].message_id);
        f.actor.process_request_queue(0, 0, None);
        assert!(writer.try_recv().is_err());
        assert_eq!(f.delegate.writes.lock().unwrap().iter().filter(|&&t| t == 12).count(), 1);
        assert!(f.actor.running_requests.iter().all(|req| req.retry_count == 0));
    }

    #[test]
    fn config_deadline_survives_drains_and_a_dispatch_in_the_first_second() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Generic;
        let mut primary = ready_dc(&mut f.actor, 2, ct);
        let mut secondary = ready_dc(&mut f.actor, 3, ct);
        f.actor.network_available = true;
        f.actor.updating_dc_settings = false;
        f.actor.update_dc_settings(0, false, false);
        let original = outbound_rpc(primary.try_recv().unwrap());
        // Zero is a valid monotonic timestamp for a dispatched startup RPC.
        f.actor.running_requests[0].start_time = 0;
        f.actor.updating_dc_start_time = 0;
        for secs in [10, 30, 59, 61, 62] {
            f.at_second(secs);
            f.actor.on_periodic_tick();
            if secs < 60 {
                assert!(secondary.try_recv().is_err());
            }
        }
        assert_eq!(outbound_rpc(secondary.try_recv().unwrap()), original);
        assert!(primary.try_recv().is_err() && secondary.try_recv().is_err());
        assert_eq!(f.actor.current_datacenter_id, 2);
        assert_eq!(f.actor.running_requests.len(), 1);
        assert_eq!(f.actor.running_requests[0].datacenter_id, 3);
    }

    #[test]
    fn rejected_ordered_rpc_keeps_its_predecessor_on_retry() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Generic;
        let _old = ready_dc(&mut f.actor, 2, ct);
        let mut writer = f.actor.datacenters.get_mut(&2).unwrap().connections.generic.as_mut().unwrap()
            .test_outbound_queue(1);
        f.actor.network_available = true;
        f.actor.current_user_id = 7;
        for token in [11, 12, 13] {
            f.admit(token, request_flag::INVOKE_AFTER, 2);
            f.actor.process_request_queue(0, 0, None);
            if token == 12 {
                // Leave room for the next retry, but keep the first RPC outstanding.
                let first = outbound_rpc(writer.try_recv().unwrap());
                assert_eq!(first.0, f.actor.running_requests[0].message_id);
                assert_eq!(f.actor.running_requests[1].connection_token, 0);
                f.actor.process_request_queue(0, 0, None);
            }
        }
        for idx in 1..=2 {
            let (id, body) = outbound_rpc(writer.try_recv().unwrap());
            assert_eq!(id, f.actor.running_requests[idx].message_id);
            let mut expected = 0xcb9f_372d_u32.to_le_bytes().to_vec(); // invokeAfterMsg
            expected.extend_from_slice(&f.actor.running_requests[idx - 1].message_id.to_le_bytes());
            expected.extend_from_slice(&TlBool::TRUE_CONSTRUCTOR.to_le_bytes());
            assert_eq!(body, expected);
            f.actor.process_request_queue(0, 0, None);
        }
        assert!(writer.try_recv().is_err());
        assert!(f.actor.running_requests.iter().all(|r| r.retry_count == 0));
        f.actor.cancel_request_internal(12, 0, false, true);
        let id = f.actor.running_requests[1].message_id;
        f.actor.handle_rpc_result(2, ct, id, 0,
            &mut NativeByteBuffer::from_slice(&TlBool::TRUE_CONSTRUCTOR.to_le_bytes()));
        assert_eq!(f.completions().iter().map(|c| c.token).collect::<Vec<_>>(), [13]);
        assert!(writer.try_recv().is_err());
    }

    #[test]
    fn queued_download_sends_one_init_layer_after_repeated_drains() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        let mut writer = ready_dc(&mut f.actor, 3, ct);
        f.actor.datacenters.get_mut(&3).unwrap().last_init_version = 0;
        f.actor.current_user_id = 7;
        let body = 0xbe53_35be_u32.to_le_bytes(); // upload.getFile constructor
        f.handle.send_java_request(body.to_vec(), 0, 3, ct as u32, true, 11, 0);
        f.actor.handle_cmd(f.commands.try_recv().unwrap());
        let queued_size = f.actor.requests_queue[0].payload.get_object_size().unwrap();
        for _ in 0..100 {
            f.actor.process_request_queue(0, 0, None);
            assert_eq!(f.actor.requests_queue[0].payload.get_object_size().unwrap(), queued_size);
        }
        assert!(writer.try_recv().is_err());
        f.actor.network_available = true;
        f.actor.process_request_queue(0, 0, None);
        let (_, wire) = outbound_rpc(writer.try_recv().unwrap());
        assert_eq!(&wire[..4], &0xda9b_0d0d_u32.to_le_bytes()); // invokeWithLayer
        assert_eq!(&wire[8..12], &0xc1cd_5ea9_u32.to_le_bytes()); // initConnection
        assert_eq!(wire.chunks_exact(4).filter(|word| *word == 0xda9b_0d0d_u32.to_le_bytes()).count(), 1);
        assert!(wire.ends_with(&body));
        assert!(writer.try_recv().is_err());
    }

    #[test]
    fn download_waits_for_unknown_dc_before_choosing_init_layer() {
        let mut f = Fixture::new();
        let ct = ConnectionType::Download;
        f.actor.current_user_id = 7;
        let body = 0xbe53_35be_u32.to_le_bytes();
        f.handle.send_java_request(body.to_vec(), 0, 3, ct as u32, true, 11, 0);
        f.actor.handle_cmd(f.commands.try_recv().unwrap());
        assert_eq!(f.actor.requests_queue.len(), 1);

        // The newly resolved DC already has the current init version.
        let mut writer = ready_dc(&mut f.actor, 3, ct);
        f.actor.network_available = true;
        f.actor.process_request_queue(0, 0, None);
        assert_eq!(outbound_rpc(writer.try_recv().unwrap()).1, body.to_vec());
        assert!(writer.try_recv().is_err());
    }

    #[test]
    fn secondary_dc_401_retries_before_delivering_one_final_callback() {
        for (ct, final_error) in [
            (ConnectionType::Generic, false), (ConnectionType::Download, false),
            (ConnectionType::Generic, true), (ConnectionType::Download, true),
        ] {
            let mut f = Fixture::new();
            let mut primary_writes = ready_dc(&mut f.actor, 2, ConnectionType::Generic);
            let mut secondary_writes = ready_dc(&mut f.actor, 3, ct);
            f.actor.current_user_id = 7;
            let mut request = running_request(11, 0, 3);
            request.connection_type_raw = ct as u32;
            request.retry_count = 4;
            f.actor.running_requests.push(request);
            f.bind(11);
            f.actor.handle_rpc_result(3, ct, 101, 0, &mut rpc_error("AUTH_KEY_UNREGISTERED"));
            assert!(f.completions().is_empty(), "authorization recovery is not terminal");
            let request = f.actor.running_requests.iter().find(|r| r.request_token == 11).unwrap();
            assert!(!request.completed_sent);
            assert_eq!(request.connection_token, 0);
            assert_eq!(request.retry_count, 0);
            assert!(!f.actor.datacenters[&3].authorized);
            assert_eq!(f.actor.current_user_id, 7);
            assert_eq!(f.actor.guids_by_requests[&11], 99);
            // The connected primary writer dispatches the immediate export in
            // the same drain. It need not remain in requests_queue.
            assert_eq!(f.actor.requests_queue.iter().chain(&f.actor.running_requests).filter(|r| {
                r.internal_kind == Some(InternalRequestKind::AuthExportAuthorization(3))
            }).count(), 1, "authorization recovery must be scheduled");
            assert!(f.actor.datacenters[&3].exporting_authorization);
            let export = f.actor.running_requests.iter().find(|r| {
                r.internal_kind == Some(InternalRequestKind::AuthExportAuthorization(3))
            }).unwrap();
            assert_eq!(f.actor.resolve_dc_id(export.datacenter_id), 2);
            assert_eq!(outbound_rpc(primary_writes.try_recv().unwrap()),
                (export.message_id, vec![0xcd, 0xff, 0xbf, 0xe5, 3, 0, 0, 0]));
            f.actor.process_request_queue(0, 0, None);
            assert!(primary_writes.try_recv().is_err(), "a pending export must not be duplicated");
            assert!(secondary_writes.try_recv().is_err());
            assert!(f.completions().is_empty());
            assert!(f.actor.datacenters[&2].authorized);
            assert_eq!(f.actor.datacenters[&2].auth_key_temp.as_deref(), Some([0x5a; 256].as_slice()));
            assert_eq!(f.handle.request_generation.load(Ordering::Acquire), 0);

            // Model completed DC authorization; dispatch still uses an in-memory writer.
            f.actor.datacenters.get_mut(&3).unwrap().authorized = true;
            f.actor.network_available = true;
            f.actor.process_request_queue(0, 0, None);
            let request = f.actor.running_requests.iter().find(|r| r.request_token == 11).unwrap();
            let message_id = request.message_id;
            assert_ne!(message_id, 0);
            assert_eq!(request.connection_token, 42);
            assert!(secondary_writes.try_recv().is_ok());
            assert!(f.completions().is_empty());
            let bytes = TlBool::TRUE_CONSTRUCTOR.to_le_bytes();
            for _ in 0..2 {
                let mut result = if final_error {
                    rpc_error("SESSION_PASSWORD_NEEDED")
                } else {
                    NativeByteBuffer::from_slice(&bytes)
                };
                f.actor.handle_rpc_result(3, ct, message_id, 0, &mut result);
            }
            assert_eq!(f.completions(), [Completion {
                token: 11, code: if final_error { 401 } else { 0 }, dc: 3,
                response: if final_error { None } else { Some(bytes.to_vec()) },
            }]);
            assert!(f.actor.running_requests.iter().all(|r| r.request_token != 11));
            assert!(!f.actor.guids_by_requests.contains_key(&11));
            assert!(f.delegate.clears.lock().unwrap().is_empty());
            assert_eq!(f.delegate.logouts.load(Ordering::Relaxed), 0);
        }
    }

    #[test]
    fn terminal_401_password_primary_and_moving_dc_keep_existing_logout_policy() {
        for (dc, moving, flags, text, logout) in [
            (2, DEFAULT_DATACENTER_ID, 0, "AUTH_KEY_UNREGISTERED", true),
            (3, 3, 0, "AUTH_KEY_UNREGISTERED", true),
            (3, DEFAULT_DATACENTER_ID, 0, "SESSION_PASSWORD_NEEDED", false),
            (2, DEFAULT_DATACENTER_ID, request_flag::ENABLE_UNAUTHORIZED, "AUTH_KEY_UNREGISTERED", false),
        ] {
            let mut f = Fixture::new();
            f.actor.current_user_id = 7;
            f.actor.moving_to_datacenter_id = moving;
            f.actor.running_requests.push(running_request(11, flags, dc));
            for _ in 0..2 {
                f.actor.handle_rpc_result(dc, ConnectionType::Generic, 101, 0, &mut rpc_error(text));
            }
            assert_eq!(f.completions(), [Completion { token: 11, code: 401, dc: dc as i32, response: None }]);
            assert!(f.actor.running_requests.is_empty());
            assert_eq!(f.delegate.logouts.load(Ordering::Relaxed), i32::from(logout));
            assert_eq!(f.actor.current_user_id, if logout { 0 } else { 7 });
        }
    }
}

#[cfg(test)]
mod acknowledgement_tests {
    use super::*;
    use super::super::connection::{make_packet_buffer, OutboundPacket};
    use super::super::datacenter::generate_message_key;

    fn actor_with_acks() -> ConnectionsManagerActor {
        let (socket_tx, _) = mpsc::channel(16);
        let mut actor = ConnectionsManagerActor::new(0,
            Arc::new(AtomicManagerSnapshot::default()), socket_tx, Arc::new(AtomicU64::new(0)),
            Arc::new(Mutex::new(CommandAdmission::default())));
        let mut dc = Datacenter::new(0, 2, "");
        dc.auth_key_temp = Some(vec![0x5a; 256]);
        dc.auth_key_temp_id = 123;
        let conn = dc.connections.get_or_create(2, ConnectionType::Generic, 0).unwrap();
        conn.session.add_message_to_confirm(101);
        conn.session.add_message_to_confirm(103);
        actor.datacenters.insert(2, dc);
        actor
    }

    fn has_acks(actor: &ConnectionsManagerActor) -> bool {
        actor.datacenters[&2].connections.generic.as_ref().unwrap()
            .session.has_messages_to_confirm()
    }

    fn assert_ack_packet(mut packet: OutboundPacket) {
        let len = packet.data.limit();
        let msg_key: [u8; 16] = packet.data.as_bytes()[8..24].try_into().unwrap();
        let (key, mut iv) = generate_message_key(&[0x5a; 256], &msg_key, false, 2);
        assert!(crate::jni_utilities::aes_ige_in_place(
            &mut packet.data.as_full_bytes_mut()[24..len], &key, &mut iv, false));
        packet.data.set_position(52);
        let bytes = packet.data.read_uint32().unwrap() as usize;
        let ParsedMtprotoObject::MsgsAck(ack) =
            deserialize_server_message(&mut packet.data, bytes, 0).unwrap()
        else { panic!("expected confirmation packet") };
        assert_eq!(ack.msg_ids, [101, 103]);
    }

    fn actor_with_requests() -> (ConnectionsManagerActor, mpsc::Receiver<OutboundPacket>) {
        let mut actor = actor_with_acks();
        actor.current_datacenter_id = 2;
        let dc = actor.datacenters.get_mut(&2).unwrap();
        dc.last_init_version = actor.current_version;
        let conn = dc.connections.generic.as_mut().unwrap();
        conn.state = TcpConnectionState::Connected;
        conn.connection_token = 42;
        conn.session.take_messages_to_confirm();
        let rx = conn.test_outbound_queue(1);
        for token in [77, 78] {
            actor.requests_queue.push(Request::new(0, token,
                ConnectionType::Generic as u32, request_flag::NEED_QUICK_ACK,
                2, 0, RpcPayload::ApiRaw(vec![0x44; 4096]), RequestCallback::None));
        }
        (actor, rx)
    }

    fn packet_message_id(mut packet: OutboundPacket) -> i64 {
        let len = packet.data.limit();
        let msg_key: [u8; 16] = packet.data.as_bytes()[8..24].try_into().unwrap();
        let (key, mut iv) = generate_message_key(&[0x5a; 256], &msg_key, false, 2);
        assert!(crate::jni_utilities::aes_ige_in_place(
            &mut packet.data.as_full_bytes_mut()[24..len], &key, &mut iv, false));
        packet.data.set_position(40);
        packet.data.read_int64().unwrap()
    }

    #[test]
    fn saturated_rpc_batches_retry_without_reconnecting_or_repeating_accepted_packets() {
        let (mut actor, mut rx) = actor_with_requests();
        let conn = actor.datacenters.get_mut(&2).unwrap().connections.generic.as_mut().unwrap();
        assert!(conn.send_packet(make_packet_buffer(b"FULL"), false, false));

        actor.process_request_queue(0, 0, None);
        assert_eq!(actor.running_requests.len(), 2);
        assert!(actor.running_requests.iter().all(|r| r.connection_token == 0));
        assert!(actor.running_requests.iter().all(|r| r.pending_quick_ack.is_none()));
        let message_ids: Vec<_> = actor.running_requests.iter().map(|r| r.message_id).collect();
        assert_eq!(rx.try_recv().unwrap().data.as_bytes(), b"FULL");

        // The same live connection now has room for one frame. The second
        // frame and any frames after it must remain eligible for a retry.
        actor.process_request_queue(0, 0, None);
        assert_eq!(actor.running_requests[0].connection_token, 42);
        assert_eq!(actor.running_requests[1].connection_token, 0);
        assert_eq!(packet_message_id(rx.try_recv().unwrap()), message_ids[0]);

        actor.process_request_queue(0, 0, None);
        assert!(actor.running_requests.iter().all(|r| r.connection_token == 42));
        assert_eq!(packet_message_id(rx.try_recv().unwrap()), message_ids[1]);
        actor.process_request_queue(0, 0, None);
        assert!(rx.try_recv().is_err(), "accepted RPCs must not be sent twice");
        assert!(actor.running_requests.iter().all(|r| r.retry_count == 0));
        assert_eq!(actor.datacenters[&2].connections.generic.as_ref().unwrap().generation, 0);
    }

    #[test]
    fn missing_auth_key_unbinds_every_unsent_request_in_a_batch() {
        let (mut actor, mut rx) = actor_with_requests();
        // Model the key disappearing after requests have been staged, before
        // encryption. This must restore both the current and remaining chunks.
        actor.running_requests = std::mem::take(&mut actor.requests_queue);
        actor.datacenters.get_mut(&2).unwrap().auth_key_temp = None;
        let mut messages = Vec::new();
        for request in &mut actor.running_requests {
            request.connection_token = 42;
            messages.push((request.message_id, request.message_seq_no, request.request_token,
                false, false, false, request.payload.serialize_with_invoke_after(None).unwrap()));
        }
        actor.send_batch_to_connection(2, ConnectionType::Generic, 0, messages, false, true);
        assert!(actor.running_requests.iter().all(|r| r.connection_token == 0));
        assert!(rx.try_recv().is_err());
    }

    #[test]
    fn unencrypted_handshake_cannot_consume_transport_padding() {
        use super::super::handshake::HandshakeStateMachine;
        use super::super::transport::ProtocolType;

        let mut actor = actor_with_acks();
        let dc = actor.datacenters.get_mut(&2).unwrap();
        let mut handshake = HandshakeStateMachine::new(2, HandshakeType::Temp, false, false);
        handshake.begin(100).unwrap();
        let nonce = handshake.auth_nonce;
        dc.handshakes.push(handshake);
        dc.connections.generic.as_mut().unwrap().protocol_type = ProtocolType::Dd;

        let mut response = NativeByteBuffer::new(56);
        response.write_uint32(TlResPq::CONSTRUCTOR).unwrap();
        response.write_bytes(&nonce).unwrap();
        response.write_bytes(&[0x33; 16]).unwrap();
        response.write_byte_array(&[1; 8]).unwrap();
        super::super::api_scheme::write_vector_header(&mut response, 0).unwrap();
        response.flip();
        let len = response.limit();
        for declared_len in [4, 36] {
            let mut packet = BuffersStorage::global().get_free_buffer(20 + len);
            packet.write_int64(0).unwrap();
            packet.write_int64(101).unwrap();
            packet.write_int32(declared_len).unwrap();
            packet.write_bytes(response.as_bytes()).unwrap();
            packet.flip();
            actor.on_connection_data_received(2, ConnectionType::Generic, 0, packet);
            assert_eq!(actor.datacenters[&2].handshakes[0].stage, HandshakeStage::SentReqPq,
                "TL_resPQ must remain incomplete when its fields exist only in transport padding");
        }
    }

    #[test]
    fn saturated_outbound_queue_preserves_acks_until_the_retry_is_accepted() {
        let mut actor = actor_with_acks();
        let conn = actor.datacenters.get_mut(&2).unwrap().connections.generic.as_mut().unwrap();
        let mut rx = conn.test_outbound_queue(1);
        assert!(conn.send_packet(make_packet_buffer(b"FULL"), false, false));

        actor.running_requests.push(Request::new(0, 77, ConnectionType::Generic as u32,
            request_flag::NEED_QUICK_ACK, 2, 0, RpcPayload::ApiRaw(vec![0x44; 32]), RequestCallback::None));
        let body = make_packet_buffer(&[0x44; 32]);
        let mid = actor.generate_message_id();
        actor.send_batch_to_connection(2, ConnectionType::Generic, 0,
            vec![(mid, 1, 77, false, true, false, body)], true, true);
        assert!(has_acks(&actor));
        assert!(actor.running_requests.iter().all(|r| r.pending_quick_ack.is_none()));

        assert_eq!(rx.try_recv().unwrap().data.as_bytes(), b"FULL");
        actor.send_ack_only_if_needed(2, ConnectionType::Generic, 0);
        assert!(!has_acks(&actor));
        assert_ack_packet(rx.try_recv().unwrap());
    }

    #[test]
    fn closed_outbound_queue_preserves_acks_for_a_new_writer() {
        let mut actor = actor_with_acks();
        let rx = actor.datacenters.get_mut(&2).unwrap().connections.generic.as_mut().unwrap()
            .test_outbound_queue(1);
        drop(rx);
        actor.send_ack_only_if_needed(2, ConnectionType::Generic, 0);
        assert!(has_acks(&actor));

        let mut rx = actor.datacenters.get_mut(&2).unwrap().connections.generic.as_mut().unwrap()
            .test_outbound_queue(1);
        actor.send_ack_only_if_needed(2, ConnectionType::Generic, 0);
        assert!(!has_acks(&actor));
        assert_ack_packet(rx.try_recv().unwrap());
    }

    #[test]
    fn a_missing_auth_key_does_not_drop_pending_acks() {
        let mut actor = actor_with_acks();
        let dc = actor.datacenters.get_mut(&2).unwrap();
        dc.auth_key_temp = None;
        let mut rx = dc.connections.generic.as_mut().unwrap().test_outbound_queue(1);
        actor.send_ack_only_if_needed(2, ConnectionType::Generic, 0);
        assert!(has_acks(&actor));
        assert!(rx.try_recv().is_err());

        actor.datacenters.get_mut(&2).unwrap().auth_key_temp = Some(vec![0x5a; 256]);
        actor.send_ack_only_if_needed(2, ConnectionType::Generic, 0);
        assert!(!has_acks(&actor));
        assert_ack_packet(rx.try_recv().unwrap());
    }

    #[test]
    fn unbound_temp_key_only_dispatches_bind_before_other_requests() {
        use super::super::mtproto_scheme::TlAuthBindTempAuthKey;
        let mut actor = actor_with_acks();
        let dc = actor.datacenters.get_mut(&2).unwrap();
        dc.auth_key_perm = Some(vec![1; 256]);
        dc.auth_key_perm_id = 0x1111;
        dc.auth_key_temp = None;
        dc.auth_key_temp_id = 0;
        let mut hs = HandshakeStateMachine::new(2, HandshakeType::Temp, false, false);
        hs.stage = HandshakeStage::BindingTempKey;
        hs.temp_pending_key = Some([2u8; 256]);
        hs.temp_pending_key_id = 0x2222;
        dc.handshakes.push(hs);
        let conn = dc.connections.get_mut(ConnectionType::Generic, 0).unwrap();
        conn.state = TcpConnectionState::Connected;
        conn.connection_token = 42;
        conn.session.recreate_session();

        let cfg_tok = actor.alloc_internal_token();
        actor.requests_queue.push(Request::new(
            0,
            cfg_tok,
            ConnectionType::Generic as u32,
            request_flag::WITHOUT_LOGIN | request_flag::ENABLE_UNAUTHORIZED | request_flag::USE_UNBOUND_KEY,
            2,
            0,
            RpcPayload::HelpGetConfig,
            RequestCallback::None,
        ));
        let bind_tok = actor.alloc_internal_token();
        actor.requests_queue.push(Request::new(
            0,
            bind_tok,
            ConnectionType::Generic as u32,
            request_flag::WITHOUT_LOGIN | request_flag::ENABLE_UNAUTHORIZED | request_flag::USE_UNBOUND_KEY,
            2,
            0,
            RpcPayload::AuthBindTempAuthKey(TlAuthBindTempAuthKey {
                perm_auth_key_id: 0x1111,
                nonce: 1,
                expires_at: 999999,
                encrypted_message: vec![0; 16],
            }),
            RequestCallback::None,
        ));

        actor.process_request_queue(0, 0, None);
        assert_eq!(actor.running_requests.len(), 1, "only AuthBindTempAuthKey may dispatch on unbound key");
        assert_eq!(actor.running_requests[0].internal_kind, Some(InternalRequestKind::AuthBindTempAuthKey));
        assert_eq!(actor.running_requests[0].message_seq_no, 1, "AuthBindTempAuthKey must be seq_no=1");
        assert_eq!(actor.requests_queue.len(), 1, "HelpGetConfig must stay queued until bind succeeds");
        assert_eq!(actor.requests_queue[0].internal_kind, Some(InternalRequestKind::HelpGetConfig));
    }

    #[test]
    fn cleanup_and_session_reset_drop_stale_bind_temp_auth_key_requests() {
        use super::super::mtproto_scheme::TlAuthBindTempAuthKey;

        let make_bind = |tok: i32, dc_id: u32, ct: ConnectionType| {
            Request::new(
                0,
                tok,
                ct as u32,
                request_flag::WITHOUT_LOGIN
                    | request_flag::ENABLE_UNAUTHORIZED
                    | request_flag::USE_UNBOUND_KEY,
                dc_id,
                0,
                RpcPayload::AuthBindTempAuthKey(TlAuthBindTempAuthKey {
                    perm_auth_key_id: 1,
                    nonce: 2,
                    expires_at: 3,
                    encrypted_message: vec![0xaa; 104],
                }),
                RequestCallback::None,
            )
        };

        // Case 1: clean_up(true, -1) MUST drop AuthBindTempAuthKey even though it has WITHOUT_LOGIN.
        let mut actor = actor_with_acks();
        actor.requests_queue.push(make_bind(1, 2, ConnectionType::Generic));
        actor.running_requests.push(make_bind(2, 2, ConnectionType::GenericMedia));
        actor.clean_up(true, -1);
        assert!(actor.requests_queue.is_empty(), "queued bind must be dropped on reset_keys cleanup");
        assert!(actor.running_requests.is_empty(), "running bind must be dropped on reset_keys cleanup");

        // Case 2: clean_up(false, -1) MUST drop AuthBindTempAuthKey even if no BindingTempKey remains.
        let mut actor = actor_with_acks();
        actor.requests_queue.push(make_bind(3, 2, ConnectionType::Generic));
        actor.running_requests.push(make_bind(4, 2, ConnectionType::GenericMedia));
        actor.clean_up(false, -1);
        assert!(actor.requests_queue.is_empty(), "queued bind must be dropped on session reset cleanup");
        assert!(actor.running_requests.is_empty(), "running bind must be dropped on session reset cleanup");

        // Case 3: clear_requests_for_datacenter drops stale binds instead of resending them.
        let mut actor = actor_with_acks();
        actor.requests_queue.push(make_bind(5, 2, ConnectionType::Generic));
        actor.running_requests.push(make_bind(6, 2, ConnectionType::GenericMedia));
        actor.clear_requests_for_datacenter(2, HandshakeType::All);
        assert!(actor.requests_queue.is_empty(), "queued bind must be dropped on clear_requests_for_datacenter");
        assert!(actor.running_requests.is_empty(), "running bind must be dropped on clear_requests_for_datacenter");
    }

    #[test]
    fn bind_temp_auth_key_success_does_not_panic_after_clearing_running_request() {
        use super::super::mtproto_scheme::TlAuthBindTempAuthKey;
        let mut actor = actor_with_acks();
        actor.current_datacenter_id = 2;
        let dc = actor.datacenters.get_mut(&2).unwrap();
        dc.auth_key_perm = Some(vec![1; 256]);
        dc.auth_key_perm_id = 0x1111;
        let mut hs = HandshakeStateMachine::new(2, HandshakeType::MediaTemp, false, false);
        hs.stage = HandshakeStage::BindingTempKey;
        hs.pending_bind_msg_id = 0x4444;
        hs.temp_pending_key = Some([3u8; 256]);
        hs.temp_pending_key_id = 0x3333;
        dc.handshakes.push(hs);

        let mut bind_req = Request::new(
            0,
            actor.alloc_internal_token(),
            ConnectionType::GenericMedia as u32,
            request_flag::WITHOUT_LOGIN | request_flag::ENABLE_UNAUTHORIZED | request_flag::USE_UNBOUND_KEY,
            2,
            0,
            RpcPayload::AuthBindTempAuthKey(TlAuthBindTempAuthKey {
                perm_auth_key_id: 0x1111,
                nonce: 1,
                expires_at: 999999,
                encrypted_message: vec![0; 16],
            }),
            RequestCallback::None,
        );
        bind_req.message_id = 0x4444;
        actor.running_requests.push(bind_req);

        let mut payload = NativeByteBuffer::from_slice(&TlBool::TRUE_CONSTRUCTOR.to_le_bytes());
        actor.handle_rpc_result(2, ConnectionType::GenericMedia, 0x4444, 0, &mut payload);
        assert!(actor.running_requests.is_empty(), "completed bind request must be removed without panicking");
        assert_eq!(actor.datacenters.get(&2).unwrap().auth_key_media_temp_id, 0x3333);
    }
}
