#!/usr/bin/env python3
"""CI host regressions for peer avatars, sticker tabs and image rebinds (JDK 17+).

Exercise the production message-context and photo-location methods with synthetic
peers. A stripped preview must not be the only location for a resolvable sender.
Exercise subscription and retry decisions with a fake UI queue and loader, without
Android rendering, disk access by the loader, or network requests.
"""

from pathlib import Path
import subprocess
import tempfile


JAVA = Path(__file__).resolve().parents[2] / "TMessagesProj/src/main/java/org/telegram/messenger"
locations = (JAVA / "ImageLocation.java").read_text()
controller = (JAVA / "MessagesController.java").read_text()
dialogs = (JAVA / "DialogObject.java").read_text()
receiver = (JAVA / "ImageReceiver.java").read_text()
loader = (JAVA / "ImageLoader.java").read_text()
files = (JAVA / "FileLoader.java").read_text()
chat_activity = (JAVA.parent / "ui/ChatActivity.java").read_text()

assert "if (cell != null && !cell.isCompactMode()) {\n                                ImageReceiver cellAvatar = cell.getAvatarImage();" in chat_activity, \
    "compact-mode scrim should leave the author avatar to ChatMessageCell name layout"
assert "scrimSenderAvatarReceiver" not in chat_activity, \
    "a private message without an avatar gutter must not draw a sender over its text"


def method(source, signature):
    start = source.index(signature)
    end = source.index("{", start) + 1
    depth = 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


test = r"""
import java.util.*;

public class PeerAvatarTest {
    static class TLObject {}
    static class TLRPC {
        static class User extends TLObject {
            ChatPhoto photo = new ChatPhoto();
            long id, access_hash, fromMessageDialogId;
            int fromMessageId;
        }
        static class Chat extends TLObject {
            long id = 82, access_hash, fromMessageDialogId;
            int fromMessageId;
            ChatPhoto photo = new ChatPhoto();
        }
        static class TL_channel extends Chat {}
        static class UserFull { Photo profile_photo, personal_photo, fallback_photo; }
        static class VideoSize { String type; }
        static class ChatPhoto {
            boolean has_video, personal;
            long photo_id = 7401;
            int dc_id = 4;
            byte[] stripped_thumb = {1, 2, 3};
            FileLocation photo_small = new TL_fileLocationToBeDeprecated();
            FileLocation photo_big = new TL_fileLocationToBeDeprecated();
        }
        static class FileLocation {
            int local_id, dc_id; long volume_id, secret;
            byte[] file_reference, key, iv;
        }
        static class TL_fileLocationToBeDeprecated extends FileLocation {}
        static class PhotoSize { String type; byte[] bytes; int size, w, h; FileLocation location; }
        static class TL_photoStrippedSize extends PhotoSize {}
        static class TL_photoPathSize extends PhotoSize {}
        static class TL_photoSizeEmpty extends PhotoSize {}
        static class TL_photoCachedSize extends PhotoSize {}
        static class Photo { ArrayList<VideoSize> video_sizes = new ArrayList<>(); long id, access_hash; byte[] file_reference; }
        static class Document extends Photo { int dc_id; }
        static class StickerSet extends Photo {
            int thumb_dc_id, thumb_version; String short_name;
            ArrayList<PhotoSize> thumbs = new ArrayList<>();
        }
        static class InputStickerSet { long id, access_hash; String short_name; }
        static class TL_inputStickerSetID extends InputStickerSet {}
        static class TL_inputStickerSetShortName extends InputStickerSet {}
        static class InputPeer {
            long user_id, channel_id, chat_id, access_hash;
            InputPeer peer; int msg_id;
        }
        static class TL_inputPeerSelf extends InputPeer {}
        static class TL_inputPeerUser extends InputPeer {}
        static class TL_inputPeerUserFromMessage extends InputPeer {}
        static class TL_inputPeerChat extends InputPeer {}
        static class TL_inputPeerChannel extends InputPeer {}
        static class TL_inputPeerChannelFromMessage extends InputPeer {}
        static class Message { long from_id = -82; int id = 31; }
    }
    static class ChatObject {
        static boolean isChannel(TLRPC.Chat chat) { return chat instanceof TLRPC.TL_channel; }
    }
    static class DialogObject {
        static long getPeerDialogId(long id) { return id; }
        __DIALOGS__
    }
    static class UserConfig {
        static int selectedAccount = 0;
        static UserConfig getInstance(int account) {
            if (account != 2) throw new AssertionError("self from wrong account");
            return new UserConfig();
        }
        long getClientUserId() { return 108; }
    }
    static class FileLoader {
        static final int IMAGE_TYPE_LOTTIE = 1, IMAGE_TYPE_ANIMATION = 2;
        static TLRPC.VideoSize getClosestVideoSizeWithSize(ArrayList<TLRPC.VideoSize> sizes, int target) { return sizes.get(0); }
        __SIZES__
    }
    static class MessagesController {
        static final TLRPC.InputPeer source = new TLRPC.TL_inputPeerChat();
        static TLRPC.User known;
        static TLRPC.Chat channel;
        static TLRPC.UserFull full;
        TLRPC.User getUser(long id) { return known != null && known.id == id ? known : null; }
        TLRPC.Chat getChat(long id) { return channel != null && channel.id == id ? channel : null; }
        TLRPC.UserFull getUserFull(long id) { return full; }
        boolean isPremiumUser(TLRPC.User user) { return true; }
        static int lookups;
        static MessagesController getInstance(int account) {
            if (account != 2) throw new AssertionError("resolved sender on the wrong account");
            return new MessagesController();
        }
        TLRPC.InputPeer getInputPeer(long id) {
            lookups++;
            if (id != -93) throw new AssertionError("unexpected source dialog " + id);
            return source;
        }
        __EXTEND__
    }
    static class ImageLocation {
        int dc_id, photoPeerType, imageType, thumbVersion;
        byte[] file_reference, key, iv;
        long access_hash, currentSize, photoId, documentId;
        String thumbSize;
        TLRPC.TL_fileLocationToBeDeprecated location;
        TLRPC.Photo photo;
        TLRPC.PhotoSize photoSize;
        TLRPC.InputPeer photoPeer;
        TLRPC.InputStickerSet stickerSet;
        String getKey(Object parent, Object full, boolean url) { return location.volume_id + "_" + location.local_id; }
        static ImageLocation getForPhoto(TLRPC.VideoSize size, TLRPC.Photo photo) {
            ImageLocation result = new ImageLocation(); result.photoId = photo.id; return result;
        }
        __LOCATIONS__
    }
    static void stickerTab() {
        TLRPC.StickerSet set = new TLRPC.StickerSet();
        set.id = 81; set.access_hash = 123; set.thumb_dc_id = 4; set.thumb_version = 9;
        if (ImageLocation.getForStickerSet(set) != null) throw new AssertionError("missing tab thumbnail");
        // TL_stickerSet reads thumb_dc_id separately. PhotoSize synthesizes only these two ids.
        TLRPC.PhotoSize icon = new TLRPC.PhotoSize();
        icon.type = "a"; icon.w = icon.h = 100; icon.size = 321;
        icon.location = new TLRPC.TL_fileLocationToBeDeprecated();
        icon.location.volume_id = -81; icon.location.local_id = 2000 + 'a';
        set.thumbs.add(icon);
        ImageLocation tab = ImageLocation.getForStickerSet(set);
        if (tab == null || tab.dc_id != 4 || tab.thumbVersion != 9 || tab.location != icon.location ||
                tab.stickerSet.id != 81 || tab.stickerSet.access_hash != 123 || tab.imageType != FileLoader.IMAGE_TYPE_LOTTIE)
            throw new AssertionError("sticker tab cannot request or decode the advertised thumbnail");
        set.thumb_dc_id = 0; icon.location.dc_id = 2; icon.type = "v";
        tab = ImageLocation.getForStickerSet(set);
        if (tab.dc_id != 2 || tab.imageType != FileLoader.IMAGE_TYPE_ANIMATION)
            throw new AssertionError("legacy thumbnail location or video type lost");
        TLRPC.PhotoSize inline = new TLRPC.TL_photoStrippedSize();
        inline.w = inline.h = 50; inline.bytes = new byte[]{1, 2, 3, 4};
        set.thumbs.add(0, inline);
        if (ImageLocation.getForStickerSet(set).location != icon.location)
            throw new AssertionError("inline preview displaced the downloadable tab icon");
        set.thumbs.remove(icon);
        if (ImageLocation.getForStickerSet(set).photoSize != inline)
            throw new AssertionError("inline-only icon routed to FileLoader");
    }
    static class Drawable {}
    static class BitmapDrawable extends Drawable {
        BitmapDrawable getBitmap() { return null; }
        boolean isRecycled() { return false; }
    }
    static class AnimatedFileDrawable extends Drawable {
        boolean isWebmSticker;
        AnimatedFileDrawable makeCopy() { return new AnimatedFileDrawable(); }
        void recycle() {}
    }
    static class AndroidUtilities {
        static final Deque<Runnable> ui = new ArrayDeque<>();
        static void runOnUIThread(Runnable job) { ui.add(job); }
        static void drain() { while (!ui.isEmpty()) ui.remove().run(); }
    }
    static class ImageLoader {
        static final ImageLoader instance = new ImageLoader();
        static ImageLoader getInstance() { return instance; }
        void loadImageForImageReceiver(ImageReceiver r, Object ignored) { r.getNewGuid(); r.loads++; }
    }
    static class MessageObject { TLRPC.Document getDocument() { throw new AssertionError(); } }
    static class ImageReceiver {
        static final int TYPE_IMAGE=0, TYPE_THUMB=1, TYPE_MEDIA=3;
        int currentAccount=2, currentGuid, loads, autoRepeatCount, animatedFileDrawableRepeatMaxCount;
        String currentImageKey, currentMediaKey, uniqKeyPrefix;
        ImageLocation currentImageLocation;
        boolean canceledLoading, currentIsAvatar, avatarLoadFailed, currentKeyQuality, needsQualityThumb;
        long currentAvatarUserId;
        long avatarUserId(Object... args) { return 0L; }
        TLRPC.Document qulityThumbDocument;
        Object currentParentObject, preloadReceivers;
        Drawable currentImageDrawable, currentMediaDrawable, currentThumbDrawable, staticThumbDrawable;
        interface Delegate { void didSetImage(ImageReceiver r, boolean a, boolean b, boolean c); }
        Delegate delegate;
        int getTag(int slot) { return slot + 1; }
        String getImageKey() { return currentImageKey; }
        boolean setImageBitmapByKey(Drawable d,String k,int slot,boolean cached,int guid) { throw new AssertionError(); }
        boolean isAvatarRequest(Object... args) { return false; }
        void invalidate() {}
        Drawable placeholder;
        void setImage(ImageLocation media, String mf, ImageLocation main, String f, ImageLocation small,
                      String sf, Drawable preview, long size, String ext, Object parent, int cache, boolean avatar, long avatarUserId) {
            if (main == null || !avatar) throw new AssertionError("avatar load missing");
            placeholder = preview;
        }
        void avatar(TLObject object, Drawable avatarDrawable, BitmapDrawable strippedBitmap, ImageLocation videoLocation) {
            Object parentObject = object; boolean hasStripped = strippedBitmap != null, big = false;
            long avatarUserId = object instanceof TLRPC.User ? ((TLRPC.User) object).id : 0L;
            __AVATAR__
        }
        __RECEIVER__
        void bind(ImageLocation imageLocation) {
            String imageFilter="24_24", mediaFilter=null;
            ImageLocation mediaLocation=null, thumbLocation=null;
            Object parentObject=new Object(); Drawable thumb=null; boolean avatarIntent=false;
            long explicitAvatarUserId = 0L;
            __KEYS__
            currentImageKey=imageKey; currentMediaKey=mediaKey; currentImageLocation=imageLocation;
            loadImage();
        }
    }
    static class CacheImage {
        int currentAccount=2, type;
        ImageLocation imageLocation;
        String url="fixture.jpg", key;
        ArrayList<ImageReceiver> imageReceiverArray=new ArrayList<>();
        ArrayList<Integer> imageReceiverGuidsArray=new ArrayList<>(), types=new ArrayList<>();
        ArrayList<String> keys=new ArrayList<>(), filters=new ArrayList<>();
        Map<Object,Object> imageLoadingByUrl=new HashMap<>(), imageLoadingByUrlPframe=new HashMap<>(),
            imageLoadingByKeys=new HashMap<>(), imageLoadingByTag=new HashMap<>();
        Set<String> imageLoadingKeys=new HashSet<>();
        String cutFilter(String k) { return k; }
        void decrementUseCount(String k) {}
        __SUBSCRIPTIONS__
        void detachSlot(ImageReceiver imageReceiver, int slot) {
            __UNSUBSCRIBE__
        }
        __DELIVERY__
    }
    static void rebind() {
        ImageReceiver r = new ImageReceiver();
        ImageLocation photo = new ImageLocation();
        photo.location = new TLRPC.TL_fileLocationToBeDeprecated(); photo.location.volume_id = -55;
        r.bind(photo); r.bind(photo);
        if (r.loads != 1) throw new AssertionError("duplicate in-flight load");
        CacheImage file = new CacheImage(); file.imageLocation = photo;
        file.addImageReceiver(r, "-55_0@b", "b", 1, r.currentGuid);
        file.addImageReceiver(r, r.currentImageKey, "24_24", 0, r.currentGuid);
        if (!file.types.equals(Arrays.asList(1, 0))) throw new AssertionError("thumbnail swallowed main subscriber");
        file.addImageReceiver(r, r.currentImageKey, "24_24", 0, r.currentGuid);
        file.detachSlot(r, 1);
        if (!file.types.equals(List.of(0)) || !file.keys.equals(List.of(r.currentImageKey)) ||
                file.imageLoadingByTag.get(r.getTag(0)) != file || file.imageLoadingByTag.containsKey(r.getTag(1)))
            throw new AssertionError("removing the preview detached or duplicated the main subscriber");
        file.setImageAndClear(null, null); AndroidUtilities.drain();
        ImageLocation fresh = new ImageLocation(); fresh.location = photo.location;
        r.bind(fresh); r.bind(fresh);
        if (r.loads != 2 || r.currentImageLocation != fresh || r.currentIsAvatar)
            throw new AssertionError("missing photo without preview did not retry once with fresh metadata");
        CacheImage obsolete = new CacheImage(); obsolete.imageLocation = photo;
        obsolete.key = r.currentImageKey; obsolete.url = null;
        CacheImage replacement = new CacheImage();
        obsolete.imageLoadingByKeys.put(obsolete.key, replacement);
        obsolete.setImageAndClear(null, null);
        if (obsolete.imageLoadingByKeys.get(obsolete.key) != replacement)
            throw new AssertionError("late decode cleared a newer load for the same key");
        r.uniqKeyPrefix = "7_";
        r.bind(photo);
        ImageLocation other = new ImageLocation(); other.location = new TLRPC.TL_fileLocationToBeDeprecated();
        other.location.volume_id = -56;
        r.bind(other);
        if (r.loads != 4 || r.currentImageLocation != other || r.currentMediaKey != null)
            throw new AssertionError("absent media slot masked a different icon");
    }
    public static void main(String[] args) {
        TLRPC.Chat chat = new TLRPC.Chat();
        TLRPC.InputPeer group = ImageLocation.getForUserOrChat(2, chat, ImageLocation.TYPE_SMALL).photoPeer;
        if (!(group instanceof TLRPC.TL_inputPeerChat) || group.chat_id != 82)
            throw new AssertionError("basic group photo requires no hash");

        TLRPC.Chat sender = new TLRPC.TL_channel();
        ImageLocation preview = ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_STRIPPED);
        if (preview.photoPeer != null || preview.photoSize.bytes != sender.photo.stripped_thumb)
            throw new AssertionError("missing stripped preview");
        for (long dialog : new long[]{0, -sender.id, DialogObject.makeFolderDialogId(1),
                DialogObject.makeEncryptedDialogId(3)}) {
            sender.fromMessageDialogId = dialog;
            sender.fromMessageId = 31;
            if (ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_SMALL) != null)
                throw new AssertionError("invalid or self-referential source dialog " + dialog);
        }
        sender.fromMessageDialogId = -93;
        for (int message : new int[]{-1, 0}) {
            sender.fromMessageId = message;
            if (ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_SMALL) != null)
                throw new AssertionError("used local or missing message id " + message);
        }
        sender.fromMessageDialogId = 0;
        ArrayList<TLRPC.Message> messages = new ArrayList<>();
        messages.add(new TLRPC.Message());
        MessagesController.extendUserChatFromMessage(-93, sender, messages);
        if (sender.fromMessageDialogId != -93 || sender.fromMessageId != 31)
            throw new AssertionError("missing sender context in fixture");

        sender.access_hash = 987;
        TLRPC.InputPeer direct = ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_SMALL).photoPeer;
        if (!(direct instanceof TLRPC.TL_inputPeerChannel) || direct.channel_id != 82 || direct.access_hash != 987)
            throw new AssertionError("direct channel hash should take precedence");
        if (MessagesController.lookups != 0)
            throw new AssertionError("unexpected peer lookup for invalid context or direct channel");
        sender.access_hash = 0;
        for (int size : new int[]{ImageLocation.TYPE_SMALL, ImageLocation.TYPE_BIG}) {
            ImageLocation full = ImageLocation.getForUserOrChat(2, sender, size);
            if (full == null) throw new AssertionError("channel sender stuck on stripped preview, size=" + size);
            TLRPC.InputPeer peer = full.photoPeer;
            if (!(peer instanceof TLRPC.TL_inputPeerChannelFromMessage) || peer.channel_id != 82 ||
                    peer.peer != MessagesController.source || peer.msg_id != 31)
                throw new AssertionError("wrong message-scoped peer for channel photo");
            if (full.photoId != 7401 || full.dc_id != 4 || full.photoPeerType != size ||
                    full.location != (size == ImageLocation.TYPE_SMALL ? sender.photo.photo_small : sender.photo.photo_big))
                throw new AssertionError("channel photo identity or size changed");
        }
        sender.photo.stripped_thumb = null;
        if (ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_STRIPPED) != null ||
                ImageLocation.getForUserOrChat(2, sender, ImageLocation.TYPE_SMALL) == null)
            throw new AssertionError("missing preview suppressed a resolvable avatar");
        ImageReceiver cell = new ImageReceiver(); Drawable fallback = new Drawable();
        cell.avatar(sender, fallback, null, new ImageLocation());
        if (cell.placeholder != fallback) throw new AssertionError("video avatar has no fallback before first frame");
        cell.avatar(sender, fallback, new BitmapDrawable(), null);
        if (cell.placeholder != fallback) throw new AssertionError("failed stripped decode hid avatar fallback");
        TLRPC.User user = new TLRPC.User(); user.id = 108;
        user.photo.photo_small = new TLRPC.FileLocation(); user.photo.photo_small.dc_id = 0;
        ImageLocation self = ImageLocation.getForUser(2, user, ImageLocation.TYPE_SMALL);
        if (!(self.photoPeer instanceof TLRPC.TL_inputPeerSelf) || self.dc_id != 4)
            throw new AssertionError("self photo without hash or legacy location DC");
        user.id = 109; user.fromMessageDialogId = user.id; user.fromMessageId = 5;
        if (ImageLocation.getForUser(2, user, ImageLocation.TYPE_SMALL) != null)
            throw new AssertionError("recursive user context");
        user.fromMessageDialogId = -93;
        if (!(ImageLocation.getForUser(2, user, ImageLocation.TYPE_SMALL).photoPeer instanceof TLRPC.TL_inputPeerUserFromMessage))
            throw new AssertionError("lost valid user context");
        TLRPC.User known = MessagesController.known = new TLRPC.User(); known.id = user.id; known.access_hash = 404;
        if (ImageLocation.getForUser(2, user, ImageLocation.TYPE_SMALL).photoPeer.access_hash != 404)
            throw new AssertionError("ignored resolved user");
        TLRPC.Chat channel = MessagesController.channel = new TLRPC.TL_channel(); channel.access_hash = 405;
        if (ImageLocation.getForChat(2, sender, ImageLocation.TYPE_BIG).photoPeer.access_hash != 405)
            throw new AssertionError("ignored resolved channel");
        user.photo.has_video = true;
        TLRPC.Photo stale = (MessagesController.full = new TLRPC.UserFull()).profile_photo = new TLRPC.Photo();
        stale.id = 900; stale.video_sizes.add(new TLRPC.VideoSize());
        if (ImageLocation.getForUser(2, user, ImageLocation.TYPE_VIDEO_BIG) != null)
            throw new AssertionError("previous avatar shown for new photo");
        stale.id = user.photo.photo_id;
        if (ImageLocation.getForUser(2, user, ImageLocation.TYPE_VIDEO_BIG).photoId != stale.id)
            throw new AssertionError("video avatar lost");
        stickerTab();
        rebind();
        System.out.println("Peer avatars, sticker tabs and image rebinds passed");
    }
}
"""

constants = locations[locations.index("public static final int TYPE_BIG"):locations.index("public static ImageLocation getForUserOrChat(")]
methods = [method(locations, signature) for signature in (
    "public static ImageLocation getForUserOrChat(int currentAccount,",
    "public static ImageLocation getForUser(int currentAccount,",
    "public static ImageLocation getForChat(int currentAccount,",
    "public static ImageLocation getForStickerSet(",
    "private static ImageLocation getForPhoto(TLRPC.FileLocation",
)]
if "private static ImageLocation getStickerThumb(" in locations:
    methods.append(method(locations, "private static ImageLocation getStickerThumb("))
test = test.replace("__SIZES__", files[files.index("public static TLRPC.PhotoSize getClosestPhotoSizeWithSize("):
                                      files.index("public static TLRPC.VideoSize getClosestVideoSizeWithSize(")])
setter = method(receiver, "private void setImage(ImageLocation mediaLocation,")
avatar = method(receiver, "public void setForUserOrChat(TLObject object, Drawable avatarDrawable, Object parentObject, boolean animationEnabled,")
test = test.replace("__AVATAR__", avatar[avatar.index("ImageLocation location;"):avatar.rindex("}", 0, avatar.rindex("}"))])
test = test.replace("__KEYS__", setter[setter.index("String imageKey = imageLocation"):setter.index("ImageLocation strippedLoc;")])
test = test.replace("__RECEIVER__", "\n".join(method(receiver, signature) for signature in (
    "private static boolean isAvatarLocation(", "void onAvatarLoadFailed(",
    "public int getNewGuid(", "private void loadImage(",
)))
test = test.replace("__SUBSCRIPTIONS__", loader[loader.index("public void addImageReceiver("):
                                                loader.index("public void removeImageReceiver(")])
remove = method(loader, "public void removeImageReceiver(")
test = test.replace("__UNSUBSCRIBE__", remove[remove.index("{") + 1:remove.index("if (imageReceiverArray.isEmpty())")])
test = test.replace("__DELIVERY__", method(loader, "public void setImageAndClear("))
test = test.replace("__LOCATIONS__", constants + "\n".join(methods))
test = test.replace("__EXTEND__", method(controller, "public static void extendUserChatFromMessage("))
test = test.replace("__DIALOGS__", "\n".join(method(dialogs, "public static " + signature) for signature in (
    "boolean isChatDialog(", "boolean isUserDialog(", "boolean isFolderDialogId(",
    "boolean isEncryptedDialog(", "long makeFolderDialogId(", "long makeEncryptedDialogId(",
)))

with tempfile.TemporaryDirectory(prefix="rustgram-peer-avatar-") as directory:
    source = Path(directory) / "PeerAvatarTest.java"
    source.write_text(test)
    subprocess.run(["javac", "-encoding", "UTF-8", "-d", directory, str(source)], check=True)
    subprocess.run(["java", "-cp", directory, "PeerAvatarTest"], check=True)
