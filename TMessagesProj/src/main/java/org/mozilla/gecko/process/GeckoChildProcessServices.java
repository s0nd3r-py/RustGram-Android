package org.mozilla.gecko.process;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import me.s0nd3r.rustgram.web.GeckoModuleManager;

/**
 * Thin base-APK service delegates for GeckoView multi-process architecture.
 * Actual implementation is loaded dynamically from :feature_geckoview when installed.
 */
public class GeckoChildProcessServices {

    private static abstract class ProxyService extends Service {
        private final String simpleName;

        ProxyService(String simpleName) {
            this.simpleName = simpleName;
        }

        @Override
        public void onCreate() {
            super.onCreate();
            GeckoModuleManager.handleChildServiceCreate(this, simpleName);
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

    public static final class tab0 extends ProxyService { public tab0() { super("tab0"); } }
    public static final class tab1 extends ProxyService { public tab1() { super("tab1"); } }
    public static final class tab2 extends ProxyService { public tab2() { super("tab2"); } }
    public static final class tab3 extends ProxyService { public tab3() { super("tab3"); } }
    public static final class tab4 extends ProxyService { public tab4() { super("tab4"); } }
    public static final class socket extends ProxyService { public socket() { super("socket"); } }
    public static final class gpu extends ProxyService { public gpu() { super("gpu"); } }
    public static final class utility extends ProxyService { public utility() { super("utility"); } }
    public static final class rdd extends ProxyService { public rdd() { super("rdd"); } }
    public static final class gmplugin extends ProxyService { public gmplugin() { super("gmplugin"); } }
}
