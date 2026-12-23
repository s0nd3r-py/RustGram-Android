package org.telegram.messenger;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipException;

/** Commit only complete downloads. A public basename has no ownership until its path is saved. */
final class DownloadFileCommit {
    private DownloadFileCommit() {}

    private static final class SizeExceededException extends IOException {
        SizeExceededException() { super("Download exceeds expected size"); }
    }

    static boolean hasKnownFile(File target, boolean needsNewName) {
        return !needsNewName && target.isFile();
    }

    // Only the short name selection and rename are serialized across account queues.
    private static synchronized File move(File source, File target, boolean unique) {
        File destination = target;
        if (unique) {
            String name = target.getName();
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            String suffix = dot > 0 ? name.substring(dot) : "";
            for (int i = 1; destination.exists(); i++) {
                destination = new File(target.getParentFile(), base + " (" + i + ")" + suffix);
            }
        }
        return source.renameTo(destination) ? destination : null;
    }

    static File publish(File source, File target, boolean unique, boolean keepSource) throws IOException {
        if (!source.isFile()) throw new IOException("Download source missing");
        if (source.equals(target)) return source;
        if (!keepSource) {
            File moved = move(source, target, unique);
            if (moved != null) return moved;
        }

        // renameTo can fail across volumes. Copy to the target volume before publishing any bytes.
        File staging = File.createTempFile(".rg-", ".part", target.getParentFile());
        boolean committed = false;
        try {
            try (FileInputStream in = new FileInputStream(source)) {
                long size = in.getChannel().size();
                if (copy(in, staging, size) != size) throw new IOException("Incomplete download copy");
            }
            File result = move(staging, target, unique);
            if (result == null) throw new IOException("Cannot publish downloaded file");
            committed = true;
            if (!keepSource) source.delete();
            return result;
        } finally {
            if (!committed) staging.delete();
        }
    }

    // Telegram also serves uncompressed Lottie/SVG. A broken gzip must never become a valid cache hit.
    static File unpackIfNeeded(File source, File unpacked) throws IOException {
        try (FileInputStream raw = new FileInputStream(source)) {
            if (raw.read() != 0x1f || raw.read() != 0x8b) return source;
            raw.getChannel().position(0);
            try (GZIPInputStream gzip = new GZIPInputStream(raw)) {
                copy(gzip, unpacked, 2 * 1024 * 1024);
            }
        } catch (IOException e) {
            if (e instanceof ZipException || e instanceof EOFException || e instanceof SizeExceededException) source.delete();
            unpacked.delete();
            throw e;
        }
        source.delete();
        return unpacked;
    }

    private static long copy(InputStream in, File target, long limit) throws IOException {
        long total = 0;
        try (FileOutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw new SizeExceededException();
                out.write(buffer, 0, count);
            }
            out.getFD().sync();
        }
        return total;
    }
}
