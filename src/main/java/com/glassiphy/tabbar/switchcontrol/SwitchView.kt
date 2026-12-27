package com.glassiphy.tabbar.switchcontrol

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Reusable drop-in native Android OpenGL ES 3.0 Liquid Glass Switch View.
 * Automatically loads Track@3x.png from assets if present.
 */
class SwitchView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    val config = SwitchConfig()
    val controller = SwitchController(config)
    private val pipeline = SwitchGLPipeline()
    private val density = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    var onCheckedChanged: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            controller.onChange = { checked -> post { value?.invoke(checked) } }
        }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY

        runCatching {
            context.assets.open("Track@3x.png").use { stream ->
                BitmapFactory.decodeStream(stream)?.let { pipeline.setTrackGradientBitmap(it) }
            }
        }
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

    fun setOn(on: Boolean, animated: Boolean = true, emit: Boolean = false) {
        queueEvent {
            controller.setOn(on, animated, emit)
            requestRender()
        }
    }

    fun toggle(animated: Boolean = true) {
        queueEvent {
            controller.setOn(!controller.on, animated, true)
            requestRender()
        }
    }

    fun setPreviewScale(scale: Double) {
        queueEvent {
            config.previewScale = scale
            controller.layout(controller.viewportWidthSafe(), controller.viewportHeightSafe())
            pipeline.invalidateCaches()
            requestRender()
        }
    }

    private fun SwitchController.viewportWidthSafe(): Double = width.toDouble() / density
    private fun SwitchController.viewportHeightSafe(): Double = height.toDouble() / density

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
        pipeline.render(controller.getRenderState(), config)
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
                val pid = event.getPointerId(0)
                queueEvent {
                    controller.handlePointerMove(x, pid)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pid = event.getPointerId(idx)
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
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
