package me.s0nd3r.rustgram.design

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Shared with native hosts. Dimensions use dp, type sizes use sp, durations use ms. */
object MaterialExpressiveTokens {
    const val SMALL = 8
    const val MEDIUM = 12
    const val LARGE = 16
    const val LARGE_INCREASED = 20
    const val EXTRA_LARGE = 28
    const val GROUP_EDGE = 20
    const val GROUP_JOIN = 4
    const val FIELD = 24
    const val GUTTER = 16
    const val ICON = 24
    const val TOUCH = 48
    const val APP_BAR = 64

    const val TITLE_LARGE = 22
    const val TITLE_MEDIUM = 16
    const val BODY_LARGE = 16
    const val BODY_MEDIUM = 14
    const val LABEL_LARGE = 14
    const val LABEL_MEDIUM = 12
    const val LABEL_SMALL = 11

    const val FAST_MS = 160
    const val STANDARD_MS = 260

    // Material 3 1.4 expressive defaults. Only geometry may overshoot.
    fun <T> spatial(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
    fun <T> effects(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

    val shapes = Shapes(
        extraSmall = RoundedCornerShape(GROUP_JOIN.dp),
        small = RoundedCornerShape(SMALL.dp),
        medium = RoundedCornerShape(MEDIUM.dp),
        large = RoundedCornerShape(LARGE.dp),
        extraLarge = RoundedCornerShape(EXTRA_LARGE.dp)
    )

    fun typography(family: FontFamily = FontFamily.SansSerif): Typography {
        fun type(size: Int, height: Int, weight: FontWeight, tracking: Float = 0f) = TextStyle(
            fontFamily = family, fontWeight = weight,
            fontSize = size.sp, lineHeight = height.sp, letterSpacing = tracking.sp
        )

        return Typography(
            displayLarge = type(57, 64, FontWeight.Medium, -0.25f),
            displayMedium = type(45, 52, FontWeight.Medium),
            displaySmall = type(36, 44, FontWeight.Medium),
            headlineLarge = type(32, 40, FontWeight.SemiBold),
            headlineMedium = type(28, 36, FontWeight.SemiBold),
            headlineSmall = type(24, 32, FontWeight.SemiBold),
            titleLarge = type(TITLE_LARGE, 28, FontWeight.SemiBold),
            titleMedium = type(TITLE_MEDIUM, 24, FontWeight.SemiBold, 0.15f),
            titleSmall = type(14, 20, FontWeight.SemiBold, 0.1f),
            bodyLarge = type(BODY_LARGE, 24, FontWeight.Normal, 0.25f),
            bodyMedium = type(BODY_MEDIUM, 20, FontWeight.Normal, 0.15f),
            bodySmall = type(12, 16, FontWeight.Normal, 0.4f),
            labelLarge = type(LABEL_LARGE, 20, FontWeight.Medium, 0.1f),
            labelMedium = type(LABEL_MEDIUM, 16, FontWeight.Medium, 0.25f),
            labelSmall = type(LABEL_SMALL, 16, FontWeight.Medium, 0.5f)
        )
    }
}
