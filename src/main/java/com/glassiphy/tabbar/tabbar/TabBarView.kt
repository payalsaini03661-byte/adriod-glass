package com.glassiphy.tabbar.tabbar

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Drop-in native Android OpenGL ES 3.0 Liquid Glass TabBar View.
 * Renders 1:1 with liquid-glass/tabbar/index.html using immutable texStorage2D FBOs,
 * 9-tap separable binomial mipmaps, 5-tap spectral dispersion, 4-lobe specular highlight,
 * FlexInteraction squash/stretch + GlowCoverage LUT, and analytic springs.
 */
class TabBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    val config = TabBarConfig()
    val controller = TabBarController(config)
    private val pipeline = TabBarGLPipeline()

    private val density: Double = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    var onTabSelected: ((Int, TabBarItem) -> Unit)? = null
        set(value) {
            field = value
            controller.onSelectionChange = { idx, item ->
                post { value?.invoke(idx, item) }
            }
        }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    fun setBackdropBitmap(bitmap: Bitmap?) {
        queueEvent {
            pipeline.setBackdropBitmap(bitmap)
            requestRender()
        }
    }

    fun setBackdropMode(mode: String) {
        queueEvent {
            config.backdrop.mode = mode
            config.theme = if (mode == "light") "light" else "dark"
            pipeline.invalidateCaches()
            controller.dirty = true
            requestRender()
        }
    }

    fun setGlassVariant(variant: String) {
        queueEvent {
            config.glass.variant = variant
            pipeline.invalidateCaches()
            controller.dirty = true
            requestRender()
        }
    }

    fun setSelectedTab(index: Int, animated: Boolean = true) {
        queueEvent {
            controller.setSelectedIndex(index, animated, System.nanoTime() * 1e-9)
            requestRender()
        }
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        pipeline.initGL()
        glReady = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val logicalW = width.toDouble() / density
        val logicalH = height.toDouble() / density
        pipeline.resize(logicalW, logicalH, density)
        controller.layout(logicalW, logicalH)
        controller.dirty = true
        requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!glReady) return
        val now = System.nanoTime() * 1e-9
        val keepGoing = controller.step(now)
        pipeline.render(controller.getRenderState(), config)
        if (keepGoing) {
            requestRender()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val now = System.nanoTime() * 1e-9
        val action = event.actionMasked
        val actionIdx = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.getX(actionIdx).toDouble() / density
                val y = event.getY(actionIdx).toDouble() / density
                val pid = event.getPointerId(actionIdx)
                queueEvent {
                    if (controller.handlePointerDown(x, y, pid, now)) {
                        requestRender()
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val pid = event.getPointerId(0)
                val x = event.getX(0).toDouble() / density
                val y = event.getY(0).toDouble() / density
                queueEvent {
                    controller.handlePointerMove(x, y, pid)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pid = event.getPointerId(actionIdx)
                val cancelled = action == MotionEvent.ACTION_CANCEL
                queueEvent {
                    controller.handlePointerUp(pid, now, cancelled)
                    requestRender()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
