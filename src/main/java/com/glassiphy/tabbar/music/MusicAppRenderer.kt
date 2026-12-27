package com.glassiphy.tabbar.music

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.graphics.PathParser
import com.glassiphy.tabbar.core.gl.GLOW_COVERAGE_EXTENT
import com.glassiphy.tabbar.core.gl.GlProgram
import com.glassiphy.tabbar.core.gl.GlUtils
import com.glassiphy.tabbar.core.gl.Glow
import com.glassiphy.tabbar.core.gl.PixelRect
import com.glassiphy.tabbar.core.gl.RenderTarget
import com.glassiphy.tabbar.core.glass.GlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.HIGHLIGHT_VIBRANCY
import com.glassiphy.tabbar.core.glass.buildGlassBackgroundUniforms
import com.glassiphy.tabbar.core.glass.buildGlassForegroundUniforms
import com.glassiphy.tabbar.core.glass.createIdentityGlass
import com.glassiphy.tabbar.core.glass.interpolateGlass
import com.glassiphy.tabbar.core.glass.resolveAdaptiveColor
import com.glassiphy.tabbar.core.glass.resolveGlass
import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Vec2
import com.glassiphy.tabbar.core.shaders.MAX_GLASS_GROUP_PLATTERS
import com.glassiphy.tabbar.core.shaders.Shaders
import com.glassiphy.tabbar.menu.MorphBlobShape
import com.glassiphy.tabbar.menu.UiUiLiquidMorph
import com.glassiphy.tabbar.tabbar.RectD
import com.glassiphy.tabbar.tabbar.TabBarController
import com.glassiphy.tabbar.tabbar.TabBarItem
import com.glassiphy.tabbar.tabbar.TabContentRenderer
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Single-context OpenGL ES 3.0 renderer for the complete 1:1 Liquid Glass Music App (app/):
 *  - Dynamic Hero Backdrop (dominant color + progressive blur fade + adaptive ink)
 *  - Live scrollable Top Songs list rendered INTO rtBackdrop so Mini Player & TabBar refract it!
 *  - Home Hero overlay (truncated title, Info, Play/Pause w/ Flex, Star)
 *  - Bottom 4-tab Liquid Glass TabBar (exact app/config.js + widened lens + systemRed tint)
 *  - Floating Mini Player pill (real GLES 3.0 regular glass + Flex)
 *  - TopBar Search circle + Share/••• pill + UiUiLiquidMorph (20pt sdfUnion) dropdown menu
 */
class MusicAppRenderer(
    private val context: Context,
    private val onEvent: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newFixedThreadPool(2)

    val tabConfig = MusicData.createAppTabBarConfig()
    val tabController: TabBarController = object : TabBarController(tabConfig, null) {
        // Not overriding; we wrap sizing right below via helper
    }

    private var activeTabId = "home"
    private var currentSong: Song = MusicData.DUMMY_SONGS.first()
    private var isPlaying = false
    private var isHeroPlaying = false
    private var isStarred = false

    private var demoCover: Bitmap? = null
    private val songCovers = HashMap<String, Bitmap>()
    private val heroBackdrop = HeroBackdrop(MusicData.HERO_RATIO)

    // Scroll state for Top Songs
    private var scrollY = 0.0
    private var scrollVelocity = 0.0
    private var maxScrollY = 0.0
    private var isScrolling = false
    private var scrollMoved = false
    private var scrollDownX = 0.0
    private var scrollDownY = 0.0
    private var scrollLastY = 0.0
    private var scrollLastTime = 0.0

    // Interactive FlexControllers
    private val searchFlex = FlexController("automatic", 1).apply { glowEnabled = true }
    private val miniFlex = FlexController("automatic", 1).apply { glowEnabled = true }
    private val heroPlayFlex = FlexController("automatic", 1).apply { glowEnabled = true }

    // Morph Menu state
    private val menuMorph = UiUiLiquidMorph()
    private var menuOpen = false
    private var menuHoverIndex = -1
    private val rectBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS * 4)
    private val radiiBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS)
    private val iconPathCache = HashMap<String, Path>()

    // Pointer routing
    private enum class DragTarget { NONE, TABBAR, SEARCH, MINI, HERO_PLAY, MENU, SCROLL }
    private var dragTarget = DragTarget.NONE
    private var dragStartPt = Vec2()
    private var dragPointerId = -1

    // Layout metrics (logical dp)
    private var vw = 400.0
    private var vh = 800.0
    private var dpr = 2.0
    private var topSafe = 36.0
    private var bottomSafe = 16.0

    // GL objects (single context!)
    private var vao = 0
    private lateinit var progBlit: GlProgram
    private lateinit var progGlassBg: GlProgram
    private lateinit var progGlassFg: GlProgram
    private lateinit var progHighlight: GlProgram
    private lateinit var progGroupBg: GlProgram
    private lateinit var progGroupHl: GlProgram
    private lateinit var progWarp: GlProgram
    private lateinit var progVibrant: GlProgram
    private lateinit var progResting: GlProgram
    private lateinit var progInnerShadow: GlProgram
    private lateinit var progDownsample: GlProgram
    private lateinit var progGlow: GlProgram
    private var glowCoverageTex = 0
    private val bigGlowMatrix = Glow.makeBigGlowMatrix()
    private val littleGlowMatrixDark = Glow.makeLittleGlowMatrix(true)

    private lateinit var rtBackdrop: RenderTarget
    private lateinit var rtPlatter: RenderTarget
    private lateinit var rtScene: RenderTarget
    private lateinit var rtLensBg: RenderTarget
    private lateinit var rtLensComposite: RenderTarget
    private lateinit var rtWarped: RenderTarget
    private lateinit var rtWarped2: RenderTarget
    private lateinit var rtScratch: RenderTarget

    private val contentRenderer = TabContentRenderer()
    private var normalContentTex = 0
    private var selectedContentTex = 0
    private var overlayTex = 0
    private var lastNormalKey = ""
    private var lastSelectedKey = ""
    private var lastPlatterKey = ""
    private var lastOverlayKey = ""
    private var lastDirtyRect: PixelRect? = null
    private var backdropDirty = true
    private var lastTimestamp: Double? = null
    private val identityGlass = createIdentityGlass()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Pre-adjusted TabBar geometry (exact app/main.js: itemWidth + 16, platter * 1.05 + 5)
    private var tabPlatter = RectD(18.0, 700.0, 364.0, 72.0)

    init {
        demoCover = runCatching {
            context.assets.open("demo.png").use { BitmapFactory.decodeStream(it) }
        }.getOrNull()

        tabController.onSelectionChange = { _, item: TabBarItem ->
            activeTabId = item.id
            backdropDirty = true
            postEvent("Tab: ${item.label}")
        }

        loadSongCoversAsync()
    }

    private fun postEvent(msg: String) {
        mainHandler.post { onEvent(msg) }
    }

    private fun loadSongCoversAsync() {
        for (song in MusicData.DUMMY_SONGS) {
            ioExecutor.execute {
                runCatching {
                    val conn = (URL(song.coverUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 5000
                        doInput = true
                    }
                    conn.inputStream.use { stream ->
                        BitmapFactory.decodeStream(stream)?.let { bmp ->
                            synchronized(songCovers) {
                                songCovers[song.id] = bmp
                            }
                            backdropDirty = true
                        }
                    }
                    conn.disconnect()
                }
            }
        }
    }

    fun initGL() {
        val vaoArr = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoArr, 0)
        vao = vaoArr[0]
        GLES30.glBindVertexArray(vao)

        progBlit = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BLIT_FRAG_GLSL, "blit")
        progGlassBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_BACKGROUND_FRAG_GLSL, "glassBg")
        progGlassFg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_FOREGROUND_FRAG_GLSL, "glassFg")
        progHighlight = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.SDF_HIGHLIGHT_FRAG_GLSL, "sdfHighlight")
        progGroupBg = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_BG_FRAG_GLSL, "groupBg")
        progGroupHl = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.GLASS_GROUP_HIGHLIGHT_FRAG_GLSL, "groupHl")
        progWarp = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.DISPLACEMENT_WARP_FRAG_GLSL, "warp")
        progVibrant = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.VIBRANT_CONTENT_FRAG_GLSL, "vibrant")
        progResting = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.RESTING_LENS_FRAG_GLSL, "resting")
        progInnerShadow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.INNER_SHADOW_FRAG_GLSL, "innerShadow")
        progDownsample = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.BINOMIAL_DOWNSAMPLE_FRAG_GLSL, "downsample")
        progGlow = GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.FLEX_GLOW_FRAG_GLSL, "flexGlow")
        glowCoverageTex = Glow.createGlowCoverageTexture()

        rtBackdrop = GlUtils.createRenderTarget(2, 2, true)
        rtPlatter = GlUtils.createRenderTarget(2, 2, true)
        rtScene = GlUtils.createRenderTarget(2, 2, true)
        rtLensBg = GlUtils.createRenderTarget(2, 2, true)
        rtLensComposite = GlUtils.createRenderTarget(2, 2, false)
        rtWarped = GlUtils.createRenderTarget(2, 2, false)
        rtWarped2 = GlUtils.createRenderTarget(2, 2, false)
        rtScratch = GlUtils.createRenderTarget(2, 2, false)

        normalContentTex = GlUtils.createEmptyTexture(2, 2)
        selectedContentTex = GlUtils.createEmptyTexture(2, 2)
        overlayTex = GlUtils.createEmptyTexture(2, 2)

        backdropDirty = true
        lastNormalKey = ""
        lastSelectedKey = ""
        lastPlatterKey = ""
        lastOverlayKey = ""
        lastDirtyRect = null
    }

    fun setSafeInsets(topDp: Double, bottomDp: Double) {
        topSafe = max(24.0, topDp)
        bottomSafe = max(0.0, bottomDp)
    }

    fun resize(logicalW: Double, logicalH: Double, density: Double) {
        vw = max(1.0, logicalW)
        vh = max(1.0, logicalH)
        dpr = max(1.0, density)

        val pw = max(2, (vw * dpr).roundToInt())
        val ph = max(2, (vh * dpr).roundToInt())
        GlUtils.resizeRenderTarget(rtBackdrop, pw, ph)
        GlUtils.resizeRenderTarget(rtPlatter, pw, ph)
        GlUtils.resizeRenderTarget(rtScene, pw, ph)
        GlUtils.resizeRenderTarget(rtLensBg, pw, ph)
        GlUtils.resizeRenderTarget(rtLensComposite, pw, ph)
        GlUtils.resizeRenderTarget(rtWarped, pw, ph)
        GlUtils.resizeRenderTarget(rtWarped2, pw, ph)
        GlUtils.resizeRenderTarget(rtScratch, pw, ph)
        GlUtils.clearAndResizeTexture(normalContentTex, pw, ph)
        GlUtils.clearAndResizeTexture(selectedContentTex, pw, ph)
        GlUtils.clearAndResizeTexture(overlayTex, pw, ph)
        contentRenderer.resetRegions()

        val baseBottom = max(16.0, min(28.0, (vh * 0.025).roundToInt().toDouble()))
        tabConfig.layout.bottomOffset = baseBottom + bottomSafe
        tabConfig.layout.outerMargin = max(12.0, min(21.0, (vw * 0.045).roundToInt().toDouble()))
        tabController.layout(vw, vh)
        tabPlatter = tabController.platter

        updateMaxScroll()
        backdropDirty = true
        lastNormalKey = ""
        lastSelectedKey = ""
        lastPlatterKey = ""
        lastOverlayKey = ""
        lastDirtyRect = null
    }

    // ─── Layout rects (dp) ────────────────────────────────────────────────────────
    private fun searchBtnRect() = RectD(16.0, topSafe + 8.0, 44.0, 44.0)
    private fun topPillRect() = RectD(vw - 16.0 - 92.0, topSafe + 8.0, 92.0, 44.0)
    private fun morePivotRect(): RectD {
        val p = topPillRect()
        return RectD(p.x + 48.0, p.y, 44.0, 44.0)
    }
    private fun menuPanelRect(): RectD {
        val pill = topPillRect()
        val w = 222.0
        val h = MusicData.MENU_ACTIONS.size * 44.0 + 16.0
        val x = (pill.x + pill.width - w).coerceIn(12.0, max(12.0, vw - w - 12.0))
        val y = (pill.y + pill.height + 10.0).coerceIn(12.0, max(12.0, vh - h - 12.0))
        return RectD(x, y, w, h)
    }
    private fun miniPlayerRect(): RectD {
        val p = tabController.platter
        return RectD(p.x, p.y - 56.0 - 10.0, p.width, 56.0)
    }
    private fun heroBottomY() = vh * MusicData.HERO_RATIO
    private fun heroPlayBtnRect(): RectD {
        val cy = heroBottomY() - 50.0
        return RectD(vw * 0.5 - 32.0, cy - 32.0, 64.0, 64.0)
    }
    private fun heroInfoBtnRect(): RectD {
        val play = heroPlayBtnRect()
        return RectD(play.x - 18.0 - 44.0, play.y + 10.0, 44.0, 44.0)
    }
    private fun heroStarBtnRect(): RectD {
        val play = heroPlayBtnRect()
        return RectD(play.x + play.width + 18.0, play.y + 10.0, 44.0, 44.0)
    }
    private fun listTopY() = heroBottomY() + 6.0
    private fun listHeaderHeight() = 40.0
    private fun listRowHeight() = 64.0
    private fun updateMaxScroll() {
        val contentH = listHeaderHeight() + MusicData.DUMMY_SONGS.size * listRowHeight() + 180.0
        val visibleH = max(1.0, vh - listTopY())
        maxScrollY = max(0.0, contentH - visibleH)
        scrollY = scrollY.coerceIn(0.0, maxScrollY)
    }

    private fun hit(r: RectD, x: Double, y: Double, pad: Double = 4.0) =
        x >= r.x - pad && x <= r.x + r.width + pad && y >= r.y - pad && y <= r.y + r.height + pad

    // ─── Touch routing ────────────────────────────────────────────────────────────
    fun onTouchDown(x: Double, y: Double, pointerId: Int): Boolean {
        val now = System.nanoTime() * 1e-9
        dragPointerId = pointerId
        dragStartPt = Vec2(x, y)

        // 1. Open Morph Menu takes priority
        if (menuOpen) {
            dragTarget = DragTarget.MENU
            menuHoverIndex = menuRowAt(x, y)
            if (menuHoverIndex < 0) {
                toggleMenu(false)
            }
            return true
        }

        // 2. TopBar Search circle
        val sr = searchBtnRect()
        if (hit(sr, x, y, 6.0)) {
            dragTarget = DragTarget.SEARCH
            searchFlex.activate()
            searchFlex.showGlow(Vec2(x - sr.x, y - sr.y))
            return true
        }

        // 3. TopBar Share / ••• pill
        val pr = topPillRect()
        if (hit(pr, x, y, 6.0)) {
            dragTarget = DragTarget.NONE
            if (x < pr.x + pr.width * 0.5) {
                postEvent("Share: ${MusicData.CURRENT_SONG_TITLE}")
            } else {
                toggleMenu(true)
            }
            return true
        }

        // 4. Bottom TabBar
        if (tabController.handlePointerDown(x, y, pointerId, now)) {
            dragTarget = DragTarget.TABBAR
            return true
        }

        // 5. Mini Player pill
        val mr = miniPlayerRect()
        if (hit(mr, x, y, 4.0)) {
            dragTarget = DragTarget.MINI
            miniFlex.activate()
            miniFlex.showGlow(Vec2(x - mr.x, y - mr.y))
            return true
        }

        // 6. Home Hero actions
        if (activeTabId == "home") {
            val playR = heroPlayBtnRect()
            if (hit(playR, x, y, 8.0)) {
                dragTarget = DragTarget.HERO_PLAY
                heroPlayFlex.activate()
                heroPlayFlex.showGlow(Vec2(x - playR.x, y - playR.y))
                return true
            }
            if (hit(heroInfoBtnRect(), x, y, 8.0)) {
                dragTarget = DragTarget.NONE
                postEvent("Info: ${MusicData.CURRENT_SONG_TITLE}")
                return true
            }
            if (hit(heroStarBtnRect(), x, y, 8.0)) {
                dragTarget = DragTarget.NONE
                isStarred = !isStarred
                postEvent(if (isStarred) "Added to Favourites" else "Removed from Favourites")
                return true
            }

            // 7. Top Songs list scroll / row tap
            if (y >= listTopY()) {
                dragTarget = DragTarget.SCROLL
                isScrolling = true
                scrollMoved = false
                scrollVelocity = 0.0
                scrollDownX = x
                scrollDownY = y
                scrollLastY = y
                scrollLastTime = now
                return true
            }
        }

        dragTarget = DragTarget.NONE
        return false
    }

    fun onTouchMove(x: Double, y: Double, pointerId: Int) {
        if (pointerId != dragPointerId) return
        val now = System.nanoTime() * 1e-9
        when (dragTarget) {
            DragTarget.TABBAR -> tabController.handlePointerMove(x, y, pointerId)
            DragTarget.SEARCH -> {
                val sr = searchBtnRect()
                searchFlex.translation = Vec2(x - dragStartPt.x, y - dragStartPt.y)
                searchFlex.setGlowContact(Vec2((x - sr.x).coerceIn(0.0, sr.width), (y - sr.y).coerceIn(0.0, sr.height)))
            }
            DragTarget.MINI -> {
                val mr = miniPlayerRect()
                miniFlex.translation = Vec2(x - dragStartPt.x, y - dragStartPt.y)
                miniFlex.setGlowContact(Vec2((x - mr.x).coerceIn(0.0, mr.width), (y - mr.y).coerceIn(0.0, mr.height)))
            }
            DragTarget.HERO_PLAY -> {
                val hr = heroPlayBtnRect()
                heroPlayFlex.translation = Vec2(x - dragStartPt.x, y - dragStartPt.y)
                heroPlayFlex.setGlowContact(Vec2((x - hr.x).coerceIn(0.0, hr.width), (y - hr.y).coerceIn(0.0, hr.height)))
            }
            DragTarget.MENU -> {
                menuHoverIndex = menuRowAt(x, y)
            }
            DragTarget.SCROLL -> {
                val dy = y - scrollLastY
                val dt = max(0.001, now - scrollLastTime)
                scrollLastY = y
                scrollLastTime = now
                if (hypot(x - scrollDownX, y - scrollDownY) > 6.0) scrollMoved = true
                if (scrollMoved) {
                    scrollY = (scrollY - dy).coerceIn(0.0, maxScrollY)
                    scrollVelocity = (-dy / dt).coerceIn(-2500.0, 2500.0)
                    backdropDirty = true
                }
            }
            DragTarget.NONE -> {}
        }
    }

    fun onTouchUp(x: Double, y: Double, pointerId: Int, cancelled: Boolean) {
        if (pointerId != dragPointerId) return
        val now = System.nanoTime() * 1e-9
        when (dragTarget) {
            DragTarget.TABBAR -> tabController.handlePointerUp(pointerId, now, cancelled)
            DragTarget.SEARCH -> {
                searchFlex.endContact(cancelled)
                if (!cancelled && hypot(x - dragStartPt.x, y - dragStartPt.y) < 28.0) {
                    postEvent("Search opened")
                }
            }
            DragTarget.MINI -> {
                miniFlex.endContact(cancelled)
                if (!cancelled && hypot(x - dragStartPt.x, y - dragStartPt.y) < 28.0) {
                    val mr = miniPlayerRect()
                    when {
                        x >= mr.x + mr.width - 48.0 -> nextTrack()
                        x >= mr.x + mr.width - 96.0 -> {
                            isPlaying = !isPlaying
                            postEvent(if (isPlaying) "Playing: ${currentSong.title}" else "Paused")
                        }
                        else -> postEvent("Now playing: ${currentSong.title}")
                    }
                }
            }
            DragTarget.HERO_PLAY -> {
                heroPlayFlex.endContact(cancelled)
                if (!cancelled && hypot(x - dragStartPt.x, y - dragStartPt.y) < 28.0) {
                    isHeroPlaying = !isHeroPlaying
                    isPlaying = isHeroPlaying
                    postEvent(if (isHeroPlaying) "Playing: ${MusicData.CURRENT_SONG_TITLE}" else "Paused")
                }
            }
            DragTarget.MENU -> {
                val idx = menuRowAt(x, y)
                if (!cancelled && idx in MusicData.MENU_ACTIONS.indices) {
                    val action = MusicData.MENU_ACTIONS[idx]
                    postEvent("Menu: ${action.label}")
                    toggleMenu(false)
                }
                menuHoverIndex = -1
            }
            DragTarget.SCROLL -> {
                isScrolling = false
                if (!cancelled && !scrollMoved) {
                    handleListTap(x, y)
                }
            }
            DragTarget.NONE -> {}
        }
        dragTarget = DragTarget.NONE
        dragPointerId = -1
    }

    private fun nextTrack() {
        val idx = MusicData.DUMMY_SONGS.indexOfFirst { it.id == currentSong.id }
        currentSong = MusicData.DUMMY_SONGS[(idx + 1) % MusicData.DUMMY_SONGS.size]
        isPlaying = true
        postEvent("Next: ${currentSong.title}")
    }

    private fun handleListTap(x: Double, y: Double) {
        val rowStart = listTopY() + listHeaderHeight() - scrollY
        if (y < rowStart) return
        val idx = ((y - rowStart) / listRowHeight()).toInt()
        if (idx in MusicData.DUMMY_SONGS.indices) {
            val song = MusicData.DUMMY_SONGS[idx]
            if (x >= vw - 52.0) {
                postEvent("Options: ${song.title}")
            } else {
                currentSong = song
                isPlaying = true
                postEvent("Playing: ${song.title}")
            }
        }
    }

    private fun menuRowAt(x: Double, y: Double): Int {
        val panel = menuPanelRect()
        if (x < panel.x || x > panel.x + panel.width || y < panel.y || y > panel.y + panel.height) return -1
        val idx = ((y - panel.y - 8.0) / 44.0).toInt()
        return if (idx in MusicData.MENU_ACTIONS.indices) idx else -1
    }

    private fun toggleMenu(open: Boolean) {
        menuOpen = open
        menuHoverIndex = -1
        val pill = topPillRect()
        val pivot = morePivotRect()
        val panel = menuPanelRect()
        menuMorph.morph(pill, pill.height * 0.5, panel, 32.0, 0.0, pivot, open)
    }

    // ─── Frame step & render ──────────────────────────────────────────────────────
    fun stepAndRender(): Boolean {
        if (vw <= 1.0 || vh <= 1.0) return false
        val now = System.nanoTime() * 1e-9
        val dt = if (lastTimestamp != null) max(0.0, now - lastTimestamp!!) else 0.0
        lastTimestamp = now

        val tabActive = tabController.step(now)
        val searchActive = !searchFlex.advance(SizeD(44.0, 44.0), dt, now, null).settled
        val mr = miniPlayerRect()
        val miniActive = !miniFlex.advance(SizeD(mr.width, mr.height), dt, now, null).settled
        val heroPlayActive = !heroPlayFlex.advance(SizeD(64.0, 64.0), dt, now, null).settled

        var menuActive = menuMorph.advance(dt)
        if (menuMorph.isClosingSettled() || menuMorph.isOpeningSettled()) {
            menuMorph.finish()
            menuActive = false
        }

        // Smooth scroll fling deceleration
        var scrollActive = false
        if (!isScrolling && abs(scrollVelocity) > 8.0) {
            scrollY = (scrollY + scrollVelocity * dt).coerceIn(0.0, maxScrollY)
            scrollVelocity *= exp(-dt * 6.0)
            if (scrollY == 0.0 || scrollY == maxScrollY) scrollVelocity = 0.0
            backdropDirty = true
            scrollActive = true
        }

        val wasBackdropDirty = backdropDirty
        if (backdropDirty) {
            rebuildBackdropTexture()
        }

        renderTabBar(wasBackdropDirty)
        renderFloatingGlassPlatters()
        renderTopPillAndMenu()
        renderCrispOverlay()

        val keepGoing = tabActive || searchActive || miniActive || heroPlayActive || menuActive || scrollActive || backdropDirty
        if (!keepGoing) lastTimestamp = null
        return keepGoing
    }

    private fun rebuildBackdropTexture() {
        val pw = rtBackdrop.width
        val ph = rtBackdrop.height
        val hero = heroBackdrop.getOrBuild(demoCover, pw, ph)
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawBitmap(hero, 0f, 0f, null)

        if (activeTabId == "home") {
            canvas.save()
            canvas.scale(dpr.toFloat(), dpr.toFloat())
            paintTopSongsOnBackdrop(canvas)
            canvas.restore()
        } else {
            // Subtle centered placeholder text for empty tabs
            canvas.save()
            canvas.scale(dpr.toFloat(), dpr.toFloat())
            textPaint.color = Color.argb(140, Color.red(heroBackdrop.inkColor), Color.green(heroBackdrop.inkColor), Color.blue(heroBackdrop.inkColor))
            textPaint.textSize = 16f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText("${activeTabId.replaceFirstChar { it.uppercase() }} — Coming Soon", (vw * 0.5).toFloat(), (vh * 0.56).toFloat(), textPaint)
            canvas.restore()
        }

        GlUtils.uploadFullBitmapFlipped(rtBackdrop.texture, bmp)
        bmp.recycle()
        GlUtils.buildBinomialMipmap(rtBackdrop, progDownsample, vao)
        lastPlatterKey = ""
        lastDirtyRect = null
        backdropDirty = false
    }

    private fun paintTopSongsOnBackdrop(canvas: Canvas) {
        val ink = heroBackdrop.inkColor
        val ir = Color.red(ink); val ig = Color.green(ink); val ib = Color.blue(ink)
        val clipTop = listTopY().toFloat()
        canvas.save()
        canvas.clipRect(0f, clipTop, vw.toFloat(), vh.toFloat())

        // Header: "Top Songs >"
        val headerY = (listTopY() - scrollY + listHeaderHeight() * 0.5).toFloat()
        if (headerY > clipTop - 30f) {
            textPaint.color = ink
            textPaint.textSize = 20f
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.DEFAULT, 700, false)
            } else Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            val fm = textPaint.fontMetrics
            val label = "Top Songs"
            canvas.drawText(label, 20f, headerY - (fm.ascent + fm.descent) * 0.5f, textPaint)
            val tw = textPaint.measureText(label)
            val cx = 20f + tw + 8f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.0f
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb(145, ir, ig, ib)
            canvas.drawLine(cx, headerY - 4.5f, cx + 4.5f, headerY, paint)
            canvas.drawLine(cx + 4.5f, headerY, cx, headerY + 4.5f, paint)
        }

        // Song rows
        val startY = listTopY() + listHeaderHeight() - scrollY
        val rowH = listRowHeight().toFloat()
        val artSize = 48f
        val artX = 20f
        val textX = artX + artSize + 12f

        for ((i, song) in MusicData.DUMMY_SONGS.withIndex()) {
            val ry = (startY + i * rowH).toFloat()
            if (ry + rowH < clipTop - 8f || ry > vh + 8f) continue
            val rcy = ry + rowH * 0.5f

            // Cover art
            val coverRect = RectF(artX, rcy - artSize * 0.5f, artX + artSize, rcy + artSize * 0.5f)
            val coverBmp = synchronized(songCovers) { songCovers[song.id] }
            drawRoundedImage(canvas, coverBmp, coverRect, 8f)

            // Title
            textPaint.color = ink
            textPaint.textSize = 16f
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.DEFAULT, 500, false)
            } else Typeface.DEFAULT
            canvas.drawText(song.title, textX, rcy - 4f, textPaint)

            if (song.explicit) {
                val tw = textPaint.measureText(song.title)
                val bx = textX + tw + 6f
                val by = rcy - 14f
                paint.style = Paint.Style.FILL
                paint.color = Color.argb(140, ir, ig, ib)
                canvas.drawRoundRect(bx, by, bx + 13f, by + 13f, 3f, 3f, paint)
                textPaint.color = if (heroBackdrop.isLightBackdrop) Color.WHITE else Color.BLACK
                textPaint.textSize = 8.5f
                textPaint.textAlign = Paint.Align.CENTER
                canvas.drawText("E", bx + 6.5f, by + 9.5f, textPaint)
            }

            // Subtitle
            textPaint.color = Color.argb(148, ir, ig, ib)
            textPaint.textSize = 13f
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.typeface = Typeface.DEFAULT
            canvas.drawText(song.subtitle, textX, rcy + 14f, textPaint)

            // Trailing •••
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(185, ir, ig, ib)
            val dcx = (vw - 32.0).toFloat()
            canvas.drawCircle(dcx - 5.4f, rcy, 1.45f, paint)
            canvas.drawCircle(dcx, rcy, 1.45f, paint)
            canvas.drawCircle(dcx + 5.4f, rcy, 1.45f, paint)

            // Divider
            if (i < MusicData.DUMMY_SONGS.lastIndex) {
                paint.color = Color.argb(36, ir, ig, ib)
                canvas.drawRect(textX, ry + rowH - 0.6f, (vw - 20.0).toFloat(), ry + rowH, paint)
            }
        }
        canvas.restore()
    }

    private fun drawRoundedImage(canvas: Canvas, bmp: Bitmap?, rect: RectF, radius: Float) {
        canvas.save()
        val p = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        canvas.clipPath(p)
        if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
            val scale = max(rect.width() / bmp.width, rect.height() / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val fp = Paint(Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bmp, null, RectF(rect.centerX() - dw * 0.5f, rect.centerY() - dh * 0.5f, rect.centerX() + dw * 0.5f, rect.centerY() + dh * 0.5f), fp)
        } else {
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(70, 140, 140, 150)
            canvas.drawRect(rect, paint)
        }
        canvas.restore()
    }

    // ─── GL Helpers ───────────────────────────────────────────────────────────────
    private fun copyFbo(src: Int, dst: Int, r: PixelRect) {
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, src)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, dst)
        GLES30.glBlitFramebuffer(r.x, r.y, r.x + r.w, r.y + r.h, r.x, r.y, r.x + r.w, r.y + r.h, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST)
    }

    private fun scissor(r: PixelRect) {
        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        GLES30.glScissor(r.x, r.y, r.w, r.h)
    }

    private fun quad() {
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun blit(tex: Int, alpha: Float = 1f) {
        GLES30.glUseProgram(progBlit.program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(progBlit.loc("uTexture"), 0)
        GLES30.glUniform1f(progBlit.loc("uOpacity"), alpha)
        quad()
    }

    private fun dirtyRectFor(cx: Double, cy: Double, w: Double, h: Double, pad: Double = 44.0): PixelRect {
        val pw = rtBackdrop.width; val ph = rtBackdrop.height
        val x0 = max(0, floor((cx - w * 0.5 - pad) * dpr).toInt())
        val x1 = min(pw, ceil((cx + w * 0.5 + pad) * dpr).toInt())
        val y0 = max(0, ph - ceil((cy + h * 0.5 + pad) * dpr).toInt())
        val y1 = min(ph, ph - floor((cy - h * 0.5 - pad) * dpr).toInt())
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    private fun unionRect(a: PixelRect?, b: PixelRect): PixelRect {
        if (a == null) return b
        val x0 = max(0, min(a.x, b.x))
        val y0 = max(0, min(a.y, b.y))
        val x1 = min(rtBackdrop.width, max(a.x + a.w, b.x + b.w))
        val y1 = min(rtBackdrop.height, max(a.y + a.h, b.y + b.h))
        return PixelRect(x0, y0, max(1, x1 - x0), max(1, y1 - y0))
    }

    private fun bindBgUniforms(prog: GlProgram, p: GlassBackgroundUniforms, ovalization: Float, opacity: Float = 1f) {
        GLES30.glUniform2f(prog.loc("uViewportSize"), vw.toFloat(), vh.toFloat())
        GLES30.glUniform1f(prog.loc("uOvalization"), ovalization)
        GLES30.glUniform1f(prog.loc("uOpacity"), opacity)
        GLES30.glUniform4fv(prog.loc("uUvMatrix"), 1, p.uvMatrix, 0)
        GLES30.glUniform4fv(prog.loc("uRefraction"), 1, p.refraction, 0)
        GLES30.glUniform4fv(prog.loc("uOuterAndBlur"), 1, p.outerAndBlur, 0)
        GLES30.glUniform4fv(prog.loc("uBlurDistances"), 1, p.blurDistances, 0)
        GLES30.glUniform4fv(prog.loc("uBlurWidths"), 1, p.blurWidths, 0)
        GLES30.glUniform4fv(prog.loc("uBlurFill"), 1, p.blurFill, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix0"), 1, p.faceMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix1"), 1, p.faceMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uFaceMatrix2"), 1, p.faceMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uFaceAndClamp"), 1, p.faceAndClamp, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix0"), 1, p.bleedMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix1"), 1, p.bleedMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uBleedMatrix2"), 1, p.bleedMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uBleedParams"), 1, p.bleedParams, 0)
        GLES30.glUniform4fv(prog.loc("uBleedBand"), 1, p.bleedBand, 0)
        GLES30.glUniform4fv(prog.loc("uDispersion"), 1, p.dispersion, 0)
        GLES30.glUniform4fv(prog.loc("uDirections"), 1, p.directions, 0)
        GLES30.glUniform4fv(prog.loc("uRimGeometry"), 1, p.rimGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uRimStyle"), 1, p.rimStyle, 0)
        GLES30.glUniform4fv(prog.loc("uRingGeometry"), 1, p.ringGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uRingStyle"), 1, p.ringStyle, 0)
        GLES30.glUniform4fv(prog.loc("uShadowGeometry"), 1, p.shadowGeometry, 0)
        GLES30.glUniform4fv(prog.loc("uShadowBackdrop"), 1, p.shadowBackdrop, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix0"), 1, p.shadowMatrix0, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix1"), 1, p.shadowMatrix1, 0)
        GLES30.glUniform4fv(prog.loc("uShadowMatrix2"), 1, p.shadowMatrix2, 0)
        GLES30.glUniform4fv(prog.loc("uShadowBlend"), 1, p.shadowBlend, 0)
        GLES30.glUniform4fv(prog.loc("uToneHold"), 1, p.toneHold, 0)
        GLES30.glUniform1i(prog.loc("uFlags"), p.flags)
    }

    private fun drawHighlight(cx: Double, cy: Double, hw: Double, hh: Double, r: Double, oval: Float, spread: Float, opacity: Float, bgTex: Int) {
        GLES30.glUseProgram(progHighlight.program)
        GLES30.glUniform2f(progHighlight.loc("uViewportSize"), vw.toFloat(), vh.toFloat())
        GLES30.glUniform2f(progHighlight.loc("uCenter"), cx.toFloat(), cy.toFloat())
        GLES30.glUniform2f(progHighlight.loc("uHalfSize"), hw.toFloat(), hh.toFloat())
        GLES30.glUniform1f(progHighlight.loc("uCornerRadius"), r.toFloat())
        GLES30.glUniform1f(progHighlight.loc("uOvalization"), oval)
        GLES30.glUniform1f(progHighlight.loc("uHighlightSpread"), spread)
        GLES30.glUniform1f(progHighlight.loc("uOpacity"), opacity)
        GLES30.glUniform4f(progHighlight.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
        GLES30.glUniform4f(progHighlight.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
        GLES30.glUniform4f(progHighlight.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
        GLES30.glUniform1f(progHighlight.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bgTex)
        GLES30.glUniform1i(progHighlight.loc("uBackdrop"), 0)
        quad()
    }

    private fun drawGlassPill(cx: Double, cy: Double, w: Double, h: Double, radius: Double = min(w, h) * 0.5) {
        val pw = rtBackdrop.width; val ph = rtBackdrop.height
        val rect = dirtyRectFor(cx, cy, w, h, 40.0)
        val glass = resolveGlass("regular", SizeD(w, h), tabConfig.theme, dpr)
        val params = buildGlassBackgroundUniforms(glass, pw.toDouble(), ph.toDouble(), dpr, true)

        // Render glass into rtWarped (transparent clear) so neighboring glass platters never clip!
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
        GLES30.glViewport(0, 0, pw, ph)
        scissor(rect)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(progGlassBg.program)
        bindBgUniforms(progGlassBg, params, glass.gradientOvalization.toFloat(), 1f)
        GLES30.glUniform2f(progGlassBg.loc("uCenter"), cx.toFloat(), cy.toFloat())
        GLES30.glUniform2f(progGlassBg.loc("uHalfSize"), (w * 0.5).toFloat(), (h * 0.5).toFloat())
        GLES30.glUniform1f(progGlassBg.loc("uCornerRadius"), radius.toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
        GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
        quad()

        copyFbo(rtBackdrop.fbo, rtWarped2.fbo, rect)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped2.fbo)
        scissor(rect)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(rtWarped.texture, 1f)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
        scissor(rect)
        drawHighlight(cx, cy, w * 0.5, h * 0.5, radius, glass.gradientOvalization.toFloat(), glass.highlightSpread.toFloat(), 1f, rtWarped2.texture)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        scissor(rect)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(rtWarped.texture, 1f)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    // ─── Pass 1: Bottom Liquid Glass TabBar ───────────────────────────────────────
    private fun renderTabBar(forceCopy: Boolean) {
        val state = tabController.getRenderState()
        val pw = rtBackdrop.width; val ph = rtBackdrop.height
        val fVw = vw.toFloat(); val fVh = vh.toFloat()

        if (forceCopy) {
            val full = PixelRect(0, 0, pw, ph)
            copyFbo(rtBackdrop.fbo, rtPlatter.fbo, full)
            GlUtils.buildBinomialMipmap(rtPlatter, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtScene.fbo, full)
            GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtLensBg.fbo, full)
            GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao)
            copyFbo(rtBackdrop.fbo, rtLensComposite.fbo, full)
        }

        val liftScale = 1.0 + tabConfig.itemContent.liftContentScale * state.expansion.coerceIn(0.0, 1.0)
        val pfs = state.platterFlex.scale
        val pft = state.platterFlex.translation
        val normalKey = "${state.itemsRevision}|$vw|$vh|$dpr|${"%.2f".format(state.platter.x)}|${"%.2f".format(state.platter.y)}|${"%.3f".format(pfs.x)}|${"%.3f".format(pfs.y)}|${"%.2f".format(pft.x)}|${"%.2f".format(pft.y)}"
        if (normalKey != lastNormalKey) {
            val nr = contentRenderer.renderNormal(vw, vh, dpr, state.items, state.itemCenters, tabConfig, pfs)
            GlUtils.uploadBitmapRegionFlipped(normalContentTex, nr.bitmap, nr.x, nr.y, nr.fullH)
            nr.bitmap.recycle()
            lastNormalKey = normalKey
        }
        val selKey = "$normalKey|${"%.3f".format(liftScale)}"
        if (selKey != lastSelectedKey) {
            val sr = contentRenderer.renderSelected(vw, vh, dpr, state.items, state.itemCenters, tabConfig, liftScale, pfs)
            GlUtils.uploadBitmapRegionFlipped(selectedContentTex, sr.bitmap, sr.x, sr.y, sr.fullH)
            sr.bitmap.recycle()
            lastSelectedKey = selKey
        }

        val pCx = state.platter.x + state.platter.width * 0.5 + pft.x * pfs.x
        val pCy = state.platter.y + state.platter.height * 0.5 + pft.y * pfs.y
        val pW = state.platter.width * pfs.x
        val pH = state.platter.height * pfs.y
        val pRad = min(pW, pH) * 0.5

        val l = state.lensRect
        val lCx = l.x + l.width * 0.5; val lCy = l.y + l.height * 0.5
        val lW = l.width; val lH = l.height; val lRad = min(lW, lH) * 0.5
        val lift = state.lift.coerceIn(0.0, 1.0)
        val expVal = state.expansion.coerceIn(0.0, 1.0)

        val currDirty = unionRect(dirtyRectFor(pCx, pCy, pW, pH, 48.0), dirtyRectFor(lCx, lCy, lW, lH, 48.0))
        val frameDirty = unionRect(lastDirtyRect, currDirty)

        val platterGlass = resolveGlass("regular", SizeD(state.platter.width, state.platter.height), "dark", dpr)
        val platterParams = buildGlassBackgroundUniforms(platterGlass, pw.toDouble(), ph.toDouble(), dpr, true)
        val glow = state.platterGlow
        val glowKey = if (glow != null) {
            val lKey = glow.little?.let { "${"%.3f".format(it.alpha)},${"%.1f".format(it.location.x)},${"%.1f".format(it.location.y)},${"%.2f".format(it.scale)}" } ?: ""
            val tKey = glow.tails.joinToString(";") { "${"%.2f".format(it.alpha)},${"%.2f".format(it.scale)}" }
            "${"%.3f".format(glow.bigAlpha)}|$lKey|$tKey"
        } else "none"
        val platterKey = "${"%.2f".format(pCx)}|${"%.2f".format(pCy)}|${"%.2f".format(pW)}|${"%.2f".format(pH)}|$glowKey"
        if (platterKey != lastPlatterKey || forceCopy) {
            copyFbo(rtBackdrop.fbo, rtPlatter.fbo, frameDirty)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
            scissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(progGlassBg.program)
            bindBgUniforms(progGlassBg, platterParams, platterGlass.gradientOvalization.toFloat(), 1f)
            GLES30.glUniform2f(progGlassBg.loc("uCenter"), pCx.toFloat(), pCy.toFloat())
            GLES30.glUniform2f(progGlassBg.loc("uHalfSize"), (pW * 0.5).toFloat(), (pH * 0.5).toFloat())
            GLES30.glUniform1f(progGlassBg.loc("uCornerRadius"), pRad.toFloat())
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
            GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
            quad()

            copyFbo(rtPlatter.fbo, rtScratch.fbo, frameDirty)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
            scissor(frameDirty)
            drawHighlight(pCx, pCy, pW * 0.5, pH * 0.5, pRad, platterGlass.gradientOvalization.toFloat(), platterGlass.highlightSpread.toFloat(), 1f, rtScratch.texture)

            // Exact FlexInteraction GlowContainer pass (96x96 GlowCoverage LUT)
            if (glow != null) {
                fun drawGlowPass(matrix: DoubleArray, opacity: Double, localized: Boolean, gx: Double, gy: Double, ex: Double, ey: Double) {
                    if (opacity <= 0.001) return
                    copyFbo(rtPlatter.fbo, rtScratch.fbo, frameDirty)
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtPlatter.fbo)
                    scissor(frameDirty)
                    GLES30.glEnable(GLES30.GL_BLEND)
                    GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
                    GLES30.glUseProgram(progGlow.program)
                    GLES30.glUniform2f(progGlow.loc("uViewportSize"), fVw, fVh)
                    GLES30.glUniform2f(progGlow.loc("uPlatterCenter"), pCx.toFloat(), pCy.toFloat())
                    GLES30.glUniform2f(progGlow.loc("uPlatterHalfSize"), (pW * 0.5).toFloat(), (pH * 0.5).toFloat())
                    GLES30.glUniform1f(progGlow.loc("uPlatterRadius"), pRad.toFloat())
                    GLES30.glUniform4f(progGlow.loc("uColorRow0"), matrix[0].toFloat(), matrix[1].toFloat(), matrix[2].toFloat(), matrix[3].toFloat())
                    GLES30.glUniform4f(progGlow.loc("uColorRow1"), matrix[5].toFloat(), matrix[6].toFloat(), matrix[7].toFloat(), matrix[8].toFloat())
                    GLES30.glUniform4f(progGlow.loc("uColorRow2"), matrix[10].toFloat(), matrix[11].toFloat(), matrix[12].toFloat(), matrix[13].toFloat())
                    GLES30.glUniform4f(progGlow.loc("uColorBias"), matrix[4].toFloat(), matrix[9].toFloat(), matrix[14].toFloat(), 0f)
                    GLES30.glUniform1f(progGlow.loc("uOpacity"), opacity.toFloat())
                    GLES30.glUniform1i(progGlow.loc("uLocalized"), if (localized) 1 else 0)
                    GLES30.glUniform2f(progGlow.loc("uGlowCenter"), gx.toFloat(), gy.toFloat())
                    GLES30.glUniform2f(progGlow.loc("uGlowExtent"), ex.toFloat(), ey.toFloat())
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScratch.texture)
                    GLES30.glUniform1i(progGlow.loc("uBackdrop"), 0)
                    GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, glowCoverageTex)
                    GLES30.glUniform1i(progGlow.loc("uCoverage"), 1)
                    quad()
                }
                val pcx0 = state.platter.x + state.platter.width * 0.5
                val pcy0 = state.platter.y + state.platter.height * 0.5
                drawGlowPass(bigGlowMatrix, glow.bigAlpha, false, pCx, pCy, 1.0, 1.0)
                fun drawLoc(item: com.glassiphy.tabbar.core.math.GlowLocationOutput?) {
                    if (item == null || item.alpha <= 0.001) return
                    val lx = state.platter.x + item.location.x
                    val ly = state.platter.y + item.location.y
                    val gx = pcx0 + (lx - pcx0) * pfs.x + pft.x * pfs.x
                    val gy = pcy0 + (ly - pcy0) * pfs.y + pft.y * pfs.y
                    val ext = item.diameter * GLOW_COVERAGE_EXTENT * item.scale
                    drawGlowPass(littleGlowMatrixDark, item.alpha, true, gx, gy, ext * pfs.x, ext * pfs.y)
                }
                for (t in glow.tails) drawLoc(t)
                drawLoc(glow.little)
            }

            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            GlUtils.buildBinomialMipmap(rtPlatter, progDownsample, vao, frameDirty)
            lastPlatterKey = platterKey
        }

        // Normal icon row into rtScene
        copyFbo(rtPlatter.fbo, rtScene.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtScene.fbo)
        scissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(progVibrant.program)
        GLES30.glUniform4f(progVibrant.loc("uColorRow0"), 0.3125f, 0f, 0f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorRow1"), 0f, 0.3125f, 0f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorRow2"), 0f, 0f, 0.3125f, 0f)
        GLES30.glUniform4f(progVibrant.loc("uColorBias"), 0.9375f, 0.9375f, 0.9375f, 0f)
        GLES30.glUniform1f(progVibrant.loc("uOpacity"), 1f)
        GLES30.glUniform1i(progVibrant.loc("uUseCutout"), 1)
        GLES30.glUniform2f(progVibrant.loc("uViewportSize"), fVw, fVh)
        GLES30.glUniform2f(progVibrant.loc("uCutoutCenter"), lCx.toFloat(), lCy.toFloat())
        GLES30.glUniform2f(progVibrant.loc("uCutoutHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
        GLES30.glUniform1f(progVibrant.loc("uCutoutRadius"), lRad.toFloat())
        GLES30.glUniform1i(progVibrant.loc("uInvertCutout"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
        GLES30.glUniform1i(progVibrant.loc("uBackdrop"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normalContentTex)
        GLES30.glUniform1i(progVibrant.loc("uCoverage"), 1)
        quad()
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GlUtils.buildBinomialMipmap(rtScene, progDownsample, vao, frameDirty)

        // Lens composite
        val lensGlassLifted = resolveGlass("control", SizeD(lW, lH), "dark", dpr)
        val lensGlassInterp = interpolateGlass(identityGlass, lensGlassLifted, lift)
        val lensParams = buildGlassBackgroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr, false)
        val lensFgParams = buildGlassForegroundUniforms(lensGlassInterp, pw.toDouble(), ph.toDouble(), dpr)

        copyFbo(rtScene.fbo, rtLensBg.fbo, frameDirty)
        val restingOp = if (1.0 - lift < 1.0 / 512.0) 0.0 else 1.0 - lift
        if (lift > 1.0 / 512.0) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensBg.fbo)
            scissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0.5f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), 36f)
            GLES30.glUniform1f(progWarp.loc("uAmount"), (9.0 * expVal).toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), lift.toFloat())
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtScene.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            quad()
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
            if (restingOp == 0.0) GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao, frameDirty)
        }

        copyFbo(rtLensBg.fbo, rtLensComposite.fbo, frameDirty)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
        scissor(frameDirty)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        if (restingOp > 0.0) {
            val blurSigma = 2.0 * dpr * 2.0
            val lod = (0.5 * ln(max(1.0, 1.0 + (12.0 / 11.0) * blurSigma * blurSigma)) / ln(2.0)).toFloat()
            GLES30.glUseProgram(progResting.program)
            GLES30.glUniform2f(progResting.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progResting.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progResting.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progResting.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progResting.loc("uOpacity"), restingOp.toFloat())
            GLES30.glUniform1f(progResting.loc("uBlurLod"), lod)
            GLES30.glUniform4f(progResting.loc("uColorRow0"), 0.940f, -0.236f, -0.024f, 0f)
            GLES30.glUniform4f(progResting.loc("uColorRow1"), -0.070f, 0.964f, -0.024f, 0f)
            GLES30.glUniform4f(progResting.loc("uColorRow2"), -0.070f, -0.236f, 1.176f, 0f)
            GLES30.glUniform4f(progResting.loc("uColorBias"), -0.07f, -0.07f, -0.07f, 0f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
            GLES30.glUniform1i(progResting.loc("uSource"), 0)
            quad()
        }

        if (lift > 1.0 / 512.0) {
            if (restingOp > 0.0) {
                copyFbo(rtLensComposite.fbo, rtLensBg.fbo, frameDirty)
                GlUtils.buildBinomialMipmap(rtLensBg, progDownsample, vao, frameDirty)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
                GLES30.glViewport(0, 0, pw, ph)
                scissor(frameDirty)
                GLES30.glEnable(GLES30.GL_BLEND)
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            }
            GLES30.glUseProgram(progGlassBg.program)
            bindBgUniforms(progGlassBg, lensParams, 0f, 1f)
            GLES30.glUniform2f(progGlassBg.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progGlassBg.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progGlassBg.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensBg.texture)
            GLES30.glUniform1i(progGlassBg.loc("uSource"), 0)
            quad()
        }

        // Selected red vibrant icon row inside lens (with EXACT contentWarp + materialWarp!)
        val selMat = resolveAdaptiveColor(tabConfig.tintColor, "dark")
        val drawSelectedVibrant: (Int) -> Unit = { targetFbo ->
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            scissor(frameDirty)
            GLES30.glUseProgram(progVibrant.program)
            GLES30.glUniform4f(progVibrant.loc("uColorRow0"), selMat[0].toFloat(), selMat[1].toFloat(), selMat[2].toFloat(), selMat[3].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorRow1"), selMat[5].toFloat(), selMat[6].toFloat(), selMat[7].toFloat(), selMat[8].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorRow2"), selMat[10].toFloat(), selMat[11].toFloat(), selMat[12].toFloat(), selMat[13].toFloat())
            GLES30.glUniform4f(progVibrant.loc("uColorBias"), selMat[4].toFloat(), selMat[9].toFloat(), selMat[14].toFloat(), 0f)
            GLES30.glUniform1f(progVibrant.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progVibrant.loc("uUseCutout"), 1)
            GLES30.glUniform2f(progVibrant.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progVibrant.loc("uCutoutCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progVibrant.loc("uCutoutHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progVibrant.loc("uCutoutRadius"), lRad.toFloat())
            GLES30.glUniform1i(progVibrant.loc("uInvertCutout"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtPlatter.texture)
            GLES30.glUniform1i(progVibrant.loc("uBackdrop"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, selectedContentTex)
            GLES30.glUniform1i(progVibrant.loc("uCoverage"), 1)
            quad()
        }

        if (lift > 1.0 / 512.0) {
            // 1) Draw selected content to rtWarped (non-mipmapped)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
            scissor(frameDirty)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            drawSelectedVibrant(rtWarped.fbo)

            // 2) contentWarp (-17.5 * lift, 11.2 pt map, ovalization 0.5) -> rtWarped2
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped2.fbo)
            scissor(frameDirty)
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0.5f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), 11.2f)
            GLES30.glUniform1f(progWarp.loc("uAmount"), (tabConfig.lens.contentDisplacementAmount * lift).toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtWarped.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            quad()

            // 3) materialWarp (contentLensingAmount & contentLensingHeight) -> rtLensComposite
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtLensComposite.fbo)
            scissor(frameDirty)
            GLES30.glUseProgram(progWarp.program)
            GLES30.glUniform2f(progWarp.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progWarp.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progWarp.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progWarp.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOvalization"), 0f)
            GLES30.glUniform1f(progWarp.loc("uMapHeight"), max(lensGlassLifted.contentLensingHeight, 0.1).toFloat())
            GLES30.glUniform1f(progWarp.loc("uAmount"), lensGlassInterp.contentLensingAmount.toFloat())
            GLES30.glUniform1f(progWarp.loc("uOpacity"), 1f)
            GLES30.glUniform1i(progWarp.loc("uClipToLens"), 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtWarped2.texture)
            GLES30.glUniform1i(progWarp.loc("uSource"), 0)
            quad()

            GLES30.glUseProgram(progInnerShadow.program)
            GLES30.glUniform2f(progInnerShadow.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progInnerShadow.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progInnerShadow.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uShadowRadius"), (3.0 * lift).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uShadowOffsetY"), (7.0 * lift).toFloat())
            GLES30.glUniform1f(progInnerShadow.loc("uOpacity"), (0.06 * lift).toFloat())
            quad()
        } else {
            drawSelectedVibrant(rtLensComposite.fbo)
        }

        // Blit final TabBar scene to screen
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_BLEND)
        blit(rtLensComposite.texture, 1f)

        // Lens foreground chromatic dispersion + highlight
        if (lift > 1.0 / 512.0) {
            scissor(frameDirty)
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(progGlassFg.program)
            GLES30.glUniform2f(progGlassFg.loc("uViewportSize"), fVw, fVh)
            GLES30.glUniform2f(progGlassFg.loc("uCenter"), lCx.toFloat(), lCy.toFloat())
            GLES30.glUniform2f(progGlassFg.loc("uHalfSize"), (lW * 0.5).toFloat(), (lH * 0.5).toFloat())
            GLES30.glUniform1f(progGlassFg.loc("uCornerRadius"), lRad.toFloat())
            GLES30.glUniform1f(progGlassFg.loc("uOpacity"), 1f)
            GLES30.glUniform4fv(progGlassFg.loc("uUvMatrix"), 1, lensFgParams.uvMatrix, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uRefraction"), 1, lensFgParams.refraction, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDispersion"), 1, lensFgParams.dispersion, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uDirections"), 1, lensFgParams.directions, 0)
            GLES30.glUniform4fv(progGlassFg.loc("uEdgeFade"), 1, lensFgParams.edgeFade, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtLensComposite.texture)
            GLES30.glUniform1i(progGlassFg.loc("uSource"), 0)
            quad()
            drawHighlight(lCx, lCy, lW * 0.5, lH * 0.5, lRad, 0f, lensGlassLifted.highlightSpread.toFloat(), lift.toFloat(), rtLensComposite.texture)
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        lastDirtyRect = currDirty
    }

    // ─── Pass 2: Search circle + Mini Player pill + Hero Play glass ───────────────
    private fun renderFloatingGlassPlatters() {
        val sr = searchBtnRect()
        val sf = searchFlex.output()
        drawGlassPill(
            sr.x + sr.width * 0.5 + sf.translation.x * sf.scale.x,
            sr.y + sr.height * 0.5 + sf.translation.y * sf.scale.y,
            sr.width * sf.scale.x, sr.height * sf.scale.y
        )

        val mr = miniPlayerRect()
        val mf = miniFlex.output()
        drawGlassPill(
            mr.x + mr.width * 0.5 + mf.translation.x * mf.scale.x,
            mr.y + mr.height * 0.5 + mf.translation.y * mf.scale.y,
            mr.width * mf.scale.x, mr.height * mf.scale.y
        )

        if (activeTabId == "home") {
            val hr = heroPlayBtnRect()
            val hf = heroPlayFlex.output()
            drawGlassPill(
                hr.x + hr.width * 0.5 + hf.translation.x * hf.scale.x,
                hr.y + hr.height * 0.5 + hf.translation.y * hf.scale.y,
                hr.width * hf.scale.x, hr.height * hf.scale.y
            )
        }
    }

    // ─── Pass 3: Top-right Share/••• pill + UiUiLiquidMorph dropdown menu ─────────
    private fun renderTopPillAndMenu() {
        val pill = topPillRect()
        val panel = menuPanelRect()
        val (menuShape, groupShape, unionR) = if (menuMorph.running) {
            val f = menuMorph.frame()
            Triple(f.menu, f.group, f.unionRadius)
        } else if (menuOpen) {
            Triple(
                MorphBlobShape(panel, 32.0, Vec2(panel.x + panel.width * 0.5, panel.y + panel.height * 0.5), 1.0, 1.0, 1.0),
                MorphBlobShape(pill, 22.0, Vec2(pill.x + pill.width * 0.5, pill.y + pill.height * 0.5), 0.25, 0.25, 0.0),
                0.0
            )
        } else {
            Triple(
                MorphBlobShape(RectD(pill.x, pill.y, 1.0, 1.0), 0.5, Vec2(pill.x + pill.width * 0.5, pill.y + pill.height * 0.5), 0.01, 0.01, 0.0),
                MorphBlobShape(pill, 22.0, Vec2(pill.x + pill.width * 0.5, pill.y + pill.height * 0.5), 1.0, 1.0, 1.0),
                0.0
            )
        }

        val showMenu = menuShape.progress > 0.005 || menuShape.rect.width > 4.0
        val showGroup = groupShape.progress > 0.005 || groupShape.rect.width > 4.0
        var count = 0
        rectBuf.fill(0f); radiiBuf.fill(0f)
        if (showGroup && groupShape.rect.width > 0.5) {
            val r = groupShape.rect
            rectBuf[count * 4] = (r.x + r.width * 0.5).toFloat()
            rectBuf[count * 4 + 1] = (r.y + r.height * 0.5).toFloat()
            rectBuf[count * 4 + 2] = (r.width * 0.5).toFloat()
            rectBuf[count * 4 + 3] = (r.height * 0.5).toFloat()
            radiiBuf[count] = groupShape.radius.toFloat()
            count++
        }
        if (showMenu && menuShape.rect.width > 0.5) {
            val r = menuShape.rect
            rectBuf[count * 4] = (r.x + r.width * 0.5).toFloat()
            rectBuf[count * 4 + 1] = (r.y + r.height * 0.5).toFloat()
            rectBuf[count * 4 + 2] = (r.width * 0.5).toFloat()
            rectBuf[count * 4 + 3] = (r.height * 0.5).toFloat()
            radiiBuf[count] = menuShape.radius.toFloat()
            count++
        }
        if (count == 0) return

        val box = unionRect(
            dirtyRectFor(menuShape.center.x, menuShape.center.y, menuShape.rect.width, menuShape.rect.height, 44.0),
            dirtyRectFor(groupShape.center.x, groupShape.center.y, groupShape.rect.width, groupShape.rect.height, 44.0)
        )
        val pw = rtBackdrop.width; val ph = rtBackdrop.height
        val glass = resolveGlass("regular", SizeD(44.0, 44.0), "dark", dpr)
        val params = buildGlassBackgroundUniforms(glass, pw.toDouble(), ph.toDouble(), dpr, true)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
        GLES30.glViewport(0, 0, pw, ph)
        scissor(box)
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        GLES30.glUseProgram(progGroupBg.program)
        bindBgUniforms(progGroupBg, params, glass.gradientOvalization.toFloat(), 1f)
        GLES30.glUniform1i(progGroupBg.loc("uCount"), count)
        GLES30.glUniform4fv(progGroupBg.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
        GLES30.glUniform1fv(progGroupBg.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
        GLES30.glUniform1f(progGroupBg.loc("uSmoothness"), unionR.toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtBackdrop.texture)
        GLES30.glUniform1i(progGroupBg.loc("uSource"), 0)
        quad()

        copyFbo(rtBackdrop.fbo, rtWarped2.fbo, box)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped2.fbo)
        scissor(box)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(rtWarped.texture, 1f)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rtWarped.fbo)
        scissor(box)
        GLES30.glUseProgram(progGroupHl.program)
        GLES30.glUniform2f(progGroupHl.loc("uViewportSize"), vw.toFloat(), vh.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uOvalization"), glass.gradientOvalization.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uHighlightSpread"), glass.highlightSpread.toFloat())
        GLES30.glUniform1f(progGroupHl.loc("uOpacity"), 1f)
        GLES30.glUniform1i(progGroupHl.loc("uCount"), count)
        GLES30.glUniform4fv(progGroupHl.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectBuf, 0)
        GLES30.glUniform1fv(progGroupHl.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
        GLES30.glUniform1f(progGroupHl.loc("uSmoothness"), unionR.toFloat())
        GLES30.glUniform4f(progGroupHl.loc("uColorRow0"), HIGHLIGHT_VIBRANCY[0].toFloat(), HIGHLIGHT_VIBRANCY[1].toFloat(), HIGHLIGHT_VIBRANCY[2].toFloat(), 0f)
        GLES30.glUniform4f(progGroupHl.loc("uColorRow1"), HIGHLIGHT_VIBRANCY[5].toFloat(), HIGHLIGHT_VIBRANCY[6].toFloat(), HIGHLIGHT_VIBRANCY[7].toFloat(), 0f)
        GLES30.glUniform4f(progGroupHl.loc("uColorRow2"), HIGHLIGHT_VIBRANCY[10].toFloat(), HIGHLIGHT_VIBRANCY[11].toFloat(), HIGHLIGHT_VIBRANCY[12].toFloat(), 0f)
        GLES30.glUniform1f(progGroupHl.loc("uBias"), HIGHLIGHT_VIBRANCY[4].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rtWarped2.texture)
        GLES30.glUniform1i(progGroupHl.loc("uBackdrop"), 0)
        quad()

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        scissor(box)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(rtWarped.texture, 1f)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
    }

    // ─── Pass 4: Crisp icons & text overlay (TopBar, Hero, Mini Player, Menu) ─────
    private fun renderCrispOverlay() {
        val pw = rtBackdrop.width; val ph = rtBackdrop.height
        val sf = searchFlex.output()
        val mf = miniFlex.output()
        val hf = heroPlayFlex.output()
        val groupAlpha = if (menuMorph.running) menuMorph.frame().groupAlpha else if (menuOpen) 0.0 else 1.0
        val menuAlpha = if (menuMorph.running) menuMorph.frame().menuAlpha else if (menuOpen) 1.0 else 0.0
        val hasMiniCover = synchronized(songCovers) { songCovers.containsKey(currentSong.id) }
        val overlayKey = "$activeTabId|${currentSong.id}|$hasMiniCover|$isPlaying|$isHeroPlaying|$isStarred|" +
            "$menuOpen|$menuHoverIndex|${"%.2f".format(groupAlpha)}|${"%.2f".format(menuAlpha)}|" +
            "${"%.3f".format(sf.scale.x)},${"%.1f".format(sf.translation.x)},${"%.1f".format(sf.translation.y)}|" +
            "${"%.3f".format(mf.scale.x)},${"%.1f".format(mf.translation.x)},${"%.1f".format(mf.translation.y)}|" +
            "${"%.3f".format(hf.scale.x)},${"%.1f".format(hf.translation.x)},${"%.1f".format(hf.translation.y)}|" +
            "$pw|$ph|${heroBackdrop.inkColor}"

        if (overlayKey != lastOverlayKey) {
            lastOverlayKey = overlayKey
            val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
            bmp.setHasAlpha(true)
            bmp.isPremultiplied = true
            val canvas = Canvas(bmp)
        canvas.scale(dpr.toFloat(), dpr.toFloat())

        val ink = heroBackdrop.inkColor
        // 1) TopBar Search icon
        val sr = searchBtnRect()
        val sf = searchFlex.output()
        canvas.save()
        canvas.translate((sr.x + sr.width * 0.5 + sf.translation.x * sf.scale.x).toFloat(), (sr.y + sr.height * 0.5 + sf.translation.y * sf.scale.y).toFloat())
        canvas.scale(sf.scale.x.toFloat(), sf.scale.y.toFloat())
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.9f; paint.strokeCap = Paint.Cap.ROUND; paint.color = Color.WHITE
        canvas.drawCircle(-1.5f, -1.5f, 6.5f, paint)
        canvas.drawLine(3.3f, 3.3f, 7.6f, 7.6f, paint)
        canvas.restore()

        // 2) TopBar Share + ••• pill face (fades with groupBlob)
        val groupAlpha = if (menuMorph.running) menuMorph.frame().groupAlpha else if (menuOpen) 0.0 else 1.0
        if (groupAlpha > 0.02) {
            val pr = topPillRect()
            val a = (groupAlpha * 255).roundToInt().coerceIn(0, 255)
            // Share icon
            canvas.save()
            canvas.translate((pr.x + 23.0).toFloat(), (pr.y + pr.height * 0.5).toFloat())
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f; paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb(a, 255, 255, 255)
            val sharePath = getPath("M5 12V17C5 18.66 6.34 20 8 20H16C17.66 20 19 18.66 19 17V12M12 16V4M12 4L8 8M12 4L16 8")
            canvas.translate(-10f, -10f); canvas.scale(20f / 24f, 20f / 24f)
            canvas.drawPath(sharePath, paint)
            canvas.restore()
            // ••• dots
            val mx = (pr.x + 69.0).toFloat(); val my = (pr.y + pr.height * 0.5).toFloat()
            paint.style = Paint.Style.FILL; paint.color = Color.argb(a, 255, 255, 255)
            canvas.drawCircle(mx - 6.5f, my, 1.75f, paint)
            canvas.drawCircle(mx, my, 1.75f, paint)
            canvas.drawCircle(mx + 6.5f, my, 1.75f, paint)
        }

        // 3) Home Hero Overlay (title + Info + Play/Pause + Star)
        if (activeTabId == "home") {
            val playR = heroPlayBtnRect()
            val infoR = heroInfoBtnRect()
            val starR = heroStarBtnRect()

            textPaint.color = ink
            textPaint.textSize = 26f
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                Typeface.create(Typeface.DEFAULT, 400, false)
            } else Typeface.DEFAULT
            canvas.drawText(MusicData.formatSongTitle(MusicData.CURRENT_SONG_TITLE), (vw * 0.5).toFloat(), (playR.y - 22.0).toFloat(), textPaint)

            // Info button
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(if (heroBackdrop.isLightBackdrop) 24 else 56, 255, 255, 255)
            canvas.drawCircle((infoR.x + 22.0).toFloat(), (infoR.y + 22.0).toFloat(), 22f, paint)
            paint.color = ink
            canvas.drawCircle((infoR.x + 22.0).toFloat(), (infoR.y + 15.0).toFloat(), 1.8f, paint)
            canvas.drawRoundRect((infoR.x + 20.4).toFloat(), (infoR.y + 20.0).toFloat(), (infoR.x + 23.6).toFloat(), (infoR.y + 30.0).toFloat(), 1.6f, 1.6f, paint)

            // Hero Play/Pause icon
            val hf = heroPlayFlex.output()
            canvas.save()
            canvas.translate((playR.x + 32.0 + hf.translation.x * hf.scale.x).toFloat(), (playR.y + 32.0 + hf.translation.y * hf.scale.y).toFloat())
            canvas.scale(hf.scale.x.toFloat(), hf.scale.y.toFloat())
            paint.style = Paint.Style.FILL; paint.color = Color.WHITE
            if (isHeroPlaying) {
                canvas.drawRoundRect(-7f, -10f, -2f, 10f, 1.5f, 1.5f, paint)
                canvas.drawRoundRect(2f, -10f, 7f, 10f, 1.5f, 1.5f, paint)
            } else {
                val tri = getPath("M-5 -10L11 0L-5 10Z")
                canvas.drawPath(tri, paint)
            }
            canvas.restore()

            // Star button
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(if (heroBackdrop.isLightBackdrop) 24 else 56, 255, 255, 255)
            canvas.drawCircle((starR.x + 22.0).toFloat(), (starR.y + 22.0).toFloat(), 22f, paint)
            canvas.save()
            canvas.translate((starR.x + 11.0).toFloat(), (starR.y + 11.0).toFloat())
            canvas.scale(22f / 24f, 22f / 24f)
            val starPath = getPath("M12 3.2l2.65 5.4 5.95.86-4.3 4.2 1.02 5.94L12 16.8l-5.32 2.8 1.02-5.94-4.3-4.2 5.95-.86L12 3.2z")
            if (isStarred) {
                paint.style = Paint.Style.FILL; paint.color = Color.rgb(255, 204, 0)
            } else {
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.9f; paint.color = ink
            }
            canvas.drawPath(starPath, paint)
            canvas.restore()
        }

        // 4) Mini Player pill content
        val mr = miniPlayerRect()
        val mf = miniFlex.output()
        canvas.save()
        canvas.translate((mr.x + mr.width * 0.5 + mf.translation.x * mf.scale.x).toFloat(), (mr.y + mr.height * 0.5 + mf.translation.y * mf.scale.y).toFloat())
        canvas.scale(mf.scale.x.toFloat(), mf.scale.y.toFloat())
        val hw = (mr.width * 0.5).toFloat()
        val miniCover = synchronized(songCovers) { songCovers[currentSong.id] } ?: demoCover
        drawRoundedImage(canvas, miniCover, RectF(-hw + 10f, -19f, -hw + 48f, 19f), 8f)
        textPaint.color = Color.WHITE; textPaint.textAlign = Paint.Align.LEFT; textPaint.textSize = 14.5f
        textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.DEFAULT_BOLD
        canvas.drawText(currentSong.title, -hw + 58f, -2f, textPaint)
        textPaint.color = Color.argb(175, 255, 255, 255); textPaint.textSize = 12f; textPaint.typeface = Typeface.DEFAULT
        canvas.drawText(currentSong.artistOnly, -hw + 58f, 14f, textPaint)
        // Play / Pause + Next
        paint.style = Paint.Style.FILL; paint.color = Color.WHITE
        canvas.save(); canvas.translate(hw - 66f, 0f)
        if (isPlaying) {
            canvas.drawRoundRect(-5.5f, -7.5f, -1.5f, 7.5f, 1.2f, 1.2f, paint)
            canvas.drawRoundRect(1.5f, -7.5f, 5.5f, 7.5f, 1.2f, 1.2f, paint)
        } else {
            canvas.drawPath(getPath("M-4 -7.5L8 0L-4 7.5Z"), paint)
        }
        canvas.restore()
        canvas.save(); canvas.translate(hw - 28f, 0f)
        canvas.drawPath(getPath("M-7 -5.5L1 0L-7 5.5Z"), paint)
        canvas.drawPath(getPath("M1 -5.5L9 0L1 5.5Z"), paint)
        canvas.restore()
        canvas.restore()

        // 5) Dropdown Morph Menu rows
        val menuAlpha = if (menuMorph.running) menuMorph.frame().menuAlpha else if (menuOpen) 1.0 else 0.0
        if (menuAlpha > 0.03) {
            val panel = menuPanelRect()
            val a = (menuAlpha * 255).roundToInt().coerceIn(0, 255)
            for ((i, action) in MusicData.MENU_ACTIONS.withIndex()) {
                val ry = (panel.y + 8.0 + i * 44.0).toFloat()
                if (i == menuHoverIndex) {
                    paint.style = Paint.Style.FILL; paint.color = Color.argb((a * 0.14f).roundToInt(), 255, 255, 255)
                    canvas.drawRoundRect((panel.x + 8.0).toFloat(), ry + 2f, (panel.x + panel.width - 8.0).toFloat(), ry + 42f, 14f, 14f, paint)
                }
                canvas.save()
                canvas.translate((panel.x + 18.0).toFloat(), ry + 13f)
                canvas.scale(18f / 24f, 18f / 24f)
                paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.85f; paint.strokeCap = Paint.Cap.ROUND; paint.strokeJoin = Paint.Join.ROUND
                paint.color = Color.argb(a, 255, 255, 255)
                action.circle?.let { (cx, cy, r) -> canvas.drawCircle(cx, cy, r, paint) }
                for (d in action.paths) canvas.drawPath(getPath(d), paint)
                canvas.restore()
                textPaint.color = Color.argb(a, 255, 255, 255); textPaint.textSize = 15.5f; textPaint.textAlign = Paint.Align.LEFT
                textPaint.typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Typeface.create(Typeface.DEFAULT, 500, false) else Typeface.DEFAULT
                canvas.drawText(action.label, (panel.x + 48.0).toFloat(), ry + 27f, textPaint)
            }
        }

            GlUtils.uploadFullBitmapFlipped(overlayTex, bmp)
            bmp.recycle()
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, pw, ph)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        blit(overlayTex, 1f)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun getPath(data: String): Path =
        iconPathCache.getOrPut(data) { PathParser.createPathFromPathData(data) }
}
