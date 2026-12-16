#!/usr/bin/env python3
"""Check the pinned widget source cohort; optionally check another writer's Java tree."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java-root', type=Path)
parser.add_argument('--output', type=Path)
parser.add_argument('--require-checkouts', action='store_true',
                    help='also fail when a pinned submodule has no checkout of its own')
args = parser.parse_args()
root = Path(__file__).resolve().parents[2]
snapshot = json.loads(Path(__file__).with_name('widget-cohort.json').read_text())
ref = snapshot['upstream']
native = 'TMessagesProj/jni/twidget'
java = 'TMessagesProj/src/main/java/org/telegram/utils/twidget'
aidl = 'TMessagesProj/src/main/aidl/org/telegram/utils/twidget'
assets = 'TMessagesProj/src/main/assets/WidgetSandbox'
def git(*argv):
    return subprocess.check_output(['git', '-C', str(root), *argv])
report = {'upstream': ref, 'sha256': {}, 'pins': {}, 'errors': [], 'java_checked': bool(args.java_root)}
def check(ok, message):
    if not ok:
        report['errors'].append(message)
for path, oid in snapshot['pins'].items():
    # Read the parent index even when the submodule is absent. git -C in an empty
    # submodule directory otherwise walks upward and returns the application's HEAD.
    entries = git('ls-files', '--stage', '--', path).decode().splitlines()
    expected_entry = f'160000 {oid} 0\t{path}'
    check(entries == [expected_entry], f'indexed gitlink mismatch: {path}: {entries} != {[expected_entry]}')
    checkout = root / path
    top = subprocess.run(['git', '-C', str(checkout), 'rev-parse', '--show-toplevel'],
                         capture_output=True, text=True)
    checked_out = top.returncode == 0 and Path(top.stdout.strip()).resolve() == checkout.resolve()
    pin_report = {'expected': oid, 'index_entries': entries,
                  'checkout': 'checked out' if checked_out else 'not checked out'}
    report['pins'][path] = pin_report
    if checked_out:
        actual = subprocess.check_output(['git', '-C', str(checkout), 'rev-parse', 'HEAD']).decode().strip()
        pin_report['checkout_head'] = actual
        check(actual == oid, f'checkout pin mismatch: {path}: {actual} != {oid}')
    else:
        print(f'widget pin: {path}: not checked out; checking parent indexed gitlink only')
        check(not args.require_checkouts, f'required submodule not checked out: {path}')
for path, expected in snapshot['sha256'].items():
    report['sha256'][path] = expected
    if path.startswith(java + '/') and not args.java_root:
        continue
    if path == native + '/twidget.cmake':
        continue  # Deliberate standalone client linkage adaptation.
    source_root = args.java_root if path.startswith(java + '/') else root
    actual_path = source_root / path
    check(actual_path.is_file() and hashlib.sha256(actual_path.read_bytes()).hexdigest() == expected,
          f'source differs: {actual_path}')
for name in ('sandbox-bundle.qbc', 'validator-bundle.qbc'):
    check(not (root / assets / 'WidgetJS' / name).exists(), f'obsolete bytecode present: {name}')
for entry in (root / assets / 'manifest.txt').read_text().splitlines():
    digest, name = entry.split(' ', 1)
    actual = hashlib.sha256((root / assets / 'WidgetJS' / name).read_bytes()).hexdigest()
    check(actual == digest, f'bundle manifest digest mismatch: {name}')
check((root / native / 'rust/include/twidget_rust.h').read_bytes() ==
      (root / 'TMessagesProj/jni/prebuild/include/twidget_rust/twidget_rust.h').read_bytes(), 'engine header mismatch')
bridge = (root / native / 'twidget-bridge.cpp').read_text()
types = {'void': 'V', 'long': 'J', 'int': 'I', 'float': 'F', 'double': 'D', 'boolean': 'Z',
         'byte': 'B', 'Object': 'Ljava/lang/Object;'}
def descriptor(typename):
    return '[' + descriptor(typename[:-2]) if typename.endswith('[]') else types[typename]
native_java = ((args.java_root or root) / java / 'WidgetSandboxNative.java').read_text()
methods = {}
for result, name, params in re.findall(r'static native (\w+) (\w+)\s*\((.*?)\);', native_java, re.S):
    parameters = [p.strip().split()[0] for p in params.split(',') if p.strip()]
    methods[name] = '(' + ''.join(map(descriptor, parameters)) + ')' + descriptor(result)
bindings = dict(re.findall(r'BIND\((\w+), "([^"]+)"\)', bridge))
for name, signature in bindings.items():
    check(methods.get(name) == signature, f'JNI registration signature mismatch: {name}: {signature}')
exports = set(re.findall(r'Java_org_telegram_utils_twidget_WidgetSandboxNative_(\w+)', bridge))
check(set(methods) <= exports, f'missing engine JNI functions: {set(methods) - exports}')
report['registered_jni'] = bindings
report['named_jni'] = sorted(exports - set(bindings) - {'name'})
cmake = (root / native / 'twidget.cmake').read_text()
engine = cmake.split('function(twidget_target_sources target)', 1)[1].split('endfunction()', 1)[0]
client = cmake.split('function(twidget_client_sources target)', 1)[1].split('endfunction()', 1)[0]
check('libtwidget_rust.a' in engine and 'libtwidget_client.a' not in engine, 'engine linkage contract')
check('libtwidget_client.a' in client and 'libtwidget_rust.a' not in client, 'client linkage contract')
report['linkage'] = {'libtwidget.so': 'libtwidget_rust.a', 'libtmessages.49.so': 'libtwidget_client.a'}
text = json.dumps(report, indent=2, sort_keys=True) + '\n'
if args.output:
    args.output.write_text(text)
print(f"widget cohort: {len(report['sha256'])} source hashes, {len(bindings)} JNI registrations, {len(report['errors'])} errors")
for error in report['errors']:
    print(error)
raise SystemExit(bool(report['errors']))
