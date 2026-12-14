#!/usr/bin/env python3
"""Build the real Stage 5 JNI exports and run their Java differential harness."""

from __future__ import annotations

import os
import pathlib
import subprocess
import tempfile


ROOT = pathlib.Path(__file__).resolve().parents[2]
APPROVED_TMP = pathlib.Path("/data/data/com.termux/files/usr/tmp/opencode")


def run(command: list[str], **kwargs: object) -> None:
    print("+", " ".join(command), flush=True)
    subprocess.run(command, check=True, **kwargs)


def main() -> None:
    temp_parent = APPROVED_TMP if APPROVED_TMP.is_dir() else None
    with tempfile.TemporaryDirectory(prefix="rustgram-stage5-", dir=temp_parent) as tmp:
        work = pathlib.Path(tmp)
        (work / "src").mkdir()
        (work / "android/util").mkdir(parents=True)
        (work / "androidx/annotation").mkdir(parents=True)
        classes = work / "classes"
        classes.mkdir()
        source = ROOT / "rustgram-core/src/audio_stage.rs"
        manifest = work / "Cargo.toml"
        manifest.write_text(
            """[package]
name = "rustgram-stage5-jni-test"
version = "0.1.0"
edition = "2021"

[lib]
crate-type = ["cdylib"]

[dependencies]
jni = { version = "0.21", default-features = false }
""",
            encoding="utf-8",
        )
        (work / "src/lib.rs").write_text(
            "#![allow(dead_code)]\n"
            f'#[path = "{source.as_posix()}"]\n'
            "mod audio_stage;\n",
            encoding="utf-8",
        )
        (work / "android/util/Log.java").write_text(
            "package android.util; public final class Log { private Log() {} }\n",
            encoding="utf-8",
        )
        (work / "androidx/annotation/NonNull.java").write_text(
            "package androidx.annotation; public @interface NonNull {}\n",
            encoding="utf-8",
        )

        env = os.environ.copy()
        env.setdefault("CARGO_TARGET_DIR", str(ROOT / "rustgram-core/target"))
        run(
            [
                "cargo",
                "build",
                "--offline",
                "--manifest-path",
                str(manifest),
            ],
            cwd=ROOT,
            env=env,
        )
        library = pathlib.Path(env["CARGO_TARGET_DIR"]) / "debug/librustgram_stage5_jni_test.so"
        bridge = ROOT / "TMessagesProj/src/main/java/me/s0nd3r/rustgram/core/RustAudioStageBridge.java"
        harness = ROOT / "Tools/tests/AudioStage5DifferentialTest.java"
        java_root = ROOT / "TMessagesProj/src/main/java"
        java_sources = [
            java_root / "org/telegram/messenger/video/AudioBufferConverter.java",
            java_root / "org/telegram/messenger/video/remix/AudioRemixer.java",
            java_root / "org/telegram/messenger/video/remix/DefaultAudioRemixer.java",
            java_root / "org/telegram/messenger/video/remix/DownMixAudioRemixer.java",
            java_root / "org/telegram/messenger/video/remix/UpMixAudioRemixer.java",
            java_root / "org/telegram/messenger/video/remix/PassThroughAudioRemixer.java",
            java_root / "org/telegram/messenger/video/remix/SurroundAudioRemixer.java",
            java_root / "org/telegram/messenger/video/resample/AudioResampler.java",
            java_root / "org/telegram/messenger/video/resample/DefaultAudioResampler.java",
            java_root / "org/telegram/messenger/video/resample/DownsampleAudioResampler.java",
            java_root / "org/telegram/messenger/video/resample/UpsampleAudioResampler.java",
            java_root / "org/telegram/messenger/video/resample/PassThroughAudioResampler.java",
        ]
        run(
            [
                "javac",
                "-d",
                str(classes),
                str(work / "android/util/Log.java"),
                str(work / "androidx/annotation/NonNull.java"),
                str(bridge),
                *(str(source) for source in java_sources),
                str(harness),
            ],
            cwd=ROOT,
        )
        run(["java", "-cp", str(classes), "AudioStage5DifferentialTest", str(library)], cwd=ROOT)


if __name__ == "__main__":
    main()
