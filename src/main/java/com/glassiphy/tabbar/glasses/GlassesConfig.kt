package com.glassiphy.tabbar.glasses

data class GlassCardSpec(
    val id: String,
    val title: String,
    val variant: String, // "regular" | "clear"
    val interactive: Boolean
)

data class GlassPillSpec(
    val id: String,
    val label: String,
    val variant: String, // "regular" | "clear"
    val interactive: Boolean,
    val group: String    // "regular" | "clear"
)

data class GlassesLayoutConfig(
    var maxContentWidth: Double = 960.0,
    var outerMargin: Double = 24.0,
    var gridGap: Double = 12.0,
    var cardHeight: Double = 88.0,
    var cardRadius: Double = 22.0,
    var stageHeight: Double = 80.0,
    var pillHeight: Double = 52.0,
    var pillMaxWidth: Double = 156.0,
    var pillMinWidth: Double = 80.0,
    var mergeGap: Double = 10.0,
    var clearGap: Double = 16.0,
    var smoothness: Double = 12.0
)

data class GlassesBackdropConfig(
    var mode: String = "image", // "image" | "dark" | "light"
    var fit: String = "cover"
)

data class GlassesTypographyConfig(
    var titleSize: Float = 14f,
    var buttonSize: Float = 14f
)

/**
 * 1:1 port of liquid-glass/glasses/config.js
 */
data class GlassesConfig(
    var theme: String = "dark",
    var displayScale: Double? = null,
    var backdrop: GlassesBackdropConfig = GlassesBackdropConfig(),
    var layout: GlassesLayoutConfig = GlassesLayoutConfig(),
    var cards: List<GlassCardSpec> = listOf(
        GlassCardSpec("reg", "Regular", "regular", false),
        GlassCardSpec("clr", "Clear", "clear", false),
        GlassCardSpec("int-reg", "Interactive Regular", "regular", true),
        GlassCardSpec("int-clr", "Interactive Clear", "clear", true)
    ),
    var buttons: List<GlassPillSpec> = listOf(
        GlassPillSpec("btn-reg-a", "Regular A", "regular", true, "regular"),
        GlassPillSpec("btn-reg-b", "Regular B", "regular", true, "regular"),
        GlassPillSpec("btn-clr", "Clear", "clear", true, "clear")
    ),
    var flexEnabled: Boolean = true,
    var flexVariant: String = "automatic",
    var glowEnabled: Boolean = true,
    var typography: GlassesTypographyConfig = GlassesTypographyConfig()
)
