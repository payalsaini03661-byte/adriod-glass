package com.glassiphy.tabbar.core.glass

import com.glassiphy.tabbar.core.math.SizeD
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class ColorRgba(
    val r: Double,
    val g: Double,
    val b: Double,
    val a: Double = 1.0
)

/**
 * 1:1 port of UiUi ResolvedGlass struct (GlassMaterialProvider.h / .cpp)
 */
data class ResolvedGlass(
    var gradientOvalization: Double = 0.0,
    var innerRefractionAmount: Double = 0.0,
    var innerRefractionHeight: Double = 0.0,
    var outerRefractionAmount: Double = 0.0,
    var outerRefractionHeight: Double = 0.0,
    var outerRefractionDistance: Double = 0.0,
    var outerRefractionOpacity: Double = 0.0,
    var blurRadius: Double = 0.0,
    var blurDistance: Double = 0.0,
    var blurDistance1: Double = 0.0,
    var blurOpacity0: Double = 0.0,
    var blurOpacity1: Double = 0.0,
    var blurOpacity2: Double = 0.0,
    var blurOpacity3: Double = 0.0,
    var blurFillRadius: Double = 0.0,
    var blurFillDarkenOpacity: Double = 0.0,
    var blurFillLightenOpacity: Double = 0.0,
    var blurFillNormalOpacity: Double = 0.0,
    var faceWhite: Double = 1.0,
    var faceBlack: Double = 0.0,
    var faceSaturation: Double = 1.0,
    var faceFillOpacity: Double = 0.0,
    var faceOpacity: Double = 0.0,
    var faceMaxLuminance: Double = 1.0,
    var bleed: Double = 0.0,
    var bleedBlurRadius: Double = 0.0,
    var bleedOpacity: Double = 0.0,
    var bleedDistance: Double = 0.0,
    var bleedWhite: Double = 1.0,
    var bleedBlack: Double = 0.0,
    var bleedSaturation: Double = 1.0,
    var bleedDarkenBlend: Boolean = true,
    var ringShadowWidth: Double = 0.0,
    var ringShadowBlurRadius: Double = 0.0,
    var ringShadowOffset: Double = 0.0,
    var ringShadowOpacity: Double = 0.0,
    var ringShadowMask: Double = 1.0,
    var shadowOpacity: Double = 0.0,
    var shadowRadius: Double = 0.0,
    var shadowOffset: Double = 0.0,
    var shadowColor: ColorRgba = ColorRgba(0.0, 0.0, 0.0, 0.3),
    var lightingAmount: Double = 0.0,
    var lightingHeight: Double = 0.0,
    var lightingSpread: Double = 0.0,
    var lightingOffset: Double = 0.0,
    var lightingColorBias: Double = -0.3,
    var highlightSpread: Double = 0.0,
    var aberrationAmount: Double = 0.0,
    var aberrationOffset: Double = 0.0,
    var aberrationAngle: Double = 0.0,
    var aberrationHeight: Double = 0.0,
    var foregroundRefractionHeight: Double = 0.0,
    var foregroundRefractionOffset: Double = 0.0,
    var foregroundEdgeStart: Double = 0.0,
    var foregroundEdgeOpacityEnd: Double = 0.0,
    var contentLensingAmount: Double = 0.0,
    var contentLensingHeight: Double = 0.0
)

private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))
private fun shorterSide(size: SizeD) = max(0.0, min(size.width, size.height))
private fun highlightSpreadFn(m: Double) = lerp(80.0 * PI / 180.0, PI / 2.0, clamp((m - 96.0) / 96.0, 0.0, 1.0))

fun makeLuminanceChromaMatrix(luminanceGain: Double, chromaGain: Double, bias: Double): DoubleArray {
    val lumaDiff = luminanceGain - chromaGain
    val r = lumaDiff * 0.2126
    val g = lumaDiff * 0.7152
    val b = lumaDiff * 0.0722
    return doubleArrayOf(
        chromaGain + r, g, b, 0.0, bias,
        r, chromaGain + g, b, 0.0, bias,
        r, g, chromaGain + b, 0.0, bias,
        0.0, 0.0, 0.0, 1.0, 0.0
    )
}

// GlassLayers.cpp: highlightVibrancy
val HIGHLIGHT_VIBRANCY: DoubleArray = makeLuminanceChromaMatrix(0.912, 1.1765, 0.147)

/**
 * 1:1 port of ResolvedGlass::identity() from GlassMaterialProvider.cpp:178-195
 */
fun createIdentityGlass(): ResolvedGlass = ResolvedGlass(
    faceWhite = 1.0,
    faceSaturation = 1.0,
    ringShadowBlurRadius = 1.0,
    ringShadowMask = 1.0,
    shadowOffset = 8.0,
    lightingAmount = 0.4,
    lightingSpread = 5.0 * PI / 12.0,
    highlightSpread = 80.0 * PI / 180.0,
    aberrationAngle = PI / 2.0,
    aberrationHeight = 6.6,
    foregroundRefractionHeight = 16.0,
    foregroundRefractionOffset = -3.3,
    foregroundEdgeOpacityEnd = 1.0
)

private fun resolveRegular(size: SizeD, dark: Boolean): ResolvedGlass {
    val m = shorterSide(size)
    val t = clamp((m - 64.0) / 96.0, 0.0, 1.0)
    val bleedOpacity = (if (dark) 0.8 else 0.5) * t
    return ResolvedGlass(
        innerRefractionAmount = -min(m / 2.0, 60.0),
        innerRefractionHeight = min(m / 4.0, 20.0),
        outerRefractionAmount = max(16.0, m / 4.0),
        outerRefractionHeight = max(16.0, m / 5.0),
        outerRefractionDistance = -1.0,
        outerRefractionOpacity = 0.6,
        blurRadius = 5.0,
        blurDistance = -m / 2.0,
        blurDistance1 = -1.0,
        blurOpacity0 = 0.8 * t,
        blurOpacity1 = 0.4 * t,
        blurOpacity2 = 0.5,
        blurOpacity3 = 1.0,
        blurFillRadius = 8.0,
        blurFillDarkenOpacity = if (dark) 0.9 else 0.0,
        blurFillLightenOpacity = if (dark) 0.0 else 0.9,
        blurFillNormalOpacity = 0.5,
        faceWhite = if (dark) 1.125 else 1.03,
        faceBlack = if (dark) 0.125 else 0.4,
        faceSaturation = if (dark) 1.3 else 1.2,
        faceFillOpacity = if (dark) 0.0 else 0.2,
        faceOpacity = 1.0,
        faceMaxLuminance = if (dark) max(0.35, 0.6 * (1.0 - t)) else 0.94,
        bleed = 0.35 * m,
        bleedBlurRadius = if (t > 0.0) min(0.35 * m, 160.0) else 0.0,
        bleedOpacity = bleedOpacity,
        gradientOvalization = if (bleedOpacity > 0.0) 0.5 else 0.0,
        bleedDistance = 1.0,
        bleedWhite = if (dark) 0.5 else 1.0,
        bleedBlack = if (dark) 0.125 else 0.9,
        bleedSaturation = if (dark) 1.0 else 1.2,
        bleedDarkenBlend = !dark,
        ringShadowWidth = 4.0,
        ringShadowBlurRadius = 5.0,
        ringShadowOffset = 8.0,
        ringShadowOpacity = 0.06,
        ringShadowMask = 1.0,
        shadowOpacity = lerp(0.04, if (dark) 0.6 else 0.4, t),
        shadowRadius = lerp(4.0, 24.0, t),
        shadowOffset = 8.0,
        shadowColor = ColorRgba(0.0, 0.0, 0.0, 0.3),
        lightingAmount = 0.4,
        lightingHeight = 8.0 / 15.0,
        lightingSpread = if (dark) 5.0 * PI / 12.0 else 106.0 * PI / 180.0,
        highlightSpread = highlightSpreadFn(m),
        aberrationAmount = 0.0
    )
}

private fun resolveClear(size: SizeD): ResolvedGlass {
    val m = shorterSide(size)
    return ResolvedGlass(
        shadowColor = ColorRgba(0.0, 0.0, 0.0, 0.1),
        ringShadowMask = 0.0,
        innerRefractionAmount = -min(0.65 * m, 60.0),
        innerRefractionHeight = min(0.36 * m, 20.0),
        outerRefractionAmount = 0.2 * m,
        outerRefractionHeight = 0.125 * m,
        outerRefractionDistance = -1.0,
        blurRadius = 0.75,
        blurDistance = -m / 2.0,
        blurDistance1 = -1.0,
        blurOpacity0 = 1.0,
        blurOpacity1 = 0.5,
        blurOpacity2 = 0.5,
        blurOpacity3 = 1.0,
        faceWhite = 1.08,
        faceBlack = 0.125,
        faceSaturation = 1.06,
        faceOpacity = 1.0,
        bleedDistance = 1.0,
        bleedBlack = 0.75,
        bleedSaturation = 1.2,
        shadowOffset = 8.0,
        lightingAmount = 0.4,
        lightingHeight = 8.0 / 15.0,
        lightingSpread = 5.0 * PI / 12.0,
        highlightSpread = highlightSpreadFn(m)
    )
}

private fun resolveLens(
    size: SizeD,
    control: Boolean,
    dark: Boolean,
    displayScale: Double,
    controlTint: ColorRgba? = null
): ResolvedGlass {
    val m = shorterSide(size)
    var shadowColor = ColorRgba(0.0, 0.0, 0.0, 1.0)
    if (!control && controlTint != null) {
        val minimum = min(controlTint.r, min(controlTint.g, controlTint.b))
        val maximum = max(controlTint.r, max(controlTint.g, controlTint.b))
        val lightness = (minimum + maximum) * 0.5
        val denominator = 1.0 - abs(2.0 * lightness - 1.0)
        val factor = if (denominator > 0.0) 0.225 / denominator else 0.0
        shadowColor = ColorRgba(
            0.45 + (controlTint.r - lightness) * factor,
            0.45 + (controlTint.g - lightness) * factor,
            0.45 + (controlTint.b - lightness) * factor,
            1.0
        )
    }
    val safeScale = if (displayScale > 0.0) displayScale else 1.0
    return ResolvedGlass(
        innerRefractionAmount = max((if (control) -0.15 else -0.3) * m, -60.0),
        innerRefractionHeight = min((if (control) 0.1 else 0.18) * m, 20.0),
        outerRefractionDistance = -1.0,
        blurDistance = -10.0,
        faceBlack = if (control) 0.0 else 0.1,
        faceOpacity = 1.0,
        bleedDistance = 1.0,
        bleedDarkenBlend = !dark,
        ringShadowWidth = 4.0,
        ringShadowBlurRadius = 3.0,
        ringShadowOffset = 8.0,
        ringShadowOpacity = if (control) 0.1 else if (dark) 0.4 else 0.15,
        ringShadowMask = 0.0,
        shadowOpacity = if (control) 0.001 else 0.0018,
        shadowRadius = 8.0,
        shadowOffset = 7.0,
        shadowColor = shadowColor,
        lightingAmount = 0.5,
        lightingHeight = 1.0,
        lightingSpread = 2.0 * PI / 3.0,
        lightingOffset = -2.0 / safeScale,
        highlightSpread = highlightSpreadFn(m),
        aberrationAmount = if (control) m / 19.0 else 0.0,
        aberrationOffset = m / 1.8,
        aberrationAngle = -PI / 12.0,
        foregroundEdgeStart = -14.0,
        contentLensingAmount = if (control) -0.2 * m else 0.0,
        contentLensingHeight = if (control) 0.16 * m else 0.0
    )
}

private fun withPixelLengthLighting(glass: ResolvedGlass, displayScale: Double): ResolvedGlass {
    val pixelLength = 1.0 / (if (displayScale > 0.0) displayScale else 1.0)
    glass.lightingHeight = if (pixelLength < 0.5) 1.6 * pixelLength else pixelLength
    glass.lightingOffset = if (pixelLength < 0.5) -1.6 * pixelLength else -pixelLength
    glass.lightingColorBias = if (pixelLength < 0.5) -0.3 else -0.25
    return glass
}

fun resolveGlass(
    variant: String,
    size: SizeD,
    style: String,
    displayScale: Double = 3.0,
    controlTint: ColorRgba? = null
): ResolvedGlass {
    val dark = style == "dark"
    return when (variant) {
        "regular" -> withPixelLengthLighting(resolveRegular(size, dark), displayScale)
        "light" -> withPixelLengthLighting(resolveRegular(size, false), displayScale)
        "dark" -> withPixelLengthLighting(resolveRegular(size, true), displayScale)
        "clear" -> withPixelLengthLighting(resolveClear(size), displayScale)
        "control" -> resolveLens(size, true, dark, displayScale, null)
        "slider" -> resolveLens(size, false, dark, displayScale, controlTint)
        else -> withPixelLengthLighting(resolveRegular(size, dark), displayScale)
    }
}

fun interpolateGlass(from: ResolvedGlass, to: ResolvedGlass, p: Double): ResolvedGlass = ResolvedGlass(
    gradientOvalization = lerp(from.gradientOvalization, to.gradientOvalization, p),
    innerRefractionAmount = lerp(from.innerRefractionAmount, to.innerRefractionAmount, p),
    innerRefractionHeight = lerp(from.innerRefractionHeight, to.innerRefractionHeight, p),
    outerRefractionAmount = lerp(from.outerRefractionAmount, to.outerRefractionAmount, p),
    outerRefractionHeight = lerp(from.outerRefractionHeight, to.outerRefractionHeight, p),
    outerRefractionDistance = lerp(from.outerRefractionDistance, to.outerRefractionDistance, p),
    outerRefractionOpacity = lerp(from.outerRefractionOpacity, to.outerRefractionOpacity, p),
    blurRadius = lerp(from.blurRadius, to.blurRadius, p),
    blurDistance = lerp(from.blurDistance, to.blurDistance, p),
    blurDistance1 = lerp(from.blurDistance1, to.blurDistance1, p),
    blurOpacity0 = lerp(from.blurOpacity0, to.blurOpacity0, p),
    blurOpacity1 = lerp(from.blurOpacity1, to.blurOpacity1, p),
    blurOpacity2 = lerp(from.blurOpacity2, to.blurOpacity2, p),
    blurOpacity3 = lerp(from.blurOpacity3, to.blurOpacity3, p),
    blurFillRadius = lerp(from.blurFillRadius, to.blurFillRadius, p),
    blurFillDarkenOpacity = lerp(from.blurFillDarkenOpacity, to.blurFillDarkenOpacity, p),
    blurFillLightenOpacity = lerp(from.blurFillLightenOpacity, to.blurFillLightenOpacity, p),
    blurFillNormalOpacity = lerp(from.blurFillNormalOpacity, to.blurFillNormalOpacity, p),
    faceWhite = lerp(from.faceWhite, to.faceWhite, p),
    faceBlack = lerp(from.faceBlack, to.faceBlack, p),
    faceSaturation = lerp(from.faceSaturation, to.faceSaturation, p),
    faceFillOpacity = lerp(from.faceFillOpacity, to.faceFillOpacity, p),
    faceOpacity = lerp(from.faceOpacity, to.faceOpacity, p),
    faceMaxLuminance = lerp(from.faceMaxLuminance, to.faceMaxLuminance, p),
    bleed = lerp(from.bleed, to.bleed, p),
    bleedBlurRadius = lerp(from.bleedBlurRadius, to.bleedBlurRadius, p),
    bleedOpacity = lerp(from.bleedOpacity, to.bleedOpacity, p),
    bleedDistance = lerp(from.bleedDistance, to.bleedDistance, p),
    bleedWhite = lerp(from.bleedWhite, to.bleedWhite, p),
    bleedBlack = lerp(from.bleedBlack, to.bleedBlack, p),
    bleedSaturation = lerp(from.bleedSaturation, to.bleedSaturation, p),
    bleedDarkenBlend = to.bleedDarkenBlend,
    ringShadowWidth = lerp(from.ringShadowWidth, to.ringShadowWidth, p),
    ringShadowBlurRadius = lerp(from.ringShadowBlurRadius, to.ringShadowBlurRadius, p),
    ringShadowOffset = lerp(from.ringShadowOffset, to.ringShadowOffset, p),
    ringShadowOpacity = lerp(from.ringShadowOpacity, to.ringShadowOpacity, p),
    ringShadowMask = lerp(from.ringShadowMask, to.ringShadowMask, p),
    shadowOpacity = lerp(from.shadowOpacity, to.shadowOpacity, p),
    shadowRadius = lerp(from.shadowRadius, to.shadowRadius, p),
    shadowOffset = lerp(from.shadowOffset, to.shadowOffset, p),
    shadowColor = ColorRgba(
        r = lerp(from.shadowColor.r, to.shadowColor.r, p),
        g = lerp(from.shadowColor.g, to.shadowColor.g, p),
        b = lerp(from.shadowColor.b, to.shadowColor.b, p),
        a = lerp(from.shadowColor.a, to.shadowColor.a, p)
    ),
    lightingAmount = lerp(from.lightingAmount, to.lightingAmount, p),
    lightingHeight = lerp(from.lightingHeight, to.lightingHeight, p),
    lightingSpread = lerp(from.lightingSpread, to.lightingSpread, p),
    lightingOffset = lerp(from.lightingOffset, to.lightingOffset, p),
    lightingColorBias = lerp(from.lightingColorBias, to.lightingColorBias, p),
    highlightSpread = lerp(from.highlightSpread, to.highlightSpread, p),
    aberrationAmount = lerp(from.aberrationAmount, to.aberrationAmount, p),
    aberrationOffset = lerp(from.aberrationOffset, to.aberrationOffset, p),
    aberrationAngle = lerp(from.aberrationAngle, to.aberrationAngle, p),
    aberrationHeight = lerp(from.aberrationHeight, to.aberrationHeight, p),
    foregroundRefractionHeight = lerp(from.foregroundRefractionHeight, to.foregroundRefractionHeight, p),
    foregroundRefractionOffset = lerp(from.foregroundRefractionOffset, to.foregroundRefractionOffset, p),
    foregroundEdgeStart = lerp(from.foregroundEdgeStart, to.foregroundEdgeStart, p),
    foregroundEdgeOpacityEnd = lerp(from.foregroundEdgeOpacityEnd, to.foregroundEdgeOpacityEnd, p),
    contentLensingAmount = lerp(from.contentLensingAmount, to.contentLensingAmount, p),
    contentLensingHeight = lerp(from.contentLensingHeight, to.contentLensingHeight, p)
)

/**
 * 1:1 port of GlassMaterialProvider::ResolvedStyleProvider::resolveAdaptiveColor
 */
fun resolveAdaptiveColor(color: ColorRgba, style: String): DoubleArray {
    val minDenominator = 1.0 / 256.0
    val maxBlackClamp = 255.0 / 256.0
    val channels = doubleArrayOf(color.r, color.g, color.b)
    val maximum = max(color.r, max(color.g, color.b))
    val minimum = min(color.r, min(color.g, color.b))
    val matrix = DoubleArray(20)

    if (maximum == minimum) {
        val white = max(maximum + (1.0 - maximum) * 0.8, minDenominator)
        val black = min(maximum * 0.2, maxBlackClamp)
        val inverseWhite = 1.0 / white
        val inverseBlack = 1.0 / (1.0 - black)
        val gain = 0.25 * inverseWhite * inverseBlack
        val bias = (0.75 * maximum * inverseWhite + 1.0 - inverseWhite) * inverseBlack
        for (row in 0 until 3) {
            matrix[row * 5 + row] = gain
            matrix[row * 5 + 4] = bias
        }
    } else {
        val dark = style == "dark"
        val saturation = if (maximum > 0.0) (maximum - minimum) / maximum else 0.0
        val achromaticWeight = 1.0 - saturation
        val direction = DoubleArray(3)
        var normSquared = 0.0
        var sum = 0.0
        for (col in 0 until 3) {
            direction[col] = if (dark) channels[col] else 1.0 - channels[col]
            normSquared += direction[col] * direction[col]
            sum += direction[col]
        }
        for (row in 0 until 3) {
            val baseBias = channels[row] - (if (dark) 0.0 else 0.5)
            if (normSquared <= 1e-6) {
                matrix[row * 5 + row] = -saturation + achromaticWeight * 0.5
                matrix[row * 5 + 4] = saturation + achromaticWeight * baseBias
                continue
            }
            val projectionScale = if (dark) {
                0.5 / normSquared
            } else {
                (0.3 * (0.5 + 0.5 * channels[row])) / normSquared
            }
            for (col in 0 until 3) {
                matrix[row * 5 + col] = saturation * projectionScale * direction[col]
            }
            matrix[row * 5 + row] += achromaticWeight * 0.5
            val chromaticBias = if (dark) channels[row] else channels[row] - sum * projectionScale
            matrix[row * 5 + 4] = saturation * chromaticBias + achromaticWeight * baseBias
        }
    }
    matrix[18] = color.a
    return matrix
}
