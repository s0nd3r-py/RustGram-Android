#!/usr/bin/env python3
"""CI-only JDK 17 fixtures: python3 Tools/tests/android_dependency_compat.py

Uses Python's standard library, javac/java/keytool and checksum-pinned Maven
JARs/AARs in RUNNER_TEMP. No app/Gradle/Rust build, bots, tokens, messages, app data,
public TLS endpoints, permissive trust managers, or vulnerability payloads.

Rhino 1.7.15 is the retained API-24 production baseline. 1.9.3 is a HOST-ONLY
candidate: upstream's Android integration requires API 26. These fixtures model
the interpreted ES6/javaToJS/Function.call boundary, not the production Kotlin
runtime or Android's D8/R8/ART behavior. OkHttp 5.4.0 uses its JVM variant, not
the Android trust provider. Android AAR metadata also gates minCompileSdk against
both consumers; 5.5.1 is metadata-only and remains blocked by 37 > 36.
See the dependency audit's maintenance amendment.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import io
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import urllib.error
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
MAVEN = "https://repo.maven.apache.org/maven2/"
SDK_CONSUMERS = ("TMessagesProj/build.gradle", "TMessagesProj_App/build.gradle")
AAR_METADATA = "META-INF/com/android/build/gradle/aar-metadata.properties"
# JVM POM minimum: Kotlin 2.1.21; Android variant minimum: 2.2.21.
# Exercise the current project's 2.3.21 stdlib without changing its plugin or
# Python API2 retention rules. This is not the resolved Android dependency graph.
ARTIFACTS = {
    "rhino-baseline": (
        "org/mozilla/rhino/1.7.15/rhino-1.7.15.jar",
        "2427fdcbc149ca0a25ccfbb7c71b01f39ad42708773a47816cd2342861766b63",
    ),
    "rhino-candidate": (
        "org/mozilla/rhino/1.9.3/rhino-1.9.3.jar",
        "9c10e8b14d3bc777093d115dd2899b05e831d810efc8bd00aaa55f7812d0fb8f",
    ),
    "okhttp": (
        "com/squareup/okhttp3/okhttp-jvm/5.4.0/okhttp-jvm-5.4.0.jar",
        "b15e605ca0a4b12c62ea7f657dad413c236c947e875854767349cdbe20df473c",
    ),
    "okhttp-android": (
        "com/squareup/okhttp3/okhttp-android/5.4.0/okhttp-android-5.4.0.aar",
        "0e9cbf6c7c373a5f0b0cde7f773185eb69b485faa19f76bcfab3310badbda901",
    ),
    "okhttp-android-candidate": (
        "com/squareup/okhttp3/okhttp-android/5.5.1/okhttp-android-5.5.1.aar",
        "ce00fd7751cf7e4f28ba73a0287b3cc0c62b8b83f038e428592eeef189513ee1",
    ),
    "okio": (
        "com/squareup/okio/okio-jvm/3.17.0/okio-jvm-3.17.0.jar",
        "3b13dcc3e1573047c2d507fc4f7fcb0bb0cbcd9d395da21d20e09406e2cd6a73",
    ),
    "kotlin": (
        "org/jetbrains/kotlin/kotlin-stdlib/2.3.21/kotlin-stdlib-2.3.21.jar",
        "6f64eac736db9434dd6925b4a518b9d1d17177652320c37916cf9ba3ce7d7d7a",
    ),
    "annotations": (
        "org/jetbrains/annotations/13.0/annotations-13.0.jar",
        "ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478",
    ),
}

FIXTURE = r'''
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.InputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.JavaScriptException;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.WrappedException;

public final class AndroidDependencyCompat {
    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static final class Bridge {
        public final List<Function> timers = new ArrayList<>();
        public String echo(String text) { return text; }
        public int scheduleTimer(Function fn, double delay, boolean repeat) {
            check(delay == 10 && !repeat, "bridge argument conversion");
            timers.add(fn);
            return timers.size();
        }
        public void fail() { throw new IllegalStateException("bridge-fixture"); }
    }

    private static void rhino() {
        check(Context.getCurrentContext() == null, "context leaked into fixture");
        Context cx = Context.enter();
        try {
            // Same call forms as JsBotRuntime.kt. In 1.9.3 the deprecated
            // optimization setter forwards to interpreted mode.
            cx.setOptimizationLevel(-1);
            cx.setLanguageVersion(Context.VERSION_ES6);
            check(cx.getOptimizationLevel() == -1, "interpreter disabled");
            Scriptable scope = cx.initStandardObjects();
            Bridge bridge = new Bridge();
            ScriptableObject.putProperty(scope, "__rg_bridge", Context.javaToJS(bridge, scope));
            Object value = cx.evaluateString(scope, """
                (function() {
                    const values = [1, 2, 3];
                    let total = values.map(x => x * 2).reduce((a, b) => a + b, 0);
                    return JSON.stringify({total: total, text: String(__rg_bridge.echo('fixture ✓'))});
                })()
                """, "normal-es6.js", 1, null);
            check(Context.toString(value).equals("{\"total\":12,\"text\":\"fixture ✓\"}"), "ES6/JSON/bridge");

            // In-memory CommonJS scope using requireFile's module/exports
            // shape and prototype, without loading any actual bot scripts.
            Scriptable moduleScope = cx.newObject(scope);
            moduleScope.setPrototype(scope);
            Scriptable module = cx.newObject(moduleScope);
            Scriptable exports = cx.newObject(moduleScope);
            ScriptableObject.putProperty(module, "exports", exports);
            ScriptableObject.putProperty(moduleScope, "module", module);
            ScriptableObject.putProperty(moduleScope, "exports", exports);
            cx.evaluateString(moduleScope, "exports.answer = x => x + 2;", "module.js", 1, null);
            Function answer = (Function) ScriptableObject.getProperty(exports, "answer");
            check(Context.toNumber(answer.call(cx, moduleScope, exports, new Object[]{40})) == 42, "module callback");

            cx.evaluateString(scope, """
                var fired = [];
                function setTimeout(fn, ms) { return __rg_bridge.scheduleTimer(fn, ms || 0, false); }
                setTimeout(function() { fired.push('first'); }, 10);
                setTimeout(function() { throw new Error('callback-fixture'); }, 10);
                setTimeout(function() { fired.push('last'); }, 10);
                """, "timers.js", 1, null);
            int callbackErrors = 0;
            check(bridge.timers.size() == 3, "Function conversion/scheduling");
            for (Function fn : bridge.timers) {
                try {
                    fn.call(cx, scope, scope, Context.emptyArgs);
                } catch (RhinoException expected) {
                    check(expected.getMessage().contains("callback-fixture"), "unexpected callback error");
                    callbackErrors++;
                }
            }
            check(callbackErrors == 1, "callback exception boundary");
            check(Context.toString(cx.evaluateString(scope, "fired.join(',')", "after-callback.js", 1, null))
                    .equals("first,last"), "callback recovery");
            try {
                cx.evaluateString(scope, "__rg_bridge.fail()", "bridge-error.js", 1, null);
                throw new AssertionError("Java bridge exception swallowed");
            } catch (WrappedException expected) {
                check(expected.getWrappedException() instanceof IllegalStateException, "bridge cause type");
                check(expected.getWrappedException().getMessage().equals("bridge-fixture"), "bridge cause message");
            }
            try {
                cx.evaluateString(scope, "throw new Error('script-fixture')", "script-error.js", 1, null);
                throw new AssertionError("JavaScript exception swallowed");
            } catch (JavaScriptException expected) {
                check(Context.toString(expected.getValue()).contains("script-fixture"), "JavaScript error value");
            }
            check(Context.toNumber(cx.evaluateString(scope, "6 * 7", "recovery.js", 1, null)) == 42,
                    "context unusable after normal errors");
            check(Context.getCurrentContext() == cx, "context nesting leaked");
        } finally {
            Context.exit();
        }
        check(Context.getCurrentContext() == null, "context exit leaked");
        System.out.println("PASS Rhino interpreted ES6, module, bridge, callback and exception boundaries");
    }

    private static OkHttpClient.Builder clientBuilder() {
        return new OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(host -> {
                    if (!host.equals("127.0.0.1") && !host.equals("fixture.invalid")) {
                        throw new UnknownHostException("Fixture permits loopback only");
                    }
                    return Collections.singletonList(InetAddress.getByName("127.0.0.1"));
                })
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .callTimeout(5, TimeUnit.SECONDS);
    }

    private static void responseBody(Response response, String expected) throws IOException {
        check(response.isSuccessful() && response.code() == 200, "HTTP status");
        check(response.handshake() != null && !response.handshake().peerCertificates().isEmpty(), "TLS handshake");
        check(response.body().string().equals(expected), "HTTP body");
    }

    private static boolean certificateCause(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException) return true;
        }
        return false;
    }

    private static void okhttp(Path keystore) throws Exception {
        char[] password = "fixture-only".toCharArray();
        KeyStore serverKeys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(keystore)) { serverKeys.load(input, password); }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(serverKeys, password);
        SSLContext serverTls = SSLContext.getInstance("TLS");
        serverTls.init(keys.getKeyManagers(), null, null);
        KeyStore trustedCertificate = KeyStore.getInstance(KeyStore.getDefaultType());
        trustedCertificate.load(null, null);
        trustedCertificate.setCertificateEntry("loopback", serverKeys.getCertificate("loopback"));
        TrustManagerFactory trusts = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trusts.init(trustedCertificate);
        X509TrustManager trust = null;
        for (TrustManager manager : trusts.getTrustManagers()) {
            if (manager instanceof X509TrustManager) trust = (X509TrustManager) manager;
        }
        check(trust != null, "fixture X509 trust manager missing");
        SSLContext clientTls = SSLContext.getInstance("TLS");
        clientTls.init(null, new TrustManager[]{trust}, null);

        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService serverThreads = Executors.newFixedThreadPool(2, task -> {
            Thread thread = new Thread(task, "dependency-fixture-https");
            thread.setDaemon(true);
            return thread;
        });
        OkHttpClient untrusted = clientBuilder().build();
        OkHttpClient client = clientBuilder().sslSocketFactory(clientTls.getSocketFactory(), trust).build();
        try {
            server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
            server.setExecutor(serverThreads);
            server.createContext("/echo", exchange -> {
                try {
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    if (body.length == 0) body = "fixture".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } finally { exchange.close(); }
            });
            server.createContext("/redirect", exchange -> {
                try {
                    exchange.getResponseHeaders().set("Location", "/echo");
                    exchange.sendResponseHeaders(302, -1);
                } finally { exchange.close(); }
            });
            server.start();
            int port = server.getAddress().getPort();
            String base = "https://127.0.0.1:" + port;
            Request get = new Request.Builder().url(base + "/echo").header("X-Fixture", "normal").build();
            try (Response ignored = untrusted.newCall(get).execute()) {
                throw new AssertionError("Default trust accepted a private self-signed certificate");
            } catch (SSLHandshakeException expected) {
                check(certificateCause(expected), "TLS failed for a reason other than certificate trust");
            }
            try (Response response = client.newCall(new Request.Builder().url(base + "/echo")
                    .post(RequestBody.create("{\"fixture\":true}", MediaType.get("application/json; charset=utf-8")))
                    .build()).execute()) {
                responseBody(response, "{\"fixture\":true}");
            }
            try (Response response = client.newCall(new Request.Builder().url(base + "/redirect").build()).execute()) {
                responseBody(response, "fixture");
                check(response.priorResponse() != null, "redirect public API");
            }
            try (Response ignored = client.newCall(new Request.Builder()
                    .url("https://fixture.invalid:" + port + "/echo").build()).execute()) {
                throw new AssertionError("Hostname mismatch accepted");
            } catch (SSLPeerUnverifiedException expected) {
                check(expected.getMessage().contains("fixture.invalid"), "hostname diagnostic");
            }
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Throwable> callbackError = new AtomicReference<>();
            Call asynchronous = client.newCall(get);
            asynchronous.enqueue(new Callback() {
                public void onFailure(Call call, IOException failure) {
                    callbackError.set(failure);
                    done.countDown();
                }
                public void onResponse(Call call, Response response) {
                    try (response) { responseBody(response, "fixture"); }
                    catch (Throwable failure) { callbackError.set(failure); }
                    finally { done.countDown(); }
                }
            });
            if (!done.await(10, TimeUnit.SECONDS)) {
                asynchronous.cancel();
                throw new AssertionError("HTTP callback timed out");
            }
            if (callbackError.get() != null) throw new AssertionError("HTTP callback", callbackError.get());
            Call canceled = client.newCall(get);
            canceled.cancel();
            check(canceled.isCanceled(), "Call cancellation state");
            try (Response ignored = canceled.execute()) {
                throw new AssertionError("Canceled call executed");
            } catch (IOException expected) {
                check(expected.getMessage().contains("Canceled"), "unexpected cancellation failure");
            }
            System.out.println("PASS OkHttp public API, loopback TLS trust/hostname, redirects, callbacks and cancellation");
        } finally {
            server.stop(0);
            serverThreads.shutdownNow();
            for (OkHttpClient close : new OkHttpClient[]{client, untrusted}) {
                close.connectionPool().evictAll();
                close.dispatcher().executorService().shutdownNow();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        rhino();
        if (args.length == 1) okhttp(Path.of(args[0]));
    }
}
'''


def download(directory: Path, name: str) -> tuple[str, Path]:
    artifact, expected = ARTIFACTS[name]
    def fetch(base: str) -> bytes:
        request = urllib.request.Request(base + artifact, headers={"User-Agent": "RustGram-CI-dependency-fixture/1"})
        with urllib.request.urlopen(request, timeout=25) as response:
            return response.read(8 * 1024 * 1024 + 1)

    try:
        data = fetch(MAVEN)
    except urllib.error.HTTPError as error:
        if error.code not in (429, 500, 502, 503, 504):
            raise
        print(f"Maven Central HTTP {error.code}, using Google mirror for {name}")
        data = fetch("https://maven-central.storage-download.googleapis.com/maven2/")
    if len(data) > 8 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != expected:
        raise RuntimeError(f"Fixture size/checksum mismatch: {artifact}")
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for entry in archive.namelist():
            if entry.endswith(".class") and not entry.startswith("META-INF/versions/"):
                major = struct.unpack(">H", archive.read(entry)[6:8])[0]
                if major > 61:
                    raise RuntimeError(f"Fixture exceeds Java 17: {artifact}!{entry}: {major}")
    path = directory / Path(artifact).name
    path.write_bytes(data)
    return name, path


def min_compile_sdk(aar: Path) -> int:
    with zipfile.ZipFile(aar) as archive:
        metadata = archive.read(AAR_METADATA).decode("utf-8")
    values = re.findall(r"^minCompileSdk=([0-9]+)\s*$", metadata, re.MULTILINE)
    if len(values) != 1:
        raise RuntimeError(f"Expected one numeric minCompileSdk in {aar.name}")
    return int(values[0])


def verify_android_metadata(artifacts: dict[str, Path], compile_sdks: dict[str, int]) -> None:
    production_required = min_compile_sdk(artifacts["okhttp-android"])
    if production_required != 36:
        raise RuntimeError("Review the pinned OkHttp 5.4.0 Android minCompileSdk")
    for consumer, compile_sdk in compile_sdks.items():
        if production_required > compile_sdk:
            raise RuntimeError(
                f"OkHttp 5.4.0 minCompileSdk {production_required} > {consumer} compileSdk {compile_sdk}"
            )
        print(f"PASS Android metadata: OkHttp 5.4.0 requires {production_required} <= {consumer} {compile_sdk}", flush=True)

    # Metadata-only negative candidate: no 5.5.1 code is compiled or promoted.
    candidate_required = min_compile_sdk(artifacts["okhttp-android-candidate"])
    if candidate_required != 37 or set(compile_sdks.values()) != {36}:
        raise RuntimeError("Review the expected OkHttp 5.5.1 compileSdk blocker: 37 > 36")
    for consumer, compile_sdk in compile_sdks.items():
        if candidate_required <= compile_sdk:
            raise RuntimeError(f"Expected OkHttp 5.5.1 metadata rejection for {consumer}")
        print(
            f"EXPECTED BLOCKER: OkHttp 5.5.1 minCompileSdk {candidate_required} > {consumer} {compile_sdk}; unpromoted",
            flush=True,
        )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.parse_args()
    if os.environ.get("CI", "").lower() not in {"1", "true"}:
        parser.error("CI-only fixture; run from the JDK-17 CI verification job")
    for tool in ("javac", "java", "keytool"):
        if shutil.which(tool) is None:
            parser.error(f"JDK 17 tool not found: {tool}")
    for tool in ("java", "javac"):
        version = subprocess.run(
            [tool, "-version"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, check=True, timeout=10,
        ).stdout
        if re.search(r'^(?:java|openjdk|javac)(?: version)? "?17(?:[.\s"])', version, re.MULTILINE) is None:
            parser.error(f"JDK 17 required for this fixture: {version.strip()}")
    gradle = (ROOT / "TMessagesProj/build.gradle").read_text()
    for coordinate in ("org.mozilla:rhino:1.7.15", "com.squareup.okhttp3:okhttp:5.4.0"):
        if re.search(r"implementation\s+['\"]" + re.escape(coordinate) + r"['\"]", gradle) is None:
            parser.error(f"Declaration drift: {coordinate}; review fixture pins and Android compatibility")
    if re.search(r"minSdkVersion\s+24\b", gradle) is None or "JavaVersion.VERSION_17" not in gradle:
        parser.error("Review fixtures after changing the Java 17 / minSdk 24 configuration")
    compile_sdks = {}
    for consumer in SDK_CONSUMERS:
        values = re.findall(
            r"^\s*compileSdk(?:Version)?\s+(?:=\s*)?([0-9]+)\s*$",
            (ROOT / consumer).read_text(), re.MULTILINE,
        )
        if len(values) != 1:
            parser.error(f"Expected one literal compileSdk in {consumer}; review the metadata gate")
        compile_sdks[consumer] = int(values[0])

    with tempfile.TemporaryDirectory(prefix="rustgram-dependency-compat-", dir=os.environ.get("RUNNER_TEMP")) as temporary:
        directory = Path(temporary)
        with ThreadPoolExecutor(max_workers=4) as downloads:
            artifacts = dict(downloads.map(lambda name: download(directory, name), ARTIFACTS))
        verify_android_metadata(artifacts, compile_sdks)
        source = directory / "AndroidDependencyCompat.java"
        source.write_text(FIXTURE, encoding="utf-8")
        classes = directory / "classes"
        classes.mkdir()

        def classpath(rhino: str) -> str:
            entries = [classes, artifacts[rhino]] + [artifacts[n] for n in ("okhttp", "okio", "kotlin", "annotations")]
            return os.pathsep.join(map(str, entries))

        subprocess.run([
            "javac", "--release", "17", "--add-modules", "jdk.httpserver", "-encoding", "UTF-8",
            "-cp", classpath("rhino-baseline"), "-d", str(classes), str(source),
        ], check=True, timeout=40)
        keystore = directory / "loopback.p12"
        subprocess.run([
            "keytool", "-genkeypair", "-alias", "loopback", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "2", "-dname", "CN=RustGram loopback fixture", "-ext", "SAN=ip:127.0.0.1",
            "-storetype", "PKCS12", "-keystore", str(keystore), "-storepass", "fixture-only",
            "-keypass", "fixture-only", "-noprompt",
        ], check=True, timeout=25)
        for rhino in ("rhino-baseline", "rhino-candidate"):
            label = (
                "production Rhino 1.7.15 + OkHttp 5.4.0 / Okio 3.17.0"
                if rhino == "rhino-baseline" else "Rhino 1.9.3 host candidate; Android API-24 promotion blocked"
            )
            print(f"JVM fixture: {label}", flush=True)
            subprocess.run([
                "java", "--add-modules", "jdk.httpserver", "-cp", classpath(rhino),
                "AndroidDependencyCompat", *([str(keystore)] if rhino == "rhino-baseline" else []),
            ], check=True, timeout=45)
    print("JVM fixtures passed; Android release shrinking and ART/TLS-provider verification remain CI/device gates.")


if __name__ == "__main__":
    main()
