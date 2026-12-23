package me.s0nd3r.rustgram.plugins;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** A single serial worker owns this connection. Binder callbacks only signal the worker. */
public final class PluginBridge implements ServiceConnection, AutoCloseable {
    private static final AtomicLong INSTANCES = new AtomicLong();
    private static final Class<?>[] SLOTS = { PluginRuntimeService.class, PluginRuntimeService.SlotB.class,
            PluginRuntimeService.SlotC.class, PluginRuntimeService.SlotD.class };
    private final Context context;
    private final CountDownLatch connected = new CountDownLatch(1);
    private final AtomicReference<Result> pending = new AtomicReference<>();
    private final Runnable onDeath;
    private volatile IPluginRuntime service;
    private volatile boolean closed;
    private boolean bound;

    private PluginBridge(Context context, Runnable onDeath) {
        this.context = context.getApplicationContext();
        this.onDeath = onDeath;
    }

    private static void checkThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Plugin IPC on UI thread");
    }

    public static PluginBridge open(Context context, int slot, Runnable onDeath) throws IOException {
        checkThread();
        PluginBridge bridge = new PluginBridge(context, onDeath);
        int flags = Context.BIND_AUTO_CREATE | Context.BIND_NOT_FOREGROUND;
        boolean started = false;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                Intent intent = new Intent(bridge.context, PluginRuntimeService.class);
                String name = "plugin" + INSTANCES.incrementAndGet();
                bridge.bound = bridge.context.bindIsolatedService(intent, flags, name, Runnable::run, bridge);
            } else {
                if (slot < 0 || slot >= SLOTS.length) throw new IOException("No isolated process available");
                bridge.bound = bridge.context.bindService(new Intent(bridge.context, SLOTS[slot]), bridge, flags);
            }
            if (!bridge.bound || !bridge.connected.await(5000, TimeUnit.MILLISECONDS) || bridge.service == null) {
                throw new IOException("Plugin service unavailable");
            }
            bridge.prepare();
            started = true;
            return bridge;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            if (!started) bridge.close();
        }
    }

    private void prepare() throws InterruptedException, IOException {
        Result result = new Result();
        pending.set(result);
        try {
            IPluginRuntime runtime = service;
            if (runtime == null) throw new IOException("Disconnected before startup");
            runtime.prepare(result);
            if (!result.done.await(12000, TimeUnit.MILLISECONDS)) throw new IOException("Interpreter startup timed out");
            if (result.value == null || result.value.length != 1) throw new IOException("Interpreter disconnected");
            if (result.value[0] != 0) throw new IOException("Interpreter startup stage " + (result.value[0] & 255));
        } catch (RemoteException e) {
            throw new IOException(e);
        } finally {
            pending.compareAndSet(result, null);
        }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (!closed && connected.getCount() != 0) service = IPluginRuntime.Stub.asInterface(binder);
        connected.countDown();
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        service = null;
        connected.countDown();
        Result result = pending.getAndSet(null);
        if (result != null) result.done.countDown();
        if (!closed && onDeath != null) onDeath.run();
    }

    @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
    @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }

    @Override public void close() {
        closed = true;
        service = null;
        if (bound) {
            bound = false;
            try { context.unbindService(this); } catch (IllegalArgumentException ignored) { }
        }
    }

    private final class Result extends IPluginResult.Stub {
        final CountDownLatch done = new CountDownLatch(1);
        byte[] value;

        @Override public void complete(byte[] response) {
            if (!pending.compareAndSet(this, null)) return;
            if (response != null && response.length <= PluginRuntimeService.MAX_PACKET) value = response;
            done.countDown();
        }
    }

    public JSONObject call(JSONObject request, File source, long timeoutMs) throws IOException, JSONException {
        checkThread();
        byte[] packet = request.toString().getBytes(StandardCharsets.UTF_8);
        if (packet.length > PluginRuntimeService.MAX_PACKET) throw new IOException("Request too large");
        Result result = new Result();
        if (!pending.compareAndSet(null, result)) throw new IOException("Busy service");
        try (ParcelFileDescriptor fd = source == null ? null :
                ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)) {
            IPluginRuntime runtime = service;
            if (closed || runtime == null) throw new IOException("Disconnected");
            runtime.execute(packet, fd, result);
            if (!result.done.await(timeoutMs, TimeUnit.MILLISECONDS)) throw new IOException("Plugin timed out");
            if (result.value == null) throw new IOException("Plugin process disconnected or invalid packet");
            if (result.value.length == 1) throw new IOException("Plugin runtime stage " + (result.value[0] & 255));
            return decode(result.value);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (RemoteException e) {
            throw new IOException(e);
        } finally {
            pending.compareAndSet(result, null);
        }
    }

    // Treat even a response from our own interpreter as untrusted. JSONObject(String) has no depth bound.
    static JSONObject decode(byte[] bytes) throws IOException, JSONException {
        return decode(bytes, false);
    }

    static JSONObject decode(byte[] bytes, boolean pack) throws IOException, JSONException {
        try (JsonReader in = new JsonReader(new InputStreamReader(new ByteArrayInputStream(bytes),
                StandardCharsets.UTF_8.newDecoder()))) {
            Object value = read(in, 0, pack);
            if (!(value instanceof JSONObject) || in.peek() != JsonToken.END_DOCUMENT) throw new IOException("Reply");
            return (JSONObject) value;
        }
    }

    private static Object read(JsonReader in, int depth, boolean pack) throws IOException, JSONException {
        if (depth > 14) throw new IOException("Reply too deep");
        switch (in.peek()) {
            case BEGIN_OBJECT:
                in.beginObject();
                JSONObject object = new JSONObject();
                while (in.hasNext()) {
                    String key = in.nextName();
                    if (key.length() > 128 || object.has(key) || object.length() >= (pack && depth == 1 ? IconPackZip.MAX_ENTRIES : 256)) throw new IOException("Key");
                    object.put(key, read(in, depth + 1, pack && depth == 0 && key.equals("icons")));
                }
                in.endObject();
                return object;
            case BEGIN_ARRAY:
                in.beginArray();
                JSONArray array = new JSONArray();
                while (in.hasNext()) {
                    if (array.length() >= 512) throw new IOException("Array");
                    array.put(read(in, depth + 1, false));
                }
                in.endArray();
                return array;
            case NULL: in.nextNull(); return JSONObject.NULL;
            case BOOLEAN: return in.nextBoolean();
            case STRING: return in.nextString();
            case NUMBER:
                String number = in.nextString();
                try { return Long.parseLong(number); } catch (NumberFormatException ignored) { }
                double value = Double.parseDouble(number);
                if (Double.isFinite(value)) return value;
                // fall through
            default: throw new IOException("Malformed plugin response");
        }
    }
}
