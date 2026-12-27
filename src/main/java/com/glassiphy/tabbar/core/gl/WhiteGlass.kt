package com.glassiphy.tabbar.core.gl

import android.opengl.GLES30
import com.glassiphy.tabbar.core.shaders.MAX_GLASS_GROUP_PLATTERS
import com.glassiphy.tabbar.core.shaders.Shaders
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

data class WhiteGlassItem(
    val cx: Float,
    val cy: Float,
    val halfW: Float,
    val halfH: Float,
    val radius: Float
)

/**
 * 1:1 port of liquid-glass/core/gl/whiteGlass.js
 * Automatic switching rule:
 *   - backdropMode == "light" || "white" -> whiteGlass shader
 *   - backdropMode == "image" || "dark"  -> classic UiUi / IPR shader
 */
object WhiteGlass {
    private val rectsBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS * 4)
    private val radiiBuf = FloatArray(MAX_GLASS_GROUP_PLATTERS)

    fun shouldUseWhiteGlass(backdropMode: String?): Boolean {
        return backdropMode == "light" || backdropMode == "white"
    }

    fun createProgram(label: String = "whiteGlass"): GlProgram {
        return GlUtils.createProgram(Shaders.FULLSCREEN_VERTEX_GLSL, Shaders.WHITE_GLASS_FRAG_GLSL, label)
    }

    fun draw(
        prog: GlProgram,
        width: Float,
        height: Float,
        dpr: Float,
        items: List<WhiteGlassItem>,
        smoothness: Float = 0f,
        dark: Boolean = false,
        clear: Boolean = false,
        shadowY: Float = 7f,
        shadowSigma: Float = 2.2f,
        shadowAlpha: Float? = null,
        lightX: Float = 0f,
        lightY: Float = -1f,
        opacity: Float = 1f,
        sourceTex: Int,
        backdropTex: Int = sourceTex,
        vao: Int
    ) {
        val count = min(MAX_GLASS_GROUP_PLATTERS, items.size)
        if (count <= 0) return

        rectsBuf.fill(0f)
        radiiBuf.fill(0f)
        var minSide = Float.POSITIVE_INFINITY
        for (i in 0 until count) {
            val it = items[i]
            rectsBuf[i * 4 + 0] = it.cx
            rectsBuf[i * 4 + 1] = it.cy
            rectsBuf[i * 4 + 2] = max(0.5f, it.halfW)
            rectsBuf[i * 4 + 3] = max(0.5f, it.halfH)
            radiiBuf[i] = it.radius
            minSide = min(minSide, min(it.halfW * 2f, it.halfH * 2f))
        }

        val shorter = max(1f, if (minSide.isFinite()) minSide else 44f)
        val bezel = min(20f, shorter * (if (clear) 0.36f else 0.25f))
        val pull = min(if (clear) 1.3f else 1.0f, 120f / shorter)
        val frostSigma = (if (clear) 0f else 10f) * dpr
        val frostLod = if (frostSigma > 0f) {
            (0.5 * ln(max(1.0, 1.0 + (12.0 / 11.0) * frostSigma * frostSigma)) / ln(2.0)).toFloat()
        } else 0f
        val rimSigma = 6f * dpr
        val rimLod = (0.5 * ln(max(1.0, 1.0 + (12.0 / 11.0) * rimSigma * rimSigma)) / ln(2.0)).toFloat()

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(prog.program)
        GLES30.glUniform2f(prog.loc("uViewportSize"), width, height)
        GLES30.glUniform1f(prog.loc("uPixel"), 1f / max(1f, dpr))
        GLES30.glUniform1i(prog.loc("uCount"), count)
        GLES30.glUniform4fv(prog.loc("uRects"), MAX_GLASS_GROUP_PLATTERS, rectsBuf, 0)
        GLES30.glUniform1fv(prog.loc("uRadii"), MAX_GLASS_GROUP_PLATTERS, radiiBuf, 0)
        GLES30.glUniform1f(prog.loc("uSmoothness"), smoothness)
        GLES30.glUniform1i(prog.loc("uFrosted"), if (clear) 0 else 1)
        GLES30.glUniform1f(prog.loc("uFrostLod"), frostLod)
        GLES30.glUniform1f(prog.loc("uRimLod"), rimLod)

        if (dark) {
            GLES30.glUniform4f(prog.loc("uFace"), 30f / 255f, 0.83f, 0.405f, 1.3f)
            GLES30.glUniform4f(
                prog.loc("uLighting"),
                if (clear) 0.22f else 0.275f,
                0.0825f,
                if (clear) 0.34f else 0.46f,
                0f
            )
        } else {
            GLES30.glUniform4f(prog.loc("uFace"), 128f / 255f, 0.55f, 0.06f, 1.2f)
            GLES30.glUniform4f(
                prog.loc("uLighting"),
                if (clear) 0.165f else 0.198f,
                0.099f,
                if (clear) 0.34f else 0.38f,
                0.30f
            )
        }
        GLES30.glUniform4f(prog.loc("uOptics"), bezel, pull, if (dark) 1f else 0f, 0f)

        val effShadowAlpha = shadowAlpha ?: if (dark) 0.28f else 0.012f
        GLES30.glUniform4f(prog.loc("uShadow"), 0f, shadowY, shadowSigma, effShadowAlpha)
        val lLen = hypot(lightX, lightY)
        GLES30.glUniform2f(
            prog.loc("uLight"),
            if (lLen > 1e-4f) lightX / lLen else 0f,
            if (lLen > 1e-4f) lightY / lLen else -1f
        )
        GLES30.glUniform1f(prog.loc("uOpacity"), opacity)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTex)
        GLES30.glUniform1i(prog.loc("uSource"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, backdropTex)
        GLES30.glUniform1i(prog.loc("uBackdrop"), 1)

        GLES30.glBindVertexArray(vao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }
}
