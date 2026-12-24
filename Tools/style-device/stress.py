#!/usr/bin/env python3
"""Paired runs on a disposable, network-filtered GitHub AVD. Never use a physical device."""
import collections
import json
import os
from pathlib import Path
import re
import statistics
import subprocess
import time

PACKAGE = 'me.s0nd3r.rustgram'
OUT = Path('device-results')
SYNC = '/data/user/0/' + PACKAGE + '/files/style-device'
SAMPLES = []
SERIAL = ''


def adb(*args, timeout=25, check=True, binary=False):
    cmd = ['adb'] + (['-s', SERIAL] if SERIAL else []) + list(args)
    res = subprocess.run(cmd, stdout=subprocess.PIPE, stdin=subprocess.DEVNULL,
                         check=check, timeout=timeout)
    return res.stdout if binary else res.stdout.decode('utf-8', errors='replace').strip()


def sh(command, **kwargs):
    return adb('shell', command, **kwargs)


def require(ok, detail):
    if not ok:
        raise RuntimeError(detail)


def save(name, value):
    (OUT / name).write_text(value + '\n', encoding='utf-8')


def setup():
    global SERIAL
    require(os.environ.get('GITHUB_ACTIONS') == 'true' and
            os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted', 'Hosted Actions only')
    SERIAL = adb('get-serialno')
    require(re.fullmatch('emulator-[0-9]+', SERIAL), 'AVD only')
    require('1' in (sh('getprop ro.kernel.qemu'), sh('getprop ro.boot.qemu')), 'QEMU required')
    require(sh('getprop ro.build.version.sdk') == '36', 'API 36 required')
    abis = sh('getprop ro.product.cpu.abilist').split(',')
    require({'arm64-v8a', 'x86_64'}.issubset(abis), 'ARM translation required')
    for _ in range(3):
        adb('root', check=False)
        adb('wait-for-device')
        if sh('id -u', check=False) == '0':
            break
    require(sh('id -u') == '0', 'Need a fresh Google APIs image with root')
    # Preserve the Pixel 4 layout in dp. The headless runner rasterizes every pixel on CPU.
    geometry = sh('wm size; wm density')
    require('Physical size: 540x1140' in geometry and 'Physical density: 220' in geometry, geometry)
    gpu = sh("dumpsys SurfaceFlinger | grep -m 1 -E 'GLES:|GL_RENDERER'", check=False)
    save('renderer.txt', gpu + '\n' + geometry)
    print(gpu, geometry, flush=True)
    sh('input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard')
    network(False)
    for setting in ('window_animation_scale', 'transition_animation_scale', 'animator_duration_scale'):
        sh(f'settings put global {setting} 1')
        require(float(sh(f'settings get global {setting}')) == 1, 'Animations required')
    sh('settings put secure show_ime_with_hard_keyboard 1')
    save('display.txt', sh('getprop ro.build.fingerprint; wm size; wm density; dumpsys display'))
    print(adb('install', '--abi', 'arm64-v8a', str(APK), timeout=180))
    print(adb('install', 'device-probe/probe.apk', timeout=90))
    for perm in ('READ_CONTACTS', 'POST_NOTIFICATIONS'):
        sh(f'pm grant {PACKAGE} android.permission.{perm}')
    # Only the OS sees the Internet during connectivity transitions. The target UID
    # cannot send any of the local fixtures or contact a real Telegram DC.
    apps = sh('cmd package list packages -U ' + PACKAGE)
    uid = re.search('^package:' + re.escape(PACKAGE) + r' uid:(\d+)$', apps, re.M)[1]
    for tool in ('iptables', 'ip6tables'):
        args = f'! -o lo -m owner --uid-owner {uid} -j REJECT'
        sh(f'{tool} -I OUTPUT 1 {args}')
        sh(f'{tool} -C OUTPUT {args}')
    # Keep boot and cold dex optimisation out of the measured gestures.
    sh(f'cmd package compile -m speed -f {PACKAGE}', timeout=225)
    time.sleep(12)
    for _ in range(20):
        focus = sh('dumpsys window | grep -m1 mCurrentFocus', check=False)
        if 'com.google.android.apps.nexuslauncher' in focus or 'com.android.launcher' in focus:
            break
        if 'Not Responding' in focus or 'Application Error' in focus:
            raise RuntimeError('System dialog before instrumentation: ' + focus)
        time.sleep(1)
    save('startup-window.txt', sh('dumpsys window displays', check=False))
    adb('logcat', '-c')


def network(online):
    sh('cmd connectivity airplane-mode ' + ('disable' if online else 'enable'))
    for radio in ['wifi', 'data']:
        sh(f'svc {radio} ' + ('enable' if online else 'disable'))


def screenshot(name):
    png = adb('exec-out', 'screencap', '-p', binary=True)
    require(png.startswith(b'\x89PNG\r\n\x1a\n') and len(png) > 4096, 'Invalid screen ' + name)
    (OUT / (name + '.png')).write_bytes(png)


def mem(name):
    data = sh(f'dumpsys meminfo {PACKAGE}')
    save(name + '.meminfo', data)
    return {key.lower() + '_kb': int(re.search(f'TOTAL {key}:\\s+(\\d+)', data)[1]) for key in ['PSS', 'RSS']}


def phases(data):
    # API 36's per-window ring also contains frames from before gfxinfo reset.
    # Keep only completed UI frames inside this measurement interval. Durations
    # can overlap across frames; the host's software GPU is not a phone GPU.
    since = int(re.search(r'Stats since:\s*(\d+)ns', data)[1])
    metrics = collections.defaultdict(list)
    for block in data.split('---PROFILEDATA---')[1::2]:
        lines = block.strip().splitlines()
        if not lines:
            continue
        fields = lines[0].rstrip(',').split(',')
        for line in lines[1:]:
            values = line.rstrip(',').split(',')
            if len(values) != len(fields) or not all(s.lstrip('-').isdigit() for s in values):
                continue
            frame = dict(zip(fields, map(int, values)))
            if frame['Flags'] != 0 or frame['IntendedVsync'] < since:
                continue
            start, queued, completed = [frame[k] for k in ('HandleInputStart', 'SyncQueued', 'FrameCompleted')]
            if not 0 < start <= queued <= completed < 2 ** 63 - 1:
                continue
            metrics['ui'].append((queued - start) / 1e6)
            metrics['draw'].append((queued - frame['DrawStart']) / 1e6)
            metrics['render'].append((completed - queued) / 1e6)
            metrics['vsync'].append(frame['FrameInterval'] / 1e6)
    return {f'{name}_p{p}_ms': round(sorted(samples)[(len(samples) * p - 1) // 100], 2)
            for name, samples in metrics.items() for p in (50, 95)}


def collect(name):
    data = sh(f'dumpsys gfxinfo {PACKAGE} framestats')
    save(name + '.gfxinfo', data)
    screenshot(name)
    result = dict(name=name, **mem(name))
    result['frames'] = int(re.search(r'Total frames rendered:\s*(\d+)', data)[1])
    result['janky'] = int(re.search(r'Janky frames:\s*(\d+)', data)[1])
    require(result['frames'] > 0, 'No measured frames for ' + name)
    result['janky_pct'] = round(result['janky'] * 100 / result['frames'], 2)
    for p in [50, 90, 95, 99]:
        result['p%d_ms' % p] = int(re.search(r'%dth percentile:\s*(\d+)ms' % p, data)[1])
    result.update(phases(data))
    SAMPLES.append(result)
    print(result, flush=True)
    save('samples.json', json.dumps(SAMPLES, indent=2))


def summarize():
    rows = collections.defaultdict(list)
    for sample in SAMPLES:
        rows[sample['name'].rsplit('-', 1)[0]].append(sample)
    summary = {}
    for k, samples in rows.items():
        summary[k] = {key: statistics.median(s[key] for s in samples) for key in samples[0] if key != 'name' and all(key in s for s in samples)}
        summary[k]['runs'] = len(samples)
    save('median.json', json.dumps(summary, indent=2))
    return summary


def drive(event):
    op, name, *coords = event.split()
    require(re.fullmatch('[a-z0-9-]{1,68}', name) and op in
            ('snapshot', 'start', 'end', 'memory', 'offline', 'online', 'tap'), event)
    if op == 'tap':
        require(len(coords) == 2 and all(re.fullmatch(r'[0-9]{1,4}', c) for c in coords), event)
        x, y = map(int, coords)
        require(0 < x < 540 and 0 < y < 1140 and (name.startswith('profile-control-')
                or name == 'theme-unified-select'), event)
        focus = sh('dumpsys window windows | grep -m1 mCurrentFocus', check=False)
        if not focus:
            focus = sh('dumpsys window | grep -m1 mCurrentFocus', check=False)
        require(PACKAGE in focus, 'Wrong input window: ' + focus)
        sh(f'input touchscreen tap {x} {y}')
        time.sleep(.25)
    else:
        require(not coords, event)
    if op == 'start':
        sh(f'dumpsys gfxinfo {PACKAGE} reset')
    if op in ('offline', 'online'):
        network(op == 'online')
        time.sleep(2)
        save(name + '.network', '\n'.join(l for l in sh('dumpsys connectivity').splitlines()
                                        if 'Active default network' in l or 'NetworkAgentInfo{' in l))
    elif op == 'memory':
        save(name + '.json', json.dumps(mem(name)))
    elif op == 'snapshot':
        screenshot(name)
        if name == 'dialogs-initial':
            # Exercise the real adb input path in addition to the timed, deterministic MOVE sequences.
            for _ in range(2):
                sh('input touchscreen swipe 346 880 346 300 320; input touchscreen swipe 346 300 346 880 320')
            time.sleep(1)
            screenshot('dialogs-adb')
    if op == 'end':
        time.sleep(.7)
        collect(name)
    sh(f'touch {SYNC}/ack-{op}-{name}')


def logs(uid):
    args = ['logcat', '-d', '-v', 'threadtime']
    # Only app diagnostics and process-specific system errors from the empty AVD.
    owned = adb(*args, '--uid=' + uid, check=False).splitlines() if uid else []
    system = [l for l in adb(*args, check=False).splitlines() if PACKAGE in l and
              re.search(r'ANR in|Fatal signal|has died|FATAL EXCEPTION', l)]
    diagnostic = re.compile(r'FATAL EXCEPTION|ANR in|NullPointerException|JNI|RUST_BACKTRACE|ffi_guard|firebase|panicked at|Fatal signal|UnsatisfiedLinkError|AndroidRuntime|StyleProbe|\b[A-Za-z]+Exception\b', re.I)
    hits = [l[:750] for l in owned + system if diagnostic.search(l)]
    save('filtered-logcat.txt', '\n'.join(hits))
    repeated = collections.Counter(re.sub(r'\b\d+\b', '#', l[32:160]) for l in hits)
    save('log-counts.json', json.dumps(repeated.most_common(40), indent=2))
    return [l for l in hits if re.search(r'FATAL EXCEPTION|ANR in|Fatal signal \d+|JNI DETECTED ERROR|panicked at|RUST_BACKTRACE|ffi_guard.*panic', l)]


def measure_startup(uid):
    # Isolate launch timing from the seeded UI scenarios and leave the UID offline.
    require(sh(f'pm clear --user 0 {PACKAGE}') == 'Success', 'Unable to clear AVD fixture')
    for tool in ('iptables', 'ip6tables'):
        sh(f'{tool} -C OUTPUT ! -o lo -m owner --uid-owner {uid} -j REJECT')
    for perm in ('READ_CONTACTS', 'POST_NOTIFICATIONS'):
        sh(f'pm grant {PACKAGE} android.permission.{perm}')
    sh(f'cmd package compile -m speed -f {PACKAGE}', timeout=225)
    component = PACKAGE + '/org.telegram.ui.LaunchActivity'
    samples = []
    adb('logcat', '-c')
    try:
        for index in range(6):
            sh('input keyevent KEYCODE_HOME')
            output = sh(f'am start -W -S --user 0 -a android.intent.action.MAIN '
                        f'-c android.intent.category.LAUNCHER -n {component}', timeout=60, check=False)
            save(f'startup-{index}.txt', output)
            fields = dict(re.findall(r'^([A-Za-z]+):[ \t]*([^\r\n]+)', output, re.M))
            fields = {key: value.strip() for key, value in fields.items()}
            total = fields.get('TotalTime', '')
            require(fields.get('Status') == 'ok' and fields.get('LaunchState') == 'COLD' and
                    fields.get('Activity', '').startswith(PACKAGE + '/') and
                    re.fullmatch(r'[1-9][0-9]*', total), f'No cold launch sample in startup-{index}.txt')
            samples.append(int(total))
            time.sleep(3)
    finally:
        events = adb('logcat', '-d', '-b', 'events', '-s', 'am_crash', 'am_anr', check=False)
        failures = [line for line in events.splitlines() if PACKAGE in line]
        save('startup-crashes-anrs.txt', '\n'.join(failures))
    require(not failures, 'Crash or ANR during startup')
    save('startup.json', json.dumps({
        'metric': 'Android am start -W TotalTime (time to initial display)',
        'fixture': 'signed out, firewalled AVD, compiled with speed after clearing data',
        'first_launch_after_clear_ms': samples[0],
        'subsequent_cold_launch_ms': samples[1:],
        'subsequent_median_ms': statistics.median(samples[1:]),
    }, indent=2))


def run():
    setup()
    uid = re.search('^package:' + re.escape(PACKAGE) + r' uid:(\d+)$',
                    sh('cmd package list packages -U ' + PACKAGE), re.M)[1]
    out = OUT / 'instrumentation.txt'
    baseline = json.loads((OUT / 'build.json').read_text())['head_branch'] == 'codex/avd-baseline'
    if not baseline:
        (OUT / 'theme-unified-scrolled.png').unlink(missing_ok=True)
    with out.open('w') as stream:
        proc = subprocess.Popen(['adb', '-s', SERIAL, 'shell', 'am', 'instrument', '-w', '-r', '--abi',
                                 'arm64-v8a', '-e', 'stress', '1', '-e', 'baseline',
                                 '1' if baseline else '0',
                             PACKAGE + '.styledevice/.StyleProbe'],
                                stdin=subprocess.DEVNULL, stdout=stream, stderr=subprocess.STDOUT)
        last = None
        started = time.monotonic()
        try:
            while proc.poll() is None:
                time.sleep(.25)
                event = sh(f'if [ -f {SYNC}/ready ]; then cat {SYNC}/ready; fi')
                if event and event != last:
                    print('AVD', event, flush=True)
                    drive(event)
                    last = event
                    started = time.monotonic()
                require(time.monotonic() - started < 150, 'No progress after ' + str(last))
            require(proc.returncode == 0 and 'probe=stress-passed' in out.read_text(), 'Instrumentation failed')
        finally:
            if proc.poll() is None:
                proc.terminate()
                proc.wait(timeout=15)
            print(out.read_text()[-3500:])
            if 'probe=stress-passed' not in out.read_text():
                save('failure-focus.txt', sh('dumpsys window displays; dumpsys cpuinfo', check=False))
                save('last-anr.txt', sh('dumpsys activity lastanr', check=False))
                save('failure-system.txt', sh('dumpsys activity lastanr; logcat -d -b events -s am_anr am_crash', check=False))
                screenshot('failure')
            failures = logs(uid)
            totals = summarize()
    require(not failures, 'Crash, ANR or native failure in filtered-logcat.txt')
    for stage in ['dialogs', 'chat', 'settings', 'themes', 'switch', 'radius', 'profile']:
        require(totals.get(stage, {}).get('runs') == 3, 'Incomplete ' + stage)
    require((OUT / 'before.json').exists() and (OUT / 'after.json').exists(), 'Missing memory snapshots')
    if not baseline:
        require((OUT / 'theme-unified-scrolled.png').is_file(), 'Missing unified theme carousel screenshot')
    measure_startup(uid)


if __name__ == '__main__':
    root = OUT
    order = [(root, Path('device-probe/app.apk'))]
    if (root / 'candidate-first.txt').exists():
        first = (root / 'candidate-first.txt').read_text().strip() == 'true'
        order.insert(1 if first else 0, (root / 'baseline', Path('device-probe/base.apk')))
    failed = []
    for index, (OUT, APK) in enumerate(order):
        if index:
            network(False)
            for package in (PACKAGE + '.styledevice', PACKAGE):
                require(adb('uninstall', package, timeout=90) == 'Success', 'Unable to reset ' + package)
            sh('input keyevent KEYCODE_HOME')
        SAMPLES.clear()
        save('order.txt', str(index))
        try:
            run()
        except Exception as error:
            # Never proceed beyond an incomplete emulator or offline setup.
            if not (OUT / 'after.json').is_file():
                raise
            failed.append(error)
    if failed:
        raise RuntimeError(f'{len(failed)} AVD run(s) failed after measurements') from failed[0]
