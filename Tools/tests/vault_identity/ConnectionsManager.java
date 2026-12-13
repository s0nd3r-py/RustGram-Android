package org.telegram.tgnet;

public final class ConnectionsManager {
    public RequestDelegate pending;
    public int flags;
    public int token;
    public int sendRequest(TLObject request, RequestDelegate callback) { return sendRequest(request, callback, 0); }
    public int sendRequest(TLObject request, RequestDelegate callback, int requestFlags) {
        pending = callback;
        flags = requestFlags;
        return ++token;
    }
    public void respond(TLObject payload) {
        RequestDelegate callback = pending;
        pending = null;
        callback.run(payload, null);
    }
}
