package me.s0nd3r.rustgram.web.contract;

/**
 * Engine-agnostic Mini App session handle hosted inside BotWebViewContainer.
 */
public interface MiniAppEngineInstance {
    /** Returns the Android View to embed inside BotWebViewContainer (opaque Object in java-library). */
    Object getViewObject();
    void loadUrl(String url);
    void reload();
    void stopLoading();
    void evaluateJavascript(String script);
    void notifyTelegramEvent(String eventType, String eventDataJson);
    void onResume();
    void onPause();
    void destroy();
    boolean canGoBack();
    void goBack();
    boolean canGoForward();
    void goForward();
    String getCurrentUrl();
    int getScrollY();
    boolean canScrollHorizontally(int direction);
    void setBackgroundColor(int color);
    void setPreferredColorScheme(int nightMode);
}
