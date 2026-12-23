#!/usr/bin/env python3
"""CI regression for dependencies shared by an R8 host and an unseen API2 module.

Run with JDK 17+: python3 Tools/tests/bot_runtime_linkage.py
Downloads pinned Maven fixtures to a temporary directory, or accepts --r8-jar
and --kotlin-stdlib to reuse CI artifacts. Uses real Kotlin/AndroidX bytecode and
the production host rules and contract. The host JVM covers parent delegation,
shrinking, repackaging and member linkage, not Android dex or native startup.
No Python scripts, bots, credentials or Telegram requests are involved.

After the release build: --apk-dir TMessagesProj_App/build/outputs/apk
uses only Python's standard library to inspect actual multidex class/method
definitions. It skips the JVM fixture, Java tools and all Maven downloads.
Optional --baseline-apk-dir compares APK/DEX bytes with prior APKs staged under
the same relative filenames (baseline linkage is deliberately not required).
Optional --size-report writes the measurements as JSON for CI artifacts.
--build140-baseline uses recorded ZIP metadata when prior APKs are unavailable.
All baseline deltas compare full revisions, not the isolated keep-rule cost.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import time
import urllib.error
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

KOTLIN_SHA256 = "65d12d85a3b865c160db9147851712a64b10dadd68b22eea22a95bf8a8670dca"


def fixture_bytes(name, url):
    # Only reuse a previously verified Maven Central artifact. Transient 429s
    # during simultaneous Android and host checks should not mask a regression.
    cached = Path.home() / ".cache/rustgram-linkage" / KOTLIN_SHA256
    if name == "kotlin" and cached.is_file():
        data = cached.read_bytes()
        if hashlib.sha256(data).hexdigest() == KOTLIN_SHA256:
            return data
    for attempt in range(4):
        source = url
        if name == "kotlin" and attempt % 2:
            source = url.replace(MAVEN, "https://maven-central.storage-download.googleapis.com/maven2")
        try:
            with urllib.request.urlopen(source, timeout=60) as response:
                data = response.read()
        except urllib.error.HTTPError as error:
            if attempt == 3 or error.code not in {408, 429, 500, 502, 503, 504}:
                raise
        except (urllib.error.URLError, TimeoutError):
            if attempt == 3:
                raise
        else:
            if name == "kotlin":
                if hashlib.sha256(data).hexdigest() != KOTLIN_SHA256:
                    raise AssertionError("Unexpected Kotlin stdlib checksum")
                cached.parent.mkdir(parents=True, exist_ok=True)
                cached.write_bytes(data)
            return data
        time.sleep(2 ** (attempt + 1))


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


# owner, name, parameter descriptors, return descriptor, static (or instance).
# CollectionsKt is a facade: listOf/emptyList are defined in its superclasses.
# Resolution below follows those actual definitions, including across DEX files.
APK_METHODS = (
    ("Lkotlin/jvm/internal/Intrinsics;", "checkNotNullParameter", ("Ljava/lang/Object;", "Ljava/lang/String;"), "V", True),
    ("Lkotlin/collections/CollectionsKt;", "listOf", ("Ljava/lang/Object;",), "Ljava/util/List;", True),
    ("Lkotlin/collections/CollectionsKt;", "emptyList", (), "Ljava/util/List;", True),
    ("Landroidx/core/util/Preconditions;", "checkNotNull", ("Ljava/lang/Object;",), "Ljava/lang/Object;", True),
    ("Landroidx/collection/SimpleArrayMap;", "<init>", (), "V", False),
    ("Landroidx/collection/SimpleArrayMap;", "put", ("Ljava/lang/Object;", "Ljava/lang/Object;"), "Ljava/lang/Object;", False),
    ("Landroidx/annotation/RequiresApi;", "value", (), "I", False),
    ("Lme/s0nd3r/rustgram/botstudio/contract/BotRuntimeProvider;", "initialize",
     ("Ljava/lang/Object;", "Ljava/lang/String;", "Ljava/io/File;"), "Z", False),
)

# Parent session measured these downloaded Build140 artifacts via ZIP metadata.
# These are observations, not limits or estimates of the keep-rule cost.
BUILD140_APK_BYTES = {
    "arm64-v8a": 52_100_163,
    "armeabi-v7a": 50_420_757,
    "universal": 65_204_433,
}
BUILD140_DEX_BYTES = 45_744_012


class DexInventory:
    """Read the DEX tables and encoded definitions needed for linkage checks.

    This is not a bytecode verifier. Every consumed offset/count/index is bounded;
    unsupported endian/header/container formats fail explicitly. Referenced-only
    types and method_ids never count as definitions.
    """

    def __init__(self, data, label):
        self.data, self.label = data, label
        self.strings, self.types = {}, {}
        self.require(len(data) >= 0x70, "truncated header")
        self.require(data[:8] in {b"dex\n035\0", b"dex\n037\0", b"dex\n038\0", b"dex\n039\0", b"dex\n040\0"},
                     "unsupported DEX magic/version (expected standalone DEX 035–040)")
        self.require(self.u32(32) == len(data), "file_size does not match ZIP entry")
        self.require(self.u32(36) == 0x70 and self.u32(40) == 0x12345678, "unsupported header/endian")
        self.string_count, self.string_off = self.table(56, 4)
        self.type_count, self.type_off = self.table(64, 4)
        self.proto_count, self.proto_off = self.table(72, 12)
        self.field_count, _ = self.table(80, 8)
        self.method_count, self.method_off = self.table(88, 8)
        count, offset = self.table(96, 32)
        self.data_size, self.data_off = self.u32(104), self.u32(108)
        self.require(self.data_size > 0 and self.data_off >= 0x70, "invalid data section")
        self.span(self.data_off, self.data_size)
        self.classes = {}
        for index in range(count):
            row = offset + index * 32
            descriptor = self.type(self.u32(row))
            self.require(descriptor not in self.classes, f"duplicate class definition {descriptor}")
            self.classes[descriptor] = row

    def require(self, condition, message):
        if not condition:
            raise AssertionError(f"{self.label}: {message}")

    def span(self, offset, size):
        self.require(0 <= offset <= len(self.data) and 0 <= size <= len(self.data) - offset,
                     f"out-of-bounds offset/size {offset}/{size}")

    def data_span(self, offset, size):
        self.span(offset, size)
        self.require(self.data_off <= offset and offset + size <= self.data_off + self.data_size,
                     f"offset {offset} outside data section")

    def u32(self, offset):
        self.span(offset, 4)
        return struct.unpack_from("<I", self.data, offset)[0]

    def table(self, header, width):
        count, offset = self.u32(header), self.u32(header + 4)
        self.require((count == 0 and offset == 0) or (count > 0 and offset >= 0x70 and offset % 4 == 0),
                     f"invalid table at header {header}")
        self.span(offset, count * width)
        return count, offset

    def uleb(self, offset):
        value = 0
        for shift in range(0, 35, 7):
            self.data_span(offset, 1)
            byte = self.data[offset]
            offset += 1
            self.require(shift < 28 or byte < 16, "ULEB128 overflow")
            value |= (byte & 127) << shift
            if not byte & 128:
                return value, offset
        raise AssertionError(f"{self.label}: unterminated ULEB128")

    def string(self, index):
        self.require(index < self.string_count, f"invalid string index {index}")
        if index not in self.strings:
            offset = self.u32(self.string_off + 4 * index)
            units, start = self.uleb(offset)
            end = self.data.find(b"\0", start, self.data_off + self.data_size)
            self.require(end >= start, "unterminated string_data")
            # DEX modified UTF-8 encodes NUL as C0 80 and surrogate pairs as
            # individual UTF-16 units. All descriptors used here are ASCII.
            text = self.data[start:end].replace(b"\xc0\x80", b"\0").decode("utf-8", "surrogatepass")
            self.require(len(text.encode("utf-16-le", "surrogatepass")) // 2 == units, "wrong UTF-16 string length")
            self.strings[index] = text
        return self.strings[index]

    def type(self, index):
        self.require(index < self.type_count, f"invalid type index {index}")
        if index not in self.types:
            self.types[index] = self.string(self.u32(self.type_off + 4 * index))
        return self.types[index]

    def prototype(self, index):
        self.require(index < self.proto_count, f"invalid prototype index {index}")
        row = self.proto_off + 12 * index
        result, offset = self.type(self.u32(row + 4)), self.u32(row + 8)
        parameters = ()
        if offset:
            self.require(offset % 4 == 0, "unaligned type_list")
            self.data_span(offset, 4)
            count = self.u32(offset)
            self.data_span(offset + 4, count * 2)
            parameters = tuple(self.type(struct.unpack_from("<H", self.data, offset + 4 + 2 * i)[0])
                               for i in range(count))
        return parameters, result

    def definition(self, descriptor):
        row = self.classes[descriptor]
        superclass = self.u32(row + 8)
        parent = None if superclass == 0xffffffff else self.type(superclass)
        offset = self.u32(row + 24)
        methods = {}
        if not offset:
            return parent, methods
        counts = []
        for _ in range(4):
            count, offset = self.uleb(offset)
            counts.append(count)
        for count in counts[:2]:
            self.require(count <= self.field_count, "too many encoded fields")
            index = 0
            for i in range(count):
                delta, offset = self.uleb(offset)
                self.require(i == 0 or delta > 0, "unordered encoded fields")
                index += delta
                self.require(index < self.field_count, "invalid encoded field index")
                _, offset = self.uleb(offset)  # access_flags
        seen = set()
        for count in counts[2:]:
            self.require(count <= self.method_count, "too many encoded methods")
            index = 0
            for i in range(count):
                delta, offset = self.uleb(offset)
                flags, offset = self.uleb(offset)
                code, offset = self.uleb(offset)
                self.require(i == 0 or delta > 0, "unordered encoded methods")
                index += delta
                self.require(index < self.method_count and index not in seen, "invalid/duplicate encoded method index")
                seen.add(index)
                owner, proto, name = struct.unpack_from("<HHI", self.data, self.method_off + 8 * index)
                self.require(self.type(owner) == descriptor, "encoded method belongs to another class")
                if code:
                    self.require(code % 4 == 0, "unaligned code_item")
                    self.data_span(code, 16)
                    self.data_span(code + 16, self.u32(code + 12) * 2)
                key = (self.string(name), *self.prototype(proto))
                self.require(key not in methods, "duplicate method signature")
                methods[key] = (flags, code)
        return parent, methods


def apk_inventory(path, *, linkage):
    classes = {}
    with zipfile.ZipFile(path) as apk:
        dex_entries = [entry for entry in apk.infolist() if re.fullmatch(r"classes(?:[2-9]|[1-9][0-9]+)?\.dex", entry.filename)]
        if not dex_entries:
            raise AssertionError(f"{path}: no root classes*.dex entries")
        sizes = {"apk_bytes": path.stat().st_size,
                 "dex_uncompressed_bytes": sum(entry.file_size for entry in dex_entries),
                 "dex_files": len(dex_entries)}
        native_abis = {entry.filename.split("/")[1] for entry in apk.infolist()
                       if re.fullmatch(r"lib/[^/]+/[^/]+\.so", entry.filename)}
        sizes["native_abis"] = sorted(native_abis)
        # Report even a failing release so CI still exposes its packaging size.
        print(f"{path}: apk_bytes={sizes['apk_bytes']} dex_uncompressed_bytes={sizes['dex_uncompressed_bytes']} "
              f"dex_files={sizes['dex_files']}", flush=True)
        if not linkage:
            return sizes, []
        for entry in dex_entries:
            dex = DexInventory(apk.read(entry), f"{path.name}!{entry.filename}")
            for descriptor in dex.classes:
                if descriptor in classes:
                    raise AssertionError(f"{path}: duplicate class across DEX files: {descriptor}")
                classes[descriptor] = dex

    definitions, errors = {}, []
    for owner, name, parameters, result, is_static in APK_METHODS:
        descriptor, visited, found = owner, set(), False
        while descriptor in classes:
            if descriptor in visited:
                raise AssertionError(f"{path}: cyclic superclass chain for {owner}")
            visited.add(descriptor)
            if descriptor not in definitions:
                definitions[descriptor] = classes[descriptor].definition(descriptor)
            parent, methods = definitions[descriptor]
            method = methods.get((name, parameters, result))
            if method:
                flags, code = method
                # Public plus the expected static/instance ABI, and executable
                # code for concrete methods (annotation/contract methods abstract).
                abstract_api = owner.startswith(("Landroidx/annotation/", "Lme/s0nd3r/rustgram/botstudio/contract/"))
                if flags & 1 and bool(flags & 8) == is_static and (code or (abstract_api and flags & 0x400)):
                    found = True
                    print(f"  defined: {descriptor}->{name}({''.join(parameters)}){result}")
                break
            if name == "<init>":  # constructors are never inherited
                break
            descriptor = parent
        if not found:
            errors.append(f"{owner}->{name}({''.join(parameters)}){result}: missing public "
                          f"{'static' if is_static else 'instance'} definition")
    return sizes, errors


def verify_apks(directory, baseline_directory=None, report=None, build140_baseline=False):
    apks = sorted(directory.rglob("*.apk"))
    if not apks:
        raise AssertionError(f"No APKs found under {directory}")
    measurements, errors = {}, []
    if baseline_directory or build140_baseline:
        print("Baseline deltas compare full revisions; they do not isolate the R8 keep-rule impact.", flush=True)
    for path in apks:
        relative = path.relative_to(directory).as_posix()
        sizes, missing = apk_inventory(path, linkage=True)
        measurements[relative] = sizes
        errors.extend(f"{relative}: {message}" for message in missing)
        previous = None
        if baseline_directory:
            baseline = baseline_directory / relative
            if not baseline.is_file():
                raise AssertionError(f"Baseline APK missing: {baseline} (stage matching relative filenames)")
            previous, _ = apk_inventory(baseline, linkage=False)
            sizes["baseline_source"] = str(baseline)
        elif build140_baseline:
            abis = set(sizes["native_abis"])
            if abis == {"arm64-v8a", "armeabi-v7a"}:
                abi = "universal"
            elif len(abis) == 1 and next(iter(abis)) in BUILD140_APK_BYTES:
                abi = next(iter(abis))
            else:
                raise AssertionError(f"{path}: no Build140 baseline for native ABIs {sorted(abis)}")
            previous = {"apk_bytes": BUILD140_APK_BYTES[abi],
                        "dex_uncompressed_bytes": BUILD140_DEX_BYTES, "dex_files": 7}
            sizes["baseline_source"] = f"Build140 recorded ZIP metadata ({abi})"
        if previous:
            sizes["baseline"] = previous
            sizes["comparison_scope"] = "full revision; does not isolate R8 keep rules"
            sizes["delta_bytes"] = {key: sizes[key] - previous[key]
                                    for key in ("apk_bytes", "dex_uncompressed_bytes")}
            print(f"  size delta vs baseline: {json.dumps(sizes['delta_bytes'], sort_keys=True)}", flush=True)
    if report:
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text(json.dumps(measurements, indent=2, sort_keys=True) + "\n")
    if errors:
        raise AssertionError("Release APK Python runtime linkage failed:\n" + "\n".join(errors))
    print(f"Release APK Python shared dependency definitions passed: {len(apks)} APK(s)")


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
    parser.add_argument("--apk-dir", type=Path, help="Check actual host APK DEX definitions instead of the JVM fixture")
    baseline = parser.add_mutually_exclusive_group()
    baseline.add_argument("--baseline-apk-dir", type=Path, help="Prior APKs with matching relative filenames, for size comparison only")
    baseline.add_argument("--build140-baseline", action="store_true", help="Compare with recorded Build140 ZIP sizes by native ABI")
    parser.add_argument("--size-report", type=Path, help="Write APK mode size measurements as JSON")
    args = parser.parse_args()
    if args.apk_dir:
        if args.r8_jar or args.kotlin_stdlib:
            parser.error("--apk-dir does not use JVM fixture artifacts")
        verify_apks(args.apk_dir, args.baseline_apk_dir, args.size_report, args.build140_baseline)
        return
    if args.baseline_apk_dir or args.build140_baseline or args.size_report:
        parser.error("baseline and --size-report options require --apk-dir")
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
            data = fixture_bytes(name, url)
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
