package com.glassiphy.tabbar.slider

import com.glassiphy.tabbar.core.glass.ColorRgba
import com.glassiphy.tabbar.tabbar.SpringSpec

data class SliderLayoutConfig(
    var width: Double = 320.0,
    var minimumControlHeight: Double = 34.0,
    var trackHeight: Double = 6.0,
    var thumblessTrackHeight: Double = 7.0,
    var restingThumbWidth: Double = 37.0,
    var restingThumbHeight: Double = 24.0,
    var liftedThumbScale: Double = 1.55,
    var minimumThumbHitSize: Double = 48.0,
    var thumblessExpansionFactor: Double = 2.4,
    var centerOffsetY: Double = 0.0
)

data class SliderStretchConfig(
    var stretchLimitPoints: Double = 12.0,
    var rubberbandCoefficient: Double = 0.55,
    var acceleratedThumbFillRange: Double = 0.02,
    var driftFactor: Double = 0.27,
    var squishFactor: Double = 0.92,
    var minSquishPoints: Double = 4.0
)

data class SliderReleaseConfig(
    var projectionSeconds: Double = 0.099,
    var projectionThresholdPoints: Double = 10.0
)

data class SliderShadowConfig(
    var color: ColorRgba = ColorRgba(0.0, 0.0, 0.0, 1.0),
    var opacity: Double = 0.14,
    var radius: Double = 5.0,
    var offsetX: Double = 0.0,
    var offsetY: Double = 1.0
)

data class SliderColorsConfig(
    var minimumTrackTint: ColorRgba = ColorRgba(0.0, 136.0 / 255.0, 1.0, 1.0),
    var maximumTrackDark: ColorRgba = ColorRgba(1.0, 1.0, 1.0, 0.1),
    var maximumTrackLight: ColorRgba = ColorRgba(0.0, 0.0, 0.0, 0.1),
    var thumbRestingColor: ColorRgba = ColorRgba(1.0, 1.0, 1.0, 1.0),
    var thumbTintOverride: ColorRgba? = null,
    var restingShadow: SliderShadowConfig = SliderShadowConfig(),
    var disabledAlpha: Double = 0.5
)

data class SliderSpringsConfig(
    var programmatic: SpringSpec = SpringSpec(0.4, 0.8),
    var interactivePan: SpringSpec = SpringSpec(0.4, 1.0),
    var pressScale: SpringSpec = SpringSpec(0.8, 0.9),
    var lensExpansionUp: SpringSpec = SpringSpec(0.27, 0.625, 0.032),
    var lensExpansionDown: SpringSpec = SpringSpec(0.5, 0.7, 0.016),
    var lensLiftUp: SpringSpec = SpringSpec(0.27, 0.625, 0.032),
    var lensLiftDown: SpringSpec = SpringSpec(0.4, 1.0, 0.0),
    var lensHangTime: Double = 0.22
)

data class SliderLensConfig(
    var warpsContentBelow: Boolean = false,
    var smallBackgroundBlurMax: Double = 6.0,
    var smallBackgroundWarpStart: Double = 50.0,
    var smallBackgroundWarpDelta: Double = 41.0,
    var innerShadowRadius: Double = 3.0,
    var innerShadowOffsetY: Double = 7.0,
    var innerShadowOpacity: Double = 0.06
)

data class SliderBackdropConfig(
    var mode: String = "image",
    var fit: String = "cover"
)

/**
 * 1:1 port of liquid-glass/slider/config.js
 */
data class SliderConfig(
    var theme: String = "dark",
    var displayScale: Double? = null,
    var style: String = "default", // "default" | "thumbless"
    var value: Double = 0.5,
    var minimumValue: Double = 0.0,
    var maximumValue: Double = 1.0,
    var continuous: Boolean = true,
    var enabled: Boolean = true,
    var trackEnabled: Boolean = true,
    var speedMultiplier: Double = 1.0,
    var rtl: Boolean = false,
    var backdrop: SliderBackdropConfig = SliderBackdropConfig(),
    var layout: SliderLayoutConfig = SliderLayoutConfig(),
    var stretch: SliderStretchConfig = SliderStretchConfig(),
    var release: SliderReleaseConfig = SliderReleaseConfig(),
    var colors: SliderColorsConfig = SliderColorsConfig(),
    var springs: SliderSpringsConfig = SliderSpringsConfig(),
    var flexEnabled: Boolean = true,
    var flexVariant: String = "liquidLens",
    var lens: SliderLensConfig = SliderLensConfig()
)
