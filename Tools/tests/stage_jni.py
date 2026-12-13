"""Build a standalone JNI module without depending on Cargo's internal layout."""
import os
from pathlib import Path
from subprocess import run


def build_jni(directory, source):
    work = Path(directory)
    target = Path(os.environ.get('CARGO_TARGET_DIR', Path(__file__).resolve().parents[2] / 'rustgram-core/target')).resolve()
    name = 'rustgram_test_' + source.stem
    manifest = work / 'Cargo.toml'
    manifest.write_text(f'''[package]
name = "{name}"
version = "0.1.0"
edition = "2021"
[lib]
path = "{source}"
crate-type = ["cdylib"]
[dependencies]
jni = {{ version = "0.21", default-features = false }}
''')
    run(['cargo', 'build', '--offline', '--manifest-path', manifest, '--target-dir', target], check=True)
    library = work / 'librustgram_core.so'
    library.symlink_to(target / 'debug' / f'lib{name}.so')
    return library
