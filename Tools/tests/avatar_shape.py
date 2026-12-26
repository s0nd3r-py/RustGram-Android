#!/usr/bin/env python3
"""CI host regression for avatar intent, using the production Java classifier.

Run: python3 Tools/tests/avatar_shape.py (JDK 17+).
Compiles the actual classification methods with minimal type-only Android/Telegram
stubs. Expected outcomes are hand-written independently of the implementation.
Source guards cover integration points that the small host harness cannot execute.
The cache fixture uses host ImageIO. Android decoding, Canvas and lifecycle/thread
scheduling still require device checks.
"""

from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "TMessagesProj/src/main/java"
receiver = (JAVA / "org/telegram/messenger/ImageReceiver.java").read_text()
helper = (JAVA / "me/s0nd3r/rustgram/core/RustAvatarShapeHelper.kt").read_text()
avatar_drawable = (JAVA / "org/telegram/ui/Components/AvatarDrawable.java").read_text()


def method(source, signature):
    """Extract an intact production method, including its body."""
    start = source.index(signature)
    body = source.index("{", start)
    depth = 1
    end = body + 1
    while depth:
        if source[end] == "{":
            depth += 1
        elif source[end] == "}":
            depth -= 1
        end += 1
    return source[start:end]


classifier = "\n".join(method(receiver, signature) for signature in (
    "private static boolean isAvatarLocation(",
    "private static boolean isAvatarRequest(",
    "private static long avatarUserId(",
))

# Guard both shader branches and the helper's non-avatar fast path. These guards
# supplement the executable decision tests; they are not rendering assertions.
draw = method(receiver, "protected void drawDrawable(")
assert draw.count("drawShapedBitmapRect(canvas, roundRect, roundRadius[0], roundPaint, isAvatar, avatarUid, avatarAccount)") == 2
assert "pushUserAvatarShape" not in draw and "popUserAvatarShape" not in draw
assert "drawable == backgroundThreadDrawHolder.crossfadeImage ? backgroundThreadDrawHolder.crossfadeIsAvatar : backgroundThreadDrawHolder.isAvatar" in draw
assert "drawable == crossfadeImage ? crossfadeIsAvatar : currentIsAvatar" in draw
helper_draw = method(helper, "fun drawShapedBitmapRect(")
content_fallback = helper_draw.index("if (!isAvatar)")
setting_read = helper_draw.index("val effectiveShape = shapeForUser(userId, account)")
assert content_fallback < helper_draw.index("canvas.drawRoundRect") < helper_draw.index("return") < setting_read
assert "ThreadLocal<PathCache>" in helper
assert avatar_drawable.count("RustAvatarShapeHelper.drawShapedCircle(") == 2  # background and archive progress

snapshot = method(receiver, "public BackgroundThreadDrawHolder setDrawInBackgroundThread(")
assert "holder.isAvatar = currentIsAvatar;" in snapshot
assert "holder.crossfadeIsAvatar = crossfadeIsAvatar;" in snapshot
assert "holder.avatarAccount = currentAccount;" in snapshot
assert "holder.avatarUserId = currentAvatarUserId;" in snapshot
assert "holder.crossfadeAvatarUserId = crossfadeAvatarUserId;" in snapshot
bitmap_setter = method(receiver, "public void setImageBitmap(Drawable bitmap)")
assert "currentIsAvatar = bitmap instanceof AvatarDrawable || bitmap instanceof VectorAvatarThumbDrawable;" in bitmap_setter
assert bitmap_setter.count("crossfadeIsAvatar = currentIsAvatar;") == 3
request_setter = method(receiver, "private void setImage(ImageLocation mediaLocation,")
assert request_setter.count("crossfadeIsAvatar = currentIsAvatar;") == 4
assert request_setter.count("crossfadeAvatarUserId = currentAvatarUserId;") == 4
assert bitmap_setter.count("crossfadeAvatarUserId = currentAvatarUserId;") == 3
assert request_setter.count("currentAvatarUserId = avatarUserId(currentIsAvatar,") == 3
assert "setImageBackup.isAvatar = isAvatarRequest(" in request_setter
assert "currentIsAvatar = isAvatarRequest(null," in request_setter  # static-only request
assert "currentIsAvatar = isAvatarRequest(" in request_setter[request_setter.index("if (!canceledLoading)"):]
detach = method(receiver, "public void onDetachedFromWindow()")
assert "setImageBackup.isAvatar = currentIsAvatar;" in detach
restore = method(receiver, "public boolean setBackupImage()")
assert "setImageBackup.avatarUserId = currentAvatarUserId;" in detach
assert "temp.cacheType, temp.isAvatar, temp.avatarUserId);" in restore
assert "currentCacheType, currentIsAvatar, currentAvatarUserId);" in receiver  # retry after bitmap error
explicit = method(receiver, "public void setForUserOrChat(TLObject object, Drawable avatarDrawable, Object parentObject, boolean animationEnabled,")
assert explicit.count(", 0, true, avatarUserId);") == 4

test = r"""
class Drawable {}
class BitmapDrawable extends Drawable {}
class AvatarDrawable extends Drawable { long getAvatarUserId() { return 57L; } }
class VectorAvatarThumbDrawable extends Drawable {}
class SvgDrawable extends Drawable {}
class TLRPC {
    static class PhotoSize {}
    static class TL_photoStrippedSize extends PhotoSize {}
    static class TL_photoPathSize extends PhotoSize {}
    static class Photo { Drawable strippedBitmap; }
    static class User { long id; Photo photo; }
    static class InputPeer { long user_id; }
    static class Chat { Photo photo; }
    static class StickerSet {}
}
class MessageObject {
    static final int TYPE_ACTION_PHOTO = 11;
    int type;
    final boolean round;
    MessageObject(boolean round) { this.round = round; }
    MessageObject(boolean round, int type) { this.round = round; this.type = type; }
    boolean isRoundVideo() { return round; }
}
class ImageLocation {
    static final int TYPE_BIG = 0, TYPE_SMALL = 1, TYPE_STRIPPED = 2;
    TLRPC.InputPeer photoPeer;
    int photoPeerType;
    TLRPC.PhotoSize photoSize;
    Object document, stickerSet, photo;
}
public class AvatarShapeTest {
    // PRODUCTION_CLASSIFIER
    static int assertions;
    static void check(String name, boolean expected, ImageLocation media,
            String filter, ImageLocation image, ImageLocation thumb,
            Drawable placeholder, Object parent, boolean explicit) {
        boolean actual = isAvatarRequest(media, filter, image, thumb, placeholder, parent, explicit);
        if (actual != expected) throw new AssertionError(name + ": expected " + expected + ", got " + actual);
        assertions++;
    }
    static ImageLocation peer(int type) {
        ImageLocation location = new ImageLocation();
        location.photoPeer = new TLRPC.InputPeer(); location.photoPeerType = type;
        return location;
    }
    public static void main(String[] args) {
        ImageLocation ordinary = new ImageLocation(); ordinary.photo = new Object();
        ImageLocation sticker = new ImageLocation(); sticker.stickerSet = new Object();
        ImageLocation document = new ImageLocation(); document.document = new Object();
        TLRPC.User user = new TLRPC.User(); user.photo = new TLRPC.Photo();
        user.photo.strippedBitmap = new BitmapDrawable();
        TLRPC.Chat chat = new TLRPC.Chat(); chat.photo = new TLRPC.Photo();
        chat.photo.strippedBitmap = new BitmapDrawable();
        user.id = 44L;
        ImageLocation owner = peer(ImageLocation.TYPE_SMALL);
        owner.photoPeer.user_id = 39L;
        ImageLocation group = peer(ImageLocation.TYPE_BIG);
        AvatarDrawable stale = new AvatarDrawable();
        if (avatarUserId(true, true, 81L, null, null, null, chat, stale) != 81L
                || avatarUserId(true, true, 0L, null, null, null, user, stale) != 0L
                || avatarUserId(false, true, 81L, owner, null, null, user, stale) != 0L
                || avatarUserId(true, false, 0L, group, null, null, user, stale) != 0L
                || avatarUserId(true, false, 0L, owner, null, null, user, stale) != 39L
                || avatarUserId(true, false, 0L, null, null, null, user, stale) != 44L
                || avatarUserId(true, false, 0L, null, null, null, chat, stale) != 0L
                || avatarUserId(true, false, 0L, null, null, null, null, stale) != 57L)
            throw new AssertionError("A reused portrait must follow the photo peer and clear stale user shapes");
        assertions += 8;
        Object[] contentParents = {null, user, chat, new TLRPC.StickerSet(), new MessageObject(false)};
        for (Object parent : contentParents) {
            for (ImageLocation content : new ImageLocation[]{ordinary, sticker, document}) {
                check("rounded content does not imply avatar", false, null, null, content, null, null, parent, false);
                check("content with SVG thumb", false, null, null, content, ordinary, new SvgDrawable(), parent, false);
            }
            check("standalone bitmap and parent do not imply avatar", false, null, null, null, null, new BitmapDrawable(), parent, false);
        }
        // TYPE_BIG is zero: photoPeerType alone must never classify content.
        for (int type : new int[]{0, 1, 2, 3, 4, -1}) {
            ImageLocation noPeer = new ImageLocation(); noPeer.photoPeerType = type;
            check("type without peer", false, null, null, noPeer, null, null, user, false);
        }
        for (int type : new int[]{ImageLocation.TYPE_BIG, ImageLocation.TYPE_SMALL}) {
            ImageLocation avatar = peer(type);
            check("image peer avatar", true, null, null, avatar, null, null, null, false);
            check("media peer avatar", true, avatar, null, null, null, null, null, false);
            check("thumb peer avatar", true, null, null, null, avatar, null, null, false);
            check("stripped thumb inherits avatar request", true, null, null, avatar, ordinary, new BitmapDrawable(), user, false);
            check("animated avatar with peer image", true, document, null, avatar, null, new BitmapDrawable(), user, false);
        }
        check("unknown peer type", false, null, null, peer(99), null, null, null, false);
        check("initials placeholder", true, null, null, null, null, new AvatarDrawable(), null, false);
        check("content in avatar slot with initials", true, null, null, ordinary, null, new AvatarDrawable(), null, false);
        check("vector avatar", true, null, null, null, null, new VectorAvatarThumbDrawable(), null, false);
        check("animated avatar filter", true, document, "avatar", null, null, null, user, false);
        check("unrelated filter", false, document, "not_avatar", null, null, null, user, false);
        check("profile gallery path", true, null, null, ordinary, null, null, "avatar_42", false);
        check("unrelated string parent", false, null, null, ordinary, null, null, "42", false);
        check("cached stripped user fallback", true, null, null, null, null, user.photo.strippedBitmap, user, false);
        check("cached stripped chat fallback", true, null, null, null, null, chat.photo.strippedBitmap, chat, false);
        check("foreign stripped bitmap", false, null, null, null, null, chat.photo.strippedBitmap, user, false);
        check("cached thumb does not relabel content", false, null, null, document, null, user.photo.strippedBitmap, user, false);
        ImageLocation stripped = new ImageLocation(); stripped.photoSize = new TLRPC.TL_photoStrippedSize();
        // ProfileSearchCell: missing full peer location, cached bitmap AND stripped location.
        check("profile search user stripped fallback", true, null, null, null, stripped, user.photo.strippedBitmap, user, false);
        check("profile search chat stripped fallback", true, null, null, null, stripped, chat.photo.strippedBitmap, chat, false);
        check("stripped location with foreign cached bitmap", false, null, null, null, stripped, chat.photo.strippedBitmap, user, false);
        check("stripped location with unrelated bitmap", false, null, null, null, stripped, new BitmapDrawable(), user, false);
        check("stripped location without cached bitmap", false, null, null, null, stripped, null, user, false);
        check("stripped location without parent", false, null, null, null, stripped, user.photo.strippedBitmap, null, false);
        check("stripped location with ordinary image", false, null, null, ordinary, stripped, user.photo.strippedBitmap, user, false);
        check("stripped location with content media", false, document, null, null, stripped, user.photo.strippedBitmap, user, false);
        ImageLocation typeOnly = new ImageLocation(); typeOnly.photoPeerType = ImageLocation.TYPE_STRIPPED;
        ImageLocation pathThumb = new ImageLocation(); pathThumb.photoSize = new TLRPC.TL_photoPathSize();
        for (ImageLocation unrelated : new ImageLocation[]{ordinary, document, sticker, typeOnly, pathThumb}) {
            check("cached bitmap with unrelated user thumb", false, null, null, null, unrelated, user.photo.strippedBitmap, user, false);
            check("cached bitmap with unrelated chat thumb", false, null, null, null, unrelated, chat.photo.strippedBitmap, chat, false);
        }
        // ChatActionCell uses ordinary photo/video locations and a bitmap or no placeholder.
        MessageObject photoChange = new MessageObject(false, MessageObject.TYPE_ACTION_PHOTO);
        check("service photo avatar without placeholder", true, null, null, ordinary, null, null, photoChange, false);
        check("service photo avatar with bitmap", true, null, null, ordinary, stripped, new BitmapDrawable(), photoChange, false);
        check("service avatar in media slot", true, ordinary, "autoplay", null, stripped, null, photoChange, false);
        check("ordinary message photo stays content", false, null, null, ordinary, stripped, null, new MessageObject(false), false);
        check("different service message type stays content", false, null, null, ordinary, stripped, new BitmapDrawable(), new MessageObject(false, 10), false);
        check("explicit avatar without peer/hash/parent", true, null, null, null, ordinary, new BitmapDrawable(), null, true);
        check("explicit static avatar with custom parent", true, null, null, null, null, new BitmapDrawable(), new Object(), true);
        MessageObject video = new MessageObject(true);
        check("round video", false, document, null, ordinary, ordinary, new BitmapDrawable(), video, false);
        check("round video overrides placeholder", false, document, null, null, null, new AvatarDrawable(), video, false);
        check("round video overrides peer", false, null, null, peer(0), null, null, video, false);
        check("round video overrides explicit signals", false, document, "avatar", null, null, null, video, true);
        check("round video overrides service avatar type", false, null, null, ordinary, stripped, null, new MessageObject(true, MessageObject.TYPE_ACTION_PHOTO), false);
        // Sequential independent requests: no static/shared classifier state leaks.
        for (int i = 0; i < 100; i++) {
            check("rebind avatar", true, null, null, peer(1), null, null, user, false);
            check("rebind sticker", false, null, null, sticker, null, null, user, false);
        }
        System.out.println("Avatar intent: " + assertions + " independent cases passed; integration guards passed");
    }
}
""".replace("// PRODUCTION_CLASSIFIER", classifier)

with tempfile.TemporaryDirectory(prefix="rustgram-avatar-shape-") as directory:
    root = Path(directory)
    source = root / "AvatarShapeTest.java"
    source.write_text(test)
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(root), str(source)], check=True)
    subprocess.run(["java", "-cp", str(root), "AvatarShapeTest"], check=True)

# A failed transfer drops its CacheImage. Rebinding the same photo must then
# request the real image again, while an in-flight request stays coalesced.
loader = (JAVA / "org/telegram/messenger/ImageLoader.java").read_text()
same_key = request_setter[request_setter.index("if (mediaKey == null && currentImageKey"):
                          request_setter.index("ImageLocation strippedLoc;")]
failure = method(receiver, "void onAvatarLoadFailed(")
retry = r'''
import java.util.*;
public class AvatarRetryTest {
    static class Drawable {}
    static class AnimatedFileDrawable extends Drawable {
        boolean isWebmSticker;
        AnimatedFileDrawable makeCopy() { return this; }
        void recycle() {}
    }
    static class ImageLocation {
        static final int TYPE_SMALL=1, TYPE_BIG=0;
        Object photoPeer = new Object(); int photoPeerType=TYPE_SMALL;
    }
    static class AndroidUtilities {
        static final Deque<Runnable> ui = new ArrayDeque<>();
        static void runOnUIThread(Runnable r) { ui.add(r); }
        static void drain() { while (!ui.isEmpty()) ui.remove().run(); }
    }
    static class ImageLoader {
        static final ImageLoader instance = new ImageLoader();
        static ImageLoader getInstance() { return instance; }
        void loadImageForImageReceiver(ImageReceiver r, Object ignored) { r.getNewGuid(); r.loads++; }
    }
    static class ImageReceiver {
        static final int TYPE_IMAGE=0, TYPE_THUMB=1;
        int currentAccount=1, currentGuid, loads;
        boolean canceledLoading, currentIsAvatar=true, avatarLoadFailed;
        long currentAvatarUserId;
        long avatarUserId(Object... args) { return (long) args[2]; }
        String currentImageKey="peer@50_50", currentMediaKey;
        ImageLocation currentImageLocation=new ImageLocation();
        Drawable currentImageDrawable,currentThumbDrawable,currentMediaDrawable,staticThumbDrawable=new Drawable();
        Object preloadReceivers, currentParentObject;
        interface Delegate { void didSetImage(ImageReceiver r, boolean a, boolean b, boolean c); }
        Delegate delegate;
        int getTag(int type) { return type; }
        boolean setImageBitmapByKey(Drawable d,String k,int type,boolean cached,int guid) { throw new AssertionError(); }
        void invalidate() {}
        boolean isAvatarRequest(Object... args) { return true; }
        __RECEIVER__
        void rebind() {
            String imageKey=currentImageKey, mediaKey=null, mediaFilter=null;
            ImageLocation imageLocation=new ImageLocation(), mediaLocation=null, thumbLocation=null;
            Drawable thumb=staticThumbDrawable; Object parentObject=new Object(); boolean avatarIntent=true;
            long explicitAvatarUserId = 42L;
            __SAME_KEY__
            throw new AssertionError("same-key retry discarded its existing thumbnail");
        }
    }
    static class CacheImage {
        int currentAccount=1, type;
        ImageLocation imageLocation=new ImageLocation();
        String key="peer@50_50",url="peer.jpg";
        ArrayList<ImageReceiver> imageReceiverArray=new ArrayList<>();
        ArrayList<Integer> imageReceiverGuidsArray=new ArrayList<>(), types=new ArrayList<>();
        ArrayList<String> keys=new ArrayList<>();
        Map<Object,Object> imageLoadingByUrl=new HashMap<>(), imageLoadingByUrlPframe=new HashMap<>(),
            imageLoadingByKeys=new HashMap<>(), imageLoadingByTag=new HashMap<>();
        Set<String> imageLoadingKeys=new HashSet<>();
        String cutFilter(String k) {return k;}
        void decrementUseCount(String k) {}
        void fail(ImageReceiver r,String k,int slot) {
            imageReceiverArray.add(r);imageReceiverGuidsArray.add(r.currentGuid);types.add(slot);keys.add(k);
            setImageAndClear(null,null);
        }
        __DELIVERY__
    }
    public static void main(String[] args) {
        ImageReceiver r=new ImageReceiver(); Drawable preview=r.staticThumbDrawable;
        r.loadImage(); r.rebind();
        if (r.currentAvatarUserId != 42L) throw new AssertionError("same key lost the portrait owner");
        if (r.loads!=1) throw new AssertionError("duplicate in-flight avatar");
        new CacheImage().fail(r,r.currentImageKey,0); AndroidUtilities.drain();
        r.rebind(); r.rebind();
        if (r.loads!=2 || r.staticThumbDrawable!=preview) throw new AssertionError("failed avatar stuck on stripped preview");
        new CacheImage().fail(r,r.currentImageKey,0); r.loadImage(); AndroidUtilities.drain(); r.rebind();
        if (r.loads!=3) throw new AssertionError("stale failure restarted current request");
        new CacheImage().fail(r,"other@50_50",0);
        new CacheImage().fail(r,r.currentImageKey,1);
        CacheImage other=new CacheImage(); other.currentAccount=2; other.fail(r,r.currentImageKey,0);
        AndroidUtilities.drain(); r.rebind();
        if (r.loads!=3) throw new AssertionError("wrong key, slot or account retried");
        r.currentImageDrawable=new Drawable(); new CacheImage().fail(r,r.currentImageKey,0);
        AndroidUtilities.drain(); r.rebind();
        if (r.loads!=3) throw new AssertionError("loaded image retried");
        System.out.println("Avatar retry: same-key recovery and stale failure rejection passed");
    }
}
'''.replace("__RECEIVER__", "\n".join([method(receiver, "private static boolean isAvatarLocation("),
    method(receiver, "public int getNewGuid("), method(receiver, "private void loadImage("), failure])) \
    .replace("__SAME_KEY__", same_key).replace("__DELIVERY__", method(loader, "public void setImageAndClear("))
with tempfile.TemporaryDirectory(prefix="rustgram-avatar-retry-") as directory:
    source = Path(directory) / "AvatarRetryTest.java"
    source.write_text(retry)
    subprocess.run(["javac", "-d", directory, str(source)], check=True)
    subprocess.run(["java", "-cp", directory, "AvatarRetryTest"], check=True)

# A failed filtered peer-photo decode must evict an app-owned corrupt file.
# Otherwise a same-key bind will select the existing file again and never
# restart FileLoader, despite AvatarRetryTest observing the failure and rebinding.
# Exercise the actual main-image null branch on both the original and fixed loader.
decode = method(loader, "private void runInternal()")
failed = method(decode[decode.index("if (image == null && (secureDocumentKey"):], "if (image == null) {")
helpers = loader[loader.index(decode) + len(decode):loader.index("private Bitmap applyWallpaperSetting(")]

cache_failure = r"""
import java.io.*;
import java.nio.file.Files;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
public class AvatarCacheFailureTest {
    static class FileLoader {
        static final int MEDIA_DIR_CACHE = 0;
        static File cache;
        static File checkDirectory(int type) { return cache; }
    }
    static class ImageReceiver { static final int TYPE_IMAGE = 0; }
    static class Location { long volume_id = 42; int local_id = 9; }
    static class ImageLocation {
        static final int TYPE_BIG = 0, TYPE_SMALL = 1;
        int photoPeerType = TYPE_SMALL;
        Object photoPeer = new Object(); String path;
        Location location = new Location();
        boolean isEncrypted() { return false; }
    }
    static class CacheImage {
        String filter = "50_50";
        int type = ImageReceiver.TYPE_IMAGE;
        ImageLocation imageLocation = new ImageLocation();
        File encryptionKeyPath;
    }
    static class BitmapFactory {
        static class Options { boolean inJustDecodeBounds; int outWidth = -1, outHeight = -1; }
        static void decodeStream(InputStream stream, Object padding, Options opts) throws IOException {
            if (!opts.inJustDecodeBounds) throw new AssertionError("unnecessary full decode");
            BufferedImage bitmap = ImageIO.read(stream);
            if (bitmap != null) { opts.outWidth = bitmap.getWidth(); opts.outHeight = bitmap.getHeight(); }
        }
    }
    final CacheImage cacheImage = new CacheImage();
    final Object sync = new Object();
    boolean isCancelled;
    // HELPERS
    void check(File cacheFileFinal, boolean canDeleteFile, boolean keep, String name) throws Exception {
        byte[] original = Files.readAllBytes(cacheFileFinal.toPath());
        Object image = null;
        // FAILED_DECODE
        if (cacheFileFinal.exists() != keep) throw new AssertionError(name);
        if (keep && !java.util.Arrays.equals(original, Files.readAllBytes(cacheFileFinal.toPath())))
            throw new AssertionError(name + " changed contents");
    }
    public static void main(String[] args) throws Exception {
        FileLoader.cache = Files.createDirectory(new File(args[0], "cache").toPath()).toFile();
        File file = new File(FileLoader.cache, "42_9.jpg");
        byte[] invalid = {1, 2, 3};
        Files.write(file.toPath(), invalid);
        if (ImageIO.read(file) != null) throw new AssertionError("bad fixture");
        AvatarCacheFailureTest task = new AvatarCacheFailureTest();
        task.check(file, false, true, "caller-owned source deleted");
        task.isCancelled = true;
        task.check(file, true, true, "cancelled decode evicted photo");
        task.isCancelled = false;
        task.cacheImage.imageLocation.photoPeer = null;
        task.check(file, true, true, "ordinary filtered photo deleted");
        task.cacheImage.imageLocation.photoPeer = new Object();
        task.cacheImage.encryptionKeyPath = new File(args[0], "key");
        task.check(file, true, true, "encrypted cache deleted");
        task.cacheImage.encryptionKeyPath = null;
        File other = new File(FileLoader.cache, "42_10.jpg");
        Files.write(other.toPath(), invalid);
        task.check(other, true, true, "other photo deleted");
        File outside = new File(args[0], file.getName());
        Files.write(outside.toPath(), invalid);
        task.check(outside, true, true, "file outside cache deleted");
        for (int type : new int[]{ImageLocation.TYPE_SMALL, ImageLocation.TYPE_BIG}) {
            task.cacheImage.imageLocation.photoPeerType = type;
            task.cacheImage.filter = type == ImageLocation.TYPE_SMALL ? "50_50" : "100_100";
            Files.write(file.toPath(), invalid);
            task.check(file, true, false, "corrupt filtered peer photo still blocks download");
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", file);
            task.check(file, true, true, "valid replacement deleted after stale failure");
        }
        System.out.println("Avatar cache failure recovery and file preservation passed");
    }
}
""".replace("// HELPERS", helpers).replace("// FAILED_DECODE", failed)
with tempfile.TemporaryDirectory(prefix="rustgram-avatar-cache-failure-") as directory:
    source = Path(directory) / "AvatarCacheFailureTest.java"
    source.write_text(cache_failure)
    subprocess.run(["javac", "-d", directory, str(source)], check=True)
    subprocess.run(["java", "-cp", directory, "AvatarCacheFailureTest", directory], check=True)
