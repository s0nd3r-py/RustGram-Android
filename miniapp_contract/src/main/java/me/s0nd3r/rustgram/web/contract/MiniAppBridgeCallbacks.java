package me.s0nd3r.rustgram.web.contract;

/**
 * Unified callback bridge invoked by either GeckoView (WebExtension port) or System WebView
 * whenever a Mini App triggers TelegramWebviewProxy or navigation/lifecycle events.
 */
public interface MiniAppBridgeCallbacks {
    void onPostEvent(String sourceOrigin, String eventType, String eventData);
    void onPageStarted(String url);
    void onPageFinished(String url, boolean canGoBack, boolean canGoForward);
    void onProgressChanged(float progress);
    void onTitleChanged(String title);
    void onError(int errorCode, String description);
    boolean shouldOverrideUrl(String url, boolean hasGesture, boolean isNewWindow);
}
