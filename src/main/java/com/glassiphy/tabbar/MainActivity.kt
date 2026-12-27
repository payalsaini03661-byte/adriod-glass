package com.glassiphy.tabbar

import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.glassiphy.tabbar.tabbar.TabBarView

/**
 * Ready-to-run full-screen demo Activity for the 1:1 OpenGL ES 3.0 Liquid Glass TabBar.
 * Optionally place your wallpaper at: src/main/assets/image.png
 * (if absent, falls back to the same teal gradient as the WebGL2 version).
 */
class MainActivity : Activity() {
    private lateinit var tabBarView: TabBarView
    private var currentModeIndex = 0
    private val modes = listOf("image", "dark", "light")
    private var isClearGlass = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Edge-to-edge dark status/nav bars
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0E1116"))
        }

        tabBarView = TabBarView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Load shared backdrop from assets/image.png if present
        runCatching {
            assets.open("image.png").use { stream ->
                BitmapFactory.decodeStream(stream)?.let { bmp ->
                    tabBarView.setBackdropBitmap(bmp)
                }
            }
        }

        val statusText = TextView(this).apply {
            text = "Selected: Home"
            setTextColor(Color.WHITE)
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(28, 14, 28, 14)
            background = GradientDrawable().apply {
                setColor(Color.argb(110, 0, 0, 0))
                cornerRadius = 999f
            }
        }

        tabBarView.onTabSelected = { _, item ->
            statusText.text = "Selected: ${item.label}"
        }

        // Minimal debug controls in top-center (Theme: Image/Dark/Light, Glass: Normal/Clear)
        val hud = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val params = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            params.topMargin = dp(48)
            layoutParams = params
        }

        val modeBtn = makeChipButton("Backdrop: Image") { btn ->
            currentModeIndex = (currentModeIndex + 1) % modes.size
            val mode = modes[currentModeIndex]
            tabBarView.setBackdropMode(mode)
            btn.text = "Backdrop: ${mode.replaceFirstChar { it.uppercase() }}"
        }

        val glassBtn = makeChipButton("Glass: Normal") { btn ->
            isClearGlass = !isClearGlass
            tabBarView.setGlassVariant(if (isClearGlass) "clear" else "regular")
            btn.text = if (isClearGlass) "Glass: Clear" else "Glass: Normal"
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(8); marginEnd = dp(8) }

        hud.addView(modeBtn, lp)
        hud.addView(glassBtn, lp)

        val statusParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply { bottomMargin = dp(52) }

        root.addView(tabBarView)
        root.addView(hud)
        root.addView(statusText, statusParams)
        setContentView(root)
    }

    private fun makeChipButton(label: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.argb(128, 20, 22, 28))
                cornerRadius = 999f
                setStroke(1, Color.argb(70, 255, 255, 255))
            }
            setOnClickListener { onClick(this) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        tabBarView.onResume()
    }

    override fun onPause() {
        tabBarView.onPause()
        super.onPause()
    }
}
