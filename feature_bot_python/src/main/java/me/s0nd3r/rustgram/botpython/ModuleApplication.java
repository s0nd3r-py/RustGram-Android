package me.s0nd3r.rustgram.botpython;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;

import java.io.File;

/** Application facade retained by Chaquopy for module assets and Java imports. */
public final class ModuleApplication extends Application {
    private final AssetManager moduleAssets;
    private final ApplicationInfo moduleInfo;

    public ModuleApplication(Context host, String apkPath, File nativeLibDir) throws Exception {
        Context app = host.getApplicationContext();
        if (app == null) app = host;
        attachBaseContext(app);
        moduleAssets = AssetManager.class.getDeclaredConstructor().newInstance();
        java.lang.reflect.Method addAssetPath = AssetManager.class.getMethod("addAssetPath", String.class);
        // Keep module assets last so its Chaquopy build.json wins over host assets.
        String hostApk = app.getApplicationInfo().sourceDir;
        if (hostApk != null && !hostApk.isEmpty()) addAssetPath.invoke(moduleAssets, hostApk);
        if (apkPath.isEmpty() || (Integer) addAssetPath.invoke(moduleAssets, apkPath) == 0) {
            throw new IllegalStateException("Unable to open Python module assets");
        }
        moduleInfo = new ApplicationInfo(app.getApplicationInfo());
        moduleInfo.nativeLibraryDir = nativeLibDir.getAbsolutePath();
        moduleInfo.sourceDir = apkPath;
        moduleInfo.publicSourceDir = apkPath;
    }

    @Override public AssetManager getAssets() { return moduleAssets; }
    @Override public ApplicationInfo getApplicationInfo() { return moduleInfo; }
    @Override public ClassLoader getClassLoader() { return ModuleApplication.class.getClassLoader(); }
    @Override public Context getApplicationContext() { return this; }
}
