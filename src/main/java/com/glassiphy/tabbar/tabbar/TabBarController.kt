package com.glassiphy.tabbar.tabbar

import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.FlexOutput
import com.glassiphy.tabbar.core.math.GlowOutput
import com.glassiphy.tabbar.core.math.ScalarSpring
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Spring
import com.glassiphy.tabbar.core.math.SpringState
import com.glassiphy.tabbar.core.math.Vec2
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class RectD(val x: Double, val y: Double, val width: Double, val height: Double)

data class TabBarRenderState(
    val items: List<TabBarItem>,
    val itemsRevision: Int,
    val itemCenters: List<Vec2>,
    val platter: RectD,
    val platterFlex: FlexOutput,
    val platterGlow: GlowOutput?,
    val lensFlex: FlexOutput,
    val lensRect: RectD,
    val lift: Double,
    val expansion: Double,
    val selectedIndex: Int
)

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

/**
 * 1:1 port of liquid-glass/tabbar/tabbar.js
 * (UiUi Source/Views/TabBar/TabBar.cpp + Source/Views/LiquidLens/LiquidLensView.cpp)
 */
class TabBarController(
    var config: TabBarConfig,
    var onSelectionChange: ((Int, TabBarItem) -> Unit)? = null
) {
    var items: List<TabBarItem> = config.items.toList()
        private set
    var itemsRevision: Int = 1
        private set

    var selectedIndex: Int = clamp(
        config.initialSelectedIndex.toDouble(),
        0.0,
        max(0, items.size - 1).toDouble()
    ).toInt()
        private set
    private var highlightedIndex: Int? = null

    var viewportWidth: Double = 400.0
        private set
    var viewportHeight: Double = 800.0
        private set
    private var offset = Vec2()
    var platter = RectD(0.0, 0.0, 320.0, config.layout.height)
        private set
    private var configured = false

    // TabBar.cpp motion state
    private var position = 0.0
    private var positionVelocity = 0.0
    private var targetX = 0.0
    private var selectionInitialX = 0.0
    private var selectionAnchor = 0.5
    private var shouldReselect = false
    private var tracking = false
    private var gestureMoved = false
    private var pointerDown = false
    private var pointerId: Int? = null
    private var releaseLensWhenNearTarget = false
    private var initialTouch = Vec2()

    // LiquidLensView.cpp springs & state
    private val expansion = ScalarSpring(0.0)
    private val lift = ScalarSpring(0.0)
    private var lifted = false
    private var liftTimestamp: Double? = null
    private var unliftDelayDeadline: Double? = null

    // FlexInteraction.cpp controllers
    val platterFlex = FlexController(config.flex.platterVariant, 1)
    val lensFlex = FlexController(config.flex.lensVariant, 2)

    private var lastTimestamp: Double? = null
    var dirty: Boolean = true

    init {
        syncFlexConfig()
    }

    private fun syncFlexConfig() {
        platterFlex.variant = config.flex.platterVariant
        platterFlex.liftEnabled = config.flex.platterLiftEnabled
        platterFlex.flexEnabled = config.flex.platterFlexEnabled
        platterFlex.glowEnabled = config.flex.platterGlowEnabled
        lensFlex.variant = config.flex.lensVariant
        lensFlex.liftEnabled = false
        lensFlex.flexEnabled = config.flex.lensMovementFlexEnabled
        lensFlex.sensitivity = config.flex.lensSensitivity
    }

    fun applyConfig(newConfig: TabBarConfig) {
        config = newConfig
        items = newConfig.items.toList()
        itemsRevision++
        selectedIndex = selectedIndex.coerceIn(0, max(0, items.size - 1))
        syncFlexConfig()
        configured = false
        layout(viewportWidth, viewportHeight)
        dirty = true
    }

    fun setSelectedIndex(index: Int, animated: Boolean = true, now: Double = System.nanoTime() * 1e-9) {
        if (index < 0 || index >= items.size || !items[index].enabled) return
        selectedIndex = index
        targetX = itemCenter(index)
        if (!animated) {
            resetMotion()
        } else {
            requestLensRelease(now)
        }
        dirty = true
        onSelectionChange?.invoke(selectedIndex, items[selectedIndex])
    }

    fun layout(viewportWidth: Double, viewportHeight: Double) {
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        val cfg = config.layout
        val count = max(1, items.size)

        val available = max(0.0, viewportWidth - cfg.outerMargin * 2.0)
        var width = if (config.idiom == "phone") {
            if (count > 3) available else min(available, 16.0 + 86.0 * count)
        } else {
            min(available, 16.0 + 86.0 * count)
        }
        cfg.maxWidth?.let { width = min(width, it) }
        width = max(min(cfg.minWidth, available), width)

        val height = cfg.height
        val baseX = (viewportWidth - width) * 0.5
        val baseY = if (cfg.verticalAlign == "center") {
            (viewportHeight - height) * 0.5
        } else {
            viewportHeight - height - cfg.bottomOffset
        }
        val margin = 8.0
        val minX = margin
        val maxX = max(minX, viewportWidth - width - margin)
        val minY = margin
        val maxY = max(minY, viewportHeight - height - margin)
        val x = clamp(baseX + offset.x, minX, maxX)
        val y = clamp(baseY + offset.y, minY, maxY)
        offset = Vec2(x - baseX, y - baseY)

        val changed = !configured ||
            platter.x != x || platter.y != y ||
            platter.width != width || platter.height != height

        platter = RectD(x, y, width, height)
        if (changed) {
            configured = true
            targetX = itemCenter(selectedIndex)
            resetMotion()
        }
        dirty = true
    }

    private fun windowToLayoutPoint(x: Double, y: Double): Vec2 {
        val pf = platterFlex.output()
        val pcx = platter.x + platter.width * 0.5
        val pcy = platter.y + platter.height * 0.5
        val sx = if (abs(pf.scale.x) > 1e-4) pf.scale.x else 1.0
        val sy = if (abs(pf.scale.y) > 1e-4) pf.scale.y else 1.0
        return Vec2(
            pcx + (x - pf.translation.x * sx - pcx) / sx,
            pcy + (y - pf.translation.y * sy - pcy) / sy
        )
    }

    private fun layoutToWindowPoint(x: Double, y: Double, pf: FlexOutput = platterFlex.output()): Vec2 {
        val pcx = platter.x + platter.width * 0.5
        val pcy = platter.y + platter.height * 0.5
        return Vec2(
            pcx + (x - pcx) * pf.scale.x + pf.translation.x * pf.scale.x,
            pcy + (y - pcy) * pf.scale.y + pf.translation.y * pf.scale.y
        )
    }

    fun itemWidth(): Double {
        if (items.isEmpty()) return 0.0
        val width = platter.width
        val count = items.size
        if (config.idiom == "phone" && count > 3) {
            val inset = if (count > 4) 15.0 else 24.0
            val contentOutset = inset - 4.0
            val available = max(0.0, width - 2.0 * inset)
            val contentWidth = max(
                min(54.0, max(0.0, available - 2.0 * (count - 1)) / count),
                available / count - contentOutset
            )
            return min(width, contentWidth + 2.0 * contentOutset)
        }
        return max(0.0, (width - 16.0) / count) + 8.0
    }

    fun itemCenter(index: Int): Double {
        val count = items.size
        if (count == 0) return platter.x
        val pos = if (config.layout.rtl) count - 1 - index else index
        if (count > 1 && config.idiom == "phone") {
            val w = itemWidth()
            val spacing = (platter.width - 8.0 - w) / (count - 1)
            return platter.x + 4.0 + w * 0.5 + spacing * pos
        }
        return platter.x + 8.0 + (itemWidth() - 8.0) * (pos + 0.5)
    }

    fun pointInside(x: Double, y: Double): Boolean {
        val p = platter
        val pad = config.layout.hitPadding
        return items.isNotEmpty() &&
            x >= p.x - pad && y >= p.y - pad &&
            x <= p.x + p.width + pad && y <= p.y + p.height + pad
    }

    private fun itemAtPosition(x: Double): Int? {
        val halfW = itemWidth() * 0.5
        val contains: (Int) -> Boolean = { i ->
            val c = itemCenter(i)
            x >= c - halfW && x < c + halfW
        }
        if (selectedIndex in items.indices && contains(selectedIndex)) return selectedIndex
        for (i in items.indices) {
            if (contains(i)) return i
        }
        return null
    }

    fun resetMotion() {
        releaseLensWhenNearTarget = false
        position = targetX
        positionVelocity = 0.0
        lifted = false
        unliftDelayDeadline = null
        expansion.setImmediate(0.0)
        lift.setImmediate(0.0)
        platterFlex.deactivate()
        lensFlex.deactivate()
        dirty = true
    }

    private fun setLifted(lifted: Boolean, now: Double) {
        if (lifted == this.lifted) return
        unliftDelayDeadline = null
        if (lifted) {
            liftTimestamp = now
            actuallySetLifted(true)
        } else if (liftTimestamp != null) {
            val remainder = config.springs.lensHangTime - (now - liftTimestamp!!)
            if (remainder > 0.0) {
                unliftDelayDeadline = now + remainder
                dirty = true
                return
            }
            actuallySetLifted(false)
        } else {
            actuallySetLifted(false)
        }
    }

    private fun actuallySetLifted(lifted: Boolean) {
        this.lifted = lifted
        val sp = config.springs
        val expCfg = if (lifted) sp.lensExpansionUp else sp.lensExpansionDown
        val liftCfg = if (lifted) sp.lensLiftUp else sp.lensLiftDown
        expansion.retarget(if (lifted) 1.0 else 0.0, expCfg.response, expCfg.dampingRatio, expCfg.retargetImpulse)
        lift.retarget(if (lifted) 1.0 else 0.0, liftCfg.response, liftCfg.dampingRatio, liftCfg.retargetImpulse)
        if (lifted) {
            lensFlex.activate()
        }
        dirty = true
    }

    private fun requestLensRelease(now: Double) {
        releaseLensWhenNearTarget = lifted
        if (releaseLensWhenNearTarget && abs(position - targetX) < config.springs.lensReleaseDistance) {
            releaseLensWhenNearTarget = false
            setLifted(false, now)
        }
    }

    fun handlePointerDown(x: Double, y: Double, pointerId: Int, now: Double): Boolean {
        val layoutPt = windowToLayoutPoint(x, y)
        if (!pointInside(layoutPt.x, layoutPt.y)) return false
        val idx = itemAtPosition(layoutPt.x) ?: return false
        if (!items[idx].enabled) return false

        pointerDown = true
        this.pointerId = pointerId
        highlightedIndex = idx
        selectionInitialX = layoutPt.x
        val iw = itemWidth()
        selectionAnchor = if (iw > 0.0) (layoutPt.x - itemCenter(idx)) / iw + 0.5 else 0.5
        shouldReselect = true
        tracking = true
        gestureMoved = false
        releaseLensWhenNearTarget = false

        initialTouch = layoutPt
        if (config.flex.enabled) {
            val p = platter
            val clipped = Vec2(
                clamp(layoutPt.x - p.x, 0.0, max(0.0, p.width)),
                clamp(layoutPt.y - p.y, 0.0, max(0.0, p.height))
            )
            platterFlex.activate()
            platterFlex.translation = Vec2()
            platterFlex.internalTranslation = Vec2()
            platterFlex.showGlow(clipped)
        }

        setLifted(true, now)
        updateDragTarget(layoutPt.x)
        if (lastTimestamp == null) lastTimestamp = now
        dirty = true
        return true
    }

    fun handlePointerMove(x: Double, y: Double, pointerId: Int) {
        if (!tracking || pointerId != this.pointerId) return
        gestureMoved = true
        val layoutPt = windowToLayoutPoint(x, y)
        val idx = itemAtPosition(layoutPt.x)
        if (idx != null) highlightedIndex = idx
        if (abs(layoutPt.x - selectionInitialX) >= config.springs.reselectCancelDistance) {
            shouldReselect = false
        }
        updateDragTarget(layoutPt.x)

        if (config.flex.enabled) {
            val p = platter
            val cx = clamp(layoutPt.x, p.x, p.x + p.width)
            val cy = clamp(layoutPt.y, p.y, p.y + p.height)
            val icx = clamp(initialTouch.x, p.x, p.x + p.width)
            val icy = clamp(initialTouch.y, p.y, p.y + p.height)
            platterFlex.translation = Vec2(layoutPt.x - initialTouch.x, layoutPt.y - initialTouch.y)
            platterFlex.internalTranslation = Vec2(cx - icx, cy - icy)
            val dist = hypot(layoutPt.x - initialTouch.x, layoutPt.y - initialTouch.y)
            platterFlex.setGlowContact(Vec2(cx - p.x, cy - p.y), dist > 50.0)
        }
        dirty = true
    }

    fun handlePointerUp(pointerId: Int, now: Double, cancelled: Boolean = false) {
        if (!tracking || pointerId != this.pointerId) return
        pointerDown = false
        this.pointerId = null
        gestureMoved = false
        platterFlex.endContact(cancelled)

        val idx = highlightedIndex
        tracking = false
        highlightedIndex = null
        selectionAnchor = 0.5
        val reselect = shouldReselect
        shouldReselect = false

        if (cancelled || idx == null || !items[idx].enabled || (idx == selectedIndex && !reselect)) {
            targetX = itemCenter(selectedIndex)
            requestLensRelease(now)
            dirty = true
            return
        }

        selectedIndex = idx
        targetX = itemCenter(idx)
        requestLensRelease(now)
        dirty = true
        onSelectionChange?.invoke(selectedIndex, items[selectedIndex])
    }

    private fun updateDragTarget(x: Double) {
        val w = itemWidth()
        val minX = platter.x + w * 0.5
        val maxX = max(minX, platter.x + platter.width - w * 0.5)
        targetX = clamp(x + (0.5 - selectionAnchor) * w, minX, maxX)
    }

    fun step(timestamp: Double): Boolean {
        if (lastTimestamp == null) lastTimestamp = timestamp
        val dt = max(0.0, timestamp - lastTimestamp!!)
        lastTimestamp = timestamp

        val spCfg = if (gestureMoved) config.springs.positionDragging else config.springs.positionSettling
        val posState = SpringState(position, positionVelocity)
        Spring.fromResponse(spCfg.response, spCfg.dampingRatio).update(posState, targetX, dt)
        position = posState.position
        positionVelocity = posState.velocity

        if (releaseLensWhenNearTarget) requestLensRelease(timestamp)

        val posSettled = !tracking &&
            abs(position - targetX) < 0.001 &&
            abs(positionVelocity) < 0.001
        if (posSettled) {
            position = targetX
            positionVelocity = 0.0
        }

        var beforeRelease = dt
        val release = unliftDelayDeadline != null && timestamp >= unliftDelayDeadline!!
        if (release) {
            beforeRelease = clamp(unliftDelayDeadline!! - (timestamp - dt), 0.0, dt)
        }
        var expPending = expansion.advance(beforeRelease)
        var liftPending = lift.advance(beforeRelease)
        if (release) {
            unliftDelayDeadline = null
            actuallySetLifted(false)
            expPending = expansion.advance(dt - beforeRelease)
            liftPending = lift.advance(dt - beforeRelease)
        }
        if (!lifted && !expPending && !liftPending) {
            lensFlex.deactivate()
        }

        val restingSize = SizeD(itemWidth(), max(0.0, platter.height - config.layout.itemVerticalInset * 2.0))
        val liftedSize = SizeD(
            restingSize.width + config.layout.lensOutsetX,
            restingSize.height + config.layout.lensOutsetY
        )
        val lensModelSize = if (lifted) liftedSize else restingSize
        val prevPf = platterFlex.output()
        val prevLf = lensFlex.output()
        val localLensX = position + prevLf.translation.x * prevLf.scale.x
        val localLensY = platter.y + platter.height * 0.5 + prevLf.translation.y * prevLf.scale.y
        val lensCenter = layoutToWindowPoint(localLensX, localLensY, prevPf)

        val pf = if (config.flex.enabled) {
            platterFlex.advance(SizeD(platter.width, platter.height), dt, timestamp, null)
        } else {
            FlexController.AdvanceResult(FlexOutput(), true)
        }
        val lf = if (config.flex.enabled) {
            lensFlex.advance(lensModelSize, dt, timestamp, lensCenter)
        } else {
            FlexController.AdvanceResult(FlexOutput(), true)
        }

        val active = !posSettled || lifted || expPending || liftPending ||
            unliftDelayDeadline != null || !pf.settled || !lf.settled || dirty
        if (!active) {
            lastTimestamp = null
        }
        dirty = false
        return active
    }

    fun getRenderState(): TabBarRenderState {
        val cfg = config.layout
        val restingW = itemWidth()
        val restingH = max(0.0, platter.height - cfg.itemVerticalInset * 2.0)
        val liftedW = restingW + cfg.lensOutsetX
        val liftedH = restingH + cfg.lensOutsetY
        val exp = expansion.value
        val lensW = restingW + (liftedW - restingW) * exp
        val lensH = restingH + (liftedH - restingH) * exp

        val pf = platterFlex.output()
        val lf = lensFlex.output()

        val localLensW = lensW * lf.scale.x
        val localLensH = lensH * lf.scale.y
        val localLensCenterX = position + lf.translation.x * lf.scale.x
        val localLensCenterY = platter.y + platter.height * 0.5 + lf.translation.y * lf.scale.y
        val worldLensCenter = layoutToWindowPoint(localLensCenterX, localLensCenterY, pf)
        val projW = localLensW * pf.scale.x
        val projH = localLensH * pf.scale.y

        val itemCenters = items.indices.map { i ->
            layoutToWindowPoint(itemCenter(i), platter.y + platter.height * 0.5, pf)
        }

        return TabBarRenderState(
            items = items,
            itemsRevision = itemsRevision,
            itemCenters = itemCenters,
            platter = platter,
            platterFlex = pf,
            platterGlow = if (config.flex.enabled) {
                platterFlex.glowOutput(SizeD(platter.width, platter.height))
            } else null,
            lensFlex = lf,
            lensRect = RectD(
                x = worldLensCenter.x - projW * 0.5,
                y = worldLensCenter.y - projH * 0.5,
                width = projW,
                height = projH
            ),
            lift = lift.value,
            expansion = exp,
            selectedIndex = selectedIndex
        )
    }
}
