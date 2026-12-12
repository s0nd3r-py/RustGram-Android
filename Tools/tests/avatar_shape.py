#!/usr/bin/env python3
"""CI host regression for avatar intent, using the production Java classifier.

Run: python3 Tools/tests/avatar_shape.py (JDK 17+).
Compiles the actual classification methods with minimal type-only Android/Telegram
stubs. Expected outcomes are hand-written independently of the implementation.
Source guards cover integration points that the small host harness cannot execute.
This does not rasterize Canvas, decode media, or exercise Android lifecycle/thread
scheduling. APK and device checks remain necessary for those coverage limits.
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
))

# Guard both shader branches and the helper's non-avatar fast path. These guards
# supplement the executable decision tests; they are not rendering assertions.
draw = method(receiver, "protected void drawDrawable(")
assert draw.count("drawShapedBitmapRect(canvas, roundRect, roundRadius[0], roundPaint, isAvatar)") == 2
assert "drawable == backgroundThreadDrawHolder.crossfadeImage ? backgroundThreadDrawHolder.crossfadeIsAvatar : backgroundThreadDrawHolder.isAvatar" in draw
assert "drawable == crossfadeImage ? crossfadeIsAvatar : currentIsAvatar" in draw
helper_draw = method(helper, "fun drawShapedBitmapRect(")
content_fallback = helper_draw.index("if (!isAvatar)")
setting_read = helper_draw.index("val shape = CherrygramAppearanceConfig.avatarShape")
assert content_fallback < helper_draw.index("canvas.drawRoundRect") < helper_draw.index("return") < setting_read
assert "ThreadLocal<PathCache>" in helper
assert avatar_drawable.count("RustAvatarShapeHelper.drawShapedCircle(") == 2  # background and archive progress

snapshot = method(receiver, "public BackgroundThreadDrawHolder setDrawInBackgroundThread(")
assert "holder.isAvatar = currentIsAvatar;" in snapshot
assert "holder.crossfadeIsAvatar = crossfadeIsAvatar;" in snapshot
bitmap_setter = method(receiver, "public void setImageBitmap(Drawable bitmap)")
assert "currentIsAvatar = bitmap instanceof AvatarDrawable || bitmap instanceof VectorAvatarThumbDrawable;" in bitmap_setter
assert bitmap_setter.count("crossfadeIsAvatar = currentIsAvatar;") == 3
request_setter = method(receiver, "private void setImage(ImageLocation mediaLocation,")
assert request_setter.count("crossfadeIsAvatar = currentIsAvatar;") == 4
assert "setImageBackup.isAvatar = isAvatarRequest(" in request_setter
assert "currentIsAvatar = isAvatarRequest(null," in request_setter  # static-only request
assert "currentIsAvatar = isAvatarRequest(" in request_setter[request_setter.index("if (!canceledLoading)"):]
detach = method(receiver, "public void onDetachedFromWindow()")
assert "setImageBackup.isAvatar = currentIsAvatar;" in detach
restore = method(receiver, "public boolean setBackupImage()")
assert "temp.cacheType, temp.isAvatar);" in restore
assert "currentCacheType, currentIsAvatar);" in receiver  # retry after bitmap error
explicit = method(receiver, "public void setForUserOrChat(TLObject object, Drawable avatarDrawable, Object parentObject, boolean animationEnabled,")
assert explicit.count(", 0, true);") == 4

test = r"""
class Drawable {}
class BitmapDrawable extends Drawable {}
class AvatarDrawable extends Drawable {}
class VectorAvatarThumbDrawable extends Drawable {}
class SvgDrawable extends Drawable {}
class TLRPC {
    static class PhotoSize {}
    static class TL_photoStrippedSize extends PhotoSize {}
    static class TL_photoPathSize extends PhotoSize {}
    static class Photo { Drawable strippedBitmap; }
    static class User { Photo photo; }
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
    Object photoPeer;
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
        location.photoPeer = new Object(); location.photoPeerType = type;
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
