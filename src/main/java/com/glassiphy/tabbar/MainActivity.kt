package com.glassiphy.tabbar

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.glassiphy.tabbar.btn.MorphButtonView
import com.glassiphy.tabbar.glasses.GlassesView
import com.glassiphy.tabbar.menu.LiquidMenuView
import com.glassiphy.tabbar.slider.SliderView
import com.glassiphy.tabbar.switchcontrol.SwitchView
import com.glassiphy.tabbar.tabbar.TabBarView

/**
 * Full-screen showcase Activity for the 1:1 OpenGL ES 3.0 Liquid Glass component library.
 * Keeps ONLY ONE active GLSurfaceView mounted at a time for peak performance on budget phones.
 */
class MainActivity : Activity() {
    private lateinit var stageContainer: FrameLayout
    private lateinit var statusText: TextView
    private var sharedBackdrop: Bitmap? = null
    private var activeView: GLSurfaceView? = null
    private var activeComponent = "tabbar"

    private val modes = listOf("image", "dark", "light")
    private var currentModeIndex = 0
    private var isClearGlass = false

    private val components = listOf(
        "tabbar" to "TabBar",
        "slider" to "Slider",
        "switch" to "Switch",
        "btn" to "Button",
        "menu" to "Menu",
        "glasses" to "Glasses"
    )
    private val tabButtons = HashMap<String, Button>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION

        sharedBackdrop = runCatching {
            assets.open("image.png").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#0E1116"))
        }

        stageContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top component switcher (lightweight native pills so only 1 GL context runs)
        val switcherScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply { topMargin = dp(42) }
        }
        val switcherRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, dp(8), 0)
        }
        for ((id, label) in components) {
            val btn = makeChipButton(label) { showComponent(id) }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(4); marginEnd = dp(4) }
            switcherRow.addView(btn, lp)
            tabButtons[id] = btn
        }
        switcherScroll.addView(switcherRow)

        // Bottom quick controls (Backdrop mode + Glass variant)
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(38) }
        }

        val modeBtn = makeChipButton("Backdrop: Image") { btn ->
            currentModeIndex = (currentModeIndex + 1) % modes.size
            val mode = modes[currentModeIndex]
            applyBackdropMode(mode)
            btn.text = "Backdrop: ${mode.replaceFirstChar { it.uppercase() }}"
        }

        val glassBtn = makeChipButton("Glass: Normal") { btn ->
            isClearGlass = !isClearGlass
            applyGlassVariant(if (isClearGlass) "clear" else "regular")
            btn.text = if (isClearGlass) "Glass: Clear" else "Glass: Normal"
        }

        val ctrlLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(6); marginEnd = dp(6) }
        controlsRow.addView(modeBtn, ctrlLp)
        controlsRow.addView(glassBtn, ctrlLp)

        statusText = TextView(this).apply {
            text = "Selected: Home"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.argb(120, 0, 0, 0))
                cornerRadius = 999f
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = dp(86) }
        }

        root.addView(stageContainer)
        root.addView(switcherScroll)
        root.addView(statusText)
        root.addView(controlsRow)
        setContentView(root)

        showComponent("tabbar")
    }

    private fun showComponent(id: String) {
        activeComponent = id
        activeView?.onPause()
        stageContainer.removeAllViews()

        val mode = modes[currentModeIndex]
        val variant = if (isClearGlass) "clear" else "regular"

        val nextView: GLSurfaceView = when (id) {
            "slider" -> SliderView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                onValueChanged = { v, _ -> statusText.text = "Value: ${"%.2f".format(v)}" }
                statusText.text = "Value: 0.50"
            }
            "switch" -> SwitchView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                onCheckedChanged = { on -> statusText.text = "Switch: ${if (on) "ON" else "OFF"}" }
                statusText.text = "Switch: OFF"
            }
            "btn" -> MorphButtonView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                setGlassVariant(variant)
                onButtonStateChanged = { btnId, m -> statusText.text = "$btnId → $m" }
                statusText.text = "Tap any button"
            }
            "menu" -> LiquidMenuView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                setGlassVariant(variant)
                onItemSelected = { item -> statusText.text = "Action: ${item.label}" }
                statusText.text = "Tap ••• to morph"
            }
            "glasses" -> GlassesView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                onItemTapped = { _, text -> statusText.text = "Tapped: $text" }
                statusText.text = "Press interactive cards & pills"
            }
            else -> TabBarView(this).apply {
                setBackdropBitmap(sharedBackdrop)
                setBackdropMode(mode)
                setGlassVariant(variant)
                onTabSelected = { _, item -> statusText.text = "Selected: ${item.label}" }
                statusText.text = "Selected: Home"
            }
        }

        nextView.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        stageContainer.addView(nextView)
        activeView = nextView
        updateTabButtonStyles()
    }

    private fun applyBackdropMode(mode: String) {
        when (val v = activeView) {
            is TabBarView -> v.setBackdropMode(mode)
            is SliderView -> v.setBackdropMode(mode)
            is SwitchView -> v.setBackdropMode(mode)
            is MorphButtonView -> v.setBackdropMode(mode)
            is LiquidMenuView -> v.setBackdropMode(mode)
            is GlassesView -> v.setBackdropMode(mode)
        }
    }

    private fun applyGlassVariant(variant: String) {
        when (val v = activeView) {
            is TabBarView -> v.setGlassVariant(variant)
            is MorphButtonView -> v.setGlassVariant(variant)
            is LiquidMenuView -> v.setGlassVariant(variant)
        }
    }

    private fun updateTabButtonStyles() {
        for ((id, btn) in tabButtons) {
            val selected = id == activeComponent
            btn.background = GradientDrawable().apply {
                setColor(if (selected) Color.argb(230, 255, 255, 255) else Color.argb(130, 20, 22, 28))
                cornerRadius = 999f
                setStroke(1, Color.argb(if (selected) 0 else 75, 255, 255, 255))
            }
            btn.setTextColor(if (selected) Color.BLACK else Color.WHITE)
        }
    }

    private fun makeChipButton(label: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 12f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            minHeight = 0
            minimumHeight = 0
            minWidth = 0
            minimumWidth = 0
            background = GradientDrawable().apply {
                setColor(Color.argb(130, 20, 22, 28))
                cornerRadius = 999f
                setStroke(1, Color.argb(75, 255, 255, 255))
            }
            setOnClickListener { onClick(this) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        activeView?.onResume()
    }

    override fun onPause() {
        activeView?.onPause()
        super.onPause()
    }
}
