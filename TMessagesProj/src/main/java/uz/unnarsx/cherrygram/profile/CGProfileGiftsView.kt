/*
 * This is the source code of Cherrygram for Android.
 *
 * We do not and cannot prevent the use of our code,
 * but be respectful and credit the original author.
 *
 * Copyright github.com/arsLan4k1390, 2022-2026.
 *
 * Licensed under the GNU GPL v. 3 or later, with the additional terms
 * in ADDITIONAL_TERMS.md at the root of the repository.
 *
 * RustGram adaptation: screen-space touch routing for the pinned-gift renderer
 * from Cherrygram 254241cfe5aa1ee6b73c991c4cd6818cc2c932c4.
 */
package uz.unnarsx.cherrygram.profile

import android.content.Context
import android.view.MotionEvent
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
    private var touchSequence = false

    fun isInCarouselZoneOnScreen(rawX: Float, rawY: Float): Boolean {
        if (visibility != VISIBLE || width <= 0 || height <= 0) {
            return false
        }
        getLocationOnScreen(location)
        val left = location[0].toFloat()
        val top = location[1].toFloat()
        val right = left + width
        val bottom = top + height
        return touchSequence || rawX in left..right && rawY in top..bottom &&
            (isConsumingSpinSequence || isInSpinArea(rawX - left, rawY - top) ||
                getGiftUnder(rawX - left, rawY - top) != null)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // The avatar effects layout forwards a root event. Normalize with raw
        // coordinates so header offsets and the story ring do not shift hitboxes.
        getLocationOnScreen(location)
        val local = MotionEvent.obtain(event)
        local.setLocation(event.rawX - location[0], event.rawY - location[1])
        return try {
            val handled = super.dispatchTouchEvent(local)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touchSequence = handled
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touchSequence = false
            }
            handled
        } finally {
            local.recycle()
        }
    }
}
