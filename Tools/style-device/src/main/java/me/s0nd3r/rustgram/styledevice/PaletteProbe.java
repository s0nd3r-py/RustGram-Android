package me.s0nd3r.rustgram.styledevice;

import android.app.Instrumentation;
import android.graphics.Color;
import android.os.SystemClock;
import android.util.SparseIntArray;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/** Check the release APK's real color maps, including UniFFI, off the frame-measurement path.
 * Maps use a private scratch table. No global theme changes, disk writes or animation waits. */
final class PaletteProbe {
    private static final String DESIGN = "me.s0nd3r.rustgram.design.";
    private final Class<?> theme;
    private final Method between, selectionMark;
    private final HashMap<String, Integer> keys = new HashMap<>();
    private final SparseIntArray table = new SparseIntArray(640);
    private String current;
    private double minimum = Double.POSITIVE_INFINITY;
    private int texts, outlines;

    private PaletteProbe(ClassLoader loader) throws Exception {
        theme = loader.loadClass("org.telegram.ui.ActionBar.Theme");
        Class<?> line = loader.loadClass(DESIGN + "ThemeHairline");
        between = line.getMethod("between", int.class, int.class);
        selectionMark = line.getMethod("selectionMark", int.class, int.class, int.class);
    }

    static void run(Instrumentation probe, Consumer<String> mark) throws Exception {
        long start = SystemClock.elapsedRealtime();
        mark.accept("palette-probe-start");
        ClassLoader loader = probe.getTargetContext().getClassLoader();
        PaletteProbe check = new PaletteProbe(loader);
        Class<?> style = loader.loadClass(DESIGN + "InterfaceStyle");
        Class<?> controller = loader.loadClass("me.s0nd3r.rustgram.core.RustThemeController");
        Method selectedStyle = style.getMethod("current");
        Method selectedId = controller.getMethod("selectedPickerId");
        Method night = check.theme.getMethod("isCurrentThemeDark");
        Object initialStyle = selectedStyle.invoke(null);
        Object initialId = selectedId.invoke(null);
        Object initialNight = night.invoke(null);
        int paired = check.paired(loader, style);
        int fixed = check.fixed(controller);
        check.require(paired == 84 && fixed == 14, "unexpected coverage " + paired + "/" + fixed);
        check.require(initialStyle.equals(selectedStyle.invoke(null)) && initialId.equals(selectedId.invoke(null))
                && initialNight.equals(night.invoke(null)), "active theme changed during palette probe");
        mark.accept(String.format(Locale.ROOT,
                "palette-probe-paired-%d-fixed-%d-text-%d-min-%.3f-outlines-%d-ms-%d",
                paired, fixed, check.texts, check.minimum, check.outlines, SystemClock.elapsedRealtime() - start));
    }

    private int paired(ClassLoader loader, Class<?> style) throws Exception {
        Class<?> palettes = loader.loadClass(DESIGN + "StylePalettes");
        Class<?> roles = loader.loadClass(DESIGN + "StylePalettes$Roles");
        Method choices = palettes.getMethod("forStyle", int.class);
        Method map = style.getDeclaredMethod("mapPalette", SparseIntArray.class, boolean.class, roles, int.class, int.class);
        map.setAccessible(true);
        Object mapper = style.getField("INSTANCE").get(null);
        int count = 0;
        for (int family = 1; family <= 3; family++) {
            Set<String> names = new HashSet<>();
            for (Object preset : (List<?>) choices.invoke(null, family)) {
                String id = (String) preset.getClass().getField("id").get(preset);
                current = family + "/" + id;
                require(!id.isEmpty() && names.add(id), "empty or duplicate preset");
                Method colors = preset.getClass().getMethod("colors", boolean.class);
                for (boolean dark : new boolean[]{false, true}) {
                    current = family + "/" + id + (dark ? "/dark" : "/light");
                    Object values = colors.invoke(preset, dark);
                    table.clear();
                    map.invoke(mapper, table, dark, values, 0, family);
                    require(color("chat_inBubble") == roles.getField("incoming").getInt(values)
                            && color("chat_outBubble") == roles.getField("outgoing").getInt(values)
                            && color("chats_unreadCounter") == roles.getField("unread").getInt(values), "wrong palette roles");
                    verify();
                    int canvas = color("windowBackgroundGray");
                    verifySurface(roles.getField("selected").getInt(values), canvas);
                    verifySurface(roles.getField("container").getInt(values), canvas);
                    count++;
                }
            }
            require(names.size() == 14, "incomplete family " + family);
        }
        return count;
    }

    private int fixed(Class<?> controller) throws Exception {
        Method map = controller.getDeclaredMethod("mapRustPalette", SparseIntArray.class, boolean.class, String.class, int.class);
        map.setAccessible(true);
        Object mapper = controller.getField("INSTANCE").get(null);
        Set<String> names = new HashSet<>();
        for (Object preset : (List<?>) controller.getMethod("getAvailablePresets").invoke(null)) {
            String id = (String) preset.getClass().getMethod("getId").invoke(preset);
            boolean dark = (boolean) preset.getClass().getMethod("getDark").invoke(preset);
            current = "rust/" + id;
            require(!id.isEmpty() && names.add(id), "empty or duplicate Rust preset");
            table.clear();
            map.invoke(mapper, table, dark, id, 0);
            verify();
        }
        return names.size();
    }

    private void verify() throws Exception {
        int surface = color("windowBackgroundWhite");
        int canvas = color("windowBackgroundGray");
        int unread = color("chats_unreadCounter");
        text("windowBackgroundWhiteBlackText", surface);
        text("chats_unreadCounterText", unread);
        verifySurface(surface, canvas);
        verifySurface(unread, surface);
        for (int i = 1; i <= 3; i++) {
            require(value("chat_outBubbleGradient" + i) == 0, "unexpected gradient on a solid outgoing bubble");
        }
        for (String side : new String[]{"In", "Out"}) {
            String key = "chat_" + side.toLowerCase(Locale.ROOT) + "Bubble";
            int fill = color(key);
            text("chat_messageText" + side, fill);
            text("chat_messageText" + side, color(key + "Selected"));
            text("chat_messageLink" + side, fill);
            int line = expectedLine(fill, color("chat_wallpaper"));
            for (int i = 1; i <= 3 && line == 0; i++) {
                int stop = table.get(key("chat_wallpaper_gradient_to" + i), 0);
                if (stop != 0) line = expectedLine(fill, stop);
            }
            require(value(key + "Shadow") == line, key + " outline does not match wallpaper");
            outlines++;
        }
    }

    private void verifySurface(int fill, int background) throws Exception {
        int line = (int) between.invoke(null, fill, background);
        require(line == expectedLine(fill, background), "outline mismatch on " + Integer.toHexString(fill));
        int mark = (int) selectionMark.invoke(null, color("chat_outBubble"), color("chats_unreadCounter"), fill);
        require(Color.alpha(mark) == 255 && contrast(mark, fill) >= 2.99999, "selection mark below 3:1");
        outlines++;
    }

    private static int expectedLine(int fill, int background) {
        if (contrast(fill, background) >= 1.25) return 0;
        return Color.luminance(background) + .05 < .42 ? 0x1effffff : 0x15000000;
    }

    private static double contrast(int foreground, int background) {
        double ratio = (Color.luminance(foreground) + .05) / (Color.luminance(background) + .05);
        return Math.max(ratio, 1 / ratio);
    }

    private void text(String name, int background) throws Exception {
        int ink = color(name);
        double ratio = contrast(ink, background);
        require(ratio >= 4.49999, name + " contrast " + ratio + " on " + Integer.toHexString(background));
        minimum = Math.min(minimum, ratio);
        texts++;
    }

    private int key(String name) throws Exception {
        Integer id = keys.get(name);
        if (id == null) keys.put(name, id = theme.getField("key_" + name).getInt(null));
        return id;
    }

    private int value(String name) throws Exception {
        int index = table.indexOfKey(key(name));
        require(index >= 0, "missing " + name);
        return table.valueAt(index);
    }

    private int color(String name) throws Exception {
        int argb = value(name);
        require(Color.alpha(argb) == 255, "translucent " + name + "=" + Integer.toHexString(argb));
        return argb;
    }

    private void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(current + ": " + reason);
    }
}
