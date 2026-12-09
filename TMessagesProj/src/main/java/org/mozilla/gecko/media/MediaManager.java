package org.mozilla.gecko.media;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import me.s0nd3r.rustgram.web.GeckoModuleManager;

/**
 * Thin base-APK delegate for GeckoView MediaManager process.
 */
public final class MediaManager extends Service {
    @Override
    public void onCreate() {
        super.onCreate();
        GeckoModuleManager.handleChildServiceCreate(this, "MediaManager");
    }

    @Override
    public IBinder onBind(Intent intent) {
        return GeckoModuleManager.handleChildServiceBind(this, intent);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        return GeckoModuleManager.handleChildServiceUnbind(this, intent);
    }

    @Override
    public void onDestroy() {
        GeckoModuleManager.handleChildServiceDestroy(this);
        super.onDestroy();
    }
}
