#!/usr/bin/env python3
"""Run the real launcher selection and lifecycle logic against a host fake PackageManager."""
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET

main = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main'
source = (main / 'java/org/telegram/ui/LauncherIconController.java').read_text()
controller = source[source.index('public class LauncherIconController'):source.index('    public static void applySplashTheme')]
controller = re.sub(r'R\.\w+\.\w+', '0', controller)
android = '{http://schemas.android.com/apk/res/android}'
application = ET.parse(main / 'AndroidManifest.xml').find('application')
activities = set()
aliases = {}
for node in application:
    name = node.get(android + 'name')
    if node.tag == 'activity':
        activities.add(name)
    if any(c.get(android + 'name') == 'android.intent.category.LAUNCHER' for c in node.findall('intent-filter/category')):
        assert node.tag == 'activity-alias' and node.get(android + 'exported') == 'true'
        assert node.get(android + 'targetActivity') == 'org.telegram.ui.LaunchActivity' in activities
        assert name not in aliases
        aliases[name] = node.get(android + 'enabled') == 'true'
assert [key for key, enabled in aliases.items() if enabled] == ['uz.unnarsx.cherrygram.CG_Icon_Cherry']

harness = '''
    static class TextUtils {
        static boolean isEmpty(String s) { return s == null || s.isEmpty(); }
        static boolean equals(String a, String b) { return Objects.equals(a, b); }
    }
    static class Build { static class VERSION { static int SDK_INT; } }
    static class FileLog { static void e(Throwable error) { errors++; } }
    static class LaunchActivity { static Object instance; }
    static void applySplashTheme(Object activity, LauncherIcon icon) { splash = icon; }
    static class ForegroundDetector {
        static ForegroundDetector getInstance() { return new ForegroundDetector(); }
        boolean isBackground() { return background; }
    }
    static class AndroidUtilities {
        static void cancelRunOnUIThread(Runnable r) { scheduled = null; }
        static void runOnUIThread(Runnable r, long delay) { scheduled = r; }
    }
    static class CherrygramAppearanceConfig {
        static CherrygramAppearanceConfig INSTANCE = new CherrygramAppearanceConfig();
        String getSelectedLauncherIconKey() { return key; }
        void setSelectedLauncherIconKey(String s) { key = s; }
        boolean saveLauncherIconKey(String s) { if (failSave) return false; key = s; return true; }
    }
    record ComponentName(String pkg, String getClassName) {}
    static class ApplicationLoader { static Context applicationContext = new Context(); }
    static class UserConfig { static int selectedAccount; }
    static class ShortcutManagerCompat {
        static void removeAllDynamicShortcuts(Context context) {
            assert context == ctx;
            assert shortcutRemovals == shortcutBuilds;
            shortcutRemovals++;
        }
    }
    static class MediaDataController {
        static MediaDataController getInstance(int account) {
            assert account == UserConfig.selectedAccount;
            return new MediaDataController();
        }
        void buildShortcuts() {
            assert shortcutRemovals == shortcutBuilds + 1;
            shortcutBuilds++;
        }
    }
    static class Context {
        String getPackageName() { return "example.debug"; }
        PackageManager getPackageManager() { return pm; }
    }
    static class PackageManager {
        static final int COMPONENT_ENABLED_STATE_DEFAULT=0, COMPONENT_ENABLED_STATE_ENABLED=1,
                COMPONENT_ENABLED_STATE_DISABLED=2, MATCH_DISABLED_COMPONENTS=512, DONT_KILL_APP=1;
        static class NameNotFoundException extends Exception {}
        record ComponentEnabledSetting(ComponentName component, int state, int flags) {}
        Map<ComponentName,Integer> states = new HashMap<>();
        int batches, writes;
        boolean missing, rejectBatch, rejectDisable, ignoreEnable, ignoreDisable;
        void getActivityInfo(ComponentName c, int flags) throws NameNotFoundException {
            assert flags == MATCH_DISABLED_COMPONENTS;
            if (missing) throw new NameNotFoundException();
        }
        int getComponentEnabledSetting(ComponentName c) {
            assert c.pkg.equals("example.debug") && manifest.contains(c.getClassName);
            return states.getOrDefault(c, 0);
        }
        void setComponentEnabledSetting(ComponentName c, int state, int flags) {
            assert flags == DONT_KILL_APP;
            if (state == 2 && rejectDisable) throw new SecurityException();
            if (state == 2 && ignoreDisable) return;
            if (state == 1 && ignoreEnable) return;
            states.put(c, state);
            writes++;
            assert !enabledAliases(ctx).isEmpty() : "disabled the last launcher";
        }
        void setComponentEnabledSettings(List<ComponentEnabledSetting> changes) {
            assert Build.VERSION.SDK_INT >= 33;
            if (rejectBatch) throw new SecurityException();
            batches++;
            for (var change : changes) setComponentEnabledSetting(change.component, change.state, change.flags);
        }
    }
    static final Set<String> manifest = Set.of(MANIFEST_NAMES);
    static Context ctx = ApplicationLoader.applicationContext;
    static PackageManager pm;
    static String key;
    static LauncherIcon splash;
    static Runnable scheduled;
    static boolean background, failSave;
    static int errors;
    static int shortcutRemovals, shortcutBuilds;
    static void stop(boolean returnQuickly) {
        background = true;
        onAppBackgrounded();
        background = !returnQuickly;
        if (scheduled != null) scheduled.run();
        scheduled = null;
        background = false;
    }
    static void only(LauncherIcon icon) {
        assert enabledAliases(ctx).equals(List.of(icon.getComponentName(ctx))) : enabledAliases(ctx);
    }
    public static void main(String[] args) {
        assert manifest.size() == LauncherIcon.values().length + LEGACY_ALIAS_MIGRATIONS.length;
        for (int api : new int[]{24, 32, 33, 36}) {
            Build.VERSION.SDK_INT = api;
            UserConfig.selectedAccount = api % 3;
            shortcutRemovals = shortcutBuilds = 0;
            pm = new PackageManager();
            key = "";
            tryFixLauncherIconIfNeeded();
            only(LauncherIcon.CHERRY);
            assert trySetIcon(LauncherIcon.TURBO);
            setIcon(LauncherIcon.NOX);
            assert isEnabled(LauncherIcon.NOX) && !isEnabled(LauncherIcon.CHERRY) && splash == LauncherIcon.NOX;
            stop(true);
            assert pm.writes == 0;
            assert shortcutRemovals == 0 && shortcutBuilds == 0;
            switchPending = false; // Simulate process loss before the deferred switch.
            tryFixLauncherIconIfNeeded();
            assert getCurrentIcon() == LauncherIcon.NOX && pm.writes == 0;
            stop(false);
            only(LauncherIcon.NOX);
            assert pm.writes == 2 && pm.batches == (api >= 33 ? 1 : 0);
            assert shortcutRemovals == 1 && shortcutBuilds == 1;
            pm.missing = true;
            assert !trySetIcon(LauncherIcon.TURBO);
            pm.missing = false;
            failSave = true;
            assert !trySetIcon(LauncherIcon.TURBO);
            failSave = false;
            assert getCurrentIcon() == LauncherIcon.NOX && splash == LauncherIcon.NOX;
            assert trySetIcon(LauncherIcon.CHERRY);
            pm.ignoreEnable = api < 33;
            pm.rejectBatch = api >= 33;
            stop(false);
            only(LauncherIcon.NOX);
            pm.ignoreEnable = pm.rejectBatch = false;
            pm.ignoreDisable = true;
            stop(false);
            assert enabledAliases(ctx).size() == 2;
            assert shortcutRemovals == 1 && shortcutBuilds == 1;
            pm.ignoreDisable = false;
            if (api < 33) {
                pm.rejectDisable = true;
                stop(false);
                assert enabledAliases(ctx).size() == 2;
                pm.rejectDisable = false;
            }
            stop(false);
            only(LauncherIcon.CHERRY);
            assert getCurrentIcon() == LauncherIcon.CHERRY;
            assert shortcutRemovals == 2 && shortcutBuilds == 2;
            key = "";
            pm.states.put(new ComponentName(ctx.getPackageName(), CHERRYGRAM_ALIAS_PREFIX + "CG_Icon_Dark_NY"), 1);
            tryFixLauncherIconIfNeeded();
            assert getCurrentIcon() == LauncherIcon.DARK_CHERRY && enabledAliases(ctx).size() == 2;
            stop(false);
            only(LauncherIcon.DARK_CHERRY);
            assert shortcutRemovals == 3 && shortcutBuilds == 3;
            pm.states.put(LauncherIcon.DARK_CHERRY.getComponentName(ctx), 2);
            tryFixLauncherIconIfNeeded();
            only(LauncherIcon.DARK_CHERRY);
            assert shortcutRemovals == 4 && shortcutBuilds == 4;
        }
        assert errors == 14;
        System.out.println("Launcher selection, background changes, failure recovery and shortcut refresh passed");
    }
}
'''
with tempfile.TemporaryDirectory() as directory:
    tmp = Path(directory)
    helper = tmp / 'uz/unnarsx/cherrygram/core/helpers/CGResourcesHelper.java'
    helper.parent.mkdir(parents=True, exist_ok=True)
    helper.write_text('package uz.unnarsx.cherrygram.core.helpers; public final class CGResourcesHelper { public static int invalidations; public static void invalidateNotificationIcons() { invalidations++; } }\n')
    test = tmp / 'LauncherIconController.java'
    names = ','.join(f'"{name}"' for name in aliases)
    test.write_text('import java.util.*;\n' + controller + harness.replace('MANIFEST_NAMES', names))
    classes = tmp / 'classes'
    classes.mkdir()
    subprocess.run(['javac', '-d', str(classes), str(helper), str(test)], check=True)
    subprocess.run(['java', '-ea', '-cp', str(classes), 'LauncherIconController'], check=True)
