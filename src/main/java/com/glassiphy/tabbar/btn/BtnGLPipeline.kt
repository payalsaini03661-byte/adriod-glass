package com.glassiphy.tabbar.btn

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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
import com.glassiphy.tabbar.core.math.GlowOutput
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.shaders.MAX_GLASS_GROUP_PLATTERS
import com.glassiphy.tabbar.core.shaders.Shaders
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1:1 OpenGL ES 3.0 compositor for Morphing Liquid Glass Buttons (btn/).
 * Uses sdfUnion(12 pt) glass group for Download's splitting spinner + ✕ cancel circles.
 */
class BtnGLPipeline {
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
    private lateinit var rtSurface: RenderTarget
    private lateinit var rtScratch: RenderTarget

    private var glowCoverageTex = 0
    private val bigGlowMatrix = Glow.makeBigGlowMatrix()
    private val littleGlowMatrixDark = Glow.makeLittleGlowMatrix(true)
    private val littleGlowMatrixLight = Glow.makeLittleGlowMatrix(false)

    private var overlayTex = 0
    private var backdropBitmap: Bitmap? = null
    @Volatile var backdropDirty = true
    private var lastBackdropKey = ""
    private var lastDirtyRect: PixelRect? = null
    private var lastOverlayTop = -1
    private var lastOverlayBot = -1

    private val rectBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS * 4)
    private val radiiBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)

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
        progWhiteGlass = WhiteGlass.createProgram("btnWhiteGlass")
        progGlow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.FLEX_GLOW_FRAG_GLSL, "flexGlow")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "downsample")

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtSurface = GlUtils.createRenderTarget(2, 2, false)
        rtScratch = GlUtils.createRenderTarget(2, 2, false)

        glowCoverageTex = Glow.createGlowCoverageTexture()
        overlayTex = GlUtils.createEmptyTexture(2, 2)

        backdropDirty = true
        lastBackdropKey = ""
        lastDirtyRect = null
        lastOverlayTop = -1
        lastOverlayBot = -1
        width = 0.0
        height = 0.0
    }

    fun setBackdropBitmap(bitmap: Bitmap?) {
        backdropBitmap = bitmap
        backdropDirty = true
        lastBackdropKey = ""
    }

    fun invalidateCaches() {
        backdropDirty = true
        lastBackdropKey = ""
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
            GlUtils.resizeRenderTarget(rtSurface, pw, ph)
            GlUtils.resizeRenderTarget(rtScratch, pw, ph)
            GlUtils.clearAndResizeTexture(overlayTex, pw, ph)
            backdropDirty = true
            lastBackdropKey = ""
            lastDirtyRect = null
            lastOverlayTop = -1
            lastOverlayBot = -1
        }
    }

    private fun updateBackdrop(config: BtnConfig): Boolean {
        val key = "${config.backdrop.mode}|${config.theme}|$width|$height|$dpr|${backdropBitmap != null}"
        if (!backdropDirty && key == lastBackdropKey) return false
        lastBackdropKey = key

        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        when (config.backdrop.mode) {
            "dark" -> canvas.drawColor(Color.BLACK)
            "light", "white" -> canvas.drawColor(Color.rgb(0xEC, 0xEB, 0xE7))
            else -> {
                val img = backdropBitmap
                if (img != null && !img.isRecycled && img.width > 0 && img.height > 0) {
                    canvas.drawColor(Color.rgb(0x0E, 0x11, 0x16))
                    val scale = max(pw.toFloat() / img.width, ph.toFloat() / img.height)
                    val dw = img.width * scale
                    val dh = img.height * scale
                    val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (0.8f * 255f).roundToInt() }
                    canvas.drawBitmap(img, null, RectF((pw - dw) * 0.5f, (ph - dh) * 0.5f, (pw + dw) * 0.5f, (ph + dh) * 0.5f), p)
                } else {
                    val p = Paint().apply {
                        shader = LinearGradient(
                            0f, 0f, pw.toFloat(), ph.toFloat(),
                            intArrayOf(Color.rgb(0x0F, 0x3F, 0x4A), Color.rgb(0x11, 0x5E, 0x63), Color.rgb(0x08, 0x2C, 0x36)),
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
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        copyFboRect(rtBackdrop.fbo, rtSurface.fbo, PixelRect(0, 0, pw, ph))
        backdropDirty = false
        lastDirtyRect = null
        return true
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

    private fun shapeDirtyRect(cx: Double, cy: Double, drawW: Double, drawH: Double, pad: Double = 42.0): PixelRect {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val x0 = max(0, floor((cx - drawW * 0.5 - pad) * dpr).toInt())
        val x1 = min(pw, ceil((cx + drawW * 0.5 + pad) * dpr).toInt())
        val y0 = max(0, ph - ceil((cy + drawH * 0.5 + pad) * dpr).toInt())
        val y1 = min(ph, ph - floor((cy - drawH * 0.5 - pad) * dpr).toInt())
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    private fun itemDirtyRect(b: RenderButtonState): PixelRect {
        var r = shapeDirtyRect(b.cx, b.cy, b.drawW, b.drawH)
        b.cancel?.let { r = unionRects(r, shapeDirtyRect(it.cx, it.cy, it.drawW, it.drawH)) }
        return r
    }

    private fun drawSpinner(canvas: Canvas, step: Int, alpha: Double, rgb: Int, config: BtnConfig) {
        if (alpha <= 0.01) return
        val sp = config.spinner
        val isLarge = sp.style == "large"
        val outerRadius = (if (isLarge) 35f else 20f) * 0.5f
        val spokeThickness = if (isLarge) 5f else 2.5f
        val spokeLength = if (isLarge) 12f else 6.5f
        val radialCenter = outerRadius - spokeLength * 0.5f
        val hw = spokeLength * 0.5f
        val hh = spokeThickness * 0.5f
        val r = Color.red(rgb); val g = Color.green(rgb); val b = Color.blue(rgb)

        shapePaint.style = Paint.Style.FILL
        shapePaint.maskFilter = null
        for (cw in 0 until 8) {
            val dir = SPINNER_DIRECTIONS[cw]
            val spokeStep = (step + 16 - 2 * cw) % 16
            val a = (sp.stepAlphaTable[spokeStep] * sp.spokeBlendAlpha * alpha * 255.0).roundToInt().coerceIn(0, 255)
            shapePaint.color = Color.argb(a, r, g, b)
            canvas.save()
            canvas.translate(radialCenter * dir[0], radialCenter * dir[1])
            canvas.rotate((atan2(dir[1], dir[0]) * 180.0 / PI).toFloat())
            canvas.drawRoundRect(-hw, -hh, hw, hh, hh, hh, shapePaint)
            canvas.restore()
        }
    }

    private fun drawBlurredText(canvas: Canvas, text: String, layer: LayerAppearance, rgb: Int, config: BtnConfig) {
        if (text.isEmpty() || layer.opacity <= 0.01) return
        val blurPx = min(4.5, layer.blur * 0.42).toFloat()
        val a = (0.96 * layer.opacity * 255.0).roundToInt().coerceIn(0, 255)
        textPaint.color = Color.argb(a, Color.red(rgb), Color.green(rgb), Color.blue(rgb))
        textPaint.textSize = config.typography.buttonSize
        textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, config.typography.buttonWeight, false)
        } else Typeface.DEFAULT
        textPaint.maskFilter = if (blurPx > 0.2f) BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL) else null
        val fm = textPaint.fontMetrics
        val baseOffset = -(fm.ascent + fm.descent) * 0.5f
        canvas.drawText(text, 0f, baseOffset + 0.5f, textPaint)
        textPaint.maskFilter = null
    }

    private fun renderOverlay(buttons: List<RenderButtonState>, config: BtnConfig) {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val fgColor = if (dark) Color.WHITE else Color.BLACK

        val minTop = max(0.0, buttons.minOf { it.cy - it.drawH * 0.5 } - 42.0)
        val maxBot = min(height, buttons.maxOf { it.cy + it.drawH * 0.5 } + 42.0)
        val curTop = max(0, floor(minTop * dpr).toInt())
        val curBot = min(ph, ceil(maxBot * dpr).toInt())
        val topPx = if (lastOverlayTop >= 0) min(lastOverlayTop, curTop) else curTop
        val botPx = if (lastOverlayBot >= 0) max(lastOverlayBot, curBot) else curBot
        val stripH = max(1, botPx - topPx)
        lastOverlayTop = curTop
        lastOverlayBot = curBot

        val bmp = Bitmap.createBitmap(pw, stripH, Bitmap.Config.ARGB_8888)
        bmp.setHasAlpha(true)
        bmp.isPremultiplied = true
        val canvas = Canvas(bmp)
        canvas.save()
        canvas.translate(0f, -topPx.toFloat())
        canvas.scale(dpr.toFloat(), dpr.toFloat())

        val clipPath = Path()
        for (b in buttons) {
            canvas.save()
            canvas.translate(b.cx.toFloat(), b.cy.toFloat())
            canvas.scale(b.flex.scale.x.toFloat(), b.flex.scale.y.toFloat())
            clipPath.reset()
            val hw = (b.width * 0.5).toFloat()
            val hh = (b.height * 0.5).toFloat()
            val r = min(hw, hh)
            clipPath.addRoundRect(-hw, -hh, hw, hh, r, r, Path.Direction.CW)
            canvas.clipPath(clipPath)

            drawBlurredText(canvas, b.label, b.labelLayer, fgColor, config)
            drawBlurredText(canvas, b.altLabel, b.altLayer, fgColor, config)
            drawBlurredText(canvas, if (b.doneLabel.isNotEmpty()) "✓ ${b.doneLabel}" else "", b.doneLayer, fgColor, config)
            if (b.spinnerLayer.opacity > 0.01) {
                drawSpinner(canvas, b.spinnerStep, b.spinnerLayer.opacity, fgColor, config)
            }
            canvas.restore()

            b.cancel?.let { c ->
                if (c.appearance.opacity > 0.01) {
                    canvas.save()
                    canvas.translate(c.cx.toFloat(), c.cy.toFloat())
                    canvas.scale(c.flex.scale.x.toFloat(), c.flex.scale.y.toFloat())
                    val a = (0.95 * c.appearance.opacity * 255.0).roundToInt().coerceIn(0, 255)
                    shapePaint.style = Paint.Style.STROKE
                    shapePaint.strokeWidth = 2f
                    shapePaint.strokeCap = Paint.Cap.ROUND
                    shapePaint.color = Color.argb(a, Color.red(fgColor), Color.green(fgColor), Color.blue(fgColor))
                    canvas.drawLine(-5.5f, -5.5f, 5.5f, 5.5f, shapePaint)
                    canvas.drawLine(5.5f, -5.5f, -5.5f, 5.5f, shapePaint)
                    canvas.restore()
                }
            }
        }
        canvas.restore()
        GlUtils.uploadBitmapRegionFlipped(overlayTex, bmp, 0, topPx, ph)
        bmp.recycle()
    }

    private fun runGlow(
        cx: Double, cy: Double, drawW: Double, drawH: Double, radius: Double,
        origX: Double, origY: Double, origW: Double, origH: Double,
        scaleX: Double, scaleY: Double, transX: Double, transY: Double,
        glow: GlowOutput?, rect: PixelRect, dark: Boolean
    ) {
        if (glow == null) return
        val lm = if (dark) littleGlowMatrixDark else littleGlowMatrixLight
        fun pass(mat: DoubleArray, opacity: Double, loc: Boolean, gx: Double, gy: Double, ex: Double, ey: Double) {
            if (opacity <= 0.001) return
            copyFboRect(rtSurface.fbo, rtScratch.fbo, rect)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
            applyScissor(rect)
            GLES30.glUseProgram(progGlow.program)
            GLES30.glUniform2f(progGlow.loc("uViewportSize"), width.toFloat(), height.toFloat())
            GLES30.glUniform2f(progGlow.loc("uPlatterCenter"), cx.toFloat(), cy.toFloat())
            GLES30.glUniform2f(progGlow.loc("uPlatterHalfSize"), (drawW * 0.5).toFloat(), (drawH * 0.5).toFloat())
            GLES30.glUniform1f(progGlow.loc("uPlatterRadius"), radius.toFloat())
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
        pass(bigGlowMatrix, glow.bigAlpha, false, cx, cy, 1.0, 1.0)
        val cx0 = origX + origW * 0.5
        val cy0 = origY + origH * 0.5
        fun drawLoc(item: com.glassiphy.tabbar.core.math.GlowLocationOutput?) {
            if (item == null || item.alpha <= 0.001) return
            val lx = origX + item.location.x
            val ly = origY + item.location.y
            val gx = cx0 + (lx - cx0) * scaleX + transX * scaleX
            val gy = cy0 + (ly - cy0) * scaleY + transY * scaleY
            val ext = item.diameter * GLOW_COVERAGE_EXTENT * item.scale
            pass(lm, item.alpha, true, gx, gy, ext * scaleX, ext * scaleY)
        }
        for (tl in glow.tails) drawLoc(tl)
        drawLoc(glow.little)
    }

    private fun applyBgUniforms(prog: GlProgram, p: GlassBackgroundUniforms, ovalization: Float) {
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
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
        GLES30.glUniform1i(prog.loc("uSource"), 0)
    }

    fun render(buttons: List<RenderButtonState>, config: BtnConfig) {
        if (width <= 0.0 || height <= 0.0 || buttons.isEmpty()) return
        val backdropUpdated = updateBackdrop(config)
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val enhanced = WhiteGlass.shouldUseWhiteGlass(config.backdrop.mode)

        var currDirty: PixelRect? = null
        for (b in buttons) currDirty = unionRects(currDirty, itemDirtyRect(b))
        if (!backdropUpdated && currDirty != null) {
            val frameDirty = unionRects(lastDirtyRect, currDirty)
            copyFboRect(rtBackdrop.fbo, rtSurface.fbo, frameDirty)
        }

        val effScale = config.displayScale ?: dpr

        for (b in buttons) {
            val rect = itemDirtyRect(b)
            val glass = resolveGlass(config.glassVariant, SizeD(b.height, b.height), config.theme, effScale)
            val params = buildGlassBackgroundUniforms(glass, pw.toDouble(), ph.toDouble(), dpr, true)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
            applyScissor(rect)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            if (enhanced) {
                val items = ArrayList<WhiteGlassItem>()
                items.add(WhiteGlassItem(b.cx.toFloat(), b.cy.toFloat(), (b.drawW * 0.5).toFloat(), (b.drawH * 0.5).toFloat(), b.radius.toFloat()))
                b.cancel?.let {
                    items.add(WhiteGlassItem(it.cx.toFloat(), it.cy.toFloat(), (it.drawW * 0.5).toFloat(), (it.drawH * 0.5).toFloat(), it.radius.toFloat()))
                }
                WhiteGlass.draw(
                    prog = progWhiteGlass, width = width.toFloat(), height = height.toFloat(), dpr = dpr.toFloat(),
                    items = items, smoothness = b.unionSmoothness.toFloat(), dark = dark,
                    clear = config.glassVariant == "clear", shadowY = 7f, shadowSigma = 5.5f,
                    shadowAlpha = if (dark) 0.28f else 0.06f,
                    sourceTex = rtBackdrop.texture, backdropTex = rtBackdrop.texture, vao = vao
                )
            } else if (b.cancel != null) {
                rectBuf.fill(0f); radiiBuf.fill(0f)
                rectBuf[0] = b.cx.toFloat(); rectBuf[1] = b.cy.toFloat()
                rectBuf[2] = max(0.5, b.drawW * 0.5).toFloat(); rectBuf[3] = max(0.5, b.drawH * 0.5).toFloat()
                radiiBuf[0] = b.radius.toFloat()

                rectBuf[4] = b.cancel.cx.toFloat(); rectBuf[5] = b.cancel.cy.toFloat()
                rectBuf[6] = max(0.5, b.cancel.drawW * 0.5).toFloat(); rectBuf[7] = max(0.5, b.cancel.drawH * 0.5).toFloat()
                radiiBuf[1] = b.cancel.radius.toFloat()

                GLES30.glUseProgram(progGroupBg.program)
                applyBgUniforms(progGroupBg, params, glass.gradientOvalization.toFloat())
                GLES30.glUniform1i(progGroupBg.loc("uCount"), 2)
                GLES30.glUniform4fv(progGroupBg.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
                GLES30.glUniform1fv(progGroupBg.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
                GLES30.glUniform1f(progGroupBg.loc("uSmoothness"), b.unionSmoothness.toFloat())
                drawQuad()

                copyFboRect(rtSurface.fbo, rtScratch.fbo, rect)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
                applyScissor(rect)
                GLES30.glUseProgram(progGroupHl.program)
                GLES30.glUniform2f(progGroupHl.loc("uViewportSize"), width.toFloat(), height.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uOvalization"), glass.gradientOvalization.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uHighlightSpread"), glass.highlightSpread.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uOpacity"), 1f)
                GLES30.glUniform1i(progGroupHl.loc("uCount"), 2)
                GLES30.glUniform4fv(progGroupHl.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
                GLES30.glUniform1fv(progGroupHl.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
                GLES30.glUniform1f(progGroupHl.loc("uSmoothness"), b.unionSmoothness.toFloat())
                GLES30.glUniform4f(progGroupHl.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
                GLES30.glUniform4f(progGroupHl.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
                GLES30.glUniform4f(progGroupHl.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
                GLES30.glUniform1f(progGroupHl.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
                GLES30.glUniform1i(progGroupHl.loc("uBackdrop"), 0)
                drawQuad()
            } else {
                GLES30.glUseProgram(progGlassBg.program)
                applyBgUniforms(progGlassBg, params, glass.gradientOvalization.toFloat())
                GLES30.glUniform2f(progGlassBg.loc("uCenter"), b.cx.toFloat(), b.cy.toFloat())
                GLES30.glUniform2f(progGlassBg.loc("uHalfSize"), (b.drawW * 0.5).toFloat(), (b.drawH * 0.5).toFloat())
                GLES30.glUniform1f(progGlassBg.loc("uCornerRadius"), b.radius.toFloat())
                drawQuad()

                copyFboRect(rtSurface.fbo, rtScratch.fbo, rect)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
                applyScissor(rect)
                GLES30.glUseProgram(progHighlight.program)
                GLES30.glUniform2f(progHighlight.loc("uViewportSize"), width.toFloat(), height.toFloat())
                GLES30.glUniform2f(progHighlight.loc("uCenter"), b.cx.toFloat(), b.cy.toFloat())
                GLES30.glUniform2f(progHighlight.loc("uHalfSize"), (b.drawW * 0.5).toFloat(), (b.drawH * 0.5).toFloat())
                GLES30.glUniform1f(progHighlight.loc("uCornerRadius"), b.radius.toFloat())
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
            }

            runGlow(
                b.cx, b.cy, b.drawW, b.drawH, b.radius,
                b.x, b.y, b.width, b.height,
                b.flex.scale.x, b.flex.scale.y, b.flex.translation.x, b.flex.translation.y,
                b.glow, rect, dark
            )
            b.cancel?.let { c ->
                runGlow(
                    c.cx, c.cy, c.drawW, c.drawH, c.radius,
                    c.x, c.y, c.width, c.height,
                    c.flex.scale.x, c.flex.scale.y, c.flex.translation.x, c.flex.translation.y,
                    c.glow, rect, dark
                )
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        renderOverlay(buttons, config)

        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_BLEND)
        blit(rtSurface.texture, 1f)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(overlayTex, 1f)
        GLES30.glDisable(GLES30.GL_BLEND)

        lastDirtyRect = currDirty
    }
}
