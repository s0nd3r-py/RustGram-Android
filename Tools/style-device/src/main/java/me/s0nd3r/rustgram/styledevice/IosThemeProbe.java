package me.s0nd3r.rustgram.styledevice;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseIntArray;
import android.view.View;
import android.view.ViewGroup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Public theme files live only in this disposable, offline instrumentation APK. */
final class IosThemeProbe {
    private static final String THEME = "org.telegram.ui.ActionBar.Theme";
    private static final String BRIDGE = "me.s0nd3r.rustgram.core.RustIosThemeBridge";
    private static final String PREVIEW = "org.telegram.ui.ThemePreviewActivity";
    private static final String ASSETS = "ios-theme/";
    private final Instrumentation instrumentation;
    private final Activity activity;
    private final Object sourceFragment;
    private final File output;
    private final ClassLoader loader;
    private final List<File> stagedSources = new ArrayList<>();
    private final Set<File> stagedConverted = new HashSet<>();
    private final Set<String> existingConverted = new HashSet<>();
    private final JSONObject report = new JSONObject();
    private final JSONArray results = new JSONArray();
    private Class<?> theme;
    private Class<?> bridge;
    private Object originalActive, originalDay, originalNight, preview;
    private int originalAutoNight;
    private boolean snapshotTaken;
    private File convertedDirectory, sourceDirectory;
    private SharedPreferences mainPrefs, themePrefs;
    private Map<String, Object> mainBefore, themeBefore;

    IosThemeProbe(Instrumentation instrumentation, Activity activity, Object sourceFragment, File output) {
        this.instrumentation = instrumentation;
        this.activity = activity;
        this.sourceFragment = sourceFragment;
        this.output = output;
        loader = activity.getClassLoader();
    }

    void run() throws Exception {
        report.put("passed", false);
        report.put("restored", false);
        report.put("fixtureType", "offline-public-ios-theme-native-preview");
        report.put("fixtures", results);
        Throwable failure = null;
        try {
            theme = type(THEME);
            bridge = type(BRIDGE);
            main(this::snapshot);
            JSONObject manifest = new JSONObject(new String(asset("expectations.json", 256 * 1024), StandardCharsets.UTF_8));
            require(manifest.getInt("version") == 1, "Unknown fixture manifest version");
            JSONArray expected = manifest.getJSONArray("fixtures");
            require(expected.length() == 3, "Expected exactly three public themes");
            String[] names = instrumentation.getContext().getAssets().list("ios-theme");
            require(names != null, "Missing public theme assets");
            List<String> actual = new ArrayList<>();
            for (String name : names) if (name.endsWith(".tgios-theme")) actual.add(name);
            List<String> declared = new ArrayList<>();
            for (int i = 0; i < expected.length(); i++) declared.add(expected.getJSONObject(i).getString("file"));
            Collections.sort(actual);
            Collections.sort(declared);
            require(actual.equals(declared) && new HashSet<>(declared).size() == 3, "Theme asset set differs from manifest");
            JSONArray errors = new JSONArray();
            for (int i = 0; i < expected.length(); i++) {
                JSONObject entry = expected.getJSONObject(i);
                scenario(entry.getString("file"), errors, () -> runFixture(entry));
            }
            scenario("gradientTransition", errors, () -> runGradientTransition(expected.getJSONObject(0)));
            scenario("nightPattern", errors, () -> runPattern(true));
            scenario("zeroPattern", errors, () -> runPattern(false));
            scenario("cachedPhoto", errors, this::runCachedPhoto);
            require(errors.length() == 0, "Failed theme scenarios: " + errors);
        } catch (Throwable error) {
            failure = error;
            report.put("failure", error.toString());
            try { screenshot("ios-theme-failure.png"); } catch (Throwable ignored) { }
        } finally {
            try {
                if (snapshotTaken) {
                    restore();
                    report.put("restored", true);
                }
            } catch (Throwable error) {
                report.put("restoreFailure", error.toString());
                if (failure == null) failure = error;
            }
            report.put("passed", failure == null && results.length() == 3 && report.optBoolean("restored")
                    && report.optJSONObject("gradientTransition") != null
                    && report.getJSONObject("gradientTransition").optBoolean("passed")
                    && report.has("nightPattern") && report.getJSONObject("nightPattern").optBoolean("passed")
                    && report.has("cachedPhoto") && report.getJSONObject("cachedPhoto").optBoolean("passed")
                    && report.has("zeroPattern") && report.getJSONObject("zeroPattern").optBoolean("passed"));
            try (FileOutputStream stream = new FileOutputStream(new File(output, "ios-theme-runtime.json"))) {
                stream.write(report.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        }
        if (failure != null) throw new Exception("Public iOS theme runtime fixture failed", failure);
    }

    private void scenario(String name, JSONArray errors, Step step) throws Exception {
        try {
            step.run();
        } catch (Exception error) {
            String shot = "ios-theme-failure-" + name + ".png";
            JSONObject failure = new JSONObject().put("name", name).put("error", error.toString());
            errors.put(failure);
            report.put("scenarioErrors", errors);
            try { screenshot(shot); failure.put("screenshot", shot); } catch (Exception ignored) { }
            // Never continue with a pending import or a preview still on the stack.
            closePreview();
            main(() -> {
                require(field(bridge, "localPreview") == null, "Theme import is still pending");
                assertRestoredTheme();
                assertOffline();
            });
        }
    }

    private void snapshot() throws Exception {
        assertOffline();
        String hardware = android.os.Build.HARDWARE;
        require("ranchu".equals(hardware) || "goldfish".equals(hardware), "Theme fixture requires a disposable AVD");
        require(top() == sourceFragment, "Unexpected source screen");
        require(theme.getMethod("getPreviousTheme").invoke(null) == null, "An existing theme preview is active");
        require(field(bridge, "localPreview") == null, "An existing theme import is active");
        originalActive = theme.getMethod("getActiveTheme").invoke(null);
        originalDay = theme.getMethod("getCurrentTheme").invoke(null);
        originalNight = theme.getMethod("getCurrentNightTheme").invoke(null);
        originalAutoNight = theme.getField("selectedAutoNightType").getInt(null);
        mainPrefs = (SharedPreferences) type("org.telegram.messenger.MessagesController")
                .getMethod("getGlobalMainSettings").invoke(null);
        themePrefs = activity.getSharedPreferences("themeconfig", Context.MODE_PRIVATE);
        mainBefore = themePreferences(mainPrefs);
        themeBefore = copy(themePrefs.getAll());
        convertedDirectory = new File(activity.getCacheDir(), "ios_themes");
        File[] existing = convertedDirectory.listFiles();
        if (existing != null) for (File file : existing) existingConverted.add(file.getName());
        sourceDirectory = new File(activity.getCacheDir(), "ios-theme-probe-" + SystemClock.uptimeMillis());
        require(sourceDirectory.mkdir(), "Cannot create theme fixture directory");
        snapshotTaken = true;
        // Avoid an automatic scheduled theme change during the preview. No preference is written.
        theme.getField("selectedAutoNightType").setInt(null, 0);
    }

    private void runFixture(JSONObject expected) throws Exception {
        runTheme(expected, asset(expected.getString("file"), 2 * 1024 * 1024), null, null);
    }

    private void runGradientTransition(JSONObject solidExpectation) throws Exception {
        String solidName = solidExpectation.getString("file");
        byte[] solidBytes = asset(solidName, 2 * 1024 * 1024);
        require(sha256(solidBytes).equals(solidExpectation.getString("sha256")), "Transition target digest differs");
        File raw = new File(sourceDirectory, solidName);
        stagedSources.add(raw);
        try (FileOutputStream stream = new FileOutputStream(raw)) { stream.write(solidBytes); }
        File converted = (File) bridge.getMethod("convertIfIosTheme", File.class, String.class).invoke(null, raw, solidName);
        require(converted != null && converted.isFile(), "Solid transition target did not convert");
        require(converted.getCanonicalFile().getParentFile().equals(convertedDirectory.getCanonicalFile()), "Unexpected transition cache path");
        if (!existingConverted.contains(converted.getName())) stagedConverted.add(converted.getCanonicalFile());
        Object solid = theme.getMethod("fillThemeValues", File.class, String.class, type("org.telegram.tgnet.TLRPC$TL_theme"))
                .invoke(null, converted, solidName, null);
        require(solid != null, "Solid transition target did not parse");
        JSONObject incoming = new JSONObject().put("bubble", new JSONObject().put("withWp",
                new JSONObject().put("bgList", new JSONArray(Arrays.asList("112233", "445566")))));
        JSONObject outgoing = new JSONObject().put("bubble", new JSONObject().put("withWp",
                new JSONObject().put("bgList", new JSONArray(Arrays.asList("102030", "708090")))));
        JSONObject input = new JSONObject().put("name", "AVD iOS Gradient").put("basedOn", "classic").put("dark", false)
                .put("chat", new JSONObject().put("defaultWallpaper", "#332211-ccbbaa 0")
                        .put("message", new JSONObject().put("incoming", incoming).put("outgoing", outgoing)));
        byte[] bytes = input.toString().getBytes(StandardCharsets.UTF_8);
        JSONObject colors = new JSONObject().put("chat_wallpaper", "ff332211")
                .put("chat_wallpaper_gradient_to1", "ffccbbaa").put("chat_wallpaper_gradient_to2", "00000000")
                .put("chat_wallpaper_gradient_to3", "00000000").put("chat_wallpaper_gradient_rotation", "000000b4")
                .put("chat_inBubble", "ff445566").put("chat_inBubbleGradient", "ff112233")
                .put("chat_inBubbleGradient2", "00000000").put("chat_inBubbleGradient3", "00000000")
                .put("chat_inBubbleGradientAnimated", "00000000")
                .put("chat_outBubble", "ff708090").put("chat_outBubbleGradient", "ff102030")
                .put("chat_outBubbleGradient2", "00000000").put("chat_outBubbleGradient3", "00000000")
                .put("chat_outBubbleGradientAnimated", "00000000");
        JSONObject expected = new JSONObject().put("file", "synthetic-gradient.tgios-theme").put("dark", false)
                .put("source", "bounded synthetic iOS wallpaper and incoming/outgoing bgList")
                .put("sha256", sha256(bytes)).put("colors", colors)
                .put("wallpaper", new JSONObject().put("type", "gradient").put("top", "ff332211").put("bottom", "ffccbbaa"));
        runTheme(expected, bytes, "gradientTransition", solid);
    }

    private void runPattern(boolean night) throws Exception {
        // Swift's numeric arrays, four-stop default night pattern, and an invisible pattern
        // on a two-stop, off-axis background. Both must work with the network disabled.
        String name = night ? "nightPattern" : "zeroPattern";
        String input = "basedOn: " + (night ? "night" : "classic") + "\nchat:\n"
                + (night ? "" : "  defaultWallpaper: fqv01SQemVIBAAAApND8LDRUhRU 000000 0 ffffff 27\n")
                + "  animateMessageColors: true\n  message:\n";
        JSONObject colors = new JSONObject();
        for (boolean out : new boolean[] {false, true}) {
            String key = out ? "chat_outBubble" : "chat_inBubble";
            String[] stops = out ? new String[] {"335577", "408090", "129988", "884466"}
                    : new String[] {"551122", "112288", "553311"};
            input += "    " + (out ? "outgoing" : "incoming") + ":\n      bubble:\n        withWp:\n          bgList:\n";
            for (int i = 0; i < stops.length; i++) {
                input += "            " + i + ": " + stops[i] + "\n";
                colors.put(key + (i == 0 ? "" : i == 1 ? "Gradient" : "Gradient" + i), "ff" + stops[i]);
            }
            colors.put(key + "GradientAnimated", "00000001");
        }
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        JSONObject expected = new JSONObject().put("file", name + ".tgios-theme").put("dark", night)
                .put("source", "Telegram-iOS bundled pattern and animated message colors")
                .put("sha256", sha256(bytes)).put("colors", colors)
                .put("wallpaper", new JSONObject().put("type", "pattern").put("intensity", night ? -34 : 0));
        Class<?> liteMode = type("org.telegram.messenger.LiteMode");
        Field value = liteMode.getDeclaredField("value");
        value.setAccessible(true);
        int flag = liteMode.getField("FLAG_CHAT_BACKGROUND").getInt(null);
        int[] original = new int[1];
        main(() -> original[0] = (Integer) liteMode.getMethod("getValue", boolean.class).invoke(null, true));
        try {
            main(() -> {
                // The public setters persist preferences. Override only the live value.
                value.setInt(null, original[0] | flag);
                require((Boolean) liteMode.getMethod("isEnabled", int.class).invoke(null, flag),
                        "Pattern scenario requires the effective chat background flag");
            });
            runTheme(expected, bytes, name, null);
        } finally {
            main(() -> value.setInt(null, original[0]));
        }
    }

    private void runCachedPhoto() throws Exception {
        String slug = "bi4aC5DLQFMUAAAAxtTgH0UOmOU";
        byte[] bytes = ("basedOn: classic\nchat:\n  defaultWallpaper: " + slug + "\n").getBytes(StandardCharsets.UTF_8);
        JSONObject expected = new JSONObject().put("file", "cached-photo.tgios-theme").put("dark", false)
                .put("source", "-TATA- public slug with a local test image")
                .put("sha256", sha256(bytes)).put("colors", new JSONObject()
                        .put("chat_inBubble", "ffffffff").put("chat_outBubble", "ffe1ffc7"))
                .put("wallpaper", new JSONObject().put("type", "photo").put("slug", slug).put("color", "ff386890"));
        runTheme(expected, bytes, "cachedPhoto", null);
    }

    private void stagePhoto(Object parsed, JSONObject expected) throws Exception {
        require(expected.getString("slug").equals(field(parsed, "slug")), "Photo slug changed during import");
        File target = new File((String) field(parsed, "pathToWallpaper")).getCanonicalFile();
        require(target.getParentFile().equals(new File(activity.getFilesDir(), "wallpaper").getCanonicalFile())
                && target.getName().matches("[0-9A-Fa-f]{32}\\.wp") && target.createNewFile(), "Unsafe or occupied test wallpaper path");
        stagedSources.add(target);
        File image = new File(sourceDirectory, "sample.png");
        stagedSources.add(image);
        Bitmap pixels = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888);
        try (FileOutputStream stream = new FileOutputStream(image)) {
            pixels.eraseColor(argb(expected.getString("color")));
            require(pixels.compress(Bitmap.CompressFormat.PNG, 100, stream), "Cannot create local photo fixture");
        } finally { pixels.recycle(); }
        require((Boolean) parsed.getClass().getMethod("createBackground", File.class, String.class)
                .invoke(parsed, image, target.getAbsolutePath()), "Telegram did not cache the photo");
        require(target.length() > 0, "Photo cache is empty");
    }

    private void runTheme(JSONObject expected, byte[] bytes, String scenario, Object solid) throws Exception {
        String name = expected.getString("file");
        require(name.matches("[A-Za-z0-9_.-]+\\.tgios-theme"), "Unsafe fixture filename");
        String slug = name.substring(0, name.length() - ".tgios-theme".length()).toLowerCase(Locale.ROOT);
        JSONObject result = new JSONObject();
        result.put("file", name);
        result.put("passed", false);
        result.put("source", expected.getString("source"));
        if (scenario != null) report.put(scenario, result); else results.put(result);
        String digest = sha256(bytes);
        require(digest.equals(expected.getString("sha256")), "Public theme digest differs for " + name);
        result.put("sourceSha256", digest);
        File raw = new File(sourceDirectory, name);
        stagedSources.add(raw);
        try (FileOutputStream stream = new FileOutputStream(raw)) { stream.write(bytes); }
        File converted = (File) bridge.getMethod("convertIfIosTheme", File.class, String.class).invoke(null, raw, name);
        require(converted != null && converted.isFile() && !converted.equals(raw), "Theme did not convert to Android");
        require(converted.getCanonicalFile().getParentFile().equals(convertedDirectory.getCanonicalFile()), "Unexpected converted theme path");
        String outputHash = sha256(read(converted, 2 * 1024 * 1024));
        require(converted.getName().equalsIgnoreCase(outputHash + ".attheme"), "Converted cache digest differs from its content");
        result.put("convertedSha256", outputHash);
        if (!existingConverted.contains(converted.getName())) stagedConverted.add(converted.getCanonicalFile());
        Object parsed = theme.getMethod("fillThemeValues", File.class, String.class, type("org.telegram.tgnet.TLRPC$TL_theme"))
                .invoke(null, converted, name, null);
        require(parsed != null, "Converted theme was not parsed");
        SparseIntArray colors = (SparseIntArray) field(parsed, "preparedColors");
        require(colors != null && colors.size() > 1, "Missing prepared theme colors");
        boolean dark = (Boolean) parsed.getClass().getMethod("isDark").invoke(parsed);
        require(dark == expected.getBoolean("dark"), "Prepared theme mode differs for " + name);
        require(field(parsed, "info") == null, "Public file unexpectedly acquired remote theme metadata");
        JSONObject expectedColors = expected.getJSONObject("colors");
        JSONObject prepared = new JSONObject();
        for (Iterator<String> keys = expectedColors.keys(); keys.hasNext();) {
            String key = keys.next();
            int id = themeKey(key);
            int index = colors.indexOfKey(id);
            int value = index >= 0 ? colors.valueAt(index) : 0;
            require(index >= 0 || argb(expectedColors.getString(key)) == 0, "Converted theme is missing " + key);
            require(value == argb(expectedColors.getString(key)), "Prepared " + key + " differs for " + name + " (" + hex(value) + ")");
            prepared.put(key, hex(value));
        }
        result.put("preparedColors", prepared);
        JSONObject expectedWallpaper = expected.getJSONObject("wallpaper");
        if ("photo".equals(expectedWallpaper.getString("type"))) stagePhoto(parsed, expectedWallpaper);
        openNativePreview(raw, name, result);
        SystemClock.sleep(1100);
        main(() -> {
            Object applied = field(preview, "applyingTheme");
            require(theme.getMethod("getActiveTheme").invoke(null) == applied, "Native preview is not the active theme");
            require((Boolean) theme.getMethod("isCurrentThemeDark").invoke(null) == dark, "Live theme mode differs");
            JSONObject live = new JSONObject();
            for (Iterator<String> keys = expectedColors.keys(); keys.hasNext();) {
                String key = keys.next();
                int id = themeKey(key);
                int value = (Integer) theme.getMethod("getColor", int.class).invoke(null, id);
                require(value == argb(expectedColors.getString(key)), "Live " + key + " differs for " + name + " (" + hex(value) + ")");
                live.put(key, hex(value));
            }
            result.put("liveColors", live);
            result.put("dark", dark);
            Object pager = field(preview, "viewPager");
            type("androidx.viewpager.widget.ViewPager").getMethod("setCurrentItem", int.class, boolean.class).invoke(pager, 0, false);
        });
        SystemClock.sleep(1100);
        main(() -> {
            int count = visibleCells((View) field(preview, "listView2"), "org.telegram.ui.Cells.ChatMessageCell");
            require(count > 0, "Native chat preview has no visible messages");
            result.put("visibleMessageCells", count);
            assertMessageRenderers(expectedColors, result);
            Object[] backgrounds = (Object[]) field(preview, "backgroundImages");
            Drawable background = ((View) backgrounds[0]).getBackground();
            require(background != null, "Native chat preview has no wallpaper drawable");
            require(background == theme.getMethod("getCachedWallpaperNonBlocking").invoke(null), "Native preview does not use the converted wallpaper");
            result.put("wallpaperDrawable", background.getClass().getName());
            JSONObject wallpaper = expected.getJSONObject("wallpaper");
            if ("solid".equals(wallpaper.getString("type"))) {
                require(background instanceof ColorDrawable, "Expected a solid wallpaper");
                int color = ((ColorDrawable) background).getColor();
                require(color == argb(wallpaper.getString("color")), "Rendered wallpaper color differs");
                result.put("wallpaperColor", hex(color));
            } else if ("gradient".equals(wallpaper.getString("type"))) {
                require(!(background instanceof ColorDrawable), "Gradient wallpaper became solid");
                assertWallpaperGradient(background, wallpaper, result);
            } else if ("photo".equals(wallpaper.getString("type"))) {
                require(background instanceof BitmapDrawable, "Cached photo was not displayed");
                Bitmap photo = ((BitmapDrawable) background).getBitmap();
                int center = photo.getPixel(photo.getWidth() / 2, photo.getHeight() / 2);
                require(nearColor(center, argb(wallpaper.getString("color")), 4), "Cached photo pixels differ");
                result.put("photoSlug", wallpaper.getString("slug")).put("photoCenter", hex(center));
            } else if ("pattern".equals(wallpaper.getString("type"))) {
                assertPattern(background, wallpaper.getInt("intensity"), result);
            } else {
                throw new IllegalStateException("Unsupported public wallpaper assertion");
            }
        });
        String chatShot = "ios-theme-" + slug + "-preview.png";
        screenshot(chatShot);
        main(() -> {
            Object pager = field(preview, "viewPager");
            type("androidx.viewpager.widget.ViewPager").getMethod("setCurrentItem", int.class, boolean.class).invoke(pager, 1, false);
        });
        SystemClock.sleep(1100);
        main(() -> {
            int count = visibleCells((View) field(preview, "listView"), "org.telegram.ui.Cells.DialogCell");
            require(count > 0, "Native dialog preview has no visible dialogs");
            result.put("visibleDialogCells", count);
        });
        String dialogsShot = "ios-theme-" + slug + "-dialogs.png";
        screenshot(dialogsShot);
        result.put("screenshots", new JSONArray(Arrays.asList(chatShot, dialogsShot)));
        result.put("sourceUnchanged", sha256(read(raw, 2 * 1024 * 1024)).equals(digest));
        require(result.getBoolean("sourceUnchanged"), "Import modified the original iOS file");
        if (solid != null) checkTransitionToSolid(solid, result);
        closePreview();
        main(this::assertRestoredTheme);
        result.put("passed", true);
    }

    private void openNativePreview(File raw, String name, JSONObject result) throws Exception {
        for (int attempt = 1; attempt <= 5; attempt++) {
            AtomicBoolean failed = new AtomicBoolean();
            main(() -> {
                assertOffline();
                require(top() == sourceFragment, "Source screen was not restored");
                bridge.getMethod("openThemeFilePreview", type("org.telegram.ui.ActionBar.BaseFragment"), File.class, String.class, Runnable.class)
                        .invoke(null, sourceFragment, raw, name, (Runnable) () -> failed.set(true));
            });
            await(() -> {
                require(!failed.get(), "Production theme import rejected " + name);
                Object candidate = top();
                if (!type(PREVIEW).isInstance(candidate)) return false;
                preview = candidate;
                return theme.getField("wallpaperLoadTask").get(null) == null && !navigationBusy();
            }, 45_000, "native preview for " + name);
            boolean[] secretSample = new boolean[1];
            main(() -> secretSample[0] = (Boolean) field(field(preview, "messagesAdapter"), "showSecretMessages"));
            if (!secretSample[0]) {
                result.put("nativePreviewAttempts", attempt);
                return;
            }
            // The native Easter egg has only incoming messages. Reopen the unchanged native preview.
            closePreview();
            main(this::assertRestoredTheme);
        }
        throw new IllegalStateException("Native preview repeatedly chose a sample without outgoing messages");
    }

    private void checkTransitionToSolid(Object solid, JSONObject result) throws Exception {
        require(solid != null, "Missing solid transition target");
        final List<Object> drawables = new ArrayList<>();
        main(() -> {
            Object pager = field(preview, "viewPager");
            type("androidx.viewpager.widget.ViewPager").getMethod("setCurrentItem", int.class, boolean.class).invoke(pager, 0, false);
        });
        SystemClock.sleep(700);
        main(() -> {
            for (View cell : messageCells((View) field(preview, "listView2"))) {
                Object drawable = field(cell, "currentBackgroundDrawable");
                if (drawable != null && !drawables.contains(drawable)) drawables.add(drawable);
            }
            require(drawables.size() >= 2, "Missing native drawables before solid transition");
            Object previous = theme.getMethod("getPreviousTheme").invoke(null);
            require(previous == originalDay, "Preview lost its original day theme");
            theme.getMethod("applyTheme", type(THEME + "$ThemeInfo"), boolean.class, boolean.class)
                    .invoke(null, solid, false, false);
            require(theme.getMethod("getPreviousTheme").invoke(null) == previous, "Solid transition replaced the original theme");
        });
        await(() -> {
            Drawable cached = (Drawable) theme.getMethod("getCachedWallpaperNonBlocking").invoke(null);
            Object[] backgrounds = (Object[]) field(preview, "backgroundImages");
            return theme.getField("wallpaperLoadTask").get(null) == null
                    && cached instanceof ColorDrawable && ((View) backgrounds[0]).getBackground() == cached;
        }, 15_000, "native solid wallpaper after gradient");
        main(() -> {
            require(theme.getMethod("getActiveTheme").invoke(null) == solid, "Solid theme was not applied");
            for (String key : Arrays.asList("chat_wallpaper_gradient_to1", "chat_wallpaper_gradient_to2", "chat_wallpaper_gradient_to3",
                    "chat_inBubbleGradient", "chat_inBubbleGradient2", "chat_inBubbleGradient3", "chat_inBubbleGradientAnimated",
                    "chat_outBubbleGradient", "chat_outBubbleGradient2", "chat_outBubbleGradient3", "chat_outBubbleGradientAnimated")) {
                require((Integer) theme.getMethod("getColor", int.class).invoke(null, themeKey(key)) == 0, "Solid theme retained " + key);
            }
            Class<?> messageDrawable = type("org.telegram.ui.ActionBar.MessageDrawable");
            for (Object drawable : drawables) {
                messageDrawable.getMethod("setTop", int.class, int.class, int.class, boolean.class, boolean.class)
                        .invoke(drawable, 0, 48, 256, true, true);
                require(messageDrawable.getMethod("getGradientShader").invoke(drawable) == null, "Native bubble retained its gradient shader");
            }
            Drawable wallpaper = (Drawable) theme.getMethod("getCachedWallpaperNonBlocking").invoke(null);
            require(((ColorDrawable) wallpaper).getColor() == 0xff181818, "Solid transition wallpaper has wrong color");
            result.put("solidWallpaperColor", hex(((ColorDrawable) wallpaper).getColor()));
            result.put("clearedNativeShaders", drawables.size());
            result.put("gradientToSolid", true);
        });
        SystemClock.sleep(700);
        String transitionShot = "ios-theme-gradient-to-solid.png";
        screenshot(transitionShot);
        result.put("transitionScreenshot", transitionShot);
        main(() -> {
            // The native preview is still owned by the first ThemeInfo. Restore explicitly.
            theme.getMethod("applyPreviousTheme").invoke(null);
        });
    }

    private void assertMessageRenderers(JSONObject colors, JSONObject result) throws Exception {
        boolean incoming = false, outgoing = false;
        JSONArray checks = new JSONArray();
        Class<?> drawableClass = type("org.telegram.ui.ActionBar.MessageDrawable");
        Class<?> cellClass = type("org.telegram.ui.Cells.ChatMessageCell");
        Class<?> messageClass = type("org.telegram.messenger.MessageObject");
        for (View cell : messageCells((View) field(preview, "listView2"))) {
            Object message = cellClass.getMethod("getMessageObject").invoke(cell);
            if (message == null) continue;
            boolean out = (Boolean) messageClass.getMethod("isOutOwner").invoke(message);
            String key = out ? "chat_outBubble" : "chat_inBubble";
            if (!colors.has(key)) continue;
            Object drawable = field(cell, "currentBackgroundDrawable");
            require(drawable != null, "Native message has no bubble drawable");
            drawableClass.getMethod("setTop", int.class, int.class, int.class, boolean.class, boolean.class)
                    .invoke(drawable, 0, 48, 256, true, true);
            Shader shader = (Shader) drawableClass.getMethod("getGradientShader").invoke(drawable);
            int first = argb(colors.optString(key + "Gradient", "00000000"));
            int last = argb(colors.getString(key));
            JSONObject check = new JSONObject().put("direction", out ? "outgoing" : "incoming");
            if ("00000001".equals(colors.optString(key + "GradientAnimated"))) {
                require(shader instanceof BitmapShader, "Animated message must use a bitmap shader");
                check.put("shader", "BitmapShader");
            } else if (first != 0) {
                require(shader instanceof LinearGradient, "Native static bubble did not use LinearGradient");
                Bitmap bitmap = Bitmap.createBitmap(48, 256, Bitmap.Config.ARGB_8888);
                Matrix before = new Matrix();
                shader.getLocalMatrix(before);
                try {
                    // Isolate the stop order from the cell's on-screen translation.
                    shader.setLocalMatrix(null);
                    Paint paint = new Paint();
                    paint.setShader(shader);
                    new Canvas(bitmap).drawRect(0, 0, 48, 256, paint);
                    int top = bitmap.getPixel(24, 1), bottom = bitmap.getPixel(24, 254);
                    require(nearColor(top, first, 3) && nearColor(bottom, last, 3), "Native bubble gradient order differs");
                    check.put("top", hex(top)).put("bottom", hex(bottom)).put("shader", "LinearGradient");
                } finally { shader.setLocalMatrix(before); bitmap.recycle(); }
            } else {
                require(shader == null, "Solid native bubble unexpectedly has a gradient");
                check.put("shader", "none");
            }
            checks.put(check);
            if (out) outgoing = true; else incoming = true;
        }
        require(incoming && outgoing, "Native preview must render incoming and outgoing messages");
        result.put("bubbleRenderers", checks);
    }

    private void assertPattern(Drawable wallpaper, int strength, JSONObject result) throws Exception {
        Class<?> motion = type("org.telegram.utils.wallpaper.drawable.MotionBackgroundDrawable");
        require(motion.isInstance(wallpaper), "Pattern background did not use MotionBackgroundDrawable");
        int actual = (Integer) motion.getMethod("getIntensity").invoke(wallpaper);
        int[] colors = (int[]) motion.getMethod("getColors").invoke(wallpaper);
        Bitmap mask = (Bitmap) motion.getMethod("getPatternBitmap").invoke(wallpaper);
        result.put("intensity", actual).put("hasMask", mask != null);
        require(actual == strength, "Pattern intensity lost its sign or zero");
        if (strength != 0) {
            require(mask != null && !mask.isRecycled() && mask.getWidth() > 0, "Bundled pattern did not load offline");
            require(Arrays.equals(colors, new int[] {0xff598bf6, 0xff7a5eef, 0xffd67cff, 0xfff38b58}), "Night wallpaper stops changed");
            return;
        }
        require(mask == null, "Zero intensity must skip the pattern");
        require(Arrays.equals(colors, new int[] {0xff000000, 0xffffffff, 0, 0}), "Gradient stops changed");
        Bitmap bitmap = Bitmap.createBitmap(100, 200, Bitmap.Config.ARGB_8888);
        android.graphics.Rect before = new android.graphics.Rect(wallpaper.getBounds());
        try {
            wallpaper.setBounds(0, 0, 100, 200);
            wallpaper.draw(new Canvas(bitmap));
            int left = bitmap.getPixel(25, 100), right = bitmap.getPixel(75, 100);
            int top = bitmap.getPixel(50, 25), bottom = bitmap.getPixel(50, 175);
            result.put("angleSamples", new JSONArray(Arrays.asList(hex(left), hex(right), hex(top), hex(bottom))));
            // Project the four samples onto the iOS 100 x 200 gradient rotated clockwise by 27 degrees.
            require(nearColor(left, 0xff8e8e8e, 5) && nearColor(right, 0xff717171, 5)
                    && nearColor(top, 0xff2b2b2b, 5) && nearColor(bottom, 0xffd5d5d5, 5), "27 degree gradient rotated incorrectly");
        } finally { wallpaper.setBounds(before); bitmap.recycle(); }
    }

    private void assertWallpaperGradient(Drawable wallpaper, JSONObject expected, JSONObject result) throws Exception {
        Bitmap bitmap = Bitmap.createBitmap(48, 256, Bitmap.Config.ARGB_8888);
        android.graphics.Rect before = new android.graphics.Rect(wallpaper.getBounds());
        try {
            wallpaper.setBounds(0, 0, 48, 256);
            wallpaper.draw(new Canvas(bitmap));
            int top = bitmap.getPixel(24, 1), bottom = bitmap.getPixel(24, 254);
            require(nearColor(top, argb(expected.getString("top")), 3)
                    && nearColor(bottom, argb(expected.getString("bottom")), 3), "Wallpaper gradient order differs");
            result.put("wallpaperTop", hex(top)).put("wallpaperBottom", hex(bottom));
        } finally { wallpaper.setBounds(before); bitmap.recycle(); }
    }

    private List<View> messageCells(View root) throws Exception {
        List<View> cells = new ArrayList<>();
        collectMessageCells(root, cells);
        return cells;
    }
    private void collectMessageCells(View root, List<View> cells) throws Exception {
        if (root == null || !root.isShown()) return;
        if (type("org.telegram.ui.Cells.ChatMessageCell").isInstance(root)) cells.add(root);
        else if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) collectMessageCells(group.getChildAt(i), cells);
        }
    }
    private int themeKey(String key) throws Exception {
        // Telegram's Java field appends 1 while its serialized first stop has no suffix.
        if (key.equals("chat_outBubbleGradient") || key.equals("chat_inBubbleGradient")) key += "1";
        return theme.getField("key_" + key).getInt(null);
    }
    private static boolean nearColor(int first, int second, int tolerance) {
        for (int shift = 0; shift <= 24; shift += 8) if (Math.abs(((first >>> shift) & 255) - ((second >>> shift) & 255)) > tolerance) return false;
        return true;
    }

    private void restore() throws Exception {
        Throwable failure = null;
        try { closePreview(); } catch (Throwable error) { failure = error; }
        try {
            main(() -> {
                Object pending = field(bridge, "localPreview");
                if (pending != null) {
                    pending.getClass().getMethod("cancel").invoke(pending);
                    set(bridge, "localPreview", null);
                }
                theme.getMethod("applyPreviousTheme").invoke(null);
                theme.getField("selectedAutoNightType").setInt(null, originalAutoNight);
                assertRestoredTheme();
                require(theme.getField("selectedAutoNightType").getInt(null) == originalAutoNight, "Auto-night policy was not restored");
                assertOffline();
            });
        } catch (Throwable error) { if (failure == null) failure = error; }
        boolean mainChanged = !mainBefore.equals(themePreferences(mainPrefs));
        boolean themeChanged = !themeBefore.equals(copy(themePrefs.getAll()));
        // Restore any unexpected writes too, then fail the assertion so a product regression stays visible.
        if (mainChanged) restorePreferences(mainPrefs, mainBefore, true);
        if (themeChanged) restorePreferences(themePrefs, themeBefore, false);
        report.put("preferencesUnchanged", !mainChanged && !themeChanged);
        try {
            for (File file : stagedSources) require(!file.exists() || file.delete(), "Cannot delete staged iOS source");
            require(!sourceDirectory.exists() || sourceDirectory.delete(), "Cannot remove source fixture directory");
            for (File file : stagedConverted) {
                require(file.getCanonicalFile().getParentFile().equals(convertedDirectory.getCanonicalFile()), "Unsafe converted fixture path");
                require(!file.exists() || file.delete(), "Cannot remove converted fixture cache");
            }
            report.put("stagedFilesRemoved", true);
        } catch (Throwable error) { if (failure == null) failure = error; }
        if ((mainChanged || themeChanged) && failure == null) failure = new IllegalStateException("Preview wrote persistent theme preferences");
        if (failure != null) throw new Exception("Could not fully restore theme fixture state", failure);
    }

    private void closePreview() throws Exception {
        main(() -> {
            Object current = top();
            if (type(PREVIEW).isInstance(current)) {
                require(type("org.telegram.ui.ActionBar.BaseFragment").getMethod("finishFragment", boolean.class)
                        .invoke(current, false).equals(Boolean.TRUE), "Could not dismiss native preview");
            }
        });
        await(() -> top() == sourceFragment && !navigationBusy(), 15_000, "return from native preview");
        preview = null;
    }

    private void assertRestoredTheme() throws Exception {
        require(theme.getMethod("getPreviousTheme").invoke(null) == null, "Previous theme state remains staged");
        require(theme.getMethod("getActiveTheme").invoke(null) == originalActive, "Original active theme was not restored");
        require(theme.getMethod("getCurrentTheme").invoke(null) == originalDay, "Day theme changed");
        require(theme.getMethod("getCurrentNightTheme").invoke(null) == originalNight, "Night theme changed");
    }

    private void assertOffline() throws Exception {
        Class<?> config = type("org.telegram.messenger.UserConfig");
        require(config.getField("selectedAccount").getInt(null) == 0, "Unexpected selected account");
        Object account = config.getMethod("getInstance", int.class).invoke(null, 0);
        require(!(Boolean) config.getMethod("isClientActivated").invoke(account), "Theme fixture requires an unauthenticated AVD");
    }

    private boolean navigationBusy() throws Exception {
        Object layout = activity.getClass().getMethod("getActionBarLayout").invoke(activity);
        return (Boolean) type("org.telegram.ui.ActionBar.INavigationLayout")
                .getMethod("isTransitionAnimationInProgress").invoke(layout);
    }

    private Object top() throws Exception { return activity.getClass().getMethod("getLastFragment").invoke(activity); }
    private Class<?> type(String name) throws Exception { return Class.forName(name, true, loader); }

    private static Object field(Object target, String name) throws Exception {
        Field field = reflectedField(target, name);
        return field.get(target instanceof Class ? null : target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = reflectedField(target, name);
        field.set(target instanceof Class ? null : target, value);
    }

    private static Field reflectedField(Object target, String name) throws Exception {
        Class<?> current = target instanceof Class ? (Class<?>) target : target.getClass();
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { current = current.getSuperclass(); }
        }
        throw new NoSuchFieldException(name);
    }

    private int visibleCells(View root, String className) throws Exception {
        if (root == null || !root.isShown()) return 0;
        int count = type(className).isInstance(root) ? 1 : 0;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) count += visibleCells(group.getChildAt(i), className);
        }
        return count;
    }

    private byte[] asset(String name, int limit) throws Exception {
        try (InputStream input = instrumentation.getContext().getAssets().open(ASSETS + name)) { return read(input, limit); }
    }
    private static byte[] read(File file, int limit) throws Exception {
        try (InputStream input = new java.io.FileInputStream(file)) { return read(input, limit); }
    }
    private static byte[] read(InputStream input, int limit) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int length;
        while ((length = input.read(chunk)) != -1) {
            require(bytes.size() + length <= limit, "Fixture exceeds size limit");
            bytes.write(chunk, 0, length);
        }
        require(bytes.size() > 0, "Empty public fixture");
        return bytes.toByteArray();
    }
    private static String sha256(byte[] value) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value);
        StringBuilder result = new StringBuilder(64);
        for (byte item : bytes) result.append(String.format(Locale.ROOT, "%02x", item & 255));
        return result.toString();
    }
    private static int argb(String value) {
        require(value.matches("[a-fA-F0-9]{8}"), "Expected eight-digit ARGB");
        return (int) Long.parseLong(value, 16);
    }
    private static String hex(int value) { return String.format(Locale.ROOT, "%08x", value); }

    private void screenshot(String name) throws Exception {
        Bitmap bitmap = instrumentation.getUiAutomation().takeScreenshot();
        require(bitmap != null && bitmap.getWidth() > 100 && bitmap.getHeight() > 100, "Missing native preview screenshot");
        try (FileOutputStream stream = new FileOutputStream(new File(output, name))) {
            require(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream), "Could not save native preview screenshot");
        } finally { bitmap.recycle(); }
    }

    private static Map<String, Object> themePreferences(SharedPreferences preferences) {
        Map<String, Object> result = copy(preferences.getAll());
        result.keySet().removeIf(key -> !themePreference(key));
        return result;
    }
    private static boolean themePreference(String key) {
        return key.toLowerCase(Locale.ROOT).contains("theme") || key.equals("selectedAutoNightType") || key.startsWith("RG_");
    }
    private static Map<String, Object> copy(Map<String, ?> source) {
        Map<String, Object> result = new HashMap<>();
        for (Map.Entry<String, ?> entry : source.entrySet()) {
            Object value = entry.getValue();
            result.put(entry.getKey(), value instanceof Set ? new HashSet<>((Set<?>) value) : value);
        }
        return result;
    }
    @SuppressWarnings("unchecked")
    private static void restorePreferences(SharedPreferences preferences, Map<String, Object> original, boolean filtered) {
        SharedPreferences.Editor editor = preferences.edit();
        for (String key : preferences.getAll().keySet()) if (!filtered || themePreference(key)) editor.remove(key);
        for (Map.Entry<String, Object> entry : original.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof String) editor.putString(key, (String) value);
            else if (value instanceof Integer) editor.putInt(key, (Integer) value);
            else if (value instanceof Long) editor.putLong(key, (Long) value);
            else if (value instanceof Float) editor.putFloat(key, (Float) value);
            else if (value instanceof Boolean) editor.putBoolean(key, (Boolean) value);
            else if (value instanceof Set) editor.putStringSet(key, (Set<String>) value);
            else throw new IllegalStateException("Unsupported theme preference");
        }
        require(editor.commit(), "Could not restore theme preferences");
    }

    private interface Step { void run() throws Exception; }
    private interface Check { boolean ready() throws Exception; }
    private void main(Step action) throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> { action.run(); return null; });
        require(new Handler(Looper.getMainLooper()).post(task), "Could not schedule native theme work");
        task.get(30, TimeUnit.SECONDS);
    }
    private void await(Check check, long timeout, String stage) throws Exception {
        long deadline = SystemClock.uptimeMillis() + timeout;
        boolean[] ready = new boolean[1];
        while (SystemClock.uptimeMillis() < deadline) {
            main(() -> ready[0] = check.ready());
            if (ready[0]) return;
            SystemClock.sleep(80);
        }
        throw new IllegalStateException("Timed out waiting for " + stage);
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
