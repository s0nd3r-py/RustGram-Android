package me.s0nd3r.rustgram.web.contract;

/**
 * Entry point implemented by dynamically loaded browser modules (:feature_geckoview) and resolved
 * from the host app via DexClassLoader.
 */
public interface MiniAppEngineProvider {
    String getEngineName();
    boolean isAvailable(Object appContext);

    MiniAppEngineInstance createEngine(
        Object activityContext,
        String featureApkPath,
        String extensionAssetUri,
        String userAgent,
        boolean isDarkTheme,
        MiniAppBridgeCallbacks callbacks
    );

    boolean handleChildServiceCreate(Object serviceInstance, String serviceSimpleName);
    Object handleChildServiceBind(Object serviceInstance, Object intentObject);
    boolean handleChildServiceUnbind(Object serviceInstance, Object intentObject);
    void handleChildServiceDestroy(Object serviceInstance);
}
