/**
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
 * Modified for RustGram: https://github.com/s0nd3r-py/RustGram-Android
 */

package uz.unnarsx.cherrygram.core

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import uz.unnarsx.cherrygram.core.configs.CherrygramChatsConfig

object VibrateUtil {

    lateinit var vibrator: Vibrator

    fun disableHapticFeedback(view: View) {
        view.isHapticFeedbackEnabled = false
        (view as? ViewGroup)?.children?.forEach(VibrateUtil::disableHapticFeedback)
    }

    private fun ensureVibrator(): Vibrator? {
        val ctx = ApplicationLoader.applicationContext ?: return null
        if (!VibrateUtil::vibrator.isInitialized) {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager =
                    ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                        ?: return null
                vibratorManager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    ?: return null
            }
        }
        return if (vibrator.hasVibrator()) vibrator else null
    }

    private fun vibrateEffect(v: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = android.os.VibrationAttributes.Builder()
                .setUsage(android.os.VibrationAttributes.USAGE_NOTIFICATION)
                .build()
            v.vibrate(effect, attrs)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val audioAttrs = android.media.AudioAttributes.Builder()
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                .build()
            @Suppress("DEPRECATION")
            v.vibrate(effect, audioAttrs)
        }
    }

    @JvmOverloads
    fun vibrate(time: Long = 200L) {
        if (CherrygramChatsConfig.disableVibration) return
        val v = ensureVibrator() ?: return
        val safeTime = time.coerceAtLeast(15L)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                vibrateEffect(v, VibrationEffect.createOneShot(safeTime, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } else {
            runCatching {
                @Suppress("DEPRECATION")
                v.vibrate(safeTime)
            }
        }
    }

    fun makeTapVibration() {
        if (CherrygramChatsConfig.disableVibration) return
        val v = ensureVibrator() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrateEffect(v, VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrateEffect(v, VibrationEffect.createOneShot(18L, 120))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(18L)
            }
        }
    }

    fun makeClickVibration() {
        if (CherrygramChatsConfig.disableVibration) return
        val v = ensureVibrator() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                vibrateEffect(v, VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrateEffect(v, VibrationEffect.createOneShot(25L, 180))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(25L)
            }
        }
    }

    fun makeWaveVibration() {
        if (CherrygramChatsConfig.disableVibration) return
        val v = ensureVibrator() ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (v.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 30, 40, 50, 30, 40),
                        intArrayOf(0, 90, 180, 255, 140, 60),
                        -1
                    )
                } else {
                    VibrationEffect.createWaveform(
                        longArrayOf(0, 35, 35, 60, 35, 30),
                        -1
                    )
                }
                vibrateEffect(v, effect)
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(longArrayOf(0, 35, 35, 60, 35, 30), -1)
            }
        }
    }

}