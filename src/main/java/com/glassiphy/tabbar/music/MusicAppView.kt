package com.glassiphy.tabbar.music

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.WindowInsets
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Single-context OpenGL ES 3.0 View running the complete 1:1 Liquid Glass Music App.
 */
class MusicAppView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    private val density = context.resources.displayMetrics.density.toDouble().coerceAtLeast(1.0)
    @Volatile private var glReady = false

    var onToast: ((String) -> Unit)? = null

    private val appRenderer = MusicAppRenderer(context) { msg ->
        onToast?.invoke(msg)
    }

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(this)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        @Suppress("DEPRECATION")
        val topDp = insets.systemWindowInsetTop.toDouble() / density
        @Suppress("DEPRECATION")
        val botDp = insets.systemWindowInsetBottom.toDouble() / density
        queueEvent {
            appRenderer.setSafeInsets(topDp, botDp)
            if (width > 0 && height > 0) {
                appRenderer.resize(width.toDouble() / density, height.toDouble() / density, density)
                requestRender()
            }
        }
        return super.onApplyWindowInsets(insets)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        appRenderer.initGL()
        glReady = true
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        appRenderer.resize(width.toDouble() / density, height.toDouble() / density, density)
        requestRender()
    }

    override fun onDrawFrame(gl: GL10?) {
        if (!glReady) return
        if (appRenderer.stepAndRender()) {
            requestRender()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val idx = event.actionIndex
        val pid = event.getPointerId(idx)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = event.getX(idx).toDouble() / density
                val y = event.getY(idx).toDouble() / density
                queueEvent {
                    appRenderer.onTouchDown(x, y, pid)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val x = event.getX(0).toDouble() / density
                val y = event.getY(0).toDouble() / density
                val movePid = event.getPointerId(0)
                queueEvent {
                    appRenderer.onTouchMove(x, y, movePid)
                    requestRender()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val x = event.getX(idx).toDouble() / density
                val y = event.getY(idx).toDouble() / density
                val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
                queueEvent {
                    appRenderer.onTouchUp(x, y, pid, cancelled)
                    requestRender()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
