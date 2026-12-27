package com.glassiphy.tabbar.btn

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Reusable drop-in native Android OpenGL ES 3.0 Morphing Liquid Glass Buttons View.
 * Includes Continue (spinner), Save<->Bookmarked (swap), and Download (sdfUnion 12pt split).
 */
class MorphButtonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    val config = BtnConfig()
    val controller = MorphButtonsController(config)
    private val pipeline = BtnGLPipeline()
    private val density = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    var onButtonStateChanged: ((String, String) -> Unit)? = null
        set(value) {
            field = value
            controller.onStateChange = { id, mode -> post { value?.invoke(id, mode) } }
        }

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
            controller.dirty = true
            requestRender()
        }
    }

    fun setGlassVariant(variant: String) {
        queueEvent {
            config.glassVariant = variant
            pipeline.invalidateCaches()
            controller.dirty = true
            requestRender()
        }
    }

    fun triggerAll() {
        queueEvent {
            controller.triggerAll(System.nanoTime() * 1e-9)
            requestRender()
        }
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        pipeline.initGL()
        glReady = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        val lw = width.toDouble() / density
        val lh = height.toDouble() / density
        pipeline.resize(lw, lh, density)
        controller.layout(lw, lh)
        controller.dirty = true
        requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!glReady) return
        val keepGoing = controller.step(System.nanoTime() * 1e-9)
        pipeline.render(controller.getRenderStates(), config)
        if (keepGoing) requestRender()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val now = System.nanoTime() * 1e-9
        val idx = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.getX(idx).toDouble() / density
                val y = event.getY(idx).toDouble() / density
                val pid = event.getPointerId(idx)
                queueEvent {
                    if (controller.handlePointerDown(x, y, pid, now)) requestRender()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val x = event.getX(0).toDouble() / density
                val y = event.getY(0).toDouble() / density
                val pid = event.getPointerId(0)
                queueEvent {
                    controller.handlePointerMove(x, y, pid)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val x = event.getX(idx).toDouble() / density
                val y = event.getY(idx).toDouble() / density
                val pid = event.getPointerId(idx)
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                queueEvent {
                    controller.handlePointerUp(x, y, pid, now, cancelled)
                    requestRender()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
