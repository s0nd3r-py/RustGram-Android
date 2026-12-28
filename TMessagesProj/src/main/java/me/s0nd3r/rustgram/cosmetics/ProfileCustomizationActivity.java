package me.s0nd3r.rustgram.cosmetics;

import static org.telegram.messenger.LocaleController.getString;

import android.view.View;

import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.PeerColorActivity;
import org.telegram.ui.UserInfoActivity;

import java.util.ArrayList;
import java.util.Set;

import kotlin.Unit;
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper;
import uz.unnarsx.cherrygram.preferences.BannerAndActivityPreferencesEntry;

/** One settings list. The banner editor owns media selection, crop and presence controls. */
public final class ProfileCustomizationActivity extends BannerAndActivityPreferencesEntry
        implements NotificationCenter.NotificationCenterDelegate {
    private static final int EDIT = 101;
    private static final int COLORS = 102;
    private static final int AVATAR = 103;
    private static final int NAME = 104;
    private static final int PARTICLES = 105;
    private static final int SYNC = 106;
    private static final int SUPPORT = 107;
    private long uid;
    private boolean rowsPending;
    private final Runnable refreshVisibleRows = new Runnable() {
        @Override public void run() {
            rowsPending = false;
            if (isFinished || isPaused() || listView == null || uid != getUserConfig().getClientUserId()) return;
            if (listView.isComputingLayout()) {
                refreshRows();
                return;
            }
            updateRows(false);
        }
    };

    @Override
    protected CharSequence getTitle() {
        return getString(R.string.RG_CosmeticsProfile);
    }

    @Override
    public boolean onFragmentCreate() {
        if (!super.onFragmentCreate()) return false;
        uid = getUserConfig().getClientUserId();
        RustCosmeticsManager.prepareAccount(currentAccount);
        me.s0nd3r.rustgram.presence.RustPresenceSync.restoreOwnCosmeticsAsync(currentAccount);
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.rustGramCosmeticsUpdated);
        getNotificationCenter().addObserver(this, NotificationCenter.mainUserInfoChanged);
        if (RustCosmeticsManager.isEnabled()) RustCosmeticsManager.fetchCatalogAsync(catalog -> Unit.INSTANCE);
        return true;
    }

    @Override
    public void onPause() {
        if (listView != null) listView.removeCallbacks(refreshVisibleRows);
        rowsPending = false;
        super.onPause();
    }

    @Override
    public void onFragmentDestroy() {
        if (listView != null) listView.removeCallbacks(refreshVisibleRows);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.rustGramCosmeticsUpdated);
        getNotificationCenter().removeObserver(this, NotificationCenter.mainUserInfoChanged);
        super.onFragmentDestroy();
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.mainUserInfoChanged) reloadProfilePreview();
        if (id == NotificationCenter.mainUserInfoChanged || (id == NotificationCenter.rustGramCosmeticsUpdated
                && args.length > 0 && args[0] instanceof Set && ((Set<?>) args[0]).contains(uid))) {
            refreshRows();
        }
    }

    private Unit refreshRows() {
        // Saving a preset can also synchronously post rustGramCosmeticsUpdated.
        // The parent refreshes once on resume, so no hidden list needs work here.
        if (!rowsPending && !isFinished && !isPaused() && listView != null && uid == getUserConfig().getClientUserId()) {
            rowsPending = true;
            listView.postOnAnimation(refreshVisibleRows);
        }
        return Unit.INSTANCE;
    }

    @Override
    protected void fillProfileRows(ArrayList<UItem> items) {
        UserCosmetics style = RustCosmeticsManager.getSelfCosmetics(currentAccount);
        int shape = RustAvatarShapeHelper.shapeIdFromKey(style.getAvatarShape());
        items.add(UItem.asButton(EDIT, R.drawable.msg_openprofile, getString(R.string.RG_CosmeticsEdit)).slug("editProfile"));
        items.add(UItem.asButton(COLORS, R.drawable.msg_colors, getString(R.string.RG_CosmeticsColors)).slug("profileColors"));
        items.add(UItem.asShadow(null));
        items.add(UItem.asHeader(getString(R.string.RG_CosmeticsStyle)));
        items.add(UItem.asButton(AVATAR, getString(R.string.RG_AvatarShape), RustAvatarShapeHelper.getShapeTitle(shape))
                .slug("myAvatarShape"));
        items.add(UItem.asButton(NAME, getString(R.string.RG_CosmeticsName), RustCosmeticsSheets.fontLabel(style.getFont()))
                .slug("displayName"));
        items.add(UItem.asButton(PARTICLES, getString(R.string.RG_CosmeticsParticles),
                RustCosmeticsSheets.effectLabel(style.getBannerEffect())).slug("bannerParticles"));
        if (RustCosmeticsManager.isEnabled()) {
            items.add(UItem.asButton(SYNC, getString(R.string.RG_CosmeticsPublish), RustCosmeticsManager.hasDraft(currentAccount)
                    ? getString(R.string.RG_CosmeticsDraft) : "").slug("publishStyle"));
            items.add(UItem.asButton(SUPPORT, getString(R.string.RG_CosmeticsSupport), RustCosmeticsManager.isSelfPro(currentAccount)
                    ? getString(R.string.RG_CosmeticsActive) : "").slug("verifySupport"));
            items.add(UItem.asShadow(getString(R.string.RG_CosmeticsVisibility)));
        } else {
            items.add(UItem.asShadow(getString(R.string.RG_CosmeticsLocal)));
        }
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        if (uid <= 0 || uid != getUserConfig().getClientUserId()) return;
        switch (item.id) {
            case EDIT: presentFragment(new UserInfoActivity()); break;
            case COLORS: presentFragment(new PeerColorActivity(0).startOnProfile()); break;
            case AVATAR: RustCosmeticsSheets.showAvatarShapePicker(this, this::refreshRows); break;
            case NAME: RustCosmeticsSheets.showNicknameStylePicker(this, this::refreshRows); break;
            case PARTICLES: RustCosmeticsSheets.showEffectPicker(this, this::refreshRows); break;
            case SYNC: RustCosmeticsSheets.showSync(this, this::refreshRows); break;
            case SUPPORT: RustCosmeticsSheets.showSupportSheet(this, this::refreshRows); break;
            default: super.onClick(item, view, position, x, y);
        }
    }
}
