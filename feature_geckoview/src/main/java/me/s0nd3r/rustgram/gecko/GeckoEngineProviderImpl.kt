package me.s0nd3r.rustgram.gecko

import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import me.s0nd3r.rustgram.web.contract.MiniAppBridgeCallbacks
import me.s0nd3r.rustgram.web.contract.MiniAppEngineInstance
import me.s0nd3r.rustgram.web.contract.MiniAppEngineProvider
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Dynamically loaded GeckoView 150 implementation of [MiniAppEngineProvider].
 * Compiled inside :feature_geckoview APK and loaded via DexClassLoader on demand.
 */
class GeckoEngineProviderImpl : MiniAppEngineProvider {

    companion object {
        private const val BRIDGE_EXT_ID = "miniapp@rustgram.app"
        private const val BRIDGE_NATIVE_APP = "rustgramMiniAppBridge"

        @Volatile
        private var runtime: GeckoRuntime? = null

        @Volatile
        private var installedExtension: WebExtension? = null

        private val runtimeLock = Any()
        private val mainHandler = Handler(Looper.getMainLooper())
        private val activeSessions = Collections.synchronizedMap(IdentityHashMap<GeckoSession, GeckoEngineInstanceImpl>())
        private val childDelegates = ConcurrentHashMap<Any, Service>()

        private fun getOrCreateRuntime(
            appContext: Context,
            featureApkPath: String,
            extensionAssetUri: String,
            isDarkTheme: Boolean
        ): GeckoRuntime {
            runtime?.let { existing ->
                existing.settings.preferredColorScheme =
                    if (isDarkTheme) GeckoRuntimeSettings.COLOR_SCHEME_DARK
                    else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                return existing
            }
            synchronized(runtimeLock) {
                runtime?.let { return it }
                val args = if (featureApkPath.isNotEmpty()) {
                    arrayOf("-greomni", featureApkPath)
                } else {
                    emptyArray()
                }
                val settings = GeckoRuntimeSettings.Builder()
                    .arguments(args)
                    .javaScriptEnabled(true)
                    .webManifest(true)
                    .extensionsWebAPIEnabled(true)
                    .isolatedProcessEnabled(false)
                    .appZygoteProcessEnabled(false)
                    .remoteDebuggingEnabled(false)
                    .consoleOutput(false)
                    .preferredColorScheme(
                        if (isDarkTheme) GeckoRuntimeSettings.COLOR_SCHEME_DARK
                        else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
                    )
                    .build()

                val created = GeckoRuntime.create(appContext, settings)
                if (extensionAssetUri.isNotEmpty()) {
                    installBridgeExtension(created, extensionAssetUri)
                }
                runtime = created
                return created
            }
        }

        private fun installBridgeExtension(geckoRuntime: GeckoRuntime, extensionAssetUri: String) {
            geckoRuntime.webExtensionController
                .ensureBuiltIn(extensionAssetUri, BRIDGE_EXT_ID)
                .accept(
                    { ext ->
                        if (ext != null) {
                            ext.setMessageDelegate(sharedMessageDelegate, BRIDGE_NATIVE_APP)
                            installedExtension = ext
                        }
                    },
                    { _ -> }
                )
        }

        private val sharedMessageDelegate = object : WebExtension.MessageDelegate {
            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender
            ): GeckoResult<Any>? {
                val targetSession = sender.session ?: return null
                val instance = activeSessions[targetSession] ?: return null
                if (message is JSONObject) {
                    instance.handleBridgePayload(message)
                }
                return null
            }

            override fun onConnect(port: WebExtension.Port) {
                val targetSession = port.sender?.session
                val instance = if (targetSession != null) activeSessions[targetSession] else null
                if (instance == null) {
                    port.disconnect()
                    return
                }
                instance.attachPort(port)
            }
        }
    }

    override fun getEngineName(): String = "GeckoView 150"

    override fun isAvailable(appContext: Any): Boolean = appContext is Context

    override fun createEngine(
        activityContext: Any,
        featureApkPath: String,
        extensionAssetUri: String,
        userAgent: String,
        isDarkTheme: Boolean,
        callbacks: MiniAppBridgeCallbacks
    ): MiniAppEngineInstance {
        val ctx = activityContext as Context
        val appCtx = ctx.applicationContext ?: ctx
        val geckoRuntime = getOrCreateRuntime(appCtx, featureApkPath, extensionAssetUri, isDarkTheme)
        if (installedExtension == null && extensionAssetUri.isNotEmpty()) {
            installBridgeExtension(geckoRuntime, extensionAssetUri)
        }
        return GeckoEngineInstanceImpl(ctx, geckoRuntime, userAgent, isDarkTheme, callbacks)
    }

    override fun handleChildServiceCreate(serviceInstance: Any, serviceSimpleName: String): Boolean {
        val proxyService = serviceInstance as? Service ?: return false
        val targetClassName = when (serviceSimpleName) {
            "MediaManager" -> "org.mozilla.gecko.media.MediaManager"
            "CrashHelper" -> "org.mozilla.gecko.crashhelper.CrashHelper"
            else -> "org.mozilla.gecko.process.GeckoChildProcessServices\$$serviceSimpleName"
        }
        return try {
            val clazz = Class.forName(targetClassName, true, javaClass.classLoader)
            val realService = clazz.getDeclaredConstructor().newInstance() as Service
            val attachMethod = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
            attachMethod.isAccessible = true
            attachMethod.invoke(realService, proxyService)
            realService.onCreate()
            childDelegates[proxyService] = realService
            true
        } catch (t: Throwable) {
            false
        }
    }

    override fun handleChildServiceBind(serviceInstance: Any, intentObject: Any?): Any? {
        val delegate = childDelegates[serviceInstance] ?: return null
        return delegate.onBind(intentObject as? Intent)
    }

    override fun handleChildServiceUnbind(serviceInstance: Any, intentObject: Any?): Boolean {
        val delegate = childDelegates[serviceInstance] ?: return false
        return delegate.onUnbind(intentObject as? Intent)
    }

    override fun handleChildServiceDestroy(serviceInstance: Any) {
        val delegate = childDelegates.remove(serviceInstance) ?: return
        try {
            delegate.onDestroy()
        } catch (_: Throwable) {
        }
    }

    private class GeckoEngineInstanceImpl(
        context: Context,
        private val geckoRuntime: GeckoRuntime,
        userAgent: String,
        isDarkTheme: Boolean,
        private val callbacks: MiniAppBridgeCallbacks
    ) : MiniAppEngineInstance {

        private val geckoView = GeckoView(context)
        private val sessionSettings = GeckoSessionSettings.Builder()
            .allowJavascript(true)
            .displayMode(GeckoSessionSettings.DISPLAY_MODE_STANDALONE)
            .suspendMediaWhenInactive(true)
            .apply {
                if (userAgent.isNotEmpty()) {
                    userAgentOverride(userAgent)
                }
            }
            .build()
        private val session = GeckoSession(sessionSettings)

        @Volatile
        private var currentUrl: String = ""

        @Volatile
        private var canGoBackFlag: Boolean = false

        @Volatile
        private var canGoForwardFlag: Boolean = false

        @Volatile
        private var scrollYValue: Int = 0

        @Volatile
        private var destroyed: Boolean = false

        @Volatile
        private var activePort: WebExtension.Port? = null

        private val pendingReceiveEvents = ArrayList<Pair<String, String>>()

        init {
            geckoView.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW)
            geckoView.coverUntilFirstPaint(if (isDarkTheme) Color.BLACK else Color.WHITE)
            geckoView.isVerticalScrollBarEnabled = false

            activeSessions[session] = this

            session.navigationDelegate = object : GeckoSession.NavigationDelegate {
                override fun onLocationChange(
                    session: GeckoSession,
                    url: String?,
                    perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                    hasUserGesture: Boolean?
                ) {
                    if (!url.isNullOrEmpty()) {
                        currentUrl = url
                    }
                }

                override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                    canGoBackFlag = canGoBack
                }

                override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                    canGoForwardFlag = canGoForward
                }

                override fun onLoadRequest(
                    session: GeckoSession,
                    request: GeckoSession.NavigationDelegate.LoadRequest
                ): GeckoResult<AllowOrDeny> {
                    val isNewWindow = request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW
                    val blocked = callbacks.shouldOverrideUrl(request.uri, request.hasUserGesture, isNewWindow)
                    return if (blocked) GeckoResult.deny() else GeckoResult.allow()
                }

                override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                    callbacks.shouldOverrideUrl(uri, true, true)
                    return null
                }

                override fun onLoadError(
                    session: GeckoSession,
                    uri: String?,
                    error: WebRequestError
                ): GeckoResult<String>? {
                    mainHandler.post {
                        callbacks.onError(error.code, error.category.toString())
                    }
                    return null
                }
            }

            session.progressDelegate = object : GeckoSession.ProgressDelegate {
                override fun onPageStart(session: GeckoSession, url: String) {
                    currentUrl = url
                    mainHandler.post {
                        callbacks.onPageStarted(url)
                    }
                }

                override fun onProgressChange(session: GeckoSession, progress: Int) {
                    val normalized = (progress / 100f).coerceIn(0f, 1f)
                    mainHandler.post {
                        callbacks.onProgressChanged(normalized)
                    }
                }

                override fun onPageStop(session: GeckoSession, success: Boolean) {
                    mainHandler.post {
                        if (success) {
                            callbacks.onPageFinished(currentUrl, canGoBackFlag, canGoForwardFlag)
                        }
                    }
                }
            }

            session.contentDelegate = object : GeckoSession.ContentDelegate {
                override fun onTitleChange(session: GeckoSession, title: String?) {
                    if (!title.isNullOrEmpty()) {
                        mainHandler.post {
                            callbacks.onTitleChanged(title)
                        }
                    }
                }
            }

            session.scrollDelegate = object : GeckoSession.ScrollDelegate {
                override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                    scrollYValue = scrollY.coerceAtLeast(0)
                }
            }

            session.open(geckoRuntime)
            geckoView.setSession(session)
        }

        fun attachPort(port: WebExtension.Port) {
            activePort = port
            port.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    if (message is JSONObject) {
                        handleBridgePayload(message)
                    }
                }

                override fun onDisconnect(port: WebExtension.Port) {
                    if (activePort === port) {
                        activePort = null
                    }
                }
            })
            val toFlush: List<Pair<String, String>>
            synchronized(pendingReceiveEvents) {
                toFlush = ArrayList(pendingReceiveEvents)
                pendingReceiveEvents.clear()
            }
            for ((evt, json) in toFlush) {
                sendReceiveEventOnPort(port, evt, json)
            }
        }

        fun handleBridgePayload(obj: JSONObject) {
            if (destroyed) return
            val type = obj.optString("type", "")
            if (type != "postEvent") return
            val origin = obj.optString("origin", "")
            val eventType = obj.optString("eventType", "")
            if (eventType.isEmpty()) return
            val eventData = if (obj.isNull("eventData")) null else obj.optString("eventData", null)
            mainHandler.post {
                if (!destroyed) {
                    callbacks.onPostEvent(origin, eventType, eventData)
                }
            }
        }

        private fun sendReceiveEventOnPort(port: WebExtension.Port, eventType: String, eventDataJson: String) {
            try {
                val msg = JSONObject()
                msg.put("type", "receiveEvent")
                msg.put("eventType", eventType)
                msg.put("eventData", eventDataJson)
                port.postMessage(msg)
            } catch (_: Throwable) {
            }
        }

        override fun getViewObject(): Any = geckoView

        override fun loadUrl(url: String) {
            if (destroyed) return
            currentUrl = url
            session.loadUri(url)
        }

        override fun reload() {
            if (!destroyed) {
                session.reload()
            }
        }

        override fun stopLoading() {
            if (!destroyed) {
                session.stop()
            }
        }

        override fun evaluateJavascript(script: String) {
            if (destroyed || script.isEmpty()) return
            // Fast path for Telegram WebView.receiveEvent('evt', json) calls from BotSensors/legacy callers
            if (script.startsWith("window.Telegram.WebView.receiveEvent('")) {
                val endEvt = script.indexOf("', ", 38)
                val endJson = script.lastIndexOf(");")
                if (endEvt > 38 && endJson > endEvt + 3) {
                    val evt = script.substring(38, endEvt)
                    val dataJson = script.substring(endEvt + 3, endJson)
                    notifyTelegramEvent(evt, dataJson)
                    return
                }
            }
            session.loadUri("javascript:$script")
        }

        override fun notifyTelegramEvent(eventType: String, eventDataJson: String) {
            if (destroyed) return
            val port = activePort
            if (port != null) {
                sendReceiveEventOnPort(port, eventType, eventDataJson)
            } else {
                synchronized(pendingReceiveEvents) {
                    if (pendingReceiveEvents.size < 64) {
                        pendingReceiveEvents.add(eventType to eventDataJson)
                    }
                }
            }
        }

        override fun onResume() {
            if (!destroyed) {
                session.setActive(true)
            }
        }

        override fun onPause() {
            if (!destroyed) {
                session.setActive(false)
            }
        }

        override fun destroy() {
            if (destroyed) return
            destroyed = true
            activeSessions.remove(session)
            try {
                activePort?.disconnect()
            } catch (_: Throwable) {
            }
            activePort = null
            try {
                geckoView.releaseSession()
            } catch (_: Throwable) {
            }
            try {
                session.close()
            } catch (_: Throwable) {
            }
        }

        override fun canGoBack(): Boolean = canGoBackFlag

        override fun goBack() {
            if (!destroyed) {
                session.goBack()
            }
        }

        override fun canGoForward(): Boolean = canGoForwardFlag

        override fun goForward() {
            if (!destroyed) {
                session.goForward()
            }
        }

        override fun getCurrentUrl(): String = currentUrl

        override fun getScrollY(): Int = scrollYValue

        override fun canScrollHorizontally(direction: Int): Boolean = geckoView.canScrollHorizontally(direction)

        override fun setBackgroundColor(color: Int) {
            geckoView.setBackgroundColor(color)
        }

        override fun setPreferredColorScheme(nightMode: Int) {
            geckoRuntime.settings.preferredColorScheme =
                if (nightMode != 0) GeckoRuntimeSettings.COLOR_SCHEME_DARK
                else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
        }
    }
}
