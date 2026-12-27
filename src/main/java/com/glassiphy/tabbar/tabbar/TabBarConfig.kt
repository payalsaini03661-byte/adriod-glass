package com.glassiphy.tabbar.tabbar

import com.glassiphy.tabbar.core.glass.ColorRgba

data class TabBarItem(
    val id: String,
    val label: String,
    val icon: String = "home",
    val enabled: Boolean = true,
    val iconPath: String? = null,
    val iconViewBox: Float = 24f,
    val iconStroke: Boolean = false
)

data class SpringSpec(
    val response: Double,
    val dampingRatio: Double,
    val retargetImpulse: Double = 0.0
)

data class TabBarLayoutConfig(
    var height: Double = 62.0,
    var maxWidth: Double? = 400.0,
    var minWidth: Double = 160.0,
    var outerMargin: Double = 21.0,
    var verticalAlign: String = "center", // "center" | "bottom"
    var bottomOffset: Double = 36.0,
    var horizontalPadding: Double = 8.0,
    var itemVerticalInset: Double = 4.0,
    var itemTemplateWidth: Double = 86.0,
    var itemTemplateHeight: Double = 54.0,
    var lensOutsetX: Double = 16.0,
    var lensOutsetY: Double = 16.0,
    var hitPadding: Double = 8.0,
    var rtl: Boolean = false
)

data class TabBarItemContentConfig(
    var iconSize: Float = 28.56f,
    var iconCenterY: Float = 21f,
    var fontSize: Float = 9.5f,
    var normalWeight: Int = 600,
    var selectedWeight: Int = 600,
    var labelY: Float = 35f,
    var labelBoxHeight: Float = 12f,
    var disabledOpacity: Float = 0.35f,
    var liftContentScale: Double = 0.16
)

data class TabBarSpringsConfig(
    var positionDragging: SpringSpec = SpringSpec(0.17, 0.85),
    var positionSettling: SpringSpec = SpringSpec(0.4, 0.85),
    var lensExpansionUp: SpringSpec = SpringSpec(0.25, 1.0, 0.0),
    var lensExpansionDown: SpringSpec = SpringSpec(0.25, 1.0, 0.0),
    var lensLiftUp: SpringSpec = SpringSpec(0.25, 1.0, 0.0),
    var lensLiftDown: SpringSpec = SpringSpec(0.4, 1.0, 0.0),
    var lensHangTime: Double = 0.22,
    var lensReleaseDistance: Double = 8.0,
    var reselectCancelDistance: Double = 4.0
)

data class TabBarFlexConfig(
    var enabled: Boolean = true,
    var platterVariant: String = "automatic",
    var lensVariant: String = "liquidLens",
    var platterLiftEnabled: Boolean = true,
    var platterFlexEnabled: Boolean = true,
    var platterGlowEnabled: Boolean = true,
    var lensMovementFlexEnabled: Boolean = true,
    var lensSensitivity: Double = 1.25
)

data class TabBarLensConfig(
    var warpsContentBelow: Boolean = true,
    var backgroundWarpAmount: Double = 9.0,
    var contentDisplacementAmount: Double = -17.5,
    var restingBlurRadius: Double = 2.0,
    var innerShadowRadius: Double = 3.0,
    var innerShadowOffsetY: Double = 7.0,
    var innerShadowOpacity: Double = 0.06,
    var refractionAmountScale: Double = 1.0,
    var aberrationScale: Double = 1.0,
    var highlightScale: Double = 1.0
)

data class TabBarGlassConfig(
    var variant: String = "regular", // "regular" | "clear"
    var blurScale: Double = 1.0,
    var refractionScale: Double = 1.0,
    var bleedScale: Double = 1.0,
    var lightingScale: Double = 1.0,
    var ringShadowScale: Double = 1.0,
    var dropShadowScale: Double = 1.0,
    var faceFillOpacityOverride: Double? = null
)

data class TabBarBackdropConfig(
    var mode: String = "image", // "image" | "dark" | "light"
    var fit: String = "cover"   // "cover" | "contain"
)

/**
 * 1:1 port of liquid-glass/tabbar/config.js
 */
data class TabBarConfig(
    var theme: String = "dark", // "light" | "dark"
    var idiom: String = "phone", // "phone" | "pad"
    var displayScale: Double? = null, // null = auto (view density)
    var layout: TabBarLayoutConfig = TabBarLayoutConfig(),
    var tintColor: ColorRgba = ColorRgba(0.0, 145.0 / 255.0, 1.0, 1.0),
    var backdrop: TabBarBackdropConfig = TabBarBackdropConfig(),
    var items: List<TabBarItem> = listOf(
        TabBarItem(id = "home", label = "Home", icon = "home", enabled = true),
        TabBarItem(id = "search", label = "Search", icon = "search", enabled = true),
        TabBarItem(id = "profile", label = "Profile", icon = "profile", enabled = true)
    ),
    var initialSelectedIndex: Int = 0,
    var itemContent: TabBarItemContentConfig = TabBarItemContentConfig(),
    var springs: TabBarSpringsConfig = TabBarSpringsConfig(),
    var flex: TabBarFlexConfig = TabBarFlexConfig(),
    var lens: TabBarLensConfig = TabBarLensConfig(),
    var glass: TabBarGlassConfig = TabBarGlassConfig()
)
