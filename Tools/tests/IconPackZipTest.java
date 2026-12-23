package me.s0nd3r.rustgram.plugins;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class IconPackZipTest {
    private static final byte[] META = "{\"packId\":\"sea\"}".getBytes(StandardCharsets.UTF_8);

    private static byte[] pack(String name, byte[] bytes, byte[] meta, int extras) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            if (meta != null) {
                zip.putNextEntry(new ZipEntry("metadata.json"));
                zip.write(meta);
                zip.closeEntry();
            }
            zip.putNextEntry(new ZipEntry("drawable/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(name));
            zip.write(bytes);
            zip.closeEntry();
            for (int i = 0; i < extras; i++) {
                zip.putNextEntry(new ZipEntry("extra/" + i));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static void reject(byte[] bytes) throws IOException {
        try {
            IconPackZip.metadata(bytes);
            throw new AssertionError("Invalid pack accepted");
        } catch (IOException expected) {
            // Rejection must be an ordinary import error, never a process failure.
        }
    }

    public static void main(String[] args) throws Exception {
        byte[] icon = {1, 4, 9};
        byte[] ok = pack("drawable/plane.webp", icon, META, 2);
        assert Arrays.equals(META, IconPackZip.metadata(ok));
        ArrayList<String> chosen = new ArrayList<>();
        IconPackZip.scan(ok, new IconPackZip.Visitor() {
            public boolean wants(String path) { return path.endsWith(".webp"); }
            public void accept(String path, byte[] data) {
                assert Arrays.equals(icon, data);
                chosen.add(path);
            }
        });
        assert chosen.size() == 1 && chosen.get(0).equals("drawable/plane.webp");
        for (String path : new String[]{"drawable", "../s", "./icon", "a/b/../c", "/icons", "d//d", "a\\s", "a:c", "d\rs"}) {
            reject(pack(path, icon, META, 0));
        }
        reject(pack("i", icon, null, 0));
        reject(pack("i", icon, new byte[0], 0));
        reject(pack("i", icon, new byte[IconPackZip.MAX_METADATA + 1], 0));
        reject(pack("i", icon, META, IconPackZip.MAX_ENTRIES - 2));
        reject(pack("i", new byte[1024 * 1024], META, 0));
        reject(new byte[IconPackZip.MAX_BYTES + 1]);
        reject(Arrays.copyOf(ok, 35));
        System.out.println("Icon pack archive limits and selective reads passed");
    }
}
