package com.glassiphy.tabbar.music

import com.glassiphy.tabbar.core.glass.ColorRgba
import com.glassiphy.tabbar.tabbar.TabBarConfig
import com.glassiphy.tabbar.tabbar.TabBarItem
import com.glassiphy.tabbar.tabbar.TabBarItemContentConfig
import com.glassiphy.tabbar.tabbar.TabBarLayoutConfig

data class Song(
    val id: String,
    val title: String,
    val subtitle: String,
    val explicit: Boolean,
    val coverUrl: String
) {
    val artistOnly: String
        get() = subtitle.substringBefore("·").trim()
}

data class AppMenuAction(
    val id: String,
    val label: String,
    val paths: List<String>,
    val circle: Triple<Float, Float, Float>? = null
)

object MusicData {
    const val MAX_TITLE_CHARS = 18
    const val CURRENT_SONG_TITLE = "Barsaat X Spiderman Remix"
    const val HERO_RATIO = 0.45

    fun formatSongTitle(title: String, maxChars: Int = MAX_TITLE_CHARS): String {
        val clean = title.trim()
        return if (clean.length > maxChars) "${clean.take(maxChars).trimEnd()}..." else clean
    }

    // Exact 6 songs from app/pages/home.js
    val DUMMY_SONGS = listOf(
        Song("song-1", "Barsaat", "Banjare · 2026", false, "https://picsum.photos/seed/barsaat-rain/160/160"),
        Song("song-2", "Midnight Echoes", "After Hours · 2026", true, "https://picsum.photos/seed/midnight-echo/160/160"),
        Song("song-3", "Velvet Horizon", "Slow Burn · 2025", false, "https://picsum.photos/seed/velvet-horizon/160/160"),
        Song("song-4", "City Lights Fade", "Night Drive · 2025", true, "https://picsum.photos/seed/city-lights-fade/160/160"),
        Song("song-5", "Paper Planes", "Daydream · 2024", false, "https://picsum.photos/seed/paper-planes-song/160/160"),
        Song("song-6", "Quiet Streets", "Monsoon Tape · 2024", false, "https://picsum.photos/seed/quiet-streets/160/160")
    )

    // Exact 3 menu actions from app/lib/morphMenu.js
    val MENU_ACTIONS = listOf(
        AppMenuAction(
            id = "refresh-library",
            label = "Refresh Library",
            paths = listOf("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L20 9", "M20 4v5h-5")
        ),
        AppMenuAction(
            id = "settings",
            label = "Settings",
            circle = Triple(12f, 12f, 3.1f),
            paths = listOf(
                "M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1z"
            )
        ),
        AppMenuAction(
            id = "help",
            label = "Help",
            circle = Triple(12f, 12f, 8.5f),
            paths = listOf(
                "M9.6 9.3a2.45 2.45 0 0 1 4.75.8c0 1.6-2.35 2.1-2.35 3.45",
                "M12 16.9h.01"
            )
        )
    )

    // Exact app/config.js TabBarConfig (4 tabs, 72pt height, systemRed #FF3B30)
    fun createAppTabBarConfig(): TabBarConfig = TabBarConfig(
        theme = "dark",
        idiom = "phone",
        displayScale = null,
        tintColor = ColorRgba(1.0, 59.0 / 255.0, 48.0 / 255.0, 1.0),
        layout = TabBarLayoutConfig(
            height = 72.0,
            maxWidth = 446.0,
            minWidth = 220.0,
            outerMargin = 18.0,
            verticalAlign = "bottom",
            bottomOffset = 24.0,
            horizontalPadding = 8.0,
            itemVerticalInset = 4.0,
            itemTemplateWidth = 86.0,
            itemTemplateHeight = 64.0,
            lensOutsetX = 24.0,
            lensOutsetY = 16.0,
            hitPadding = 8.0,
            rtl = false
        ),
        items = listOf(
            TabBarItem(id = "home", label = "Home", icon = "home", enabled = true),
            TabBarItem(
                id = "playlists",
                label = "Playlists",
                iconViewBox = 24f,
                iconPath = "M3.5 6.5a1 1 0 0 1 1-1h9.5a1 1 0 1 1 0 2H4.5a1 1 0 0 1-1-1zm0 4.5a1 1 0 0 1 1-1h7a1 1 0 1 1 0 2h-7a1 1 0 0 1-1-1zm0 4.5a1 1 0 0 1 1-1h4.5a1 1 0 1 1 0 2H4.5a1 1 0 0 1-1-1zm13-9.2a1 1 0 0 1 1.27-.62l3 1a1 1 0 0 1 .68.95V9.2a1 1 0 0 1-1.32.95l-1.63-.54V16a3 3 0 1 1-2-2.83V6.3z",
                enabled = true
            ),
            TabBarItem(id = "favourite", label = "Favourite", icon = "heart", enabled = true),
            TabBarItem(
                id = "equalizer",
                label = "Equalizer",
                iconViewBox = 24f,
                iconPath = "M5.5 4a1.5 1.5 0 0 1 1.5 1.5v13a1.5 1.5 0 0 1-3 0v-13A1.5 1.5 0 0 1 5.5 4zm6.5 4a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1-3 0v-9A1.5 1.5 0 0 1 12 8zm6.5-2.5A1.5 1.5 0 0 1 20 7v11.5a1.5 1.5 0 0 1-3 0V7a1.5 1.5 0 0 1 1.5-1.5z",
                enabled = true
            )
        ),
        itemContent = TabBarItemContentConfig(
            iconSize = 33.2f,
            iconCenterY = 25f,
            fontSize = 11f,
            labelY = 41.6f,
            labelBoxHeight = 14f
        ),
        initialSelectedIndex = 0
    )
}
