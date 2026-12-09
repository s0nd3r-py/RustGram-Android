package uz.unnarsx.cherrygram.profile

import android.content.Context
import android.view.View
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ProfileActivity
import org.telegram.ui.Stars.ProfileGiftsView

open class CGProfileGiftsView(
    context: Context,
    currentAccount: Int,
    dialogId: Long,
    avatarContainer: View,
    avatarImage: ProfileActivity.AvatarImageView?,
    resourcesProvider: Theme.ResourcesProvider?
) : ProfileGiftsView(context, currentAccount, dialogId, avatarContainer, avatarImage, resourcesProvider) {

    private val location = IntArray(2)

    fun isInCarouselZoneOnScreen(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || width <= 0 || height <= 0) {
            return false
        }
        getLocationOnScreen(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        val right = left + width
        val bottom = top + height
        return rawX in left..right && rawY in top..bottom
    }
}
