package me.s0nd3r.rustgram.core

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import uz.unnarsx.cherrygram.core.configs.CherrygramAppearanceConfig
import java.util.WeakHashMap
import kotlin.math.abs

object RustMotionBlurController {

    const val TYPE_OFF = 0
    const val TYPE_DIRECTIONAL = 1
    const val TYPE_GAUSSIAN = 2
    const val TYPE_DYNAMIC_ZOOM = 3

    private val activeBlurViews = WeakHashMap<View, Float>()

    @JvmStatic
    fun getTypeTitle(typeId: Int): String {
        return when (typeId) {
            TYPE_DIRECTIONAL -> getString(R.string.RG_MotionBlur_Directional)
            TYPE_GAUSSIAN -> getString(R.string.RG_MotionBlur_Gaussian)
            TYPE_DYNAMIC_ZOOM -> getString(R.string.RG_MotionBlur_Zoom)
            else -> getString(R.string.AutoDownloadOff)
        }
    }

    @JvmStatic
    fun onRecyclerScrollStateChanged(view: View, newState: Int) {
        if (newState == RecyclerView.SCROLL_STATE_IDLE) {
            clearBlurEffect(view)
        }
    }

    @JvmStatic
    fun onRecyclerScrolled(view: View, dx: Int, dy: Int) {
        // Avoid per-frame full-viewport RenderEffect offscreen blurs that allocate multi-megabyte GPU RenderTargets and cut FPS.
        val type = CherrygramAppearanceConfig.motionBlurType
        val intensity = CherrygramAppearanceConfig.motionBlurIntensity
        if (type == TYPE_OFF || intensity <= 0) {
            clearBlurEffect(view)
            return
        }
        val speed = maxOf(abs(dx), abs(dy))
        if (speed < 28) {
            clearBlurEffect(view)
            return
        }
        val norm = ((speed - 28) / 140.0f).coerceIn(0.0f, 1.0f)
        val dimAlpha = (1.0f - norm * (intensity / 100.0f) * 0.08f).coerceIn(0.90f, 1.0f)
        if (abs(view.alpha - dimAlpha) > 0.008f) {
            view.alpha = dimAlpha
            activeBlurViews[view] = dimAlpha
        }
    }

    @JvmStatic
    fun clearBlurEffect(view: View) {
        if (activeBlurViews.remove(view) != null) {
            if (view.alpha != 1.0f) {
                view.alpha = 1.0f
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (view.renderEffect != null) {
                    view.setRenderEffect(null)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
