package com.glassiphy.tabbar.core.gl

import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

data class GlProgram(
    val program: Int,
    val uniforms: Map<String, Int>,
    val label: String
) {
    fun loc(name: String): Int = uniforms[name] ?: uniforms["$name[0]"] ?: -1
}

data class RenderTarget(
    var fbo: Int,
    var levelFbos: IntArray,
    var texture: Int,
    var width: Int,
    var height: Int,
    val mipmapped: Boolean,
    var levels: Int
)

data class PixelRect(val x: Int, val y: Int, val w: Int, val h: Int)

/**
 * 1:1 OpenGL ES 3.0 port of liquid-glass/core/gl/glUtils.js
 * Uses immutable GLES30.glTexStorage2D() matching IPR Texture.cpp:78.
 */
object GlUtils {
    private val flipYMatrix = Matrix().apply { postScale(1f, -1f) }

    fun compileShader(type: Int, source: String, label: String = ""): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            throw RuntimeException("Shader compile error ($label):\n$log")
        }
        return shader
    }

    fun createProgram(vertSrc: String, fragSrc: String, label: String = ""): GlProgram {
        val vert = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc, "$label.vert")
        val frag = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc, "$label.frag")
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vert)
        GLES30.glAttachShader(program, frag)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(vert)
        GLES30.glDeleteShader(frag)

        val status = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(program)
            GLES30.glDeleteProgram(program)
            throw RuntimeException("Program link error ($label):\n$log")
        }

        val countArr = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_ACTIVE_UNIFORMS, countArr, 0)
        val uniforms = HashMap<String, Int>(countArr[0] * 2)
        val sizeArr = IntArray(1)
        val typeArr = IntArray(1)
        for (i in 0 until countArr[0]) {
            val name = GLES30.glGetActiveUniform(program, i, sizeArr, 0, typeArr, 0)
            if (name != null) {
                val loc = GLES30.glGetUniformLocation(program, name)
                uniforms[name] = loc
                if (name.endsWith("[0]")) {
                    uniforms[name.removeSuffix("[0]")] = loc
                }
            }
        }
        return GlProgram(program, uniforms, label)
    }

    private fun computeMipLevels(width: Int, height: Int): Int {
        val maxDim = max(max(width, height), 1)
        return min(8, floor(ln(maxDim.toDouble()) / ln(2.0)).toInt() + 1)
    }

    fun createRenderTarget(width: Int, height: Int, mipmapped: Boolean = false): RenderTarget {
        val safeW = max(1, width)
        val safeH = max(1, height)
        val levels = if (mipmapped) computeMipLevels(safeW, safeH) else 1
        val texture = allocateTextureStorage(safeW, safeH, levels, mipmapped)
        val levelFbos = createLevelFramebuffers(texture, levels)
        return RenderTarget(
            fbo = levelFbos[0],
            levelFbos = levelFbos,
            texture = texture,
            width = safeW,
            height = safeH,
            mipmapped = mipmapped,
            levels = levels
        )
    }

    private fun allocateTextureStorage(width: Int, height: Int, levels: Int, mipmapped: Boolean): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            if (mipmapped) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, max(1, width), max(1, height))
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, levels - 1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex[0]
    }

    private fun createLevelFramebuffers(texture: Int, levels: Int): IntArray {
        val levelFbos = IntArray(levels)
        GLES30.glGenFramebuffers(levels, levelFbos, 0)
        for (lvl in 0 until levels) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, levelFbos[lvl])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                texture,
                lvl
            )
            val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
            if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                throw RuntimeException("Framebuffer incomplete at mip level $lvl: 0x${status.toString(16)}")
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return levelFbos
    }

    fun resizeRenderTarget(rt: RenderTarget, width: Int, height: Int) {
        val safeW = max(1, width)
        val safeH = max(1, height)
        if (rt.width == safeW && rt.height == safeH) return
        GLES30.glDeleteFramebuffers(rt.levelFbos.size, rt.levelFbos, 0)
        GLES30.glDeleteTextures(1, intArrayOf(rt.texture), 0)

        rt.width = safeW
        rt.height = safeH
        rt.levels = if (rt.mipmapped) computeMipLevels(safeW, safeH) else 1
        rt.texture = allocateTextureStorage(safeW, safeH, rt.levels, rt.mipmapped)
        rt.levelFbos = createLevelFramebuffers(rt.texture, rt.levels)
        rt.fbo = rt.levelFbos[0]
    }

    /**
     * Exact 1:1 port of IPR VariableBlurPrograms 9-tap separable binomial Gaussian mip pyramid.
     */
    fun buildBinomialMipmap(
        rt: RenderTarget,
        progDownsample: GlProgram,
        vao: Int,
        dirtyRect: PixelRect? = null
    ) {
        if (!rt.mipmapped || rt.levels <= 1) return
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(progDownsample.program)
        GLES30.glBindVertexArray(vao)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rt.texture)
        GLES30.glUniform1i(progDownsample.loc("uChainInput"), 0)

        var w = rt.width
        var h = rt.height
        var rx0 = dirtyRect?.x ?: 0
        var ry0 = dirtyRect?.y ?: 0
        var rx1 = if (dirtyRect != null) dirtyRect.x + dirtyRect.w else w
        var ry1 = if (dirtyRect != null) dirtyRect.y + dirtyRect.h else h

        if (dirtyRect != null) {
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
        }
        val uTexel = progDownsample.loc("uTexel")
        val uSize = progDownsample.loc("uSize")
        for (lvl in 1 until rt.levels) {
            w = max(1, w shr 1)
            h = max(1, h shr 1)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, lvl - 1)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, lvl - 1)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, rt.levelFbos[lvl])
            GLES30.glViewport(0, 0, w, h)
            if (dirtyRect != null) {
                rx0 = max(0, floor(rx0 * 0.5).toInt() - 2)
                ry0 = max(0, floor(ry0 * 0.5).toInt() - 2)
                rx1 = min(w, ceil(rx1 * 0.5).toInt() + 2)
                ry1 = min(h, ceil(ry1 * 0.5).toInt() + 2)
                GLES30.glScissor(rx0, ry0, max(1, rx1 - rx0), max(1, ry1 - ry0))
            }
            GLES30.glUniform2f(uTexel, 1f / w.toFloat(), 1f / h.toFloat())
            GLES30.glUniform2f(uSize, w.toFloat(), h.toFloat())
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }
        if (dirtyRect != null) {
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        }

        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_BASE_LEVEL, 0)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAX_LEVEL, rt.levels - 1)
        GLES30.glViewport(0, 0, rt.width, rt.height)
    }

    fun createEmptyTexture(width: Int = 2, height: Int = 2): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            max(1, width), max(1, height), 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return tex[0]
    }

    fun clearAndResizeTexture(texture: Int, width: Int, height: Int) {
        val safeW = max(1, width)
        val safeH = max(1, height)
        val zeros = ByteBuffer.allocateDirect(safeW * safeH * 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8,
            safeW, safeH, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, zeros
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    /**
     * Flips an Android Bitmap vertically so UV (0, 0) is bottom-left — matches
     * WebGL2's gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true) verbatim.
     */
    fun flipBitmapY(src: Bitmap): Bitmap {
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, flipYMatrix, false)
    }

    /**
     * Uploads a full-size Bitmap (top-left origin) into a mipmapped or single-level texture.
     */
    fun uploadFullBitmapFlipped(texture: Int, bitmap: Bitmap) {
        val flipped = flipBitmapY(bitmap)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, flipped)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (flipped !== bitmap) flipped.recycle()
    }

    /**
     * Uploads only a sub-rectangle Bitmap (in top-left px coordinates) into a full-size GL texture.
     */
    fun uploadBitmapRegionFlipped(
        texture: Int,
        bitmap: Bitmap,
        destX: Int,
        destTopY: Int,
        fullHeight: Int
    ) {
        val flipped = flipBitmapY(bitmap)
        val destGlY = fullHeight - destTopY - flipped.height
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, destX, destGlY, flipped)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        if (flipped !== bitmap) flipped.recycle()
    }
}
