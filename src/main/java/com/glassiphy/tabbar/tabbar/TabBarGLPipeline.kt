package com.glassiphy.tabbar.tabbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES30
import com.glassiphy.tabbar.core.gl.GLOW_COVERAGE_EXTENT
import com.glassiphy.tabbar.core.gl.GlProgram
import com.glassiphy.tabbar.core.gl.GlUtils
import com.glassiphy.tabbar.core.gl.Glow
import com.glassiphy.tabbar.core.gl.PixelRect
import com.glassiphy.tabbar.core.gl.RenderTarget
import com.glassiphy.tabbar.core.gl.WhiteGlass
import com.glassiphy.tabbar.core.gl.WhiteGlassItem
import com.glassiphy.tabbar.core.glass.GlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.HIGHLIGHT_VIBRANCY
import com.glassiphy.tabbar.core.glass.ResolvedGlass
import com.glassiphy.tabbar.core.glass.buildGlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.buildGlassForegroundUniforms
import com.glassiphy.tabbar.core.glass.createIdentityGlass
import com.glassiphy.tabbar.core.glass.interpolateGlass
import com.glassiphy.tabbar.core.glass.resolveAdaptiveColor
import com.glassiphy.tabbar.core.glass.resolveGlass
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.shaders.Shaders
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

private fun makeColorMatrixValues(luminanceGain: Double, chromaGain: Double, bias: Double): DoubleArray {
    val lumaDiff = luminanceGain - chromaGain
    val r = lumaDiff * 0.2126
    val g = lumaDiff * 0.7152
    val b = lumaDiff * 0.0722
    return doubleArrayOf(
        chromaGain + r, g, b, 0.0, bias,
        r, chromaGain + g, b, 0.0, bias,
        r, g, chromaGain + b, 0.0, bias,
        0.0, 0.0, 0.0, 1.0, 0.0
    )
}

/**
 * Multi-pass OpenGL ES 3.0 Liquid Glass TabBar compositor.
 * 1:1 port of liquid-glass/tabbar/gl/pipeline.js.
 */
class TabBarGLPipeline {
    private var vao = 0

    private lateinit var progBlit: GlProgram
    private lateinit var progGlassBg: GlProgram
    private lateinit var progGlassFg: GlProgram
    private lateinit var progHighlight: GlProgram
    private lateinit var progWarp: GlProgram
    private lateinit var progVibrant: GlProgram
    private lateinit var progResting: GlProgram
    private lateinit var progInnerShadow: GlProgram
    private lateinit var progDownsample: GlProgram
    private lateinit var progGlow: GlProgram
    private lateinit var progWhiteGlass: GlProgram

    private var glowCoverageTex = 0
    private val bigGlowMatrix = Glow.makeBigGlowMatrix()
    private val littleGlowMatrixDark = Glow.makeLittleGlowMatrix(true)
    private val littleGlowMatrixLight = Glow.makeLittleGlowMatrix(false)

    // Mipmapped targets (9-tap separable binomial Gaussian pyramid)
    private lateinit var rtBackdrop: RenderTarget
    private lateinit var rtPlatter: RenderTarget
    private lateinit var rtScene: RenderTarget
    private lateinit var rtLensBg: RenderTarget

    // Non-mipmapped targets (read via texture() — avoids incomplete-mipmap black output)
    private lateinit var rtLensComposite: RenderTarget
    private lateinit var rtWarped: RenderTarget
    private lateinit var rtWarped2: RenderTarget
    private lateinit var rtScratch: RenderTarget

    private val contentRenderer = TabContentRenderer()
    private var normalContentTex = 0
    private var selectedContentTex = 0

    private var backdropBitmap: Bitmap? = null
    @Volatile var backdropDirty = true
    private var lastBackdropMode: String? = null
    private var lastNormalKey = ""
    private var lastSelectedKey = ""
    private var lastPlatterKey = ""
    private var lastDirtyRect: PixelRect? = null
    private var fboBaseDirty = true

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
        progGlassBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_BACKGROUND_FRAG_GLSL, "glassBg")
        progGlassFg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_FOREGROUND_FRAG_GLSL, "glassFg")
        progHighlight = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.SDF_HIGHLIGHT_FRAG_GLSL, "sdfHighlight")
        progWarp = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.DISPLACEMENT_WARP_FRAG_GLSL, "warp")
        progVibrant = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.VIBRANT_CONTENT_FRAG_GLSL, "vibrant")
        progResting = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.RESTING_LENS_FRAG_GLSL, "resting")
        progInnerShadow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.INNER_SHADOW_FRAG_GLSL, "innerShadow")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "binomialDownsample")
        progGlow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.FLEX_GLOW_FRAG_GLSL, "flexGlow")
        progWhiteGlass = WhiteGlass.createProgram("tabbarWhiteGlass")

        glowCoverageTex = Glow.createGlowCoverageTexture()

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtPlatter = GlUtils.createRenderTarget(2, 2, true)
        rtScene = GlUtils.createRenderTarget(2, 2, true)
        rtLensBg = GlUtils.createRenderTarget(2, 2, true)
        rtLensComposite = GlUtils.createRenderTarget(2, 2, false)
        rtWarped = GlUtils.createRenderTarget(2, 2, false)
        rtWarped2 = GlUtils.createRenderTarget(2, 2, false)
        rtScratch = GlUtils.createRenderTarget(2, 2, false)

        normalContentTex = GlUtils.createEmptyTexture(2, 2)
        selectedContentTex = GlUtils.createEmptyTexture(2, 2)

        backdropDirty = true
        fboBaseDirty = true
        lastNormalKey = ""
        lastSelectedKey = ""
        lastPlatterKey = ""
        lastDirtyRect = null
        width = 0.0
        height = 0.0
    }

    fun setBackdropBitmap(bitmap: Bitmap?) {
        backdropBitmap = bitmap
        backdropDirty = true
    }

    fun invalidateCaches() {
        backdropDirty = true
        lastPlatterKey = ""
        lastNormalKey = ""
        lastSelectedKey = ""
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
            GlUtils.resizeRenderTarget(rtPlatter, pw, ph)
            GlUtils.resizeRenderTarget(rtScene, pw, ph)
            GlUtils.resizeRenderTarget(rtLensBg, pw, ph)
            GlUtils.resizeRenderTarget(rtLensComposite, pw, ph)
            GlUtils.resizeRenderTarget(rtWarped, pw, ph)
            GlUtils.resizeRenderTarget(rtWarped2, pw, ph)
            GlUtils.resizeRenderTarget(rtScratch, pw, ph)
            GlUtils.clearAndResizeTexture(normalContentTex, pw, ph)
            GlUtils.clearAndResizeTexture(selectedContentTex, pw, ph)
            contentRenderer.resetRegions()
            backdropDirty = true
            fboBaseDirty = true
            lastNormalKey = ""
            lastSelectedKey = ""
            lastPlatterKey = ""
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
                    val dx = (pw - dw) * 0.5f
                    val dy = (ph - dh) * 0.5f
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (0.8f * 255f).roundToInt() }
                    canvas.drawBitmap(img, null, RectF(dx, dy, dx + dw, dy + dh), paint)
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
        fboBaseDirty = true
        lastPlatterKey = ""
        lastDirtyRect = null
        backdropDirty = false
    }

    private fun applyGlassUniforms(
        prog: GlProgram,
        p: GlassBackgroundUniforms,
        vw: Float,
        vh: Float,
        cx: Float,
        cy: Float,
        hw: Float,
        hh: Float,
        radius: Float,
        ovalization: Float,
        opacity: Float
    ) {
        GLES30.glUseProgram(prog.program)
        GLES30.glUniform2f(prog.loc("uViewportSize"), vw, vh)
        GLES30.glUniform2f(prog.loc("uCenter"), cx, cy)
        GLES30.glUniform2f(prog.loc("uHalfSize"), hw, hh)
        GLES30.glUniform1f(prog.loc("uCornerRadius"), radius)
        GLES30.glUniform1f(prog.loc("uOvalization"), ovalization)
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

    private fun applyHighlightUniforms(
        vw: Float, vh: Float, cx: Float, cy: Float, hw: Float, hh: Float,
        radius: Float, ovalization: Float, spread: Float, opacity: Float, backdropTex: Int
    ) {
        GLES30.glUseProgram(progHighlight.program)
        GLES30.glUniform2f(progHighlight.loc("uViewportSize"), vw, vh)
        GLES30.glUniform2f(progHighlight.loc("uCenter"), cx, cy)
        GLES30.glUniform2f(progHighlight.loc("uHalfSize"), hw, hh)
        GLES30.glUniform1f(progHighlight.loc("uCornerRadius"), radius)
        GLES30.glUniform1f(progHighlight.loc("uOvalization"), ovalization)
        GLES30.glUniform1f(progHighlight.loc("uHighlightSpread"), spread)
        GLES30.glUniform1f(progHighlight.loc("uOpacity"), opacity)
        GLES30.glUniform4f(
            progHighlight.loc("uColorRow0"),
            HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f
        )
        GLES30.glUniform4f(
            progHighlight.loc("uColorRow1"),
            HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f
        )
        GLES30.glUniform4f(
            progHighlight.loc("uColorRow2"),
            HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f
        )
        GLES30.glUniform1f(progHighlight.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropTex)
        GLES30.glUniform1i(progHighlight.loc("uBackdrop"), 0)
    }

    private fun drawGlowPass(
        platterCenterX: Float, platterCenterY: Float,
        platterW: Float, platterH: Float, platterRadius: Float,
        matrix: DoubleArray, opacity: Float, localized: Boolean,
        glowCenterX: Float, glowCenterY: Float, glowExtentX: Float, glowExtentY: Float,
        dirtyRect: PixelRect
    ) {
        if (opacity <= 0.001f) return
        copyFboRect(rtPlatter.fbo, rtScratch.fbo, dirtyRect)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
        applyScissor(dirtyRect)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(progGlow.program)
        GLES30.glUniform2f(progGlow.loc("uViewportSize"), width.toFloat(), height.toFloat())
        GLES30.glUniform2f(progGlow.loc("uPlatterCenter"), platterCenterX, platterCenterY)
        GLES30.glUniform2f(progGlow.loc("uPlatterHalfSize"), platterW * 0.5f, platterH * 0.5f)
        GLES30.glUniform1f(progGlow.loc("uPlatterRadius"), platterRadius)
        GLES30.glUniform4f(progGlow.loc("uColorRow0"), matrix[0].toFloat(), matrix[1].toFloat(), matrix[2].toFloat(), matrix[3].toFloat())
        GLES30.glUniform4f(progGlow.loc("uColorRow1"), matrix[5].toFloat(), matrix[6].toFloat(), matrix[7].toFloat(), matrix[8].toFloat())
        GLES30.glUniform4f(progGlow.loc("uColorRow2"), matrix[10].toFloat(), matrix[11].toFloat(), matrix[12].toFloat(), matrix[13].toFloat())
        GLES30.glUniform4f(progGlow.loc("uColorBias"), matrix[4].toFloat(), matrix[9].toFloat(), matrix[14].toFloat(), 0f)
        GLES30.glUniform1f(progGlow.loc("uOpacity"), opacity)
        GLES30.glUniform1i(progGlow.loc("uLocalized"), if (localized) 1 else 0)
        GLES30.glUniform2f(progGlow.loc("uGlowCenter"), glowCenterX, glowCenterY)
        GLES30.glUniform2f(progGlow.loc("uGlowExtent"), glowExtentX, glowExtentY)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
        GLES30.glUniform1i(progGlow.loc("uBackdrop"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, glowCoverageTex)
        GLES30.glUniform1i(progGlow.loc("uCoverage"), 1)
        drawFullscreenQuad()
    }

    private fun applyOverridesToGlass(glass: ResolvedGlass, cfg: TabBarConfig, isLens: Boolean): ResolvedGlass {
        val g = glass.copy()
        if (isLens) {
            g.innerRefractionAmount *= cfg.lens.refractionAmountScale
            g.aberrationAmount *= cfg.lens.aberrationScale
            g.lightingAmount *= cfg.lens.highlightScale
        } else {
            g.blurRadius *= cfg.glass.blurScale
            g.innerRefractionAmount *= cfg.glass.refractionScale
            g.outerRefractionAmount *= cfg.glass.refractionScale
            g.bleedOpacity *= cfg.glass.bleedScale
            g.lightingAmount *= cfg.glass.lightingScale
            g.ringShadowOpacity *= cfg.glass.ringShadowScale
            g.shadowOpacity *= cfg.glass.dropShadowScale
            cfg.glass.faceFillOpacityOverride?.let { g.faceFillOpacity = it }
        }
        return g
    }

    private fun blitToCurrent(texture: Int, opacity: Float = 1f) {
        GLES30.glUseProgram(progBlit.program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(progBlit.loc("uTexture"), 0)
        GLES30.glUniform1f(progBlit.loc("uOpacity"), opacity)
        drawFullscreenQuad()
    }

    private fun copyFbo(srcFbo: Int, dstFbo: Int, pw: Int, ph: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, srcFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, dstFbo)
        GLES30.glBlitFramebuffer(0, 0, pw, ph, 0, 0, pw, ph, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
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

    private fun computeDirtyRect(
        pCx: Double, pCy: Double, pW: Double, pH: Double,
        lCx: Double, lCy: Double, lW: Double, lH: Double,
        dpr: Double, pw: Int, ph: Int
    ): PixelRect {
        val pad = 48.0
        val minX = min(pCx - pW * 0.5, lCx - lW * 0.5) - pad
        val maxX = max(pCx + pW * 0.5, lCx + lW * 0.5) + pad
        val minY = min(pCy - pH * 0.5, lCy - lH * 0.5) - pad
        val maxY = max(pCy + pH * 0.5, lCy + lH * 0.5) + pad
        val x0 = max(0, floor(minX * dpr).toInt())
        val x1 = min(pw, ceil(maxX * dpr).toInt())
        val topY0 = max(0, floor(minY * dpr).toInt())
        val topY1 = min(ph, ceil(maxY * dpr).toInt())
        val glY0 = max(0, ph - topY1)
        val glY1 = min(ph, ph - topY0)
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

    private fun drawFullscreenQuad() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun render(state: TabBarRenderState, config: TabBarConfig) {
        if (width <= 0.0 || height <= 0.0) return

        val backdropMode = config.backdrop.mode
        if (backdropDirty || lastBackdropMode != backdropMode) {
            lastBackdropMode = backdropMode
            updateBackdropTexture(config.backdrop.fit, backdropMode)
        }

        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dark = config.theme == "dark"

        if (fboBaseDirty) {
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glDisable(GLES30.GL_BLEND)
            copyFbo(rtBackdrop.fbo, rtPlatter.fbo, pw, ph)
            GlUtils.buildBinomialMipmap(rtPlatter, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtScene.fbo, pw, ph)
            GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtLensBg.fbo, pw, ph)
            GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtLensComposite.fbo, pw, ph)
            fboBaseDirty = false
        }

        val liftScale = 1.0 + config.itemContent.liftContentScale * clamp(state.expansion, 0.0, 1.0)
        val pfs = state.platterFlex.scale
        val pft = state.platterFlex.translation
        val normalKey = "${state.itemsRevision}|$width|$height|$dpr|${config.layout.height}|" +
            "${"%.2f".format(state.platter.x)}|${"%.2f".format(state.platter.y)}|${"%.2f".format(state.platter.width)}|" +
            "${"%.3f".format(pfs.x)}|${"%.3f".format(pfs.y)}|${"%.2f".format(pft.x)}|${"%.2f".format(pft.y)}"
        if (normalKey != lastNormalKey) {
            val nr = contentRenderer.renderNormal(width, height, dpr, state.items, state.itemCenters, config, pfs)
            GlUtils.uploadBitmapRegionFlipped(normalContentTex, nr.bitmap, nr.x, nr.y, nr.fullH)
            nr.bitmap.recycle()
            lastNormalKey = normalKey
        }
        val selectedKey = "$normalKey|${"%.3f".format(liftScale)}"
        if (selectedKey != lastSelectedKey) {
            val sr = contentRenderer.renderSelected(width, height, dpr, state.items, state.itemCenters, config, liftScale, pfs)
            GlUtils.uploadBitmapRegionFlipped(selectedContentTex, sr.bitmap, sr.x, sr.y, sr.fullH)
            sr.bitmap.recycle()
            lastSelectedKey = selectedKey
        }

        val pf = state.platterFlex
        val pCenterX = state.platter.x + state.platter.width * 0.5 + pf.translation.x * pf.scale.x
        val pCenterY = state.platter.y + state.platter.height * 0.5 + pf.translation.y * pf.scale.y
        val pW = state.platter.width * pf.scale.x
        val pH = state.platter.height * pf.scale.y
        val pRadius = min(pW, pH) * 0.5

        val l = state.lensRect
        val lCenterX = l.x + l.width * 0.5
        val lCenterY = l.y + l.height * 0.5
        val lW = l.width
        val lH = l.height
        val lRadius = min(lW, lH) * 0.5
        val lift = clamp(state.lift, 0.0, 1.0)
        val expansion = clamp(state.expansion, 0.0, 1.0)

        val currDirty = computeDirtyRect(pCenterX, pCenterY, pW, pH, lCenterX, lCenterY, lW, lH, dpr, pw, ph)
        val frameDirty = unionRects(lastDirtyRect, currDirty, pw, ph)

        val effectiveDisplayScale = config.displayScale ?: dpr
        val platterGlassRaw = resolveGlass(
            config.glass.variant,
            SizeD(state.platter.width, state.platter.height),
            config.theme,
            effectiveDisplayScale
        )
        val platterGlass = applyOverridesToGlass(platterGlassRaw, config, false)
        val platterParams = buildGlassBackgroundUniforms(platterGlass, pw.toDouble(), ph.toDouble(), dpr, true)

        val lensGlassRaw = resolveGlass("control", SizeD(lW, lH), config.theme, effectiveDisplayScale)
        val lensGlassLifted = applyOverridesToGlass(lensGlassRaw, config, true)
        val lensGlassInterp = interpolateGlass(identityGlass, lensGlassLifted, lift)
        val lensParams = buildGlassBackgroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr, false)
        val lensFgParams = buildGlassForegroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr)

        // ─── PASS 1: Wallpaper + Platter GlassBackground + Highlight + Glow -> rtPlatter (cached!) ───
        val glow = state.platterGlow
        val glowKey = if (glow != null) {
            val littleKey = glow.little?.let {
                "${"%.3f".format(it.alpha)},${"%.1f".format(it.location.x)},${"%.1f".format(it.location.y)},${"%.2f".format(it.scale)}"
            } ?: ""
            val tailsKey = glow.tails.joinToString(";") { "${"%.2f".format(it.alpha)},${"%.2f".format(it.scale)}" }
            "${"%.3f".format(glow.bigAlpha)}|$littleKey|$tailsKey"
        } else "none"
        val useWhite = WhiteGlass.shouldUseWhiteGlass(backdropMode)
        val platterKey = "${if (useWhite) "W" else "C"}|$backdropMode|${config.theme}|${config.glass.variant}|" +
            "${config.glass.blurScale}|${config.glass.refractionScale}|${config.glass.bleedScale}|" +
            "${config.glass.lightingScale}|${config.glass.ringShadowScale}|${config.glass.dropShadowScale}|" +
            "${config.glass.faceFillOpacityOverride}|${"%.2f".format(pCenterX)}|${"%.2f".format(pCenterY)}|" +
            "${"%.2f".format(pW)}|${"%.2f".format(pH)}|$glowKey"

        if (platterKey != lastPlatterKey) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
            GLES30.glViewport(0, 0, pw, ph)
            applyScissor(frameDirty)
            GLES30.glDisable(GLES30.GL_BLEND)
            blitToCurrent(rtBackdrop.texture, 1f)

            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            if (useWhite) {
                WhiteGlass.draw(
                    prog = progWhiteGlass,
                    width = vw,
                    height = vh,
                    dpr = dpr.toFloat(),
                    items = listOf(WhiteGlassItem(pCenterX.toFloat(), pCenterY.toFloat(), (pW * 0.5).toFloat(), (pH * 0.5).toFloat(), pRadius.toFloat())),
                    dark = dark,
                    clear = config.glass.variant == "clear",
                    shadowY = 8f,
                    shadowSigma = 24f,
                    shadowAlpha = if (dark) 0.18f else 0.12f,
                    sourceTex = rtBackdrop.texture,
                    backdropTex = rtBackdrop.texture,
                    vao = vao
                )
            } else {
                applyGlassUniforms(
                    progGlassBg, platterParams, vw, vh,
                    pCenterX.toFloat(), pCenterY.toFloat(), (pW * 0.5).toFloat(), (pH * 0.5).toFloat(),
                    pRadius.toFloat(), platterGlass.gradientOvalization.toFloat(), 1f
                )
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
                GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
                drawFullscreenQuad()

                copyFboRect(rtPlatter.fbo, rtScratch.fbo, frameDirty)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
                applyScissor(frameDirty)
                applyHighlightUniforms(
                    vw, vh, pCenterX.toFloat(), pCenterY.toFloat(),
                    (pW * 0.5).toFloat(), (pH * 0.5).toFloat(), pRadius.toFloat(),
                    platterGlass.gradientOvalization.toFloat(),
                    platterGlass.highlightSpread.toFloat(), 1f, rtScratch.texture
                )
                drawFullscreenQuad()
            }

            if (glow != null) {
                val pcx0 = state.platter.x + state.platter.width * 0.5
                val pcy0 = state.platter.y + state.platter.height * 0.5
                val littleMatrix = if (dark) littleGlowMatrixDark else littleGlowMatrixLight
                val drawLocalized: (com.glassiphy.tabbar.core.math.GlowLocationOutput?) -> Unit = { item ->
                    if (item != null && item.alpha > 0.001) {
                        val lx = state.platter.x + item.location.x
                        val ly = state.platter.y + item.location.y
                        val gx = pcx0 + (lx - pcx0) * pf.scale.x + pf.translation.x * pf.scale.x
                        val gy = pcy0 + (ly - pcy0) * pf.scale.y + pf.translation.y * pf.scale.y
                        val baseExtent = item.diameter * GLOW_COVERAGE_EXTENT * item.scale
                        drawGlowPass(
                            pCenterX.toFloat(), pCenterY.toFloat(), pW.toFloat(), pH.toFloat(), pRadius.toFloat(),
                            littleMatrix, item.alpha.toFloat(), true,
                            gx.toFloat(), gy.toFloat(),
                            (baseExtent * pf.scale.x).toFloat(), (baseExtent * pf.scale.y).toFloat(),
                            frameDirty
                        )
                    }
                }
                drawGlowPass(
                    pCenterX.toFloat(), pCenterY.toFloat(), pW.toFloat(), pH.toFloat(), pRadius.toFloat(),
                    bigGlowMatrix, glow.bigAlpha.toFloat(), false,
                    pCenterX.toFloat(), pCenterY.toFloat(), 1f, 1f,
                    frameDirty
                )
                for (tail in glow.tails) drawLocalized(tail)
                drawLocalized(glow.little)
            }

            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GlUtils.buildBinomialMipmap(rtPlatter, progDownsample, vao, frameDirty)
            lastPlatterKey = platterKey
        }

        // ─── PASS 2: rtScene = rtPlatter + Normal Tab Row (with DestinationOut cutout) ───
        copyFboRect(rtPlatter.fbo, rtScene.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtScene.fbo)
        applyScissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        val normalBias = if (dark) 0.9375f else -0.25f
        GLES30.glUseProgram(progVibrant.program)
        GLES30.glUniform4f(progVibrant.loc("uColorRow0"), 0.3125f, 0f, 0f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorRow1"), 0f, 0.3125f, 0f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorRow2"), 0f, 0f, 0.3125f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorBias"), normalBias, normalBias, normalBias, 0f)
        GLES30.glUniform1f(progVibrant.loc("uOpacity"), 1f)
        GLES30.glUniform1i(progVibrant.loc("uUseCutout"), 1)
        GLES30.glUniform2f(progVibrant.loc("uViewportSize"), vw, vh)
        GLES30.glUniform2f(progVibrant.loc("uCutoutCenter"), lCenterX.toFloat(), lCenterY.toFloat())
        GLES30.glUniform2f(progVibrant.loc("uCutoutHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
        GLES30.glUniform1f(progVibrant.loc("uCutoutRadius"), lRadius.toFloat())
        GLES30.glUniform1i(progVibrant.loc("uInvertCutout"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
        GLES30.glUniform1i(progVibrant.loc("uBackdrop"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normalContentTex)
        GLES30.glUniform1i(progVibrant.loc("uCoverage"), 1)
        drawFullscreenQuad()

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao, frameDirty)

        // ─── PASS 3A: rtLensBg = rtScene + backgroundWarp (height 36, oval 0.5) ───
        copyFboRect(rtScene.fbo, rtLensBg.fbo, frameDirty)
        val restingOpacity = if (1.0 - lift < 1.0 / 512.0) 0.0 else 1.0 - lift
        if (lift > 1.0 / 512.0) {
            if (config.lens.warpsContentBelow) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensBg.fbo)
                applyScissor(frameDirty)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                GLES30.glUseProgram(progWarp.program)
                GLES30.glUniform2f(progWarp.loc("uViewportSize"), vw, vh)
                GLES30.glUniform2f(progWarp.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
                GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
                GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRadius.toFloat())
                GLES30.glUniform1f(progWarp.loc("uOvalization"), 0.5f)
                GLES30.glUniform1f(progWarp.loc("uMapHeight"), 36f)
                GLES30.glUniform1f(progWarp.loc("uAmount"), (config.lens.backgroundWarpAmount * expansion).toFloat())
                GLES30.glUniform1f(progWarp.loc("uOpacity"), lift.toFloat())
                GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScene.texture)
                GLES30.glUniform1i(progWarp.loc("uSource"), 0)
                drawFullscreenQuad()
                GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            }
            if (restingOpacity == 0.0) {
                GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao, frameDirty)
            }
        }

        // ─── PASS 3B: rtLensComposite = rtLensBg + resting + lensGlass + selected + innerShadow ───
        copyFboRect(rtLensBg.fbo, rtLensComposite.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
        applyScissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        if (restingOpacity > 0.0) {
            val rm = if (dark) makeColorMatrixValues(0.87, 1.20, -0.07) else makeColorMatrixValues(1.13, 1.20, -0.20)
            val blurSigma = config.lens.restingBlurRadius * dpr * 2.0
            val blurLod = (0.5 * ln(max(1.0, 1.0 + (12.0 / 11.0) * blurSigma * blurSigma)) / ln(2.0)).toFloat()
            GLES30.glUseProgram(progResting.program)
            GLES30.glUniform2f(progResting.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progResting.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progResting.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progResting.loc("uCornerRadius"), lRadius.toFloat())
            GLES30.glUniform1f(progResting.loc("uOpacity"), restingOpacity.toFloat())
            GLES30.glUniform1f(progResting.loc("uBlurLod"), blurLod)
            GLES30.glUniform4f(progResting.loc("uColorRow0"), rm[0].toFloat(), rm[1].toFloat(), rm[2].toFloat(), rm[3].toFloat())
            GLES30.glUniform4f(progResting.loc("uColorRow1"), rm[5].toFloat(), rm[6].toFloat(), rm[7].toFloat(), rm[8].toFloat())
            GLES30.glUniform4f(progResting.loc("uColorRow2"), rm[10].toFloat(), rm[11].toFloat(), rm[12].toFloat(), rm[13].toFloat())
            GLES30.glUniform4f(progResting.loc("uColorBias"), rm[4].toFloat(), rm[9].toFloat(), rm[14].toFloat(), 0f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
            GLES30.glUniform1i(progResting.loc("uSource"), 0)
            drawFullscreenQuad()
        }

        if (lift > 1.0 / 512.0) {
            if (restingOpacity > 0.0) {
                copyFboRect(rtLensComposite.fbo, rtLensBg.fbo, frameDirty)
                GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao, frameDirty)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
                GLES30.glViewport(0, 0, pw, ph)
                applyScissor(frameDirty)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            }
            applyGlassUniforms(
                progGlassBg, lensParams, vw, vh,
                lCenterX.toFloat(), lCenterY.toFloat(), (lW * 0.5).toFloat(), (lH * 0.5).toFloat(),
                lRadius.toFloat(), 0f, 1f
            )
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensBg.texture)
            GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
            drawFullscreenQuad()
        }

        val selMat = resolveAdaptiveColor(config.tintColor, config.theme)
        val drawSelectedVibrant: (Int) -> Unit = { targetFbo ->
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            applyScissor(frameDirty)
            GLES30.glUseProgram(progVibrant.program)
            GLES30.glUniform4f(progVibrant.loc("uColorRow0"), selMat[0].toFloat(), selMat[1].toFloat(), selMat[2].toFloat(), selMat[3].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorRow1"), selMat[5].toFloat(), selMat[6].toFloat(), selMat[7].toFloat(), selMat[8].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorRow2"), selMat[10].toFloat(), selMat[11].toFloat(), selMat[12].toFloat(), selMat[13].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorBias"), selMat[4].toFloat(), selMat[9].toFloat(), selMat[14].toFloat(), 0f)
            GLES30.glUniform1f(progVibrant.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progVibrant.loc("uUseCutout"), 1)
            GLES30.glUniform2f(progVibrant.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progVibrant.loc("uCutoutCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progVibrant.loc("uCutoutHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progVibrant.loc("uCutoutRadius"), lRadius.toFloat())
            GLES30.glUniform1i(progVibrant.loc("uInvertCutout"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
            GLES30.glUniform1i(progVibrant.loc("uBackdrop"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, selectedContentTex)
            GLES30.glUniform1i(progVibrant.loc("uCoverage"), 1)
            drawFullscreenQuad()
        }

        if (lift > 1.0 / 512.0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
            applyScissor(frameDirty)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            drawSelectedVibrant(rtWarped.fbo)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped2.fbo)
            applyScissor(frameDirty)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRadius.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0.5f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), 11.2f)
            GLES30.glUniform1f(progWarp.loc("uAmount"), (config.lens.contentDisplacementAmount * lift).toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtWarped.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            drawFullscreenQuad()

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
            applyScissor(frameDirty)
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRadius.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), max(lensGlassLifted.contentLensingHeight, 0.1).toFloat())
            GLES30.glUniform1f(progWarp.loc("uAmount"), lensGlassInterp.contentLensingAmount.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtWarped2.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            drawFullscreenQuad()

            GLES30.glUseProgram(progInnerShadow.program)
            GLES30.glUniform2f(progInnerShadow.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progInnerShadow.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progInnerShadow.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uCornerRadius"), lRadius.toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uShadowRadius"), (config.lens.innerShadowRadius * lift).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uShadowOffsetY"), (config.lens.innerShadowOffsetY * lift).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uOpacity"), (config.lens.innerShadowOpacity * lift).toFloat())
            drawFullscreenQuad()
        } else {
            drawSelectedVibrant(rtLensComposite.fbo)
        }

        // ─── PASS 4: Draw rtLensComposite to screen ───
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_BLEND)
        blitToCurrent(rtLensComposite.texture, 1f)

        // ─── PASS 5: Lifted Lens GlassForeground (5-tap spectral dispersion) + 4-lobe Highlight ───
        if (lift > 1.0 / 512.0) {
            applyScissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            GLES30.glUseProgram(progGlassFg.program)
            GLES30.glUniform2f(progGlassFg.loc("uViewportSize"), vw, vh)
            GLES30.glUniform2f(progGlassFg.loc("uCenter"), lCenterX.toFloat(), lCenterY.toFloat())
            GLES30.glUniform2f(progGlassFg.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progGlassFg.loc("uCornerRadius"), lRadius.toFloat())
            GLES30.glUniform1f(progGlassFg.loc("uOpacity"), 1f)
            GLES30.glUniform4fv(progGlassFg.loc("uUvMatrix"), 1, lensFgParams.uvMatrix, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uRefraction"), 1, lensFgParams.refraction, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDispersion"), 1, lensFgParams.dispersion, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDirections"), 1, lensFgParams.directions, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uEdgeFade"), 1, lensFgParams.edgeFade, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensComposite.texture)
            GLES30.glUniform1i(progGlassFg.loc("uSource"), 0)
            drawFullscreenQuad()

            applyHighlightUniforms(
                vw, vh, lCenterX.toFloat(), lCenterY.toFloat(),
                (lW * 0.5).toFloat(), (lH * 0.5).toFloat(), lRadius.toFloat(),
                0f, lensGlassLifted.highlightSpread.toFloat(), lift.toFloat(),
                rtLensComposite.texture
            )
            drawFullscreenQuad()
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        lastDirtyRect = currDirty
    }
}
