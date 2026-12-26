#!/usr/bin/env python3
"""Keep remote account controls and telemetry out of all application variants."""
from pathlib import Path
import json
import re
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
LIB = ROOT / "TMessagesProj"
JAVA = LIB / "src/main/java"
ANDROID = "{http://schemas.android.com/apk/res/android}"
TOOLS = "{http://schemas.android.com/tools}"

# There must be no listener able to force a restart, terminate the process or
# operate an account in response to another user's chat messages.
removed = re.compile(rb'\b(?:CommandsListener|SamsungDatastore|KotlinFragmentsManager|'
                     rb'allow_CommandsListener|FirebaseAnalyticsHelper|FirebaseCrashlyticsHelper|'
                     rb'TG_BLOCKED_URL|FirebaseUserActions|FirebaseCrashlytics|FirebaseAnalytics)\b')
for directory in [JAVA / 'uz', JAVA / 'me', JAVA / 'org/telegram/messenger', JAVA / 'org/telegram/ui', ROOT / 'variants', ROOT / 'TMessagesProj_App']:
    for source in directory.rglob('*'):
        if source.suffix in {'.java', '.kt'} and 'build' not in source.relative_to(ROOT).parts:
            assert not removed.search(source.read_bytes()), source.relative_to(ROOT)

for source in [ROOT / 'build.gradle', LIB / 'build.gradle', ROOT / 'TMessagesProj_App/build.gradle', *ROOT.glob('variants/*/build.gradle')]:
    assert not re.search(r'firebase[.-](analytics|appindexing|crashlytics)', source.read_text(encoding='utf-8')), source.name

manifests = list((LIB / 'config').glob('*/AndroidManifest*.xml'))
assert len(manifests) >= 5
for source in manifests:
    root = ET.parse(source).getroot()
    meta = {n.get(ANDROID+'name'): n.get(ANDROID+'value') for n in root.findall('application/meta-data')}
    assert meta.get('firebase_analytics_collection_deactivated') == 'true', source
    assert meta.get('firebase_analytics_collection_enabled') == 'false', source
    assert meta.get('google_analytics_adid_collection_enabled') == 'false', source
    permissions = {n.get(ANDROID+'name'): n.get(TOOLS+'node') for n in root.findall('uses-permission')}
    assert permissions.get('com.google.android.gms.permission.AD_ID') == 'remove', source

config = json.loads((ROOT / 'TMessagesProj_App/google-services.json').read_text(encoding='utf-8'))
assert config['project_info']['project_id'] == 'rustgram-8ed6a'
assert config['project_info']['project_number'] == '749788717522'
clients = [c['client_info']['mobilesdk_app_id'] for c in config['client']
           if c['client_info']['android_client_info']['package_name'] == 'me.s0nd3r.rustgram']
assert clients == ['1:749788717522:android:bb146ca8b9a709c3f4280b']
print(f'PASS no remote control or telemetry hooks, pinned production client, {len(manifests)} manifest policies')
