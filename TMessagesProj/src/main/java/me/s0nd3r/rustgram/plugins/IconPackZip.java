package me.s0nd3r.rustgram.plugins;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** The ExteraGram .icons format is a ZIP with a root metadata.json. Never extract paths. */
public final class IconPackZip {
    private IconPackZip() {}
    public static final int MAX_BYTES = 24 * 1024 * 1024;
    static final int MAX_METADATA = 256 * 1024;
    static final int MAX_ENTRIES = 3000;
    private static final int MAX_UNPACKED = 100 * 1024 * 1024;
    private static final int MAX_ENTRY = 10 * 1024 * 1024;
    private static final int MAX_RATIO = 250;

    interface Visitor {
        boolean wants(String path);
        void accept(String path, byte[] content) throws IOException;
    }

    static boolean validName(String name) {
        if (name.isEmpty() || name.length() > 512 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0) return false;
        for (int i = 0; i < name.length(); i++) if (Character.isISOControl(name.charAt(i))) return false;
        for (String component : name.split("/", -1)) {
            if (component.isEmpty() || component.equals(".") || component.equals("..")) return false;
        }
        return true;
    }

    static void scan(byte[] archive, Visitor visitor) throws IOException {
        if (archive.length > MAX_BYTES) throw new IOException("Archive is too large");
        HashSet<String> entries = new HashSet<>();
        byte[] buffer = new byte[16384];
        int total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String path = e.getName();
                boolean directory = e.isDirectory();
                if (directory) path = path.substring(0, path.length() - 1);
                if (!validName(path) || !entries.add(path) || entries.size() > MAX_ENTRIES) {
                    throw new IOException("Invalid archive structure");
                }
                int limit = directory ? 0 : path.equals("metadata.json") ? MAX_METADATA : MAX_ENTRY;
                if (e.getSize() > limit) throw new IOException("Oversized entry");
                boolean keep = !directory && visitor.wants(path);
                ByteArrayOutputStream bytes = keep ? new ByteArrayOutputStream() : null;
                int size = 0;
                for (int n; (n = zip.read(buffer)) != -1; ) {
                    size += n;
                    total += n;
                    if (size > limit || total > MAX_UNPACKED) throw new IOException("Expanded data limit");
                    if (keep) bytes.write(buffer, 0, n);
                }
                // Some ZIPs carry sizes and CRC only in the trailing data descriptor.
                if (size > 0 && (e.getCompressedSize() <= 0 || size > MAX_RATIO * e.getCompressedSize())) {
                    throw new IOException("Compression limit");
                }
                if (keep) visitor.accept(path, bytes.toByteArray());
            }
        }
        if (!entries.contains("metadata.json")) throw new IOException("No metadata");
    }

    static byte[] metadata(byte[] archive) throws IOException {
        final byte[][] result = new byte[1][];
        scan(archive, new Visitor() {
            public boolean wants(String name) { return name.equals("metadata.json"); }
            public void accept(String path, byte[] content) { result[0] = content; }
        });
        if (result[0] == null || result[0].length == 0) throw new IOException("Missing metadata");
        return result[0];
    }
}
