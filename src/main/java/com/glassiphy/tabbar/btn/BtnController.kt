package com.glassiphy.tabbar.btn

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import com.glassiphy.tabbar.core.math.FlexController
import com.glassiphy.tabbar.core.math.FlexOutput
import com.glassiphy.tabbar.core.math.GlowOutput
import com.glassiphy.tabbar.core.math.SizeD
import com.glassiphy.tabbar.core.math.Spring
import com.glassiphy.tabbar.core.math.SpringState
import com.glassiphy.tabbar.core.math.Vec2
import kotlin.math.SQRT2
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))

private val INV_SQRT2 = SQRT2 * 0.5
val SPINNER_DIRECTIONS: Array<FloatArray> = arrayOf(
    floatArrayOf(-1f, 0f),
    floatArrayOf((-INV_SQRT2).toFloat(), (-INV_SQRT2).toFloat()),
    floatArrayOf(0f, -1f),
    floatArrayOf(INV_SQRT2.toFloat(), (-INV_SQRT2).toFloat()),
    floatArrayOf(1f, 0f),
    floatArrayOf(INV_SQRT2.toFloat(), INV_SQRT2.toFloat()),
    floatArrayOf(0f, 1f),
    floatArrayOf((-INV_SQRT2).toFloat(), INV_SQRT2.toFloat())
)

class ScalarVal(var value: Double, var target: Double = value, var velocity: Double = 0.0)

private fun stepScalar(sv: ScalarVal, spring: Spring, dt: Double): Boolean {
    val st = SpringState(sv.value, sv.velocity)
    spring.update(st, sv.target, dt)
    sv.value = st.position
    sv.velocity = st.velocity
    if (abs(sv.value - sv.target) < 0.0001 && abs(sv.velocity) < 0.001) {
        sv.value = sv.target
        sv.velocity = 0.0
        return false
    }
    return true
}

/**
 * Exact 1:1 port of ScalePulse.h (UiUi NavigationBar)
 */
class ScalePulse {
    private val base = sqrt(1.2)
    private val inv = 1.0 / base
    private var blur = ScalarVal(0.0)
    private var transforms = Array(2) { Array(2) { ScalarVal(base) } }
    private var springs = Array(2) { Array(2) { Spring.fromDurationBounce(0.292, 0.5) } }
    private var growing = 0
    private var elapsed = 0.0
    var active = false
        private set

    init { reset() }

    fun reset() {
        blur = ScalarVal(0.0)
        transforms = arrayOf(
            arrayOf(ScalarVal(base), ScalarVal(base)),
            arrayOf(ScalarVal(inv), ScalarVal(inv))
        )
        springs = arrayOf(
            arrayOf(Spring.fromDurationBounce(0.292, 0.5), Spring.fromDurationBounce(0.292, 0.5)),
            arrayOf(Spring.fromDurationBounce(0.416, 0.5), Spring.fromDurationBounce(0.416, 0.416))
        )
        growing = 0
        elapsed = 0.0
        active = false
    }

    fun start(blurContent: Boolean = true) {
        growing = 1 - growing
        elapsed = 0.0
        active = true
        blur.target = if (blurContent) 10.0 else 0.0
        for (axis in 0 until 2) {
            transforms[growing][axis].target = base
            springs[growing][axis] = Spring.fromDurationBounce(0.292, 0.5)
        }
    }

    fun advance(delta: Double): Boolean {
        if (!active) return false
        val prev = elapsed
        elapsed += max(0.0, delta)
        var pending = false
        for (axis in 0 until 2) {
            pending = stepScalar(transforms[growing][axis], springs[growing][axis], delta) || pending
            val delay = if (axis == 0) 0.142 else 0.113
            val ret = transforms[1 - growing][axis]
            val sp = Spring.fromDurationBounce(0.416, if (axis == 0) 0.5 else 0.416)
            val before = max(0.0, min(elapsed, delay) - prev)
            if (before > 0.0) stepScalar(ret, springs[1 - growing][axis], before)
            if (elapsed >= delay) {
                springs[1 - growing][axis] = sp
                ret.target = inv
                pending = stepScalar(ret, sp, elapsed - max(prev, delay)) || pending
            } else {
                pending = true
            }
        }
        val blurSpring = Spring.fromDurationBounce(0.416, 0.25)
        val beforeBlur = max(0.0, min(elapsed, 0.142) - prev)
        if (beforeBlur > 0.0) stepScalar(blur, blurSpring, beforeBlur)
        if (elapsed >= 0.142) {
            blur.target = 0.0
            pending = stepScalar(blur, blurSpring, elapsed - max(prev, 0.142)) || pending
        } else {
            pending = true
        }
        active = pending
        return pending
    }

    fun scale(axis: Int, length: Double): Double {
        if (!active) return 1.0
        val m = if (length > 0.0) min(base, sqrt((length + 16.0) / length)) else base
        var out = 1.0
        for (i in 0 until 2) {
            val prog = (transforms[i][axis].value - inv) / (base - inv)
            out *= 1.0 / m + prog * (m - 1.0 / m)
        }
        return out
    }

    fun blurRadius(): Double = max(0.0, blur.value)
}

/**
 * Exact 1:1 port of TranslationKick.h (UiUi NavigationBar)
 */
class TranslationKick {
    private val offsets = ArrayList<Vec2>()
    private var x = ScalarVal(0.0)
    private var y = ScalarVal(0.0)
    private var elapsed = 0.0
    var active = false
        private set

    fun reset() {
        offsets.clear()
        x = ScalarVal(0.0)
        y = ScalarVal(0.0)
        elapsed = 0.0
        active = false
    }

    fun start(offset: Vec2) {
        offsets.add(offset)
        elapsed = 0.0
        active = true
    }

    private fun kickDistance(): Vec2 {
        if (offsets.isEmpty()) return Vec2()
        var sx = 0.0; var sy = 0.0
        for (o in offsets) { sx += o.x; sy += o.y }
        val n = offsets.size.toDouble()
        return Vec2(sx / n / 6.0, sy / n / 6.0)
    }

    fun advance(delta: Double): Boolean {
        if (!active) return false
        val prev = elapsed
        elapsed += max(0.0, delta)
        val dist = kickDistance()
        val offsetSpring = Spring.fromDurationBounce(0.25, 0.0)
        val returnSpring = Spring.fromDurationBounce(0.5, 0.166)
        val offsetDelay = 0.05
        val returnDelay = 0.15
        var pending = elapsed < returnDelay

        fun run(from: Double, to: Double, spring: Spring, tx: Double, ty: Double) {
            val step = max(0.0, min(elapsed, to) - max(prev, from))
            x.target = tx; y.target = ty
            if (step > 0.0) {
                stepScalar(x, spring, step)
                stepScalar(y, spring, step)
            }
        }
        run(offsetDelay, returnDelay, offsetSpring, dist.x, dist.y)
        if (elapsed >= returnDelay) {
            run(returnDelay, elapsed, returnSpring, 0.0, 0.0)
            pending = abs(x.value) >= 0.0001 || abs(x.velocity) >= 0.001 ||
                abs(y.value) >= 0.0001 || abs(y.velocity) >= 0.001
        }
        if (!pending) reset()
        return pending
    }

    fun translation(): Vec2 = Vec2(x.value, y.value)
}

data class LayerAppearance(val opacity: Double, val blur: Double)

data class RenderCancelButton(
    val x: Double, val y: Double, val width: Double, val height: Double,
    val cx: Double, val cy: Double, val drawW: Double, val drawH: Double, val radius: Double,
    val flex: FlexOutput,
    val appearance: LayerAppearance,
    val glow: GlowOutput?
)

data class RenderButtonState(
    val id: String,
    val behavior: String,
    val label: String,
    val altLabel: String,
    val doneLabel: String,
    val mode: String,
    val unionSmoothness: Double,
    val x: Double, val y: Double, val width: Double, val height: Double,
    val cx: Double, val cy: Double, val drawW: Double, val drawH: Double, val radius: Double,
    val flex: FlexOutput,
    val labelLayer: LayerAppearance,
    val altLayer: LayerAppearance,
    val spinnerLayer: LayerAppearance,
    val doneLayer: LayerAppearance,
    val spinnerStep: Int,
    val cancel: RenderCancelButton?,
    val glow: GlowOutput?
)

/**
 * 1:1 port of liquid-glass/btn/btn.js
 */
class MorphButtonsController(
    var config: BtnConfig,
    var onStateChange: ((String, String) -> Unit)? = null
) {
    private class ItemState(
        val spec: ButtonSpec,
        val idleWidth: Double,
        val altWidth: Double,
        val doneWidth: Double,
        val flex: FlexController,
        val cancelFlex: FlexController
    ) {
        var mode = "idle"
        var modeElapsed = 0.0
        var cx = 0.0
        var cy = 0.0
        val height = spec.height
        val widthSpring = ScalarVal(idleWidth)
        val labelHide = ScalarVal(0.0)
        val altHide = ScalarVal(1.0)
        val spinnerHide = ScalarVal(1.0)
        val doneHide = ScalarVal(1.0)
        val mainOffsetX = ScalarVal(0.0)
        val cancelOffsetX = ScalarVal(0.0)
        val cancelScale = ScalarVal(0.0)
        val cancelHide = ScalarVal(1.0)
        var spinnerStep = 0
        var spinnerStart: Double? = null
        val pulse = ScalePulse()
        val cancelPulse = ScalePulse()
        val kick = TranslationKick()
        val cancelKick = TranslationKick()
    }

    private val measurePaint = Paint().apply {
        typeface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Typeface.create(Typeface.DEFAULT, config.typography.buttonWeight, false)
        } else Typeface.DEFAULT
        textSize = config.typography.buttonSize
    }

    private val items: List<ItemState> = config.buttons.map { spec ->
        val idleW = measureButtonWidth(spec.label, spec)
        val altW = if (spec.altLabel.isNotEmpty()) measureButtonWidth(spec.altLabel, spec) else idleW
        val doneW = if (spec.doneLabel.isNotEmpty()) measureButtonWidth("✓ ${spec.doneLabel}", spec) else idleW
        val flex = FlexController(config.flexVariant, 1).apply { glowEnabled = config.glowEnabled }
        val cancelFlex = FlexController(config.flexVariant, 1).apply { glowEnabled = config.glowEnabled }
        ItemState(spec, idleW, altW, doneW, flex, cancelFlex)
    }

    private var activeId: String? = null
    private var activeTarget = "main"
    private var activePointerId: Int? = null
    private var initialTouch = Vec2()
    private var lastTimestamp: Double? = null
    var dirty = true

    private fun measureButtonWidth(text: String, spec: ButtonSpec): Double {
        val tw = ceil(measurePaint.measureText(text).toDouble())
        return max(spec.minWidth, tw + spec.paddingX * 2.0)
    }

    private fun slotWidth(it: ItemState): Double = when (it.spec.behavior) {
        "swap" -> max(it.idleWidth, it.altWidth)
        "split" -> max(max(it.idleWidth, it.doneWidth), it.height * 2.0 + it.spec.splitGap)
        else -> it.idleWidth
    }

    fun layout(vw: Double, vh: Double) {
        // Vertical stack on narrow phone screens; horizontal row if wide enough
        val gap = 30.0
        val horizTotal = items.sumOf { slotWidth(it) } + gap * (items.size - 1)
        if (horizTotal <= vw - 32.0) {
            var x = (vw - horizTotal) * 0.5
            val cy = vh * 0.5
            for (it in items) {
                val sw = slotWidth(it)
                it.cx = x + sw * 0.5
                it.cy = cy
                x += sw + gap
            }
        } else {
            val vGap = 28.0
            val totalH = items.sumOf { it.height } + vGap * (items.size - 1)
            var y = (vh - totalH) * 0.5
            val cx = vw * 0.5
            for (it in items) {
                it.cx = cx
                it.cy = y + it.height * 0.5
                y += it.height + vGap
            }
        }
        dirty = true
    }

    private fun shouldBlur(wA: Double, wB: Double): Boolean {
        val larger = max(wA, wB)
        val smaller = max(1.0, min(wA, wB))
        return larger / smaller < 3.0
    }

    private fun setMode(item: ItemState, mode: String, now: Double) {
        val prevW = item.widthSpring.value
        item.mode = mode
        item.modeElapsed = 0.0

        when (item.spec.behavior) {
            "swap" -> {
                val isSaving = mode == "active"
                val targetW = if (isSaving) item.altWidth else item.idleWidth
                item.widthSpring.target = targetW
                item.labelHide.target = if (isSaving) 1.0 else 0.0
                item.altHide.target = if (isSaving) 0.0 else 1.0
                item.spinnerHide.target = 1.0
                item.doneHide.target = 1.0
                item.pulse.start(shouldBlur(prevW, targetW))
                item.kick.start(Vec2((targetW - prevW) * 0.5, 0.0))
            }
            "split" -> {
                val halfSpan = (item.height + item.spec.splitGap) * 0.5
                when (mode) {
                    "loading" -> {
                        item.widthSpring.target = item.height
                        item.mainOffsetX.target = -halfSpan
                        item.cancelOffsetX.target = halfSpan
                        item.cancelScale.target = 1.0
                        item.cancelHide.target = 0.0
                        item.labelHide.target = 1.0
                        item.spinnerHide.target = 0.0
                        item.doneHide.target = 1.0
                        item.spinnerStart = now
                        item.pulse.start(true)
                        item.cancelPulse.start(true)
                        item.kick.start(Vec2(-halfSpan, 0.0))
                        item.cancelKick.start(Vec2(halfSpan, 0.0))
                    }
                    "done" -> {
                        item.widthSpring.target = item.doneWidth
                        item.mainOffsetX.target = 0.0
                        item.cancelOffsetX.target = 0.0
                        item.cancelScale.target = 0.0
                        item.cancelHide.target = 1.0
                        item.labelHide.target = 1.0
                        item.spinnerHide.target = 1.0
                        item.doneHide.target = 0.0
                        item.spinnerStart = null
                        item.pulse.start(true)
                        item.kick.start(Vec2(halfSpan, 0.0))
                    }
                    else -> {
                        item.widthSpring.target = item.idleWidth
                        item.mainOffsetX.target = 0.0
                        item.cancelOffsetX.target = 0.0
                        item.cancelScale.target = 0.0
                        item.cancelHide.target = 1.0
                        item.labelHide.target = 0.0
                        item.spinnerHide.target = 1.0
                        item.doneHide.target = 1.0
                        item.spinnerStart = null
                        item.pulse.start(true)
                        item.kick.start(Vec2(halfSpan * 0.5, 0.0))
                    }
                }
            }
            else -> {
                if (mode == "loading") {
                    item.widthSpring.target = item.height
                    item.labelHide.target = 1.0
                    item.spinnerHide.target = 0.0
                    item.doneHide.target = 1.0
                    item.spinnerStart = now
                    item.pulse.start(shouldBlur(prevW, item.height))
                } else {
                    item.widthSpring.target = item.idleWidth
                    item.labelHide.target = 0.0
                    item.spinnerHide.target = 1.0
                    item.doneHide.target = 1.0
                    item.spinnerStart = null
                    item.pulse.start(shouldBlur(prevW, item.idleWidth))
                }
            }
        }
        dirty = true
        onStateChange?.invoke(item.spec.id, mode)
    }

    fun triggerAll(now: Double = System.nanoTime() * 1e-9) {
        for (it in items) {
            if (it.spec.behavior == "swap") {
                setMode(it, if (it.mode == "active") "idle" else "active", now)
            } else {
                setMode(it, if (it.mode == "loading") "idle" else "loading", now)
            }
        }
    }

    private fun hitTest(x: Double, y: Double): Pair<ItemState, String>? {
        for (it in items) {
            if (it.spec.behavior == "split" && it.cancelScale.value > 0.35) {
                val ccx = it.cx + it.cancelOffsetX.value
                val r = it.height * 0.5 + 8.0
                if (hypot(x - ccx, y - it.cy) <= r) return Pair(it, "cancel")
            }
            val mcx = it.cx + it.mainOffsetX.value
            val w = it.widthSpring.value
            val h = it.height
            if (x >= mcx - w * 0.5 - 10.0 && x <= mcx + w * 0.5 + 10.0 &&
                y >= it.cy - h * 0.5 - 10.0 && y <= it.cy + h * 0.5 + 10.0
            ) return Pair(it, "main")
        }
        return null
    }

    fun handlePointerDown(x: Double, y: Double, pointerId: Int, now: Double): Boolean {
        val hit = hitTest(x, y) ?: return false
        val (it, target) = hit
        activeId = it.spec.id
        activeTarget = target
        activePointerId = pointerId
        initialTouch = Vec2(x, y)

        if (config.flexEnabled) {
            val isCancel = target == "cancel"
            val fx = if (isCancel) it.cancelFlex else it.flex
            val cx = it.cx + if (isCancel) it.cancelOffsetX.value else it.mainOffsetX.value
            val w = if (isCancel) it.height else it.widthSpring.value
            val h = it.height
            fx.glowEnabled = config.glowEnabled
            fx.activate()
            fx.translation = Vec2()
            fx.internalTranslation = Vec2()
            fx.showGlow(Vec2(clamp(x - (cx - w * 0.5), 0.0, w), clamp(y - (it.cy - h * 0.5), 0.0, h)))
        }
        if (lastTimestamp == null || now - lastTimestamp!! > 0.1) lastTimestamp = now
        dirty = true
        return true
    }

    fun handlePointerMove(x: Double, y: Double, pointerId: Int) {
        val id = activeId ?: return
        if (pointerId != activePointerId) return
        val it = items.find { it.spec.id == id } ?: return
        if (!config.flexEnabled) return
        val isCancel = activeTarget == "cancel"
        val fx = if (isCancel) it.cancelFlex else it.flex
        val mcx = it.cx + if (isCancel) it.cancelOffsetX.value else it.mainOffsetX.value
        val w = if (isCancel) it.height else it.widthSpring.value
        val h = it.height
        val left = mcx - w * 0.5
        val top = it.cy - h * 0.5
        val cx = clamp(x, left, left + w)
        val cy = clamp(y, top, top + h)
        val ix = clamp(initialTouch.x, left, left + w)
        val iy = clamp(initialTouch.y, top, top + h)
        fx.translation = Vec2(x - initialTouch.x, y - initialTouch.y)
        fx.internalTranslation = Vec2(cx - ix, cy - iy)
        fx.setGlowContact(Vec2(cx - left, cy - top), hypot(x - initialTouch.x, y - initialTouch.y) > 50.0)
        dirty = true
    }

    fun handlePointerUp(x: Double, y: Double, pointerId: Int, now: Double, cancelled: Boolean = false) {
        val id = activeId ?: return
        if (pointerId != activePointerId) return
        val it = items.find { it.spec.id == id }
        val target = activeTarget
        it?.flex?.deactivate()
        it?.cancelFlex?.deactivate()
        activeId = null
        activePointerId = null

        if (!cancelled && it != null && hypot(x - initialTouch.x, y - initialTouch.y) < 36.0) {
            when {
                target == "cancel" -> setMode(it, "idle", now)
                it.spec.behavior == "swap" -> setMode(it, if (it.mode == "active") "idle" else "active", now)
                it.spec.behavior == "split" -> setMode(it, if (it.mode == "loading") "done" else "loading", now)
                else -> setMode(it, if (it.mode == "loading") "idle" else "loading", now)
            }
        }
        dirty = true
    }

    fun step(timestamp: Double): Boolean {
        if (lastTimestamp == null) lastTimestamp = timestamp
        val dt = max(0.0, timestamp - lastTimestamp!!)
        lastTimestamp = timestamp

        val geomSp = Spring.fromDurationBounce(config.geometryDuration, config.geometryBounce)
        val appSp = Spring.fromDurationBounce(config.appearanceDuration, config.appearanceBounce)
        var active = false

        for (it in items) {
            if (it.mode == "loading") {
                it.modeElapsed += dt
                if (it.spinnerStart == null) it.spinnerStart = timestamp
                val elapsed = max(0.0, timestamp - it.spinnerStart!!)
                val rawSteps = (elapsed / config.spinner.fullLoopDuration) * 16.0
                it.spinnerStep = (rawSteps + 1e-9).toInt() % 16
                active = true
                if (config.loading.autoFinish && it.modeElapsed >= config.loading.durationSeconds) {
                    setMode(it, if (it.spec.behavior == "split") "done" else "idle", timestamp)
                }
            } else if (it.mode == "done") {
                it.modeElapsed += dt
                active = true
                if (it.modeElapsed >= config.loading.doneHoldSeconds) {
                    setMode(it, "idle", timestamp)
                }
            }

            val w = it.widthSpring.value
            if (!it.flex.advance(SizeD(w, it.height), dt, timestamp, null).settled) active = true
            if (!it.cancelFlex.advance(SizeD(it.height, it.height), dt, timestamp, null).settled) active = true
            if (it.pulse.advance(dt)) active = true
            if (it.cancelPulse.advance(dt)) active = true
            if (it.kick.advance(dt)) active = true
            if (it.cancelKick.advance(dt)) active = true

            if (stepScalar(it.widthSpring, geomSp, dt)) active = true
            if (stepScalar(it.labelHide, appSp, dt)) active = true
            if (stepScalar(it.altHide, appSp, dt)) active = true
            if (stepScalar(it.spinnerHide, appSp, dt)) active = true
            if (stepScalar(it.doneHide, appSp, dt)) active = true

            if (stepScalar(it.mainOffsetX, geomSp, dt)) active = true
            if (stepScalar(it.cancelOffsetX, geomSp, dt)) active = true
            if (stepScalar(it.cancelScale, geomSp, dt)) active = true
            if (stepScalar(it.cancelHide, appSp, dt)) active = true
        }

        val keep = active || dirty
        if (!keep) lastTimestamp = null
        dirty = false
        return keep
    }

    fun getRenderStates(): List<RenderButtonState> {
        val appBlurMax = config.appearanceBlurRadius
        fun layer(hideVal: Double, pulseBlur: Double): LayerAppearance {
            val amt = clamp(hideVal, 0.0, 1.0)
            return LayerAppearance(opacity = 1.0 - amt, blur = hypot(pulseBlur, appBlurMax * amt))
        }

        return items.map { it ->
            val w = max(it.height, it.widthSpring.value)
            val h = it.height
            val f = it.flex.output()
            val k = it.kick.translation()
            val pulseBlur = it.pulse.blurRadius()
            val sx = f.scale.x * it.pulse.scale(0, w)
            val sy = f.scale.y * it.pulse.scale(1, h)
            val cx = it.cx + it.mainOffsetX.value + k.x + f.translation.x * f.scale.x
            val cy = it.cy + k.y + f.translation.y * f.scale.y
            val drawW = w * sx
            val drawH = h * sy

            val cancel = if (it.spec.behavior == "split" && it.cancelScale.value > 0.02) {
                val cf = it.cancelFlex.output()
                val ck = it.cancelKick.translation()
                val cs = max(0.01, it.cancelScale.value)
                val csx = cf.scale.x * it.cancelPulse.scale(0, h) * cs
                val csy = cf.scale.y * it.cancelPulse.scale(1, h) * cs
                val ccx = it.cx + it.cancelOffsetX.value + ck.x + cf.translation.x * cf.scale.x
                val ccy = it.cy + ck.y + cf.translation.y * cf.scale.y
                RenderCancelButton(
                    x = it.cx + it.cancelOffsetX.value - h * 0.5,
                    y = it.cy - h * 0.5,
                    width = h, height = h,
                    cx = ccx, cy = ccy,
                    drawW = h * csx, drawH = h * csy,
                    radius = min(h * csx, h * csy) * 0.5,
                    flex = FlexOutput(Vec2(csx, csy), cf.translation, cf.active),
                    appearance = layer(it.cancelHide.value, it.cancelPulse.blurRadius()),
                    glow = if (config.flexEnabled) it.cancelFlex.glowOutput(SizeD(h, h)) else null
                )
            } else null

            RenderButtonState(
                id = it.spec.id,
                behavior = it.spec.behavior,
                label = it.spec.label,
                altLabel = it.spec.altLabel,
                doneLabel = it.spec.doneLabel,
                mode = it.mode,
                unionSmoothness = it.spec.unionSmoothness,
                x = it.cx + it.mainOffsetX.value - w * 0.5,
                y = it.cy - h * 0.5,
                width = w, height = h,
                cx = cx, cy = cy,
                drawW = drawW, drawH = drawH,
                radius = min(drawW, drawH) * 0.5,
                flex = FlexOutput(Vec2(sx, sy), f.translation, f.active),
                labelLayer = layer(it.labelHide.value, pulseBlur),
                altLayer = layer(it.altHide.value, pulseBlur),
                spinnerLayer = layer(it.spinnerHide.value, pulseBlur * 0.4),
                doneLayer = layer(it.doneHide.value, pulseBlur),
                spinnerStep = it.spinnerStep,
                cancel = cancel,
                glow = if (config.flexEnabled) it.flex.glowOutput(SizeD(w, h)) else null
            )
        }
    }
}
