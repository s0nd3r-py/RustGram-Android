"""Drive the real avatar delegate, ImageUpdater and notification paths with controlled JVM fakes."""
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory

TELEGRAM = Path(__file__).resolve().parents[2] / 'TMessagesProj/src/main/java/org/telegram'
PHOTO = (TELEGRAM / 'messenger/utils/PhotoUtilities.java').read_text(encoding='utf-8')
UPDATER = (TELEGRAM / 'ui/Components/ImageUpdater.java').read_text(encoding='utf-8')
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


updater = '\n'.join(method(UPDATER, signature) for signature in (
    'public interface ImageUpdaterDelegate', 'public void setDelegate(', 'public void cancel(',
    'public void clear(', 'public boolean isUploadingImage(', 'public void processEntry(',
    'private static Bitmap loadAvatarBitmap(', 'private void discardPreview(', 'private void stopUpload(',
    'private void processBitmap(', 'private void startVideoUpload(', 'private void refreshVideoPreview(',
    'private void stopLoadingSource(', 'private void stopObservingConversion(', 'private void failUpload(',
    'private void finishUpload(', 'private void cleanup(', 'public void didReceivedNotification(',
))
photo = '\n'.join(method(PHOTO, signature) for signature in (
    'public static void setImageAsAvatar(', 'public static void applyPhotoToUser(TLRPC.Photo photo,',
    'private static ImageUpdater newAvatarUpdater(', 'public static void showAvatartConstructorForUpdateUserPhoto(',
))
# The Android bulletin requires a screen. Run all cache, history and persistence work preceding it.
photo += '\n' + method(PHOTO, 'private static void applyUploadedAvatar(').split('BaseFragment fragment = layout')[0] + '}'

thumbnail = '\n'.join(method(SENDER, signature) for signature in (
    'public static Bitmap createVideoThumbnailAtTime(String filePath, long time)',
    'public static Bitmap createVideoThumbnailAtTime(String filePath, long time, int[] orientation, boolean precise)',
))

harness = r'''
import java.io.File;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class AvatarUploadTest {
    static final int ACCOUNT = 2;
    static final String PATH = "out.mp4";
    static final NotificationCenter events = new NotificationCenter();
    static final UserConfig config = new UserConfig();
    static final MediaController media = new MediaController();
    static final FileLoader files = new FileLoader();
    static final ConnectionsManager rpc = new ConnectionsManager();
    static int done, applied, recycled, persisted, history, interfaceUpdates;
    static final TLRPC.User user = new TLRPC.User();
    static TLRPC.UserFull full;
    static TLRPC.Photo lastPhoto;
    static TLRPC.PhotoSize latestSmall, latestBig;
    static boolean noBitmap, decodeError, scaleError, thumbnailError;
    static class Drawable {}
    static class Bitmap { void recycle() { recycled++; } }
    static class FileLog { static void e(Throwable error) {} }
    static class ImageReceiver { void setImageBitmap(Drawable d) {} }
    static class PhotoViewer { static class PlaceProviderObject {} }
    static class ChatAttachAlert { void dismissInternal() {} void onDestroy() {} }
    static class BaseFragment {
        int getCurrentAccount() { return ACCOUNT; }
        INavigationLayout getParentLayout() { return null; }
    }
    interface INavigationLayout {}
    static class ChatActivity extends BaseFragment {}
    static class AndroidUtilities { static void runOnUIThread(Runnable task) { task.run(); } }
    static class Utilities {
        static final Utilities globalQueue = new Utilities();
        final Queue<Runnable> pending = new ArrayDeque<>();
        void postRunnable(Runnable task) { pending.add(task); }
    }
    static class TLRPC {
        static class InputFile {}
        static class VideoSize { Location location = new Location(); }
        static class TL_messageMediaEmpty {}
        static class TL_messageActionEmpty {}
        static class TL_message { int id; long dialog_id; String message, attachPath; Object media, action; }
        static class Location { long volume_id = 5; int local_id = 42; }
        static class PhotoSize { Location location = new Location(); }
        static class Photo {
            int dc_id = 4; long id = 98L;
            ArrayList<PhotoSize> sizes = new ArrayList<>();
            ArrayList<VideoSize> video_sizes = new ArrayList<>();
        }
        static class TL_userProfilePhoto {
            boolean personal, has_video; int dc_id; long photo_id; Location photo_small, photo_big;
        }
        static class User { long id = 17; int flags; TL_userProfilePhoto photo; }
        static class UserFull { int flags; Photo profile_photo; }
        static class TL_photo extends Photo {
            TL_photo() { sizes.add(new PhotoSize()); sizes.add(new PhotoSize()); }
        }
        static class TL_photos_uploadProfilePhoto {
            InputFile file, video; int flags; double video_start_ts; VideoSize video_emoji_markup;
        }
        static class TL_photos_photo {
            Photo photo = new TL_photo(); List<User> users = Collections.singletonList(user);
        }
    }
    static class VideoEditedInfo {
        long startTime = 500000, avatarStartTime = 2600000, estimatedSize = 1;
        boolean shouldLimitFps = true;
    }
    static class MessageObject {
        TLRPC.TL_message messageOwner; VideoEditedInfo videoEditedInfo; TLRPC.VideoSize emojiMarkup;
        MessageObject(int account, TLRPC.TL_message message, boolean a, boolean b) {
            assert account == ACCOUNT; messageOwner = message;
        }
    }
    static class SharedConfig { static int getLastLocalId() { return -1; } }
    static class UserConfig {
        long owner;
        static UserConfig getInstance(int account) { assert account == ACCOUNT; return config; }
        long getClientUserId() { return owner; }
        void saveConfig(boolean force) {}
        void setCurrentUser(TLRPC.User updated) { assert user == updated && user.id == owner; applied++; }
    }
    static class MessagesController {
        static final MessagesController config = new MessagesController();
        final AtomicBoolean uploadMarkupVideo = new AtomicBoolean();
        static MessagesController getInstance(int account) { assert account == ACCOUNT; return config; }
        static final int UPDATE_MASK_AVATAR = 4;
        void putUsers(List<TLRPC.User> users, boolean fromCache) { assert users.contains(user) && !fromCache; }
        TLRPC.User getUser(long id) { assert id == user.id; return user; }
        TLRPC.UserFull getUserFull(long id) { assert id == user.id; return full; }
        MessagesController getDialogPhotos(long id) { assert id == user.id; return this; }
        void addPhotoAtStart(TLRPC.Photo photo) { history++; lastPhoto = photo; }
    }
    static class MessagesStorage {
        static MessagesStorage getInstance(int account) { assert account == ACCOUNT; return new MessagesStorage(); }
        void putUsersAndChats(List<TLRPC.User> users, Object chats, boolean transaction, boolean async) {
            assert async && users.get(0) == user && user.photo.photo_id == lastPhoto.id;
            persisted++;
        }
        void updateUserInfo(TLRPC.UserFull updated, boolean onlyExisting) {
            assert updated == full && (full.flags & 4) != 0 && full.profile_photo == lastPhoto;
            persisted++;
        }
    }
    static class ImageLocation {
        static final int TYPE_SMALL = 1;
        static ImageLocation getForUser(int account, TLRPC.User updated, int type) {
            assert account == ACCOUNT && updated == user && type == TYPE_SMALL;
            return new ImageLocation();
        }
    }
    static class NotificationCenter {
        static final int mainUserInfoChanged = 11, updateInterfaces = 12;
        void postNotificationName(int event, Object... args) { interfaceUpdates++; }
        static final int fileUploaded=1, fileUploadProgressChanged=2, fileUploadFailed=3,
            filePreparingStarted=4, filePreparingFailed=5, fileNewChunkAvailable=6,
            fileLoaded=7, fileLoadFailed=8, httpFileDidLoad=9, httpFileDidFailedLoad=10;
        final Set<Integer> subscribed = new HashSet<>();
        static NotificationCenter getInstance(int account) { assert account == ACCOUNT; return events; }
        void addObserver(Object observer, int event) { assert subscribed.add(event); }
        void removeObserver(Object observer, int event) { subscribed.remove(event); }
    }
    static class MediaController {
        static class PhotoEntry {
            String imagePath, path = "photo.jpg", thumbPath = "thumb.jpg";
            boolean isVideo; VideoEditedInfo editedInfo; TLRPC.VideoSize emojiMarkup;
            boolean isLivePhoto() { return false; }
        }
        boolean busy, cancelled, reject;
        MessageObject queued;
        static MediaController getInstance() { return media; }
        boolean scheduleVideoConvert(MessageObject message, boolean empty, boolean foreground, boolean only) {
            assert !message.videoEditedInfo.shouldLimitFps;
            if (reject || (empty && busy)) return false;
            assert foreground && !only;
            queued = message;
            message.messageOwner.attachPath = PATH;
            return true;
        }
        void cancelVideoConvert(MessageObject message) {
            assert queued == message;
            queued = null;
            cancelled = true;
        }
    }
    static boolean noNativeFrame, noPlatformFrame, platformError;
    static int nativeReleased, platformReleased;
    static long nativeMs, platformUs;
    static final List<Integer> captureModes = new ArrayList<>();
    static class AnimatedFileDrawable {
        AnimatedFileDrawable(File file, Object... options) { assert file.getPath().equals(PATH); }
        Bitmap getFrameAtTime(long ms, boolean precise) {
            assert precise;
            nativeMs = ms;
            if (thumbnailError) throw new IllegalArgumentException("missing frame");
            return noNativeFrame ? null : new Bitmap();
        }
        int getOrientation() { return 90; }
        void recycle() { nativeReleased++; }
    }
    static class MediaMetadataRetriever {
        static final int OPTION_CLOSEST = 3, OPTION_NEXT_SYNC = 1, OPTION_CLOSEST_SYNC = 2;
        void setDataSource(String path) { assert path.equals(PATH); }
        Bitmap getFrameAtTime(long us, int mode) {
            platformUs = us;
            captureModes.add(mode);
            if (platformError) throw new IllegalStateException("decode failed");
            return noPlatformFrame && captureModes.size() == 1 ? null : new Bitmap();
        }
        void release() { platformReleased++; }
    }
    static class SendMessagesHelper {
        THUMBNAIL_METHODS
    }
    static class ImageLoader {
        static ImageLoader getInstance() { return new ImageLoader(); }
        void replaceImageInCache(String oldKey, String newKey, ImageLocation location, boolean notify) {
            assert oldKey.endsWith("@50_50") && newKey.endsWith("@50_50") && location != null;
        }
        static Bitmap loadBitmap(String path, Object uri, int w, int h, boolean preserve) {
            if (decodeError) throw new IllegalStateException("unreadable file");
            return noBitmap ? null : new Bitmap();
        }
        static TLRPC.PhotoSize scaleAndSaveImage(Bitmap b, int w, int h, int q, boolean cache, int mw, int mh) {
            return scaleError && w == 150 ? null : new TLRPC.PhotoSize();
        }
    }
    static class FileLoader {
        static final int MEDIA_DIR_CACHE = 4;
        String path, cancelled; int started, finalChunks;
        static File getDirectory(int kind) { return new File("."); }
        static FileLoader getInstance(int account) { assert account == ACCOUNT; return files; }
        static TLRPC.PhotoSize getClosestPhotoSizeWithSize(ArrayList<TLRPC.PhotoSize> sizes, int px) {
            return sizes.get(px == 100 ? 0 : 1);
        }
        static TLRPC.VideoSize getClosestVideoSizeWithSize(ArrayList<TLRPC.VideoSize> sizes, int px) {
            return sizes.isEmpty() ? null : sizes.get(0);
        }
        File getPathToAttach(TLRPC.PhotoSize size, boolean cache) {
            return new File("photo-" + System.identityHashCode(size));
        }
        File getPathToAttach(TLRPC.Location location, boolean cache) {
            assert location == latestSmall.location || location == latestBig.location;
            return new File("local-" + System.identityHashCode(location));
        }
        File getPathToAttach(TLRPC.VideoSize size, String ext, boolean cache) {
            assert cache && "mp4".equals(ext); return new File("cached.mp4");
        }
        void uploadFile(String key, boolean encrypted, boolean small, int type) { path = key; started++; }
        void uploadFile(String key, boolean encrypted, boolean small, long estimate, int type, boolean force) {
            assert estimate > 1 && type == ConnectionsManager.FileTypeVideo;
            path = key; started++;
        }
        void cancelFileUpload(String key, boolean encrypted) { cancelled = key; }
        void checkUploadNewDataAvailable(String key, boolean encrypted, long ready, long size) {
            assert key.equals(path); if (size > 0) finalChunks++;
        }
    }
    static class ConnectionsManager {
        interface Reply { void run(Object response, Object error); }
        static final int FileTypePhoto = 1, FileTypeVideo = 2;
        TLRPC.TL_photos_uploadProfilePhoto request; Reply reply; boolean reject; int calls;
        static ConnectionsManager getInstance(int account) { assert account == ACCOUNT; return rpc; }
        void sendRequest(TLRPC.TL_photos_uploadProfilePhoto req, Reply cb) {
            calls++; if (reject) throw new IllegalStateException("rejected"); request = req; reply = cb;
        }
    }
    static class ImageUpdater {
        static final int FOR_TYPE_USER = 0;
        static ImageUpdater last;
        boolean canceled;
        float currentImageProgress;
        UPDATER_FIELDS
        ImageUpdater(int account, boolean allow, int type, boolean markup) {
            assert account == ACCOUNT; currentAccount = account; supportEmojiMarkup = markup;
            imageReceiver = new ImageReceiver(); last = this;
        }
        void cacheSmallPhoto() { latestSmall = smallPhoto; latestBig = bigPhoto; }
        void showAvatarConstructor(TLRPC.VideoSize markup) {
            MediaController.PhotoEntry entry = new MediaController.PhotoEntry();
            entry.isVideo = true; entry.editedInfo = new VideoEditedInfo(); entry.emojiMarkup = markup;
            processEntry(entry);
        }
        UPDATER_METHODS
    }
    PHOTO_METHODS

    static void reset() {
        assert events.subscribed.isEmpty() && Utilities.globalQueue.pending.isEmpty();
        config.owner = 17;
        full = new TLRPC.UserFull(); lastPhoto = null; latestSmall = latestBig = null;
        done = applied = recycled = files.started = files.finalChunks = rpc.calls = 0;
        history = persisted = interfaceUpdates = 0;
        noBitmap = decodeError = scaleError = thumbnailError = media.busy = media.reject = media.cancelled = rpc.reject = false;
        media.queued = null;
        noNativeFrame = noPlatformFrame = platformError = false;
        nativeReleased = platformReleased = 0;
        nativeMs = platformUs = -1;
        captureModes.clear();
        files.path = files.cancelled = null; rpc.request = null; rpc.reply = null;
    }
    static ImageUpdater select(boolean video, boolean emoji) {
        MediaController.PhotoEntry entry = new MediaController.PhotoEntry();
        entry.isVideo = video;
        if (video) entry.editedInfo = new VideoEditedInfo();
        if (emoji) entry.emojiMarkup = new TLRPC.VideoSize();
        setImageAsAvatar(entry, new BaseFragment(), () -> done++);
        return ImageUpdater.last;
    }
    static void terminal(int calls, int updates) {
        ImageUpdater updater = ImageUpdater.last;
        assert !updater.isUploadingImage() && updater.delegate == null && updater.parentFragment == null;
        assert history == updates && persisted == updates * (full == null ? 1 : 2) && interfaceUpdates == updates * 2;
        assert events.subscribed.isEmpty() && rpc.calls == calls && done == 1 && applied == updates;
    }
    static void ack(ImageUpdater updater) {
        updater.didReceivedNotification(events.fileUploaded, ACCOUNT, files.path, new TLRPC.InputFile());
    }
    static void chunk(ImageUpdater updater, MessageObject owner) {
        updater.didReceivedNotification(events.fileNewChunkAvailable, ACCOUNT, owner, PATH, 80L, 80L, 1f, 1500000L);
    }
    public static void main(String[] args) throws Exception {
        reset(); int[] rotation = {-1};
        assert SendMessagesHelper.createVideoThumbnailAtTime(PATH, 1500, rotation, true) != null;
        assert nativeMs == 1500 && nativeReleased == 1 && rotation[0] == 90 && platformUs == -1;
        reset(); noNativeFrame = true;
        assert SendMessagesHelper.createVideoThumbnailAtTime(PATH, 1500, rotation, true) != null;
        assert nativeReleased == 1 && platformReleased == 1 && rotation[0] == 0;
        assert platformUs == 1_500_000 && captureModes.equals(Arrays.asList(3));
        reset(); thumbnailError = noPlatformFrame = true;
        assert SendMessagesHelper.createVideoThumbnailAtTime(PATH, 1500, null, true) != null;
        assert nativeReleased == 1 && platformReleased == 1;
        assert platformUs == 1_500_000 && captureModes.equals(Arrays.asList(3, 2));
        reset(); noPlatformFrame = true;
        assert SendMessagesHelper.createVideoThumbnailAtTime(PATH, 1_500_000) != null;
        assert nativeReleased == 0 && platformReleased == 1;
        assert platformUs == 1_500_000 && captureModes.equals(Arrays.asList(1, 3));

        reset(); noBitmap = true; select(false, false); terminal(0, 0);
        reset(); decodeError = true; select(false, false); terminal(0, 0);
        reset(); scaleError = true; select(false, false); terminal(0, 0); assert recycled == 1;
        reset(); media.reject = true; select(true, false); terminal(0, 0); assert !media.cancelled;
        reset(); media.busy = true;
        ImageUpdater pending = select(true, false);
        assert media.queued == pending.convertingVideo && pending.isUploadingImage() && done == 0;
        pending.cancel();
        assert media.queued == null && media.busy && media.cancelled;
        terminal(0, 0);

        reset(); ImageUpdater u = select(false, false);
        assert done == 0 && rpc.calls == 0 && files.started == 1;
        u.didReceivedNotification(events.fileUploadProgressChanged, ACCOUNT, files.path, 50L, 100L, false);
        u.didReceivedNotification(events.fileUploadProgressChanged, ACCOUNT, files.path, 10L, 200L, false);
        u.didReceivedNotification(events.fileUploadProgressChanged, ACCOUNT, files.path, 100L, 100L, true);
        assert u.currentImageProgress == .5f;
        u.didReceivedNotification(events.fileUploaded, ACCOUNT, files.path, null, new Object());
        u.didReceivedNotification(events.fileUploadFailed, ACCOUNT, files.path, true);
        u.didReceivedNotification(events.fileUploadFailed, 0, files.path);
        u.didReceivedNotification(events.fileUploadFailed, ACCOUNT, "other.jpg");
        assert u.isUploadingImage() && done == 0;
        u.didReceivedNotification(events.fileUploadFailed, ACCOUNT, files.path);
        ack(u); u.cancel(); terminal(0, 0);
        reset(); u = select(false, false); config.owner = 99; ack(u); terminal(0, 0);
        reset(); u = select(false, false); rpc.reject = true; ack(u); terminal(1, 0);
        reset(); u = select(false, false); ack(u); ack(u);
        assert rpc.request.flags == 1 && done == 0;
        rpc.reply.run(null, "rpc failure"); rpc.reply.run(new TLRPC.TL_photos_photo(), null); terminal(1, 0);
        reset(); u = select(false, false); ack(u); config.owner = 99;
        rpc.reply.run(new TLRPC.TL_photos_photo(), null); terminal(1, 0);

        reset(); showAvatartConstructorForUpdateUserPhoto(new ChatActivity(), new TLRPC.VideoSize());
        assert rpc.request.flags == 16; rpc.reply.run(new TLRPC.TL_photos_photo(), null);
        assert applied == 1 && history == 1 && persisted == 2 && rpc.calls == 1 && done == 0;
        assert ImageUpdater.last.delegate == null && events.subscribed.isEmpty();
        reset(); full = null; u = select(false, false); ack(u);
        rpc.reply.run(new TLRPC.TL_photos_photo(), null); terminal(1, 1);
        reset(); u = select(false, false); ack(u);
        TLRPC.TL_photos_photo malformed = new TLRPC.TL_photos_photo(); malformed.photo = null;
        rpc.reply.run(malformed, null); terminal(1, 0);
        reset(); u = select(true, true);
        assert files.started == 0 && rpc.request.flags == 16 && rpc.request.video_emoji_markup != null;
        rpc.reply.run(new TLRPC.TL_photos_photo(), null); terminal(1, 1);
        reset(); u = select(true, false); MessageObject owner = u.convertingVideo;
        u.didReceivedNotification(events.filePreparingStarted, ACCOUNT, owner, "foreign.mp4");
        u.didReceivedNotification(events.fileNewChunkAvailable, ACCOUNT, owner, "foreign.mp4", 80L, 80L, 1f, 1000L);
        u.didReceivedNotification(events.fileNewChunkAvailable, ACCOUNT, owner, PATH, 0L, 0L, 0.1f, 0L);
        assert files.started == 0 && u.convertingVideo == owner;
        u.didReceivedNotification(events.filePreparingStarted, ACCOUNT, owner, PATH);
        u.didReceivedNotification(events.filePreparingFailed, ACCOUNT, owner, PATH);
        assert PATH.equals(files.cancelled); terminal(0, 0);
        reset(); u = select(true, false); owner = u.convertingVideo;
        u.didReceivedNotification(events.filePreparingStarted, ACCOUNT, owner, PATH);
        u.didReceivedNotification(events.fileUploadFailed, ACCOUNT, PATH);
        assert media.cancelled; terminal(0, 0);
        reset(); u = select(true, false); chunk(u, u.convertingVideo);
        u.cancel(); Utilities.globalQueue.pending.remove().run(); ack(u); terminal(0, 0);
        assert nativeMs == -1 && platformUs == -1;

        for (int order = 0; order < 3; order++) {
            reset(); u = select(true, false); owner = u.convertingVideo;
            TLRPC.PhotoSize preview = u.smallPhoto;
            if (order != 1) u.didReceivedNotification(events.filePreparingStarted, ACCOUNT, owner, PATH);
            if (order == 0) ack(u);
            chunk(u, owner); chunk(u, owner);
            if (order == 1) ack(u);
            assert rpc.calls == 0 && u.isUploadingImage() && files.started == 1;
            assert files.finalChunks == (order == 0 ? 0 : 1);
            thumbnailError = platformError = order == 0; scaleError = order == 1;
            Utilities.globalQueue.pending.remove().run();
            assert nativeMs == 1500 && nativeReleased == 1;
            assert order != 0 || (platformReleased == 1 && platformUs == 1_500_000);
            assert (u.smallPhoto == preview) == (order != 2);
            if (order == 2) ack(u);
            assert rpc.request.flags == 6 && rpc.request.video_start_ts == 1.5;
            TLRPC.TL_photos_photo result = new TLRPC.TL_photos_photo();
            result.photo.video_sizes.add(new TLRPC.VideoSize());
            assert new File(PATH).createNewFile();
            rpc.reply.run(result, null); terminal(1, 1);
            assert !new File(PATH).exists() && new File("cached.mp4").delete();
            assert user.photo.has_video;
        }
        TLRPC.Photo photo = new TLRPC.Photo(); TLRPC.User user = new TLRPC.User();
        photo.sizes.add(new TLRPC.PhotoSize()); photo.sizes.add(new TLRPC.PhotoSize());
        applyPhotoToUser(photo, user, false);
        assert user.photo.dc_id == 4 && user.photo.photo_id == 98L;
        assert user.photo.photo_small == photo.sizes.get(0).location && user.photo.photo_big == photo.sizes.get(1).location;
    }
}
'''
fields = UPDATER[UPDATER.index('public BaseFragment parentFragment;'):UPDATER.index('private boolean forceDarkTheme;')]
with TemporaryDirectory() as tmp:
    source = Path(tmp) / 'AvatarUploadTest.java'
    source.write_text(harness.replace('UPDATER_FIELDS', fields).replace('UPDATER_METHODS', updater)
                      .replace('THUMBNAIL_METHODS', thumbnail).replace('PHOTO_METHODS', photo), encoding='utf-8')
    run(['javac', '-encoding', 'UTF-8', '-d', tmp, source], check=True)
    run(['java', '-ea', '-cp', tmp, 'AvatarUploadTest'], check=True, cwd=tmp)
