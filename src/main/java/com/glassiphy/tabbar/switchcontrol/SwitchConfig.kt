package com.glassiphy.tabbar.switchcontrol

import com.glassiphy.tabbar.core.glass.ColorRgba
import com.glassiphy.tabbar.tabbar.SpringSpec

data class SwitchLayoutConfig(
    var width: Double = 63.0,
    var height: Double = 28.0,
    var wellCornerRadius: Double = 14.0,
    var wellImageWidth: Double = 630.0,
    var wellImageHeight: Double = 31.0,
    var wellImageCenterY: Double = 15.5,
    var knobMinimumPosition: Double = 20.5,
    var knobMaximumPosition: Double = 42.5,
    var knobCenterY: Double = 14.0,
    var knobRestingWidth: Double = 37.0,
    var knobRestingHeight: Double = 24.0,
    var knobPressedWidth: Double = 58.0,
    var knobPressedHeight: Double = 115.0 / 3.0,
    var panToggleThreshold: Double = 25.0,
    var rubberbandLimit: Double = 12.0,
    var rubberbandCoefficient: Double = 0.55,
    var centerOffsetY: Double = 0.0
)

data class SwitchColorsConfig(
    var offTrackLight: ColorRgba = ColorRgba(60.0 / 255.0, 60.0 / 255.0, 67.0 / 255.0, 76.0 / 255.0),
    var offTrackDark: ColorRgba = ColorRgba(235.0 / 255.0, 235.0 / 255.0, 245.0 / 255.0, 76.0 / 255.0),
    var onTintLight: ColorRgba = ColorRgba(52.0 / 255.0, 199.0 / 255.0, 89.0 / 255.0, 1.0),
    var onTintDark: ColorRgba = ColorRgba(48.0 / 255.0, 209.0 / 255.0, 88.0 / 255.0, 1.0),
    var onTintOverride: ColorRgba? = null,
    var knobRestingColor: ColorRgba = ColorRgba(1.0, 1.0, 1.0, 1.0),
    var disabledAlpha: Double = 0.5
)

data class SwitchSpringsConfig(
    var knobPosition: SpringSpec = SpringSpec(0.3, 1.0),
    var wellTowardOn: SpringSpec = SpringSpec(0.68, 1.0),
    var wellTowardOff: SpringSpec = SpringSpec(0.4, 1.0),
    var lensExpansionUp: SpringSpec = SpringSpec(0.27, 0.625, 0.032),
    var lensExpansionDown: SpringSpec = SpringSpec(0.5, 0.7, 0.016),
    var lensLiftUp: SpringSpec = SpringSpec(0.27, 0.625, 0.032),
    var lensLiftDown: SpringSpec = SpringSpec(0.4, 1.0, 0.0),
    var lensHangTime: Double = 0.22
)

data class SwitchLensConfig(
    var warpsContentBelow: Boolean = true,
    var smallBackgroundBlurMax: Double = 6.0,
    var smallBackgroundWarpStart: Double = 50.0,
    var smallBackgroundWarpDelta: Double = 41.0,
    var innerShadowRadius: Double = 3.0,
    var innerShadowOffsetY: Double = 7.0,
    var innerShadowOpacity: Double = 0.06
)

data class SwitchBackdropConfig(
    var mode: String = "image",
    var fit: String = "cover"
)

/**
 * 1:1 port of liquid-glass/switch/config.js
 */
data class SwitchConfig(
    var theme: String = "dark",
    var displayScale: Double? = null,
    var on: Boolean = false,
    var enabled: Boolean = true,
    var rtl: Boolean = false,
    var previewScale: Double = 2.0,
    var backdrop: SwitchBackdropConfig = SwitchBackdropConfig(),
    var layout: SwitchLayoutConfig = SwitchLayoutConfig(),
    var colors: SwitchColorsConfig = SwitchColorsConfig(),
    var springs: SwitchSpringsConfig = SwitchSpringsConfig(),
    var flexEnabled: Boolean = true,
    var flexVariant: String = "liquidLens",
    var lens: SwitchLensConfig = SwitchLensConfig()
)
