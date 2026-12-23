"""Run the production video note upload/cancel and failed thumbnail paths on a JVM."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

TELEGRAM = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram'
CAMERA = (TELEGRAM / 'ui/Components/InstantCameraView.java').read_text(encoding='utf-8')
SENDER = (TELEGRAM / 'messenger/SendMessagesHelper.java').read_text(encoding='utf-8')


def method(source, signature):
    start = source.index(signature)
    depth = 0
    for index in range(source.index('{', start), len(source)):
        if source[index] == '{':
            depth += 1
        elif source[index] == '}':
            depth -= 1
            if not depth:
                return source[start:index + 1]
    raise ValueError(signature)


failure = SENDER.index('} else if (id == NotificationCenter.fileUploadFailed)')
start = SENDER.index('ArrayList<DelayedMessage> arr = delayedMessages.get(location);', failure)
end = SENDER.index('} else if (id == NotificationCenter.filePreparingStarted)', start)
# All call sites need the same encryption mode, including cancellation after
# stopping preview and both trims. Do not silently test a helper detached from UI.
assert CAMERA.count('cancelRecordingUpload(cameraFile);') == 2
assert CAMERA.count('cancelRecordingUpload(videoFile);') == 2
assert CAMERA.count('.cancelFileUpload(') == 1
assert 'String location = videoThumbLocation(message);' in SENDER

harness = r'''
import java.io.File;
import java.util.*;

public class VideoNoteDelivery {
    private static final class ConnectionsManager { static final int FileTypeVideo = 7; }
    private static final class FileLoader {
        static final FileLoader loader = new FileLoader();
        static final int MEDIA_DIR_CACHE = 4;
        static File getDirectory(int dir) { assert dir == MEDIA_DIR_CACHE; return new File("cache"); }
        static FileLoader getInstance(int account) { assert account == 2; return loader; }
        final Set<String> active = new HashSet<>();
        int closedFileUploads;
        void uploadFile(String path, boolean encrypted, boolean small, int type) {
            assert type == ConnectionsManager.FileTypeVideo && !small;
            assert !active.contains(encrypted + path);
            // FileUploadOperation rejects a closed file of length zero immediately.
            closedFileUploads++;
        }
        void uploadFile(String path, boolean encrypted, boolean small, long size, int type, boolean force) {
            assert type == ConnectionsManager.FileTypeVideo && !small && size == 1 && !force;
            assert active.add(encrypted + path);
        }
        void checkUploadNewDataAvailable(String path, boolean encrypted, long available, long length) {
            assert available > 0 || length > 0;
            assert active.contains(encrypted + path);
            if (length > 0) active.remove(encrypted + path);
        }
        void cancelFileUpload(String path, boolean encrypted) { active.remove(encrypted + path); }
    }
    private static final class TLRPC {
        static class InputMedia { int flags; Object file, thumb; }
        static class TL_inputMediaUploadedDocument extends InputMedia {}
        static class TL_messages_sendMedia { InputMedia media = new TL_inputMediaUploadedDocument(); }
    }
    private static class Edit { boolean isSticker; }
    private static class MessageObject {
        boolean messageOwner = true;
        static boolean isRoundVideoMessage(boolean round) { return round; }
        Edit videoEditedInfo;
    }
    private static class Location { long volume_id = -200; int local_id = 3; }
    private static class Photo { Location location = new Location(); }
    private class DelayedMessage {
        MessageObject obj = new MessageObject();
        Object sendRequest = new TLRPC.TL_messages_sendMedia(), sendEncryptedRequest, parentObject;
        String originalPath = "file.mp4";
        Photo photoSize = new Photo(), coverPhotoSize;
        boolean isLivePhoto, scheduled;
        int type = 1;
        boolean failed;
        void markAsError() { assert !failed; failed = true; }
        TLRPC.InputMedia media() { return ((TLRPC.TL_messages_sendMedia) sendRequest).media; }
    }
    final int currentAccount = 2;
    boolean videoConvertFirstWrite = true, isSecretChat;
    final HashMap<String, ArrayList<DelayedMessage>> delayedMessages = new HashMap<>();
    int sent;
    private void performSendMessageRequest(Object req, MessageObject obj, String path, DelayedMessage ignored,
                                           Object parent, Object params, boolean scheduled) {
        assert req == expected.sendRequest && obj == expected.obj && scheduled == expected.scheduled;
        assert path.equals(expected.originalPath) && parent == expected.parentObject;
        sent++;
    }
    DelayedMessage expected;
    // Production methods and notification branch are inserted by the host.
    PRODUCTION_METHODS

    void cancelCapture(boolean encrypted) {
        isSecretChat = encrypted;
        videoConvertFirstWrite = true;
        File path = new File("video.mp4").getAbsoluteFile();
        Set<String> active = FileLoader.loader.active;
        active.add(!encrypted + path.toString());
        didWriteData(path, 1536, false);
        assert active.size() == 2;
        cancelRecordingUpload(path);
        cancelRecordingUpload(null);
        assert active.size() == 1 && active.remove(!encrypted + path.toString());
    }
    void finalizeCapture(boolean encrypted, boolean streamed, long length) {
        isSecretChat = encrypted;
        videoConvertFirstWrite = true;
        File path = new File("final.mp4") {
            @Override public long length() { return length; }
        };
        FileLoader loader = FileLoader.loader;
        int before = loader.closedFileUploads;
        if (streamed) didWriteData(path, 1536, false);
        didWriteData(path, 0, true);
        assert loader.active.isEmpty();
        assert loader.closedFileUploads == before + (length == 0 && !streamed ? 1 : 0);
    }
    void failThumb() {
        for (int scenario = 0; scenario < 13; scenario++) {
            DelayedMessage msg = expected = new DelayedMessage();
            msg.scheduled = true;
            msg.parentObject = new Object();
            String path = videoThumbLocation(msg);
            assert path.equals("cache/-200_3.jpg");
            Object original = msg.media().file = new Object();
            msg.media().flags = 4 | 32;
            boolean encrypted = false, cancelled = false;
            switch (scenario) {
                case 0: break;  // only this already uploaded video note may proceed
                case 1: msg.media().file = null; break;
                case 2: path = msg.originalPath; break;
                case 3: path = "cache/-200_33.jpg"; break;
                case 4: msg.obj.messageOwner = false; break;
                case 5: msg.type = 4; break;
                case 6: msg.coverPhotoSize = new Photo(); break;
                case 7: msg.isLivePhoto = true; break;
                case 8: msg.media().thumb = new Object(); break;
                case 9: msg.sendEncryptedRequest = new Object(); msg.sendRequest = null; encrypted = true; break;
                case 10: msg.sendRequest = new Object(); break;
                case 11: msg.photoSize.location = null; break;
                case 12: cancelled = true; break;
            }
            putToDelayedMessages(path, msg);
            if (cancelled) delayedMessages.remove(path);  // cancelSendingMessage before the callback
            sent = 0;
            failure(path, encrypted);
            failure(path, encrypted);
            assert delayedMessages.isEmpty();
            assert sent == (scenario == 0 ? 1 : 0) : scenario;
            assert msg.failed == (scenario != 0 && !cancelled) : scenario;
            if (scenario == 0) assert msg.media().file == original && msg.media().flags == 32;
        }
    }
    public static void main(String[] args) {
        VideoNoteDelivery test = new VideoNoteDelivery();
        test.cancelCapture(true);
        test.cancelCapture(false);
        for (boolean encrypted : new boolean[]{true, false}) {
            for (boolean streamed : new boolean[]{true, false}) {
                test.finalizeCapture(encrypted, streamed, 0);
                test.finalizeCapture(encrypted, streamed, 2048);
            }
        }
        test.failThumb();
        System.out.println("Video note cancellation and thumbnail delivery passed");
    }
}
'''
production = '\n'.join([
    method(CAMERA, 'private void didWriteData('),
    method(CAMERA, 'private void cancelRecordingUpload('),
    method(SENDER, 'private void putToDelayedMessages('),
    method(SENDER, 'private static String videoThumbLocation('),
    method(SENDER, 'private boolean sendRoundVideoWithoutFailedThumb('),
    'private void failure(String location, boolean enc) {', SENDER[start:end], '}',
])
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'VideoNoteDelivery.java'
    source.write_text(harness.replace('PRODUCTION_METHODS', production), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True)
    run(['java', '-ea', '-cp', tmp, 'VideoNoteDelivery'], check=True)
