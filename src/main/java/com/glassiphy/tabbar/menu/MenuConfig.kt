package com.glassiphy.tabbar.menu

data class MenuItemSpec(
    val id: String,
    val label: String,
    val icon: String = "",
    val destructive: Boolean = false,
    val separatorBefore: Boolean = false
)

data class MenuBackdropConfig(
    var mode: String = "image",
    var fit: String = "cover"
)

/**
 * 1:1 port of liquid-glass/menu/config.js
 */
data class MenuConfig(
    var theme: String = "dark",
    var displayScale: Double? = null,
    var glassVariant: String = "regular", // "regular" | "clear"
    var showIcons: Boolean = true,
    var align: String = "end", // "start" | "center" | "end"
    var speed: Double = 1.0,
    var menuWidth: Double = 250.0,
    var cornerRadius: Double = 32.0,
    var padding: Double = 8.0,
    var rowHeight: Double = 44.0,
    var rowRadius: Double = 14.0,
    var triggerSize: Double = 44.0,
    var backdrop: MenuBackdropConfig = MenuBackdropConfig(),
    var items: List<MenuItemSpec> = listOf(
        MenuItemSpec("share", "Share Link", "Link"),
        MenuItemSpec("export", "Export", "Export"),
        MenuItemSpec("copy", "Copy Code", "Code"),
        MenuItemSpec("pin", "Pin to Top", "Pin"),
        MenuItemSpec("duplicate", "Duplicate", "Duplicate", separatorBefore = true),
        MenuItemSpec("sync", "Auto-Sync", "Sync"),
        MenuItemSpec("history", "History", "History"),
        MenuItemSpec("delete", "Delete", "Delete", destructive = true, separatorBefore = true)
    )
)
