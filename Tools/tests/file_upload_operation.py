"""Compile the production upload state machine with host-side SDK doubles."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'TMessagesProj/src/main/java/org/telegram/messenger'
with TemporaryDirectory() as tmp:
    production = Path(tmp) / 'FileUploadOperation.java'
    original = (SOURCE / production.name).read_text(encoding='utf-8')
    production.write_text('\n'.join(line for line in original.splitlines()
                                    if not line.startswith(('import android.', 'import org.telegram.', 'import uz.'))),
                          encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, production, SOURCE / 'UploadPartPlan.java',
         Path(__file__).with_name('FileUploadOperationTest.java')], check=True)
    run(['java', '-ea', '-Xmx384m', '-cp', tmp, 'org.telegram.messenger.FileUploadOperationTest', tmp], check=True)
