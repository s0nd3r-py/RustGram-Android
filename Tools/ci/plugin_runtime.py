#!/usr/bin/env python3
"""Build the isolated interpreter from pinned Chaquopy targets. No Android app or user code runs here."""
import argparse
import hashlib
import http.client
import time
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2] / 'TMessagesProj'
SRC = ROOT / 'plugin-runtime'
VERSION = '3.11.17-0'
MIRRORS = [f'https://{host}/maven2/com/chaquo/python/target/{VERSION}/'
           for host in ('repo.maven.apache.org', 'repo1.maven.org', 'maven-central.storage-download.googleapis.com')]
DIGESTS = {
    'arm64-v8a': '399b58d04898f2c7d5f0044e141bdf3818552e538e5f36d06d7fe0bebc298582',
    'armeabi-v7a': '7516b90fcb8a5a2df70e5f9899aab7e63fa43efa0455c3ba7b846ae54d70ee2c',
    'x86_64': 'a479a9c74ca9e900f30b6089ffd23a10d74fe7a9f427d967bceddf8f3fe206f1',
    'x86': '03cc81afd7b7b8063249c871d62c1a26b1776aee3783e7c1cd914ed3b4c1d67c',
    'stdlib': '860d5684cfb30cb4b7ff71dd3ba3f9b352e7a91a7329552e1be7ca87a4ae4cf5',
}
TRIPLES = {'arm64-v8a': 'aarch64', 'armeabi-v7a': 'armv7a', 'x86_64': 'x86_64', 'x86': 'i686'}
# No FFI, process creation, sockets, network libraries, arbitrary wheels or database drivers.
EXTENSIONS = ('zlib binascii math array _struct _bisect _heapq _random _json _datetime '
              '_contextvars _csv _decimal _statistics _typing _opcode _queue _sha1 _sha256 '
              '_sha512 _sha3 _md5 _blake2 unicodedata _elementtree pyexpat').split()


def download(cache, target, part):
    """Never publish a partial file, even if a Maven edge throttles the runner."""
    for attempt in range(6):
        url = MIRRORS[attempt % len(MIRRORS)] + target.name
        tmp_path = None
        try:
            with tempfile.NamedTemporaryFile(dir=cache, delete=False) as tmp:
                tmp_path = Path(tmp.name)
                with urllib.request.urlopen(url, timeout=45) as stream:
                    digest = hashlib.sha256()
                    while chunk := stream.read(128 * 1024):
                        if tmp.tell() + len(chunk) > 64 * 1024 * 1024:
                            raise ValueError('oversized artifact ' + target.name)
                        digest.update(chunk)
                        tmp.write(chunk)
            if digest.hexdigest() != DIGESTS[part]:
                raise ValueError('unexpected digest ' + target.name)
            tmp_path.replace(target)
            return
        except (OSError, http.client.IncompleteRead) as exc:
            if attempt == 5:
                raise
            print(f'{target.name} download failed ({type(exc).__name__}), retrying', flush=True)
            time.sleep(2 ** attempt)
        finally:
            if tmp_path:
                tmp_path.unlink(missing_ok=True)


def artifact(cache, part):
    target = cache / f'target-{VERSION}-{part}.zip'
    if not target.exists():
        cache.mkdir(parents=True, exist_ok=True)
        download(cache, target, part)
    if hashlib.sha256(target.read_bytes()).hexdigest() != DIGESTS[part]:
        raise ValueError('bad cached artifact ' + target.name)
    return zipfile.ZipFile(target)


def unpack(z, entry, path):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(z.read(entry))


def sources(cache, assets):
    python = assets / 'rgpython'
    with artifact(cache, 'stdlib') as z:
        for name in z.namelist():
            path = PurePosixPath(name)
            if name.endswith('.py') and not path.is_absolute() and '..' not in path.parts:
                unpack(z, name, python / path)
    shutil.copytree(SRC / 'sdk', python, ignore=shutil.ignore_patterns('__pycache__', '*.pyc'), dirs_exist_ok=True)
    shutil.copytree(SRC / 'licenses', assets / 'plugin-licenses', dirs_exist_ok=True)


def native(cache, libs, ndk, abi):
    host = {'darwin': 'darwin-x86_64', 'win32': 'windows-x86_64'}.get(sys.platform, 'linux-x86_64')
    clang = ndk / 'toolchains/llvm/prebuilt' / host / 'bin' / ('clang.exe' if os.name == 'nt' else 'clang')
    triple = TRIPLES[abi] + '-linux-android' + ('eabi' if abi == 'armeabi-v7a' else '')
    out = libs / abi
    with tempfile.TemporaryDirectory() as d, artifact(cache, abi) as z:
        inc = Path(d)
        for name in z.namelist():
            if name.startswith('include/python3.11/') and name.endswith('.h'):
                unpack(z, name, inc / name)
        unpack(z, f'jniLibs/{abi}/libpython3.11.so', out / 'libpython3.11.so')
        for mod in EXTENSIONS:
            unpack(z, f'lib-dynload/{abi}/{mod}.cpython-311.so', out / f'librgp_{mod}.so')
        (inc / 'extensions.inc').write_text(''.join(f'EXTENSION({mod})\n' for mod in EXTENSIONS), encoding='ascii')
        subprocess.run([clang, '--target=' + triple + '24', '-std=c11', '-Oz', '-fPIC', '-fvisibility=hidden',
                        '-fstack-protector-strong', '-Wall', '-Wextra', '-Werror', '-shared', '-I', inc,
                        '-I', inc / 'include/python3.11', SRC / 'bridge.c', '-L', out, '-lpython3.11', '-ldl',
                        '-Wl,-z,relro,-z,now,-z,max-page-size=16384,--no-undefined,-soname,librgplugins.so',
                        '-o', out / 'librgplugins.so'], check=True)


def verify(apk, abis):
    with zipfile.ZipFile(apk) as z:
        files = set(z.namelist())
        required = {'assets/rgpython/' + p for p in ('encodings/__init__.py', 'json/__init__.py',
                                                       'rustgram_dispatch.py', 'base_plugin.py', 'ui/settings.py')}
        for abi in abis:
            for lib in ['python3.11', 'rgplugins'] + ['rgp_' + m for m in EXTENSIONS]:
                required.add(f'lib/{abi}/lib{lib}.so')
        missing = required - files
        if missing:
            raise ValueError(f'{apk.name}: missing {sorted(missing)}')
        if any(n.endswith(('.pyc', '.plugin')) and n.startswith('assets/rgpython/') for n in files):
            raise ValueError('unexpected compiled or third-party plugin source')
        print('Isolated Python runtime verified in', apk.name, ','.join(abis))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--abis', default='arm64-v8a,armeabi-v7a')
    parser.add_argument('--ndk', type=Path)
    parser.add_argument('--cache', type=Path, required=False, default=ROOT / 'build/plugin-cache')
    parser.add_argument('--out', type=Path, default=ROOT / 'build/generated/plugins')
    parser.add_argument('--verify', type=Path)
    args = parser.parse_args()
    abis = args.abis.split(',')
    if args.verify:
        apks = list(args.verify.rglob('*.apk'))
        if not apks:
            parser.error('missing APK')
        covered = set()
        for apk in apks:
            split = [abi for abi in abis if apk.stem.endswith('-' + abi)]
            if not split and not apk.stem.endswith('-universal'):
                parser.error(f'unknown APK architecture in {apk.name}')
            verify(apk, split or abis)
            covered.update(split or abis)
        if covered != set(abis):
            parser.error(f'missing runtime split for {set(abis) - covered}')
        return
    if not args.ndk:
        parser.error('missing --ndk')
    # Dedicated generated directories only. Avoid retaining obsolete modules across incremental builds.
    for child in ('assets/rgpython', 'jniLibs'):
        if (args.out / child).is_dir():
            shutil.rmtree(args.out / child)
    sources(args.cache, args.out / 'assets')
    for abi in abis:
        native(args.cache, args.out / 'jniLibs', args.ndk, abi)


if __name__ == '__main__':
    main()
