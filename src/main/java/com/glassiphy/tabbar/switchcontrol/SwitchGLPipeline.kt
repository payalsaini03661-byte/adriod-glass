package com.glassiphy.tabbar.switchcontrol

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES30
import android.opengl.GLUtils
import com.glassiphy.tabbar.core.gl.GlProgram
import com.glassiphy.tabbar.core.gl.GlUtils
import com.glassiphy.tabbar.core.gl.PixelRect
import com.glassiphy.tabbar.core.gl.RenderTarget
import com.glassiphy.tabbar.core.glass.ColorRgba
import com.glassiphy.tabbar.core.glass.GlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.HIGHLIGHT_VIBRANCY
import com.glassiphy.tabbar.core.glass.buildGlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.buildGlassForegroundUniforms
import com.glassiphy.tabbar.core.glass.createIdentityGlass
import com.glassiphy.tabbar.core.glass.interpolateGlass
import com.glassiphy.tabbar.core.glass.resolveGlass
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.shaders.Shaders
import com.glassiphy.tabbar.slider.RoundedRectD
import com.glassiphy.tabbar.tabbar.RectD
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

/**
 * 1:1 OpenGL ES 3.0 port of liquid-glass/switch/pipeline.js
 */
class SwitchGLPipeline {
    private var vao = 0
    private lateinit var progBlit: GlProgram
    private lateinit var progCapsule: GlProgram
    private lateinit var progWellGrad: GlProgram
    private lateinit var progBlurCapsule: GlProgram
    private lateinit var progGlassBg: GlProgram
    private lateinit var progGlassFg: GlProgram
    private lateinit var progHighlight: GlProgram
    private lateinit var progWarp: GlProgram
    private lateinit var progInnerShadow: GlProgram
    private lateinit var progDownsample: GlProgram

    private lateinit var rtBackdrop: RenderTarget
    private lateinit var rtScene: RenderTarget
    private lateinit var rtLensBg: RenderTarget
    private lateinit var rtLensComposite: RenderTarget

    private var trackTex = 0
    private var trackBitmapPending: Bitmap? = null
    private var backdropBitmap: Bitmap? = null
    @Volatile var backdropDirty = true
    private var lastBackdropMode: String? = null
    private var fboBaseDirty = true
    private var lastDirtyRect: PixelRect? = null

    private var width = 0.0
    private var height = 0.0
    private var dpr = 1.0
    private val identityGlass = createIdentityGlass()

    fun initGL() {
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        GLES30.glBindVertexArray(vao)

        progBlit = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BLIT_FRAG_GLSL, "blit")
        progCapsule = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.SOLID_CAPSULE_FRAG_GLSL, "capsule")
        progWellGrad = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.WELL_TRACK_GRADIENT_FRAG_GLSL, "wellGrad")
        progBlurCapsule = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BLUR_CAPSULE_FRAG_GLSL, "blurCapsule")
        progGlassBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_BACKGROUND_FRAG_GLSL, "glassBg")
        progGlassFg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_FOREGROUND_FRAG_GLSL, "glassFg")
        progHighlight = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.SDF_HIGHLIGHT_FRAG_GLSL, "sdfHighlight")
        progWarp = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.DISPLACEMENT_WARP_FRAG_GLSL, "warp")
        progInnerShadow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.INNER_SHADOW_FRAG_GLSL, "innerShadow")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "downsample")

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtScene = GlUtils.createRenderTarget(2, 2, true)
        rtLensBg = GlUtils.createRenderTarget(2, 2, true)
        rtLensComposite = GlUtils.createRenderTarget(2, 2, false)

        val texArr = IntArray(1)
        GLES30.glGenTextures(1, texArr, 0)
        trackTex = texArr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, trackTex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        val fallback = ByteBuffer.allocateDirect(8).apply {
            put(byteArrayOf(-1, -1, -1, -1, -1, -1, -1, 0))
            position(0)
        }
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 2, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fallback)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        trackBitmapPending?.let { uploadTrackBitmap(it) }

        backdropDirty = true
        fboBaseDirty = true
        lastDirtyRect = null
        width = 0.0
        height = 0.0
    }

    fun setBackdropBitmap(bitmap: Bitmap?) {
        backdropBitmap = bitmap
        backdropDirty = true
    }

    fun setTrackGradientBitmap(bitmap: Bitmap?) {
        trackBitmapPending = bitmap
        if (trackTex != 0 && bitmap != null) {
            uploadTrackBitmap(bitmap)
        }
    }

    private fun uploadTrackBitmap(bitmap: Bitmap) {
        val flipped = GlUtils.flipBitmapY(bitmap)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, trackTex)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, flipped, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (flipped !== bitmap) flipped.recycle()
    }

    fun invalidateCaches() {
        backdropDirty = true
        lastDirtyRect = null
    }

    fun resize(logicalWidth: Double, logicalHeight: Double, density: Double) {
        val pw = max(2, (logicalWidth * density).roundToInt())
        val ph = max(2, (logicalHeight * density).roundToInt())
        if (width != logicalWidth || height != logicalHeight || dpr != density) {
            width = logicalWidth
            height = logicalHeight
            dpr = density
            GlUtils.resizeRenderTarget(rtBackdrop, pw, ph)
            GlUtils.resizeRenderTarget(rtScene, pw, ph)
            GlUtils.resizeRenderTarget(rtLensBg, pw, ph)
            GlUtils.resizeRenderTarget(rtLensComposite, pw, ph)
            backdropDirty = true
            fboBaseDirty = true
            lastDirtyRect = null
        }
    }

    private fun updateBackdropTexture(fit: String, mode: String) {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        when (mode) {
            "dark" -> canvas.drawColor(Color.BLACK)
            "light" -> canvas.drawColor(Color.rgb(0xEC, 0xEB, 0xE7))
            else -> {
                val img = backdropBitmap
                if (img != null && !img.isRecycled && img.width > 0 && img.height > 0) {
                    canvas.drawColor(Color.rgb(0x0E, 0x11, 0x16))
                    val scale = if (fit == "contain") {
                        min(pw.toFloat() / img.width, ph.toFloat() / img.height)
                    } else {
                        max(pw.toFloat() / img.width, ph.toFloat() / img.height)
                    }
                    val dw = img.width * scale
                    val dh = img.height * scale
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (0.8f * 255f).roundToInt() }
                    canvas.drawBitmap(img, null, RectF((pw - dw) * 0.5f, (ph - dh) * 0.5f, (pw + dw) * 0.5f, (ph + dh) * 0.5f), paint)
                } else {
                    val paint = Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, pw.toFloat(), ph.toFloat(),
                            intArrayOf(Color.rgb(0x0F, 0x3F, 0x4A), Color.rgb(0x11, 0x5E, 0x63), Color.rgb(0x08, 0x2C, 0x36)),
                            floatArrayOf(0f, 0.5f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, pw.toFloat(), ph.toFloat(), paint)
                }
            }
        }
        GlUtils.uploadFullBitmapFlipped(rtBackdrop.texture, bmp)
        bmp.recycle()
        GlUtils.buildBinomialMipmap(rtBackdrop, progDownsample, vao)
        backdropDirty = false
        fboBaseDirty = true
        lastDirtyRect = null
    }

    private fun copyFboRect(srcFbo: Int, dstFbo: Int, rect: PixelRect) {
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, srcFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, dstFbo)
        GLES30.glBlitFramebuffer(
            rect.x, rect.y, rect.x + rect.w, rect.y + rect.h,
            rect.x, rect.y, rect.x + rect.w, rect.y + rect.h,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST
        )
    }

    private fun applyScissor(rect: PixelRect) {
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(rect.x, rect.y, rect.w, rect.h)
    }

    private fun drawQuad() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun blit(tex: Int, opacity: Float = 1f) {
        GLES30.glUseProgram(progBlit.program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(progBlit.loc("uTexture"), 0)
        GLES30.glUniform1f(progBlit.loc("uOpacity"), opacity)
        drawQuad()
    }

    private fun drawCapsule(cx: Float, cy: Float, hw: Float, hh: Float, radius: Float, color: ColorRgba, opacity: Float) {
        GLES30.glUseProgram(progCapsule.program)
        GLES30.glUniform2f(progCapsule.loc("uViewportSize"), width.toFloat(), height.toFloat())
        GLES30.glUniform2f(progCapsule.loc("uCenter"), cx, cy)
        GLES30.glUniform2f(progCapsule.loc("uHalfSize"), max(hw, 0.001f), max(hh, 0.001f))
        GLES30.glUniform1f(progCapsule.loc("uCornerRadius"), radius)
        GLES30.glUniform4f(progCapsule.loc("uColor"), color.r.toFloat(), color.g.toFloat(), color.b.toFloat(), color.a.toFloat())
        GLES30.glUniform1f(progCapsule.loc("uOpacity"), opacity)
        GLES30.glUniform1i(progCapsule.loc("uUseClip"), 0)
        GLES30.glUniform1i(progCapsule.loc("uShadowOnly"), 0)
        drawQuad()
    }

    private fun applyGlassUniforms(
        prog: GlProgram, p: GlassBackgroundUniforms,
        vw: Float, vh: Float, cx: Float, cy: Float, hw: Float, hh: Float,
        radius: Float, opacity: Float
    ) {
        GLES30.glUseProgram(prog.program)
        GLES30.glUniform2f(prog.loc("uViewportSize"), vw, vh)
        GLES30.glUniform2f(prog.loc("uCenter"), cx, cy)
        GLES30.glUniform2f(prog.loc("uHalfSize"), hw, hh)
        GLES30.glUniform1f(prog.loc("uCornerRadius"), radius)
        GLES30.glUniform1f(prog.loc("uOvalization"), 0f)
        GLES30.glUniform1f(prog.loc("uOpacity"), opacity)
        GLES30.glUniform4fv(prog.loc("uUvMatrix"), 1, p.uvMatrix, 0)
        GLES30.glUniform4fv(prog.loc("uRefraction"), 1, p.refraction, 0)
        GLES30.glUniform4fv(prog.loc("uOuterAndBlur"), 1, p.outerAndBlur, 0)
        GLES30.glUniform4fv(prog.loc("uBlurDistances"), 1, p.blurDistances, 0)
        GLES30.glUniform4fv(prog.loc("uBlurWidths"), 1, p.blurWidths, 0)
        GLES30.glUniform4fv(prog.loc("uBlurFill"), 1, p.blurFill, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix0"), 1, p.faceMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix1"), 1, p.faceMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix2"), 1, p.faceMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uFaceAndClamp"), 1, p.faceAndClamp, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix0"), 1, p.bleedMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix1"), 1, p.bleedMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix2"), 1, p.bleedMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uBleedParams"), 1, p.bleedParams, 0)
        GLES30.glUniform4fv(prog.loc("uBleedBand"), 1, p.bleedBand, 0)
        GLES30.glUniform4fv(prog.loc("uDispersion"), 1, p.dispersion, 0)
        GLES30.glUniform4fv(prog.loc("uDirections"), 1, p.directions, 0)
        GLES30.glUniform4fv(prog.loc("uRimGeometry"), 1, p.rimGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uRimStyle"), 1, p.rimStyle, 0)
        GLES30.glUniform4fv(prog.loc("uRingGeometry"), 1, p.ringGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uRingStyle"), 1, p.ringStyle, 0)
        GLES30.glUniform4fv(prog.loc("uShadowGeometry"), 1, p.shadowGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uShadowBackdrop"), 1, p.shadowBackdrop, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix0"), 1, p.shadowMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix1"), 1, p.shadowMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix2"), 1, p.shadowMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uShadowBlend"), 1, p.shadowBlend, 0)
        GLES30.glUniform4fv(prog.loc("uToneHold"), 1, p.toneHold, 0)
        GLES30.glUniform1i(prog.loc("uFlags"), p.flags)
    }

    private fun computeDirtyRect(well: RoundedRectD, lens: RectD, scale: Double, pw: Int, ph: Int): PixelRect {
        val pad = 42.0 * scale
        val minX = min(well.x, lens.x) - pad
        val maxX = max(well.x + well.width, lens.x + lens.width) + pad
        val minY = min(well.y, lens.y) - pad
        val maxY = max(well.y + well.height, lens.y + lens.height) + pad
        val x0 = max(0, floor(minX * dpr).toInt())
        val x1 = min(pw, ceil(maxX * dpr).toInt())
        val glY0 = max(0, ph - ceil(maxY * dpr).toInt())
        val glY1 = min(ph, ph - floor(minY * dpr).toInt())
        return PixelRect(x0, glY0, max(1, x1 - x0), max(1, glY1 - glY0))
    }

    private fun unionRects(a: PixelRect?, b: PixelRect, pw: Int, ph: Int): PixelRect {
        if (a == null) return b
        val x0 = max(0, min(a.x, b.x))
        val y0 = max(0, min(a.y, b.y))
        val x1 = min(pw, max(a.x + a.w, b.x + b.w))
        val y1 = min(ph, max(a.y + a.h, b.y + b.h))
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    fun render(state: SwitchRenderState, config: SwitchConfig) {
        if (width <= 0.0 || height <= 0.0) return
        val mode = config.backdrop.mode
        if (backdropDirty || lastBackdropMode != mode) {
            lastBackdropMode = mode
            updateBackdropTexture(config.backdrop.fit, mode)
        }

        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dark = config.theme == "dark"
        val sc = state.scale

        if (fboBaseDirty) {
            val full = PixelRect(0, 0, pw, ph)
            copyFboRect(rtBackdrop.fbo, rtScene.fbo, full)
            GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao)
            copyFboRect(rtBackdrop.fbo, rtLensBg.fbo, full)
            GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao)
            copyFboRect(rtBackdrop.fbo, rtLensComposite.fbo, full)
            fboBaseDirty = false
        }

        val well = state.wellRect
        val l = state.lensRect
        val lCx = (l.x + l.width * 0.5).toFloat()
        val lCy = (l.y + l.height * 0.5).toFloat()
        val lRadius = (min(l.width, l.height) * 0.5).toFloat()
        val lift = clamp(state.lift, 0.0, 1.0)
        val expansion = clamp(state.expansion, 0.0, 1.0)
        val elemAlpha = (if (state.enabled) 1.0 else config.colors.disabledAlpha).toFloat()

        val currDirty = computeDirtyRect(well, l, sc, pw, ph)
        val frameDirty = unionRects(lastDirtyRect, currDirty, pw, ph)

        // PASS 1: Backdrop + SwitchWell + Track@3x.png gradient -> rtScene
        copyFboRect(rtBackdrop.fbo, rtScene.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtScene.fbo)
        GLES30.glViewport(0, 0, pw, ph)
        applyScissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val offColor = if (dark) config.colors.offTrackDark else config.colors.offTrackLight
        val onTint = config.colors.onTintOverride ?: (if (dark) config.colors.onTintDark else config.colors.onTintLight)
        val wCx = (well.x + well.width * 0.5).toFloat()
        val wCy = (well.y + well.height * 0.5).toFloat()
        drawCapsule(wCx, wCy, (well.width * 0.5).toFloat(), (well.height * 0.5).toFloat(), well.radius.toFloat(), offColor, elemAlpha)

        if (state.wellStatic) {
            if (state.on) {
                drawCapsule(wCx, wCy, (well.width * 0.5).toFloat(), (well.height * 0.5).toFloat(), well.radius.toFloat(), onTint, elemAlpha)
            }
        } else {
            GLES30.glUseProgram(progWellGrad.program)
            GLES30.glUniform2f(progWellGrad.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progWellGrad.loc("uWellCenter"), wCx, wCy)
            GLES30.glUniform2f(progWellGrad.loc("uWellHalfSize"), (well.width * 0.5).toFloat(), (well.height * 0.5).toFloat())
            GLES30.glUniform1f(progWellGrad.loc("uWellRadius"), well.radius.toFloat())
            GLES30.glUniform1f(progWellGrad.loc("uImageLeft"), state.wellImageX.toFloat())
            GLES30.glUniform1f(progWellGrad.loc("uImageWidth"), state.wellImageWidth.toFloat())
            GLES30.glUniform4f(progWellGrad.loc("uOnTint"), onTint.r.toFloat(), onTint.g.toFloat(), onTint.b.toFloat(), onTint.a.toFloat())
            GLES30.glUniform1f(progWellGrad.loc("uOpacity"), elemAlpha)
            GLES30.glUniform1i(progWellGrad.loc("uFlipX"), if (config.rtl) 1 else 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, trackTex)
            GLES30.glUniform1i(progWellGrad.loc("uTrackTex"), 0)
            drawQuad()
        }

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao, frameDirty)

        val effScale = config.displayScale ?: dpr
        val controlTint = if (state.on) onTint else offColor
        val lensGlassLifted = resolveGlass("slider", SizeD(l.width, l.height), config.theme, effScale, controlTint)
        val lensGlassInterp = interpolateGlass(identityGlass, lensGlassLifted, lift)
        val lensParams = buildGlassBackgroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr, true)
        val lensFgParams = buildGlassForegroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr)

        // PASS 2: Small-lens backgroundWarp + backgroundBlur
        copyFboRect(rtScene.fbo, rtLensBg.fbo, frameDirty)
        val restingOpacity = if (1.0 - lift < 1.0 / 512.0) 0.0 else 1.0 - lift
        if (lift > 1.0 / 512.0 && config.lens.warpsContentBelow) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensBg.fbo)
            applyScissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            val warpAmount = (config.lens.smallBackgroundWarpStart - config.lens.smallBackgroundWarpDelta * expansion) * sc
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCx, lCy)
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRadius)
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0.5f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), (36.0 * sc).toFloat())
            GLES30.glUniform1f(progWarp.loc("uAmount"), warpAmount.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), lift.toFloat())
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScene.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            drawQuad()

            val blurRadius = max(0.0, config.lens.smallBackgroundBlurMax * (1.0 - expansion))
            if (blurRadius > 0.05) {
                val sigma = blurRadius * dpr * sc * 2.0
                val lod = (0.5 * ln(max(1.0, 1.0 + (12.0 / 11.0) * sigma * sigma)) / ln(2.0)).toFloat()
                GLES30.glUseProgram(progBlurCapsule.program)
                GLES30.glUniform2f(progBlurCapsule.loc("uViewportSize"), vw, vh)
                GLES30.glUniform2f(progBlurCapsule.loc("uCenter"), lCx, lCy)
                GLES30.glUniform2f(progBlurCapsule.loc("uHalfSize"), (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat())
                GLES30.glUniform1f(progBlurCapsule.loc("uCornerRadius"), lRadius)
                GLES30.glUniform1f(progBlurCapsule.loc("uBlurLod"), lod)
                GLES30.glUniform1f(progBlurCapsule.loc("uOpacity"), lift.toFloat())
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScene.texture)
                GLES30.glUniform1i(progBlurCapsule.loc("uSource"), 0)
                drawQuad()
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        // PASS 3: White resting knob + lifted glass + innerShadow
        copyFboRect(rtLensBg.fbo, rtLensComposite.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
        applyScissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        if (restingOpacity > 0.0) {
            drawCapsule(
                lCx, lCy, (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat(), lRadius,
                config.colors.knobRestingColor, (restingOpacity * elemAlpha).toFloat()
            )
        }

        if (lift > 1.0 / 512.0) {
            copyFboRect(rtLensComposite.fbo, rtLensBg.fbo, frameDirty)
            GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao, frameDirty)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
            GLES30.glViewport(0, 0, pw, ph)
            applyScissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            applyGlassUniforms(
                progGlassBg, lensParams, vw, vh,
                lCx, lCy, (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat(), lRadius, 1f
            )
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensBg.texture)
            GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
            drawQuad()

            GLES30.glUseProgram(progInnerShadow.program)
            GLES30.glUniform2f(progInnerShadow.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progInnerShadow.loc("uCenter"), lCx, lCy)
            GLES30.glUniform2f(progInnerShadow.loc("uHalfSize"), (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uCornerRadius"), lRadius)
            GLES30.glUniform1f(progInnerShadow.loc("uShadowRadius"), (config.lens.innerShadowRadius * lift * sc).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uShadowOffsetY"), (config.lens.innerShadowOffsetY * lift * sc).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uOpacity"), (config.lens.innerShadowOpacity * lift).toFloat())
            drawQuad()
        }

        // PASS 4: Composite to screen
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_BLEND)
        blit(rtLensComposite.texture, 1f)

        // PASS 5: Foreground + 4-lobe specular highlight
        if (lift > 1.0 / 512.0) {
            applyScissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            GLES30.glUseProgram(progGlassFg.program)
            GLES30.glUniform2f(progGlassFg.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progGlassFg.loc("uCenter"), lCx, lCy)
            GLES30.glUniform2f(progGlassFg.loc("uHalfSize"), (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat())
            GLES30.glUniform1f(progGlassFg.loc("uCornerRadius"), lRadius)
            GLES30.glUniform1f(progGlassFg.loc("uOpacity"), 1f)
            GLES30.glUniform4fv(progGlassFg.loc("uUvMatrix"), 1, lensFgParams.uvMatrix, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uRefraction"), 1, lensFgParams.refraction, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDispersion"), 1, lensFgParams.dispersion, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDirections"), 1, lensFgParams.directions, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uEdgeFade"), 1, lensFgParams.edgeFade, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensComposite.texture)
            GLES30.glUniform1i(progGlassFg.loc("uSource"), 0)
            drawQuad()

            GLES30.glUseProgram(progHighlight.program)
            GLES30.glUniform2f(progHighlight.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progHighlight.loc("uCenter"), lCx, lCy)
            GLES30.glUniform2f(progHighlight.loc("uHalfSize"), (l.width * 0.5).toFloat(), (l.height * 0.5).toFloat())
            GLES30.glUniform1f(progHighlight.loc("uCornerRadius"), lRadius)
            GLES30.glUniform1f(progHighlight.loc("uOvalization"), 0f)
            GLES30.glUniform1f(progHighlight.loc("uHighlightSpread"), lensGlassLifted.highlightSpread.toFloat())
            GLES30.glUniform1f(progHighlight.loc("uOpacity"), lift.toFloat())
            GLES30.glUniform4f(progHighlight.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
            GLES30.glUniform4f(progHighlight.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
            GLES30.glUniform4f(progHighlight.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
            GLES30.glUniform1f(progHighlight.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensComposite.texture)
            GLES30.glUniform1i(progHighlight.loc("uBackdrop"), 0)
            drawQuad()

            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        lastDirtyRect = currDirty
    }
}
