package com.glassiphy.tabbar.btn

data class ButtonSpec(
    val id: String,
    val behavior: String, // "spinner" | "swap" | "split"
    val label: String,
    val altLabel: String = "",
    val doneLabel: String = "Done",
    val height: Double = 44.0,
    val minWidth: Double = 112.0,
    val paddingX: Double = 22.0,
    val splitGap: Double = 10.0,
    val unionSmoothness: Double = 12.0
)

data class BtnLoadingConfig(
    var autoFinish: Boolean = true,
    var durationSeconds: Double = 1.8,
    var doneHoldSeconds: Double = 1.0
)

data class BtnSpinnerConfig(
    var style: String = "medium", // "medium" | "large"
    var fullLoopDuration: Double = 0.8,
    var spokeBlendAlpha: Double = 0.85,
    val stepAlphaTable: DoubleArray = doubleArrayOf(
        1.000, 0.915, 0.830, 0.745, 0.660, 0.575, 0.490, 0.405,
        0.320, 0.320, 0.320, 0.320, 0.320, 0.320, 0.320, 0.320
    )
)

data class BtnBackdropConfig(
    var mode: String = "image", // "image" | "dark" | "light"
    var fit: String = "cover"
)

data class BtnTypographyConfig(
    var buttonSize: Float = 17f,
    var buttonWeight: Int = 500
)

/**
 * 1:1 port of liquid-glass/btn/config.js
 */
data class BtnConfig(
    var theme: String = "dark",
    var displayScale: Double? = null,
    var glassVariant: String = "regular", // "regular" | "clear"
    var backdrop: BtnBackdropConfig = BtnBackdropConfig(),
    var loading: BtnLoadingConfig = BtnLoadingConfig(),
    var buttons: List<ButtonSpec> = listOf(
        ButtonSpec(id = "continue", behavior = "spinner", label = "Continue", height = 44.0, minWidth = 112.0, paddingX = 22.0),
        ButtonSpec(id = "save", behavior = "swap", label = "Save", altLabel = "Bookmarked", height = 44.0, minWidth = 88.0, paddingX = 22.0),
        ButtonSpec(id = "download", behavior = "split", label = "Download", doneLabel = "Done", height = 48.0, minWidth = 128.0, paddingX = 22.0, splitGap = 10.0, unionSmoothness = 12.0)
    ),
    var spinner: BtnSpinnerConfig = BtnSpinnerConfig(),
    var appearanceBlurRadius: Double = 10.0,
    var geometryDuration: Double = 0.416,
    var geometryBounce: Double = 0.25,
    var appearanceDuration: Double = 0.416,
    var appearanceBounce: Double = 0.25,
    var flexEnabled: Boolean = true,
    var flexVariant: String = "automatic",
    var glowEnabled: Boolean = true,
    var typography: BtnTypographyConfig = BtnTypographyConfig()
)
