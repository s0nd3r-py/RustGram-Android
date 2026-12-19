package android.system;

import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;

// Real host files and atomic moves; no emulated in-memory installation algorithm.
public final class Os {
    private static final IdentityHashMap<FileDescriptor, Path> paths = new IdentityHashMap<>();
    public static final ArrayList<String> events = new ArrayList<>();
    public static int crashAt = -1;
    public static String failRename;
    public static boolean corruptInstalled;

    public static void reset() {
        events.clear();
        crashAt = -1;
        failRename = null;
        corruptInstalled = false;
    }

    public static void boundary(String event) {
        int index = events.size();
        events.add(event);
        if (index == crashAt) Runtime.getRuntime().halt(86);
    }

    public static FileDescriptor open(String name, int flags, int mode) throws IOException {
        if (flags != OsConstants.O_RDONLY) throw new IOException("unexpected recovery open flags");
        Path path = Path.of(name);
        if (!Files.exists(path)) throw new IOException("missing sync path " + path);
        FileDescriptor descriptor = new FileDescriptor();
        paths.put(descriptor, path);
        return descriptor;
    }

    public static StructStat fstat(FileDescriptor descriptor) throws IOException {
        Path path = paths.get(descriptor);
        if (path == null) throw new IOException("closed descriptor");
        return new StructStat(Files.isDirectory(path) ? 0040000 : 0100000);
    }

    public static int openDescriptorCount() { return paths.size(); }

    public static void fsync(FileDescriptor descriptor) throws IOException {
        Path path = paths.get(descriptor);
        String name = Files.isDirectory(path) ? path.getFileName() + "/" : path.getFileName().toString();
        boundary("before-sync:" + name);
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.force(true);
        }
        boundary("after-sync:" + name);
    }

    public static void close(FileDescriptor descriptor) { paths.remove(descriptor); }

    public static void rename(String from, String to) throws IOException {
        Path source = Path.of(from);
        Path target = Path.of(to);
        String event = source.getFileName() + "->" + target.getFileName();
        boundary("before-rename:" + event);
        if (event.equals(failRename)) {
            failRename = null;
            throw new IOException("injected rename failure " + event);
        }
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        if (corruptInstalled && source.getFileName().toString().equals("cache4.db.recover")) {
            Files.writeString(target, "injected installed corruption");
        }
        boundary("after-rename:" + event);
    }

    public static void remove(String name) throws IOException {
        Path path = Path.of(name);
        boundary("before-remove:" + path.getFileName());
        Files.delete(path);
        boundary("after-remove:" + path.getFileName());
    }
}
