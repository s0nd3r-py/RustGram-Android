#!/usr/bin/env python3
"""Verify the actual isolated static archive exposes exactly the pinned twc C ABI."""
import argparse
import json
from pathlib import Path
import re
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('archive', type=Path)
parser.add_argument('--nm', required=True)
parser.add_argument('--header', required=True, type=Path)
parser.add_argument('--output', type=Path)
args = parser.parse_args()
expected = set(re.findall(r'\b(twc_\w+)\s*\(', args.header.read_text()))
actual = set(subprocess.check_output([
    args.nm, '--defined-only', '--extern-only', '--just-symbol-name', str(args.archive)
], text=True).splitlines())
# llvm-nm prints an archive-member heading followed by that member's symbols.
actual = {name.strip() for name in actual if name.strip() and not name.endswith(':')}
errors = []
if not expected:
    errors.append('no expected C ABI symbols in header')
if actual != expected:
    errors.append(f'global definitions differ: missing={sorted(expected - actual)}, leaked={sorted(actual - expected)}')
members = subprocess.check_output([str(Path(args.nm).with_name('llvm-ar')), 't', str(args.archive)], text=True).splitlines()
if members != ['twidget_client.o']:
    errors.append(f'expected a single prelinked object, found {members}')
report = {'archive': str(args.archive), 'members': members, 'defined_globals': sorted(actual), 'errors': errors}
if args.output:
    args.output.write_text(json.dumps(report, indent=2) + '\n')
print(json.dumps(report, indent=2))
raise SystemExit(bool(errors))
