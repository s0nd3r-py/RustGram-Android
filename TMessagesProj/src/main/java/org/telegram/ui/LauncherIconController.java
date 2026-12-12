package org.telegram.ui;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.text.TextUtils;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.Theme;

import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.preferences.cells.LauncherIconDrawable;

public class LauncherIconController {
    private static final String CHERRYGRAM_ALIAS_PREFIX = "uz.unnarsx.cherrygram.";

    private static final String[][] LEGACY_ALIAS_MIGRATIONS = {
            {"CG_Icon_Dark_NY", "CG_Icon_Dark"},
            {"CG_Icon_Dark_Bra", "CG_Icon_Dark"},
            {"CG_Icon_White_Cherry_Bra", "CG_Icon_White_Cherry"},
            {"CG_Icon_Violet_Sunset_Bra", "CG_Icon_Violet_Sunset"},
            {"CG_Icon_Palms_Bra", "CG_Icon_Palms"},
    };

    private static LauncherIcon findIconByKey(String key) {
        if (TextUtils.isEmpty(key)) {
            return null;
        }
        String normalized = key;
        for (String[] pair : LEGACY_ALIAS_MIGRATIONS) {
            if (TextUtils.equals(pair[0], key)) {
                normalized = pair[1];
                break;
            }
        }
        for (LauncherIcon icon : LauncherIcon.values()) {
            if (TextUtils.equals(icon.key, normalized)) {
                return icon;
            }
        }
        return null;
    }

    private static boolean isComponentEnabled(PackageManager pm, ComponentName component, boolean manifestDefaultEnabled) {
        try {
            int state = pm.getComponentEnabledSetting(component);
            return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || (state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && manifestDefaultEnabled);
        } catch (Throwable e) {
            FileLog.e(e);
            return manifestDefaultEnabled;
        }
    }

    private static boolean isComponentExplicitlyEnabled(PackageManager pm, ComponentName component) {
        try {
            return pm.getComponentEnabledSetting(component) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        } catch (Throwable e) {
            FileLog.e(e);
            return false;
        }
    }

    public static synchronized void tryFixLauncherIconIfNeeded() {
        cachedCurrentIcon = null;
        Context ctx = ApplicationLoader.applicationContext;
        PackageManager pm = ctx.getPackageManager();
        String savedKey = CherrygramAppearanceConfig.INSTANCE.getSelectedLauncherIconKey();
        LauncherIcon savedIcon = findIconByKey(savedKey);

        int enabledCount = 0;
        int legacyEnabledCount = 0;
        LauncherIcon firstExplicit = null;
        LauncherIcon savedExplicit = null;
        LauncherIcon firstEnabled = null;
        LauncherIcon legacyTarget = null;

        for (LauncherIcon icon : LauncherIcon.values()) {
            ComponentName cn = icon.getComponentName(ctx);
            if (isComponentEnabled(pm, cn, icon == LauncherIcon.CHERRY)) {
                enabledCount++;
                if (firstEnabled == null) {
                    firstEnabled = icon;
                }
                if (isComponentExplicitlyEnabled(pm, cn)) {
                    if (firstExplicit == null) {
                        firstExplicit = icon;
                    }
                    if (icon == savedIcon) {
                        savedExplicit = icon;
                    }
                }
            }
        }

        for (String[] pair : LEGACY_ALIAS_MIGRATIONS) {
            ComponentName legacyCn = new ComponentName(ctx.getPackageName(), CHERRYGRAM_ALIAS_PREFIX + pair[0]);
            if (isComponentEnabled(pm, legacyCn, false)) {
                enabledCount++;
                legacyEnabledCount++;
                if (legacyTarget == null) {
                    legacyTarget = findIconByKey(pair[1]);
                }
            }
        }

        if (enabledCount == 1 && legacyEnabledCount == 0 && firstEnabled != null) {
            if (!TextUtils.equals(savedKey, firstEnabled.key)) {
                CherrygramAppearanceConfig.INSTANCE.setSelectedLauncherIconKey(firstEnabled.key);
            }
            return;
        }

        LauncherIcon target = savedExplicit != null ? savedExplicit
                : (legacyTarget != null ? legacyTarget
                : (firstExplicit != null ? firstExplicit
                : (savedIcon != null ? savedIcon : LauncherIcon.CHERRY)));
        setIcon(target);
    }

    public static boolean isEnabled(LauncherIcon icon) {
        if (icon == null) return false;
        Context ctx = ApplicationLoader.applicationContext;
        return isComponentEnabled(ctx.getPackageManager(), icon.getComponentName(ctx), icon == LauncherIcon.CHERRY);
    }

    public static synchronized void setIcon(LauncherIcon icon) {
        if (icon == null) return;
        // Resolve the actual enabled component again after the switch, including partial PM failures.
        cachedCurrentIcon = null;
        CherrygramAppearanceConfig.INSTANCE.setSelectedLauncherIconKey(icon.key);
        Context ctx = ApplicationLoader.applicationContext;
        PackageManager pm = ctx.getPackageManager();
        for (LauncherIcon i : LauncherIcon.values()) {
            try {
                pm.setComponentEnabledSetting(
                        i.getComponentName(ctx),
                        i == icon ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                );
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        for (String[] pair : LEGACY_ALIAS_MIGRATIONS) {
            try {
                pm.setComponentEnabledSetting(
                        new ComponentName(ctx.getPackageName(), CHERRYGRAM_ALIAS_PREFIX + pair[0]),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                );
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }
        appliedSplashTheme = 0;
        applySplashTheme(LaunchActivity.instance, icon);
    }

    public enum LauncherIcon {
        CHERRY("CG_Icon_Cherry", R.drawable.icon_background_default, R.drawable.icon_foreground_cherry, R.string.CG_AppName, R.style.Theme_CG_Splash_Cherry_Light, R.style.Theme_CG_Splash_Cherry_Night),
        DARK_CHERRY("CG_Icon_Dark", R.drawable.icon_background_dark, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Dark, R.style.Theme_CG_Splash_Dark_Light, R.style.Theme_CG_Splash_Dark_Night),
        WHITE_CHERRY("CG_Icon_White_Cherry", R.drawable.icon_background_white, R.drawable.icon_foreground_cherry_white, R.string.AP_ChangeIcon_White, R.style.Theme_CG_Splash_White_Light, R.style.Theme_CG_Splash_White_Night),
        LAGUNA_CHERRY("CG_Icon_Laguna", R.drawable.icon_background_laguna, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Laguna, R.style.Theme_CG_Splash_Laguna_Light, R.style.Theme_CG_Splash_Laguna_Night),
        AQUA_CHERRY("CG_Icon_Aqua", R.drawable.icon_background_aqua, R.drawable.icon_foreground_cherry, R.string.AppIconAqua, R.style.Theme_CG_Splash_Aqua_Light, R.style.Theme_CG_Splash_Aqua_Night),
        GREEN_CHERRY("CG_Icon_Green", R.drawable.icon_background_green, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Green, R.style.Theme_CG_Splash_Green_Light, R.style.Theme_CG_Splash_Green_Night),
        LAVANDA_CHERRY("CG_Icon_Lavanda", R.drawable.icon_background_lavanda, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Lavanda, R.style.Theme_CG_Splash_Lavanda_Light, R.style.Theme_CG_Splash_Lavanda_Night),
        VIOLET_SUNSET_CHERRY("CG_Icon_Violet_Sunset", R.drawable.icon_background_violet_sunset, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Violet_Sunset, R.style.Theme_CG_Splash_Violet_Sunset_Light, R.style.Theme_CG_Splash_Violet_Sunset_Night),
        SUNSET_CHERRY("CG_Icon_Sunset", R.drawable.icon_background_sunset, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Sunset, R.style.Theme_CG_Splash_Sunset_Light, R.style.Theme_CG_Splash_Sunset_Night),
        SUNRISE_CHERRY("CG_Icon_Sunrise", R.drawable.icon_background_sunrise, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Sunrise, R.style.Theme_CG_Splash_Sunrise_Light, R.style.Theme_CG_Splash_Sunrise_Night),
        PALMS_CHERRY("CG_Icon_Palms", R.drawable.icon_background_palms, R.drawable.icon_foreground_cherry, R.string.AP_ChangeIcon_Palms, R.style.Theme_CG_Splash_Palms_Light, R.style.Theme_CG_Splash_Palms_Night),
        TURBO_CHERRY("CG_Icon_Turbo", R.drawable.icon_5_background_sa, R.drawable.icon_foreground_cherry, R.string.AppIconTurbo, R.style.Theme_CG_Splash_Turbo_Cherry_Light, R.style.Theme_CG_Splash_Turbo_Cherry_Night),
        NOX_CHERRY("CG_Icon_Night", R.mipmap.icon_2_background_sa, R.drawable.icon_foreground_cherry, R.string.AppIconNox, R.style.Theme_CG_Splash_Nox_Cherry_Light, R.style.Theme_CG_Splash_Nox_Cherry_Night),

        PREMIUM("PremiumIcon", R.drawable.icon_3_background_sa, R.mipmap.icon_3_foreground, R.string.AppIconPremium, R.style.Theme_CG_Splash_Premium_Light, R.style.Theme_CG_Splash_Premium_Night, false),
        TURBO("TurboIcon", R.drawable.icon_5_background_sa, R.mipmap.icon_5_foreground, R.string.AppIconTurbo, R.style.Theme_CG_Splash_Turbo_Light, R.style.Theme_CG_Splash_Turbo_Night, false),
        NOX("NoxIcon", R.mipmap.icon_2_background_sa, R.drawable.icon_foreground, R.string.AppIconNox, R.style.Theme_CG_Splash_Nox_Light, R.style.Theme_CG_Splash_Nox_Night, false);

        public final String key;
        public final int background;
        public final int foreground;
        public final int title;
        public final boolean premium;

        private ComponentName componentName;

        public ComponentName getComponentName(Context ctx) {
            if (componentName == null) {
                componentName = new ComponentName(ctx.getPackageName(), "uz.unnarsx.cherrygram." + key);
            }
            return componentName;
        }

        LauncherIcon(String key, int background, int foreground, int title, int splashThemeLight, int splashThemeNight) {
            this(key, background, foreground, title, splashThemeLight, splashThemeNight, false);
        }

        LauncherIcon(String key, int background, int foreground, int title, int splashThemeLight, int splashThemeNight, boolean premium) {
            this.key = key;
            this.background = background;
            this.foreground = foreground;
            this.title = title;
            this.splashThemeLight = splashThemeLight;
            this.splashThemeNight = splashThemeNight;
            this.premium = premium;
        }

        public final int splashThemeLight;
        public final int splashThemeNight;
    }

    private static int appliedSplashTheme;
    private static String lastTaskIconKey;
    private static int lastTaskColor;
    private static LauncherIcon cachedCurrentIcon;
    private static String cachedCurrentIconKey;

    public static synchronized LauncherIcon getCurrentIcon() {
        String savedKey = CherrygramAppearanceConfig.INSTANCE.getSelectedLauncherIconKey();
        if (cachedCurrentIcon != null && TextUtils.equals(savedKey, cachedCurrentIconKey)) {
            return cachedCurrentIcon;
        }
        cachedCurrentIcon = resolveCurrentIcon(savedKey);
        cachedCurrentIconKey = savedKey;
        return cachedCurrentIcon;
    }

    private static LauncherIcon resolveCurrentIcon(String savedKey) {
        Context ctx = ApplicationLoader.applicationContext;
        PackageManager pm = ctx.getPackageManager();
        LauncherIcon savedIcon = findIconByKey(savedKey);

        LauncherIcon firstEnabled = null;
        for (LauncherIcon icon : LauncherIcon.values()) {
            ComponentName cn = icon.getComponentName(ctx);
            if (isComponentEnabled(pm, cn, icon == LauncherIcon.CHERRY)) {
                if (isComponentExplicitlyEnabled(pm, cn)) {
                    if (savedIcon == null || icon == savedIcon) {
                        return icon;
                    }
                }
                if (firstEnabled == null) {
                    firstEnabled = icon;
                }
            }
        }
        for (String[] pair : LEGACY_ALIAS_MIGRATIONS) {
            ComponentName legacyCn = new ComponentName(ctx.getPackageName(), CHERRYGRAM_ALIAS_PREFIX + pair[0]);
            if (isComponentEnabled(pm, legacyCn, false)) {
                LauncherIcon migrated = findIconByKey(pair[1]);
                if (migrated != null) {
                    return migrated;
                }
            }
        }
        if (firstEnabled != null) {
            return firstEnabled;
        }
        return savedIcon != null ? savedIcon : LauncherIcon.CHERRY;
    }

    public static void applySplashTheme(Activity activity, LauncherIcon icon) {
        if (activity == null) return;
        if (icon == null) {
            icon = getCurrentIcon();
        }
        boolean dark = Theme.getActiveTheme() != null && Theme.getActiveTheme().isDark();
        if (Build.VERSION.SDK_INT >= 33) {
            int theme = dark ? icon.splashThemeNight : icon.splashThemeLight;
            if (theme == 0) {
                theme = dark ? R.style.Theme_CG_Splash_Base_Night : R.style.Theme_CG_Splash_Base_Light;
            }
            if (theme != appliedSplashTheme) {
                try {
                    activity.getSplashScreen().setSplashScreenTheme(theme);
                    appliedSplashTheme = theme;
                } catch (Throwable e) {
                    FileLog.e(e);
                }
            }
        }
        syncTaskDescription(activity, icon);
    }

    public static void syncTaskDescription(Activity activity, LauncherIcon icon) {
        if (activity == null || icon == null) return;
        try {
            int primaryColor = Theme.getColor(Theme.key_actionBarDefault);
            if (primaryColor == 0) {
                primaryColor = Color.parseColor("#1D2733");
            }
            primaryColor |= 0xFF000000;
            if (TextUtils.equals(lastTaskIconKey, icon.key) && lastTaskColor == primaryColor) {
                return;
            }
            int size = AndroidUtilities.dp(48);
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            LauncherIconDrawable drawable = new LauncherIconDrawable(activity, icon, size);
            drawable.setBounds(0, 0, size, size);
            drawable.draw(canvas);
            String title = LocaleController.getString(R.string.CG_AppName);
            activity.setTaskDescription(new ActivityManager.TaskDescription(title, bmp, primaryColor));
            lastTaskIconKey = icon.key;
            lastTaskColor = primaryColor;
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }
}
