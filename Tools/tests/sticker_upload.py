"""Exercise the editor's actual WebM, upload and sticker-pack callbacks with delayed replies."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

PROJECT = Path(__file__).resolve().parents[2]
VIEW = PROJECT / 'TMessagesProj/src/main/java/org/telegram/ui/Components/Paint/Views/StickerMakerView.java'
source = VIEW.read_text(encoding='utf-8')

java = r'''
import java.util.*;

class StickerTest {
    int currentAccount = 2;
    StickerUploader stickerUploader;
    Toast loadingToast;
    static class Toast { void setProgress(float p) {} }
    void showLoadingDialog() { loadingToast = new Toast(); }
    void hideLoadingDialog() { loadingToast = null; }
    void showError(TLRPC.TL_error error) {}
    static class TextUtils { static boolean equals(String a, String b) { return Objects.equals(a,b); } }
    static class Utilities {
        interface Callback<T> { void run(T value); }
        interface Callback2<T,U> { void run(T a, U b); }
        static float clamp(float x, float max, float min) { return Math.max(min, Math.min(x, max)); }
    }
    static class AndroidUtilities {
        static Queue<Runnable> tasks = new ArrayDeque<>();
        static void runOnUIThread(Runnable r, int delay) { tasks.add(r); }
        static void runOnUIThread(Runnable r) { r.run(); }
        static void tick() { tasks.remove().run(); }
    }
    static class TLObject {}
    static class TLRPC {
        static class TL_error {}
        static class InputFile {}
        static class InputDocument {}
        static class Document {}
        static class StickerSet { long id; }
        static class TL_inputUserSelf {}
        static class TL_inputStickerSetItem { InputDocument document = new InputDocument(); }
        static class TL_message { int id; String attachPath; }
        static class TL_messageMediaDocument extends TLObject { int flags; Document document; }
        static class TL_messages_stickerSet extends TLObject { StickerSet set = new StickerSet(); }
        static class TL_stickers_createStickerSet extends TLObject {
            Object user_id; String title, short_name;
            List<TL_inputStickerSetItem> stickers = new ArrayList<>();
        }
        static class TL_stickers_addStickerToSet extends TLObject { Object stickerset, sticker; }
        static class TL_stickers_replaceSticker extends TLObject { Object sticker, new_sticker; }
        static class TL_messages_uploadMedia extends TLObject { Object peer; TL_inputMediaUploadedDocument media; }
        static class TL_inputPeerSelf {}
        static class TL_inputMediaUploadedDocument {
            String mime_type; InputFile file; List<Object> attributes = new ArrayList<>();
        }
        static class TL_inputStickerSetEmpty {}
        static class TL_documentAttributeSticker { String alt; Object stickerset; }
    }
    static class VideoEditedInfo { boolean needUpdateProgress; }
    static class MessageObject {
        VideoEditedInfo videoEditedInfo;
        MessageObject(int account, TLRPC.TL_message msg, MessageObject reply, boolean a, boolean b) {
            assert account == 2 && msg.id == 0;
        }
    }
    static class FileLog { static void e(Exception e) { throw new AssertionError(e); } }
    static class File {
        String path;
        File(String path) { this.path = path; }
        String getAbsolutePath() { return path; }
        void delete() { assert path.equals("out.webm"); }
    }
    static class StoryEntry {
        static File makeCacheFile(int account, String extension) {
            assert account == 2 && extension.equals("webm");
            return new File("out.webm");
        }
    }
    static class NotificationCenter {
        static final int filePreparingFailed=1, fileNewChunkAvailable=2, fileUploaded=3,
            fileUploadFailed=4, fileUploadProgressChanged=5, customStickerCreated=6;
        static NotificationCenter getInstance(int account) { assert account == 2; return new NotificationCenter(); }
        void postNotificationNameOnUIThread(Object... args) {}
        void postNotificationName(Object... args) {}
    }
    static class MediaController {
        static boolean reject;
        static int cancelled;
        static MediaController getInstance() { return new MediaController(); }
        boolean scheduleVideoConvert(MessageObject msg, boolean a, boolean b, boolean c) {
            assert msg.videoEditedInfo.needUpdateProgress;
            return !reject;
        }
        void cancelVideoConvert(MessageObject msg) { cancelled++; }
    }
    static class FileLoader {
        static int uploads, cancelled;
        static FileLoader getInstance(int account) { assert account == 2; return new FileLoader(); }
        void uploadFile(String path, boolean encrypted, boolean small, int type) { uploads++; }
        void cancelFileUpload(String path, boolean encrypted) { cancelled++; }
    }
    static class MediaDataController {
        static final int TYPE_FAVE = 1;
        static MediaDataController getInstance(int account) { assert account == 2; return new MediaDataController(); }
        static TLRPC.TL_inputStickerSetItem getInputStickerSetItem(TLRPC.Document doc, String emoji) {
            assert doc != null;
            return new TLRPC.TL_inputStickerSetItem();
        }
        static Object getInputStickerSet(Object arg) { return arg; }
        void putStickerSet(Object set) {}
        boolean isStickerPackInstalled(long id) { return true; }
        void toggleStickerSet(Object... args) {}
        void addRecentSticker(Object... args) {}
    }
    static class SendMessagesHelper {
        static SendMessagesHelper getInstance(int account) { assert account == 2; return new SendMessagesHelper(); }
        void sendSticker(Object... args) {}
    }
    interface Reply { void run(TLObject value, TLRPC.TL_error error); }
    static class ConnectionsManager {
        static final int FileTypeFile = 1, RequestFlagFailOnServerErrors = 1;
        static int requests, cancelled;
        static Reply callback;
        static TLObject request;
        static ConnectionsManager getInstance(int account) { assert account == 2; return new ConnectionsManager(); }
        int sendRequest(TLObject req, Reply reply, int... flags) {
            request = req;
            callback = reply;
            return ++requests;
        }
        void cancelRequest(int id, boolean notify) { assert id == requests; cancelled++; }
    }

    PRODUCTION

    List<Boolean> results = new ArrayList<>();
    void start(boolean video) {
        uploadStickerFile("Sticker.webp", video ? new VideoEditedInfo() : null, "star", "pack",
            false, 0L, null, null, null, "thumb", results::add, null);
    }
    void result(boolean success) {
        assert results.equals(Collections.singletonList(success)) : results;
        results.clear();
    }
    void chunk(MessageObject msg, String path, long size) {
        didReceivedNotification(NotificationCenter.fileNewChunkAvailable, 2, msg, path, size, size, 0.5f);
    }
    void run() {
        start(false);
        cancelStickerUpload();
        AndroidUtilities.tick();
        result(false);
        assert FileLoader.uploads == 0;
        start(false);
        AndroidUtilities.tick();
        didReceivedNotification(4, 2, "Sticker.webp", true);
        didReceivedNotification(4, 2, "sticker.webp", false);
        didReceivedNotification(4, 1, "Sticker.webp", false);
        assert results.isEmpty() && FileLoader.uploads == 1;
        cancelStickerUpload();
        assert FileLoader.cancelled == 1;
        result(false);
        MediaController.reject = true;
        start(true);
        AndroidUtilities.tick();
        result(false);
        MediaController.reject = false;
        start(true);
        AndroidUtilities.tick();
        MessageObject first = stickerUploader.messageObject;
        start(true);
        AndroidUtilities.tick();
        result(false);
        assert MediaController.cancelled == 1;
        chunk(first, "out.webm", 100L);
        MessageObject current = stickerUploader.messageObject;
        chunk(current, "out.webm", 0L);
        chunk(current, "OUT.webm", 100L);
        assert FileLoader.uploads == 1 && stickerUploader.getProgress() > 0;
        chunk(current, "out.webm", 100L);
        chunk(current, "out.webm", 100L);
        didReceivedNotification(1, 2, current);
        assert FileLoader.uploads == 2 && results.isEmpty();
        didReceivedNotification(3, 2, "out.webm", null, new Object());
        assert ConnectionsManager.requests == 0;
        didReceivedNotification(3, 2, "out.webm", new TLRPC.InputFile());
        didReceivedNotification(3, 2, "out.webm", new TLRPC.InputFile());
        assert ConnectionsManager.requests == 1;
        Reply stale = ConnectionsManager.callback;
        start(false);
        AndroidUtilities.tick();
        result(false);
        assert ConnectionsManager.cancelled == 1;
        TLRPC.TL_messageMediaDocument media = new TLRPC.TL_messageMediaDocument();
        media.document = new TLRPC.Document();
        stale.run(media, null);
        assert ConnectionsManager.requests == 1;
        didReceivedNotification(3, 2, "Sticker.webp", new TLRPC.InputFile());
        ConnectionsManager.callback.run(media, null);
        assert ConnectionsManager.request instanceof TLRPC.TL_stickers_createStickerSet;
        ConnectionsManager.callback.run(null, new TLRPC.TL_error());
        result(false);
        start(false);
        AndroidUtilities.tick();
        assert FileLoader.uploads == 3 && ConnectionsManager.requests == 4;
        ConnectionsManager.callback.run(new TLRPC.TL_messages_stickerSet(), null);
        result(true);
        AndroidUtilities.tick();
        start(true);
        AndroidUtilities.tick();
        didReceivedNotification(1, 2, stickerUploader.messageObject);
        result(false);
        start(false);
        AndroidUtilities.tick();
        didReceivedNotification(4, 2, "Sticker.webp", false);
        didReceivedNotification(4, 2, "Sticker.webp", false);
        result(false);
        start(false);
        AndroidUtilities.tick();
        didReceivedNotification(3, 2, "Sticker.webp", new TLRPC.InputFile());
        ConnectionsManager.callback.run(new TLRPC.TL_messageMediaDocument(), null);
        result(false);
    }
    public static void main(String[] args) { new StickerTest().run(); }
}
'''

code = source[source.index('public void didReceivedNotification('):source.index('private void showLoadingDialog(')]
code += source[source.index('private void uploadMedia('):source.index('private void showError(')]
code += source[source.index('private void afterUploadingMedia('):source.index('private static class Point extends')]
with TemporaryDirectory() as tmp:
    test = Path(tmp) / 'StickerTest.java'
    test.write_text(java.replace('PRODUCTION', code), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, test], check=True, timeout=60)
    run(['java', '-ea', '-cp', tmp, 'StickerTest'], check=True, timeout=20)
