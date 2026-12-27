package com.glassiphy.tabbar.core.math

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.tanh

data class SizeD(val width: Double, val height: Double)

data class FlexSpec(
    var lift: Double = 16.0,
    var threshold: Double = 6000.0,
    var normalization: Double = 10000.0,
    var movement: Double = 10.0,
    var minimum: Double = 0.9,
    var maximum: Double = 1.1,
    var response: Double = 0.4,
    var damping: Double = 0.375,
    var trackingResponse: Double = 0.262,
    var trackingDamping: Double = 0.625,
    var bigGlow: Double = 1.0,
    var littleGlow: Double = 0.3,
    var dissipation: Double = 50.0,
    var retargetImpulse: Double = 0.0
)

data class FlexOutput(
    val scale: Vec2 = Vec2(1.0, 1.0),
    val translation: Vec2 = Vec2(0.0, 0.0),
    val active: Boolean = false
)

data class GlowLocationOutput(
    val alpha: Double,
    val location: Vec2,
    val scale: Double,
    val diameter: Double
)

data class GlowOutput(
    val bigAlpha: Double,
    val little: GlowLocationOutput?,
    val tails: List<GlowLocationOutput>
)

private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

private fun softLimit(value: Double, lower: Double, upper: Double): Double {
    if (upper <= lower) return lower
    val tail = (upper - lower) / 3.0
    if (value < lower) {
        return lower + tail * tanh(0.55 * (value - lower) / tail)
    }
    if (value > upper) {
        return upper + tail * tanh(0.55 * (value - upper) / tail)
    }
    return value
}

/**
 * 1:1 port of Source/Interactions/FlexInteraction/FlexInteraction.cpp
 */
fun flexSpecification(size: SizeD, variant: String = "automatic"): FlexSpec {
    val s = FlexSpec()

    if (variant == "loupe" || variant == "liquidLens" || variant == "smallLoupe") {
        val t = when (variant) {
            "loupe" -> 1.0
            "smallLoupe" -> 0.0
            else -> clamp((min(size.width, size.height) - 37.0) / 33.0, 0.0, 1.0)
        }
        s.lift = 0.0
        s.threshold = if (variant == "smallLoupe") 6000.0 else 0.0
        s.normalization = lerp(2000.0, 2500.0, t)
        s.movement = lerp(10.0, 100.0, t)
        s.minimum = lerp(0.9, 0.75, t)
        s.maximum = lerp(1.1, 1.15, t)
        s.response = lerp(0.444, 0.5, t)
        s.trackingResponse = s.response
        s.damping = lerp(0.56, 1.0, t)
        s.trackingDamping = lerp(0.56, 0.9, t)
        s.bigGlow = 0.0
        s.littleGlow = 0.0
        s.retargetImpulse = if (variant == "smallLoupe") 0.032 else 0.0
        return s
    }

    if (variant == "ultraSmall" || (variant == "automatic" && max(size.width, size.height) < 120.0)) {
        s.threshold = 2000.0
        s.littleGlow = 1.0
        return s
    }

    val t = when (variant) {
        "large" -> 1.0
        "small" -> 0.0
        else -> clamp((min(size.width, size.height) - 44.0) / 116.0, 0.0, 1.0)
    }
    val springT = when (variant) {
        "large" -> 1.0
        "small" -> 0.0
        else -> clamp((max(size.width, size.height) - 44.0) / 116.0, 0.0, 1.0)
    }

    s.lift = lerp(16.0, 4.0, t)
    s.threshold = lerp(6000.0, 24000.0, t)
    s.movement = lerp(10.0, 5.0, t)
    s.response = lerp(0.4, 0.36, springT)
    s.damping = lerp(0.375, 0.6, springT)
    s.trackingResponse = lerp(0.262, 0.314, springT)
    s.bigGlow = lerp(1.0, 0.0, t)
    s.littleGlow = lerp(0.3, 0.2, t)
    return s
}

/**
 * 1:1 port of Source/Interactions/FlexInteraction/FlexAnimation.cpp
 */
class FlexAnimation {
    private val values = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
    private val velocities = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    private val targets = doubleArrayOf(1.0, 1.0, 0.0, 0.0)
    private var spring = Spring.fromResponse(0.4, 0.375)

    fun reset() {
        values[0] = 1.0; values[1] = 1.0; values[2] = 0.0; values[3] = 0.0
        velocities[0] = 0.0; velocities[1] = 0.0; velocities[2] = 0.0; velocities[3] = 0.0
        targets[0] = 1.0; targets[1] = 1.0; targets[2] = 0.0; targets[3] = 0.0
    }

    fun retarget(target: FlexOutput, spring: Spring, retargetImpulse: Double = 0.0): Boolean {
        val next = doubleArrayOf(target.scale.x, target.scale.y, target.translation.x, target.translation.y)
        var changed = false
        for (i in 0 until 4) {
            if (next[i] == targets[i]) continue
            changed = true
            if (retargetImpulse > 0.0) {
                velocities[i] += (next[i] - targets[i]) * (retargetImpulse * spring.stiffness)
            }
            targets[i] = next[i]
        }
        this.spring = spring
        return changed
    }

    fun advance(dt: Double): Boolean {
        var settled = true
        for (i in 0 until 4) {
            val state = SpringState(values[i], velocities[i])
            spring.update(state, targets[i], dt)
            values[i] = state.position
            velocities[i] = state.velocity
            val rests = abs(values[i] - targets[i]) < 0.00001 && abs(velocities[i]) < 0.0001
            if (rests) {
                values[i] = targets[i]
                velocities[i] = 0.0
            }
            settled = settled && rests
        }
        return settled
    }

    fun output(): FlexOutput = FlexOutput(
        scale = Vec2(values[0], values[1]),
        translation = Vec2(values[2], values[3])
    )
}

/**
 * 1:1 port of FlexController in Source/Interactions/FlexInteraction/FlexInteraction.cpp
 */
class FlexController(
    var variant: String = "automatic",
    val sources: Int = 1 // bit 0: contact/lift, bit 1: movement
) {
    private data class GlowTail(
        val location: Vec2,
        var opacity: Double,
        var opacityVelocity: Double,
        var scale: Double,
        var scaleVelocity: Double
    )

    data class AdvanceResult(val output: FlexOutput, val settled: Boolean)

    private val animation = FlexAnimation()
    private val integrator = VelocityIntegrator(
        VelocityIntegratorConfig(
            maximumSampleCount = 5,
            hysteresisTimeInterval = 0.05,
            positionSmoothing = 0.3,
            velocitySmoothing = 0.3,
            accelerationSmoothing = 0.3,
            directionlessAcceleration = true,
            useSampleWindowForDifferentiation = false
        )
    )

    var active = false
    private var contactSampled = false
    private var releaseAfterSample = false
    var liftEnabled = true
    var flexEnabled = true
    var sensitivity = 1.0
    var translation = Vec2()
    var internalTranslation = Vec2()
    private var lastMovement = MotionSample()
    private var movementSampleTime: Double? = null

    // Glow state (FlexInteraction.cpp:630-725)
    var glowEnabled = false
    private var glowActive = false
    private var glowTarget = 0.0
    private var glowOpacity = 0.0
    private var glowVelocity = 0.0
    private var littleOpacity = 0.0
    private var littleVelocity = 0.0
    private var glowLocation = Vec2()
    private var glowTargetLocation = Vec2()
    private var glowLocationVelocity = Vec2()
    private var glowScale = 1.0
    private var glowScaleVelocity = 0.0
    private var dissipated = false
    private val glowTails = ArrayList<GlowTail>()

    fun showGlow(location: Vec2) {
        if (!glowEnabled) return
        if (glowActive && littleOpacity > 0.001) {
            glowTails.add(
                GlowTail(
                    location = Vec2(glowLocation.x, glowLocation.y),
                    opacity = littleOpacity,
                    opacityVelocity = littleVelocity,
                    scale = glowScale,
                    scaleVelocity = glowScaleVelocity
                )
            )
        }
        glowActive = true
        littleOpacity = 0.0
        littleVelocity = 0.0
        glowScale = 1.0
        glowScaleVelocity = 0.0
        dissipated = false
        glowLocation = Vec2(location.x, location.y)
        glowTargetLocation = Vec2(location.x, location.y)
        glowLocationVelocity = Vec2()
        glowTarget = 1.0
    }

    fun setGlowContact(location: Vec2, dissipated: Boolean = false) {
        if (!glowEnabled || !glowActive) return
        glowTargetLocation = Vec2(location.x, location.y)
        if (dissipated) this.dissipated = true
    }

    fun endGlow() {
        glowTarget = 0.0
    }

    private fun updateGlow(dt: Double) {
        if (!glowActive && glowTails.isEmpty()) return

        val tailSpring = Spring.fromResponse(0.5, 1.0)
        val iterator = glowTails.iterator()
        while (iterator.hasNext()) {
            val tail = iterator.next()
            val os = SpringState(tail.opacity, tail.opacityVelocity)
            tailSpring.update(os, 0.0, dt)
            tail.opacity = os.position
            tail.opacityVelocity = os.velocity

            val ss = SpringState(tail.scale, tail.scaleVelocity)
            tailSpring.update(ss, 4.0, dt)
            tail.scale = ss.position
            tail.scaleVelocity = ss.velocity

            if (tail.opacity <= 0.001) {
                iterator.remove()
            }
        }

        if (glowActive) {
            val opState = SpringState(glowOpacity, glowVelocity)
            Spring.fromResponse(if (glowTarget > 0.0) 0.1 else 0.5, 1.0).update(opState, glowTarget, dt)
            glowOpacity = opState.position
            glowVelocity = opState.velocity

            val litState = SpringState(littleOpacity, littleVelocity)
            Spring.fromResponse(if (dissipated || glowTarget == 0.0) 0.5 else 0.1, 1.0)
                .update(litState, glowTarget * (if (dissipated) 0.5 else 1.0), dt)
            littleOpacity = litState.position
            littleVelocity = litState.velocity

            val trackSpring = Spring.fromResponse(0.15, 1.0)
            val lx = SpringState(glowLocation.x, glowLocationVelocity.x)
            val ly = SpringState(glowLocation.y, glowLocationVelocity.y)
            trackSpring.update(lx, glowTargetLocation.x, dt)
            trackSpring.update(ly, glowTargetLocation.y, dt)
            glowLocation = Vec2(lx.position, ly.position)
            glowLocationVelocity = Vec2(lx.velocity, ly.velocity)

            val scState = SpringState(glowScale, glowScaleVelocity)
            val scTarget = if (glowTarget == 0.0) 4.0 else if (dissipated) 2.0 else 1.0
            Spring.fromResponse(if (dissipated || glowTarget == 0.0) 0.5 else 0.1, 1.0).update(scState, scTarget, dt)
            glowScale = scState.position
            glowScaleVelocity = scState.velocity

            if (glowTarget == 0.0 && glowOpacity < 0.001 && glowTails.isEmpty()) {
                glowActive = false
                glowOpacity = 0.0
                littleOpacity = 0.0
                glowVelocity = 0.0
                littleVelocity = 0.0
            }
        }
    }

    fun glowOutput(size: SizeD): GlowOutput? {
        if (!glowActive && glowTails.isEmpty()) return null
        val s = flexSpecification(size, variant)
        val diameter = min(160.0, 1.5 * min(size.width, size.height))
        return GlowOutput(
            bigAlpha = s.bigGlow * max(0.0, glowOpacity),
            little = if (glowActive) GlowLocationOutput(
                alpha = s.littleGlow * max(0.0, littleOpacity),
                location = glowLocation,
                scale = glowScale,
                diameter = diameter
            ) else null,
            tails = glowTails.map { tail ->
                GlowLocationOutput(
                    alpha = s.littleGlow * max(0.0, tail.opacity),
                    location = tail.location,
                    scale = tail.scale,
                    diameter = diameter
                )
            }
        )
    }

    fun activate() {
        if (!active) {
            active = true
            contactSampled = false
            releaseAfterSample = false
            integrator.reset()
            movementSampleTime = null
            lastMovement = MotionSample()
        }
    }

    fun endContact(cancelled: Boolean = false) {
        translation = Vec2()
        internalTranslation = Vec2()
        if (!cancelled && active && !contactSampled) {
            releaseAfterSample = true
            return
        }
        deactivate()
    }

    fun deactivate() {
        releaseAfterSample = false
        active = false
        translation = Vec2()
        internalTranslation = Vec2()
        integrator.reset()
        movementSampleTime = null
        lastMovement = MotionSample()
        glowTarget = 0.0
    }

    private fun computeTarget(size: SizeD, movement: MotionSample): FlexOutput {
        if (!active || size.width <= 0.0 || size.height <= 0.0) {
            return FlexOutput(active = active)
        }
        val s = flexSpecification(size, variant)
        var sx = 1.0
        var sy = 1.0
        var tx = 0.0
        var ty = 0.0

        if ((sources and 1) != 0) {
            val lift = if (liftEnabled) 1.0 + s.lift / max(size.width, size.height) else 1.0
            sx = lift
            sy = lift
            if (flexEnabled && s.threshold > 0.0) {
                val amount: (Double, Double) -> Double = { total, inside ->
                    (abs(total) - abs(inside) + abs(inside) * 0.25) / s.threshold
                }
                val ax = amount(translation.x, internalTranslation.x)
                val ay = amount(translation.y, internalTranslation.y)
                sx += ax - ay
                sy += ay - ax
                tx = size.width * sign(if (translation.x == 0.0) 1.0 else translation.x) * ax
                ty = size.height * sign(if (translation.y == 0.0) 1.0 else translation.y) * ay
            }
        }

        if (flexEnabled && (sources and 2) != 0) {
            val lx = max(s.minimum, 1.0 - s.movement / size.width)
            val ux = min(s.maximum, 1.0 + s.movement / size.width)
            val ly = max(s.minimum, 1.0 - s.movement / size.height)
            val uy = min(s.maximum, 1.0 + s.movement / size.height)
            val norm = s.normalization / max(0.1, sensitivity)
            val ax = movement.acceleration.x / norm
            val ay = movement.acceleration.y / norm
            val xx = softLimit(1.0 + ax * (ux - 1.0), lx, ux)
            val xy = softLimit(1.0 + ax * (ly - 1.0), ly, uy)
            val yy = softLimit(1.0 + ay * (uy - 1.0), ly, uy)
            val yx = softLimit(1.0 + ay * (lx - 1.0), lx, ux)
            sx += xx + yx - 2.0
            sy += xy + yy - 2.0
            val svx = if (movement.velocity.x >= 0.0) 1.0 else -1.0
            val svy = if (movement.velocity.y >= 0.0) 1.0 else -1.0
            tx += (1.0 - xx) * size.width * 0.5 * svx
            ty += (1.0 - yy) * size.height * 0.5 * svy
        }

        return FlexOutput(scale = Vec2(sx, sy), translation = Vec2(tx, ty), active = active)
    }

    fun advance(size: SizeD, dt: Double, timestamp: Double, centerPoint: Vec2? = null): AdvanceResult {
        var movement = MotionSample()
        if (active && centerPoint != null && (sources and 2) != 0) {
            val minInterval = 0.4 / 120.0
            if (movementSampleTime == null || timestamp - movementSampleTime!! >= minInterval) {
                var m = integrator.sample(centerPoint, timestamp)
                movementSampleTime = timestamp
                if (abs(m.velocity.x) < 1e-3 && abs(m.velocity.y) < 1e-3) {
                    m = m.copy(velocity = Vec2())
                }
                if (abs(m.acceleration.x) < 1e-3 && abs(m.acceleration.y) < 1e-3) {
                    m = m.copy(acceleration = Vec2())
                }
                lastMovement = m
                movement = m
            } else {
                movement = lastMovement
            }
        }
        val s = flexSpecification(size, variant)
        val tracking = active
        val spring = Spring.fromResponse(
            if (tracking) s.trackingResponse else s.response,
            if (tracking) s.trackingDamping else s.damping
        )
        val rested = animation.advance(dt)
        val desired = computeTarget(size, movement)
        val changed = animation.retarget(desired, spring, s.retargetImpulse)
        val settled = !changed && rested
        if (!active && settled) {
            animation.reset()
        }
        updateGlow(dt)
        if (active && dt > 0.0) {
            contactSampled = true
            if (releaseAfterSample) {
                releaseAfterSample = false
                deactivate()
            }
        }
        val out = animation.output().copy(active = active)
        val glowPending = glowActive || glowTails.isNotEmpty()
        return AdvanceResult(output = out, settled = settled && !active && !glowPending)
    }

    fun output(): FlexOutput = animation.output().copy(active = active)
}
