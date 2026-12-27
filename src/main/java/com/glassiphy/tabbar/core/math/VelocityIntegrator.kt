package com.glassiphy.tabbar.core.math

import kotlin.math.abs

data class Vec2(val x: Double = 0.0, val y: Double = 0.0)

data class MotionSample(
    val velocity: Vec2 = Vec2(),
    val acceleration: Vec2 = Vec2()
)

data class VelocityIntegratorConfig(
    val maximumSampleCount: Int = 20,
    val hysteresisTimeInterval: Double = 0.05,
    val positionSmoothing: Double = 1.0,
    val velocitySmoothing: Double = 1.0,
    val accelerationSmoothing: Double = 1.0,
    val directionlessAcceleration: Boolean = false,
    val useSampleWindowForDifferentiation: Boolean = true
)

private fun emaFilter(input: Vec2, previous: Vec2?, weight: Double): Vec2 {
    if (previous == null) return Vec2(input.x, input.y)
    return Vec2(
        weight * input.x + (1.0 - weight) * previous.x,
        weight * input.y + (1.0 - weight) * previous.y
    )
}

/**
 * 1:1 port of Source/Animation/VelocityIntegrator/VelocityIntegrator.cpp
 */
class VelocityIntegrator(val config: VelocityIntegratorConfig = VelocityIntegratorConfig()) {
    private data class Entry(
        val timestamp: Double,
        val position: Vec2,
        var displacement: Vec2 = Vec2(),
        var motion: MotionSample = MotionSample()
    )

    private val samples = ArrayList<Entry>()
    private var positionFilter: Vec2? = null
    private var velocityFilter: Vec2? = null
    private var accelerationFilter: Vec2? = null

    fun reset() {
        samples.clear()
        positionFilter = null
        velocityFilter = null
        accelerationFilter = null
    }

    fun sample(point: Vec2, timestamp: Double): MotionSample {
        val previous = if (samples.isNotEmpty()) samples.last().motion else MotionSample()
        if (!point.x.isFinite() || !point.y.isFinite() || !timestamp.isFinite()) {
            return previous
        }

        if (samples.isNotEmpty()) {
            val dt = timestamp - samples.last().timestamp
            if (dt < 0.0001) return previous
            if (dt > config.hysteresisTimeInterval) {
                reset()
            }
        }

        positionFilter = emaFilter(point, positionFilter, config.positionSmoothing)
        val position = positionFilter!!
        val entry = Entry(timestamp = timestamp, position = position)

        if (samples.isNotEmpty()) {
            val last = if (config.useSampleWindowForDifferentiation) samples.first() else samples.last()
            val back = samples.last()
            val dt = timestamp - last.timestamp
            entry.displacement = Vec2(position.x - back.position.x, position.y - back.position.y)
            velocityFilter = emaFilter(
                Vec2((position.x - last.position.x) / dt, (position.y - last.position.y) / dt),
                velocityFilter,
                config.velocitySmoothing
            )
            val vel = velocityFilter!!
            val comp: (Double) -> Double = { v -> if (config.directionlessAcceleration) abs(v) else v }
            accelerationFilter = emaFilter(
                Vec2(
                    (comp(vel.x) - comp(last.motion.velocity.x)) / dt,
                    (comp(vel.y) - comp(last.motion.velocity.y)) / dt
                ),
                accelerationFilter,
                config.accelerationSmoothing
            )
            entry.motion = MotionSample(velocity = vel, acceleration = accelerationFilter!!)
        }

        while (
            samples.isNotEmpty() &&
            (timestamp - samples.first().timestamp > config.hysteresisTimeInterval ||
                samples.size >= config.maximumSampleCount)
        ) {
            samples.removeAt(0)
        }
        samples.add(entry)
        return entry.motion
    }
}
