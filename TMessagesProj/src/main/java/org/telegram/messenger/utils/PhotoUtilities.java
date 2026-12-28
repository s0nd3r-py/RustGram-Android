package org.telegram.messenger.utils;

import android.os.Bundle;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLoader;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.MessagesStorage;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ChatActivity;
import org.telegram.ui.Components.BulletinFactory;
import org.telegram.ui.Components.ImageUpdater;
import org.telegram.ui.ProfileActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;

public class PhotoUtilities {

    public static void applyPhotoToUser(TLRPC.Photo photo, TLRPC.User user, boolean personal) {
        ArrayList<TLRPC.PhotoSize> sizes = photo.sizes;
        TLRPC.PhotoSize smallSize2 = FileLoader.getClosestPhotoSizeWithSize(sizes, 100);
        TLRPC.PhotoSize bigSize2 = FileLoader.getClosestPhotoSizeWithSize(sizes, 1000);

        user.flags |= 32;
        user.photo = new TLRPC.TL_userProfilePhoto();
        user.photo.personal = personal;
        user.photo.dc_id = photo.dc_id;
        user.photo.photo_id = photo.id;
        user.photo.has_video = photo.video_sizes != null && photo.video_sizes.size() > 0;
        if (smallSize2 != null) {
            user.photo.photo_small = smallSize2.location;
        }
        if (bigSize2 != null) {
            user.photo.photo_big = bigSize2.location;
        }
    }

    public static void setImageAsAvatar(MediaController.PhotoEntry entry, BaseFragment baseFragment, Runnable onDone) {
        ImageUpdater updater = newAvatarUpdater(baseFragment, onDone);
        try {
            updater.processEntry(entry);
        } catch (RuntimeException e) {
            FileLog.e(e);
            updater.cancel();
        }
    }

    private static ImageUpdater newAvatarUpdater(BaseFragment baseFragment, Runnable onDone) {
        int account = baseFragment.getCurrentAccount();
        long userId = UserConfig.getInstance(account).getClientUserId();
        ImageUpdater updater = new ImageUpdater(account, true, ImageUpdater.FOR_TYPE_USER, true);
        updater.parentFragment = baseFragment;

        // ImageUpdater delivers a local preview first and can finish synchronously for emoji markup.
        class AvatarUpload implements ImageUpdater.ImageUpdaterDelegate {
            private boolean submitted;
            private boolean finished;

            private void finish() {
                if (finished) return;
                finished = true;
                try {
                    updater.clear();
                } finally {
                    if (onDone != null) onDone.run();
                }
            }

            @Override
            public void didUploadFailed() {
                if (!submitted) finish();
            }

            @Override
            public void didUploadPhoto(TLRPC.InputFile photo, TLRPC.InputFile video, double videoStartTimestamp,
                                       String videoPath, TLRPC.PhotoSize bigSize, TLRPC.PhotoSize smallSize,
                                       boolean isVideo, TLRPC.VideoSize emojiMarkup) {
                if (finished || submitted || (photo == null && video == null && emojiMarkup == null)) return;
                if (userId == 0 || userId != UserConfig.getInstance(account).getClientUserId()) {
                    finish();
                    return;
                }
                submitted = true;
                TLRPC.TL_photos_uploadProfilePhoto req = new TLRPC.TL_photos_uploadProfilePhoto();
                if (photo != null) {
                    req.file = photo;
                    req.flags |= 1;
                }
                if (video != null) {
                    req.video = video;
                    req.flags |= 2;
                    req.video_start_ts = videoStartTimestamp;
                    req.flags |= 4;
                }
                if (emojiMarkup != null) {
                    req.video_emoji_markup = emojiMarkup;
                    req.flags |= 16;
                }
                try {
                    ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
                        if (finished) return;
                        try {
                            if (error == null && response instanceof TLRPC.TL_photos_photo
                                    && userId == UserConfig.getInstance(account).getClientUserId()) {
                                applyUploadedAvatar(account, userId, (TLRPC.TL_photos_photo) response,
                                        smallSize, bigSize, videoPath, baseFragment.getParentLayout());
                            }
                        } finally {
                            finish();
                        }
                    }));
                } catch (RuntimeException e) {
                    FileLog.e(e);
                    finish();
                }
            }
        }
        updater.setDelegate(new AvatarUpload());
        return updater;
    }

    private static void applyUploadedAvatar(int account, long userId, TLRPC.TL_photos_photo response,
                                            TLRPC.PhotoSize small, TLRPC.PhotoSize big, String videoPath, INavigationLayout layout) {
        if (!(response.photo instanceof TLRPC.TL_photo)) return;
        MessagesController controller = MessagesController.getInstance(account);
        controller.putUsers(response.users, false);
        TLRPC.User user = controller.getUser(userId);
        if (user == null) return;
        applyPhotoToUser(response.photo, user, false);
        FileLoader files = FileLoader.getInstance(account);
        TLRPC.PhotoSize remoteSmall = FileLoader.getClosestPhotoSizeWithSize(response.photo.sizes, 100);
        TLRPC.PhotoSize remoteBig = FileLoader.getClosestPhotoSizeWithSize(response.photo.sizes, 1000);
        if (remoteSmall != null && remoteSmall.location != null && small != null && small.location != null) {
            files.getPathToAttach(small.location, true).renameTo(files.getPathToAttach(remoteSmall, true));
            String oldKey = small.location.volume_id + "_" + small.location.local_id + "@50_50";
            String newKey = remoteSmall.location.volume_id + "_" + remoteSmall.location.local_id + "@50_50";
            ImageLoader.getInstance().replaceImageInCache(oldKey, newKey, ImageLocation.getForUser(account, user, ImageLocation.TYPE_SMALL), false);
        }
        if (remoteBig != null && remoteBig.location != null && big != null && big.location != null) {
            files.getPathToAttach(big.location, true).renameTo(files.getPathToAttach(remoteBig, true));
        }
        if (videoPath != null) {
            TLRPC.VideoSize remoteVideo = FileLoader.getClosestVideoSizeWithSize(response.photo.video_sizes, 1000);
            if (remoteVideo != null && remoteVideo.location != null) {
                new File(videoPath).renameTo(files.getPathToAttach(remoteVideo, "mp4", true));
            }
        }
        controller.getDialogPhotos(user.id).addPhotoAtStart(response.photo);
        MessagesStorage storage = MessagesStorage.getInstance(account);
        storage.putUsersAndChats(Collections.singletonList(user), null, false, true);
        TLRPC.UserFull userFull = controller.getUserFull(userId);
        if (userFull != null) {
            userFull.flags |= 4; // TL_userFull.profile_photo
            userFull.profile_photo = response.photo;
            storage.updateUserInfo(userFull, false);
        }
        UserConfig.getInstance(account).setCurrentUser(user);
        UserConfig.getInstance(account).saveConfig(true);
        NotificationCenter center = NotificationCenter.getInstance(account);
        center.postNotificationName(NotificationCenter.mainUserInfoChanged);
        center.postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_AVATAR);
        BaseFragment fragment = layout == null ? null : layout.getLastFragment();
        if (fragment == null || fragment.isFinished || fragment.getCurrentAccount() != account) return;
        CharSequence title = AndroidUtilities.replaceTags(LocaleController.getString(R.string.ApplyAvatarHintTitle));
        CharSequence subtitle = AndroidUtilities.replaceSingleTag(LocaleController.getString(R.string.ApplyAvatarHint), () -> {
            if (fragment.isFinished || userId != UserConfig.getInstance(account).getClientUserId()) return;
            Bundle args = new Bundle();
            args.putLong("user_id", userId);
            fragment.presentFragment(new ProfileActivity(args));
        });
        BulletinFactory.of(fragment).createUsersBulletin(Collections.singletonList(user), title, subtitle, null).show();
    }

    public static void replacePhotoImagesInCache(int currentAccount, TLRPC.Photo photo, TLRPC.Photo photoToReplace) {
        TLRPC.PhotoSize smallSize = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, 100);
        TLRPC.PhotoSize bigSize = FileLoader.getClosestPhotoSizeWithSize(photo.sizes, 1000);

        TLRPC.PhotoSize smallSize2 = FileLoader.getClosestPhotoSizeWithSize(photoToReplace.sizes, 100);
        TLRPC.PhotoSize bigSize2 = FileLoader.getClosestPhotoSizeWithSize(photoToReplace.sizes, 1000);
        if (smallSize2 != null && smallSize != null) {
            File destFile = FileLoader.getInstance(currentAccount).getPathToAttach(smallSize2, true);
            File src = FileLoader.getInstance(currentAccount).getPathToAttach(smallSize, true);
            src.renameTo(destFile);
            String oldKey = smallSize.location.volume_id + "_" + smallSize.location.local_id + "@50_50";
            String newKey = smallSize2.location.volume_id + "_" + smallSize2.location.local_id + "@50_50";
            ImageLoader.getInstance().replaceImageInCache(oldKey, newKey, ImageLocation.getForPhoto(smallSize, photo), false);
        }

        if (bigSize2 != null && bigSize != null) {
            File destFile = FileLoader.getInstance(currentAccount).getPathToAttach(bigSize2, true);
            File src = FileLoader.getInstance(currentAccount).getPathToAttach(bigSize, true);
            src.renameTo(destFile);
            String oldKey = bigSize.location.volume_id + "_" + bigSize.location.local_id + "@150_150";
            String newKey = bigSize2.location.volume_id + "_" + bigSize2.location.local_id + "@150_150";
            ImageLoader.getInstance().replaceImageInCache(oldKey, newKey, ImageLocation.getForPhoto(bigSize, photo), false);
        }
    }

    public static void applyPhotoToUser(TLRPC.PhotoSize smallSize, TLRPC.PhotoSize bigSize, boolean hasVideo, TLRPC.User user, boolean personal) {
        user.flags |= 32;
        user.photo = new TLRPC.TL_userProfilePhoto();
        user.photo.personal = personal;
        user.photo.photo_id = 0;
        user.photo.has_video = hasVideo;
        if (smallSize != null) {
            user.photo.photo_small = smallSize.location;
        }
        if (bigSize != null) {
            user.photo.photo_big = bigSize.location;
        }
    }

    public static void showAvatartConstructorForUpdateUserPhoto(ChatActivity chatActivity, TLRPC.VideoSize emojiMarkup) {
        newAvatarUpdater(chatActivity, null).showAvatarConstructor(emojiMarkup);
    }
}
