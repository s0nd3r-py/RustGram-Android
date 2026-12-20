package me.s0nd3r.rustgram.botstudio.contract;

import java.io.File;
import java.util.List;
import java.util.Map;

public interface BotRuntimeProvider {
    String getLanguageId();
    String getRuntimeVersion();

    /**
     * Ensures the runtime is initialized using the host context plus optional downloaded APK path.
     */
    boolean initialize(Object hostContext, String featureApkPath, File nativeLibDir);

    default String getInitializationError() { return null; }

    BotExitResult runScript(
            String botId,
            File botSrcDir,
            File botVenvDir,
            File botDataDir,
            String entryFile,
            String botToken,
            Map<String, String> env,
            BotLogSink logSink,
            BotExecutionControl control
    );

    /** Requests asynchronous cancellation of a currently executing bot thread. */
    void requestStop(String botId);

    BotPipResult installPackages(
            File botVenvDir,
            List<String> packages,
            BotLogSink logSink
    );

    List<String> listInstalledPackages(File botVenvDir);

    /**
     * Optional CPython compatibility hook runner for .plugin scripts.
     * Returns [status, text, error] where status is default | modified | cancelled | error,
     * or null if unsupported.
     */
    default String[] runPluginSendHook(String pluginId, String sourceCode, String settingsJson, String message) {
        return null;
    }

    default boolean initPluginStorage(String pluginsDir) {
        return false;
    }

    default String[] loadPlugin(String pluginId, String sourceCode, String settingsJson) {
        return null;
    }

    default boolean unloadPlugin(String pluginId) {
        return false;
    }

    default boolean dispatchPluginAppEvent(String eventName) {
        return false;
    }

    default String getPluginSettingsSchema(String pluginId, String sourceCode, String settingsJson) {
        return null;
    }

    default String[] applyPluginSettingChange(String pluginId, String sourceCode, String settingsJson, String key, String valueStr) {
        return null;
    }

    default String[] invokePluginTextClick(String pluginId, String sourceCode, String settingsJson, int itemIndex) {
        return null;
    }

    default boolean clearPluginSettings(String pluginId) {
        return false;
    }
}
