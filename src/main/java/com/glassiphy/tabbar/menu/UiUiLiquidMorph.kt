package com.glassiphy.tabbar.menu

import com.glassiphy.tabbar.core.math.Spring
import com.glassiphy.tabbar.core.math.SpringState
import com.glassiphy.tabbar.core.math.Vec2
import com.glassiphy.tabbar.tabbar.RectD
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

private fun clamp(v: Double, lo: Double, hi: Double) = max(lo, min(hi, v))
private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
private fun rectCenter(r: RectD) = Vec2(r.x + r.width * 0.5, r.y + r.height * 0.5)
private fun roundedCenter(center: Double, side: Double) = round(center - side * 0.5) + side * 0.5

data class MorphSpringParams(val dampingRatio: Double, val response: Double)

data class MorphSettings(
    var speed: Double = 0.7,
    val mainEjectSpring: MorphSpringParams = MorphSpringParams(0.75, 0.5),
    val mainAbsorbSpring: MorphSpringParams = MorphSpringParams(0.8, 0.7),
    val collapsedSourceSpring: MorphSpringParams = MorphSpringParams(1.0, 0.3),
    val blurInSpring: MorphSpringParams = MorphSpringParams(1.0, 0.3),
    val blurOutSpring: MorphSpringParams = MorphSpringParams(0.8, 0.45),
    val lensingGrowReturnSpring: MorphSpringParams = MorphSpringParams(1.0, 0.6),
    val lensingShrinkReturnSpring: MorphSpringParams = MorphSpringParams(1.0, 0.4),
    val blurOutMinScale: Double = 1.2,
    val blurOutMaxScale: Double = 1.65,
    val collapsedSourceRatio: Double = 0.25,
    val lensingGrowDelay: Double = 0.12,
    val lensingShrinkDelay: Double = 0.1,
    val unionGaussianRadius: Double = 20.0,
    val unionGrowDuration: Double = 0.3 * 0.7,
    val unionShrinkDuration: Double = 0.1 * 0.7,
    val unionRiseSpring: MorphSpringParams = MorphSpringParams(1.0, 0.1),
    val unionReturnSpring: MorphSpringParams = MorphSpringParams(1.0, 0.6),
    val crossfadeBlur: Double = 4.0,
    val fullyExpandedDelay: Double = 0.1,
    val liquidMorphSourceSpring: MorphSpringParams = MorphSpringParams(0.8, 0.3),
    val kickRiseSpring: MorphSpringParams = MorphSpringParams(1.0, 0.2),
    val menuKickBase: Double = -80.0,
    val groupKickBase: Double = 40.0,
    val kickMinimumHeight: Double = 60.0,
    val kickHeightRange: Double = 140.0,
    val kickMinimumFraction: Double = 0.5,
    val menuKickReturnDelay: Double = 0.1,
    val groupKickReturnDelay: Double = 0.15,
    val lensingBlurRadius: Double = 4.0,
    val lensingDimensionReference: Double = 250.0,
    val lensingDisplacement: Double = 75.0,
    val lensingMinimumAmount: Double = -0.001
)

private class MorphChannel(var value: Double = 0.0) {
    var velocity = 0.0
    var target = value
    var spring: Spring? = null
    var active = false

    fun set(v: Double) {
        value = v; target = v; velocity = 0.0; active = false
    }

    fun to(next: Double, sp: Spring) {
        target = next; spring = sp; active = true
    }

    fun step(dt: Double): Boolean {
        val sp = spring ?: return false
        if (!active || dt <= 0.0) return active
        val st = SpringState(value, velocity)
        sp.update(st, target, dt)
        value = st.position
        velocity = st.velocity
        if (abs(value - target) < 1e-4 && abs(velocity) < 1e-3) {
            value = target; velocity = 0.0; active = false
        }
        return active
    }
}

private class MorphBlob {
    val x = MorphChannel(0.0)
    val y = MorphChannel(0.0)
    val scaleX = MorphChannel(1.0)
    val scaleY = MorphChannel(1.0)
    val width = MorphChannel(0.0)
    val height = MorphChannel(0.0)
    val radius = MorphChannel(0.0)
    val kickAmount = MorphChannel(0.0)
    val kickScale = MorphChannel(1.0)
    val progress = MorphChannel(0.0)

    fun advance(dt: Double): Boolean {
        var m = false
        m = x.step(dt) || m
        m = y.step(dt) || m
        m = scaleX.step(dt) || m
        m = scaleY.step(dt) || m
        m = width.step(dt) || m
        m = height.step(dt) || m
        m = radius.step(dt) || m
        m = kickAmount.step(dt) || m
        m = kickScale.step(dt) || m
        m = progress.step(dt) || m
        return m
    }
}

data class MorphBlobShape(
    val rect: RectD,
    val radius: Double,
    val center: Vec2,
    val scaleX: Double,
    val scaleY: Double,
    val progress: Double
)

data class MorphFrameState(
    val menu: MorphBlobShape,
    val group: MorphBlobShape,
    val unionRadius: Double,
    val menuAlpha: Double,
    val groupAlpha: Double,
    val menuBlur: Double,
    val groupBlur: Double
)

/**
 * 1:1 port of liquid-glass/menu/uiuiMorph.js
 * (UiUi LiquidMorphAnimation.cpp + MorphAnimationSettings.h)
 */
class UiUiLiquidMorph(val settings: MorphSettings = MorphSettings()) {
    private data class BlobTarget(val center: Vec2, val width: Double, val height: Double, val sx: Double, val sy: Double, val radius: Double)
    private data class ScheduledStep(val time: Double, val action: () -> Unit)

    var running = false
        private set
    var expanding = false
        private set
    private var time = 0.0
    private val steps = ArrayList<ScheduledStep>()

    private var collapsedFrame = RectD(0.0, 0.0, 44.0, 44.0)
    private var collapsedRadius = 22.0
    private var expandedFrame = RectD(0.0, 0.0, 250.0, 320.0)
    private var expandedRadius = 32.0
    private var expandedAnchorY = 0.0
    private var pivotFrame = RectD(0.0, 0.0, 44.0, 44.0)

    private val menuBlob = MorphBlob()
    private val groupBlob = MorphBlob()
    private val lensingAmount = MorphChannel(-0.001)
    private val lensingHeight = MorphChannel(20.0)
    private val lensingBlur = MorphChannel(0.0)
    private val lensingScale = MorphChannel(1.0)
    private val unionRadius = MorphChannel(0.0)

    private fun sp(p: MorphSpringParams) = Spring.fromResponse(max(1e-4, p.response * settings.speed), p.dampingRatio)

    private fun write(ch: MorphChannel, value: Double, spring: Spring, eps: Double = 0.0) {
        if (if (eps > 0.0) abs(ch.target - value) <= eps else ch.target == value) return
        ch.to(value, spring)
    }

    private fun computeStates(): Map<String, BlobTarget> {
        val rP = pivotFrame
        val rS = collapsedFrame
        val rL = expandedFrame
        val W = rL.width
        val H = rL.height
        val pc = rectCenter(rP)
        val c = Vec2(
            clamp(pc.x, rS.x + rP.width * 0.5, rS.x + rS.width - rP.width * 0.5),
            clamp(pc.y, rS.y + rP.height * 0.5, rS.y + rS.height - rP.height * 0.5)
        )
        val m = min(rS.width, rS.height)
        val sc = (rP.height * 0.5) / max(1.0, max(W, H))
        val quarter = settings.collapsedSourceRatio
        val mc = rectCenter(rL)
        val inset = m * quarter * 0.5
        val q = Vec2(
            clamp(lerp(pc.x, mc.x, quarter), rL.x + inset, rL.x + rL.width - inset),
            clamp(lerp(pc.y, mc.y, quarter), rL.y + inset, rL.y + rL.height - inset)
        )

        return mapOf(
            "Pivot" to BlobTarget(Vec2(roundedCenter(c.x, W), roundedCenter(c.y, W)), W, W, sc, sc, W * 0.5),
            "Source" to BlobTarget(rectCenter(rS), rS.width, rS.height, 1.0, 1.0, collapsedRadius),
            "CollapsedSource" to BlobTarget(Vec2(roundedCenter(c.x, m), roundedCenter(c.y, m)), m, m, 1.0, 1.0, m * 0.5),
            "Quarter" to BlobTarget(Vec2(roundedCenter(q.x, m), roundedCenter(q.y, m)), m, m, quarter, quarter, m * 0.5),
            "Overrounded" to BlobTarget(mc, W, H, 1.0, 1.0, W),
            "Menu" to BlobTarget(mc, W, H, 1.0, 1.0, expandedRadius)
        )
    }

    private fun setUp(blob: MorphBlob, target: BlobTarget, prog: Double) {
        blob.x.set(target.center.x); blob.y.set(target.center.y)
        blob.scaleX.set(target.sx); blob.scaleY.set(target.sy)
        blob.width.set(target.width); blob.height.set(target.height)
        blob.radius.set(target.radius); blob.kickAmount.set(0.0)
        blob.kickScale.set(target.sy); blob.progress.set(prog)
    }

    private fun animate(blob: MorphBlob, target: BlobTarget, spring: Spring, prog: Double) {
        write(blob.x, target.center.x, spring, 0.001)
        write(blob.y, target.center.y, spring, 0.001)
        write(blob.scaleX, target.sx, spring, 0.001)
        write(blob.scaleY, target.sy, spring, 0.001)
        write(blob.width, target.width, spring, 0.001)
        write(blob.height, target.height, spring, 0.001)
        write(blob.radius, target.radius, spring, 0.0)
        write(blob.kickScale, target.sy, spring, 0.0)
        write(blob.progress, prog, spring, 0.0)
    }

    private fun kickAmount(base: Double): Double {
        val s = settings
        val t = clamp((expandedFrame.height - s.kickMinimumHeight) / s.kickHeightRange, s.kickMinimumFraction, 1.0)
        var anchor = expandedAnchorY
        if (anchor == 0.5) {
            anchor = clamp((rectCenter(pivotFrame).y - expandedFrame.y) / max(expandedFrame.height, 1e-6), 0.0, 1.0)
        }
        return (anchor - (1.0 - anchor)) * (base * t)
    }

    private fun writeLensing(lensing: Boolean) {
        val s = settings
        val dim = if (expanding) min(expandedFrame.width, expandedFrame.height) else min(collapsedFrame.width, collapsedFrame.height)
        val strength = if (lensing) min(dim / s.lensingDimensionReference, 1.0) else 0.0
        val lensSp = sp(
            if (lensing) (if (expanding) s.mainEjectSpring else s.mainAbsorbSpring)
            else (if (expanding) s.lensingGrowReturnSpring else s.lensingShrinkReturnSpring)
        )
        write(lensingHeight, s.lensingDisplacement * strength, lensSp)
        write(lensingAmount, min(-s.lensingDisplacement * strength, s.lensingMinimumAmount), lensSp)
        val blurOutScale = lerp(s.blurOutMaxScale, s.blurOutMinScale, clamp((expandedFrame.height - 215.0) / 305.0, 0.0, 1.0))
        val blurSp = sp(if (lensing) s.blurInSpring else s.blurOutSpring)
        write(lensingBlur, if (lensing) s.lensingBlurRadius else 0.0, blurSp)
        write(lensingScale, if (lensing) blurOutScale else 1.0, blurSp)
    }

    private fun schedule(t: Double, action: () -> Unit) {
        steps.add(ScheduledStep(t, action))
        steps.sortBy { it.time }
    }

    fun morph(
        collapsed: RectD,
        collapsedRad: Double,
        expanded: RectD,
        expandedRad: Double,
        anchorY: Double,
        pivot: RectD,
        expanding: Boolean
    ) {
        val s = settings
        val wasRunning = running
        val restarts = !running || expanding != this.expanding
        collapsedFrame = collapsed
        collapsedRadius = collapsedRad
        expandedFrame = expanded
        expandedRadius = expandedRad
        expandedAnchorY = anchorY
        pivotFrame = pivot
        this.expanding = expanding
        val all = computeStates()

        if (!wasRunning) {
            setUp(menuBlob, if (expanding) all["Pivot"]!! else all["Menu"]!!, if (expanding) 0.0 else 1.0)
            setUp(groupBlob, if (expanding) all["Source"]!! else all["Quarter"]!!, if (expanding) 1.0 else 0.0)
            lensingAmount.set(-0.001)
            lensingBlur.set(0.0)
            lensingHeight.set(20.0)
            lensingScale.set(1.0)
            unionRadius.set(0.0)
        }

        if (restarts) {
            time = 0.0
            steps.clear()
            if (expanding) {
                if (wasRunning) {
                    val srcSp = sp(s.liquidMorphSourceSpring)
                    animate(menuBlob, all["Pivot"]!!, srcSp, 0.0)
                    animate(groupBlob, all["Source"]!!, srcSp, 1.0)
                }
                val colSp = sp(s.collapsedSourceSpring)
                animate(menuBlob, all["Pivot"]!!, colSp, 0.0)
                animate(groupBlob, all["CollapsedSource"]!!, colSp, 1.0)

                val ejSp = sp(s.mainEjectSpring)
                animate(menuBlob, all["Overrounded"]!!, ejSp, 1.0)
                animate(groupBlob, all["Quarter"]!!, ejSp, 0.0)
                write(menuBlob.kickAmount, kickAmount(s.menuKickBase), sp(s.kickRiseSpring))

                schedule(s.fullyExpandedDelay * s.speed) {
                    val cur = computeStates()
                    val eSp = sp(s.mainEjectSpring)
                    animate(menuBlob, cur["Menu"]!!, eSp, 1.0)
                    animate(groupBlob, cur["Quarter"]!!, eSp, 0.0)
                }
                schedule(s.menuKickReturnDelay * s.speed) {
                    write(menuBlob.kickAmount, 0.0, sp(s.mainEjectSpring))
                }
            } else {
                val abSp = sp(s.mainAbsorbSpring)
                animate(menuBlob, all["Pivot"]!!, abSp, 0.0)
                animate(groupBlob, all["Source"]!!, abSp, 1.0)
                write(menuBlob.kickAmount, kickAmount(s.menuKickBase), sp(s.kickRiseSpring))
                write(groupBlob.kickAmount, kickAmount(s.groupKickBase), abSp)
                schedule(s.menuKickReturnDelay * s.speed) {
                    write(menuBlob.kickAmount, 0.0, sp(s.mainAbsorbSpring))
                }
                schedule(s.groupKickReturnDelay * s.speed) {
                    write(groupBlob.kickAmount, 0.0, sp(s.mainAbsorbSpring))
                }
            }
            writeLensing(true)
            write(unionRadius, s.unionGaussianRadius, sp(s.unionRiseSpring))
            schedule((if (expanding) s.lensingGrowDelay else s.lensingShrinkDelay) * s.speed) { writeLensing(false) }
            schedule(if (expanding) s.unionGrowDuration else s.unionShrinkDuration) {
                write(unionRadius, 0.0, sp(s.unionReturnSpring))
            }
        }
        running = true
    }

    fun advance(dt: Double): Boolean {
        if (!running) return false
        var moving = false
        if (dt > 0.0) {
            moving = menuBlob.advance(dt) || moving
            moving = groupBlob.advance(dt) || moving
            moving = lensingAmount.step(dt) || moving
            moving = lensingHeight.step(dt) || moving
            moving = lensingBlur.step(dt) || moving
            moving = lensingScale.step(dt) || moving
            moving = unionRadius.step(dt) || moving
            time += dt
        }
        while (steps.isNotEmpty() && steps.first().time <= time + 1e-12) {
            steps.removeAt(0).action()
            moving = true
        }
        return moving || steps.isNotEmpty()
    }

    private fun shape(blob: MorphBlob): MorphBlobShape {
        val w = max(0.01, blob.width.value)
        val h = max(0.01, blob.height.value)
        val sx = max(0.001, blob.scaleX.value)
        val sy = max(0.001, blob.scaleY.value)
        val kick = blob.kickScale.value * blob.kickAmount.value
        val cx = blob.x.value
        val cy = blob.y.value + kick
        val drawW = w * sx
        val drawH = h * sy
        val r = clamp(blob.radius.value, 0.0, min(w * 0.5, h * 0.5)) * min(sx, sy)
        return MorphBlobShape(
            rect = RectD(cx - drawW * 0.5, cy - drawH * 0.5, drawW, drawH),
            radius = r,
            center = Vec2(cx, cy),
            scaleX = sx,
            scaleY = sy,
            progress = clamp(blob.progress.value, 0.0, 1.0)
        )
    }

    fun frame(): MorphFrameState {
        val menu = shape(menuBlob)
        val group = shape(groupBlob)
        return MorphFrameState(
            menu = menu,
            group = group,
            unionRadius = max(0.0, unionRadius.value),
            menuAlpha = menu.progress,
            groupAlpha = group.progress,
            menuBlur = settings.crossfadeBlur * (1.0 - menu.progress),
            groupBlur = settings.crossfadeBlur * (1.0 - group.progress)
        )
    }

    fun finish() {
        running = false
        steps.clear()
    }

    fun isClosingSettled(): Boolean {
        if (!running || expanding || steps.isNotEmpty()) return false
        val g = shape(groupBlob)
        val m = shape(menuBlob)
        val sc = rectCenter(collapsedFrame)
        return m.rect.width <= g.rect.width + 1.5 &&
            m.rect.height <= g.rect.height + 1.5 &&
            abs(g.center.x - sc.x) < 1.2 && abs(g.center.y - sc.y) < 1.2 &&
            abs(g.scaleX - 1.0) < 0.025 && abs(g.scaleY - 1.0) < 0.025 &&
            m.progress < 0.03
    }

    fun isOpeningSettled(): Boolean {
        if (!running || !expanding || steps.isNotEmpty()) return false
        val m = shape(menuBlob)
        val ec = rectCenter(expandedFrame)
        return abs(m.rect.width - expandedFrame.width) < 0.6 &&
            abs(m.rect.height - expandedFrame.height) < 0.6 &&
            abs(m.center.x - ec.x) < 0.6 && abs(m.center.y - ec.y) < 0.6 &&
            abs(m.radius - expandedRadius) < 0.6 &&
            abs(lensingAmount.value) < 0.5 && m.progress > 0.99
    }
}
