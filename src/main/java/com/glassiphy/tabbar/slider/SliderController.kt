package com.glassiphy.tabbar.slider

import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.FlexOutput
import com.glassiphy.tabbar.core.math.ScalarSpring
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Spring
import com.glassiphy.tabbar.core.math.SpringState
import com.glassiphy.tabbar.core.math.Vec2
import com.glassiphy.tabbar.core.math.VelocityIntegrator
import com.glassiphy.tabbar.core.math.VelocityIntegratorConfig
import com.glassiphy.tabbar.tabbar.RectD
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

data class RoundedRectD(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val radius: Double
)

data class SliderRenderState(
    val style: String,
    val bounds: RectD,
    val clipRect: RoundedRectD,
    val barRect: RoundedRectD,
    val lensRect: RectD,
    val lift: Double,
    val expansion: Double,
    val lensFlex: FlexOutput,
    val value: Double,
    val normalizedValue: Double,
    val enabled: Boolean
)

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

fun rubberbandNormalizedValue(
    rawU: Double,
    trackLength: Double,
    stretchLimitPoints: Double = 12.0,
    coeff: Double = 0.55
): Double {
    if (trackLength <= 0.0) return clamp(rawU, 0.0, 1.0)
    val s = stretchLimitPoints / trackLength
    if (rawU > 1.0) {
        val excess = rawU - 1.0
        return 1.0 + s * (1.0 - 1.0 / (coeff * (excess / s) + 1.0))
    }
    if (rawU < 0.0) {
        val excess = -rawU
        return -s * (1.0 - 1.0 / (coeff * (excess / s) + 1.0))
    }
    return rawU
}

fun remapAcceleratedBarEdge(
    edgeX: Double,
    trackWidth: Double,
    thumbWidth: Double,
    range: Double = 0.02
): Double {
    if (trackWidth <= 0.0) return edgeX
    val p = clamp(edgeX / trackWidth, 0.0, 1.0)
    val effectiveThumb = when {
        p <= range -> thumbWidth * (p / range)
        p >= 1.0 - range -> thumbWidth * ((1.0 - p) / range)
        else -> thumbWidth
    }
    return clamp(0.5 * effectiveThumb + p * (trackWidth - effectiveThumb), 0.0, trackWidth)
}

private class SliderScalarSpring(initial: Double = 0.0) {
    var value = initial
    var velocity = 0.0
    var target = initial
    var spring = Spring.fromResponse(0.4, 0.8)

    fun isAnimating() = abs(value - target) > 1e-5 || abs(velocity) > 1e-4

    fun snap(next: Double) {
        value = next; target = next; velocity = 0.0
    }

    fun retarget(next: Double, response: Double, dampingRatio: Double) {
        target = next
        spring = Spring.fromResponse(response, dampingRatio)
    }

    fun advance(dt: Double): Boolean {
        if (!isAnimating()) {
            value = target; velocity = 0.0
            return false
        }
        val st = SpringState(value, velocity)
        spring.update(st, target, dt)
        value = st.position
        velocity = st.velocity
        if (!isAnimating()) {
            value = target; velocity = 0.0
            return false
        }
        return true
    }
}

/**
 * 1:1 port of liquid-glass/slider/slider.js
 */
class SliderController(
    var config: SliderConfig,
    var onValueChange: ((Double, Double) -> Unit)? = null
) {
    var viewportWidth = 400.0
    var viewportHeight = 800.0
    var bounds = RectD(0.0, 0.0, config.layout.width, config.layout.minimumControlHeight)
        private set

    var minValue = config.minimumValue
    var maxValue = config.maximumValue
    var value = clamp(config.value, minValue, maxValue)
        private set
    var style = config.style
        private set

    private val valueSpring = SliderScalarSpring(normalizedValue())
    private val pressScaleSpring = SliderScalarSpring(1.0)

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
    private var previousPanTranslation = 0.0
    private var panTarget = normalizedValue()
    private var hasPendingNonContinuous = false
    private val velocityEstimator = VelocityIntegrator(
        VelocityIntegratorConfig(
            maximumSampleCount = 5,
            hysteresisTimeInterval = 0.05,
            positionSmoothing = 0.3,
            velocitySmoothing = 0.3,
            accelerationSmoothing = 0.3,
            directionlessAcceleration = false,
            useSampleWindowForDifferentiation = false
        )
    )
    private var lastVelocityX = 0.0
    private var lastTimestamp: Double? = null
    var dirty = true

    fun normalizedValue(): Double {
        val span = maxValue - minValue
        return if (span > 0.0) (value - minValue) / span else 0.0
    }

    fun setStyle(nextStyle: String) {
        style = if (nextStyle == "thumbless") "thumbless" else "default"
        config.style = style
        if (style == "thumbless") {
            lifted = false
            expansion.setImmediate(0.0)
            lift.setImmediate(0.0)
            lensFlex.deactivate()
        }
        pressScaleSpring.snap(
            if (pointerDown && style == "thumbless") config.layout.thumblessExpansionFactor else 1.0
        )
        dirty = true
    }

    fun setValue(nextValue: Double, animated: Boolean = false) {
        val clamped = clamp(nextValue, minValue, maxValue)
        val changed = clamped != value
        value = clamped
        val norm = normalizedValue()
        if (animated) {
            val sp = config.springs.programmatic
            valueSpring.retarget(norm, sp.response, sp.dampingRatio)
        } else {
            valueSpring.snap(norm)
        }
        dirty = true
        if (changed) onValueChange?.invoke(value, norm)
    }

    fun layout(viewportWidth: Double, viewportHeight: Double) {
        this.viewportWidth = viewportWidth
        this.viewportHeight = viewportHeight
        val l = config.layout
        val w = min(l.width, max(80.0, viewportWidth - 42.0))
        val h = l.minimumControlHeight
        bounds = RectD(
            (viewportWidth - w) * 0.5,
            (viewportHeight - h) * 0.5 + l.centerOffsetY,
            w,
            h
        )
        dirty = true
    }

    private fun nominalTrackRect(): RectD {
        val h = if (style == "thumbless") config.layout.thumblessTrackHeight else config.layout.trackHeight
        return RectD(bounds.x, bounds.y + (bounds.height - h) * 0.5, bounds.width, h)
    }

    private fun restingThumbSize() = SizeD(config.layout.restingThumbWidth, config.layout.restingThumbHeight)

    private fun liftedThumbSize(): SizeD {
        val s = restingThumbSize()
        val k = config.layout.liftedThumbScale
        return SizeD(s.width * k, s.height * k)
    }

    private data class TrackThumbGeom(
        val clipRect: RoundedRectD,
        val barRect: RoundedRectD,
        val thumbCenter: Vec2
    )

    private fun computeTrackAndThumb(): TrackThumbGeom {
        val nominal = nominalTrackRect()
        val nominalCenterX = nominal.x + nominal.width * 0.5
        val nominalCenterY = nominal.y + nominal.height * 0.5
        val isRTL = config.rtl
        val isThumbless = style == "thumbless"
        val st = config.stretch
        val stretchWidthFactor = 1.0 - st.driftFactor
        val driftTranslationFactor = st.driftFactor + 0.5

        val u = rubberbandNormalizedValue(
            valueSpring.value,
            nominal.width,
            st.stretchLimitPoints,
            st.rubberbandCoefficient
        )
        val overflow = if (u < 0.0) u else max(u - 1.0, 0.0)
        val pixelOverflow = nominal.width * overflow
        val absOverflow = abs(pixelOverflow)

        val stretchedWidth = max(0.0, nominal.width + stretchWidthFactor * absOverflow)
        val pressScale = if (isThumbless) pressScaleSpring.value else 1.0
        val expandedHeight = nominal.height * pressScale
        val minSquished = max(0.0, min(expandedHeight * st.squishFactor, expandedHeight - st.minSquishPoints))
        val tSquish = clamp(absOverflow / st.stretchLimitPoints, 0.0, 1.0)
        val squishedHeight = expandedHeight * (1.0 - tSquish) + minSquished * tSquish
        val tx = (if (isRTL) -driftTranslationFactor else driftTranslationFactor) * pixelOverflow
        val cornerRadius = min(stretchedWidth, squishedHeight) * 0.5

        val clipRect = RoundedRectD(
            nominalCenterX - stretchedWidth * 0.5 + tx,
            nominalCenterY - squishedHeight * 0.5,
            stretchedWidth,
            squishedHeight,
            cornerRadius
        )

        val hasSpan = maxValue > minValue
        val clampedU = if (hasSpan) clamp(u, 0.0, 1.0) else 0.0
        val rawMinX = if (isRTL) stretchedWidth * (1.0 - clampedU) else 0.0
        val rawMaxX = if (isRTL) stretchedWidth else stretchedWidth * clampedU
        val rest = restingThumbSize()
        val barMinX = if (isThumbless) rawMinX else remapAcceleratedBarEdge(rawMinX, stretchedWidth, rest.width, st.acceleratedThumbFillRange)
        val barMaxX = if (isThumbless) rawMaxX else remapAcceleratedBarEdge(rawMaxX, stretchedWidth, rest.width, st.acceleratedThumbFillRange)
        val barRect = RoundedRectD(clipRect.x + barMinX, clipRect.y, max(0.0, barMaxX - barMinX), squishedHeight, cornerRadius)

        val effectiveT = if (isRTL) 1.0 - clampedU else clampedU
        var thumbX = clipRect.x + (clipRect.width - rest.width) * effectiveT
        var thumbY = clipRect.y + (clipRect.height - rest.height) * 0.5
        if (!pointerDown && !valueSpring.isAnimating() && !pressScaleSpring.isAnimating()) {
            thumbX = round(thumbX)
            thumbY = round(thumbY)
        }
        return TrackThumbGeom(clipRect, barRect, Vec2(thumbX + rest.width * 0.5, thumbY + rest.height * 0.5))
    }

    private fun currentLensRect(): RectD {
        val rest = restingThumbSize()
        val liftS = liftedThumbSize()
        val exp = expansion.value
        val w = max(0.0, rest.width + (liftS.width - rest.width) * exp)
        val h = max(0.0, rest.height + (liftS.height - rest.height) * exp)
        val geom = computeTrackAndThumb()
        return RectD(geom.thumbCenter.x - w * 0.5, geom.thumbCenter.y - h * 0.5, w, h)
    }

    private fun shouldBeginAt(x: Double, y: Double): Boolean {
        if (!config.enabled) return false
        val pad = 12.0
        if (x < bounds.x - pad || x > bounds.x + bounds.width + pad ||
            y < bounds.y - pad || y > bounds.y + bounds.height + pad
        ) return false
        if (style == "thumbless" || config.trackEnabled) return true
        val lens = currentLensRect()
        val cx = lens.x + lens.width * 0.5
        val cy = lens.y + lens.height * 0.5
        val model = if (lifted) liftedThumbSize() else restingThumbSize()
        val hitW = max(config.layout.minimumThumbHitSize, model.width)
        val hitH = max(config.layout.minimumThumbHitSize, model.height)
        return x >= cx - hitW * 0.5 && x <= cx + hitW * 0.5 && y >= cy - hitH * 0.5 && y <= cy + hitH * 0.5
    }

    private fun setLifted(lifted: Boolean, now: Double) {
        if (style == "thumbless" || lifted == this.lifted) return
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
        if (!shouldBeginAt(x, y)) return false
        pointerDown = true
        this.pointerId = pointerId
        panStartX = x
        previousPanTranslation = 0.0
        velocityEstimator.reset()
        velocityEstimator.sample(Vec2(x, y), now)
        lastVelocityX = 0.0

        if (style == "thumbless") {
            val sp = config.springs.pressScale
            pressScaleSpring.retarget(config.layout.thumblessExpansionFactor, sp.response, sp.dampingRatio)
        } else {
            setLifted(true, now)
        }

        val track = nominalTrackRect()
        if ((style == "thumbless" || config.trackEnabled) && track.width > 0.0) {
            var t = clamp((x - track.x) / track.width, 0.0, 1.0)
            if (config.rtl) t = 1.0 - t
            val nextValue = minValue + t * (maxValue - minValue)
            val changed = nextValue != value
            value = nextValue
            panTarget = normalizedValue()
            val sp = config.springs.programmatic
            valueSpring.retarget(panTarget, sp.response, sp.dampingRatio)
            if (changed) {
                if (config.continuous) onValueChange?.invoke(value, panTarget)
                else hasPendingNonContinuous = true
            }
        } else {
            panTarget = valueSpring.value
        }

        if (lastTimestamp == null || now - lastTimestamp!! > 0.1) lastTimestamp = now
        dirty = true
        return true
    }

    fun handlePointerMove(x: Double, y: Double, pointerId: Int, now: Double) {
        if (!pointerDown || pointerId != this.pointerId) return
        lastVelocityX = velocityEstimator.sample(Vec2(x, y), now).velocity.x
        val track = nominalTrackRect()
        val tx = x - panStartX
        val deltaX = (tx - previousPanTranslation) * config.speedMultiplier
        previousPanTranslation = tx
        if (track.width > 0.0) {
            val signed = if (config.rtl) -deltaX else deltaX
            panTarget += signed / track.width
        }
        val sp = config.springs.interactivePan
        valueSpring.retarget(panTarget, sp.response, sp.dampingRatio)

        val clampedTarget = clamp(panTarget, 0.0, 1.0)
        val nextValue = minValue + clampedTarget * (maxValue - minValue)
        val changed = nextValue != value
        value = nextValue
        if (changed) {
            if (config.continuous) onValueChange?.invoke(value, clampedTarget)
            else hasPendingNonContinuous = true
        }
        dirty = true
    }

    fun handlePointerUp(pointerId: Int, now: Double) {
        if (!pointerDown || pointerId != this.pointerId) return
        pointerDown = false
        this.pointerId = null

        val track = nominalTrackRect()
        val sign = if (config.rtl) -1.0 else 1.0
        val vNorm = if (track.width > 0.0) (sign * lastVelocityX * config.speedMultiplier) / track.width else 0.0
        val rel = config.release
        val projected = valueSpring.value + rel.projectionSeconds * vNorm
        val candidate = if (track.width > 0.0 && abs(projected - valueSpring.value) >= rel.projectionThresholdPoints / track.width) {
            projected
        } else panTarget
        val clampedTarget = if (maxValue > minValue) clamp(candidate, 0.0, 1.0) else 0.0

        panTarget = clampedTarget
        previousPanTranslation = 0.0
        val sp = config.springs.interactivePan
        valueSpring.retarget(clampedTarget, sp.response, sp.dampingRatio)

        val nextValue = minValue + clampedTarget * (maxValue - minValue)
        val changed = nextValue != value
        value = nextValue

        if (style == "thumbless") {
            val psp = config.springs.pressScale
            pressScaleSpring.retarget(1.0, psp.response, psp.dampingRatio)
        } else {
            setLifted(false, now)
        }

        if (config.continuous) {
            if (changed) onValueChange?.invoke(value, clampedTarget)
        } else if (changed || hasPendingNonContinuous) {
            hasPendingNonContinuous = false
            onValueChange?.invoke(value, clampedTarget)
        }
        dirty = true
    }

    fun step(timestamp: Double): Boolean {
        if (lastTimestamp == null) lastTimestamp = timestamp
        val dt = max(0.0, timestamp - lastTimestamp!!)
        lastTimestamp = timestamp

        val valueMoving = if (dt > 0.0) valueSpring.advance(dt) else valueSpring.isAnimating()
        val scaleMoving = if (dt > 0.0) pressScaleSpring.advance(dt) else pressScaleSpring.isAnimating()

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

        val lensRect = currentLensRect()
        val lfPrev = lensFlex.output()
        val lensCenter = Vec2(
            lensRect.x + lensRect.width * 0.5 + lfPrev.translation.x * lfPrev.scale.x,
            lensRect.y + lensRect.height * 0.5 + lfPrev.translation.y * lfPrev.scale.y
        )
        val lf = if (config.flexEnabled) {
            lensFlex.advance(SizeD(lensRect.width, lensRect.height), dt, timestamp, lensCenter)
        } else {
            FlexController.AdvanceResult(FlexOutput(), true)
        }

        val active = valueMoving || scaleMoving || lifted || expPending || liftPending ||
            unliftDelayDeadline != null || !lf.settled || dirty
        if (!active) lastTimestamp = null
        dirty = false
        return active
    }

    fun getRenderState(): SliderRenderState {
        val geom = computeTrackAndThumb()
        val rest = restingThumbSize()
        val liftedS = liftedThumbSize()
        val exp = clamp(expansion.value, 0.0, 1.0)
        val lensW = rest.width + (liftedS.width - rest.width) * exp
        val lensH = rest.height + (liftedS.height - rest.height) * exp
        val lf = lensFlex.output()
        val projW = lensW * lf.scale.x
        val projH = lensH * lf.scale.y
        val cx = geom.thumbCenter.x + lf.translation.x * lf.scale.x
        val cy = geom.thumbCenter.y + lf.translation.y * lf.scale.y

        return SliderRenderState(
            style = style,
            bounds = bounds,
            clipRect = geom.clipRect,
            barRect = geom.barRect,
            lensRect = RectD(cx - projW * 0.5, cy - projH * 0.5, projW, projH),
            lift = clamp(lift.value, 0.0, 1.0),
            expansion = exp,
            lensFlex = lf,
            value = value,
            normalizedValue = normalizedValue(),
            enabled = config.enabled
        )
    }
}
