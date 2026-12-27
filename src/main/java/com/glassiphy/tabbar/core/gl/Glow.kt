package com.glassiphy.tabbar.core.gl

import android.opengl.GLES30
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val GLOW_COVERAGE_SIDE = 96
const val GLOW_COVERAGE_EXTENT = 3.0

/**
 * 1:1 port of GlowCoverage & GlowView color matrices from
 * UiUi-main/Source/Interactions/FlexInteraction/FlexInteraction.cpp:105-225
 */
object Glow {
    fun makeSaturationMatrix(amount: Double): DoubleArray {
        val s = max(amount, 0.0)
        val invS = 1.0 - s
        val r = 0.2126 * invS
        val g = 0.7152 * invS
        val b = 0.0722 * invS
        return doubleArrayOf(
            r + s, g, b, 0.0, 0.0,
            r, g + s, b, 0.0, 0.0,
            r, g, b + s, 0.0, 0.0,
            0.0, 0.0, 0.0, 1.0, 0.0
        )
    }

    fun makeBigGlowMatrix(): DoubleArray {
        val m = makeSaturationMatrix(1.2)
        m[4] = 0.05
        m[9] = 0.05
        m[14] = 0.05
        return m
    }

    fun makeLittleGlowMatrix(dark: Boolean): DoubleArray {
        val white = if (dark) 0.75 else 0.4
        val gain = 1.0 / (1.0 - min(white, 255.0 / 256.0))
        val m = makeSaturationMatrix(1.5)
        for (row in 0 until 3) {
            m[row * 5 + 0] *= gain
            m[row * 5 + 1] *= gain
            m[row * 5 + 2] *= gain
        }
        return m
    }

    /**
     * Exact 96x96 RGBA radial coverage of a disk of radius 1/2 blurred with Gaussian deviation 1/2.
     */
    fun buildGlowCoveragePixels(): ByteArray {
        val side = GLOW_COVERAGE_SIDE
        val extent = GLOW_COVERAGE_EXTENT
        val tableSize = 256
        val samples = 48
        val maximum = extent * 0.5 * sqrt(2.0)
        val table = DoubleArray(tableSize)

        for (index in 0 until tableSize) {
            val distance = (maximum * index) / (tableSize - 1)
            var sum = 0.0
            for (i in 0 until samples) {
                val x = -0.5 + (i + 0.5) / samples
                for (j in 0 until samples) {
                    val y = -0.5 + (j + 0.5) / samples
                    if (x * x + y * y <= 0.25) {
                        val dx = x - distance
                        sum += exp(-(dx * dx + y * y) * 2.0)
                    }
                }
            }
            table[index] = (sum / (samples * samples)) * (2.0 / Math.PI)
        }

        val pixels = ByteArray(side * side * 4)
        for (y in 0 until side) {
            for (x in 0 until side) {
                val u = ((x + 0.5) / side - 0.5) * extent
                val v = ((y + 0.5) / side - 0.5) * extent
                val position = (hypot(u, v) / maximum) * (tableSize - 1)
                val lower = min(tableSize - 2, floor(position).toInt())
                val fraction = max(0.0, min(1.0, position - lower))
                val coverage = table[lower] + (table[lower + 1] - table[lower]) * fraction
                val value = max(0.0, min(1.0, coverage)).times(255.0).roundToInt().toByte()
                val offset = (y * side + x) * 4
                pixels[offset] = value
                pixels[offset + 1] = value
                pixels[offset + 2] = value
                pixels[offset + 3] = value
            }
        }
        return pixels
    }

    fun createGlowCoverageTexture(): Int {
        val pixels = buildGlowCoveragePixels()
        val buf = ByteBuffer.allocateDirect(pixels.size)
        buf.put(pixels)
        buf.position(0)

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            GLOW_COVERAGE_SIDE,
            GLOW_COVERAGE_SIDE,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            buf
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex[0]
    }
}
