package me.s0nd3r.rustgram.core;

import androidx.annotation.Nullable;
import androidx.annotation.RawRes;

import org.telegram.messenger.MediaDataController;
import org.telegram.messenger.MessageObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.Components.RLottieImageView;

/**
 * Resolves empty-state and placeholder stickers from https://t.me/addstickers/Clawdee
 * with safe fallback to bundled raw animations until the pack is cached locally.
 */
public final class ClawdeeStickerHelper {

    public static final String PACK_NAME = "Clawdee";

    private ClawdeeStickerHelper() {}

    @Nullable
    public static TLRPC.TL_messages_stickerSet getPack(int account) {
        MediaDataController mdc = MediaDataController.getInstance(account);
        TLRPC.TL_messages_stickerSet set = mdc.getStickerSetByName(PACK_NAME);
        if (set == null) {
            set = mdc.getStickerSetByEmojiOrName(PACK_NAME);
        }
        return set;
    }

    public static void preload(int account) {
        MediaDataController.getInstance(account).loadStickersByEmojiOrName(PACK_NAME, false, true);
    }

    @Nullable
    public static TLRPC.Document getDocument(int account, int slotIndex) {
        TLRPC.TL_messages_stickerSet set = getPack(account);
        if (set == null || set.documents == null || set.documents.isEmpty()) {
            MediaDataController.getInstance(account).loadStickersByEmojiOrName(PACK_NAME, false, set == null);
            return null;
        }
        int idx = Math.floorMod(slotIndex, set.documents.size());
        return set.documents.get(idx);
    }

    public static String documentExt(TLRPC.Document document) {
        if (document == null) return "tgs";
        if (MessageObject.isVideoSticker(document)) return "webm";
        if (MessageObject.isAnimatedStickerDocument(document, true)) return "tgs";
        return "webp";
    }

    public static void apply(RLottieImageView view, int account, int slotIndex, int sizeDp, @RawRes int fallbackRawRes) {
        if (view == null) return;
        TLRPC.Document doc = getDocument(account, slotIndex);
        if (doc != null) {
            view.setAutoRepeat(true);
            view.setAnimation(doc, sizeDp, sizeDp);
            view.playAnimation();
        } else {
            view.setAutoRepeat(true);
            view.setAnimation(fallbackRawRes, sizeDp, sizeDp);
            view.playAnimation();
        }
    }

    public static void apply(org.telegram.ui.Components.BackupImageView view, int account, int slotIndex, int sizeDp, @RawRes int fallbackRawRes) {
        if (view == null) return;
        TLRPC.Document doc = getDocument(account, slotIndex);
        if (doc != null) {
            org.telegram.messenger.SvgHelper.SvgDrawable svgThumb = org.telegram.messenger.DocumentObject.getSvgThumb(
                    doc.thumbs, org.telegram.ui.ActionBar.Theme.key_emptyListPlaceholder, 0.2f);
            if (svgThumb != null) svgThumb.overrideWidthAndHeight(512, 512);
            String filter = sizeDp + "_" + sizeDp;
            view.setImage(org.telegram.messenger.ImageLocation.getForDocument(doc), filter, documentExt(doc), svgThumb, getPack(account));
            view.getImageReceiver().setAutoRepeat(1);
        } else {
            view.setImageDrawable(new org.telegram.ui.Components.RLottieDrawable(fallbackRawRes,
                    org.telegram.messenger.AndroidUtilities.dp(sizeDp),
                    org.telegram.messenger.AndroidUtilities.dp(sizeDp)));
        }
    }
}
