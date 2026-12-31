mod audio_stage;
mod bitmap_blur;
mod cold_start;
pub mod controller;
mod dialog_rules_stage;
mod dsp;
mod error;
mod file_loader;
mod file_queue_stage;
mod file_ranges_stage;
mod formats_stage;
mod image_fx;
pub mod ios_lang;
pub mod ios_theme;
mod jni_buffers;
mod jni_image;
mod jni_intro;
mod jni_ocr;
pub mod jni_sqlite;
pub mod jni_storage;
mod jni_utilities;
mod layout_charts_stage;
mod media;
mod media_algorithms_stage;
mod mtproto;
mod ndk_media;
pub mod net_core;
mod net_engine;
mod pet_engine;
mod pet_sprites;
mod jni_pet;
mod presence_sync;
mod profile_presence;
mod plugin_vm;
mod runtime;
mod storage;
mod text_engine;
mod text_unicode_stage;
pub mod tgnet;
mod theme_engine;
mod tl;
pub mod tl_codec;
mod ui_math;
mod updates;
mod vault;
mod vortex;
mod jni_vortex;

use crate::cold_start::{
    get_prewarmed_dialogs, last_cold_start_warmup_ms, prewarm_account_sync,
    trigger_cold_start_prewarm, RustWarmSnapshot,
};
use crate::dsp::{
    analyze_pcm_beat, encode_telegram_waveform, enhance_voice_pcm, mix_stereo_pcm16_to_mono,
    PcmBeatResult, StereoMixResult,
};
use crate::error::{RustGramError, RustResult};
use crate::file_loader::{ChunkPlanItem, FileChunkPolicy, FileTransferProgress, ParallelFileLoader};
use crate::image_fx::{
    directional_motion_blur_rgba, downscale_rgba_bilinear, extract_palette_accent, stack_blur_rgba,
    RustImagePalette,
};
use crate::media::{decode_stripped_thumb_jpeg, decompress_tgs_batch, decompress_tgs_bytes, decompress_tgs_file};
use crate::mtproto::{DcEndpoint, MtprotoCrypto, MtprotoEngine};
use crate::net_engine::{
    download_file_verified, probe_dc_latencies, sanitize_and_inspect_url, RustDcLatency,
    RustDownloadResult, RustUrlAudit,
};
use crate::plugin_vm::{
    get_plugin_settings, init_plugin_engine, install_script_plugin, list_plugins, remove_plugin,
    run_send_message_hooks, set_plugin_enabled, set_plugin_setting, RustPluginHookOutcome,
    RustPluginInfo, RustPluginSettingItem,
};
use crate::runtime::{
    clear_event_callback, register_event_callback, set_ui_scrolling_state, RustCoreEventCallback,
    TaskPriority,
};
use crate::storage::{AccountStorage, CachedDialog, CachedEntity, CachedMessage, FtsSearchHit, StorageStats};
use crate::text_engine::{crc32_bytes, normalize_search_query, scan_text_entities, RustTextEntity};
use crate::theme_engine::{
    all_theme_presets, compile_style_sheet, find_theme_preset, RustThemePreset, RustThemeStyleSheet,
};
use crate::tl::{
    build_get_difference, build_ping_delay_disconnect, lookup_constructor,
    lookup_constructor_by_name, TELEGRAM_LAYER,
};
use crate::updates::{GapResolutionResult, SyncStateSnapshot, UpdateEnvelope, UpdateGapResolver};
use crate::vault::{
    get_deleted_messages, get_message_edits, get_vault_stats, is_message_deleted, open_vault,
    record_deleted_message, record_message_edit, RustDeletedMessage, RustMessageEdit,
    RustVaultStats,
};
use dashmap::DashMap;
use std::sync::{Arc, OnceLock};

uniffi::setup_scaffolding!();

static LOG_INIT: OnceLock<()> = OnceLock::new();
static STORAGES: OnceLock<DashMap<i32, Arc<AccountStorage>>> = OnceLock::new();
static STORAGE_LIFECYCLE: OnceLock<DashMap<i32, Arc<std::sync::Mutex<()>>>> = OnceLock::new();
static MTPROTO_ENGINES: OnceLock<DashMap<i32, Arc<MtprotoEngine>>> = OnceLock::new();
static UPDATE_RESOLVERS: OnceLock<DashMap<i32, Arc<UpdateGapResolver>>> = OnceLock::new();
static FILE_LOADERS: OnceLock<DashMap<i32, Arc<ParallelFileLoader>>> = OnceLock::new();

fn storages() -> &'static DashMap<i32, Arc<AccountStorage>> {
    STORAGES.get_or_init(DashMap::new)
}

fn storage_lifecycle(account: i32) -> Arc<std::sync::Mutex<()>> {
    Arc::clone(
        STORAGE_LIFECYCLE
            .get_or_init(DashMap::new)
            .entry(account)
            .or_default()
            .value(),
    )
}

fn retire_storage(account: i32) -> RustResult<()> {
    if let Some((_, storage)) = storages().remove(&account) {
        storage.retire()?;
    }
    Ok(())
}

fn mtproto_engines() -> &'static DashMap<i32, Arc<MtprotoEngine>> {
    MTPROTO_ENGINES.get_or_init(DashMap::new)
}

fn update_resolvers() -> &'static DashMap<i32, Arc<UpdateGapResolver>> {
    UPDATE_RESOLVERS.get_or_init(DashMap::new)
}

fn file_loaders() -> &'static DashMap<i32, Arc<ParallelFileLoader>> {
    FILE_LOADERS.get_or_init(DashMap::new)
}

pub(crate) fn get_storage(account: i32) -> RustResult<Arc<AccountStorage>> {
    storages()
        .get(&account)
        .map(|s| Arc::clone(&s))
        .ok_or_else(|| RustGramError::Storage {
            reason: format!("Account {} storage not opened", account),
        })
}

fn get_mtproto(account: i32) -> Arc<MtprotoEngine> {
    mtproto_engines()
        .entry(account)
        .or_insert_with(|| Arc::new(MtprotoEngine::new(account)))
        .clone()
}

pub(crate) fn get_resolver(account: i32) -> Arc<UpdateGapResolver> {
    update_resolvers()
        .entry(account)
        .or_insert_with(|| Arc::new(UpdateGapResolver::new(account, 0, 0, 0, 0)))
        .clone()
}

fn get_file_loader(account: i32) -> Arc<ParallelFileLoader> {
    file_loaders()
        .entry(account)
        .or_insert_with(|| Arc::new(ParallelFileLoader::new(account)))
        .clone()
}

#[uniffi::export]
pub fn init_rust_core() -> RustResult<i32> {
    LOG_INIT.get_or_init(|| {
        #[cfg(target_os = "android")]
        android_logger::init_once(
            android_logger::Config::default()
                .with_max_level(log::LevelFilter::Info)
                .with_tag("RustGramCore"),
        );
        let prev_hook = std::panic::take_hook();
        std::panic::set_hook(Box::new(move |info| {
            let thread = std::thread::current();
            let tname = thread.name().unwrap_or("<unnamed>");
            log::error!("[rust_panic] thread={tname} {info}");
            prev_hook(info);
        }));
    });
    let _ = crate::runtime::tokio_runtime()?;
    let _ = crate::runtime::rayon_pool()?;
    Ok(TELEGRAM_LAYER)
}

#[uniffi::export]
pub fn get_telegram_layer() -> i32 {
    TELEGRAM_LAYER
}

#[uniffi::export]
pub fn tl_constructor_name(constructor_id: u32) -> Option<String> {
    lookup_constructor(constructor_id).map(|m| m.name.to_string())
}

#[uniffi::export]
pub fn tl_constructor_id(name: String) -> Option<u32> {
    lookup_constructor_by_name(&name)
}

#[uniffi::export]
pub fn register_rust_event_callback(callback: Box<dyn RustCoreEventCallback>) -> RustResult<()> {
    register_event_callback(callback)
}

#[uniffi::export]
pub fn unregister_rust_event_callback() {
    clear_event_callback();
}

#[uniffi::export]
pub fn set_ui_scrolling(is_scrolling: bool) {
    set_ui_scrolling_state(is_scrolling);
}

#[uniffi::export]
pub fn open_account_storage(account: i32, db_path: String) -> RustResult<()> {
    let lifecycle = storage_lifecycle(account);
    let _guard = lifecycle.lock().map_err(|_| RustGramError::Storage {
        reason: "Storage lifecycle lock poisoned".into(),
    })?;
    vault::close_vault(account)?;
    retire_storage(account)?;
    // Legacy callers cannot assign retained cache content to an authenticated
    // owner. Keep the export, revoke this slot, and leave its file untouched.
    let _ = db_path;
    Err(RustGramError::Storage {
        reason: "Authenticated storage identity required".into(),
    })
}

#[uniffi::export]
pub fn close_account_storage(account: i32) {
    if let Err(error) = close_account_storage_checked(account) {
        log::warn!("Auxiliary storage close failed: {}", error);
    }
}

#[uniffi::export]
pub fn open_account_storage_for_identity(
    account: i32,
    db_path: String,
    identity: i64,
) -> RustResult<u64> {
    let lifecycle = storage_lifecycle(account);
    let _guard = lifecycle.lock().map_err(|_| RustGramError::Storage {
        reason: "Storage lifecycle lock poisoned".into(),
    })?;
    vault::close_vault(account)?;
    retire_storage(account)?;
    let storage = Arc::new(AccountStorage::open_for_identity(account, &db_path, identity)?);
    let base = std::path::Path::new(&db_path);
    let stem = base.file_stem().ok_or_else(|| RustGramError::Storage {
        reason: "Invalid storage path".into(),
    })?;
    let mut vault_name = stem.to_os_string();
    vault_name.push("_vault.db");
    let vault_path = base.with_file_name(vault_name);
    let generation = vault::open_vault_for_identity(account, &vault_path.to_string_lossy(), identity)?;
    storages().insert(account, storage);
    Ok(generation)
}

#[uniffi::export]
pub fn close_account_storage_checked(account: i32) -> RustResult<()> {
    let lifecycle = storage_lifecycle(account);
    let _guard = lifecycle.lock().map_err(|_| RustGramError::Storage {
        reason: "Storage lifecycle lock poisoned".into(),
    })?;
    let vault_result = vault::close_vault(account);
    let storage_result = retire_storage(account);
    vault_result?;
    storage_result
}

#[uniffi::export]
pub fn flush_account_storage(account: i32) -> RustResult<()> {
    get_storage(account)?.flush()
}

#[cfg(test)]
mod storage_lifecycle_tests {
    use super::*;
    use std::sync::atomic::{AtomicI32, Ordering};
    use std::time::{SystemTime, UNIX_EPOCH};

    static NEXT_ACCOUNT: AtomicI32 = AtomicI32::new(33000);

    pub(super) struct Fixture {
        pub(super) account: i32,
        pub(super) dir: std::path::PathBuf,
        path: String,
    }

    impl Fixture {
        pub(super) fn new() -> Self {
            let account = NEXT_ACCOUNT.fetch_add(1, Ordering::Relaxed);
            let dir = std::env::temp_dir().join(format!(
                "rustgram-storage-exports-{}-{}-{}",
                std::process::id(),
                account,
                SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()
            ));
            std::fs::create_dir_all(&dir).unwrap();
            Self {
                account,
                path: dir.join("rust_cache.db").to_string_lossy().into(),
                dir,
            }
        }

        pub(super) fn open(&self, identity: i64) -> u64 {
            open_account_storage_for_identity(self.account, self.path.clone(), identity).unwrap()
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = close_account_storage_checked(self.account);
            std::fs::remove_dir_all(&self.dir).unwrap();
        }
    }

    fn dialog(id: i64) -> CachedDialog {
        CachedDialog {
            dialog_id: id,
            date: 123,
            unread_count: 0,
            top_message: 7,
            raw_tl: vec![id as u8],
        }
    }

    #[test]
    fn exported_lifecycle_drains_old_handles_and_reopens_only_same_identity_content() {
        let fixture = Fixture::new();
        let a = fixture.open(101);
        let retained = get_storage(fixture.account).unwrap();
        retained.put_dialog(dialog(1)).unwrap();
        vault_record_deleted_for_generation(
            fixture.account, a, 42, 7, 11, 123, "synthetic A".into(), "text".into(),
        ).unwrap();
        close_account_storage_checked(fixture.account).unwrap();
        let b = fixture.open(202);
        assert!(retained.put_dialog(dialog(2)).is_err());
        assert!(get_dialogs_cache(fixture.account, 40, 0).unwrap().is_empty());
        assert!(vault_get_deleted_for_generation(fixture.account, b, 0, 40).unwrap().is_empty());
        assert!(vault_get_deleted_for_generation(fixture.account, a, 0, 40).is_err());
        let restarted = fixture.open(101);
        assert_ne!(restarted, a);
        assert_eq!(get_dialogs_cache(fixture.account, 40, 0).unwrap()[0].dialog_id, 1);
        assert_eq!(vault_get_deleted_for_generation(fixture.account, restarted, 0, 40).unwrap()[0].text, "synthetic A");
        assert!(vault_get_deleted_for_generation(fixture.account, a, 0, 40).is_err());
    }

    #[test]
    fn exported_flush_and_close_report_failure_while_revoking_access() {
        let fixture = Fixture::new();
        let generation = fixture.open(101);
        let conn = rusqlite::Connection::open(storage::identity_db_path(&fixture.path, 101).unwrap()).unwrap();
        conn.execute_batch("CREATE TRIGGER reject_dialog BEFORE INSERT ON dialogs_cache BEGIN SELECT RAISE(ABORT, 'synthetic export failure'); END;").unwrap();
        put_dialog_cache(fixture.account, dialog(42)).unwrap();
        assert!(flush_account_storage(fixture.account).is_err());
        assert!(get_dialogs_cache(fixture.account, 1, 0).unwrap().is_empty());
        assert!(close_account_storage_checked(fixture.account).is_err());
        assert!(get_storage(fixture.account).is_err());
        assert!(vault_stats_for_generation(fixture.account, generation).is_err());
    }

    #[test]
    fn failed_vault_open_never_publishes_new_cache_or_leaves_old_generation_readable() {
        let fixture = Fixture::new();
        let a = fixture.open(101);
        let retained = get_storage(fixture.account).unwrap();
        let unbound = fixture.dir.join("identities/202/rust_cache_vault.db");
        std::fs::create_dir_all(unbound.parent().unwrap()).unwrap();
        let conn = rusqlite::Connection::open(&unbound).unwrap();
        conn.execute_batch("CREATE TABLE retained(text TEXT); INSERT INTO retained VALUES('unbound synthetic private data');").unwrap();
        assert!(open_account_storage_for_identity(fixture.account, fixture.path.clone(), 202).is_err());
        assert!(get_storage(fixture.account).is_err());
        assert!(retained.put_dialog(dialog(2)).is_err());
        assert!(vault_stats_for_generation(fixture.account, a).is_err());
        assert_eq!(conn.query_row("SELECT text FROM retained", [], |row| row.get::<_, String>(0)).unwrap(), "unbound synthetic private data");
    }

    #[test]
    fn identity_free_export_revokes_but_does_not_adopt_or_delete_legacy_cache() {
        let fixture = Fixture::new();
        let original = b"synthetic unbound legacy cache";
        std::fs::write(&fixture.path, original).unwrap();
        let a = fixture.open(101);
        assert!(open_account_storage(fixture.account, fixture.path.clone()).is_err());
        assert_eq!(std::fs::read(&fixture.path).unwrap(), original);
        assert!(get_storage(fixture.account).is_err());
        assert!(vault_stats_for_generation(fixture.account, a).is_err());
    }
}

#[uniffi::export]
pub fn put_dialog_cache(account: i32, dialog: CachedDialog) -> RustResult<()> {
    get_storage(account)?.put_dialog(dialog)
}

#[uniffi::export]
pub fn put_dialogs_cache(account: i32, dialogs: Vec<CachedDialog>) -> RustResult<()> {
    get_storage(account)?.put_dialogs(dialogs)
}

#[uniffi::export]
pub fn get_dialogs_cache(account: i32, limit: u32, offset: u32) -> RustResult<Vec<CachedDialog>> {
    get_storage(account)?.get_dialogs(limit, offset)
}

#[uniffi::export]
pub fn put_messages_cache(account: i32, messages: Vec<CachedMessage>) -> RustResult<()> {
    get_storage(account)?.put_messages(messages)
}

#[uniffi::export]
pub fn get_messages_cache(account: i32, dialog_id: i64, limit: u32, max_id: i32) -> RustResult<Vec<CachedMessage>> {
    get_storage(account)?.get_messages(dialog_id, limit, max_id)
}

#[uniffi::export]
pub fn put_user_cache(account: i32, user: CachedEntity) -> RustResult<()> {
    get_storage(account)?.put_user(user)
}

#[uniffi::export]
pub fn get_user_cache(account: i32, user_id: i64) -> RustResult<Option<Vec<u8>>> {
    get_storage(account)?.get_user(user_id)
}

#[uniffi::export]
pub fn put_chat_cache(account: i32, chat: CachedEntity) -> RustResult<()> {
    get_storage(account)?.put_chat(chat)
}

#[uniffi::export]
pub fn get_chat_cache(account: i32, chat_id: i64) -> RustResult<Option<Vec<u8>>> {
    get_storage(account)?.get_chat(chat_id)
}

#[uniffi::export]
pub fn delete_message_cache(account: i32, dialog_id: i64, message_id: i32) -> RustResult<()> {
    get_storage(account)?.delete_message(dialog_id, message_id)
}

#[uniffi::export]
pub fn delete_dialog_cache(account: i32, dialog_id: i64) -> RustResult<()> {
    get_storage(account)?.delete_dialog(dialog_id)
}

#[uniffi::export]
pub fn index_message_fts(account: i32, dialog_id: i64, message_id: i32, date: i32, text: String) -> RustResult<()> {
    get_storage(account)?.index_message_text(dialog_id, message_id, date, text)
}

#[uniffi::export]
pub fn search_messages_fts(
    account: i32,
    dialog_id: Option<i64>,
    query: String,
    limit: u32,
) -> RustResult<Vec<FtsSearchHit>> {
    get_storage(account)?.search_messages_fts(dialog_id, &query, limit)
}

#[uniffi::export]
pub fn get_storage_stats(account: i32) -> RustResult<StorageStats> {
    Ok(get_storage(account)?.stats())
}

#[uniffi::export]
pub fn set_dc_endpoint(account: i32, endpoint: DcEndpoint) {
    get_mtproto(account).set_dc_endpoint(endpoint);
}

#[uniffi::export]
pub fn set_dc_auth_key(account: i32, dc_id: i32, auth_key: Vec<u8>, salt: i64) -> RustResult<()> {
    get_mtproto(account).set_dc_auth_key(dc_id, auth_key, salt)
}

#[uniffi::export]
pub fn on_network_changed(account: i32, has_network: bool) -> RustResult<()> {
    get_mtproto(account).on_network_changed(has_network)
}

#[uniffi::export]
pub fn send_mtproto_request(
    account: i32,
    dc_id: i32,
    priority: TaskPriority,
    payload: Vec<u8>,
) -> RustResult<Vec<u8>> {
    get_mtproto(account).send_encrypted_request(dc_id, priority, payload)
}

#[uniffi::export]
pub fn probe_dc_latency_ms(account: i32, dc_id: i32) -> RustResult<i64> {
    get_mtproto(account).probe_dc_latency_ms(dc_id)
}

#[uniffi::export]
pub fn mtproto_aes_ige(data: Vec<u8>, key: Vec<u8>, iv: Vec<u8>, encrypt: bool) -> RustResult<Vec<u8>> {
    if encrypt {
        MtprotoCrypto::aes_ige_encrypt(&data, &key, &iv)
    } else {
        MtprotoCrypto::aes_ige_decrypt(&data, &key, &iv)
    }
}

#[uniffi::export]
pub fn mtproto_encrypt_packet(
    auth_key: Vec<u8>,
    salt: i64,
    session_id: i64,
    msg_id: i64,
    seq_no: i32,
    payload: Vec<u8>,
) -> RustResult<Vec<u8>> {
    MtprotoCrypto::encrypt_packet(&auth_key, salt, session_id, msg_id, seq_no, &payload)
}

#[uniffi::export]
pub fn mtproto_decrypt_packet(auth_key: Vec<u8>, packet: Vec<u8>) -> RustResult<Vec<u8>> {
    let (_, _, _, _, inner) = MtprotoCrypto::decrypt_packet(&auth_key, &packet)?;
    Ok(inner)
}

#[uniffi::export]
pub fn set_update_state(account: i32, pts: i32, qts: i32, seq: i32, date: i32) {
    get_resolver(account).set_state(pts, qts, seq, date);
}

#[uniffi::export]
pub fn set_channel_pts(account: i32, channel_id: i64, pts: i32) {
    get_resolver(account).set_channel_pts(channel_id, pts);
}

#[uniffi::export]
pub fn process_update_envelope(account: i32, envelope: UpdateEnvelope) -> GapResolutionResult {
    get_resolver(account).process_update(envelope)
}

#[uniffi::export]
pub fn get_update_state_snapshot(account: i32) -> SyncStateSnapshot {
    get_resolver(account).snapshot()
}

#[uniffi::export]
pub fn file_recommend_policy(
    account: i32,
    total_bytes: u64,
    is_stream: bool,
    is_premium: bool,
    force_small: bool,
) -> FileChunkPolicy {
    get_file_loader(account).recommend_policy(total_bytes, is_stream, is_premium, force_small)
}

#[uniffi::export]
pub fn plan_file_chunks(account: i32, total_bytes: u64, is_stream: bool) -> Vec<ChunkPlanItem> {
    get_file_loader(account).plan_chunks(total_bytes, is_stream)
}

#[uniffi::export]
pub fn write_file_chunk_resume(
    account: i32,
    file_id: i64,
    part_path: String,
    total_bytes: u64,
    chunk_index: u32,
    offset: u64,
    data: Vec<u8>,
) -> RustResult<FileTransferProgress> {
    get_file_loader(account).write_chunk_with_resume(
        file_id,
        &part_path,
        total_bytes,
        chunk_index,
        offset,
        &data,
    )
}

#[uniffi::export]
pub fn is_file_chunk_downloaded(account: i32, part_path: String, chunk_index: u32) -> bool {
    get_file_loader(account).is_chunk_downloaded(&part_path, chunk_index)
}

#[uniffi::export]
pub fn finalize_file_download(account: i32, file_id: i64, final_path: String) -> RustResult<()> {
    get_file_loader(account).finalize_download(file_id, &final_path)
}

#[uniffi::export]
pub fn start_parallel_dc_download(
    account: i32,
    file_id: i64,
    dc_id: i32,
    location_tl: Vec<u8>,
    part_path: String,
    total_bytes: u64,
    is_stream: bool,
) -> RustResult<()> {
    let engine = get_mtproto(account);
    get_file_loader(account).start_parallel_dc_download(
        engine,
        file_id,
        dc_id,
        location_tl,
        part_path,
        total_bytes,
        is_stream,
    )
}

#[uniffi::export]
pub fn cancel_file_transfer(account: i32, file_id: i64) {
    get_file_loader(account).cancel_transfer(file_id);
}

#[uniffi::export]
pub fn get_file_transfer_progress(account: i32, file_id: i64) -> Option<FileTransferProgress> {
    get_file_loader(account).get_progress(file_id)
}

#[uniffi::export]
pub fn inflate_widget_bytes(compressed: Vec<u8>) -> RustResult<Vec<u8>> {
    media::inflate_widget(&compressed)
}

#[uniffi::export]
pub fn decompress_tgs_sticker_bytes(compressed: Vec<u8>) -> RustResult<Vec<u8>> {
    decompress_tgs_bytes(&compressed)
}

#[uniffi::export]
pub fn decompress_tgs_sticker_file(path: String) -> RustResult<Vec<u8>> {
    decompress_tgs_file(&path)
}

#[uniffi::export]
pub fn decompress_tgs_sticker_batch(items: Vec<Vec<u8>>) -> RustResult<Vec<Vec<u8>>> {
    decompress_tgs_batch(items)
}

#[uniffi::export]
pub fn decode_stripped_thumb(stripped: Vec<u8>) -> RustResult<Vec<u8>> {
    decode_stripped_thumb_jpeg(&stripped)
}

#[uniffi::export]
pub fn mtproto_factorize_pq(pq: u64) -> Vec<u64> {
    let (p, q) = MtprotoCrypto::factorize_pq(pq);
    vec![p, q]
}

#[uniffi::export]
pub fn mtproto_dh_shared_secret(g_a: Vec<u8>, b_secret: Vec<u8>, dh_prime: Vec<u8>) -> Vec<u8> {
    MtprotoCrypto::dh_shared_secret(&g_a, &b_secret, &dh_prime)
}

#[uniffi::export]
pub fn tl_build_ping(ping_id: i64, disconnect_delay: i32) -> Vec<u8> {
    build_ping_delay_disconnect(ping_id, disconnect_delay)
}

#[uniffi::export]
pub fn tl_build_get_difference(pts: i32, date: i32, qts: i32) -> Vec<u8> {
    build_get_difference(pts, date, qts)
}

#[uniffi::export]
pub fn crypto_sha256(data: Vec<u8>) -> Vec<u8> {
    MtprotoCrypto::compute_sha256(&data)
}

#[uniffi::export]
pub fn crypto_sha512(data: Vec<u8>) -> Vec<u8> {
    MtprotoCrypto::compute_sha512(&data)
}

#[uniffi::export]
pub fn crypto_pbkdf2_sha512(password: Vec<u8>, salt: Vec<u8>, iterations: u32) -> Vec<u8> {
    MtprotoCrypto::pbkdf2_hmac_sha512(&password, &salt, iterations)
}

#[uniffi::export]
pub fn crypto_aes_cbc(data: Vec<u8>, key: Vec<u8>, iv: Vec<u8>, encrypt: bool) -> RustResult<Vec<u8>> {
    let (out, _) = MtprotoCrypto::aes_cbc_crypt(&data, &key, &iv, encrypt)?;
    Ok(out)
}

#[uniffi::export]
pub fn crypto_aes_ctr(data: Vec<u8>, key: Vec<u8>, iv: Vec<u8>) -> RustResult<Vec<u8>> {
    let (out, _) = MtprotoCrypto::aes_ctr_crypt(&data, &key, &iv)?;
    Ok(out)
}

#[uniffi::export]
pub fn dsp_mix_stereo_to_mono(
    stereo_pcm: Vec<u8>,
    sample_rate: f32,
    gain_a: f32,
    gain_b: f32,
    energy_a: f32,
    energy_b: f32,
) -> StereoMixResult {
    mix_stereo_pcm16_to_mono(&stereo_pcm, sample_rate, gain_a, gain_b, energy_a, energy_b)
}

#[uniffi::export]
pub fn dsp_analyze_pcm_beat(pcm: Vec<u8>, is_float: bool, prev_ema: f32) -> PcmBeatResult {
    analyze_pcm_beat(&pcm, is_float, prev_ema)
}

#[uniffi::export]
pub fn crypto_crc32(data: Vec<u8>) -> u32 {
    crc32_bytes(&data)
}

#[uniffi::export]
pub fn crypto_modpow(base: Vec<u8>, exp: Vec<u8>, modulus: Vec<u8>) -> RustResult<Vec<u8>> {
    MtprotoCrypto::modpow_big_endian(&base, &exp, &modulus)
}

#[uniffi::export]
pub fn theme_list_presets() -> Vec<RustThemePreset> {
    all_theme_presets()
}

#[uniffi::export]
pub fn theme_get_preset(id: String) -> Option<RustThemePreset> {
    find_theme_preset(&id)
}

#[uniffi::export]
pub fn theme_compile_style_sheet(
    style_id: u8,
    dark: bool,
    preset_id: String,
    custom_accent_argb: u32,
) -> RustThemeStyleSheet {
    compile_style_sheet(style_id, dark, &preset_id, custom_accent_argb)
}

#[uniffi::export]
pub fn fx_stack_blur_rgba(
    rgba: Vec<u8>,
    width: u32,
    height: u32,
    radius: u32,
) -> RustResult<Vec<u8>> {
    stack_blur_rgba(rgba, width, height, radius)
}

#[uniffi::export]
pub fn fx_extract_palette(
    rgba: Vec<u8>,
    width: u32,
    height: u32,
) -> RustResult<RustImagePalette> {
    extract_palette_accent(&rgba, width, height)
}

#[uniffi::export]
pub fn fx_downscale_rgba(
    rgba: Vec<u8>,
    src_w: u32,
    src_h: u32,
    dst_w: u32,
    dst_h: u32,
) -> RustResult<Vec<u8>> {
    downscale_rgba_bilinear(&rgba, src_w, src_h, dst_w, dst_h)
}

#[uniffi::export]
pub fn text_scan_entities(text: String) -> Vec<RustTextEntity> {
    scan_text_entities(&text)
}

#[uniffi::export]
pub fn text_normalize_query(query: String) -> String {
    normalize_search_query(&query)
}

#[uniffi::export]
pub fn fx_motion_blur_rgba(
    rgba: Vec<u8>,
    width: u32,
    height: u32,
    vx: f32,
    vy: f32,
    intensity: f32,
) -> RustResult<Vec<u8>> {
    directional_motion_blur_rgba(&rgba, width, height, vx, vy, intensity)
}

#[uniffi::export]
pub fn dsp_enhance_voice(pcm: Vec<u8>, profile: u8) -> Vec<u8> {
    enhance_voice_pcm(&pcm, profile)
}

#[uniffi::export]
pub fn net_probe_dc_latencies(endpoints: Vec<String>, timeout_ms: u64) -> Vec<RustDcLatency> {
    probe_dc_latencies(endpoints, timeout_ms)
}

#[uniffi::export]
pub fn net_download_file_verified(
    url: String,
    dest_path: String,
    expected_sha256_hex: String,
) -> RustResult<RustDownloadResult> {
    download_file_verified(&url, &dest_path, &expected_sha256_hex)
}

#[uniffi::export]
pub fn net_sanitize_and_inspect_url(url: String) -> RustUrlAudit {
    sanitize_and_inspect_url(&url)
}

#[uniffi::export]
pub fn vault_open(account: i32, db_path: String) -> RustResult<()> {
    open_vault(account, &db_path)
}

#[uniffi::export]
pub fn vault_record_deleted(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
    sender_id: i64,
    msg_date: i64,
    text: String,
    media_kind: String,
) -> RustResult<()> {
    record_deleted_message(account, dialog_id, msg_id, sender_id, msg_date, &text, &media_kind)
}

#[uniffi::export]
pub fn vault_is_message_deleted(account: i32, dialog_id: i64, msg_id: i32) -> bool {
    is_message_deleted(account, dialog_id, msg_id)
}

#[uniffi::export]
pub fn vault_record_edit(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
    old_text: String,
    new_text: String,
) -> RustResult<()> {
    record_message_edit(account, dialog_id, msg_id, &old_text, &new_text)
}

#[uniffi::export]
pub fn vault_get_deleted(
    account: i32,
    dialog_id: i64,
    limit: u32,
) -> RustResult<Vec<RustDeletedMessage>> {
    get_deleted_messages(account, dialog_id, limit)
}

#[uniffi::export]
pub fn vault_get_edits(
    account: i32,
    dialog_id: i64,
    msg_id: i32,
) -> RustResult<Vec<RustMessageEdit>> {
    get_message_edits(account, dialog_id, msg_id)
}

#[uniffi::export]
pub fn vault_stats(account: i32) -> RustResult<RustVaultStats> {
    get_vault_stats(account)
}

#[uniffi::export]
pub fn vault_record_deleted_for_generation(account: i32, generation: u64, dialog_id: i64, msg_id: i32, sender_id: i64, msg_date: i64, text: String, media_kind: String) -> RustResult<()> {
    vault::record_deleted_message_for_generation(account, generation, dialog_id, msg_id, sender_id, msg_date, &text, &media_kind)
}

#[uniffi::export]
pub fn vault_is_message_deleted_for_generation(account: i32, generation: u64, dialog_id: i64, msg_id: i32) -> bool {
    vault::is_message_deleted_for_generation(account, generation, dialog_id, msg_id)
}

#[uniffi::export]
pub fn vault_record_edit_for_generation(account: i32, generation: u64, dialog_id: i64, msg_id: i32, old_text: String, new_text: String) -> RustResult<()> {
    vault::record_message_edit_for_generation(account, generation, dialog_id, msg_id, &old_text, &new_text)
}

#[uniffi::export]
pub fn vault_get_deleted_for_generation(account: i32, generation: u64, dialog_id: i64, limit: u32) -> RustResult<Vec<RustDeletedMessage>> {
    vault::get_deleted_messages_for_generation(account, generation, dialog_id, limit)
}

#[uniffi::export]
pub fn vault_get_edits_for_generation(account: i32, generation: u64, dialog_id: i64, msg_id: i32) -> RustResult<Vec<RustMessageEdit>> {
    vault::get_message_edits_for_generation(account, generation, dialog_id, msg_id)
}

#[uniffi::export]
pub fn vault_stats_for_generation(account: i32, generation: u64) -> RustResult<RustVaultStats> {
    vault::get_vault_stats_for_generation(account, generation)
}

#[uniffi::export]
pub fn plugin_engine_init(db_path: String) -> RustResult<()> {
    init_plugin_engine(&db_path)
}

#[uniffi::export]
pub fn plugin_install_script(source_name: String, code: String) -> RustResult<RustPluginInfo> {
    install_script_plugin(&source_name, &code)
}

#[uniffi::export]
pub fn plugin_set_enabled(plugin_id: String, enabled: bool) -> RustResult<()> {
    set_plugin_enabled(&plugin_id, enabled)
}

#[uniffi::export]
pub fn plugin_remove(plugin_id: String) -> RustResult<()> {
    remove_plugin(&plugin_id)
}

#[uniffi::export]
pub fn plugin_list() -> RustResult<Vec<RustPluginInfo>> {
    list_plugins()
}

#[uniffi::export]
pub fn plugin_get_settings(plugin_id: String) -> RustResult<Vec<RustPluginSettingItem>> {
    get_plugin_settings(&plugin_id)
}

#[uniffi::export]
pub fn plugin_set_setting(plugin_id: String, key: String, value: String) -> RustResult<()> {
    set_plugin_setting(&plugin_id, &key, &value)
}

#[uniffi::export]
pub fn plugin_run_send_hooks(message: String) -> RustResult<RustPluginHookOutcome> {
    run_send_message_hooks(&message)
}

#[uniffi::export]
pub fn cold_start_prewarm(files_dir: String, account: i32) {
    trigger_cold_start_prewarm(files_dir, account);
}

#[uniffi::export]
pub fn cold_start_prewarm_sync(files_dir: String, account: i32) -> RustWarmSnapshot {
    prewarm_account_sync(&files_dir, account)
}

#[uniffi::export]
pub fn cold_start_get_dialogs(account: i32) -> Vec<CachedDialog> {
    get_prewarmed_dialogs(account)
}

#[uniffi::export]
pub fn cold_start_warmup_ms() -> u64 {
    last_cold_start_warmup_ms()
}

#[uniffi::export]
pub fn dsp_encode_waveform(pcm_i16_bytes: Vec<u8>) -> Vec<u8> {
    encode_telegram_waveform(&pcm_i16_bytes)
}

/// Initializes the native library when loaded by the VM.
///
/// # Safety
/// `vm` must be the valid JavaVM pointer supplied by the JVM's JNI loader.
#[no_mangle]
pub unsafe extern "system" fn JNI_OnLoad(
    vm: *mut jni::sys::JavaVM,
    _reserved: *mut std::ffi::c_void,
) -> jni::sys::jint {
    crate::net_core::ffi_guard("JNI_OnLoad", jni::sys::JNI_ERR, || {
        let jvm = match unsafe { jni::JavaVM::from_raw(vm) } {
            Ok(v) => v,
            Err(_) => return jni::sys::JNI_ERR,
        };
        let mut env = match jvm.get_env() {
            Ok(e) => e,
            Err(_) => return jni::sys::JNI_ERR,
        };
        if !crate::tgnet::jni_bridge::register_tgnet_natives(&jvm, &mut env) {
            return jni::sys::JNI_ERR;
        }
        jni::sys::JNI_VERSION_1_6
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::updates::GapResolutionStatus;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use std::io::Write;

    #[test]
    fn tl_schema_parsed_layer_and_constructors() {
        assert_eq!(get_telegram_layer(), 237);
        assert!(tl_constructor_id("updates.getDifference".to_string()).is_some());
        assert_eq!(tl_constructor_name(0xbc799737).as_deref(), Some("boolFalse"));
    }

    #[test]
    fn mtproto_packet_encrypt_decrypt_roundtrip() {
        let auth_key = vec![0x42u8; 256];
        let payload = b"rustgram-mtproto-payload".to_vec();
        let packet = MtprotoCrypto::encrypt_packet(&auth_key, 111, 222, 334, 1, &payload);
        assert!(packet.is_ok());
        if let Ok(enc) = packet {
            let dec = MtprotoCrypto::decrypt_packet(&auth_key, &enc);
            assert!(dec.is_ok());
            if let Ok((salt, sid, mid, seq, inner)) = dec {
                assert_eq!(salt, 111);
                assert_eq!(sid, 222);
                assert_eq!(mid, 334);
                assert_eq!(seq, 1);
                assert_eq!(inner, payload);
            }
        }
        let (p, q) = MtprotoCrypto::factorize_pq(17 * 19);
        assert_eq!((p, q), (17, 19));
    }

    #[test]
    fn storage_l1_l2_fts5_roundtrip() {
        let temp_dir = std::env::temp_dir().join(format!("rg_test_{}", std::process::id()));
        let db_path = temp_dir.join("cache.db");
        let st = AccountStorage::open(0, &db_path.to_string_lossy());
        assert!(st.is_ok());
        if let Ok(storage) = st {
            let _ = storage.put_dialog(CachedDialog {
                dialog_id: 42,
                date: 1700000000,
                unread_count: 2,
                top_message: 10,
                raw_tl: vec![1, 2, 3],
            });
            let _ = storage.put_messages(vec![CachedMessage {
                dialog_id: 42,
                message_id: 10,
                date: 1700000000,
                flags: 0,
                text: "Hello RustGram FTS5 search".to_string(),
                raw_tl: vec![4, 5, 6],
            }]);
            let _ = storage.flush();
            let dialogs = storage.get_dialogs(10, 0);
            assert!(dialogs.is_ok());
            if let Ok(d) = dialogs {
                assert_eq!(d.len(), 1);
            }
            let hits = storage.search_messages_fts(Some(42), "RustGram", 10);
            assert!(hits.is_ok());
            if let Ok(h) = hits {
                assert_eq!(h.len(), 1);
            }
        }
        let _ = std::fs::remove_dir_all(temp_dir);
    }

    #[test]
    fn update_gap_resolver_buffers_and_orders() {
        let resolver = UpdateGapResolver::new(0, 10, 0, 0, 100);
        let ooo = resolver.process_update(UpdateEnvelope {
            channel_id: 0,
            pts: 12,
            pts_count: 1,
            qts: 0,
            seq: 0,
            date: 101,
            raw_tl: vec![2],
        });
        assert_eq!(ooo.status, GapResolutionStatus::BufferedOutOfOrder);
        let next = resolver.process_update(UpdateEnvelope {
            channel_id: 0,
            pts: 11,
            pts_count: 1,
            qts: 0,
            seq: 0,
            date: 102,
            raw_tl: vec![1],
        });
        assert_eq!(next.status, GapResolutionStatus::ApplyImmediately);
        assert_eq!(next.ready_updates.len(), 2);
        assert_eq!(next.target_pts, 12);
    }

    #[test]
    fn tgs_gzip_decompression_roundtrip() {
        let json = br#"{"v":"5.7.4","fr":60,"ip":0,"op":60}"#;
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        let _ = encoder.write_all(json);
        if let Ok(compressed) = encoder.finish() {
            let decoded = decompress_tgs_bytes(&compressed);
            assert!(decoded.is_ok());
            if let Ok(bytes) = decoded {
                assert_eq!(bytes.as_slice(), json);
            }
        }
    }

    #[test]
    fn crypto_cbc_ctr_and_pbkdf2_roundtrip() {
        let key = vec![0x11u8; 32];
        let iv = vec![0x22u8; 16];
        let plain = vec![0x33u8; 32];
        let cbc_enc = crypto_aes_cbc(plain.clone(), key.clone(), iv.clone(), true);
        assert!(cbc_enc.is_ok());
        if let Ok(ct) = cbc_enc {
            let cbc_dec = crypto_aes_cbc(ct, key.clone(), iv.clone(), false);
            assert_eq!(cbc_dec.ok(), Some(plain.clone()));
        }
        let ctr_enc = crypto_aes_ctr(b"rustgram-ctr-test".to_vec(), key.clone(), iv.clone());
        assert!(ctr_enc.is_ok());
        if let Ok(ct) = ctr_enc {
            let ctr_dec = crypto_aes_ctr(ct, key, iv);
            assert_eq!(ctr_dec.ok(), Some(b"rustgram-ctr-test".to_vec()));
        }
        let dk = crypto_pbkdf2_sha512(b"pass".to_vec(), b"salt".to_vec(), 4);
        assert_eq!(dk.len(), 64);
        assert_eq!(crypto_sha256(b"abc".to_vec()).len(), 32);
        assert_eq!(crypto_sha512(b"abc".to_vec()).len(), 64);
    }

    #[test]
    fn dsp_mix_and_beat_analysis() {
        let mut stereo = Vec::new();
        for i in 0..32i16 {
            let l = (i.wrapping_mul(300)).to_le_bytes();
            let r = (i.wrapping_mul(50)).to_le_bytes();
            stereo.extend_from_slice(&l);
            stereo.extend_from_slice(&r);
        }
        let mixed = dsp_mix_stereo_to_mono(stereo.clone(), 48000.0, 0.5, 0.5, 0.0, 0.0);
        assert_eq!(mixed.mono_pcm.len(), 64);
        let beat = dsp_analyze_pcm_beat(mixed.mono_pcm, false, 0.0);
        assert!(beat.beat >= 0.0 && beat.beat <= 1.0);
    }

    #[test]
    fn theme_image_fx_and_text_engine_work() {
        let presets = theme_list_presets();
        assert!(presets.len() >= 14);
        let sheet = theme_compile_style_sheet(1, true, "tokyo_night".to_string(), 0);
        assert_eq!(sheet.style_id, 1);
        assert!(sheet.disable_dividers);
        let sheet_aios = theme_compile_style_sheet(2, true, "oled_black".to_string(), 0);
        assert!(sheet_aios.bar_blur_enabled);
        assert!(sheet_aios.ios_input_field);

        let img = vec![255u8; 4 * 4 * 4];
        let blurred = fx_stack_blur_rgba(img.clone(), 4, 4, 2);
        assert!(blurred.is_ok());
        let pal = fx_extract_palette(img, 4, 4);
        assert!(pal.is_ok());
        if let Ok(p) = pal {
            assert!(!p.is_dark);
        }

        let ents = text_scan_entities("Visit https://rustgram.dev @rustgram #fast `code`".to_string());
        assert_eq!(ents.len(), 4);
        assert_eq!(text_normalize_query("  HeLLo   RustGram  ".to_string()), "hello rustgram");
        assert_eq!(crypto_crc32(b"123456789".to_vec()), 0xcbf43926);
        let mp = crypto_modpow(vec![2], vec![10], vec![0x03, 0xE8]);
        assert_eq!(mp.ok(), Some(vec![24]));
    }

    #[test]
    fn net_vault_plugin_motion_and_dsp_work() {
        let audit = net_sanitize_and_inspect_url("https://example.com/watch?v=1&utm_source=x&fbclid=2#top".to_string());
        assert_eq!(audit.clean_url, "https://example.com/watch?v=1#top");
        assert_eq!(audit.stripped_params, 2);
        assert!(!audit.suspicious);

        let phish = net_sanitize_and_inspect_url("https://xn--pple-43d.com/login".to_string());
        assert!(phish.suspicious);

        let blurred = fx_motion_blur_rgba(vec![128u8; 8 * 8 * 4], 8, 8, 0.0, 20.0, 0.8);
        assert!(blurred.is_ok());

        let voice = dsp_enhance_voice(vec![0x00, 0x20, 0x00, 0x40], 1);
        assert_eq!(voice.len(), 4);

        let fixture = storage_lifecycle_tests::Fixture::new();
        let account = fixture.account;
        let vault_db = fixture.dir.join("rust_cache_vault.db");
        let legacy = b"synthetic unbound vault sentinel";
        std::fs::write(&vault_db, legacy).unwrap();
        assert!(vault_open(account, vault_db.to_string_lossy().to_string()).is_err());
        let generation = fixture.open(101);
        vault_record_deleted_for_generation(account, generation, 100, 55, 77, 1700000000,
            "synthetic msg".into(), "text".into()).unwrap();
        vault_record_edit_for_generation(account, generation, 100, 55, "old".into(), "new".into()).unwrap();
        assert!(vault_record_deleted(account, 100, 55, 77, 1700000000,
            "legacy overwrite".into(), "text".into()).is_err());
        assert!(vault_record_edit(account, 100, 55, "legacy".into(), "edit".into()).is_err());
        assert!(vault_stats(account).is_err());
        let stats = vault_stats_for_generation(account, generation).unwrap();
        assert_eq!((stats.deleted_count, stats.edits_count), (1, 1));
        let deleted = vault_get_deleted_for_generation(account, generation, 100, 10).unwrap();
        assert_eq!(deleted.iter().map(|m| (m.dialog_id, m.msg_id, m.sender_id, m.msg_date,
            m.text.as_str(), m.media_kind.as_str())).collect::<Vec<_>>(),
            [(100, 55, 77, 1700000000, "synthetic msg", "text")]);
        let edits = vault_get_edits_for_generation(account, generation, 100, 55).unwrap();
        assert_eq!(edits.iter().map(|e| (e.dialog_id, e.msg_id, e.old_text.as_str(), e.new_text.as_str()))
            .collect::<Vec<_>>(), [(100, 55, "old", "new")]);
        assert_eq!(std::fs::read(&vault_db).unwrap(), legacy);

        // The plugin engine lives for the process, beyond the account fixture.
        // Exercise the same SQLite schema without retaining a file in its directory.
        plugin_engine_init(":memory:".into()).unwrap();
        let src = r#"
__id__ = "shrug_helper"
__name__ = "Shrug Replacer"
__description__ = "Replaces .shrug with ¯\_(ツ)_/¯"
__author__ = "RustGram"
__version__ = "1.0.0"
__min_version__ = "11.0.0"

class ShrugPlugin(BasePlugin):
    def create_settings(self):
        return [
            Header(text="General"),
            Switch(key="enabled", text="Enable replacement", default=True, subtext="Replaces .shrug"),
        ]
    def on_send_message_hook(self, account, params):
        if self.get_setting("enabled", True):
            params.message = params.message.replace(".shrug", "¯\\_(ツ)_/¯")
            return HookResult(strategy=Strategy.MODIFY, params=params)
"#;
        let info = plugin_install_script("shrug_helper.plugin".to_string(), src.to_string());
        assert!(info.is_ok());
        let hook = plugin_run_send_hooks("hello .shrug".to_string());
        assert!(hook.is_ok());
        if let Ok(res) = hook {
            assert!(res.modified);
            assert_eq!(res.text, "hello ¯\\_(ツ)_/¯");
        }
    }

    #[test]
    fn tl_codec_waveform_and_cold_start_work() {
        let mut w = tl_codec::TlWriter::with_capacity(64);
        w.write_u32(0x1234_5678);
        w.write_i32(-42);
        w.write_i64(-987_654_321_012);
        w.write_f64(3.5);
        w.write_bool(true);
        w.write_str("RustGram TL");
        let long_payload = vec![0xABu8; 300];
        w.write_bytes(&long_payload);
        let bytes = w.into_vec();
        let mut r = tl_codec::TlReader::new(&bytes);
        assert_eq!(r.read_u32().ok(), Some(0x1234_5678));
        assert_eq!(r.read_i32().ok(), Some(-42));
        assert_eq!(r.read_i64().ok(), Some(-987_654_321_012));
        assert_eq!(r.read_f64().ok(), Some(3.5));
        assert_eq!(r.read_bool().ok(), Some(true));
        assert_eq!(r.read_str().ok().as_deref(), Some("RustGram TL"));
        assert_eq!(r.read_bytes().ok(), Some(long_payload.as_slice()));

        let mut pcm = Vec::with_capacity(400);
        for i in 0..200i16 {
            pcm.extend_from_slice(&(i.wrapping_mul(120)).to_le_bytes());
        }
        let wf = dsp_encode_waveform(pcm);
        assert_eq!(wf.len(), 63);

        let dir = std::env::temp_dir().join(format!("rg_cold_{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let snap = cold_start_prewarm_sync(dir.to_string_lossy().to_string(), 0);
        assert_eq!(snap.account, 0);
        let _ = std::fs::remove_dir_all(dir);

        let mut particles = vec![0.0f32; 20 * ui_math::PARTICLE_STRIDE];
        let mut out_pts = vec![0.0f32; 3 * 120];
        let mut active = 0usize;
        let mut rng = 0x1234_5678u32;
        let mut counts = [0i32; 3];
        let strokes = [1.0f32, 1.5, 2.0];
        let spawned = ui_math::step_spoiler_particles(
            &mut particles,
            &mut active,
            20,
            &mut rng,
            16.6,
            [0.0, 0.0, 100.0, 40.0],
            [0.0, 2.0, 100.0, 38.0],
            [0.0, 0.0, 100.0, 40.0],
            100.0,
            &strokes,
            &mut out_pts,
            &mut counts,
            120,
        );
        assert_eq!(spawned, 20);
        assert!(counts.iter().sum::<i32>() > 0);
        let metrics = ui_math::solve_bubble_metrics(300, 120, 120, 50, 80, 24, true, 18);
        assert_eq!(metrics[1], 1);
        assert_eq!(metrics[2], 0);
        let policy = file_recommend_policy(0, 20 * 1024 * 1024, false, true, false);
        assert_eq!(policy.chunk_size, 512 * 1024);
        assert_eq!(policy.download_connections, 8);

        let fixture = storage_lifecycle_tests::Fixture::new();
        let generation = fixture.open(101);
        let account = fixture.account;
        assert!(!vault_is_message_deleted_for_generation(account, generation, 1001, 55));
        vault_record_deleted_for_generation(account, generation, 1001, 55, 7, 1700000000,
            "hi".into(), "text".into()).unwrap();
        assert!(vault_is_message_deleted_for_generation(account, generation, 1001, 55));
        assert!(!vault_is_message_deleted(account, 1001, 55));

        let other = storage_lifecycle_tests::Fixture::new();
        let other_generation = other.open(101);
        assert!(!vault_is_message_deleted_for_generation(other.account, other_generation, 1001, 55));
        assert!(vault_record_deleted_for_generation(other.account, generation, 1001, 55, 7, 1700000000,
            "wrong account".into(), "text".into()).is_err());
        assert_eq!(vault_stats_for_generation(other.account, other_generation).unwrap().deleted_count, 0);

        let reopened = fixture.open(101);
        assert_ne!(reopened, generation);
        assert!(!vault_is_message_deleted_for_generation(account, generation, 1001, 55));
        assert!(vault_record_deleted_for_generation(account, generation, 1001, 55, 7, 1700000000,
            "stale overwrite".into(), "text".into()).is_err());
        assert!(vault_is_message_deleted_for_generation(account, reopened, 1001, 55));
        let deleted = vault_get_deleted_for_generation(account, reopened, 1001, 10).unwrap();
        assert_eq!(deleted.iter().map(|m| (m.msg_id, m.text.as_str())).collect::<Vec<_>>(), [(55, "hi")]);
        assert_eq!(vault_stats_for_generation(other.account, other_generation).unwrap().deleted_count, 0);
    }
}
