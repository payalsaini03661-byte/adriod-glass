package com.glassiphy.tabbar.glasses

import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.FlexOutput
import com.glassiphy.tabbar.core.math.GlowOutput
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Vec2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class GlassItemBase(
    val id: String,
    val text: String,
    val kind: String, // "card" | "button"
    val variant: String,
    val interactive: Boolean,
    val group: String,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val radius: Double
)

data class GlassRenderItem(
    val id: String,
    val text: String,
    val kind: String,
    val variant: String,
    val interactive: Boolean,
    val group: String,
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val cx: Double,
    val cy: Double,
    val drawW: Double,
    val drawH: Double,
    val drawRadius: Double,
    val flex: FlexOutput,
    val glow: GlowOutput?
)

data class GlassesRenderState(
    val cards: List<GlassRenderItem>,
    val buttons: List<GlassRenderItem>
)

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

/**
 * 1:1 port of liquid-glass/glasses/glasses.js
 */
class GlassesController(
    var config: GlassesConfig,
    var onItemTap: ((String, String) -> Unit)? = null
) {
    private var cards: List<GlassItemBase> = emptyList()
    private var buttons: List<GlassItemBase> = emptyList()
    private val flexMap = HashMap<String, FlexController>()

    private var activeId: String? = null
    private var activePointerId: Int? = null
    private var initialTouch = Vec2()
    private var lastTimestamp: Double? = null
    var dirty = true

    private fun getFlex(id: String): FlexController {
        val f = flexMap.getOrPut(id) {
            FlexController(config.flexVariant, 1).apply { glowEnabled = config.glowEnabled }
        }
        f.glowEnabled = config.glowEnabled
        return f
    }

    fun layout(vw: Double, vh: Double) {
        val l = config.layout
        val contentWidth = min(l.maxContentWidth, max(240.0, vw - l.outerMargin * 2.0))
        val startX = round((vw - contentWidth) * 0.5)
        val cols = if (vw >= 760.0) 4 else 2
        val rows = ceil(config.cards.size.toDouble() / cols).toInt()
        val totalH = rows * l.cardHeight + (rows - 1) * l.gridGap + l.gridGap + l.stageHeight
        var y = max(24.0, round((vh - totalH) * 0.5))

        val cardW = floor((contentWidth - l.gridGap * (cols - 1)) / cols)
        cards = config.cards.mapIndexed { i, spec ->
            val col = i % cols
            val row = i / cols
            GlassItemBase(
                id = spec.id,
                text = spec.title,
                kind = "card",
                variant = spec.variant,
                interactive = spec.interactive,
                group = spec.variant,
                x = startX + col * (cardW + l.gridGap),
                y = y + row * (l.cardHeight + l.gridGap),
                width = cardW,
                height = l.cardHeight,
                radius = l.cardRadius
            )
        }
        y += rows * l.cardHeight + (rows - 1) * l.gridGap + l.gridGap

        val pillW = min(
            l.pillMaxWidth,
            max(l.pillMinWidth, floor((contentWidth - l.mergeGap - l.clearGap - 24.0) / 3.0))
        )
        val totalPillsW = pillW * 3.0 + l.mergeGap + l.clearGap
        val pillStartX = round((vw - totalPillsW) * 0.5)
        val pillY = round(y + (l.stageHeight - l.pillHeight) * 0.5)
        val xs = doubleArrayOf(
            pillStartX,
            pillStartX + pillW + l.mergeGap,
            pillStartX + pillW * 2.0 + l.mergeGap + l.clearGap
        )
        buttons = config.buttons.mapIndexed { i, spec ->
            GlassItemBase(
                id = spec.id,
                text = spec.label,
                kind = "button",
                variant = spec.variant,
                interactive = spec.interactive,
                group = spec.group,
                x = xs[i],
                y = pillY,
                width = pillW,
                height = l.pillHeight,
                radius = l.pillHeight * 0.5
            )
        }
        dirty = true
    }

    private fun allItems(): List<GlassItemBase> = cards + buttons

    private fun hitTest(x: Double, y: Double): GlassItemBase? {
        for (it in allItems()) {
            if (!it.interactive) continue
            if (x >= it.x && x <= it.x + it.width && y >= it.y && y <= it.y + it.height) return it
        }
        return null
    }

    fun handlePointerDown(x: Double, y: Double, pointerId: Int, now: Double): Boolean {
        val item = hitTest(x, y) ?: return false
        activeId = item.id
        activePointerId = pointerId
        initialTouch = Vec2(x, y)
        if (config.flexEnabled) {
            val f = getFlex(item.id)
            f.activate()
            f.translation = Vec2()
            f.internalTranslation = Vec2()
            f.showGlow(Vec2(clamp(x - item.x, 0.0, item.width), clamp(y - item.y, 0.0, item.height)))
        }
        if (lastTimestamp == null || now - lastTimestamp!! > 0.1) lastTimestamp = now
        dirty = true
        return true
    }

    fun handlePointerMove(x: Double, y: Double, pointerId: Int) {
        val id = activeId ?: return
        if (pointerId != activePointerId) return
        val item = allItems().find { it.id == id } ?: return
        if (!config.flexEnabled) return
        val f = getFlex(item.id)
        val cx = clamp(x, item.x, item.x + item.width)
        val cy = clamp(y, item.y, item.y + item.height)
        val ix = clamp(initialTouch.x, item.x, item.x + item.width)
        val iy = clamp(initialTouch.y, item.y, item.y + item.height)
        f.translation = Vec2(x - initialTouch.x, y - initialTouch.y)
        f.internalTranslation = Vec2(cx - ix, cy - iy)
        f.setGlowContact(Vec2(cx - item.x, cy - item.y), hypot(x - initialTouch.x, y - initialTouch.y) > 50.0)
        dirty = true
    }

    fun handlePointerUp(x: Double, y: Double, pointerId: Int, cancelled: Boolean = false) {
        val id = activeId ?: return
        if (pointerId != activePointerId) return
        getFlex(id).deactivate()
        if (!cancelled && hypot(x - initialTouch.x, y - initialTouch.y) < 28.0) {
            allItems().find { it.id == id }?.let { onItemTap?.invoke(it.id, it.text) }
        }
        activeId = null
        activePointerId = null
        dirty = true
    }

    fun step(timestamp: Double): Boolean {
        if (lastTimestamp == null) lastTimestamp = timestamp
        val dt = max(0.0, timestamp - lastTimestamp!!)
        lastTimestamp = timestamp

        var active = false
        for (item in allItems()) {
            if (!item.interactive) continue
            if (!getFlex(item.id).advance(SizeD(item.width, item.height), dt, timestamp, null).settled) {
                active = true
            }
        }
        val keep = active || dirty
        if (!keep) lastTimestamp = null
        dirty = false
        return keep
    }

    private fun project(item: GlassItemBase): GlassRenderItem {
        val f = if (item.interactive) getFlex(item.id).output() else FlexOutput()
        val cx = item.x + item.width * 0.5 + f.translation.x * f.scale.x
        val cy = item.y + item.height * 0.5 + f.translation.y * f.scale.y
        val w = item.width * f.scale.x
        val h = item.height * f.scale.y
        return GlassRenderItem(
            id = item.id,
            text = item.text,
            kind = item.kind,
            variant = item.variant,
            interactive = item.interactive,
            group = item.group,
            x = item.x,
            y = item.y,
            width = item.width,
            height = item.height,
            cx = cx,
            cy = cy,
            drawW = w,
            drawH = h,
            drawRadius = min(item.radius * min(f.scale.x, f.scale.y), min(w, h) * 0.5),
            flex = f,
            glow = if (item.interactive && config.flexEnabled) {
                getFlex(item.id).glowOutput(SizeD(item.width, item.height))
            } else null
        )
    }

    fun getRenderState(): GlassesRenderState = GlassesRenderState(
        cards = cards.map { project(it) },
        buttons = buttons.map { project(it) }
    )
}
