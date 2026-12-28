package me.s0nd3r.rustgram.core;

import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.localization.LocalizationUtils;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.InputSerializedData;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.Vector;
import org.telegram.utils.localization.Localization;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** Platform-specific language loading. Only validated Android overrides enter the local cache. */
public final class RustIosLangBridge {
    private static final int MAX_SOURCE_BYTES = 8 * 1024 * 1024;
    private static final int MAX_CACHE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SOURCE_ENTRIES = 50000;
    private static final int MAX_CACHE_ENTRIES = 20000;
    private static final long TIMEOUT_MS = 45000;
    private static volatile boolean nativeLoaded;

    private RustIosLangBridge() {}

    private static native String nativeCandidateKeys(String sourceJson);
    private static native String nativeConvert(String sourceJson, String templatesJson);
    private static native String nativeValidateAndroid(String sourceJson, String templatesJson);

    private static synchronized void ensureNative() {
        if (!nativeLoaded) {
            System.loadLibrary("rustgram_core");
            nativeLoaded = true;
        }
    }

    public interface Callback {
        void onReady(Request request, TLRPC.TL_langPackLanguage language, Prepared converted);
        void onError(Request request, TLRPC.TL_error error);
    }

    public static Request load(int account, String code, Callback callback) {
        Request request = new Request(account, code, callback);
        // Always return ownership to LaunchActivity before a result can be delivered.
        AndroidUtilities.runOnUIThread(request::start, 1);
        return request;
    }

    public static final class Prepared {
        public final LocaleController.LocaleInfo localeInfo;
        public final Localization localization;
        public final int convertedCount;
        private final int ownerAccount;
        private volatile boolean installed;

        private Prepared(LocaleController.LocaleInfo info, Localization strings, int count, int account) {
            localeInfo = info;
            localization = strings;
            convertedCount = count;
            ownerAccount = account;
        }

        /** Called by the confirmation dialog on the main thread. */
        public void apply(int account) {
            if (installed || account != ownerAccount || account != UserConfig.selectedAccount) return;
            // Applying can synchronously dismiss the dialog and cancel its request.
            installed = true;
            try {
                LocaleController.getInstance().applyConvertedIosLanguage(localeInfo, localization, convertedCount, account);
            } catch (RuntimeException failure) {
                installed = false;
                discard();
                throw failure;
            }
        }

        private void discard() {
            Utilities.globalQueue.postRunnable(() -> {
                if (!installed) new AtomicFile(new File(localeInfo.pathToFile)).delete();
            });
        }
    }

    public static final class Request {
        private final int account;
        private final String code;
        private final String selectedBase;
        private Callback callback;
        private volatile boolean cancelled;
        private boolean completed;
        private int requestId;
        private int generation;
        private TLRPC.TL_langPackLanguage androidLanguage;
        private TLRPC.TL_error androidError;
        private boolean androidHasStrings;
        private Prepared prepared;
        private final Runnable timeout = () -> {
            cancelNetwork();
            fallback(error("LANGPACK_LOAD_TIMEOUT"));
        };

        private Request(int account, String code, Callback callback) {
            this.account = account;
            this.code = normalizeCode(code);
            this.callback = callback;
            Locale current = LocaleController.getInstance().getCurrentLocale();
            selectedBase = baseLanguage(current == null ? null : current.getLanguage(), "en");
        }

        public void cancel() {
            cancelled = true;
            AndroidUtilities.runOnUIThread(() -> {
                cancelNetwork();
                AndroidUtilities.cancelRunOnUIThread(timeout);
                callback = null;
                if (prepared != null) prepared.discard();
                prepared = null;
            });
        }

        private boolean active() {
            return !cancelled && !completed && account == UserConfig.selectedAccount;
        }

        private void start() {
            if (!active()) return;
            if (code == null || account < 0 || account >= UserConfig.MAX_ACCOUNT_COUNT) {
                fail(error("LANG_CODE_NOT_SUPPORTED"));
                return;
            }
            AndroidUtilities.runOnUIThread(timeout, TIMEOUT_MS);
            metadata("android", (response, error) -> {
                if (response instanceof TLRPC.TL_langPackLanguage) {
                    androidLanguage = (TLRPC.TL_langPackLanguage) response;
                    fetchPack("android", (packResponse, packError) -> {
                        if (packResponse instanceof TLRPC.TL_langPackDifference) {
                            TLRPC.TL_langPackDifference pack = (TLRPC.TL_langPackDifference) packResponse;
                            int count = countStrings(pack.strings);
                            androidHasStrings = count > 0;
                            if (count > 0 && count >= androidLanguage.translated_count
                                    && androidLanguage.strings_count > 0
                                    && androidLanguage.translated_count >= androidLanguage.strings_count) {
                                ready(androidLanguage, null);
                                return;
                            }
                        }
                        fetchIos();
                    });
                } else {
                    androidError = error;
                    fetchIos();
                }
            });
        }

        private void fetchIos() {
            metadata("ios", (response, error) -> {
                if (!(response instanceof TLRPC.TL_langPackLanguage)) {
                    fallback(error);
                    return;
                }
                TLRPC.TL_langPackLanguage language = (TLRPC.TL_langPackLanguage) response;
                fetchPack("ios", (packResponse, packError) -> {
                    if (!(packResponse instanceof TLRPC.TL_langPackDifference)) {
                        fallback(packError);
                        return;
                    }
                    TLRPC.TL_langPackDifference pack = (TLRPC.TL_langPackDifference) packResponse;
                    Utilities.globalQueue.postRunnable(() -> {
                        Prepared result = null;
                        try {
                            if (!cancelled) result = prepare(language, pack.strings, selectedBase, account);
                        } catch (Exception | LinkageError ignored) {
                            // A malformed/unavailable converter must leave the current locale intact.
                        }
                        Prepared converted = result;
                        AndroidUtilities.runOnUIThread(() -> {
                            if (!active()) {
                                if (converted != null) converted.discard();
                            } else if (converted == null) {
                                fallback(error("LANGPACK_CONVERSION_FAILED"));
                            } else {
                                prepared = converted;
                                ready(language, converted);
                            }
                        });
                    });
                });
            });
        }

        private void metadata(String platform, RequestDelegate callback) {
            TLRPC.TL_langpack_getLanguage request = new TLRPC.TL_langpack_getLanguage();
            request.lang_pack = platform;
            request.lang_code = code;
            send(request, (response, error) -> {
                if (response instanceof TLRPC.TL_langPackLanguage
                        && !code.equals(normalizeCode(((TLRPC.TL_langPackLanguage) response).lang_code))) {
                    callback.run(null, error("LANGPACK_INVALID"));
                } else {
                    callback.run(response, error);
                }
            });
        }

        private void fetchPack(String platform, RequestDelegate callback) {
            send(new PlatformLangPack(platform, code), (response, error) -> {
                if (response instanceof TLRPC.TL_langPackDifference) {
                    TLRPC.TL_langPackDifference pack = (TLRPC.TL_langPackDifference) response;
                    if (pack.from_version != 0 || !code.equals(normalizeCode(pack.lang_code))) {
                        callback.run(null, error("LANGPACK_INVALID"));
                        return;
                    }
                }
                callback.run(response, error);
            });
        }

        private void send(TLObject request, RequestDelegate delegate) {
            if (!active()) return;
            int current = ++generation;
            requestId = ConnectionsManager.getInstance(account).sendRequest(request, (response, error) ->
                    AndroidUtilities.runOnUIThread(() -> {
                        if (!active() || current != generation) return;
                        requestId = 0;
                        delegate.run(response, error);
                    }), ConnectionsManager.RequestFlagWithoutLogin);
        }

        private void cancelNetwork() {
            generation++;
            if (requestId != 0) {
                ConnectionsManager.getInstance(account).cancelRequest(requestId, true);
                requestId = 0;
            }
        }

        private void fallback(TLRPC.TL_error error) {
            if (!active()) return;
            if (androidLanguage != null && androidHasStrings && androidLanguage.strings_count > 0) {
                ready(androidLanguage, null);
            } else {
                fail(error != null ? error : androidError != null ? androidError : error("LANG_CODE_NOT_SUPPORTED"));
            }
        }

        private void ready(TLRPC.TL_langPackLanguage language, Prepared result) {
            if (!active()) return;
            completed = true;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            Callback resultCallback = callback;
            callback = null;
            if (resultCallback != null) resultCallback.onReady(this, language, result);
        }

        private void fail(TLRPC.TL_error error) {
            if (!active()) return;
            completed = true;
            AndroidUtilities.cancelRunOnUIThread(timeout);
            Callback resultCallback = callback;
            callback = null;
            if (resultCallback != null) resultCallback.onError(this, error);
        }
    }

    private static Prepared prepare(TLRPC.TL_langPackLanguage language, List<TLRPC.LangPackString> strings,
                                    String selectedBase, int account) throws Exception {
        ensureNative();
        String code = normalizeCode(language.lang_code);
        if (code == null) return null;
        String source = flatten(strings).toString();
        if (source.getBytes(StandardCharsets.UTF_8).length > MAX_SOURCE_BYTES) return null;
        String candidates = nativeCandidateKeys(source);
        if (candidates == null) return null;
        JSONObject templates = templates(new JSONArray(candidates));
        String converted = nativeConvert(source, templates.toString());
        if (converted == null) return null;
        HashMap<String, String> values = readOverrides(new JSONObject(converted));
        if (values.isEmpty()) return null;
        String base = baseLanguage(language.base_lang_code, baseLanguage(language.plural_code, selectedBase));
        String plural = pluralLanguage(language.plural_code, base);
        Localization.Builder builder = new Localization.Builder().addLocalization(values);
        builder.addResLocalizationIfAbsent(ApplicationLoader.applicationContext,
                LocalizationUtils.getLocalizationAsset(new Locale(base)));
        builder.addResLocalizationIfAbsent(ApplicationLoader.applicationContext, LocalizationUtils.DEFAULT_LOCALIZATION);
        LocaleController.LocaleInfo info = new LocaleController.LocaleInfo();
        info.name = metadataName(language.native_name, code);
        info.nameEnglish = metadataName(language.name, code);
        info.shortName = "ios_" + code.replace('-', '_');
        info.baseLangCode = base;
        info.pluralLangCode = plural;
        info.isRtl = language.rtl;
        File file = new File(ApplicationLoader.getFilesDirFixed(), info.shortName + "_" + account + "_"
                + Long.toHexString(System.nanoTime()) + ".ioslang.json");
        JSONObject cache = new JSONObject();
        cache.put("version", 1);
        cache.put("strings", new JSONObject(values));
        byte[] bytes = cache.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_CACHE_BYTES) return null;
        AtomicFile atomic = new AtomicFile(file);
        FileOutputStream output = null;
        try {
            output = atomic.startWrite();
            output.write(bytes);
            atomic.finishWrite(output);
        } catch (Exception failure) {
            if (output != null) atomic.failWrite(output);
            atomic.delete();
            throw failure;
        }
        info.pathToFile = file.getAbsolutePath();
        return new Prepared(info, builder.build(), values.size(), account);
    }

    /** Revalidate persisted overrides against this APK's trusted English format contracts. */
    public static HashMap<String, String> validateCachedStrings(HashMap<String, String> values) {
        try {
            ensureNative();
            JSONObject source = new JSONObject(values);
            JSONArray keys = new JSONArray();
            for (String key : values.keySet()) {
                keys.put(key);
                int suffix = key.lastIndexOf('_');
                if (suffix > 0) keys.put(key.substring(0, suffix) + "_other");
            }
            String converted = nativeValidateAndroid(source.toString(), templates(keys).toString());
            return converted == null ? new HashMap<>() : readOverrides(new JSONObject(converted));
        } catch (Exception | LinkageError ignored) {
            return new HashMap<>();
        }
    }

    private static JSONObject templates(JSONArray keys) throws Exception {
        if (keys.length() > 65536) throw new IllegalArgumentException("Too many language keys");
        Localization english = new Localization.Builder().addResLocalization(
                ApplicationLoader.applicationContext, LocalizationUtils.DEFAULT_LOCALIZATION).build();
        JSONObject templates = new JSONObject();
        for (int i = 0; i < keys.length(); i++) {
            String key = keys.getString(i);
            String value = english.getByResName(key);
            if (value != null) templates.put(key, value);
        }
        return templates;
    }

    private static HashMap<String, String> readOverrides(JSONObject json) throws Exception {
        if (json.length() > MAX_CACHE_ENTRIES) throw new IllegalArgumentException("Too many overrides");
        HashMap<String, String> result = new HashMap<>(json.length());
        Iterator<String> keys = json.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = json.get(key);
            if (!(value instanceof String) || key.length() > 128 || ((String) value).length() > 16384) {
                throw new IllegalArgumentException("Invalid language override");
            }
            result.put(key, (String) value);
        }
        return result;
    }

    private static JSONObject flatten(List<TLRPC.LangPackString> strings) throws Exception {
        if (strings.size() > MAX_SOURCE_ENTRIES) throw new IllegalArgumentException("Too many language strings");
        SourceAccumulator source = new SourceAccumulator();
        for (TLRPC.LangPackString item : strings) {
            if (item == null || item.key == null || item.key.length() > 192) continue;
            if (item instanceof TLRPC.TL_langPackString) {
                put(source, item.key, item.value);
            } else if (item instanceof TLRPC.TL_langPackStringPluralized) {
                if ((item.flags & 1) != 0) put(source, item.key + "_zero", item.zero_value);
                if ((item.flags & 2) != 0) put(source, item.key + "_one", item.one_value);
                if ((item.flags & 4) != 0) put(source, item.key + "_two", item.two_value);
                if ((item.flags & 8) != 0) put(source, item.key + "_few", item.few_value);
                if ((item.flags & 16) != 0) put(source, item.key + "_many", item.many_value);
                put(source, item.key + "_other", item.other_value);
            }
        }
        return source.values;
    }

    private static void put(SourceAccumulator target, String key, String value) throws Exception {
        if (value == null || value.length() > 16384) return;
        // Bound the working JSON before constructing the complete encoded copy.
        target.bytes += JSONObject.quote(key).getBytes(StandardCharsets.UTF_8).length
                + JSONObject.quote(value).getBytes(StandardCharsets.UTF_8).length + 2L;
        if (target.bytes > MAX_SOURCE_BYTES || target.values.length() >= MAX_SOURCE_ENTRIES
                || target.values.has(key)) {
            throw new IllegalArgumentException("Invalid or oversized language pack");
        }
        target.values.put(key, value);
    }

    private static final class SourceAccumulator {
        private final JSONObject values = new JSONObject();
        private long bytes = 2;
    }

    private static int countStrings(List<TLRPC.LangPackString> strings) {
        int count = 0;
        for (TLRPC.LangPackString item : strings) {
            if (item instanceof TLRPC.TL_langPackString && item.value != null && !item.value.isEmpty()
                    || item instanceof TLRPC.TL_langPackStringPluralized && item.other_value != null && !item.other_value.isEmpty()) count++;
        }
        return count;
    }

    private static String normalizeCode(String code) {
        if (code == null || code.length() < 1 || code.length() > 64) return null;
        code = code.toLowerCase(Locale.ROOT).replace('_', '-');
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '-')) return null;
        }
        return code;
    }

    private static String metadataName(String value, String fallback) {
        if (value == null || value.isEmpty()) return fallback;
        return value.substring(0, Math.min(value.length(), 256)).replace('|', ' ').replace('&', ' ');
    }

    private static String baseLanguage(String code, String fallback) {
        if (code == null) return fallback;
        String base = code.toLowerCase(Locale.ROOT).replace('_', '-').split("-", 2)[0];
        return "ru".equals(base) || "uk".equals(base) || "en".equals(base) ? base : fallback;
    }

    private static String pluralLanguage(String code, String fallback) {
        if (code == null || code.isEmpty()) return fallback;
        String base = code.toLowerCase(Locale.ROOT).replace('_', '-').split("-", 2)[0];
        if (base.length() < 2 || base.length() > 3) return fallback;
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 'a' || c > 'z') return fallback;
        }
        return base;
    }

    private static TLRPC.TL_error error(String text) {
        TLRPC.TL_error error = new TLRPC.TL_error();
        error.code = 400;
        error.text = text;
        return error;
    }

    /** Current explicit-platform schema, independent of the connection's Android language pack. */
    private static final class PlatformLangPack extends TLObject {
        private final String platform;
        private final String code;

        private PlatformLangPack(String platform, String code) {
            this.platform = platform;
            this.code = code;
        }

        @Override public void serializeToStream(OutputSerializedData stream) {
            stream.writeInt32(0xf2f2330a);
            stream.writeString(platform);
            stream.writeString(code);
        }

        @Override public TLObject deserializeResponse(InputSerializedData stream, int constructor, boolean exception) {
            if (constructor != TLRPC.TL_langPackDifference.constructor) return null;
            TLRPC.TL_langPackDifference result = new TLRPC.TL_langPackDifference();
            result.lang_code = stream.readString(exception);
            result.from_version = stream.readInt32(exception);
            result.version = stream.readInt32(exception);
            if (stream.readInt32(exception) != Vector.constructor) return null;
            int count = stream.readInt32(exception);
            if (count < 0 || count > MAX_SOURCE_ENTRIES) return null;
            long decodedChars = 0;
            for (int i = 0; i < count; i++) {
                TLRPC.LangPackString item = TLRPC.LangPackString.TLdeserialize(stream, stream.readInt32(exception), exception);
                if (item == null) return null;
                decodedChars += length(item.key) + length(item.value) + length(item.zero_value)
                        + length(item.one_value) + length(item.two_value) + length(item.few_value)
                        + length(item.many_value) + length(item.other_value);
                if (decodedChars > MAX_SOURCE_BYTES) return null;
                result.strings.add(item);
            }
            return result;
        }

        private static int length(String value) {
            return value == null ? 0 : value.length();
        }
    }
}
