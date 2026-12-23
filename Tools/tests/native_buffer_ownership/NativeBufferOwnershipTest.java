package org.telegram.tgnet;

import java.util.Arrays;

public final class NativeBufferOwnershipTest {
    private static native boolean register();
    private static native int releases();
    private static native void send(int account, long address);
    private static native void applyDns(long address);
    private static native byte[] request();

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void detached(NativeByteBuffer buffer) {
        check(buffer.getAddress() == 0, "released wrapper retained its address");
        check(buffer.buffer == null, "released wrapper retained its borrowed direct view");
        check(buffer.reused, "release did not suppress finalizer reclamation");
    }

    private static void independentLiveBuffers(int size, long reclaimed) {
        long a = NativeByteBuffer.native_getFreeBuffer(size);
        long b = NativeByteBuffer.native_getFreeBuffer(size);
        if (reclaimed != 0) check(a == reclaimed, "native owner was not returned to the pool");
        check(a != b, "pool returned duplicate owners of one address");
        NativeByteBuffer first = NativeByteBuffer.wrap(a);
        NativeByteBuffer second = NativeByteBuffer.wrap(b);
        check(first != second, "wrapper entered the queue twice");
        check(first.getAddress() == a && second.getAddress() == b, "wrap changed a live wrapper");
        first.buffer.put(0, (byte) 17);
        second.buffer.put(0, (byte) 93);
        check(first.buffer.get(0) == 17 && second.buffer.get(0) == 93, "live allocations alias");
        first.reuse();
        second.reuse();
    }

    private static void releaseTwice(int size) throws Throwable {
        NativeByteBuffer buffer = new NativeByteBuffer(size);
        // Allocating constructors intentionally have reused=true. That flag alone
        // must never suppress an explicit release of the live address.
        check(buffer.reused, "allocating-constructor finalizer policy changed");
        long address = buffer.getAddress();
        int before = releases();
        buffer.reuse();
        buffer.reuse();
        buffer.finalize();
        detached(buffer);
        check(releases() == before + 1, "release/finalizer reclaimed the address more than once");
        independentLiveBuffers(size, size == 8 ? address : 0);
    }

    private static void concurrentRelease() throws Exception {
        NativeByteBuffer buffer = new NativeByteBuffer(8);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<Throwable> failure = new java.util.concurrent.atomic.AtomicReference<>();
        Runnable release = () -> {
            try {
                start.await();
                buffer.reuse();
            } catch (Throwable error) { failure.set(error); }
        };
        Thread first = new Thread(release);
        Thread second = new Thread(release);
        first.start();
        second.start();
        start.countDown();
        first.join();
        second.join();
        check(failure.get() == null, "release thread failed: " + failure.get());
        detached(buffer);
        check(releases() == 1, "concurrent releases reclaimed one address twice");
        independentLiveBuffers(8, 0);
    }

    private static void consume(boolean dns) throws Throwable {
        NativeByteBuffer buffer = new NativeByteBuffer(8);
        byte[] expected = {1, 2, 0, 4, 5, 6, 7, 8};
        buffer.writeBytes(expected);
        long address = buffer.detach();
        check(address != 0, "detach lost the native owner");
        detached(buffer);
        check(buffer.detach() == 0, "second detach returned an owner");
        // Both JNI handlers are real, with only the queued sink replaced.
        if (dns) applyDns(address);
        else send(0, address);
        buffer.reuse();
        buffer.finalize();
        check(releases() == 0, "Java reclaimed an address consumed by JNI");
        independentLiveBuffers(8, address);
        check(Arrays.equals(expected, request()), "request payload did not survive pool reuse");
    }

    private static void consumeUpload() throws Throwable {
        byte[] expected = new byte[512 * 1024];
        for (int i = 0; i < expected.length; i++) expected[i] = (byte) (i * 13);
        NativeByteBuffer upload = new NativeByteBuffer(expected.length);
        upload.writeBytes(expected);
        send(0, upload.detach());
        detached(upload);
        upload.reuse();
        upload.finalize();
        check(releases() == 0, "Java reclaimed the uploaded memory after transfer");
        independentLiveBuffers(expected.length, 0);
        check(Arrays.equals(expected, request()), "large upload changed after the native handoff");
    }

    private static void reject(int account) throws Throwable {
        NativeByteBuffer buffer = new NativeByteBuffer(8);
        long address = buffer.detach();
        try {
            send(account, address);
            throw new AssertionError("failed native handoff appeared successful");
        } catch (IllegalStateException expected) {
            detached(buffer);
        }
        check(releases() == 0, "rejected address was released by Java");
        independentLiveBuffers(8, address);
        // A bad submission cannot poison the JNI thread or enqueue a payload.
        NativeByteBuffer valid = new NativeByteBuffer(8);
        valid.writeInt64(42);
        send(0, valid.detach());
        check(request().length == 8, "replacement request did not reach the actor");
    }

    public static void main(String[] args) throws Throwable {
        System.load(args[0]);
        check(register(), "production buffer JNI registration failed");
        switch (args[1]) {
            case "pooled": releaseTwice(8); break;
            case "unpooled": releaseTwice(160001); break;
            case "concurrent-release": concurrentRelease(); break;
            case "consume": consume(false); break;
            case "upload": consumeUpload(); break;
            case "dns": consume(true); break;
            case "rejected": reject(-1); break;
            case "panic": reject(1); break;
            case "finalizer": {
                NativeByteBuffer owned = NativeByteBuffer.wrap(NativeByteBuffer.native_getFreeBuffer(8));
                owned.finalize();
                detached(owned);
                owned.finalize();
                owned.reuse();
                check(releases() == 1, "owned wrapper finalizer did not release exactly once");
                break;
            }
            case "borrowed": {
                long address = NativeByteBuffer.native_getFreeBuffer(8);
                NativeByteBuffer.Borrowed borrowed = NativeByteBuffer.borrow(address);
                try (NativeByteBuffer.Borrowed scope = borrowed) {
                    scope.finalize();
                    scope.reuse();
                    check(scope.detach() == 0, "borrower transferred native ownership");
                    check(releases() == 0 && scope.getAddress() == address,
                        "callback wrapper reclaimed its native owner's borrow");
                    check(scope.getDataSourceType() == TLDataSourceType.NETWORK, "wrong source type");
                }
                detached(borrowed);
                NativeByteBuffer.native_reuse(address); // Native owner ends the synchronous callback.
                borrowed.finalize();
                check(releases() == 1, "borrowed callback wrapper reclaimed native ownership twice");
                break;
            }
            case "calculator": {
                NativeByteBuffer calculator = new NativeByteBuffer(true);
                calculator.writeInt32(1);
                calculator.reuse();
                calculator.reuse();
                calculator.finalize();
                check(calculator.length() == 4 && releases() == 0, "calculator acquired native ownership");
                break;
            }
            default: throw new AssertionError("unknown case " + args[1]);
        }
        System.out.println("PASS " + args[1]);
    }
}
