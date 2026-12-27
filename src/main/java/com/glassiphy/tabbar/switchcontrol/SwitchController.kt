package com.glassiphy.tabbar.switchcontrol

import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.FlexOutput
import com.glassiphy.tabbar.core.math.ScalarSpring
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Spring
import com.glassiphy.tabbar.core.math.SpringState
import com.glassiphy.tabbar.core.math.Vec2
import com.glassiphy.tabbar.slider.RoundedRectD
import com.glassiphy.tabbar.tabbar.RectD
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SwitchRenderState(
    val on: Boolean,
    val pressed: Boolean,
    val enabled: Boolean,
    val scale: Double,
    val wellRect: RoundedRectD,
    val wellStatic: Boolean,
    val wellImageX: Double,
    val wellImageWidth: Double,
    val lensRect: RectD,
    val lift: Double,
    val expansion: Double,
    val lensFlex: FlexOutput
)

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

fun switchKnobPositionAdjusted(
    adjusted: Boolean,
    on: Boolean,
    offset: Double,
    layout: SwitchLayoutConfig,
    rtl: Boolean = false
): Double {
    val minP = layout.knobMinimumPosition
    val maxP = layout.knobMaximumPosition
    val onPos = if (rtl) minP else maxP
    val offPos = if (rtl) maxP else minP
    var pos = if (on) onPos else offPos
    if (adjusted) {
        val raw = pos + offset
        val clamped = clamp(raw, minP, maxP)
        val limit = if (raw < minP) -layout.rubberbandLimit else layout.rubberbandLimit
        pos = clamped + limit * (1.0 - 1.0 / (((raw - clamped) / limit) * layout.rubberbandCoefficient + 1.0))
    }
    return pos
}

private fun computeWellSettlingDuration(response: Double): Double = (9.2334 * response) / (2.0 * PI)

/**
 * 1:1 port of liquid-glass/switch/switch.js
 */
class SwitchController(
    var config: SwitchConfig,
    var onChange: ((Boolean) -> Unit)? = null
) {
    private data class WellAnim(
        val toValue: Double,
        var position: Double,
        var velocity: Double,
        var elapsed: Double,
        val spring: Spring,
        val duration: Double
    )

    var on: Boolean = config.on
        private set
    private var pressed = false
    private var startedOn = on
    private var pendingOn: Boolean? = null
    private var pendingFromPan = false
    private var lastCommittedOn = on
    private var zeroOffset = 0.0

    private var viewportWidth = 400.0
    private var viewportHeight = 800.0
    private var origin = Vec2()

    private var knobPosition = knobPositionOn(on)
    private var knobTarget = knobPosition
    private var knobVelocity = 0.0

    private var wellStatic = true
    private var wellPos = wellPositionOn(on)
    private var wellAnim: WellAnim? = null

    private val expansion = ScalarSpring(0.0)
    private val lift = ScalarSpring(0.0)
    private var lifted = false
    private var liftTimestamp: Double? = null
    private var unliftDelayDeadline: Double? = null

    private val lensFlex = FlexController(config.flexVariant, 2).apply {
        liftEnabled = false
        flexEnabled = config.flexEnabled
        glowEnabled = false
    }

    private var pointerDown = false
    private var pointerId: Int? = null
    private var panStartX = 0.0
    private var lastTimestamp: Double? = null
    var dirty = true

    fun effectiveScale(): Double = max(0.5, config.previewScale)

    fun layout(viewportWidth: Double, viewportHeight: Double) {
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        val s = effectiveScale()
        val w = config.layout.width * s
        val h = config.layout.height * s
        origin = Vec2(
            (viewportWidth - w) * 0.5,
            (viewportHeight - h) * 0.5 + config.layout.centerOffsetY
        )
        dirty = true
    }

    private fun knobPositionOn(on: Boolean): Double =
        switchKnobPositionAdjusted(false, on, 0.0, config.layout, config.rtl)

    private fun wellPositionOn(on: Boolean): Double {
        val imgW = config.layout.wellImageWidth
        val w = config.layout.width
        return if (on == config.rtl) w - imgW * 0.5 else imgW * 0.5
    }

    private fun wellPresentedX(): Double = wellAnim?.position ?: wellPos

    private fun pointInside(x: Double, y: Double): Boolean {
        if (!config.enabled) return false
        val s = effectiveScale()
        val pad = 16.0 * s
        val w = config.layout.width * s
        val h = config.layout.height * s
        return x >= origin.x - pad && x <= origin.x + w + pad &&
            y >= origin.y - pad && y <= origin.y + h + pad
    }

    fun setOn(nextOn: Boolean, animated: Boolean = true, emit: Boolean = false) {
        if (on == nextOn) return
        on = nextOn
        knobTarget = if (pressed) {
            switchKnobPositionAdjusted(true, startedOn, 0.0, config.layout, config.rtl)
        } else {
            knobPositionOn(on)
        }
        if (!animated) {
            knobPosition = knobTarget
            knobVelocity = 0.0
        }

        val presented = wellPresentedX()
        wellPos = wellPositionOn(on)
        if (animated) {
            wellStatic = false
            val spCfg = if (on) config.springs.wellTowardOn else config.springs.wellTowardOff
            wellAnim = WellAnim(
                toValue = wellPos,
                position = presented,
                velocity = 0.0,
                elapsed = 0.0,
                spring = Spring.fromResponse(spCfg.response, spCfg.dampingRatio),
                duration = computeWellSettlingDuration(spCfg.response)
            )
        } else {
            wellAnim = null
            wellStatic = true
        }

        if (emit) {
            lastCommittedOn = on
            onChange?.invoke(on)
        }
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
        if (lifted) lensFlex.activate()
        dirty = true
    }

    fun handlePointerDown(x: Double, y: Double, pointerId: Int, now: Double): Boolean {
        if (!pointInside(x, y)) return false
        pointerDown = true
        this.pointerId = pointerId
        pressed = true
        startedOn = on
        lastCommittedOn = on
        pendingOn = !on
        pendingFromPan = false
        panStartX = x
        zeroOffset = 0.0

        wellStatic = false
        knobTarget = switchKnobPositionAdjusted(true, startedOn, 0.0, config.layout, config.rtl)
        setLifted(true, now)
        if (lastTimestamp == null || now - lastTimestamp!! > 0.1) lastTimestamp = now
        dirty = true
        return true
    }

    fun handlePointerMove(x: Double, pointerId: Int) {
        if (!pointerDown || pointerId != this.pointerId) return
        val s = effectiveScale()
        val totalTx = (x - panStartX) / s
        val panDelta = totalTx - zeroOffset
        val naturalDir = if (config.rtl) -1.0 else 1.0
        val targetVec = (if (on) -naturalDir else naturalDir) * config.layout.panToggleThreshold

        val trackable = (panDelta > 0.0) != (targetVec <= 0.0)
        if (trackable && abs(panDelta) > abs(targetVec)) {
            pendingOn = !on
            pendingFromPan = true
            zeroOffset = totalTx
            setOn(pendingOn!!, animated = true, emit = false)
            pendingOn = null
        }

        knobTarget = switchKnobPositionAdjusted(true, startedOn, totalTx, config.layout, config.rtl)
        dirty = true
    }

    fun handlePointerUp(pointerId: Int, now: Double, cancelled: Boolean = false) {
        if (!pointerDown || pointerId != this.pointerId) return
        pointerDown = false
        this.pointerId = null
        pressed = false

        if (!cancelled && pendingOn != null && !pendingFromPan) {
            setOn(pendingOn!!, animated = true, emit = false)
        }
        pendingOn = null
        pendingFromPan = false
        zeroOffset = 0.0

        knobTarget = knobPositionOn(on)
        setLifted(false, now)

        if (on != lastCommittedOn) {
            lastCommittedOn = on
            onChange?.invoke(on)
        }
        dirty = true
    }

    fun step(timestamp: Double): Boolean {
        if (lastTimestamp == null) lastTimestamp = timestamp
        val dt = max(0.0, timestamp - lastTimestamp!!)
        lastTimestamp = timestamp

        val ks = config.springs.knobPosition
        val kState = SpringState(knobPosition, knobVelocity)
        Spring.fromResponse(ks.response, ks.dampingRatio).update(kState, knobTarget, dt)
        knobPosition = kState.position
        knobVelocity = kState.velocity
        val knobMoving = abs(knobPosition - knobTarget) > 0.0001 || abs(knobVelocity) > 0.001
        if (!knobMoving) {
            knobPosition = knobTarget
            knobVelocity = 0.0
        }

        wellAnim?.let { anim ->
            val stepDt = min(dt, anim.duration - anim.elapsed)
            if (stepDt > 0.0) {
                val ws = SpringState(anim.position, anim.velocity)
                anim.spring.update(ws, anim.toValue, stepDt)
                anim.position = ws.position
                anim.velocity = ws.velocity
            }
            anim.elapsed += dt
            if (anim.elapsed >= anim.duration) {
                wellAnim = null
                wellStatic = true
            }
        }

        var beforeRelease = dt
        val release = unliftDelayDeadline != null && timestamp >= unliftDelayDeadline!!
        if (release) beforeRelease = clamp(unliftDelayDeadline!! - (timestamp - dt), 0.0, dt)
        var expPending = expansion.advance(beforeRelease)
        var liftPending = lift.advance(beforeRelease)
        if (release) {
            unliftDelayDeadline = null
            actuallySetLifted(false)
            expPending = expansion.advance(dt - beforeRelease)
            liftPending = lift.advance(dt - beforeRelease)
        }
        if (!lifted && !expPending && !liftPending) lensFlex.deactivate()

        val l = config.layout
        val exp = clamp(expansion.value, 0.0, 1.0)
        val lensW = l.knobRestingWidth + (l.knobPressedWidth - l.knobRestingWidth) * exp
        val lensH = l.knobRestingHeight + (l.knobPressedHeight - l.knobRestingHeight) * exp
        val lfPrev = lensFlex.output()
        val s = effectiveScale()
        val worldCenter = Vec2(
            origin.x + (knobPosition + lfPrev.translation.x * lfPrev.scale.x) * s,
            origin.y + (l.knobCenterY + lfPrev.translation.y * lfPrev.scale.y) * s
        )
        val lf = if (config.flexEnabled) {
            lensFlex.advance(SizeD(lensW * s, lensH * s), dt, timestamp, worldCenter)
        } else {
            FlexController.AdvanceResult(FlexOutput(), true)
        }

        val active = pressed || knobMoving || wellAnim != null || lifted ||
            expPending || liftPending || unliftDelayDeadline != null || !lf.settled || dirty
        if (!active) lastTimestamp = null
        dirty = false
        return active
    }

    fun getRenderState(): SwitchRenderState {
        val l = config.layout
        val s = effectiveScale()
        val exp = clamp(expansion.value, 0.0, 1.0)
        val lensW = (l.knobRestingWidth + (l.knobPressedWidth - l.knobRestingWidth) * exp) * s
        val lensH = (l.knobRestingHeight + (l.knobPressedHeight - l.knobRestingHeight) * exp) * s
        val lf = lensFlex.output()
        val projW = lensW * lf.scale.x
        val projH = lensH * lf.scale.y
        val cx = origin.x + knobPosition * s + lf.translation.x * lf.scale.x
        val cy = origin.y + l.knobCenterY * s + lf.translation.y * lf.scale.y

        return SwitchRenderState(
            on = on,
            pressed = pressed,
            enabled = config.enabled,
            scale = s,
            wellRect = RoundedRectD(origin.x, origin.y, l.width * s, l.height * s, l.wellCornerRadius * s),
            wellStatic = wellStatic,
            wellImageX = origin.x + (wellPresentedX() - l.wellImageWidth * 0.5) * s,
            wellImageWidth = l.wellImageWidth * s,
            lensRect = RectD(cx - projW * 0.5, cy - projH * 0.5, projW, projH),
            lift = clamp(lift.value, 0.0, 1.0),
            expansion = exp,
            lensFlex = lf
        )
    }
}
