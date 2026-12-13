"""CI-only synthetic archive provenance regression; no native tools required."""
import contextlib
import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("verify_wamr", ROOT / "Tools/ci/verify_wamr.py")
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class WamrProvenanceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        (self.directory / "libiwasm.a").write_bytes(b"synthetic archive")
        self.values = {
            "format": "rustgram-wamr-prebuild-v1",
            "wamr_release": "WAMR-2.4.6",
            "wamr_revision": "0fa421193212b3fb45c7f59ec53662cc2851fcc7",
            "source_clean_before_build": "true", "abi": "x86_64", "api": "21",
            "wamr_target": "X86_64", "cmake_generator": "Ninja",
            "build_type": "Release", "android_stl": "c++_static",
            "ndk_version": "27.2.12479018",
            "cmake_version": "cmake version 3.22.1-g37088a8",
            "build_script_sha256": verifier.sha256(ROOT / "TMessagesProj/jni/prebuild/build_wamr.sh"),
            "common_script_sha256": verifier.sha256(ROOT / "TMessagesProj/jni/prebuild/common.sh"),
            "archive_sha256": verifier.sha256(self.directory / "libiwasm.a"),
            "source_tree": "a" * 40,
            **{key: "b" * 64 for key in ("build_recipe_sha256",
                "ndk_source_properties_sha256", "strip_tool_sha256", "objcopy_tool_sha256")},
        }
        self.options = [
            "-DBUILD_SHARED_LIBS=OFF", "-DWAMR_BUILD_PLATFORM=android",
            "-DWAMR_BUILD_INTERP=1", "-DWAMR_BUILD_FAST_INTERP=1", "-DWAMR_BUILD_AOT=1",
            "-DWAMR_BUILD_JIT=0", "-DWAMR_BUILD_FAST_JIT=0",
            "-DWAMR_BUILD_LIBC_BUILTIN=1", "-DWAMR_BUILD_LIBC_WASI=1",
            "-DWAMR_BUILD_LIB_PTHREAD=0", "-DWAMR_BUILD_LIB_WASI_THREADS=0",
        ]

    def verify(self):
        text = "".join(f"{k}={v}\n" for k, v in self.values.items())
        text += "".join(f"cmake_option={v}\n" for v in self.options)
        (self.directory / "libiwasm.a.provenance.txt").write_text(text)
        # Only Git is available to this cache-hit validator; invoking CMake
        # or another native build tool would fail the exact call assertion.
        with patch.object(sys, "argv", ["verify_wamr.py", "x86_64", str(self.directory)]), \
                patch.object(verifier.subprocess, "check_output",
                    return_value="0fa421193212b3fb45c7f59ec53662cc2851fcc7\n") as git, \
                contextlib.chdir(ROOT), contextlib.redirect_stdout(io.StringIO()):
            verifier.main()
            git.assert_called_once_with(
                ["git", "rev-parse", "HEAD:TMessagesProj/jni/third_party/wamr"], text=True)

    def test_sdk_banner_accepted_without_installed_cmake(self):
        self.verify()

    def test_other_banners_and_provenance_drift_rejected(self):
        for key, value in [
            ("cmake_version", "cmake version 3.22.1"),
            ("cmake_version", "cmake version 3.22.1-other"),
            ("cmake_version", "cmake version 3.22.1-g37088a8-dirty"),
            ("cmake_version", "cmake version 3.23.0"),
            ("abi", "x86"), ("wamr_revision", "0" * 40),
            ("build_script_sha256", "0" * 64), ("common_script_sha256", "0" * 64),
        ]:
            with self.subTest(key=key, value=value):
                original = self.values[key]
                self.values[key] = value
                with self.assertRaisesRegex(SystemExit, key):
                    self.verify()
                self.values[key] = original

    def test_modified_archive_rejected(self):
        (self.directory / "libiwasm.a").write_bytes(b"substituted archive")
        with self.assertRaisesRegex(SystemExit, "archive_sha256"):
            self.verify()

    def test_changed_features_rejected(self):
        self.options.remove("-DWAMR_BUILD_AOT=1")
        with self.assertRaisesRegex(SystemExit, "feature configuration drift"):
            self.verify()


if __name__ == "__main__":
    unittest.main()
