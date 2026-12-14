package me.s0nd3r.rustgram.stylepreview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import me.s0nd3r.rustgram.design.StylePreviewContent

class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val style = intent.getIntExtra("style", 3)
        val screen = intent.getIntExtra("screen", 0)
        val capture = intent.hasExtra("style") && intent.hasExtra("screen") && intent.hasExtra("dark")
        setContent {
            StylePreviewContent(if (style == 1) 1 else 3, intent.getBooleanExtra("dark", false),
                screen.coerceIn(0, 5), intent.getBooleanExtra("dynamic", false), capture) { dark ->
                LaunchedEffect(dark) {
                    val bars = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0)
                    enableEdgeToEdge(bars, bars)
                }
            }
        }
    }
}
