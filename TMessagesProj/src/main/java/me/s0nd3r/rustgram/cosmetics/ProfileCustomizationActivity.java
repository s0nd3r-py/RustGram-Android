package me.s0nd3r.rustgram.cosmetics;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Path;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.R;
import org.telegram.messenger.UserObject;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.HeaderCell;
import org.telegram.ui.Cells.ShadowSectionCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Cells.TextSettingsCell;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.RecyclerListView;
import org.telegram.ui.PeerColorActivity;
import org.telegram.ui.UserInfoActivity;

import java.util.ArrayList;

import kotlin.Unit;
import me.s0nd3r.rustgram.core.RustAvatarShapeHelper;
import me.s0nd3r.rustgram.presence.RustBannerHeaderRenderer;
import me.s0nd3r.rustgram.presence.RustPresenceManager;
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig;
import uz.unnarsx.cherrygram.helpers.ui.PopupHelper;
import uz.unnarsx.cherrygram.preferences.BannerAndActivityPreferencesEntry;

/**
 * Single unified native Telegram-styled Profile Customization screen combining:
 *  - Live profile banner + falling particles + shaped avatar + styled display name preview
 *  - Avatar shape & nickname font/color pickers (RustCosmeticsManager)
 *  - Banner falling particles selector
 *  - Banner mode / Discord-style activity / Clawd pet sync controls
 *  - Standard Telegram profile customization (UserInfoActivity & PeerColorActivity)
 *  - RustGram Pro status & support sheet
 */
public class ProfileCustomizationActivity extends BaseFragment implements NotificationCenter.NotificationCenterDelegate {

    private static final int TYPE_PREVIEW = 0;
    private static final int TYPE_HEADER = 1;
    private static final int TYPE_SETTING = 2;
    private static final int TYPE_CHECK = 3;
    private static final int TYPE_SHADOW = 4;

    private static final int ROW_PREVIEW = 1;
    private static final int ROW_STYLE_HEADER = 2;
    private static final int ROW_AVATAR_SHAPE = 3;
    private static final int ROW_NICK_STYLE = 4;
    private static final int ROW_PARTICLES = 5;
    private static final int ROW_SHADOW_1 = 6;
    private static final int ROW_BANNER_HEADER = 7;
    private static final int ROW_BANNER_EDITOR = 8;
    private static final int ROW_SHOW_OTHERS = 9;
    private static final int ROW_SHARE_PRESENCE = 10;
    private static final int ROW_PET_SYNC = 11;
    private static final int ROW_SHADOW_2 = 12;
    private static final int ROW_TG_HEADER = 13;
    private static final int ROW_TG_EDIT_INFO = 14;
    private static final int ROW_TG_PEER_COLOR = 15;
    private static final int ROW_SHADOW_3 = 16;
    private static final int ROW_PRO_HEADER = 17;
    private static final int ROW_PRO_STATUS = 18;
    private static final int ROW_SHADOW_4 = 19;

    private final int[] rows = {
            ROW_PREVIEW,
            ROW_STYLE_HEADER,
            ROW_AVATAR_SHAPE,
            ROW_NICK_STYLE,
            ROW_PARTICLES,
            ROW_SHADOW_1,
            ROW_BANNER_HEADER,
            ROW_BANNER_EDITOR,
            ROW_SHOW_OTHERS,
            ROW_SHARE_PRESENCE,
            ROW_PET_SYNC,
            ROW_SHADOW_2,
            ROW_TG_HEADER,
            ROW_TG_EDIT_INFO,
            ROW_TG_PEER_COLOR,
            ROW_SHADOW_3,
            ROW_PRO_HEADER,
            ROW_PRO_STATUS,
            ROW_SHADOW_4
    };

    private RecyclerListView listView;
    private ListAdapter adapter;
    private PreviewHeaderView previewView;

    @Override
    public boolean onFragmentCreate() {
        getNotificationCenter().addObserver(this, NotificationCenter.updateInterfaces);
        RustCosmeticsManager.fetchCatalogAsync(false, cat -> {
            if (adapter != null) adapter.notifyDataSetChanged();
            return Unit.INSTANCE;
        });
        return super.onFragmentCreate();
    }

    @Override
    public void onFragmentDestroy() {
        super.onFragmentDestroy();
        getNotificationCenter().removeObserver(this, NotificationCenter.updateInterfaces);
        if (previewView != null) {
            previewView.release();
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.updateInterfaces) {
            if (previewView != null) previewView.refresh();
            if (adapter != null) adapter.notifyDataSetChanged();
        }
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(true);
        actionBar.setTitle("Кастомизация профиля");
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) finishFragment();
            }
        });

        FrameLayout frameLayout = new FrameLayout(context);
        frameLayout.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundGray));

        listView = new RecyclerListView(context);
        listView.setLayoutManager(new LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false));
        listView.setVerticalScrollBarEnabled(false);
        listView.setAdapter(adapter = new ListAdapter(context));
        listView.setOnItemClickListener((view, position) -> handleRowClick(rows[position], view));
        frameLayout.addView(listView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        fragmentView = frameLayout;
        return fragmentView;
    }

    private void handleRowClick(int rowId, View view) {
        if (rowId == ROW_AVATAR_SHAPE) {
            RustCosmeticsSheets.showAvatarShapePicker(this, () -> {
                if (previewView != null) previewView.refresh();
                if (adapter != null) adapter.notifyDataSetChanged();
                return Unit.INSTANCE;
            });
        } else if (rowId == ROW_NICK_STYLE) {
            RustCosmeticsSheets.showNicknameStylePicker(this, () -> {
                if (previewView != null) previewView.refresh();
                if (adapter != null) adapter.notifyDataSetChanged();
                return Unit.INSTANCE;
            });
        } else if (rowId == ROW_PARTICLES) {
            showParticlesPicker();
        } else if (rowId == ROW_BANNER_EDITOR) {
            presentFragment(new BannerAndActivityPreferencesEntry());
        } else if (rowId == ROW_SHOW_OTHERS) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled();
            CherrygramAppearanceConfig.INSTANCE.setShowOtherBannersEnabled(next);
            if (view instanceof TextCheckCell) ((TextCheckCell) view).setChecked(next);
        } else if (rowId == ROW_SHARE_PRESENCE) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled();
            CherrygramAppearanceConfig.INSTANCE.setSharePresenceEnabled(next);
            if (view instanceof TextCheckCell) ((TextCheckCell) view).setChecked(next);
            RustPresenceManager.detectAndSyncNow(currentAccount);
        } else if (rowId == ROW_PET_SYNC) {
            boolean next = !CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync();
            CherrygramAppearanceConfig.INSTANCE.setPetRealtimeSync(next);
            if (view instanceof TextCheckCell) ((TextCheckCell) view).setChecked(next);
        } else if (rowId == ROW_TG_EDIT_INFO) {
            presentFragment(new UserInfoActivity());
        } else if (rowId == ROW_TG_PEER_COLOR) {
            presentFragment(new PeerColorActivity(0).startOnProfile());
        } else if (rowId == ROW_PRO_STATUS) {
            RustCosmeticsSheets.showSupportSheet(this);
        }
    }

    private void showParticlesPicker() {
        CosmeticsCatalog catalog = RustCosmeticsManager.INSTANCE.getCurrentCatalog();
        UserCosmetics self = RustCosmeticsManager.getSelfCosmetics(currentAccount);
        boolean isPro = RustCosmeticsManager.isSelfPro();
        ArrayList<String> titles = new ArrayList<>();
        int selected = 0;
        for (int i = 0; i < catalog.getEffects().size(); i++) {
            EffectAsset e = catalog.getEffects().get(i);
            titles.add(e.isPro() && !isPro ? e.getName() + " • PRO" : e.getName());
            if (e.getId().equals(self.getBannerEffect())) {
                selected = i;
            }
        }
        PopupHelper.show(titles, "Частицы на баннере", selected, getContext(), idx -> {
            EffectAsset chosen = catalog.getEffects().get(idx);
            if (chosen.isPro() && !isPro) {
                RustCosmeticsSheets.showSupportSheet(this);
                return;
            }
            RustCosmeticsManager.saveMyCosmeticsAsync(
                    currentAccount,
                    self.getFont(),
                    self.getColor(),
                    self.getColor2(),
                    self.getAvatarShape(),
                    chosen.getId(),
                    result -> {
                        if (result instanceof SaveCosmeticsResult.Locked) {
                            RustCosmeticsSheets.showSupportSheet(this);
                        } else if (result instanceof SaveCosmeticsResult.Error) {
                            RustCosmeticsManager.applyLocalSelfCache(new UserCosmetics(
                                    self.getUid(),
                                    self.getFont(),
                                    self.getColor(),
                                    self.getColor2(),
                                    self.getAvatarShape(),
                                    chosen.getId(),
                                    self.getUpdatedAt()
                            ));
                        }
                        if (previewView != null) previewView.refresh();
                        if (adapter != null) adapter.notifyDataSetChanged();
                        return Unit.INSTANCE;
                    }
            );
        });
    }

    private String getEffectTitle(String effectId) {
        for (EffectAsset e : RustCosmeticsManager.INSTANCE.getCurrentCatalog().getEffects()) {
            if (e.getId().equals(effectId)) return e.getName();
        }
        return "None";
    }

    private String getFontTitle(String fontId) {
        for (FontAsset f : RustCosmeticsManager.INSTANCE.getCurrentCatalog().getFonts()) {
            if (f.getId().equals(fontId)) return f.getName();
        }
        return "Default";
    }

    private class ListAdapter extends RecyclerListView.SelectionAdapter {
        private final Context context;

        ListAdapter(Context context) {
            this.context = context;
        }

        @Override
        public int getItemCount() {
            return rows.length;
        }

        @Override
        public int getItemViewType(int position) {
            switch (rows[position]) {
                case ROW_PREVIEW: return TYPE_PREVIEW;
                case ROW_STYLE_HEADER:
                case ROW_BANNER_HEADER:
                case ROW_TG_HEADER:
                case ROW_PRO_HEADER:
                    return TYPE_HEADER;
                case ROW_SHOW_OTHERS:
                case ROW_SHARE_PRESENCE:
                case ROW_PET_SYNC:
                    return TYPE_CHECK;
                case ROW_SHADOW_1:
                case ROW_SHADOW_2:
                case ROW_SHADOW_3:
                case ROW_SHADOW_4:
                    return TYPE_SHADOW;
                default:
                    return TYPE_SETTING;
            }
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            int t = holder.getItemViewType();
            return t == TYPE_SETTING || t == TYPE_CHECK;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view;
            if (viewType == TYPE_PREVIEW) {
                previewView = new PreviewHeaderView(context);
                view = previewView;
            } else if (viewType == TYPE_HEADER) {
                view = new HeaderCell(context);
                view.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            } else if (viewType == TYPE_CHECK) {
                view = new TextCheckCell(context);
                view.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            } else if (viewType == TYPE_SHADOW) {
                view = new ShadowSectionCell(context);
            } else {
                view = new TextSettingsCell(context);
                view.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            }
            view.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    viewType == TYPE_PREVIEW ? dp(176) : RecyclerView.LayoutParams.WRAP_CONTENT
            ));
            return new RecyclerListView.Holder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int row = rows[position];
            UserCosmetics self = RustCosmeticsManager.getSelfCosmetics(currentAccount);
            switch (row) {
                case ROW_PREVIEW:
                    ((PreviewHeaderView) holder.itemView).refresh();
                    break;
                case ROW_STYLE_HEADER:
                    ((HeaderCell) holder.itemView).setText("Внешний вид профиля");
                    break;
                case ROW_AVATAR_SHAPE:
                    ((TextSettingsCell) holder.itemView).setTextAndValue(
                            "Форма аватарки",
                            RustAvatarShapeHelper.getShapeTitle(RustAvatarShapeHelper.shapeIdFromKey(self.getAvatarShape())),
                            true
                    );
                    break;
                case ROW_NICK_STYLE:
                    ((TextSettingsCell) holder.itemView).setTextAndValue(
                            "Шрифт и цвет ника",
                            getFontTitle(self.getFont()),
                            true
                    );
                    break;
                case ROW_PARTICLES:
                    ((TextSettingsCell) holder.itemView).setTextAndValue(
                            "Частицы на баннере",
                            getEffectTitle(self.getBannerEffect()),
                            false
                    );
                    break;
                case ROW_BANNER_HEADER:
                    ((HeaderCell) holder.itemView).setText("Баннер и активность");
                    break;
                case ROW_BANNER_EDITOR:
                    ((TextSettingsCell) holder.itemView).setTextAndValue(
                            getString(R.string.RG_BannerAndActivity),
                            "Медиа, игры, музыка",
                            true
                    );
                    break;
                case ROW_SHOW_OTHERS:
                    ((TextCheckCell) holder.itemView).setTextAndCheck(
                            getString(R.string.RG_Banner_ShowOthers),
                            CherrygramAppearanceConfig.INSTANCE.getShowOtherBannersEnabled(),
                            true
                    );
                    break;
                case ROW_SHARE_PRESENCE:
                    ((TextCheckCell) holder.itemView).setTextAndCheck(
                            getString(R.string.RG_Presence_Share),
                            CherrygramAppearanceConfig.INSTANCE.getSharePresenceEnabled(),
                            true
                    );
                    break;
                case ROW_PET_SYNC:
                    ((TextCheckCell) holder.itemView).setTextAndCheck(
                            getString(R.string.RG_ClawdPet_RealtimeSync),
                            CherrygramAppearanceConfig.INSTANCE.getPetRealtimeSync(),
                            false
                    );
                    break;
                case ROW_TG_HEADER:
                    ((HeaderCell) holder.itemView).setText("Стандартный профиль Telegram");
                    break;
                case ROW_TG_EDIT_INFO:
                    ((TextSettingsCell) holder.itemView).setText("Имя, биография и дата рождения", true);
                    break;
                case ROW_TG_PEER_COLOR:
                    ((TextSettingsCell) holder.itemView).setText("Цвет профиля и ответов", false);
                    break;
                case ROW_PRO_HEADER:
                    ((HeaderCell) holder.itemView).setText("RustGram Pro");
                    break;
                case ROW_PRO_STATUS:
                    ((TextSettingsCell) holder.itemView).setTextAndValue(
                            "Статус доступа",
                            RustCosmeticsManager.isSelfPro() ? "Pro активен" : "Бесплатный (поддержать)",
                            false
                    );
                    break;
            }
        }
    }

    private class PreviewHeaderView extends FrameLayout {
        private final RustBannerHeaderRenderer bannerRenderer = new RustBannerHeaderRenderer();
        private final RustBannerParticlesView particlesView;
        private final FrameLayout avatarHost;
        private final BackupImageView avatarView;
        private final AvatarDrawable avatarDrawable = new AvatarDrawable();
        private final TextView nameView;
        private final Path clipPath = new Path();

        PreviewHeaderView(Context context) {
            super(context);
            setWillNotDraw(false);
            particlesView = new RustBannerParticlesView(context);
            addView(particlesView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

            avatarHost = new FrameLayout(context) {
                @Override
                protected void dispatchDraw(Canvas canvas) {
                    UserCosmetics self = RustCosmeticsManager.getSelfCosmetics(currentAccount);
                    int shapeId = RustAvatarShapeHelper.shapeIdFromKey(self.getAvatarShape());
                    clipPath.set(RustAvatarShapeHelper.obtainOriginPath(shapeId, getWidth(), getHeight()));
                    int save = canvas.save();
                    canvas.clipPath(clipPath);
                    super.dispatchDraw(canvas);
                    canvas.restoreToCount(save);
                }
            };
            avatarView = new BackupImageView(context);
            avatarView.setRoundRadius(0);
            avatarHost.addView(avatarView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
            addView(avatarHost, LayoutHelper.createFrame(76, 76, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, 26, 0, 0));

            nameView = new TextView(context);
            nameView.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
            nameView.setGravity(Gravity.CENTER);
            nameView.setSingleLine(true);
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            addView(nameView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 16, 114, 16, 0));

            refresh();
        }

        void refresh() {
            TLRPC.User me = getUserConfig().getCurrentUser();
            UserCosmetics self = RustCosmeticsManager.getSelfCosmetics(currentAccount);
            bannerRenderer.bindSelf(currentAccount, this, false, this::invalidate);
            particlesView.setEffect(self.getBannerEffect());
            if (me != null) {
                avatarDrawable.setInfo(currentAccount, me);
                avatarView.setForUserOrChat(me, avatarDrawable, true);
                nameView.setText(UserObject.getUserName(me));
            }
            RustNameStyleHelper.applyToTextView(
                    nameView,
                    self.getFont(),
                    self.getColor(),
                    self.getColor2(),
                    Theme.getColor(Theme.key_windowBackgroundWhiteBlackText),
                    AndroidUtilities.bold()
            );
            avatarHost.invalidate();
            invalidate();
        }

        void release() {
            particlesView.setPaused(true);
            bannerRenderer.release();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawColor(Theme.getColor(Theme.key_windowBackgroundWhite));
            bannerRenderer.draw(
                    canvas,
                    getWidth(),
                    getHeight(),
                    Theme.getColor(Theme.key_windowBackgroundWhite),
                    1f
            );
        }
    }
}
