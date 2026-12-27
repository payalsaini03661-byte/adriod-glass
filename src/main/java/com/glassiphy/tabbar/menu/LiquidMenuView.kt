package com.glassiphy.tabbar.menu

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import com.glassiphy.tabbar.core.math.Vec2
import com.glassiphy.tabbar.tabbar.RectD
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

/**
 * Reusable drop-in native Android OpenGL ES 3.0 Liquid Morph Context Menu (•••).
 * Uses exact UiUiLiquidMorph physics + dynamic 20 pt sdfUnion() glass bridge.
 */
class LiquidMenuView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    val config = MenuConfig()
    private val morph = UiUiLiquidMorph()
    private val pipeline = MenuGLPipeline()
    private val density = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    private var viewportW = 400.0
    private var viewportH = 800.0
    private var menuOpen = false
    private var hoveredIndex = -1
    private var lastTimestamp: Double? = null

    var onItemSelected: ((MenuItemSpec) -> Unit)? = null

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setBackdropBitmap(bitmap: Bitmap?) {
        queueEvent { pipeline.setBackdropBitmap(bitmap); requestRender() }
    }

    fun setBackdropMode(mode: String) {
        queueEvent {
            config.backdrop.mode = mode
            config.theme = if (mode == "light") "light" else "dark"
            pipeline.invalidateCaches()
            requestRender()
        }
    }

    fun setGlassVariant(variant: String) {
        queueEvent {
            config.glassVariant = variant
            pipeline.invalidateCaches()
            requestRender()
        }
    }

    fun toggleMenu() {
        queueEvent {
            setMenuOpenInternal(!menuOpen)
            requestRender()
        }
    }

    private fun triggerRect(): RectD {
        val sz = config.triggerSize
        return RectD((viewportW - sz) * 0.5, viewportH * 0.22 - sz * 0.5, sz, sz)
    }

    private fun expandedRect(): RectD {
        val trig = triggerRect()
        val w = min(config.menuWidth, viewportW - 24.0)
        val h = config.items.sumOf { config.rowHeight + if (it.separatorBefore) 9.0 else 0.0 } + config.padding * 2.0
        val x = when (config.align) {
            "start" -> trig.x
            "center" -> trig.x + (trig.width - w) * 0.5
            else -> trig.x + trig.width - w
        }.coerceIn(12.0, max(12.0, viewportW - w - 12.0))
        val y = (trig.y + trig.height + 10.0).coerceIn(12.0, max(12.0, viewportH - h - 12.0))
        return RectD(x, y, w, h)
    }

    private fun setMenuOpenInternal(open: Boolean) {
        if (open == menuOpen && morph.running) return
        menuOpen = open
        hoveredIndex = -1
        morph.settings.speed = 0.7 / max(0.3, config.speed)
        val trig = triggerRect()
        val exp = expandedRect()
        morph.morph(trig, trig.height * 0.5, exp, config.cornerRadius, 0.0, trig, open)
        lastTimestamp = System.nanoTime() * 1e-9
    }

    private fun rowIndexAt(x: Double, y: Double): Int {
        if (!menuOpen) return -1
        val er = expandedRect()
        if (x < er.x || x > er.x + er.width || y < er.y || y > er.y + er.height) return -1
        var curY = er.y + config.padding
        for ((i, item) in config.items.withIndex()) {
            if (item.separatorBefore) curY += 9.0
            if (y >= curY && y < curY + config.rowHeight) return i
            curY += config.rowHeight
        }
        return -1
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        pipeline.initGL()
        glReady = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportW = width.toDouble() / density
        viewportH = height.toDouble() / density
        pipeline.resize(viewportW, viewportH, density)
        requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!glReady) return
        val now = System.nanoTime() * 1e-9
        val dt = if (lastTimestamp != null) max(0.0, now - lastTimestamp!!) else 0.0
        lastTimestamp = now

        var keepGoing = morph.advance(dt)
        if (morph.isClosingSettled() || morph.isOpeningSettled()) {
            morph.finish()
            keepGoing = false
        }

        val trig = triggerRect()
        val exp = expandedRect()
        val (menuShape, groupShape, unionR, mAlpha, gAlpha) = if (morph.running) {
            val f = morph.frame()
            MorphDraw(f.menu, f.group, f.unionRadius, f.menuAlpha, f.groupAlpha)
        } else if (menuOpen) {
            MorphDraw(
                MorphBlobShape(exp, config.cornerRadius, Vec2(exp.x + exp.width * 0.5, exp.y + exp.height * 0.5), 1.0, 1.0, 1.0),
                MorphBlobShape(trig, trig.height * 0.5, Vec2(trig.x + trig.width * 0.5, trig.y + trig.height * 0.5), 0.25, 0.25, 0.0),
                0.0, 1.0, 0.0
            )
        } else {
            MorphDraw(
                MorphBlobShape(RectD(trig.x, trig.y, 1.0, 1.0), 0.5, Vec2(trig.x + trig.width * 0.5, trig.y + trig.height * 0.5), 0.01, 0.01, 0.0),
                MorphBlobShape(trig, trig.height * 0.5, Vec2(trig.x + trig.width * 0.5, trig.y + trig.height * 0.5), 1.0, 1.0, 1.0),
                0.0, 0.0, 1.0
            )
        }

        pipeline.render(menuShape, groupShape, unionR, mAlpha, gAlpha, hoveredIndex, config)
        if (keepGoing) {
            requestRender()
        } else {
            lastTimestamp = null
        }
    }

    private data class MorphDraw(
        val menu: MorphBlobShape,
        val group: MorphBlobShape,
        val unionR: Double,
        val mAlpha: Double,
        val gAlpha: Double
    )

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.getX(0).toDouble() / density
        val y = event.getY(0).toDouble() / density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                queueEvent {
                    val trig = triggerRect()
                    val inTrig = x >= trig.x - 10 && x <= trig.x + trig.width + 10 &&
                        y >= trig.y - 10 && y <= trig.y + trig.height + 10
                    if (inTrig) {
                        setMenuOpenInternal(!menuOpen)
                    } else if (menuOpen) {
                        val idx = rowIndexAt(x, y)
                        if (idx >= 0) {
                            hoveredIndex = idx
                        } else {
                            setMenuOpenInternal(false)
                        }
                    }
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (menuOpen) {
                    queueEvent {
                        val next = rowIndexAt(x, y)
                        if (next != hoveredIndex) {
                            hoveredIndex = next
                            requestRender()
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                queueEvent {
                    if (menuOpen) {
                        val idx = rowIndexAt(x, y)
                        if (idx >= 0) {
                            val selected = config.items[idx]
                            post { onItemSelected?.invoke(selected) }
                            setMenuOpenInternal(false)
                            requestRender()
                        }
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
