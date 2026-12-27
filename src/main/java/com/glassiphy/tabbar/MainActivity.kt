package com.glassiphy.tabbar

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.glassiphy.tabbar.music.MusicAppView

/**
 * Launches directly into the 1:1 OpenGL ES 3.0 Liquid Glass Music App (`app/`).
 * Runs the entire app inside a single GLSurfaceView context for maximum performance on budget phones.
 */
class MainActivity : Activity() {
    private lateinit var musicAppView: MusicAppView
    private var activeToast: Toast? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        musicAppView = MusicAppView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            onToast = { message ->
                activeToast?.cancel()
                activeToast = Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).also { it.show() }
            }
        }
        setContentView(musicAppView)
    }

    override fun onResume() {
        super.onResume()
        musicAppView.onResume()
    }

    override fun onPause() {
        musicAppView.onPause()
        super.onPause()
    }
}
