package me.s0nd3r.rustgram.stylepreview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import me.s0nd3r.rustgram.design.StylePreviewContent

class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val style = intent.getIntExtra("style", -1)
        val screen = intent.getIntExtra("screen", -1)
        require(style == 1 || style == 3)
        require(screen in 0..5 && intent.hasExtra("dark"))
        val dark = intent.getBooleanExtra("dark", false)
        setContent { StylePreviewContent(style, dark, screen) }
    }
}
