package com.glassiphy.tabbar.core.math

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAU = 2.0 * PI

data class SpringState(
    var position: Double,
    var velocity: Double = 0.0
)

/**
 * 1:1 port of UiUi/Animation/Spring.h and Source/Animation/Spring.cpp
 * Exact analytic damped harmonic oscillator supporting underdamped (omega > 0),
 * critically damped (omega == 0), and overdamped (omega < 0) modes.
 */
class Spring(
    val angularFrequency: Double = 0.0,
    val decayConstant: Double = 0.0,
    val mass: Double = 1.0
) {
    val stiffness: Double
        get() = mass * (angularFrequency * abs(angularFrequency) + decayConstant * decayConstant)

    val damping: Double
        get() = decayConstant * 2.0 * mass

    val response: Double
        get() = TAU / sqrt(decayConstant * decayConstant + angularFrequency * abs(angularFrequency))

    val dampingRatio: Double
        get() = decayConstant * response / TAU

    /**
     * Starts at zero; target is delta from current position. Time in seconds.
     */
    fun value(target: Double, initialVelocity: Double, time: Double): Double {
        val w = angularFrequency
        val d = decayConstant
        if (w > 0.0) {
            val angle = w * time
            val displacement = ((target * d - initialVelocity) * (sin(angle) / w)) + target * cos(angle)
            return target - displacement * exp(-d * time)
        }
        if (w < 0.0) {
            val slow = -w - d
            val exp1 = exp(slow * time)
            val exp2 = exp((w - d) * time)
            val factor = (d - w) * exp1 + slow * exp2
            return target * (factor / (w * 2.0) + 1.0) - initialVelocity * ((exp1 - exp2) / (w * 2.0))
        }
        val displacement = target + (target * d - initialVelocity) * time
        return target - displacement * exp(-d * time)
    }

    fun velocity(target: Double, initialVelocity: Double, time: Double): Double {
        val w = angularFrequency
        val d = decayConstant
        if (w > 0.0) {
            val exponential = exp(-d * time)
            val sine = sin(w * time)
            val cosine = cos(w * time)
            val targetTerm = target * ((w * sine + d * cosine) * exponential)
            val factor = ((d * sine - w * cosine) * exponential) / w
            return (target * d - initialVelocity) * factor + targetTerm
        }
        if (w < 0.0) {
            val slow = -w - d
            val fast = w - d
            val term1 = slow * exp(slow * time)
            val term2 = fast * exp(fast * time)
            val factor = ((d - w) * term1 + slow * term2) / (w * 2.0)
            return target * factor - initialVelocity * ((term1 - term2) / (w * 2.0))
        }
        val exponential = exp(-d * time)
        return (target * d - initialVelocity) * ((d * time - 1.0) * exponential) + target * (d * exponential)
    }

    /**
     * Advances [state] in place, retaining velocity across target changes.
     */
    fun update(state: SpringState, target: Double, deltaTime: Double) {
        val delta = target - state.position
        val nextVelocity = velocity(delta, state.velocity, deltaTime)
        val deltaValue = value(delta, state.velocity, deltaTime)
        state.position += deltaValue
        state.velocity = nextVelocity
    }

    companion object {
        fun fromDurationBounce(duration: Double = 0.5, bounce: Double = 0.0): Spring {
            var factor = -TAU
            var ratio = Double.POSITIVE_INFINITY
            if (bounce > -1.0) {
                ratio = 1.0
                if (bounce < 0.0) {
                    ratio = 1.0 / (bounce + 1.0)
                } else if (bounce != 0.0) {
                    ratio = 0.0
                    if (bounce <= 1.0) {
                        ratio = 1.0 - bounce
                    }
                }
                if (ratio <= 1.0) {
                    factor = TAU
                }
            }
            val angularFrequency = sqrt(abs(1.0 - ratio * ratio)) * factor / duration
            val decayConstant = ratio * TAU / duration
            return Spring(angularFrequency, decayConstant, 1.0)
        }

        fun fromResponse(response: Double, dampingRatio: Double): Spring {
            val safeResponse = max(1e-5, response)
            val factor = if (dampingRatio > 1.0) -TAU else TAU
            return Spring(
                factor * sqrt(abs(1.0 - dampingRatio * dampingRatio)) / safeResponse,
                TAU * dampingRatio / safeResponse,
                1.0
            )
        }

        fun fromPhysical(
            mass: Double,
            stiffness: Double,
            damping: Double,
            allowOverdamping: Boolean = false
        ): Spring {
            val naturalFrequency = sqrt(stiffness / mass)
            val decay = damping / (2.0 * mass)
            if (decay > naturalFrequency && !allowOverdamping) {
                return Spring(0.0, naturalFrequency, mass)
            }
            val oscillation = sqrt(abs(stiffness / mass - decay * decay))
            return Spring(if (decay > naturalFrequency) -oscillation else oscillation, decay, mass)
        }
    }
}

/**
 * 1:1 port of ScalarSpring in Source/Views/LiquidLens/LiquidLensView.cpp
 */
class ScalarSpring(initial: Double = 0.0) {
    var value: Double = initial
    var velocity: Double = 0.0
    var target: Double = initial
    var spring: Spring = Spring.fromResponse(0.25, 1.0)

    fun retarget(next: Double, response: Double, damping: Double, impulse: Double = 0.0) {
        val frequency = TAU / max(1e-5, response)
        velocity += (next - target) * frequency * frequency * impulse
        target = next
        spring = Spring.fromResponse(response, damping)
    }

    fun setImmediate(next: Double) {
        value = next
        target = next
        velocity = 0.0
    }

    fun advance(dt: Double): Boolean {
        val s = SpringState(value, velocity)
        spring.update(s, target, dt)
        value = s.position
        velocity = s.velocity
        if (abs(value - target) < 0.00001 && abs(velocity) < 0.0001) {
            value = target
            velocity = 0.0
            return false
        }
        return true
    }
}
