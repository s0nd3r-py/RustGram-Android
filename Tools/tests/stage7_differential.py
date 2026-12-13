"""After cargo test, exercise both fallback and the real JNI ABI on the host JVM."""
from pathlib import Path
from subprocess import check_output, run
from tempfile import TemporaryDirectory
from stage_jni import build_jni

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / 'TMessagesProj/src/main/java'
TESTS = ROOT / 'Tools/tests'
with TemporaryDirectory() as temp:
    build_jni(temp, ROOT / 'rustgram-core/src/layout_charts_stage.rs')
    run(['javac', '-d', temp, JAVA / 'org/telegram/utils/pip/MosaicLayout.java',
         JAVA / 'me/s0nd3r/rustgram/core/RustLayoutChartsBridge.java',
         TESTS / 'Stage7MosaicGolden.java'], check=True)
    expected = (ROOT / 'rustgram-core/src/stage7_mosaic_golden.tsv').read_bytes()
    for mode in ([], ['--direct'], ['--loaded']):
        actual = check_output(['java', '-Xcheck:jni', f'-Djava.library.path={temp}', '-cp', temp, 'Stage7MosaicGolden', *mode])
        if actual != expected:
            raise AssertionError(f'Mosaic output differs in mode {mode}')
        print(f'{len(actual.splitlines())} matching mosaics ({mode})')
