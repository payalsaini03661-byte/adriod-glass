package com.glassiphy.tabbar.menu

import android.graphics.Bitmap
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
import androidx.core.graphics.PathParser
import com.glassiphy.tabbar.core.gl.GlProgram
import com.glassiphy.tabbar.core.gl.GlUtils
import com.glassiphy.tabbar.core.gl.PixelRect
import com.glassiphy.tabbar.core.gl.RenderTarget
import com.glassiphy.tabbar.core.gl.WhiteGlass
import com.glassiphy.tabbar.core.gl.WhiteGlassItem
import com.glassiphy.tabbar.core.glass.HIGHLIGHT_VIBRANCY
import com.glassiphy.tabbar.core.glass.buildGlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.resolveGlass
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.shaders.MAX_GLASS_GROUP_PLATTERS
import com.glassiphy.tabbar.core.shaders.Shaders
import com.glassiphy.tabbar.tabbar.RectD
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1:1 OpenGL ES 3.0 compositor for the Liquid Morph Context Menu (•••).
 * Uses sdfUnion(20 pt) glass group + flowing 4-lobe specular highlight + crisp vector icons.
 */
class MenuGLPipeline {
    private var vao = 0
    private lateinit var progBlit: GlProgram
    private lateinit var progGroupBg: GlProgram
    private lateinit var progGroupHl: GlProgram
    private lateinit var progWhiteGlass: GlProgram
    private lateinit var progDownsample: GlProgram

    private lateinit var rtBackdrop: RenderTarget
    private lateinit var rtSurface: RenderTarget
    private lateinit var rtScratch: RenderTarget
    private var overlayTex = 0

    private var backdropBitmap: Bitmap? = null
    @Volatile var backdropDirty = true
    private var lastBackdropKey = ""
    private var lastDirtyRect: PixelRect? = null
    private var lastOverlayTop = -1
    private var lastOverlayBot = -1

    private val rectBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS * 4)
    private val radiiBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS)

    private val iconPathCache = HashMap<String, List<Path>>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var width = 0.0
    private var height = 0.0
    private var dpr = 1.0

    fun initGL() {
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        GLES30.glBindVertexArray(vao)

        progBlit = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BLIT_FRAG_GLSL, "blit")
        progGroupBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_BG_FRAG_GLSL, "groupBg")
        progGroupHl = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_HIGHLIGHT_FRAG_GLSL, "groupHl")
        progWhiteGlass = WhiteGlass.createProgram("menuWhiteGlass")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "downsample")

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtSurface = GlUtils.createRenderTarget(2, 2, false)
        rtScratch = GlUtils.createRenderTarget(2, 2, false)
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

    private fun updateBackdrop(config: MenuConfig): Boolean {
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

    private fun rectToDirty(r: RectD, pad: Double = 46.0): PixelRect {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val x0 = max(0, floor((r.x - pad) * dpr).toInt())
        val x1 = min(pw, ceil((r.x + r.width + pad) * dpr).toInt())
        val y0 = max(0, ph - ceil((r.y + r.height + pad) * dpr).toInt())
        val y1 = min(ph, ph - floor((r.y - pad) * dpr).toInt())
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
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

    private fun getIconPaths(name: String): List<Path> {
        return iconPathCache.getOrPut(name) {
            (ICON_PATHS[name] ?: emptyList()).map { PathParser.createPathFromPathData(it) }
        }
    }

    private fun renderOverlay(
        menuShape: MorphBlobShape,
        groupShape: MorphBlobShape,
        menuAlpha: Double,
        groupAlpha: Double,
        hoveredIndex: Int,
        config: MenuConfig
    ) {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val fgR = if (dark) 255 else 18
        val fgG = if (dark) 255 else 18
        val fgB = if (dark) 255 else 22

        val minTop = max(0.0, min(menuShape.rect.y, groupShape.rect.y) - 16.0)
        val maxBot = min(height, max(menuShape.rect.y + menuShape.rect.height, groupShape.rect.y + groupShape.rect.height) + 16.0)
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

        // Draw ••• trigger dots inside groupBlob
        if (groupAlpha > 0.02) {
            val a = (groupAlpha * 0.94 * 255.0).roundToInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(a, fgR, fgG, fgB)
            val gx = groupShape.center.x.toFloat()
            val gy = groupShape.center.y.toFloat()
            val dotR = (2.15 * min(groupShape.scaleX, groupShape.scaleY)).toFloat()
            val gap = (6.8 * groupShape.scaleX).toFloat()
            canvas.drawCircle(gx - gap, gy, dotR, paint)
            canvas.drawCircle(gx, gy, dotR, paint)
            canvas.drawCircle(gx + gap, gy, dotR, paint)
        }

        // Draw menu rows clipped strictly to menuBlob
        if (menuAlpha > 0.02 && menuShape.rect.width > 10.0 && menuShape.rect.height > 10.0) {
            val mr = menuShape.rect
            val clipPath = Path().apply {
                val rad = menuShape.radius.toFloat()
                addRoundRect(mr.x.toFloat(), mr.y.toFloat(), (mr.x + mr.width).toFloat(), (mr.y + mr.height).toFloat(), rad, rad, Path.Direction.CW)
            }
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.translate(menuShape.center.x.toFloat(), menuShape.center.y.toFloat())
            canvas.scale(menuShape.scaleX.toFloat(), menuShape.scaleY.toFloat())

            val totalH = config.items.sumOf { config.rowHeight + if (it.separatorBefore) 9.0 else 0.0 } + config.padding * 2.0
            val left = (-config.menuWidth * 0.5).toFloat()
            val right = (config.menuWidth * 0.5).toFloat()
            var y = (-totalH * 0.5 + config.padding).toFloat()

            textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.DEFAULT, 500, false)
            } else Typeface.DEFAULT
            textPaint.textSize = 15.5f
            textPaint.textAlign = Paint.Align.LEFT
            val fm = textPaint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

            val baseAlpha = (menuAlpha * 255.0).roundToInt().coerceIn(0, 255)
            for ((idx, item) in config.items.withIndex()) {
                if (item.separatorBefore) {
                    y += 4f
                    paint.style = Paint.Style.FILL
                    paint.color = Color.argb((baseAlpha * 0.14f).roundToInt(), fgR, fgG, fgB)
                    canvas.drawRect(left + 16f, y, right - 16f, y + 0.75f, paint)
                    y += 5f
                }

                val rh = config.rowHeight.toFloat()
                if (idx == hoveredIndex) {
                    paint.style = Paint.Style.FILL
                    paint.color = Color.argb((baseAlpha * 0.13f).roundToInt(), fgR, fgG, fgB)
                    val rr = config.rowRadius.toFloat()
                    canvas.drawRoundRect(left + 8f, y + 2f, right - 8f, y + rh - 2f, rr, rr, paint)
                }

                val textR = if (item.destructive) 255 else fgR
                val textG = if (item.destructive) 69 else fgG
                val textB = if (item.destructive) 58 else fgB
                val rowCy = y + rh * 0.5f

                var textX = left + 18f
                if (config.showIcons && item.icon.isNotEmpty()) {
                    val paths = getIconPaths(item.icon)
                    if (paths.isNotEmpty()) {
                        canvas.save()
                        val iconSize = 18f
                        canvas.translate(textX, rowCy - iconSize * 0.5f)
                        val s = iconSize / 24f
                        canvas.scale(s, s)
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 1.85f
                        paint.strokeCap = Paint.Cap.ROUND
                        paint.strokeJoin = Paint.Join.ROUND
                        paint.color = Color.argb((baseAlpha * 0.90f).roundToInt(), textR, textG, textB)
                        for (p in paths) canvas.drawPath(p, paint)
                        canvas.restore()
                        textX += 30f
                    }
                }

                textPaint.color = Color.argb((baseAlpha * 0.95f).roundToInt(), textR, textG, textB)
                canvas.drawText(item.label, textX, rowCy + baselineOffset, textPaint)
                y += rh
            }
            canvas.restore()
        }

        canvas.restore()
        GlUtils.uploadBitmapRegionFlipped(overlayTex, bmp, 0, topPx, ph)
        bmp.recycle()
    }

    fun render(
        menuShape: MorphBlobShape,
        groupShape: MorphBlobShape,
        unionRadius: Double,
        menuAlpha: Double,
        groupAlpha: Double,
        hoveredIndex: Int,
        config: MenuConfig
    ) {
        if (width <= 0.0 || height <= 0.0) return
        val backdropUpdated = updateBackdrop(config)
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val dark = config.theme == "dark"
        val enhanced = WhiteGlass.shouldUseWhiteGlass(config.backdrop.mode)

        val currDirty = unionRects(rectToDirty(menuShape.rect), rectToDirty(groupShape.rect))
        val frameDirty = unionRects(lastDirtyRect, currDirty)
        if (!backdropUpdated) {
            copyFboRect(rtBackdrop.fbo, rtSurface.fbo, frameDirty)
        }

        val showMenu = menuAlpha > 0.005 || menuShape.rect.width > 4.0
        val showGroup = groupAlpha > 0.005 || groupShape.rect.width > 4.0
        var count = 0
        rectBuf.fill(0f); radiiBuf.fill(0f)
        val whiteItems = ArrayList<WhiteGlassItem>()

        if (showGroup && groupShape.rect.width > 0.5 && groupShape.rect.height > 0.5) {
            val r = groupShape.rect
            rectBuf[count * 4 + 0] = (r.x + r.width * 0.5).toFloat()
            rectBuf[count * 4 + 1] = (r.y + r.height * 0.5).toFloat()
            rectBuf[count * 4 + 2] = max(0.5, r.width * 0.5).toFloat()
            rectBuf[count * 4 + 3] = max(0.5, r.height * 0.5).toFloat()
            radiiBuf[count] = groupShape.radius.toFloat()
            whiteItems.add(WhiteGlassItem(rectBuf[count * 4 + 0], rectBuf[count * 4 + 1], rectBuf[count * 4 + 2], rectBuf[count * 4 + 3], radiiBuf[count]))
            count++
        }
        if (showMenu && menuShape.rect.width > 0.5 && menuShape.rect.height > 0.5) {
            val r = menuShape.rect
            rectBuf[count * 4 + 0] = (r.x + r.width * 0.5).toFloat()
            rectBuf[count * 4 + 1] = (r.y + r.height * 0.5).toFloat()
            rectBuf[count * 4 + 2] = max(0.5, r.width * 0.5).toFloat()
            rectBuf[count * 4 + 3] = max(0.5, r.height * 0.5).toFloat()
            radiiBuf[count] = menuShape.radius.toFloat()
            whiteItems.add(WhiteGlassItem(rectBuf[count * 4 + 0], rectBuf[count * 4 + 1], rectBuf[count * 4 + 2], rectBuf[count * 4 + 3], radiiBuf[count]))
            count++
        }

        if (count > 0) {
            val effScale = config.displayScale ?: dpr
            val refDim = if (showMenu && menuShape.rect.width > 60.0) min(menuShape.rect.width, menuShape.rect.height) else config.triggerSize
            val glass = resolveGlass(config.glassVariant, SizeD(refDim, refDim), config.theme, effScale)
            val params = buildGlassBackgroundUniforms(glass, pw.toDouble(), ph.toDouble(), dpr, true)

            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
            applyScissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

            if (enhanced) {
                WhiteGlass.draw(
                    prog = progWhiteGlass, width = width.toFloat(), height = height.toFloat(), dpr = dpr.toFloat(),
                    items = whiteItems, smoothness = unionRadius.toFloat(), dark = dark,
                    clear = config.glassVariant == "clear", shadowY = 10f, shadowSigma = 14f,
                    shadowAlpha = if (dark) 0.30f else 0.10f,
                    sourceTex = rtBackdrop.texture, backdropTex = rtBackdrop.texture, vao = vao
                )
            } else {
                GLES30.glUseProgram(progGroupBg.program)
                GLES30.glUniform2f(progGroupBg.loc("uViewportSize"), width.toFloat(), height.toFloat())
                GLES30.glUniform1f(progGroupBg.loc("uOvalization"), glass.gradientOvalization.toFloat())
                GLES30.glUniform1f(progGroupBg.loc("uOpacity"), 1f)
                GLES30.glUniform1i(progGroupBg.loc("uCount"), count)
                GLES30.glUniform4fv(progGroupBg.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
                GLES30.glUniform1fv(progGroupBg.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
                GLES30.glUniform1f(progGroupBg.loc("uSmoothness"), unionRadius.toFloat())
                GLES30.glUniform4fv(progGroupBg.loc("uUvMatrix"), 1, params.uvMatrix, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uRefraction"), 1, params.refraction, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uOuterAndBlur"), 1, params.outerAndBlur, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBlurDistances"), 1, params.blurDistances, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBlurWidths"), 1, params.blurWidths, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBlurFill"), 1, params.blurFill, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uFaceMatrix0"), 1, params.faceMatrix0, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uFaceMatrix1"), 1, params.faceMatrix1, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uFaceMatrix2"), 1, params.faceMatrix2, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uFaceAndClamp"), 1, params.faceAndClamp, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBleedMatrix0"), 1, params.bleedMatrix0, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBleedMatrix1"), 1, params.bleedMatrix1, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBleedMatrix2"), 1, params.bleedMatrix2, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBleedParams"), 1, params.bleedParams, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uBleedBand"), 1, params.bleedBand, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uDispersion"), 1, params.dispersion, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uDirections"), 1, params.directions, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uRimGeometry"), 1, params.rimGeometry, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uRimStyle"), 1, params.rimStyle, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uRingGeometry"), 1, params.ringGeometry, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uRingStyle"), 1, params.ringStyle, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowGeometry"), 1, params.shadowGeometry, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowBackdrop"), 1, params.shadowBackdrop, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowMatrix0"), 1, params.shadowMatrix0, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowMatrix1"), 1, params.shadowMatrix1, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowMatrix2"), 1, params.shadowMatrix2, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uShadowBlend"), 1, params.shadowBlend, 0)
                GLES30.glUniform4fv(progGroupBg.loc("uToneHold"), 1, params.toneHold, 0)
                GLES30.glUniform1i(progGroupBg.loc("uFlags"), params.flags)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
                GLES30.glUniform1i(progGroupBg.loc("uSource"), 0)
                drawQuad()

                copyFboRect(rtSurface.fbo, rtScratch.fbo, frameDirty)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtSurface.fbo)
                applyScissor(frameDirty)
                GLES30.glUseProgram(progGroupHl.program)
                GLES30.glUniform2f(progGroupHl.loc("uViewportSize"), width.toFloat(), height.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uOvalization"), glass.gradientOvalization.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uHighlightSpread"), glass.highlightSpread.toFloat())
                GLES30.glUniform1f(progGroupHl.loc("uOpacity"), 1f)
                GLES30.glUniform1i(progGroupHl.loc("uCount"), count)
                GLES30.glUniform4fv(progGroupHl.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
                GLES30.glUniform1fv(progGroupHl.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
                GLES30.glUniform1f(progGroupHl.loc("uSmoothness"), unionRadius.toFloat())
                GLES30.glUniform4f(progGroupHl.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
                GLES30.glUniform4f(progGroupHl.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
                GLES30.glUniform4f(progGroupHl.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
                GLES30.glUniform1f(progGroupHl.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
                GLES30.glUniform1i(progGroupHl.loc("uBackdrop"), 0)
                drawQuad()
            }
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        renderOverlay(menuShape, groupShape, menuAlpha, groupAlpha, hoveredIndex, config)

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

    companion object {
        private val ICON_PATHS = mapOf(
            "Link" to listOf("M9.5 14.5 14.5 9.5", "M12.2 6.8 14.4 4.6a3.5 3.5 0 0 1 5 5l-2.2 2.2", "M11.8 17.2 9.6 19.4a3.5 3.5 0 0 1-5-5l2.2-2.2"),
            "Export" to listOf("M12 15.5V4", "M8 8l4-4 4 4", "M6 15.5h12a2 2 0 0 1 2 2v0.5a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2v-0.5a2 2 0 0 1 2-2Z"),
            "Code" to listOf("M8 8 3.5 12 8 16", "M16 8 20.5 12 16 16", "M13.5 5.5 10.5 18.5"),
            "Pin" to listOf("M12 17v4.5", "M8 4h8l-1 5.2 2.8 3.3H6.2L9 9.2 8 4Z"),
            "Duplicate" to listOf("M11.5 8.5h5.5a3 3 0 0 1 3 3v5.5a3 3 0 0 1-3 3h-5.5a3 3 0 0 1-3-3v-5.5a3 3 0 0 1 3-3Z", "M15.5 8.5V6A2.5 2.5 0 0 0 13 3.5H6A2.5 2.5 0 0 0 3.5 6v7A2.5 2.5 0 0 0 6 15.5h2.5"),
            "Sync" to listOf("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L20 9", "M20 4v5h-5"),
            "History" to listOf("M12 3.8a8.2 8.2 0 1 0 0 16.4 8.2 8.2 0 1 0 0-16.4Z", "M12 7.5V12l3 2"),
            "Delete" to listOf("M4.5 7h15", "M9.5 7V5a1.5 1.5 0 0 1 1.5-1.5h2A1.5 1.5 0 0 1 14.5 5v2", "M7.5 7l.8 11.2A2 2 0 0 0 10.3 20h3.4a2 2 0 0 0 2-1.8L16.5 7")
        )
    }
}
