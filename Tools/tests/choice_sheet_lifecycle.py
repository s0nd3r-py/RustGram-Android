#!/usr/bin/env python3
"""Parse StyleKit and execute its extracted choice lifecycle with a suspended sheet hide."""
import argparse
import glob
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--compiler-classpath", required=True)
parser.add_argument("--stdlib", required=True)
args = parser.parse_args()
source_path = (Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java"
               / "me/s0nd3r/rustgram/design/StyleKit.kt")
source = source_path.read_text()
start = source.index("{", source.index("internal fun Choices(")) + 1
lifecycle = source[start:source.index("    val choices: @Composable", start)]
# The executable extraction covers callback ordering; check its actual UI entry points too.
assert "ModalBottomSheet(onDismissRequest = sheetDismiss, sheetState = requireNotNull(sheetState)" in source
assert "TextButton(onClick = if (materialSheet) requestDismiss else dismiss," in source
assert "onDismissRequest = requestDismiss, onDismissFinished = finish" in source

syntax = r'''
import java.nio.file.*;
import org.jetbrains.kotlin.com.intellij.openapi.Disposable;
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer;
import org.jetbrains.kotlin.com.intellij.psi.PsiErrorElement;
import org.jetbrains.kotlin.com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles;
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment;
import org.jetbrains.kotlin.config.CompilerConfiguration;
import org.jetbrains.kotlin.psi.KtPsiFactory;
class ChoiceSyntax {
 public static void main(String[] args) throws Exception {
  Disposable disposable = Disposer.newDisposable();
  try {
   var environment = KotlinCoreEnvironment.createForProduction(disposable,
       new CompilerConfiguration(), EnvironmentConfigFiles.JVM_CONFIG_FILES);
   var file = new KtPsiFactory(environment.getProject()).createFile("StyleKit.kt", Files.readString(Path.of(args[0])));
   var errors = PsiTreeUtil.collectElementsOfType(file, PsiErrorElement.class);
   for (var error : errors) System.err.println(error.getErrorDescription() + " at " + error.getTextOffset());
   if (!errors.isEmpty()) System.exit(1);
   System.out.println("PASS full StyleKit.kt Kotlin syntax (PSI; no Android/Compose symbol resolution)");
  } finally { Disposer.dispose(disposable); }
 }
}
'''

harness = r'''
import kotlin.coroutines.*
import kotlin.reflect.KProperty
import kotlinx.coroutines.CancellationException

private const val MATERIAL_STYLE = 3
private class State<T>(var value: T)
private operator fun <T> State<T>.getValue(owner: Any?, property: KProperty<*>) = value
private operator fun <T> State<T>.setValue(owner: Any?, property: KProperty<*>, next: T) { value = next }
private fun <T> mutableStateOf(value: T) = State(value)
private class Sheet {
 var isVisible = true
 var hides = 0
 var continuation: Continuation<Unit>? = null
 suspend fun hide() {
  hides++
  if (!isVisible) return
  suspendCoroutine<Unit> { check(continuation == null); continuation = it }
 }
 fun complete() {
  isVisible = false
  val saved = checkNotNull(continuation)
  continuation = null
  saved.resume(Unit)
 }
 fun interrupt() {
  val saved = checkNotNull(continuation)
  continuation = null
  saved.resumeWithException(CancellationException("gesture or host disposal"))
 }
}
private data class Actions(val select: (Int) -> Unit, val cancel: () -> Unit,
                           val nativeDismiss: () -> Unit, val finish: () -> Unit)
private class Probe(val style: Int, val sheet: Boolean) {
 val fakeSheet = Sheet()
 val events = mutableListOf<String>()
 val slots = mutableListOf<Any?>()
 var cursor = 0
 var effect: (suspend () -> Unit)? = null
 var cancellations = 0
 @Suppress("UNCHECKED_CAST")
 fun <T> remember(create: () -> T): T {
  val index = cursor++
  if (index == slots.size) slots.add(create())
  return slots[index] as T
 }
 fun rememberModalBottomSheetState() = remember { fakeSheet }
 fun LaunchedEffect(vararg keys: Any?, block: suspend () -> Unit) { effect = block }
 fun compose(): Actions {
  cursor = 0
  val dismiss: () -> Unit = { events.add("dismiss") }
  val choose: (Int) -> Unit = { events.add("choose:$it") }
''' + lifecycle + r'''
  return Actions(select, requestDismiss, sheetDismiss, finish)
 }
 fun runEffect() {
  checkNotNull(effect).startCoroutine(object : Continuation<Unit> {
   override val context = EmptyCoroutineContext
   override fun resumeWith(result: Result<Unit>) {
    result.exceptionOrNull()?.let {
     if (it is CancellationException) cancellations++ else throw it
    }
   }
  })
 }
 fun recomposeAndRun() { compose(); runEffect() }
}
fun main() {
 val selected = Probe(3, true)
 val first = selected.compose()
 first.select(2); first.select(7); first.cancel()
 check(selected.events.isEmpty())
 selected.recomposeAndRun()
 check(selected.fakeSheet.hides == 1 && selected.events.isEmpty())
 selected.fakeSheet.complete()
 first.finish(); first.finish()
 check(selected.events == listOf("choose:2"))
 println("PASS selection waits for hide; repeated selection/cancel/completion delivers the first action once")

 val cancel = Probe(3, true)
 val cancelActions = cancel.compose()
 cancelActions.cancel(); cancelActions.cancel(); cancelActions.select(1)
 cancel.recomposeAndRun()
 check(cancel.events.isEmpty())
 cancel.fakeSheet.complete()
 check(cancel.events == listOf("dismiss"))
 println("PASS Cancel waits for hide and never selects an item")

 // Material calls onDismissRequest after its native gesture/scrim/back hide finishes.
 for (reason in listOf("gesture", "scrim", "back")) {
  val native = Probe(3, true)
  val actions = native.compose()
  native.fakeSheet.isVisible = false
  actions.nativeDismiss(); actions.nativeDismiss()
  native.recomposeAndRun()
  actions.finish()
  check(native.events == listOf("dismiss")) { reason }
 }
 println("PASS already-hidden native gesture/scrim/back dismissal completes once")

 val interrupted = Probe(3, true)
 interrupted.compose().select(4)
 interrupted.recomposeAndRun()
 interrupted.fakeSheet.interrupt()
 check(interrupted.events.isEmpty() && interrupted.cancellations == 1)
 val retry = interrupted.compose()
 interrupted.runEffect()
 check(interrupted.fakeSheet.hides == 1)
 retry.select(5)
 interrupted.recomposeAndRun()
 check(interrupted.events.isEmpty())
 interrupted.fakeSheet.complete()
 check(interrupted.events == listOf("choose:5"))
 println("PASS cancelled hide discards the pending choice and allows a fresh request")

 val cancelledByGesture = Probe(3, true)
 cancelledByGesture.compose().select(9)
 cancelledByGesture.recomposeAndRun()
 cancelledByGesture.fakeSheet.interrupt()
 val afterGesture = cancelledByGesture.compose()
 cancelledByGesture.fakeSheet.isVisible = false
 afterGesture.nativeDismiss()
 cancelledByGesture.recomposeAndRun()
 check(cancelledByGesture.events == listOf("dismiss"))
 println("PASS gesture interruption followed by native dismissal never applies the cancelled choice")

 val racing = Probe(3, true)
 val racingActions = racing.compose()
 racingActions.select(1)
 racing.recomposeAndRun()
 racing.fakeSheet.isVisible = false
 racingActions.nativeDismiss()
 racing.fakeSheet.interrupt()
 racingActions.nativeDismiss(); racingActions.select(7); racingActions.cancel()
 racing.recomposeAndRun()
 racingActions.finish()
 check(racing.events == listOf("choose:1"))
 println("PASS native hide completion racing coroutine interruption cannot strand the host or duplicate delivery")

 for (sheet in listOf(false, true)) {
  val miuix = Probe(1, sheet)
  val actions = miuix.compose()
  actions.select(3)
  miuix.recomposeAndRun()
  check(miuix.events.isEmpty() && miuix.fakeSheet.hides == 0)
  actions.finish(); actions.finish()
  check(miuix.events == listOf("choose:3"))
 }
 val dialog = Probe(3, false)
 dialog.compose().select(6)
 check(dialog.events == listOf("choose:6"))
 val legacy = Probe(2, true)
 legacy.compose().select(8)
 check(legacy.events == listOf("choose:8"))
 println("PASS existing MIUIX finish callback and non-sheet/legacy selection paths preserved")
}
'''

expanded_compiler = [path for entry in args.compiler_classpath.split(os.pathsep)
                      for path in (glob.glob(entry) if "*" in entry else [entry])]
# Gradle embeds a relocated compiler; the standalone Kotlin distribution does not.
compiler_classes = set()
for path in expanded_compiler:
    if Path(path).is_file() and zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as archive:
            compiler_classes.update(archive.namelist())
if "org/jetbrains/kotlin/com/intellij/openapi/Disposable.class" not in compiler_classes:
    assert "com/intellij/openapi/Disposable.class" in compiler_classes, "Compiler classpath lacks IntelliJ Disposable"
    syntax = syntax.replace("org.jetbrains.kotlin.com.intellij.", "com.intellij.")
compile_classpath = os.pathsep.join([args.stdlib, *[path for path in expanded_compiler
    if Path(path).name.startswith(("kotlinx-coroutines-core-", "annotations-"))]])
with tempfile.TemporaryDirectory(prefix="rustgram-choice-sheet-") as directory:
    tmp = Path(directory)
    (tmp / "ChoiceSyntax.java").write_text(syntax)
    (tmp / "ChoiceLifecycle.kt").write_text(harness)
    runtime = os.pathsep.join((directory, args.stdlib, args.compiler_classpath))
    commands = [
        ("syntax checker javac", ["javac", "-proc:none", "-cp", args.compiler_classpath, "-d", directory,
                                  str(tmp / "ChoiceSyntax.java")]),
        ("full Kotlin syntax", ["java", "-cp", runtime, "ChoiceSyntax", str(source_path)]),
        ("production lifecycle kotlinc", ["java", "-Dorg.fusesource.jansi.Ansi.disable=true", "-cp", args.compiler_classpath,
            "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-nowarn",
            "-classpath", compile_classpath, "-jvm-target", "17", "-d", directory,
            str(tmp / "ChoiceLifecycle.kt")]),
        ("suspended lifecycle regression", ["java", "-cp", runtime, "ChoiceLifecycleKt"]),
    ]
    for label, command in commands:
        result = subprocess.run(command)
        print(f"{label} exit={result.returncode}", flush=True)
        result.check_returncode()
