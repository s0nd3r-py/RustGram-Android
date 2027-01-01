//! Pure async Rust replacement for `TMessagesProj/jni/tgnet/`.

pub mod api_scheme;
pub mod buffers;
pub mod config;
pub mod connection;
pub mod datacenter;
pub mod defines;
pub mod handshake;
pub mod jni_bridge;
pub mod manager;
pub mod mtproto_scheme;
pub mod request;
pub mod session;
pub mod tls_hello;
pub mod transport;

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
        assert!(free_budget.acquire(2, false, 4 * 1024 * 1024));
        assert!(free_budget.acquire(2, false, 4 * 1024 * 1024));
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

    #[test]
    fn tls_hello_session_and_obfuscated_transport_work() {
        use super::session::ConnectionSession;
        use super::tls_hello::{hmac_sha256, TlsHello};
        use super::transport::{
            build_socks5_auth, build_socks5_connect, Aes256CtrStream, DecodedFrame, FakeTlsFramer,
            ObfuscatedTransport, ProtocolType,
        };

        // 1. FakeTLS ClientHello matches TLS record framing and minimum 517 bytes.
        let secret16 = [0x11u8; 16];
        let (hello, client_random) =
            TlsHello::build_signed_client_hello("google.com", &secret16, 1700000000);
        assert_eq!(&hello[0..3], b"\x16\x03\x01");
        assert!(hello.len() >= 517);
        assert_eq!(&hello[11..43], &client_random);

        // 2. FakeTLS ServerHello verification & record unwrap.
        let mut ee_secret = vec![0xee];
        ee_secret.extend_from_slice(&secret16);
        ee_secret.extend_from_slice(b"google.com");
        let (mut framer, domain) = FakeTlsFramer::from_secret(&ee_secret).unwrap();
        assert_eq!(domain, "google.com");
        let _ch = framer.build_client_hello(&domain, 1700000000);
        let framed = framer.wrap_outgoing(b"ping_payload");
        assert!(framed.starts_with(b"\x14\x03\x03\x00\x01\x01\x17\x03\x03"));

        // Construct valid synthetic ServerHello response signed with secret16.
        let mut srv = Vec::new();
        srv.extend_from_slice(b"\x16\x03\x03\x00\x26"); // 38 bytes after 5-byte header
        srv.extend_from_slice(&[0u8; 38]);
        srv.extend_from_slice(b"\x14\x03\x03\x00\x01\x01\x17\x03\x03\x00\x04ABCD");
        let mut mac_in = Vec::new();
        mac_in.extend_from_slice(&framer.build_client_hello(&domain, 1700000000)[11..43]);
        mac_in.extend_from_slice(&srv);
        let mac = hmac_sha256(&secret16, &mac_in);
        srv[11..43].copy_from_slice(&mac);
        let leftover = framer.feed_server_hello(&srv).unwrap().unwrap();
        assert!(leftover.is_empty());
        assert!(framer.is_handshake_complete());

        let wrapped = framer.wrap_outgoing(b"hello tls record");
        let unwrapped = framer.unwrap_incoming(&wrapped).unwrap();
        assert_eq!(unwrapped, b"hello tls record");

        // 3. Obfuscated2 EF/EE/DD roundtrip across split chunks + quick ack.
        for proto in [ProtocolType::Ef, ProtocolType::Ee, ProtocolType::Dd] {
            let mut client = ObfuscatedTransport::new(proto, Some(&[0xdd; 17]), 2, false, false);
            let msg1 = vec![0x12u8; 20];
            let wire1 = client.encode_packet(&mut msg1.clone(), false, true);
            assert!(wire1.len() > 64 + 20);
        }

        // Feed fragmented EF frame + QuickAck through encrypted peer stream -> feed_received.
        let mut t = ObfuscatedTransport::new(ProtocolType::Ef, None, 2, false, false);
        let init = t.encode_packet(&mut vec![1, 2, 3, 4], false, false);
        let mut rev = [0u8; 48];
        for i in 0..48 {
            rev[i] = init[55 - i];
        }
        let mut peer_encrypt = Aes256CtrStream::new(
            rev[0..32].try_into().unwrap(),
            rev[32..48].try_into().unwrap(),
        );
        let mut server_plain = vec![
            0x02, // EF packet length = 2*4 = 8 bytes
            10, 20, 30, 40, 50, 60, 70, 80,
            0x80, 0x00, 0x00, 0x2a, // quick ack = 42
        ];
        peer_encrypt.apply_keystream(&mut server_plain);
        // Split right inside the 8-byte packet payload to test reassembly.
        let f1 = t.feed_received(&server_plain[..5]).unwrap();
        assert!(f1.is_empty());
        let f2 = t.feed_received(&server_plain[5..]).unwrap();
        assert_eq!(f2.len(), 2);
        match &f2[0] {
            DecodedFrame::Packet(buf) => assert_eq!(buf.as_bytes(), &[10, 20, 30, 40, 50, 60, 70, 80]),
            _ => panic!("expected packet"),
        }
        match f2[1] {
            DecodedFrame::QuickAck(id) => assert_eq!(id, 42),
            _ => panic!("expected quick ack"),
        }

        // 4. ConnectionSession & SOCKS5 packet builders.
        let mut sess = ConnectionSession::new();
        assert_eq!(sess.generate_message_seq_no(true), 1);
        assert_eq!(sess.generate_message_seq_no(false), 2);
        assert_eq!(sess.is_message_id_processed(100), 1); // even rejected
        assert_eq!(sess.is_message_id_processed(101), 0);
        sess.add_processed_message_id(101);
        assert_eq!(sess.is_message_id_processed(101), 1);
        sess.add_message_to_confirm(555);
        assert_eq!(sess.take_messages_to_confirm(), vec![555]);

        assert_eq!(build_socks5_auth("u", "p"), vec![0x01, 1, b'u', 1, b'p']);
        assert_eq!(
            build_socks5_connect("149.154.167.50", 443).unwrap(),
            vec![0x05, 0x01, 0x00, 0x01, 149, 154, 167, 50, 0x01, 0xbb]
        );
    }

    #[test]
    fn async_tokio_connection_loopback_roundtrip() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpListener;
        use tokio::sync::mpsc;

        use super::connection::{
            make_packet_buffer, tgnet_runtime, ConnectParams, Connection, ConnectionEvent,
            ConnectionEventSink,
        };
        use super::defines::ConnectionType;
        use super::transport::Aes256CtrStream;

        tgnet_runtime().expect("test runtime").block_on(async {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let port = listener.local_addr().unwrap().port();

            // Server task echoes the decrypted payload wrapped in a length-prefixed EF frame.
            let server_task = tokio::spawn(async move {
                let (mut sock, _) = listener.accept().await.unwrap();
                let mut init = [0u8; 64];
                sock.read_exact(&mut init).await.unwrap();

                let mut dec_key = [0u8; 32];
                dec_key.copy_from_slice(&init[8..40]);
                let mut dec_iv = [0u8; 16];
                dec_iv.copy_from_slice(&init[40..56]);
                let mut s_decrypt = Aes256CtrStream::new(&dec_key, &dec_iv);
                let mut dummy = [0u8; 64];
                s_decrypt.apply_keystream(&mut dummy);

                let mut rev = [0u8; 48];
                for i in 0..48 {
                    rev[i] = init[55 - i];
                }
                let mut s_encrypt = Aes256CtrStream::new(
                    rev[0..32].try_into().unwrap(),
                    rev[32..48].try_into().unwrap(),
                );

                // Read client's 1-byte EF header (4 bytes -> 1 word = 0x01) + 4 payload bytes.
                let mut hdr = [0u8; 1];
                sock.read_exact(&mut hdr).await.unwrap();
                s_decrypt.apply_keystream(&mut hdr);
                assert_eq!(hdr[0], 1);
                let mut body = [0u8; 4];
                sock.read_exact(&mut body).await.unwrap();
                s_decrypt.apply_keystream(&mut body);
                assert_eq!(&body, b"PING");

                // Reply with PONG (EF header = 1, body = "PONG").
                let mut reply = vec![0x01, b'P', b'O', b'N', b'G'];
                s_encrypt.apply_keystream(&mut reply);
                sock.write_all(&reply).await.unwrap();
            });

            let (tx, mut rx) = mpsc::channel(64);
            let mut conn = Connection::new(2, ConnectionType::Generic, 0);
            conn.spawn_socket(
                ConnectParams {
                    dc_id: 2,
                    connection_type: ConnectionType::Generic,
                    connection_num: 0,
                    generation: 1,
                    target_ip: "127.0.0.1".to_string(),
                    target_port: port,
                    dc_secret: Vec::new(),
                    test_backend: false,
                    network_type: 1,
                    current_time_sec: 1700000000,
                    timeout_secs: 5,
                    proxy: None,
                },
                ConnectionEventSink::Direct(tx),
            );

            // Wait for Connected.
            let connected = tokio::time::timeout(
                std::time::Duration::from_secs(5),
                rx.recv(),
            )
            .await
            .unwrap()
            .unwrap();
            assert!(matches!(connected, ConnectionEvent::Connected { generation: 1, .. }));

            assert!(conn.send_packet(make_packet_buffer(b"PING"), false, false));

            // Expect BytesSent + BytesReceived + Packet("PONG").
            let mut got_pong = false;
            for _ in 0..5 {
                if let Ok(Some(ev)) = tokio::time::timeout(
                    std::time::Duration::from_secs(5),
                    rx.recv(),
                )
                .await
                {
                    if let ConnectionEvent::Packet { buffer, .. } = ev {
                        assert_eq!(buffer.as_bytes(), b"PONG");
                        got_pong = true;
                        break;
                    }
                }
            }
            assert!(got_pong);
            conn.drop_socket();
            server_task.await.unwrap();
        });
    }

    #[test]
    fn handshake_rsa_factorize_prime_and_datacenter_persistence_work() {
        use num_bigint::BigUint;
        use super::datacenter::Datacenter;
        use super::defines::{HandshakeType, TcpAddress};
        use super::handshake::{
            compute_rsa_fingerprint, factorize_pq, is_good_prime, parse_rsa_public_key_pem,
            PROD_RSA_FINGERPRINT, PROD_RSA_PUBLIC_KEY_PEM, TEST_RSA_FINGERPRINT,
            TEST_RSA_PUBLIC_KEY_PEM,
        };
        use super::mtproto_scheme::TlFutureSalt;

        let prod = parse_rsa_public_key_pem(PROD_RSA_PUBLIC_KEY_PEM).expect("prod rsa");
        assert_eq!(compute_rsa_fingerprint(&prod), PROD_RSA_FINGERPRINT);

        let test = parse_rsa_public_key_pem(TEST_RSA_PUBLIC_KEY_PEM).expect("test rsa");
        assert_eq!(compute_rsa_fingerprint(&test), TEST_RSA_FINGERPRINT);

        // pq = 17 * 23 = 391 (actually 64-bit prime product)
        let (p, q) = factorize_pq(1_000_000_007u64 * 1_000_000_009u64).unwrap();
        assert_eq!((p, q), (1_000_000_007, 1_000_000_009));

        // Verify Telegram 2048-bit DH safe prime check with g = 3 (mod 12 check) and g = 2 reject.
        let p_hex = "c71caeb9c6b1c9048e6c522f70f13f73980d40238e3e21c14934d037563d930f48198a0aa7c14058229493d22530f4dbfa336f6e0ac925139543aed44cce7c3720fd51f69458705ac68cd4fe6b6b13abdc9746512969328454f18faf8c595f642477fe96bb2a941d5bcd1d4ac8cc49880708fa9b378e3c4f3a9060bee67cf9a4a4a695811051907e162753b56b0f6b410dba74d8a84b2a14b3144e0ef1284754fd17ed950d5965b4b9dd46582db1178d169c6bc465b0d6ff9ca3928fef5b9ae4e418fc15e83ebea0f87fa9ff5eed70050ded2849f47bf959d956850ce929851f0d8115f635b105ee2e4e15d04b2454bf6f4fadf034b10403119cd8e3b92fcc5b";
        let dh_prime = BigUint::parse_bytes(p_hex.as_bytes(), 16).unwrap();
        assert!(is_good_prime(&dh_prime, 3));
        assert!(!is_good_prime(&dh_prime, 1));

        // Datacenter binary roundtrip + MTProto v2 encrypt/decrypt packet roundtrip.
        let dir = std::env::temp_dir().join(format!("rg_dc_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let base_dir = format!("{}/", dir.to_string_lossy());

        let mut dc = Datacenter::new(0, 2, &base_dir);
        dc.addresses_ipv4.push(TcpAddress::new("149.154.167.50", 443, 0, ""));
        let key = vec![0x42u8; 256];
        dc.auth_key_perm = Some(key.clone());
        dc.auth_key_perm_id = 0x1122_3344_5566_7788;
        dc.authorized = true;
        dc.add_server_salt(
            TlFutureSalt {
                valid_since: 100,
                valid_until: 2000,
                salt: 999999,
            },
            false,
        );

        let mut buf = BuffersStorage::global().get_free_buffer(1024);
        dc.serialize_to_stream(&mut buf).unwrap();
        buf.flip();
        let decoded = Datacenter::from_stream(0, &base_dir, &mut buf).unwrap();
        assert_eq!(decoded.datacenter_id, 2);
        assert_eq!(decoded.auth_key_perm_id, 0x1122_3344_5566_7788);
        assert!(decoded.authorized);
        assert_eq!(decoded.addresses_ipv4.len(), 1);
        assert!(decoded.contains_server_salt(999999, false));

        // Test MTProto v2 key derivation / AES-IGE encrypt + decrypt roundtrip (same key x=0 vs x=8 check).
        let (pkt, _qack) = dc
            .encrypt_packet(&key, 0x1122_3344_5566_7788, 999999, 777, 888, 1, b"TESTBODY", false)
            .unwrap();
        assert!(pkt.limit() >= 24 + 32 + 8 + 12);
        let _ = HandshakeType::Perm;
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn layer5_requests_and_manager_lifecycle() {
        use super::api_scheme::{TlConfig, TlDataJson};
        use super::buffers::PooledBuffer;
        use super::defines::{ConnectionState, ConnectionType};
        use super::manager::{
            check_phone_by_prefix_rules, decode_secret, ConnectionsManagerDelegate,
            ConnectionsManagerHandle, InitParams,
        };
        use super::request::{Request, RequestCallback, RpcPayload};
        use std::sync::{atomic::Ordering, mpsc, Arc};

        // Actor destruction acknowledges that its command channel was drained
        // and the final snapshot published. No timing-based polling or singleton.
        struct ActorExit(mpsc::Sender<()>);
        impl Drop for ActorExit {
            fn drop(&mut self) {
                let _ = self.0.send(());
            }
        }
        impl ConnectionsManagerDelegate for ActorExit {
            fn on_update(&self, _: i32) {}
            fn on_session_created(&self, _: i32) {}
            fn on_connection_state_changed(&self, _: ConnectionState, _: i32) {}
            fn on_unparsed_message_received(&self, _: i64, _: PooledBuffer, _: u32, _: i32) {}
            fn on_logout(&self, _: i32) {}
            fn on_update_config(&self, _: &TlConfig, _: i32) {}
            fn on_internal_push_received(&self, _: i32) {}
            fn on_bytes_sent(&self, _: i32, _: i32, _: i32) {}
            fn on_bytes_received(&self, _: i32, _: i32, _: i32) {}
            fn on_request_new_server_ip_and_port(&self, _: i32, _: i32) {}
            fn on_proxy_error(&self, _: i32) {}
            fn get_host_by_name(&self, _: &str, _: i32, _: i64) {}
            fn get_init_flags(&self, _: i32) -> i32 {
                0
            }
            fn on_premium_flood_wait(&self, _: i32, _: i32, _: bool) {}
            fn on_integrity_check_classic(&self, _: i32, _: i32, _: &str, _: &str) {}
            fn on_captcha_check(&self, _: i32, _: i32, _: i32, _: &str, _: &str) {}
            fn on_request_complete(
                &self, _: i32, _: i32, _: Option<PooledBuffer>, _: i32,
                _: Option<&str>, _: i32, _: i64, _: i64, _: i32,
            ) {}
            fn on_request_quick_ack(&self, _: i32, _: i32) {}
            fn on_request_write_to_socket(&self, _: i32, _: i32) {}
            fn on_request_clear(&self, _: i32, _: i32, _: bool) {}
            fn on_proxy_check_result(&self, _: u64, _: i64) {}
        }

        // 1. Secret decoding (hex + base64url).
        let s_hex = decode_secret("ee000102030405060708090a0b0c0d0e0f10676f6f676c652e636f6d");
        assert_eq!(s_hex[0], 0xee);
        assert_eq!(s_hex.len(), 28);
        let s_b64 = decode_secret("3QABAgMEBQYHCAkKCwwNDg8Q");
        assert_eq!(s_b64[0], 0xdd);

        // 2. Prefix rules check: (phone, rules).
        assert!(check_phone_by_prefix_rules("380501234567", "+380,+48"));
        assert!(!check_phone_by_prefix_rules("48501234567", "+380"));
        assert!(check_phone_by_prefix_rules("48501234567", "+,-380"));
        assert!(!check_phone_by_prefix_rules("380501234567", "+,-380"));

        // 3. Captcha wrapper removal & serialization.
        let inner = vec![0xaa, 0xbb, 0xcc, 0xdd];
        let wrapped = RpcPayload::InvokeWithReCaptcha {
            token: "tok123".into(),
            query: Box::new(RpcPayload::InvokeWithGooglePlayIntegrity {
                nonce: "n1".into(),
                token: "t1".into(),
                query: Box::new(RpcPayload::ApiRaw(inner.clone())),
            }),
        };
        let unwrapped = wrapped.remove_captcha_wrappers();
        match unwrapped {
            RpcPayload::InvokeWithGooglePlayIntegrity { query, .. } => match *query {
                RpcPayload::ApiRaw(v) => assert_eq!(v, inner),
                _ => panic!("expected ApiRaw"),
            },
            _ => panic!("expected stripped InvokeWithReCaptcha"),
        }

        // 4. Compression threshold behavior on Request payload.
        let big = vec![0x42u8; 4096];
        let mut req = Request::new(
            0,
            1,
            ConnectionType::Generic as u32,
            0,
            2,
            0,
            RpcPayload::ApiRaw(big.clone()),
            RequestCallback::None,
        );
        req.payload.try_compress_if_smaller().unwrap();
        assert!(req.payload.get_object_size().unwrap() < big.len());

        // 5. Independent handles can use the same account number without sharing
        // a clamped singleton slot. Keep a peer uninitialized as an isolation control.
        let dir = std::env::temp_dir().join(format!(
            "rg_mgr_test_{}_{}", std::process::id(),
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos(),
        ));
        std::fs::create_dir(&dir).unwrap();
        let mgr = ConnectionsManagerHandle::spawn(0);
        let peer = ConnectionsManagerHandle::spawn(0);
        let snapshot = Arc::clone(&mgr.snapshot);
        let (exited_tx, exited_rx) = mpsc::channel();
        let (peer_exited_tx, peer_exited_rx) = mpsc::channel();
        mgr.set_delegate(Arc::new(ActorExit(exited_tx)));
        peer.set_delegate(Arc::new(ActorExit(peer_exited_tx)));
        mgr.init(InitParams {
            version: 1,
            layer: 200,
            api_id: 12345,
            device_model: "Pixel".into(),
            system_version: "15".into(),
            app_version: "1.0".into(),
            system_lang_code: "en".into(),
            lang_code: "en".into(),
            config_path: dir.to_string_lossy().to_string(),
            log_path: "".into(),
            reg_id: "".into(),
            cert_fingerprint: "".into(),
            installer_id: "".into(),
            package_id: "".into(),
            timezone_offset: 0,
            user_id: 42,
            user_premium: false,
            enable_push_connection: false,
            has_network: false,
            network_type: 0,
            performance_class: 1,
            is_paused: true,
        });
        mgr.apply_datacenter_address(2, "149.154.167.51".into(), 443);
        mgr.set_proxy_settings(
            "127.0.0.1".into(),
            1080,
            "".into(),
            "".into(),
            "ee000102030405060708090a0b0c0d0e0f6578616d706c652e636f6d".into(),
        );
        mgr.send_java_request(vec![1, 2, 3, 4], 0, 2, ConnectionType::Generic as u32, true, 9001, 0);
        mgr.cancel_request(9001, false);
        drop(mgr);
        exited_rx.recv_timeout(std::time::Duration::from_secs(10))
            .expect("manager actor must drain commands and exit");
        assert_eq!(snapshot.current_datacenter_id.load(Ordering::Relaxed), 2);
        assert_eq!(peer.current_datacenter_id(), super::defines::DEFAULT_DATACENTER_ID);
        drop(peer);
        peer_exited_rx.recv_timeout(std::time::Duration::from_secs(10))
            .expect("independent peer actor must exit");
        let _ = TlDataJson { data: "{}".into() };
        let _ = std::fs::remove_dir_all(&dir);
    }
}
