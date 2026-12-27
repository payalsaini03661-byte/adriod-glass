package com.glassiphy.tabbar.tabbar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Build
import androidx.core.graphics.PathParser
import com.glassiphy.tabbar.core.math.Vec2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class IconDef(
    val viewBox: Float = 24f,
    val stroke: Boolean = false,
    val mixed: Boolean = false,
    val strokeWidth: Float = 1.55f,
    val evenOdd: Boolean = false,
    val strokePaths: List<String> = emptyList(),
    val fillPaths: List<String> = emptyList()
)

data class RenderedRegion(
    val bitmap: Bitmap,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val fullH: Int,
    val currX: Int,
    val currY: Int,
    val currW: Int,
    val currH: Int
)

/**
 * 1:1 port of liquid-glass/tabbar/gl/icons.js
 * Renders crisp white alpha template icon + label strips onto Android Bitmaps
 * using the exact same SVG paths and layout metrics as the WebGL2 version.
 */
class TabContentRenderer {
    private data class Region(val x: Int, val y: Int, val w: Int, val h: Int)

    private var lastNormalRegion: Region? = null
    private var lastSelectedRegion: Region? = null

    private val pathCache = HashMap<String, Path>()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
    }

    private fun getPath(data: String, evenOdd: Boolean = false): Path {
        val key = if (evenOdd) "EO:$data" else data
        return pathCache.getOrPut(key) {
            PathParser.createPathFromPathData(data).apply {
                fillType = if (evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
            }
        }
    }

    private fun drawIcon(canvas: Canvas, item: TabBarItem, cx: Float, cy: Float, size: Float) {
        canvas.save()
        canvas.translate(cx - size * 0.5f, cy - size * 0.5f)

        if (item.iconPath != null) {
            val scale = size / item.iconViewBox
            canvas.scale(scale, scale)
            val path = getPath(item.iconPath)
            if (item.iconStroke) {
                strokePaint.strokeWidth = 2.0f
                canvas.drawPath(path, strokePaint)
            } else {
                canvas.drawPath(path, fillPaint)
            }
            canvas.restore()
            return
        }

        val def = BUILTIN_ICONS[item.icon] ?: BUILTIN_ICONS["home"]!!
        val scale = size / def.viewBox
        canvas.scale(scale, scale)
        when {
            def.mixed -> {
                strokePaint.strokeWidth = def.strokeWidth
                for (d in def.strokePaths) canvas.drawPath(getPath(d), strokePaint)
                for (d in def.fillPaths) canvas.drawPath(getPath(d, def.evenOdd), fillPaint)
            }
            def.stroke -> {
                strokePaint.strokeWidth = def.strokeWidth
                for (d in def.strokePaths) canvas.drawPath(getPath(d), strokePaint)
            }
            else -> {
                for (d in def.fillPaths) canvas.drawPath(getPath(d, def.evenOdd), fillPaint)
            }
        }
        canvas.restore()
    }

    private fun computeRegion(
        width: Double,
        height: Double,
        dpr: Double,
        itemCenters: List<Vec2>,
        config: TabBarConfig,
        liftScale: Double,
        platterScale: Vec2
    ): Region {
        val pw = max(1, (width * dpr).roundToInt())
        val ph = max(1, (height * dpr).roundToInt())
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        val halfW = (config.layout.itemTemplateWidth * 0.5 + 10.0) * max(1.0, platterScale.x) * liftScale
        val halfH = (config.layout.itemTemplateHeight * 0.5 + 10.0) * max(1.0, platterScale.y) * liftScale
        for (c in itemCenters) {
            minX = min(minX, c.x - halfW)
            maxX = max(maxX, c.x + halfW)
            minY = min(minY, c.y - halfH)
            maxY = max(maxY, c.y + halfH)
        }
        if (!minX.isFinite()) return Region(0, 0, 1, 1)
        val x0 = max(0, floor(minX * dpr).toInt())
        val y0 = max(0, floor(minY * dpr).toInt())
        val x1 = min(pw, ceil(maxX * dpr).toInt())
        val y1 = min(ph, ceil(maxY * dpr).toInt())
        return Region(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    private fun unionRegions(a: Region?, b: Region, fullW: Int, fullH: Int): Region {
        if (a == null) return b
        val x0 = max(0, min(a.x, b.x))
        val y0 = max(0, min(a.y, b.y))
        val x1 = min(fullW, max(a.x + a.w, b.x + b.w))
        val y1 = min(fullH, max(a.y + a.h, b.y + b.h))
        return Region(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    private fun renderLayerRegion(
        isSelected: Boolean,
        width: Double,
        height: Double,
        dpr: Double,
        items: List<TabBarItem>,
        itemCenters: List<Vec2>,
        config: TabBarConfig,
        liftScale: Double,
        platterScale: Vec2,
        prevRegion: Region?
    ): RenderedRegion {
        val pw = max(1, (width * dpr).roundToInt())
        val ph = max(1, (height * dpr).roundToInt())
        val curr = computeRegion(width, height, dpr, itemCenters, config, if (isSelected) liftScale else 1.0, platterScale)
        val uploadRect = unionRegions(prevRegion, curr, pw, ph)

        val bitmap = Bitmap.createBitmap(uploadRect.w, uploadRect.h, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(true)
        bitmap.isPremultiplied = true
        val canvas = Canvas(bitmap)

        val ic = config.itemContent
        canvas.save()
        canvas.translate(-uploadRect.x.toFloat(), -uploadRect.y.toFloat())
        canvas.scale(dpr.toFloat(), dpr.toFloat())

        val weight = if (isSelected) ic.selectedWeight else ic.normalWeight
        textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, weight, false)
        } else {
            Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        textPaint.textSize = ic.fontSize
        val fm = textPaint.fontMetrics
        val baselineOffset = -(fm.ascent + fm.descent) * 0.5f

        val cellOffsetY = (-config.layout.itemTemplateHeight * 0.5).toFloat()
        for (i in items.indices) {
            val item = items[i]
            val center = itemCenters.getOrNull(i) ?: continue
            val alpha = if (item.enabled) 255 else (ic.disabledOpacity * 255f).roundToInt()

            fillPaint.alpha = alpha
            strokePaint.alpha = alpha
            textPaint.alpha = alpha

            canvas.save()
            canvas.translate(center.x.toFloat(), center.y.toFloat())
            canvas.scale(platterScale.x.toFloat(), platterScale.y.toFloat())
            if (isSelected && liftScale != 1.0) {
                canvas.scale(liftScale.toFloat(), liftScale.toFloat())
            }
            drawIcon(canvas, item, 0f, cellOffsetY + ic.iconCenterY, ic.iconSize)
            val labelCenterY = cellOffsetY + ic.labelY + ic.labelBoxHeight * 0.5f
            canvas.drawText(item.label, 0f, labelCenterY + baselineOffset, textPaint)
            canvas.restore()
        }
        canvas.restore()

        return RenderedRegion(
            bitmap = bitmap,
            x = uploadRect.x,
            y = uploadRect.y,
            w = uploadRect.w,
            h = uploadRect.h,
            fullH = ph,
            currX = curr.x,
            currY = curr.y,
            currW = curr.w,
            currH = curr.h
        )
    }

    fun renderNormal(
        width: Double,
        height: Double,
        dpr: Double,
        items: List<TabBarItem>,
        itemCenters: List<Vec2>,
        config: TabBarConfig,
        platterScale: Vec2 = Vec2(1.0, 1.0)
    ): RenderedRegion {
        val res = renderLayerRegion(false, width, height, dpr, items, itemCenters, config, 1.0, platterScale, lastNormalRegion)
        lastNormalRegion = Region(res.currX, res.currY, res.currW, res.currH)
        return res
    }

    fun renderSelected(
        width: Double,
        height: Double,
        dpr: Double,
        items: List<TabBarItem>,
        itemCenters: List<Vec2>,
        config: TabBarConfig,
        liftScale: Double = 1.0,
        platterScale: Vec2 = Vec2(1.0, 1.0)
    ): RenderedRegion {
        val res = renderLayerRegion(true, width, height, dpr, items, itemCenters, config, liftScale, platterScale, lastSelectedRegion)
        lastSelectedRegion = Region(res.currX, res.currY, res.currW, res.currH)
        return res
    }

    fun resetRegions() {
        lastNormalRegion = null
        lastSelectedRegion = null
    }

    companion object {
        // Exact vector paths from liquid-glass/tabbar/gl/icons.js
        private val BUILTIN_ICONS = mapOf(
            "home" to IconDef(
                viewBox = 16f,
                mixed = true,
                strokeWidth = 1.15f,
                evenOdd = true,
                strokePaths = listOf("m1.25 7.2 6.3-5.13q.45-.37.9 0l6.3 5.13"),
                fillPaths = listOf(
                    "M12.21 2.55h1.03a.26.26 0 0 1 .26.26v2.63a.26.26 0 0 1-.26.26h-1.03a.26.26 0 0 1-.26-.26V2.81a.26.26 0 0 1 .26-.26z",
                    "M2.55 7.55 7.8 3.27q.2-.17.4 0l5.25 4.28v5.48q0 1.2-1.2 1.2h-8.5q-1.2 0-1.2-1.2ZM6.35 13.15h3.3V9.57q0-.42-.42-.42H6.77q-.42 0-.42.42Z"
                )
            ),
            "search" to IconDef(
                viewBox = 16f,
                stroke = true,
                strokeWidth = 1.25f,
                strokePaths = listOf(
                    "M2.75 7a4.25 4.25 0 1 0 8.5 0a4.25 4.25 0 1 0 -8.5 0",
                    "M10.25 10.25 13.5 13.5"
                )
            ),
            "compass" to IconDef(
                viewBox = 24f,
                stroke = true,
                strokeWidth = 1.55f,
                strokePaths = listOf(
                    "M12 2.5a9.5 9.5 0 1 0 0 19 9.5 9.5 0 0 0 0-19z",
                    "M15.8 8.2l-2.3 5.3-5.3 2.3 2.3-5.3 5.3-2.3z"
                )
            ),
            "profile" to IconDef(
                viewBox = 16f,
                mixed = true,
                strokeWidth = 1f,
                strokePaths = listOf("M2.15 8a5.85 5.85 0 1 0 11.7 0a5.85 5.85 0 1 0 -11.7 0"),
                fillPaths = listOf(
                    "M5.68 6.35a2.32 2.32 0 1 0 4.64 0a2.32 2.32 0 1 0 -4.64 0",
                    "M3.55 11.6C4.36 8.67 11.64 8.67 12.45 11.6A5.78 5.78 0 0 1 3.55 11.6Z"
                )
            ),
            "star" to IconDef(
                fillPaths = listOf("M12 2.8l2.8 5.7 6.3.9-4.5 4.4 1.1 6.3L12 17.1l-5.7 3 1.1-6.3-4.5-4.4 6.3-.9L12 2.8z")
            ),
            "heart" to IconDef(
                fillPaths = listOf("M12 20.5l-1.2-1.1C5.7 14.8 2.5 11.9 2.5 8.3 2.5 5.4 4.8 3.2 7.6 3.2c1.6 0 3.2.8 4.4 2 1.2-1.2 2.8-2 4.4-2 2.8 0 5.1 2.2 5.1 5.1 0 3.6-3.2 6.5-8.3 11.1L12 20.5z")
            ),
            "bell" to IconDef(
                fillPaths = listOf("M12 2.5a1.5 1.5 0 0 0-1.5 1.5v.7C7.6 5.4 5.5 8 5.5 11.1v4.4L3.7 17.3c-.5.5-.1 1.2.5 1.2h15.6c.6 0 1-.7.5-1.2l-1.8-1.8v-4.4c0-3.1-2.1-5.7-5-6.4V4A1.5 1.5 0 0 0 12 2.5zm0 19a2.5 2.5 0 0 0 2.4-2H9.6a2.5 2.5 0 0 0 2.4 2z")
            ),
            "settings" to IconDef(
                stroke = true,
                strokePaths = listOf(
                    "M12 8.5a3.5 3.5 0 1 0 0 7 3.5 3.5 0 0 0 0-7z",
                    "M19.4 15a1.7 1.7 0 0 0 .3 1.8l.1.1a2 2 0 1 1-2.8 2.8l-.1-.1a1.7 1.7 0 0 0-1.8-.3 1.7 1.7 0 0 0-1 1.5V21a2 2 0 1 1-4 0v-.1a1.7 1.7 0 0 0-1.1-1.5 1.7 1.7 0 0 0-1.8.3l-.1.1a2 2 0 1 1-2.8-2.8l.1-.1a1.7 1.7 0 0 0 .3-1.8 1.7 1.7 0 0 0-1.5-1H3a2 2 0 1 1 0-4h.1a1.7 1.7 0 0 0 1.5-1.1 1.7 1.7 0 0 0-.3-1.8l-.1-.1a2 2 0 1 1 2.8-2.8l.1.1a1.7 1.7 0 0 0 1.8.3H9a1.7 1.7 0 0 0 1-1.5V3a2 2 0 1 1 4 0v.1a1.7 1.7 0 0 0 1 1.5 1.7 1.7 0 0 0 1.8-.3l.1-.1a2 2 0 1 1 2.8 2.8l-.1.1a1.7 1.7 0 0 0-.3 1.8V9a1.7 1.7 0 0 0 1.5 1H21a2 2 0 1 1 0 4h-.1a1.7 1.7 0 0 0-1.5 1z"
                )
            ),
            "folder" to IconDef(
                fillPaths = listOf("M3.5 6.5c0-1.1.9-2 2-2h4l2 2h7c1.1 0 2 .9 2 2v9c0 1.1-.9 2-2 2h-13c-1.1 0-2-.9-2-2v-11z")
            ),
            "chat" to IconDef(
                fillPaths = listOf("M4 5.5A2.5 2.5 0 0 1 6.5 3h11A2.5 2.5 0 0 1 20 5.5v8a2.5 2.5 0 0 1-2.5 2.5H10l-4.5 4v-4H6.5A2.5 2.5 0 0 1 4 13.5v-8z")
            ),
            "camera" to IconDef(
                fillPaths = listOf("M9 4L7.4 6H5a2.5 2.5 0 0 0-2.5 2.5v9A2.5 2.5 0 0 0 5 20h14a2.5 2.5 0 0 0 2.5-2.5v-9A2.5 2.5 0 0 0 19 6h-2.4L15 4H9zm3 5a4 4 0 1 1 0 8 4 4 0 0 1 0-8z")
            ),
            "music" to IconDef(
                fillPaths = listOf("M10 17.5a2.5 2.5 0 1 1-1.5-2.3V6l9-2v10.5a2.5 2.5 0 1 1-1.5-2.3V7.3l-6 1.3v8.9z")
            )
        )
    }
}
