(function () {
    "use strict";

    let port = null;
    try {
        port = browser.runtime.connectNative("rustgramMiniAppBridge");
    } catch (e) {
        return;
    }

    function sendPostEvent(eventType, eventData) {
        if (!port) return;
        let serializedData = null;
        if (eventData !== undefined && eventData !== null) {
            serializedData = (typeof eventData === "string") ? eventData : JSON.stringify(eventData);
        }
        try {
            port.postMessage({
                type: "postEvent",
                origin: (window.location && window.location.origin) ? window.location.origin : "",
                eventType: String(eventType || ""),
                eventData: serializedData
            });
        } catch (err) {
            // Ignore disconnected port during teardown
        }
    }

    try {
        const proxyObj = createObjectIn(window, { defineAs: "TelegramWebviewProxy" });
        exportFunction(sendPostEvent, proxyObj, { defineAs: "postEvent" });
    } catch (e) {
        // Fallback when Xray helpers are restricted
        if (window.wrappedJSObject) {
            const w = window.wrappedJSObject;
            w.TelegramWebviewProxy = cloneInto({
                postEvent: exportFunction(sendPostEvent, w)
            }, w, { cloneFunctions: true });
        }
    }

    port.onMessage.addListener(function (msg) {
        if (!msg || typeof msg !== "object") return;
        if (msg.type === "receiveEvent") {
            const w = window.wrappedJSObject || window;
            if (w && w.Telegram && w.Telegram.WebView && typeof w.Telegram.WebView.receiveEvent === "function") {
                let parsed = undefined;
                if (typeof msg.eventData === "string" && msg.eventData.length > 0) {
                    try {
                        parsed = JSON.parse(msg.eventData);
                    } catch (e) {
                        parsed = msg.eventData;
                    }
                }
                const arg = parsed === undefined ? undefined : (window.wrappedJSObject ? cloneInto(parsed, window.wrappedJSObject) : parsed);
                w.Telegram.WebView.receiveEvent(String(msg.eventType || ""), arg);
            }
        }
    });
})();
