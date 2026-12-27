package com.glassiphy.tabbar.core.glass

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

const val K_GLASS_FLAG_REFRACTION = 1 shl 0
const val K_GLASS_FLAG_BLUR_FILL = 1 shl 1
const val K_GLASS_FLAG_BLEED = 1 shl 2
const val K_GLASS_FLAG_RIM_HIGHLIGHT = 1 shl 3
const val K_GLASS_FLAG_RING_SHADOW = 1 shl 4
const val K_GLASS_FLAG_DROP_SHADOW = 1 shl 5
const val K_GLASS_FLAG_DISPERSION = 1 shl 6

private val K_RGB_TO_YCC = doubleArrayOf(
    0.2126, 0.7152, 0.0722, 0.0, 0.0,
    -0.1146, -0.3854, 0.5, 0.0, 0.5,
    0.5, -0.4542, -0.0458, 0.0, 0.5,
    0.0, 0.0, 0.0, 1.0, 0.0
)

private val K_YCC_TO_RGB = doubleArrayOf(
    1.0, 0.0, 1.5748, 0.0, -0.7874,
    1.0, -0.187324, -0.468124, 0.0, 0.327724,
    1.0, 1.8556, 0.0, 0.0, -0.9278,
    0.0, 0.0, 0.0, 1.0, 0.0
)

private fun multiplyColorMatrices(a: DoubleArray, b: DoubleArray): DoubleArray {
    val out = DoubleArray(20)
    for (row in 0 until 4) {
        for (col in 0 until 4) {
            var sum = 0.0
            for (k in 0 until 4) {
                sum += a[5 * row + k] * b[5 * k + col]
            }
            out[5 * row + col] = sum
        }
        var bias = a[5 * row + 4]
        for (k in 0 until 4) {
            bias += a[5 * row + k] * b[5 * k + 4]
        }
        out[5 * row + 4] = bias
    }
    return out
}

private fun matrixRow(m: DoubleArray, row: Int): FloatArray = floatArrayOf(
    m[5 * row].toFloat(),
    m[5 * row + 1].toFloat(),
    m[5 * row + 2].toFloat(),
    m[5 * row + 4].toFloat()
)

private fun clamp01(v: Double): Double = max(0.0, min(1.0, v))

fun yccComposite(white: Double, black: Double, saturation: Double, fill: ColorRgba): DoubleArray {
    val luma = DoubleArray(20)
    luma[0] = white - black
    luma[4] = black
    luma[6] = 1.0
    luma[12] = 1.0
    luma[18] = 1.0

    val chromaOffset = 0.5 - 0.5 * saturation
    val chroma = DoubleArray(20)
    chroma[0] = 1.0
    chroma[6] = saturation
    chroma[9] = chromaOffset
    chroma[12] = saturation
    chroma[14] = chromaOffset
    chroma[18] = 1.0

    val m = multiplyColorMatrices(
        K_YCC_TO_RGB,
        multiplyColorMatrices(chroma, multiplyColorMatrices(luma, K_RGB_TO_YCC))
    )
    val keep = 1.0 - fill.a
    for (i in 0 until 20) m[i] *= keep
    m[4] += fill.r
    m[9] += fill.g
    m[14] += fill.b
    m[18] += fill.a
    return m
}

data class GlassBackgroundUniforms(
    val uvMatrix: FloatArray,
    val refraction: FloatArray,
    val outerAndBlur: FloatArray,
    val blurDistances: FloatArray,
    val blurWidths: FloatArray,
    val blurFill: FloatArray,
    val faceMatrix0: FloatArray,
    val faceMatrix1: FloatArray,
    val faceMatrix2: FloatArray,
    val faceAndClamp: FloatArray,
    val bleedMatrix0: FloatArray,
    val bleedMatrix1: FloatArray,
    val bleedMatrix2: FloatArray,
    val bleedParams: FloatArray,
    val bleedBand: FloatArray,
    val dispersion: FloatArray,
    val directions: FloatArray,
    val rimGeometry: FloatArray,
    val rimStyle: FloatArray,
    val ringGeometry: FloatArray,
    val ringStyle: FloatArray,
    val shadowGeometry: FloatArray,
    val shadowBackdrop: FloatArray,
    val shadowMatrix0: FloatArray,
    val shadowMatrix1: FloatArray,
    val shadowMatrix2: FloatArray,
    val shadowBlend: FloatArray,
    val toneHold: FloatArray,
    val flags: Int
)

data class GlassForegroundUniforms(
    val uvMatrix: FloatArray,
    val refraction: FloatArray,
    val dispersion: FloatArray,
    val directions: FloatArray,
    val edgeFade: FloatArray
)

/**
 * 1:1 port of IPR Source/Core/Rendering/GlassBackgroundRender.cpp
 */
fun buildGlassBackgroundUniforms(
    glass: ResolvedGlass,
    sourceWidth: Double,
    sourceHeight: Double,
    sourceScale: Double,
    includeDropShadow: Boolean = false
): GlassBackgroundUniforms {
    val faceFillAlpha = clamp01(glass.faceFillOpacity)
    val faceMat = yccComposite(
        glass.faceWhite,
        glass.faceBlack,
        glass.faceSaturation,
        ColorRgba(faceFillAlpha, faceFillAlpha, faceFillAlpha, faceFillAlpha)
    )
    val bleedMat = yccComposite(
        glass.bleedWhite,
        glass.bleedBlack,
        glass.bleedSaturation,
        ColorRgba(0.0, 0.0, 0.0, 0.0)
    )
    val sc = glass.shadowColor
    val shadowMat = yccComposite(
        1.0, 0.0, 1.0,
        ColorRgba(sc.r * sc.a, sc.g * sc.a, sc.b * sc.a, sc.a)
    )

    val blurScale = sourceScale * 2.0
    val baseBlur = glass.blurRadius * blurScale
    val bleedBlur = (if (glass.bleedOpacity > 0.0) glass.bleedBlurRadius * 0.5 else 0.0) * blurScale
    val fillLighten = clamp01(glass.blurFillLightenOpacity)
    val fillDarken = clamp01(glass.blurFillDarkenOpacity)
    val fillNormal = clamp01(glass.blurFillNormalOpacity)
    val hasFill = fillDarken > 0.0 || fillLighten > 0.0 || fillNormal > 0.0
    val fillBlur = (if (hasFill) glass.blurFillRadius else 0.0) * blurScale
    val fillDualSum = fillLighten + fillDarken
    val effLighten = if (fillDualSum > 1.0) fillLighten / fillDualSum else fillLighten
    val effDarken = if (fillDualSum > 1.0) fillDarken / fillDualSum else fillDarken

    val blurKnots = arrayOf(
        doubleArrayOf(glass.blurDistance, glass.blurOpacity0),
        doubleArrayOf(glass.blurDistance1, glass.blurOpacity1),
        doubleArrayOf(0.0, glass.blurOpacity2),
        doubleArrayOf(0.0, glass.blurOpacity3)
    ).sortedBy { it[0] }

    val bleedOpacity = clamp01(glass.bleedOpacity)
    val ringOpacity = clamp01(glass.ringShadowOpacity)
    val shadowOpacity = if (includeDropShadow && glass.shadowRadius > 0.0) clamp01(glass.shadowOpacity) else 0.0
    val rimAmount = clamp01(glass.lightingAmount)
    val rimHeight = if (rimAmount > 0.0) glass.lightingHeight else 0.0
    val rimOffset = if (rimAmount > 0.0) glass.lightingOffset else 0.0
    val rimAngle = PI / 2.0
    val aberrationAmount = 0.0

    var flags = 0
    val variableBlur = baseBlur != 0.0 && (
        blurKnots[0][1] != blurKnots[1][1] ||
            blurKnots[1][1] != blurKnots[2][1] ||
            blurKnots[2][1] != blurKnots[3][1]
        )
    if (glass.innerRefractionAmount != 0.0 || glass.outerRefractionAmount != 0.0 || variableBlur) {
        flags = flags or K_GLASS_FLAG_REFRACTION
    }
    if (hasFill) flags = flags or K_GLASS_FLAG_BLUR_FILL
    if (bleedOpacity > 0.0) flags = flags or K_GLASS_FLAG_BLEED
    if (rimHeight > 0.0 && rimAmount > 0.0) flags = flags or K_GLASS_FLAG_RIM_HIGHLIGHT
    if (ringOpacity > 0.0 && glass.ringShadowWidth > 0.0) flags = flags or K_GLASS_FLAG_RING_SHADOW
    if (shadowOpacity > 0.0) flags = flags or K_GLASS_FLAG_DROP_SHADOW
    if (aberrationAmount != 0.0) flags = flags or K_GLASS_FLAG_DISPERSION

    return GlassBackgroundUniforms(
        uvMatrix = floatArrayOf((sourceScale / sourceWidth).toFloat(), 0f, 0f, (sourceScale / sourceHeight).toFloat()),
        refraction = floatArrayOf(
            glass.innerRefractionAmount.toFloat(),
            glass.innerRefractionHeight.toFloat(),
            glass.outerRefractionAmount.toFloat(),
            glass.outerRefractionHeight.toFloat()
        ),
        outerAndBlur = floatArrayOf(
            glass.outerRefractionDistance.toFloat(),
            0f,
            clamp01(glass.outerRefractionOpacity).toFloat(),
            baseBlur.toFloat()
        ),
        blurDistances = floatArrayOf(
            blurKnots[0][0].toFloat(), blurKnots[1][0].toFloat(),
            blurKnots[2][0].toFloat(), blurKnots[3][0].toFloat()
        ),
        blurWidths = floatArrayOf(
            blurKnots[0][1].toFloat(), blurKnots[1][1].toFloat(),
            blurKnots[2][1].toFloat(), blurKnots[3][1].toFloat()
        ),
        blurFill = floatArrayOf(fillBlur.toFloat(), effDarken.toFloat(), effLighten.toFloat(), fillNormal.toFloat()),
        faceMatrix0 = matrixRow(faceMat, 0),
        faceMatrix1 = matrixRow(faceMat, 1),
        faceMatrix2 = matrixRow(faceMat, 2),
        faceAndClamp = floatArrayOf(clamp01(glass.faceOpacity).toFloat(), clamp01(glass.faceMaxLuminance).toFloat(), 0f, 0f),
        bleedMatrix0 = matrixRow(bleedMat, 0),
        bleedMatrix1 = matrixRow(bleedMat, 1),
        bleedMatrix2 = matrixRow(bleedMat, 2),
        bleedParams = floatArrayOf(glass.bleed.toFloat(), glass.bleed.toFloat(), bleedBlur.toFloat(), bleedOpacity.toFloat()),
        bleedBand = floatArrayOf(glass.bleedDistance.toFloat(), 0f, if (glass.bleedDarkenBlend) 1f else 0f, 0f),
        dispersion = floatArrayOf(aberrationAmount.toFloat(), 20f, 0f, 0f),
        directions = floatArrayOf(cos(0.0).toFloat(), sin(0.0).toFloat(), sin(rimAngle).toFloat(), (-cos(rimAngle)).toFloat()),
        rimGeometry = floatArrayOf(rimHeight.toFloat(), rimOffset.toFloat(), cos(glass.lightingSpread).toFloat(), rimAmount.toFloat()),
        rimStyle = floatArrayOf(glass.lightingColorBias.toFloat(), if (rimOffset < 0.0) 1f else 0f, 0f, 0f),
        ringGeometry = floatArrayOf(0f, (-glass.ringShadowOffset).toFloat(), glass.ringShadowWidth.toFloat(), max(glass.ringShadowBlurRadius, 1e-4).toFloat()),
        ringStyle = floatArrayOf(ringOpacity.toFloat(), glass.ringShadowMask.toFloat(), 0f, 0f),
        shadowGeometry = floatArrayOf(0f, (-glass.shadowOffset).toFloat(), max(glass.shadowRadius, 1e-4).toFloat(), shadowOpacity.toFloat()),
        shadowBackdrop = floatArrayOf(200f, 250f, -50f, 0f),
        shadowMatrix0 = matrixRow(shadowMat, 0),
        shadowMatrix1 = matrixRow(shadowMat, 1),
        shadowMatrix2 = matrixRow(shadowMat, 2),
        shadowBlend = floatArrayOf(0f, sc.a.toFloat(), 0f, 0f),
        toneHold = floatArrayOf(0f, -2.5f, -1.5f, 0.97f),
        flags = flags
    )
}

/**
 * 1:1 port of IPR Source/Core/Rendering/GlassForegroundRender.cpp
 */
fun buildGlassForegroundUniforms(
    glass: ResolvedGlass,
    sourceWidth: Double,
    sourceHeight: Double,
    sourceScale: Double
): GlassForegroundUniforms = GlassForegroundUniforms(
    uvMatrix = floatArrayOf((sourceScale / sourceWidth).toFloat(), 0f, 0f, (sourceScale / sourceHeight).toFloat()),
    refraction = floatArrayOf(0f, glass.foregroundRefractionHeight.toFloat(), glass.foregroundRefractionOffset.toFloat(), 0f),
    dispersion = floatArrayOf(glass.aberrationAmount.toFloat(), glass.aberrationHeight.toFloat(), glass.aberrationOffset.toFloat(), 0f),
    directions = floatArrayOf(cos(0.0).toFloat(), sin(0.0).toFloat(), cos(glass.aberrationAngle).toFloat(), sin(glass.aberrationAngle).toFloat()),
    edgeFade = floatArrayOf(glass.foregroundEdgeStart.toFloat(), 0f, 1f, clamp01(glass.foregroundEdgeOpacityEnd).toFloat())
)
