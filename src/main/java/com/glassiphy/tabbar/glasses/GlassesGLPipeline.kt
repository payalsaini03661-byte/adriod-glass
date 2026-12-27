package com.glassiphy.tabbar.glasses

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.opengl.GLES30
import android.os.Build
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
import com.glassiphy.tabbar.core.glass.buildGlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.resolveGlass
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.shaders.MAX_GLASS_GROUP_PLATTERS
import com.glassiphy.tabbar.core.shaders.Shaders
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1:1 OpenGL ES 3.0 compositor for liquid-glass/glasses/ (cards & merging pill buttons).
 * Caches static cards into rtStatic and merges Regular A + Regular B pills with sdfUnion().
 */
class GlassesGLPipeline {
    private var vao = 0
    private lateinit var progBlit: GlProgram
    private lateinit var progGlassBg: GlProgram
    private lateinit var progHighlight: GlProgram
    private lateinit var progGroupBg: GlProgram
    private lateinit var progGroupHl: GlProgram
    private lateinit var progWhiteGlass: GlProgram
    private lateinit var progGlow: GlProgram
    private lateinit var progDownsample: GlProgram

    private lateinit var rtBackdrop: RenderTarget
    private lateinit var rtStatic: RenderTarget
    private lateinit var rtSurface: RenderTarget
    private lateinit var rtScratch: RenderTarget

    private var glowCoverageTex = 0
    private val bigGlowMatrix = Glow.makeBigGlowMatrix()
    private val littleGlowMatrixDark = Glow.makeLittleGlowMatrix(true)
    private val littleGlowMatrixLight = Glow.makeLittleGlowMatrix(false)
    private var overlayTex = 0

    private var backdropBitmap: Bitmap? = null
    @Volatile var backdropDirty = true
    private var staticDirty = true
    private var lastBackdropMode: String? = null
    private var lastOverlayKey = ""
    private var lastStaticKey = ""
    private var lastDirtyRect: PixelRect? = null

    private val rectBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS * 4)
    private val radiiBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    private var width = 0.0
    private var height = 0.0
    private var dpr = 1.0

    fun initGL() {
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        GLES30.glBindVertexArray(vao)

        progBlit = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BLIT_FRAG_GLSL, "blit")
        progGlassBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_BACKGROUND_FRAG_GLSL, "glassBg")
        progHighlight = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.SDF_HIGHLIGHT_FRAG_GLSL, "sdfHighlight")
        progGroupBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_BG_FRAG_GLSL, "groupBg")
        progGroupHl = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_HIGHLIGHT_FRAG_GLSL, "groupHl")
        progWhiteGlass = WhiteGlass.createProgram("glassesWhiteGlass")
        progGlow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.FLEX_GLOW_FRAG_GLSL, "flexGlow")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "downsample")

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtStatic = GlUtils.createRenderTarget(2, 2, false)
        rtSurface = GlUtils.createRenderTarget(2, 2, false)
        rtScratch = GlUtils.createRenderTarget(2, 2, false)

        glowCoverageTex = Glow.createGlowCoverageTexture()
        overlayTex = GlUtils.createEmptyTexture(2, 2)

        backdropDirty = true
        staticDirty = true
        lastOverlayKey = ""
        lastStaticKey = ""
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
        staticDirty = true
        lastOverlayKey = ""
        lastStaticKey = ""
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
            GlUtils.resizeRenderTarget(rtStatic, pw, ph)
            GlUtils.resizeRenderTarget(rtSurface, pw, ph)
            GlUtils.resizeRenderTarget(rtScratch, pw, ph)
            GlUtils.clearAndResizeTexture(overlayTex, pw, ph)
            backdropDirty = true
            staticDirty = true
            lastOverlayKey = ""
            lastStaticKey = ""
            lastDirtyRect = null
        }
    }

    private fun updateBackdrop(fit: String, mode: String) {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        when (mode) {
            "dark" -> canvas.drawColor(Color.BLACK)
            "light", "white" -> canvas.drawColor(Color.rgb(0xEC, 0xEB, 0xE7))
            else -> {
                val img = backdropBitmap
                if (img != null && !img.isRecycled && img.width > 0 && img.height > 0) {
                    canvas.drawColor(Color.rgb(0x0C, 0x0F, 0x14))
                    val scale = if (fit == "contain") {
                        min(pw.toFloat() / img.width, ph.toFloat() / img.height)
                    } else {
                        max(pw.toFloat() / img.width, ph.toFloat() / img.height)
                    }
                    val dw = img.width * scale
                    val dh = img.height * scale
                    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (0.8f * 255f).roundToInt() }
                    canvas.drawBitmap(img, null, RectF((pw - dw) * 0.5f, (ph - dh) * 0.5f, (pw + dw) * 0.5f, (ph + dh) * 0.5f), p)
                } else {
                    val p = Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, pw.toFloat(), ph.toFloat(),
                            intArrayOf(Color.rgb(0x10, 0x14, 0x1B), Color.rgb(0x1D, 0x27, 0x35), Color.rgb(0x09, 0x0C, 0x10)),
                            floatArrayOf(0f, 0.5f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawRect(0f, 0f, pw.toFloat(), ph.toFloat(), p)
                }
            }
        }
        GlUtils.uploadFullBitmapFlipped(rtBackdrop.texture, bmp)
        bmp.recycle()
        GlUtils.buildBinomialMipmap(rtBackdrop, progDownsample, vao)
        backdropDirty = false
        staticDirty = true
        lastStaticKey = ""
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

    private fun itemDirtyRect(item: GlassRenderItem, padPt: Double = 40.0): PixelRect {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val x0 = max(0, floor((item.cx - item.drawW * 0.5 - padPt) * dpr).toInt())
        val x1 = min(pw, ceil((item.cx + item.drawW * 0.5 + padPt) * dpr).toInt())
        val glY0 = max(0, ph - ceil((item.cy + item.drawH * 0.5 + padPt) * dpr).toInt())
        val glY1 = min(ph, ph - floor((item.cy - item.drawH * 0.5 - padPt) * dpr).toInt())
        return PixelRect(x0, glY0, max(1, x1 - x0), max(1, glY1 - glY0))
    }

    private fun unionRects(a: PixelRect?, b: PixelRect): PixelRect {
        if (a == null) return b
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val x0 = max(0, min(a.x, b.x))
        val y0 = max(0, min(a.y, b.y))
        val x1 = min(pw, max(a.x + a.w, b.x + b.w))
        val y1 = min(ph, max(a.y + a.h, b.y + b.h))
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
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

    private fun bindGlassParams(prog: GlProgram, p: GlassBackgroundUniforms, ovalization: Float) {
        GLES30.glUniform2f(prog.loc("uViewportSize"), width.toFloat(), height.toFloat())
        GLES30.glUniform1f(prog.loc("uOvalization"), ovalization)
        GLES30.glUniform1f(prog.loc("uOpacity"), 1f)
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

    private fun drawGlow(item: GlassRenderItem, dark: Boolean, targetFbo: Int, box: PixelRect) {
        val glow = item.glow ?: return
        val lm = if (dark) littleGlowMatrixDark else littleGlowMatrixLight
        fun pass(mat: DoubleArray, opacity: Double, loc: Boolean, gx: Double, gy: Double, ex: Double, ey: Double) {
            if (opacity <= 0.001) return
            copyFboRect(targetFbo, rtScratch.fbo, box)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            applyScissor(box)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(progGlow.program)
            GLES30.glUniform2f(progGlow.loc("uViewportSize"), width.toFloat(), height.toFloat())
            GLES30.glUniform2f(progGlow.loc("uPlatterCenter"), item.cx.toFloat(), item.cy.toFloat())
            GLES30.glUniform2f(progGlow.loc("uPlatterHalfSize"), (item.drawW * 0.5).toFloat(), (item.drawH * 0.5).toFloat())
            GLES30.glUniform1f(progGlow.loc("uPlatterRadius"), item.drawRadius.toFloat())
            GLES30.glUniform4f(progGlow.loc("uColorRow0"), mat[0].toFloat(), mat[1].toFloat(), mat[2].toFloat(), mat[3].toFloat())
            GLES30.glUniform4f(progGlow.loc("uColorRow1"), mat[5].toFloat(), mat[6].toFloat(), mat[7].toFloat(), mat[8].toFloat())
            GLES30.glUniform4f(progGlow.loc("uColorRow2"), mat[10].toFloat(), mat[11].toFloat(), mat[12].toFloat(), mat[13].toFloat())
            GLES30.glUniform4f(progGlow.loc("uColorBias"), mat[4].toFloat(), mat[9].toFloat(), mat[14].toFloat(), 0f)
            GLES30.glUniform1f(progGlow.loc("uOpacity"), opacity.toFloat())
            GLES30.glUniform1i(progGlow.loc("uLocalized"), if (loc) 1 else 0)
            GLES30.glUniform2f(progGlow.loc("uGlowCenter"), gx.toFloat(), gy.toFloat())
            GLES30.glUniform2f(progGlow.loc("uGlowExtent"), ex.toFloat(), ey.toFloat())
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
            GLES30.glUniform1i(progGlow.loc("uBackdrop"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, glowCoverageTex)
            GLES30.glUniform1i(progGlow.loc("uCoverage"), 1)
            drawQuad()
        }
        pass(bigGlowMatrix, glow.bigAlpha, false, item.cx, item.cy, 1.0, 1.0)
        val cx0 = item.x + item.width * 0.5
        val cy0 = item.y + item.height * 0.5
        fun drawLoc(loc: com.glassiphy.tabbar.core.math.GlowLocationOutput?) {
            if (loc == null || loc.alpha <= 0.001) return
            val lx = item.x + loc.location.x
            val ly = item.y + loc.location.y
            val gx = cx0 + (lx - cx0) * item.flex.scale.x + item.flex.translation.x * item.flex.scale.x
            val gy = cy0 + (ly - cy0) * item.flex.scale.y + item.flex.translation.y * item.flex.scale.y
            val ext = loc.diameter * GLOW_COVERAGE_EXTENT * loc.scale
            pass(lm, loc.alpha, true, gx, gy, ext * item.flex.scale.x, ext * item.flex.scale.y)
        }
        for (tl in glow.tails) drawLoc(tl)
        drawLoc(glow.little)
    }

    private fun drawSingleGlass(item: GlassRenderItem, config: GlassesConfig, dark: Boolean, targetFbo: Int) {
        val rect = itemDirtyRect(item)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        applyScissor(rect)

        if (WhiteGlass.shouldUseWhiteGlass(config.backdrop.mode)) {
            val shorter = min(item.drawW, item.drawH)
            val panel = max(0.0, min(1.0, (shorter - 64.0) / 96.0))
            WhiteGlass.draw(
                prog = progWhiteGlass, width = width.toFloat(), height = height.toFloat(), dpr = dpr.toFloat(),
                items = listOf(WhiteGlassItem(item.cx.toFloat(), item.cy.toFloat(), (item.drawW * 0.5).toFloat(), (item.drawH * 0.5).toFloat(), item.drawRadius.toFloat())),
                dark = dark, clear = item.variant == "clear",
                shadowY = (7.0 + panel).toFloat(),
                shadowSigma = (2.2 + (12.0 - 2.2) * panel).toFloat(),
                shadowAlpha = (if (dark) 0.24 else 0.012 + (0.06 - 0.012) * panel).toFloat(),
                sourceTex = rtBackdrop.texture, backdropTex = rtBackdrop.texture, vao = vao
            )
            drawGlow(item, dark, targetFbo, rect)
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            return
        }

        val effScale = config.displayScale ?: dpr
        val glass = resolveGlass(item.variant, SizeD(item.width, item.height), config.theme, effScale)
        val params = buildGlassBackgroundUniforms(glass, rtBackdrop.width.toDouble(), rtBackdrop.height.toDouble(), dpr, true)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(progGlassBg.program)
        bindGlassParams(progGlassBg, params, glass.gradientOvalization.toFloat())
        GLES30.glUniform2f(progGlassBg.loc("uCenter"), item.cx.toFloat(), item.cy.toFloat())
        GLES30.glUniform2f(progGlassBg.loc("uHalfSize"), (item.drawW * 0.5).toFloat(), (item.drawH * 0.5).toFloat())
        GLES30.glUniform1f(progGlassBg.loc("uCornerRadius"), item.drawRadius.toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
        GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
        drawQuad()

        copyFboRect(targetFbo, rtScratch.fbo, rect)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        applyScissor(rect)
        GLES30.glUseProgram(progHighlight.program)
        GLES30.glUniform2f(progHighlight.loc("uViewportSize"), width.toFloat(), height.toFloat())
        GLES30.glUniform2f(progHighlight.loc("uCenter"), item.cx.toFloat(), item.cy.toFloat())
        GLES30.glUniform2f(progHighlight.loc("uHalfSize"), (item.drawW * 0.5).toFloat(), (item.drawH * 0.5).toFloat())
        GLES30.glUniform1f(progHighlight.loc("uCornerRadius"), item.drawRadius.toFloat())
        GLES30.glUniform1f(progHighlight.loc("uOvalization"), glass.gradientOvalization.toFloat())
        GLES30.glUniform1f(progHighlight.loc("uHighlightSpread"), glass.highlightSpread.toFloat())
        GLES30.glUniform1f(progHighlight.loc("uOpacity"), 1f)
        GLES30.glUniform4f(progHighlight.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
        GLES30.glUniform4f(progHighlight.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
        GLES30.glUniform4f(progHighlight.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
        GLES30.glUniform1f(progHighlight.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
        GLES30.glUniform1i(progHighlight.loc("uBackdrop"), 0)
        drawQuad()

        drawGlow(item, dark, targetFbo, rect)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun drawMergedGlassGroup(items: List<GlassRenderItem>, variant: String, smoothness: Double, config: GlassesConfig, dark: Boolean, targetFbo: Int) {
        if (items.isEmpty()) return
        val count = min(MAX_GLASS_GROUP_PLATTERS, items.size)
        var groupRect: PixelRect? = null
        val whiteItems = ArrayList<WhiteGlassItem>()
        rectBuf.fill(0f); radiiBuf.fill(0f)
        for (i in 0 until count) {
            val p = items[i]
            rectBuf[i * 4 + 0] = p.cx.toFloat()
            rectBuf[i * 4 + 1] = p.cy.toFloat()
            rectBuf[i * 4 + 2] = (p.drawW * 0.5).toFloat()
            rectBuf[i * 4 + 3] = (p.drawH * 0.5).toFloat()
            radiiBuf[i] = p.drawRadius.toFloat()
            whiteItems.add(WhiteGlassItem(rectBuf[i * 4 + 0], rectBuf[i * 4 + 1], rectBuf[i * 4 + 2], rectBuf[i * 4 + 3], radiiBuf[i]))
            groupRect = unionRects(groupRect, itemDirtyRect(p, 48.0))
        }
        val box = groupRect ?: return

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        applyScissor(box)
        if (WhiteGlass.shouldUseWhiteGlass(config.backdrop.mode)) {
            WhiteGlass.draw(
                prog = progWhiteGlass, width = width.toFloat(), height = height.toFloat(), dpr = dpr.toFloat(),
                items = whiteItems, smoothness = smoothness.toFloat(), dark = dark,
                clear = variant == "clear", shadowY = 7f, shadowSigma = 2.2f,
                shadowAlpha = if (dark) 0.24f else 0.012f,
                sourceTex = rtBackdrop.texture, backdropTex = rtBackdrop.texture, vao = vao
            )
            for (i in 0 until count) drawGlow(items[i], dark, targetFbo, itemDirtyRect(items[i]))
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            return
        }

        val effScale = config.displayScale ?: dpr
        val ref = items[0]
        val glass = resolveGlass(variant, SizeD(ref.width, ref.height), config.theme, effScale)
        val params = buildGlassBackgroundUniforms(glass, rtBackdrop.width.toDouble(), rtBackdrop.height.toDouble(), dpr, true)

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(progGroupBg.program)
        bindGlassParams(progGroupBg, params, glass.gradientOvalization.toFloat())
        GLES30.glUniform1i(progGroupBg.loc("uCount"), count)
        GLES30.glUniform4fv(progGroupBg.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
        GLES30.glUniform1fv(progGroupBg.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
        GLES30.glUniform1f(progGroupBg.loc("uSmoothness"), smoothness.toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
        GLES30.glUniform1i(progGroupBg.loc("uSource"), 0)
        drawQuad()

        copyFboRect(targetFbo, rtScratch.fbo, box)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        applyScissor(box)
        GLES30.glUseProgram(progGroupHl.program)
        GLES30.glUniform2f(progGroupHl.loc("uViewportSize"), width.toFloat(), height.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uOvalization"), glass.gradientOvalization.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uHighlightSpread"), glass.highlightSpread.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uOpacity"), 1f)
        GLES30.glUniform1i(progGroupHl.loc("uCount"), count)
        GLES30.glUniform4fv(progGroupHl.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
        GLES30.glUniform1fv(progGroupHl.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
        GLES30.glUniform1f(progGroupHl.loc("uSmoothness"), smoothness.toFloat())
        GLES30.glUniform4f(progGroupHl.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
        GLES30.glUniform4f(progGroupHl.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
        GLES30.glUniform4f(progGroupHl.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
        GLES30.glUniform1f(progGroupHl.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
        GLES30.glUniform1i(progGroupHl.loc("uBackdrop"), 0)
        drawQuad()

        for (i in 0 until count) drawGlow(items[i], dark, targetFbo, itemDirtyRect(items[i]))
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    private fun renderOverlay(state: GlassesRenderState, config: GlassesConfig) {
        val all = state.cards + state.buttons
        if (all.isEmpty()) return
        val key = "${config.theme}|$width|$height|$dpr|" + all.joinToString("|") {
            "${it.id}:${"%.1f".format(it.cx)},${"%.1f".format(it.cy)},${"%.3f".format(it.flex.scale.x)},${"%.3f".format(it.flex.scale.y)}"
        }
        if (key == lastOverlayKey) return
        lastOverlayKey = key

        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val fgColor = if (dark) Color.argb(245, 255, 255, 255) else Color.argb(230, 0, 0, 0)

        val minTopPt = max(0.0, all.minOf { it.cy - it.drawH * 0.5 } - 40.0)
        val maxBotPt = min(height, all.maxOf { it.cy + it.drawH * 0.5 } + 48.0)
        val topPx = max(0, floor(minTopPt * dpr).toInt())
        val botPx = min(ph, ceil(maxBotPt * dpr).toInt())
        val stripH = max(1, botPx - topPx)

        val bmp = Bitmap.createBitmap(pw, stripH, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(true)
        bmp.isPremultiplied = true
        val canvas = Canvas(bmp)
        canvas.save()
        canvas.translate(0f, -topPx.toFloat())
        canvas.scale(dpr.toFloat(), dpr.toFloat())

        textPaint.color = fgColor
        textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, 600, false)
        } else Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        for (item in all) {
            canvas.save()
            canvas.translate(item.cx.toFloat(), item.cy.toFloat())
            canvas.scale(item.flex.scale.x.toFloat(), item.flex.scale.y.toFloat())
            textPaint.textSize = if (item.kind == "card") config.typography.titleSize else config.typography.buttonSize
            val fm = textPaint.fontMetrics
            val baseOffset = -(fm.ascent + fm.descent) * 0.5f
            canvas.drawText(item.text, 0f, baseOffset + 0.5f, textPaint)
            canvas.restore()
        }
        canvas.restore()
        GlUtils.uploadBitmapRegionFlipped(overlayTex, bmp, 0, topPx, ph)
        bmp.recycle()
    }

    fun render(state: GlassesRenderState, config: GlassesConfig) {
        if (width <= 0.0 || height <= 0.0 || state.cards.isEmpty()) return
        val mode = config.backdrop.mode
        if (backdropDirty || lastBackdropMode != mode) {
            lastBackdropMode = mode
            updateBackdrop(config.backdrop.fit, mode)
        }

        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val firstCard = state.cards[0]
        val staticKey = "$mode|${config.theme}|$width|$height|$dpr|${firstCard.x},${firstCard.y}"
        if (staticDirty || staticKey != lastStaticKey) {
            lastStaticKey = staticKey
            staticDirty = false
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtStatic.fbo)
            GLES30.glViewport(0, 0, pw, ph)
            GLES30.glDisable(GLES30.GL_BLEND)
            blit(rtBackdrop.texture, 1f)
            for (c in state.cards.filter { !it.interactive }) {
                drawSingleGlass(c, config, dark, rtStatic.fbo)
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            copyFboRect(rtStatic.fbo, rtSurface.fbo, PixelRect(0, 0, pw, ph))
            lastDirtyRect = null
        }

        val dynCards = state.cards.filter { it.interactive }
        val regularPills = state.buttons.filter { it.group == "regular" }
        val clearPills = state.buttons.filter { it.group != "regular" }
        var currDirty: PixelRect? = null
        for (it in dynCards + state.buttons) currDirty = unionRects(currDirty, itemDirtyRect(it, 48.0))
        val frameDirty = currDirty?.let { unionRects(lastDirtyRect, it) } ?: PixelRect(0, 0, pw, ph)

        copyFboRect(rtStatic.fbo, rtSurface.fbo, frameDirty)
        for (c in dynCards) drawSingleGlass(c, config, dark, rtSurface.fbo)
        drawMergedGlassGroup(regularPills, "regular", config.layout.smoothness, config, dark, rtSurface.fbo)
        for (b in clearPills) drawSingleGlass(b, config, dark, rtSurface.fbo)
        lastDirtyRect = currDirty

        renderOverlay(state, config)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_BLEND)
        blit(rtSurface.texture, 1f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(overlayTex, 1f)
        GLES30.glDisable(GLES30.GL_BLEND)
    }
}
