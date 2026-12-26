package me.s0nd3r.rustgram.plugins;

import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;

import java.io.IOException;
import java.io.InputStream;

/** A single plugin per isolated UID. No ApplicationLoader startup or access to the host's data. */
public class PluginRuntimeService extends Service {
    static final int MAX_SOURCE = 2 * 1024 * 1024;
    static final int MAX_PACKET = 128 * 1024;
    private static final Runnable TERMINATE = () -> Process.killProcess(Process.myPid());
    private final Handler main = new Handler(Looper.getMainLooper());
    private Handler worker;
    private boolean ready;

    // Pre-29 does not have bindIsolatedService(instanceName). Each slot is a distinct service/UID.
    public static final class SlotB extends PluginRuntimeService {}
    public static final class SlotC extends PluginRuntimeService {}
    public static final class SlotD extends PluginRuntimeService {}

    private static native int initialize(String path);
    private static native byte[] execute(byte[] request, byte[] source);

    @Override public void onCreate() {
        super.onCreate();
        int appId = Process.myUid() % 100000;
        if (Build.VERSION.SDK_INT >= 28 ? !Process.isIsolated() : appId < 99000) {
            throw new IllegalStateException("Expected isolated plugin process");
        }
        HandlerThread thread = new HandlerThread("PluginInterpreter", Process.THREAD_PRIORITY_BACKGROUND);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    private final IPluginRuntime.Stub binder = new IPluginRuntime.Stub() {
        @Override public void prepare(IPluginResult result) {
            worker.post(() -> bootstrap(result));
        }

        @Override public void execute(byte[] request, ParcelFileDescriptor source, IPluginResult result) {
            worker.post(() -> runPlugin(request, source, result));
        }
    };

    // No plugin, descriptor or untrusted input reaches the interpreter during cold startup.
    private void bootstrap(IPluginResult result) {
        main.postDelayed(TERMINATE, 13000);
        int status = 10;
        try {
            if (!ready) {
                System.loadLibrary("rgplugins");
                status = initialize(getApplicationInfo().sourceDir + "/assets/rgpython");
                ready = status == 0;
            } else {
                status = 0;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Do not return linker diagnostics or paths.
        } finally {
            main.removeCallbacks(TERMINATE);
        }
        try {
            result.complete(new byte[]{(byte) status});
        } catch (RemoteException ignored) {
            main.post(TERMINATE);
        }
    }

    private static byte[] readSource(ParcelFileDescriptor fd) throws IOException {
        long size = fd.getStatSize();
        if (size < 1 || size > MAX_SOURCE) throw new IOException("Plugin size");
        try (InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            byte[] source = new byte[(int) size];
            for (int off = 0; off < source.length;) {
                int n = input.read(source, off, source.length - off);
                if (n <= 0) throw new IOException("Incomplete plugin");
                off += n;
            }
            return source;
        }
    }

    private void runPlugin(byte[] request, ParcelFileDescriptor source, IPluginResult result) {
        main.postDelayed(TERMINATE, 7000);
        byte[] response = null;
        int failure = 9;
        try (ParcelFileDescriptor fd = source) {
            if (request != null && request.length > 0 && request.length <= MAX_PACKET) {
                byte[] code = fd == null ? null : readSource(fd);
                if (ready) {
                    failure = 11;
                    response = execute(request, code);
                }
            }
        } catch (IOException | RuntimeException | LinkageError ignored) {
            // The broker disables this instance. Never send plugin exception text or stacks to logcat.
        } finally {
            main.removeCallbacks(TERMINATE);
        }
        try {
            // A one-byte response is reserved for fixed bootstrap diagnostics. Valid replies are JSON objects.
            result.complete(response != null ? response : new byte[]{(byte) failure});
        } catch (RemoteException ignored) {
            main.post(TERMINATE);
        }
    }

    @Override public IBinder onBind(Intent intent) { return binder; }
    @Override public boolean onUnbind(Intent intent) {
        // Also works while the interpreter is busy or a plugin is not cooperating with unload.
        TERMINATE.run();
        return false;
    }
}
