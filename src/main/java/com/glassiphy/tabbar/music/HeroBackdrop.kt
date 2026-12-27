package com.glassiphy.tabbar.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 1:1 port of app/lib/backdrop.js:
 * - Covers top 45% (heroRatio) with active cover image
 * - Extracts dominant color mathematically (weighted toward lower rows, 16-step bucketing)
 * - Smooth progressive blur fade + multi-stop dissolve into bottom 55%
 * - Adapts hero text/icon ink luminance automatically
 */
class HeroBackdrop(var heroRatio: Double = MusicData.HERO_RATIO) {
    var dominantColor: Int = Color.rgb(16, 16, 18)
        private set
    var inkColor: Int = Color.WHITE
        private set
    var isLightBackdrop: Boolean = false
        private set

    private var cachedHero: Bitmap? = null
    private var cachedKey: String = ""

    fun invalidate() {
        cachedHero?.recycle()
        cachedHero = null
        cachedKey = ""
    }

    fun getOrBuild(cover: Bitmap?, pw: Int, ph: Int): Bitmap {
        val safeW = max(2, pw)
        val safeH = max(2, ph)
        val key = "${safeW}x${safeH}|${cover?.hashCode() ?: 0}|$heroRatio"
        val existing = cachedHero
        if (existing != null && !existing.isRecycled && key == cachedKey) return existing

        existing?.recycle()
        val built = buildHero(cover, safeW, safeH)
        cachedHero = built
        cachedKey = key
        return built
    }

    private fun computeDominantColor(src: Bitmap): Int {
        val sw = 48
        val sh = 32
        val sample = Bitmap.createScaledBitmap(src, sw, sh, true)
        val pixels = IntArray(sw * sh)
        sample.getPixels(pixels, 0, sw, 0, 0, sw, sh)
        if (sample !== src) sample.recycle()

        val bucketStep = 16
        class Bucket(var w: Double, var r: Double, var g: Double, var b: Double)
        val buckets = HashMap<Int, Bucket>()

        for (y in 0 until sh) {
            val rowT = y.toDouble() / (sh - 1)
            val weight = 0.35 + 1.65 * rowT * rowT
            val rowOff = y * sw
            for (x in 0 until sw) {
                val c = pixels[rowOff + x]
                if (Color.alpha(c) < 16) continue
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val kr = min(255, ((r.toDouble() / bucketStep).roundToInt() * bucketStep))
                val kg = min(255, ((g.toDouble() / bucketStep).roundToInt() * bucketStep))
                val kb = min(255, ((b.toDouble() / bucketStep).roundToInt() * bucketStep))
                val key = (kr shl 16) or (kg shl 8) or kb
                val entry = buckets.getOrPut(key) { Bucket(0.0, 0.0, 0.0, 0.0) }
                entry.w += weight
                entry.r += r * weight
                entry.g += g * weight
                entry.b += b * weight
            }
        }

        val best = buckets.values.maxByOrNull { it.w }
        if (best == null || best.w <= 0.0) return Color.rgb(20, 20, 22)
        return Color.rgb(
            (best.r / best.w).roundToInt().coerceIn(0, 255),
            (best.g / best.w).roundToInt().coerceIn(0, 255),
            (best.b / best.w).roundToInt().coerceIn(0, 255)
        )
    }

    /**
     * Fast, zero-dependency multi-pass bilinear blur (works identically on API 24+ budget phones).
     */
    private fun blurBitmap(src: Bitmap, radiusFactor: Float, fillColor: Int): Bitmap {
        val w = max(8, (src.width * radiusFactor).roundToInt())
        val h = max(8, (src.height * radiusFactor).roundToInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(fillColor)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(small, null, RectF(0f, 0f, src.width.toFloat(), src.height.toFloat()), p)
        if (small !== src) small.recycle()
        return out
    }

    private fun drawVerticalMasked(dst: Canvas, src: Bitmap, pw: Int, drawH: Int, fadeStartY: Float, fadeEndY: Float) {
        val layer = Bitmap.createBitmap(pw, drawH, Bitmap.Config.ARGB_8888)
        val lctx = Canvas(layer)
        lctx.drawBitmap(src, 0f, 0f, null)

        val maskPaint = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = LinearGradient(
                0f, fadeStartY, 0f, fadeEndY,
                intArrayOf(
                    Color.argb(0, 0, 0, 0),
                    Color.argb((0.28f * 255).roundToInt(), 0, 0, 0),
                    Color.argb((0.72f * 255).roundToInt(), 0, 0, 0),
                    Color.argb(255, 0, 0, 0)
                ),
                floatArrayOf(0f, 0.35f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        lctx.drawRect(0f, 0f, pw.toFloat(), drawH.toFloat(), maskPaint)
        dst.drawBitmap(layer, 0f, 0f, null)
        layer.recycle()
    }

    private fun buildHero(cover: Bitmap?, pw: Int, ph: Int): Bitmap {
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        if (cover == null || cover.isRecycled || cover.width <= 0 || cover.height <= 0) {
            dominantColor = Color.rgb(16, 16, 18)
            inkColor = Color.WHITE
            isLightBackdrop = false
            canvas.drawColor(Color.BLACK)
            return out
        }

        val heroH = max(1, (ph * heroRatio).roundToInt())
        val sharp = Bitmap.createBitmap(pw, heroH, Bitmap.Config.ARGB_8888)
        val sctx = Canvas(sharp)
        val scale = max(pw.toFloat() / cover.width, heroH.toFloat() / cover.height)
        val dw = cover.width * scale
        val dh = cover.height * scale
        val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        sctx.drawBitmap(cover, null, RectF((pw - dw) * 0.5f, (heroH - dh) * 0.5f, (pw + dw) * 0.5f, (heroH + dh) * 0.5f), filterPaint)

        val dom = computeDominantColor(sharp)
        dominantColor = dom
        val dr = Color.red(dom)
        val dg = Color.green(dom)
        val db = Color.blue(dom)
        val lum = (0.2126 * dr + 0.7152 * dg + 0.0722 * db) / 255.0
        isLightBackdrop = lum > 0.55
        inkColor = if (isLightBackdrop) Color.rgb(0x1D, 0x1D, 0x1F) else Color.WHITE

        val blurMid = blurBitmap(sharp, 0.08f, dom)
        val blurHeavy = blurBitmap(sharp, 0.035f, dom)

        canvas.drawColor(dom)
        canvas.drawBitmap(sharp, 0f, 0f, null)
        drawVerticalMasked(canvas, blurMid, pw, heroH, heroH * 0.42f, heroH * 0.78f)
        drawVerticalMasked(canvas, blurHeavy, pw, heroH, heroH * 0.58f, heroH * 0.94f)

        val dissolve = Paint().apply {
            shader = LinearGradient(
                0f, heroH * 0.50f, 0f, heroH.toFloat(),
                intArrayOf(
                    Color.argb(0, dr, dg, db),
                    Color.argb((0.14f * 255).roundToInt(), dr, dg, db),
                    Color.argb((0.42f * 255).roundToInt(), dr, dg, db),
                    Color.argb((0.78f * 255).roundToInt(), dr, dg, db),
                    Color.argb(255, dr, dg, db)
                ),
                floatArrayOf(0f, 0.25f, 0.50f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, heroH * 0.50f, pw.toFloat(), heroH.toFloat() + 1f, dissolve)

        sharp.recycle()
        blurMid.recycle()
        blurHeavy.recycle()
        return out
    }
}
