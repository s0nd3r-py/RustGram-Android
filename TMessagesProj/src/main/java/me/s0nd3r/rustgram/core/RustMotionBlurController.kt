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
        val type = CherrygramAppearanceConfig.motionBlurType
        val intensity = CherrygramAppearanceConfig.motionBlurIntensity
        if (type == TYPE_OFF || intensity <= 0) {
            clearBlurEffect(view)
            return
        }
        val speed = maxOf(abs(dx), abs(dy))
        if (speed < 12) {
            clearBlurEffect(view)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return
        }
        val norm = (speed / 120.0f).coerceIn(0.0f, 1.0f)
        val scale = (intensity / 100.0f) * norm * 14.0f
        if (scale < 0.7f) {
            clearBlurEffect(view)
            return
        }
        val (rx, ry) = when (type) {
            TYPE_DIRECTIONAL -> {
                if (abs(dy) >= abs(dx)) Pair(0.5f, scale) else Pair(scale, 0.5f)
            }
            TYPE_DYNAMIC_ZOOM -> Pair(scale * 0.75f, scale * 0.95f)
            else -> Pair(scale * 0.65f, scale * 0.65f)
        }
        val maxRadius = maxOf(rx, ry)
        val prev = activeBlurViews[view]
        if (prev != null && abs(prev - maxRadius) < 0.4f) {
            return
        }
        try {
            view.setRenderEffect(RenderEffect.createBlurEffect(rx, ry, Shader.TileMode.CLAMP))
            activeBlurViews[view] = maxRadius
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun clearBlurEffect(view: View) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                if (activeBlurViews.remove(view) != null) {
                    view.setRenderEffect(null)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
