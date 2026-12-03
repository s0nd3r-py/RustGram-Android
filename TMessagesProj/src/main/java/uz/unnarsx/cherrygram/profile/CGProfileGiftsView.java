package uz.unnarsx.cherrygram.profile;

import android.content.Context;
import android.view.View;

import androidx.annotation.NonNull;

import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.ProfileActivity;
import org.telegram.ui.Stars.ProfileGiftsView;

public class CGProfileGiftsView extends ProfileGiftsView {

    private final int[] location = new int[2];

    public CGProfileGiftsView(
            Context context,
            int currentAccount,
            long dialogId,
            @NonNull View avatarContainer,
            ProfileActivity.AvatarImageView avatarImage,
            Theme.ResourcesProvider resourcesProvider
    ) {
        super(context, currentAccount, dialogId, avatarContainer, avatarImage, resourcesProvider);
    }

    public boolean isInCarouselZoneOnScreen(float rawX, float rawY) {
        if (getVisibility() != VISIBLE || getWidth() <= 0 || getHeight() <= 0) {
            return false;
        }
        getLocationOnScreen(location);
        float left = location[0];
        float top = location[1];
        float right = left + getWidth();
        float bottom = top + getHeight();
        return rawX >= left && rawX <= right && rawY >= top && rawY <= bottom;
    }
}
