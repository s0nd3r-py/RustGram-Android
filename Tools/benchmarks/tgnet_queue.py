"""Run in Linux CI after the locked core tests: python3 Tools/benchmarks/tgnet_queue.py

Compare the same offline download queue with and without the init guard in a
temporary copy of the crate. Only the known-DC path is exercised. Box bytes
count live RpcPayload pointees on this host, excluding separate string/vector
buffers, allocator overhead and the inline root. TL bytes are serialized sizes.
"""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[2]
TEST = "tgnet::manager::lifecycle_tests::offline_queue_footprint"
PROBE = r'''
    #[test]
    fn offline_queue_footprint() {
        const REQUESTS: usize = 8;
        let body = 0xbe53_35be_u32.to_le_bytes(); // synthetic upload.getFile constructor
        let mut initial_size = None;
        for (variant, skip_guard) in [("before", true), ("after", false)] {
            SKIP_INIT_GUARD.store(skip_guard, Ordering::Relaxed);
            let mut f = Fixture::new();
            let ct = ConnectionType::Download;
            let mut writer = ready_dc(&mut f.actor, 3, ct);
            f.actor.datacenters.get_mut(&3).unwrap().last_init_version = 0;
            f.actor.current_user_id = 7;
            assert!(!f.actor.network_available);
            for token in 1..=REQUESTS as i32 {
                // No immediate drain. Each request starts with one init pair.
                f.handle.send_java_request(body.to_vec(), 0, 3, ct as u32, false, token, 0);
                f.actor.handle_cmd(f.commands.try_recv().unwrap());
            }
            for drains in 0..=100 {
                if drains != 0 {
                    f.actor.process_request_queue(0, 0, None);
                }
                assert_eq!(f.actor.requests_queue.len(), REQUESTS);
                assert!(f.actor.running_requests.is_empty());
                assert!(matches!(writer.try_recv(), Err(mpsc::error::TryRecvError::Empty)));
                if !matches!(drains, 0 | 1 | 10 | 100) {
                    continue;
                }
                let mut box_bytes = 0;
                let mut tl_bytes = 0;
                for (index, req) in f.actor.requests_queue.iter().enumerate() {
                    assert_eq!(req.request_token, index as i32 + 1);
                    let mut node = &req.payload;
                    let mut pairs = 0;
                    while let RpcPayload::InvokeWithLayer { query, .. } = node {
                        let RpcPayload::InitConnection { query: inner, .. } = query.as_ref()
                            else { panic!("missing initConnection") };
                        box_bytes += std::mem::size_of_val(query.as_ref());
                        box_bytes += std::mem::size_of_val(inner.as_ref());
                        node = inner.as_ref();
                        pairs += 1;
                    }
                    assert!(matches!(node, RpcPayload::ApiRaw(raw) if raw.as_slice() == body));
                    assert_eq!(pairs, if skip_guard { drains + 1 } else { 1 });
                    let size = req.payload.get_object_size().unwrap();
                    let first = *initial_size.get_or_insert(size);
                    assert!(first > body.len());
                    assert_eq!(size, body.len() + pairs * (first - body.len()));
                    tl_bytes += size;
                }
                println!("tgnet {variant} drains={drains} requests={REQUESTS} raw_B_each={} \
                          payload_B_each={} queue_box_B={box_bytes}", body.len(), tl_bytes / REQUESTS);
            }
        }
        println!("tgnet queue comparison complete");
    }
'''


def main():
    with tempfile.TemporaryDirectory(prefix="rustgram-tgnet-") as directory:
        root = Path(directory)
        core = root / "rustgram-core"
        for folder in ("src", "testdata"):
            shutil.copytree(ROOT / "rustgram-core" / folder, core / folder)
        for name in ("Cargo.toml", "Cargo.lock", "build.rs", "uniffi.toml"):
            shutil.copyfile(ROOT / "rustgram-core" / name, core / name)
        # build.rs reads TL schema files and media.rs includes Bitmaps.java.
        (root / "TMessagesProj").symlink_to(ROOT / "TMessagesProj", target_is_directory=True)

        manager = core / "src/tgnet/manager.rs"
        source = manager.read_text(encoding="utf-8")
        guard = "if req.has_init_flag() || !req.payload.is_need_layer() {"
        module = "#[cfg(test)]\nmod lifecycle_tests {"
        if source.count(guard) != 1 or source.count(module) != 1:
            raise RuntimeError("Recheck wrap_request_in_layer and the lifecycle fixture")
        source = source.replace(
            guard, "if (!SKIP_INIT_GUARD.load(Ordering::Relaxed) && req.has_init_flag()) "
                   "|| !req.payload.is_need_layer() {",
        )
        switch = "static SKIP_INIT_GUARD: AtomicBool = AtomicBool::new(false);\n"
        source = source.replace(module, switch + module + PROBE)
        manager.write_text(source, encoding="utf-8")
        result = subprocess.run(
            ["cargo", "test", "--locked", "--offline", "--lib", "--target-dir", ROOT / "rustgram-core/target",
             "--", "--exact", TEST, "--nocapture"], cwd=core, stdout=subprocess.PIPE, text=True,
            # The debug TL size calculator recurses through up to 101 wrapper pairs.
            env={**os.environ, "RUST_MIN_STACK": str(8 * 1024 * 1024)},
        )
        print(result.stdout, end="")
        result.check_returncode()
        if "tgnet queue comparison complete" not in result.stdout:
            raise RuntimeError(f"Cargo did not execute {TEST}")


if __name__ == "__main__":
    main()
