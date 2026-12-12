#!/usr/bin/env python3
"""CI regression for dependencies shared by an R8 host and an unseen API2 module.

Run with JDK 17+: python3 Tools/tests/bot_runtime_linkage.py
Downloads pinned Maven fixtures to a temporary directory, or accepts --r8-jar
and --kotlin-stdlib to reuse CI artifacts. Uses real Kotlin/AndroidX bytecode and
the production host rules and contract. The host JVM covers parent delegation,
shrinking, repackaging and member linkage, not Android dex or native startup.
No Python scripts, bots, credentials or Telegram requests are involved.
"""
import argparse
import io
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
RULES = ROOT / "TMessagesProj/proguard-rules.pro"
CONTRACT = ROOT / "bot_contract/src/main/java/me/s0nd3r/rustgram/botstudio/contract"
BEGIN = "# BEGIN Python runtime shared dependencies"
END = "# END Python runtime shared dependencies"
GOOGLE = "https://dl.google.com/dl/android/maven2"
MAVEN = "https://repo.maven.apache.org/maven2"

# These are standalone fixtures, independent of the Android SDK/Gradle build.
ARTIFACTS = {
    "r8": (f"{GOOGLE}/com/android/tools/r8/8.13.19/r8-8.13.19.jar", False),
    "kotlin": (f"{MAVEN}/org/jetbrains/kotlin/kotlin-stdlib/2.2.0/kotlin-stdlib-2.2.0.jar", False),
    "core": (f"{GOOGLE}/androidx/core/core/1.15.0/core-1.15.0.aar", True),
    "annotation": (f"{GOOGLE}/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar", False),
    "collection": (f"{GOOGLE}/androidx/collection/collection-jvm/1.4.0/collection-jvm-1.4.0.jar", False),
}

HOST = r"""
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collections;
import me.s0nd3r.rustgram.botstudio.contract.*;

public final class RuntimeHost {
    public static void main(String[] args) throws Exception {
        // The module has no bundled dependencies. This is the parent-first
        // topology used by BotModuleManager's DexClassLoader on Android.
        try (URLClassLoader module = new URLClassLoader(
                new URL[]{new File(args[0]).toURI().toURL()}, RuntimeHost.class.getClassLoader())) {
            BotRuntimeProvider provider = (BotRuntimeProvider) module.loadClass(
                    "fixture.DownloadedProvider").getDeclaredConstructor().newInstance();
            if (provider.getClass().getClassLoader() != module) throw new AssertionError("host contains module");
            if (!provider.initialize(new Object(), "module.apk", new File("module/lib"))) {
                throw new AssertionError("shared dependencies failed");
            }
            try {
                provider.initialize(null, "module.apk", new File("module/lib"));
                throw new AssertionError("Intrinsics null check disappeared");
            } catch (NullPointerException expected) { }
            final boolean[] logged = {false};
            BotLogSink sink = new BotLogSink() {
                public void onStdout(String message) { logged[0] = message.equals("fixture"); }
                public void onStderr(String message) { throw new AssertionError(message); }
            };
            BotPipResult result = provider.installPackages(new File("unused"), Collections.emptyList(), sink);
            if (!logged[0] || !result.success || !result.installedPackages.equals(Collections.singletonList("fixture"))) {
                throw new AssertionError("contract callback/result linkage");
            }
            System.out.println("Python API2 shared runtime linkage passed");
        }
    }
}
"""

MODULE = r"""
package fixture;

import java.io.File;
import java.util.List;
import java.util.Map;
import me.s0nd3r.rustgram.botstudio.contract.*;
import kotlin.jvm.internal.Intrinsics;
import kotlin.collections.CollectionsKt;
import androidx.core.util.Preconditions;
import androidx.collection.SimpleArrayMap;

public final class DownloadedProvider implements BotRuntimeProvider {
    public String getLanguageId() { return "fixture"; }
    public String getRuntimeVersion() { return "API2 linkage fixture"; }
    public boolean initialize(Object context, String apk, File libraries) {
        Intrinsics.checkNotNullParameter(context, "hostContext");
        Preconditions.checkNotNull(apk);
        SimpleArrayMap<String, String> map = new SimpleArrayMap<>();
        map.put("apk", apk);
        // Keep dependency names outside the host input: even reflection analysis
        // must not accidentally preserve them in the negative control.
        ClassLoader module = getClass().getClassLoader();
        for (String name : new String[]{"kotlin.jvm.internal.Intrinsics",
                "kotlin.collections.CollectionsKt", "androidx.core.util.Preconditions",
                "androidx.annotation.RequiresApi", "androidx.collection.SimpleArrayMap"}) {
            try {
                if (module.loadClass(name).getClassLoader() != BotRuntimeProvider.class.getClassLoader()) {
                    throw new AssertionError("dependency not shared: " + name);
                }
            } catch (ClassNotFoundException missing) {
                throw new AssertionError(missing);
            }
        }
        return apk.equals(map.get("apk")) && androidx.annotation.RequiresApi.class.isAnnotation();
    }
    public BotPipResult installPackages(File dir, List<String> packages, BotLogSink sink) {
        sink.onStdout("fixture");
        return new BotPipResult(true, CollectionsKt.listOf("fixture"), "fixture");
    }
    public List<String> listInstalledPackages(File dir) { return CollectionsKt.emptyList(); }
    public void requestStop(String botId) { }
    public BotExitResult runScript(String id, File src, File venv, File data, String entry,
            String token, Map<String, String> env, BotLogSink sink, BotExecutionControl control) {
        throw new AssertionError("scripts must not run in this regression");
    }
}
"""


def run(command, *, succeeds=True):
    result = subprocess.run([str(value) for value in command], text=True, capture_output=True)
    if succeeds and result.returncode:
        raise AssertionError(f"Command failed: {' '.join(map(str, command))}\n{result.stdout}\n{result.stderr}")
    return result


def pack_classes(output, *inputs):
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as merged:
        seen = set()
        for source in inputs:
            if source.is_dir():
                entries = ((str(path.relative_to(source)).replace(os.sep, "/"), path.read_bytes())
                           for path in source.rglob("*.class"))
            else:
                with zipfile.ZipFile(source) as archive:
                    entries = [(name, archive.read(name)) for name in archive.namelist()
                               if name.endswith(".class") and not name.startswith("META-INF/")]
            for name, data in entries:
                if name in seen:
                    raise AssertionError(f"Duplicate fixture class: {name}")
                seen.add(name)
                merged.writestr(name, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--r8-jar", type=Path)
    parser.add_argument("--kotlin-stdlib", type=Path)
    args = parser.parse_args()
    java = shutil.which("java")
    javac = shutil.which("javac")
    if not java or not javac:
        parser.error("JDK 17+ java and javac must be on PATH")
    java_home = Path(javac).resolve().parents[1]
    production = RULES.read_text()
    # This control removes ONLY the fix. In particular, keep the production
    # -repackageclasses, -dontoptimize and Intrinsics -assumenosideeffects rules.
    prefix, separator, rest = production.partition(BEGIN)
    _, end, suffix = rest.partition(END)
    if not separator or not end:
        raise AssertionError("Cannot locate Python shared dependency rules")
    before_fix = prefix + suffix
    expected_groups = {"org.jetbrains.kotlin", "androidx.core", "androidx.annotation", "androidx.collection"}
    exclusions = set(re.findall(r"exclude group: '([^']+)'", (ROOT / "feature_bot_python/build.gradle").read_text()))
    if exclusions != expected_groups:
        raise AssertionError(f"Update linkage coverage for runtime exclusions: {exclusions}")

    with tempfile.TemporaryDirectory(prefix="rustgram-bot-linkage-") as directory:
        tmp = Path(directory)
        artifacts = {}
        for name, (url, is_aar) in ARTIFACTS.items():
            supplied = args.r8_jar if name == "r8" else args.kotlin_stdlib if name == "kotlin" else None
            if supplied:
                artifacts[name] = supplied.resolve(strict=True)
                continue
            print(f"Fetching {name} fixture", flush=True)
            with urllib.request.urlopen(url, timeout=60) as response:
                data = response.read()
            if is_aar:
                with zipfile.ZipFile(io.BytesIO(data)) as archive:
                    data = archive.read("classes.jar")
            path = tmp / f"{name}.jar"
            path.write_bytes(data)
            artifacts[name] = path

        host_source = tmp / "RuntimeHost.java"
        host_source.write_text(HOST)
        module_source = tmp / "DownloadedProvider.java"
        module_source.write_text(MODULE)
        classes = tmp / "host-classes"
        classes.mkdir()
        deps = [artifacts[name] for name in ("kotlin", "core", "annotation", "collection")]
        run([javac, "--release", "17", "-d", classes, host_source, *sorted(CONTRACT.glob("*.java"))])
        host_jar = tmp / "host-input.jar"
        pack_classes(host_jar, classes, *deps)
        module_classes = tmp / "module-classes"
        module_classes.mkdir()
        run([javac, "--release", "17", "-cp", host_jar, "-d", module_classes, module_source])
        module_jar = tmp / "downloaded-module.jar"
        pack_classes(module_jar, module_classes)

        fixture_rules = tmp / "fixture.pro"
        # Android SDK types are intentionally absent from this JVM linkage test.
        # It only invokes SDK-independent methods from the real AndroidX jars.
        fixture_rules.write_text("-dontwarn **\n-keep class RuntimeHost { public static void main(java.lang.String[]); }\n")
        for label, rules in (("before", before_fix), ("after", production)):
            config = tmp / f"{label}.pro"
            config.write_text(rules)
            shrunk = tmp / f"host-{label}.jar"
            # Crucially, module_jar is neither input nor library for host R8.
            run([java, "-cp", artifacts["r8"], "com.android.tools.r8.R8", "--release", "--classfile",
                 "--lib", java_home, "--pg-conf", config, "--pg-conf", fixture_rules,
                 "--output", shrunk, host_jar])
            result = run([java, "-cp", shrunk, "RuntimeHost", module_jar], succeeds=label == "after")
            if label == "before":
                if result.returncode == 0 or "NoClassDefFoundError: kotlin/jvm/internal/Intrinsics" not in result.stderr:
                    raise AssertionError(f"Control did not reproduce Build140 Intrinsics failure:\n{result.stdout}\n{result.stderr}")
                print("Control reproduced Build140 missing Intrinsics", flush=True)
            else:
                print(result.stdout.strip(), flush=True)


if __name__ == "__main__":
    main()
