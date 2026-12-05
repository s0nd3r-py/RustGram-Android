//! Pure async Rust replacement for `TMessagesProj/jni/tgnet/`.

pub mod api_scheme;
pub mod buffers;
pub mod config;
pub mod defines;
pub mod mtproto_scheme;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TgNetError {
    BufferOverflow(&'static str),
    BufferUnderflow(&'static str),
    InvalidConstructor(u32),
    MaxDepthExceeded,
    DecompressionFailed(String),
    Io(String),
    Jni(String),
    Protocol(String),
}

impl std::fmt::Display for TgNetError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::BufferOverflow(ctx) => write!(f, "buffer overflow: {ctx}"),
            Self::BufferUnderflow(ctx) => write!(f, "buffer underflow: {ctx}"),
            Self::InvalidConstructor(c) => write!(f, "unexpected constructor: 0x{c:08x}"),
            Self::MaxDepthExceeded => write!(f, "max deserialize depth exceeded"),
            Self::DecompressionFailed(msg) => write!(f, "decompression failed: {msg}"),
            Self::Io(msg) => write!(f, "io error: {msg}"),
            Self::Jni(msg) => write!(f, "jni error: {msg}"),
            Self::Protocol(msg) => write!(f, "protocol error: {msg}"),
        }
    }
}

impl std::error::Error for TgNetError {}

#[cfg(test)]
mod tests {
    use super::buffers::{BuffersStorage, ByteStream, NativeByteBuffer, TlObject};
    use super::config::Config;
    use super::defines::DownloadRequestBudget;
    use super::TgNetError;

    struct SampleTl {
        id: i32,
        text: String,
        payload: Vec<u8>,
        flag: bool,
    }

    impl TlObject for SampleTl {
        fn serialize_to_stream(&self, stream: &mut NativeByteBuffer) -> Result<(), TgNetError> {
            stream.write_int32(self.id)?;
            stream.write_string(&self.text)?;
            stream.write_byte_array(&self.payload)?;
            stream.write_bool(self.flag)?;
            Ok(())
        }
    }

    #[test]
    fn native_byte_buffer_roundtrip_and_size_calc() {
        let short_payload = vec![0xAAu8; 17];
        let long_payload = vec![0x5Cu8; 305];

        let mut buf = BuffersStorage::global().get_free_buffer(512);
        assert_eq!(buf.limit(), 512);
        assert!(buf.capacity() >= 512);

        buf.write_int32(-123456).unwrap();
        buf.write_int64(-987654321098).unwrap();
        buf.write_bool(true).unwrap();
        buf.write_bool(false).unwrap();
        buf.write_byte(0x7F).unwrap();
        buf.write_double(123.456789).unwrap();
        buf.write_string("RustGram Telegram").unwrap();
        buf.write_byte_array(&short_payload).unwrap();
        buf.write_byte_array(&long_payload).unwrap();

        buf.flip();
        assert_eq!(buf.read_int32().unwrap(), -123456);
        assert_eq!(buf.read_int64().unwrap(), -987654321098);
        assert!(buf.read_bool().unwrap());
        assert!(!buf.read_bool().unwrap());
        assert_eq!(buf.read_byte().unwrap(), 0x7F);
        assert!((buf.read_double().unwrap() - 123.456789).abs() < 1e-9);
        assert_eq!(buf.read_string().unwrap(), "RustGram Telegram");
        assert_eq!(buf.read_byte_array().unwrap(), short_payload);
        assert_eq!(buf.read_byte_array().unwrap(), long_payload);
        assert!(!buf.has_remaining());

        let sample = SampleTl {
            id: 42,
            text: "hello".to_string(),
            payload: vec![1, 2, 3, 4, 5],
            flag: true,
        };
        let expected_size = sample.get_object_size().unwrap();
        let mut sbuf = BuffersStorage::global().get_free_buffer(expected_size);
        sample.serialize_to_stream(&mut sbuf).unwrap();
        assert_eq!(sbuf.position(), expected_size);
    }

    #[test]
    fn byte_stream_and_zero_size_pool() {
        let zero = BuffersStorage::global().get_free_buffer(0);
        assert_eq!(zero.limit(), 0);
        assert_eq!(zero.capacity(), 8);
        drop(zero);

        let mut b1 = BuffersStorage::global().get_free_buffer(4);
        b1.write_bytes(b"ABCD").unwrap();
        b1.flip();
        let mut b2 = BuffersStorage::global().get_free_buffer(4);
        b2.write_bytes(b"EFGH").unwrap();
        b2.flip();

        let mut bs = ByteStream::new();
        bs.append(b1);
        bs.append(b2);
        assert!(bs.has_data());
        assert_eq!(bs.total_remaining(), 8);

        let mut dst = BuffersStorage::global().get_free_buffer(6);
        bs.get(&mut dst);
        assert_eq!(dst.as_written_slice(), b"ABCDEF");
        bs.discard(6);
        assert_eq!(bs.total_remaining(), 2);

        let mut tail = BuffersStorage::global().get_free_buffer(2);
        bs.get(&mut tail);
        assert_eq!(tail.as_written_slice(), b"GH");
        bs.discard(2);
        assert!(!bs.has_data());
    }

    #[test]
    fn config_binary_atomic_write_read_and_backup_recovery() {
        let dir = std::env::temp_dir().join(format!("rg_cfg_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let base_str = format!("{}/", dir.to_string_lossy());

        let cfg = Config::new(&base_str, "tgnet.dat");
        let mut buf = BuffersStorage::global().get_free_buffer(16);
        buf.write_int32(0x11223344).unwrap();
        buf.write_int64(0x5566778899AABBCC).unwrap();
        assert!(cfg.write_buffer(&buf));

        let read_back = cfg.read_config().expect("config should load");
        assert_eq!(read_back.limit(), 12);
        let mut rb = read_back;
        assert_eq!(rb.read_int32().unwrap(), 0x11223344);
        assert_eq!(rb.read_int64().unwrap(), 0x5566778899AABBCC);

        // Simulate crash mid-write leaving only .bak
        let mut buf2 = BuffersStorage::global().get_free_buffer(8);
        buf2.write_int32(0x77777777).unwrap();
        assert!(cfg.write_buffer(&buf2));
        std::fs::rename(
            dir.join("tgnet.dat"),
            dir.join("tgnet.dat.bak"),
        )
        .unwrap();
        let recovered = Config::new(&base_str, "tgnet.dat");
        let mut rb2 = recovered.read_config().expect("backup should recover");
        assert_eq!(rb2.read_int32().unwrap(), 0x77777777);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn download_request_budget_limits() {
        let mut free_budget = DownloadRequestBudget::new(false);
        assert!(free_budget.acquire(2, false, 1024 * 1024));
        assert!(free_budget.acquire(2, false, 1024 * 1024));
        assert!(!free_budget.acquire(2, false, 1));
        assert!(free_budget.acquire(2, false, 0));
    }

    #[test]
    fn api_and_mtproto_schemes_roundtrip() {
        use super::api_scheme::{
            Reaction, TlConfig, TlDcOption, TlUser, TlUserData, UserLayer,
        };
        use super::mtproto_scheme::{
            deserialize_server_message, JsonValue, ParsedMtprotoObject, TlGzipPacked,
            TlJsonObjectValue, TlMsgsAck,
        };

        let dc = TlDcOption {
            flags: 1024 | 1 | 4 | 16,
            ipv6: true,
            media_only: false,
            tcpo_only: true,
            cdn: false,
            is_static: true,
            this_port_only: false,
            force_try_ipv6: false,
            id: 2,
            ip_address: "149.154.167.50".to_string(),
            port: 443,
            secret: Some(vec![0xaa, 0xbb, 0xcc]),
        };

        let cfg = TlConfig {
            flags: 1 | 128 | 4 | 32768 | 65536,
            date: 1700000000,
            expires: 1700003600,
            test_mode: false,
            this_dc: 2,
            dc_options: vec![dc.clone()],
            dc_txt_domain_name: "apv3.stel.com".to_string(),
            chat_size_max: 200,
            megagroup_size_max: 200000,
            forwarded_count_max: 100,
            tmp_sessions: 1,
            me_url_prefix: "https://t.me/".to_string(),
            autoupdate_url_prefix: "https://t.me/dl".to_string(),
            suggested_lang_code: "ru".to_string(),
            lang_pack_version: 5,
            base_lang_pack_version: 3,
            reactions_default: Some(Reaction::Emoji {
                emoticon: "👍".to_string(),
            }),
            autologin_token: "tok123".to_string(),
            ..Default::default()
        };

        let size = cfg.get_object_size().unwrap();
        let mut buf = BuffersStorage::global().get_free_buffer(size);
        cfg.serialize_to_stream(&mut buf).unwrap();
        assert_eq!(buf.position(), size);
        buf.flip();
        let ctor = buf.read_uint32().unwrap();
        let decoded_cfg = TlConfig::deserialize(&mut buf, ctor).unwrap();
        assert_eq!(decoded_cfg, cfg);

        let user = TlUser {
            layer: UserLayer::Current,
            data: TlUserData {
                id: 777000,
                flags: 1 | 2,
                flags2: 2097152,
                access_hash: 987654321,
                first_name: "Telegram".to_string(),
                linked_community_id: 4242,
                ..Default::default()
            },
        };
        let u_size = user.get_object_size().unwrap();
        let mut u_buf = BuffersStorage::global().get_free_buffer(u_size);
        user.serialize_to_stream(&mut u_buf).unwrap();
        u_buf.flip();
        let uc = u_buf.read_uint32().unwrap();
        assert_eq!(TlUser::deserialize(&mut u_buf, uc).unwrap(), user);

        let ack = TlMsgsAck {
            msg_ids: vec![101, 202, 303],
        };
        let mut abuf = BuffersStorage::global().get_free_buffer(64);
        ack.serialize_to_stream(&mut abuf).unwrap();
        abuf.flip();
        let bytes = abuf.limit();
        match deserialize_server_message(&mut abuf, bytes, 0).unwrap() {
            ParsedMtprotoObject::MsgsAck(parsed) => assert_eq!(parsed, ack),
            _ => panic!("expected MsgsAck"),
        }

        let json = JsonValue::Object(vec![TlJsonObjectValue {
            key: "ratio".to_string(),
            value: JsonValue::Number(1.25),
        }]);
        let j_size = json.get_object_size().unwrap();
        let mut jbuf = BuffersStorage::global().get_free_buffer(j_size);
        json.serialize_to_stream(&mut jbuf).unwrap();
        jbuf.flip();
        let jc = jbuf.read_uint32().unwrap();
        assert_eq!(JsonValue::deserialize(&mut jbuf, jc).unwrap(), json);

        let compressed = TlGzipPacked::compress(b"hello world hello world hello world").unwrap();
        let decompressed = TlGzipPacked::decompress(&compressed, 1024).unwrap();
        assert_eq!(decompressed, b"hello world hello world hello world");
    }
}
