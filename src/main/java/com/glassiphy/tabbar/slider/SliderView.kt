package com.glassiphy.tabbar.slider

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Reusable drop-in native Android OpenGL ES 3.0 Liquid Glass Slider View.
 * Supports multiple independent instances in any layout.
 */
class SliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    val config = SliderConfig()
    val controller = SliderController(config)
    private val pipeline = SliderGLPipeline()
    private val density = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    var onValueChanged: ((Double, Double) -> Unit)? = null
        set(value) {
            field = value
            controller.onValueChange = { v, norm -> post { value?.invoke(v, norm) } }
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

    fun setStyle(style: String) {
        queueEvent {
            controller.setStyle(style)
            requestRender()
        }
    }

    fun setValue(value: Double, animated: Boolean = true) {
        queueEvent {
            controller.setValue(value, animated)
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
                val y = event.getY(0).toDouble() / density
                val pid = event.getPointerId(0)
                queueEvent {
                    controller.handlePointerMove(x, y, pid, now)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pid = event.getPointerId(idx)
                queueEvent {
                    controller.handlePointerUp(pid, now)
                    requestRender()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
