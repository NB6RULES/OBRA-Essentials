package com.nb6rules.obraessentials.cones

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.*

private fun buffer(data: FloatArray): FloatBuffer =
    ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(data); position(0) }

private fun program(vs: String, fs: String): Int {
    fun compile(type: Int, src: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
    return GLES20.glCreateProgram().also {
        GLES20.glAttachShader(it, compile(GLES20.GL_VERTEX_SHADER, vs))
        GLES20.glAttachShader(it, compile(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(it)
    }
}

/** Camera image plus flat-coloured cone markers. Every method runs on the GL thread. */
class ArRenderer {
    var cameraTexture = 0; private set
    private var bgProgram = 0
    private var meshProgram = 0
    private val quad = buffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uv = buffer(FloatArray(8))
    private var uvReady = false

    // Unit meshes: radius 1, cylinder and cone stand on y = 0 with height 1.
    private val segments = 28
    private fun ring(i: Int) = (2 * PI * i / segments).let { cos(it).toFloat() to sin(it).toFloat() }
    private val cylinder = buffer((0 until segments).flatMap { i ->
        val (x0, z0) = ring(i); val (x1, z1) = ring(i + 1)
        listOf(x0, 0f, z0, x1, 0f, z1, x1, 1f, z1, x0, 0f, z0, x1, 1f, z1, x0, 1f, z0, 0f, 1f, 0f, x0, 1f, z0, x1, 1f, z1)
    }.toFloatArray())
    private val cone = buffer((0 until segments).flatMap { i ->
        val (x0, z0) = ring(i); val (x1, z1) = ring(i + 1)
        listOf(x0, 0f, z0, x1, 0f, z1, 0f, 1f, 0f)
    }.toFloatArray())
    private val sphere = buffer((0 until 12).flatMap { j ->
        (0 until segments).flatMap { i ->
            fun v(a: Int, b: Int): List<Float> {
                val lat = (-PI / 2 + PI * b / 12).toFloat(); val (x, z) = ring(a)
                return listOf(x * cos(lat), sin(lat), z * cos(lat))
            }
            v(i, j) + v(i + 1, j) + v(i + 1, j + 1) + v(i, j) + v(i + 1, j + 1) + v(i, j + 1)
        }
    }.toFloatArray())

    fun create() {
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        cameraTexture = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        bgProgram = program(
            "attribute vec4 p; attribute vec2 t; varying vec2 v; void main(){ gl_Position = p; v = t; }",
            "#extension GL_OES_EGL_image_external : require\nprecision mediump float; varying vec2 v; uniform samplerExternalOES s; void main(){ gl_FragColor = texture2D(s, v); }")
        meshProgram = program(
            "uniform mat4 m; attribute vec4 p; void main(){ gl_Position = m * p; }",
            "precision mediump float; uniform vec4 c; void main(){ gl_FragColor = c; }")
        uvReady = false
    }

    fun background(frame: Frame) {
        if (!uvReady || frame.hasDisplayGeometryChanged()) {
            quad.position(0); uv.position(0)
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, uv)
            uvReady = true
        }
        if (frame.timestamp == 0L) return
        quad.position(0); uv.position(0)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProgram)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        val p = GLES20.glGetAttribLocation(bgProgram, "p"); val t = GLES20.glGetAttribLocation(bgProgram, "t")
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(p); GLES20.glDisableVertexAttribArray(t)
        GLES20.glDepthMask(true)
    }

    private class Part(val mesh: FloatBuffer, val x: Float, val y: Float, val z: Float, val sx: Float, val sy: Float, val sz: Float, val color: FloatArray)

    private fun rgba(c: ConeColor, a: Float) = floatArrayOf(c.color.red, c.color.green, c.color.blue, a)

    private fun parts(m: Marker, tolerance: Float): List<Part> {
        val out = ArrayList<Part>()
        val (x, y, z) = m.pos
        fun add(mesh: FloatBuffer, dy: Float, r: Float, h: Float, c: FloatArray) { out += Part(mesh, x, y + dy, z, r, h, r, c) }
        fun ball(dy: Float, r: Float, c: FloatArray) = add(sphere, dy, r, r, c)
        val white = floatArrayOf(1f, 1f, 1f, 1f)
        val red = floatArrayOf(1f, 0.23f, 0.19f, 1f)
        when (m.kind) {
            "cursor" -> ball(0.004f, 0.015f, white)
            "refA", "refB" -> {
                val c = if (m.kind == "refA") floatArrayOf(1f, 0.18f, 0.33f, 1f) else floatArrayOf(0.19f, 0.69f, 0.78f, 1f)
                add(cylinder, 0f, 0.008f, 0.8f, c); ball(0.82f, 0.05f, c); add(cylinder, 0f, 0.06f, 0.004f, c)
            }
            "pending" -> add(cylinder, 0.002f, 0.09f, 0.008f, rgba(m.color, 0.5f))
            "skipped" -> add(cylinder, 0.002f, 0.09f, 0.008f, floatArrayOf(0.56f, 0.56f, 0.58f, 0.6f))
            "accepted" -> add(cylinder, 0f, 0.07f, 0.012f, rgba(m.color, 1f))
            "placed" -> add(cone, 0f, 0.07f, 0.16f, rgba(m.color, 1f))
            "flag" -> add(cone, 0f, 0.07f, 0.16f, red)
            "ghost" -> {
                val h = m.color.height; val r = m.color.baseRadius
                add(cylinder, 0.001f, r, 0.002f, floatArrayOf(1f, 1f, 1f, 0.25f))
                add(cylinder, 0.002f, max(tolerance, 0.01f) + 0.004f, 0.003f, floatArrayOf(0.2f, 0.78f, 0.35f, 0.45f))
                add(cone, 0f, r, h, rgba(m.color, 0.55f))
                add(cylinder, h + 0.05f, 0.012f, 1.6f, rgba(m.color, 0.85f))
                ball(h + 1.7f, 0.07f, rgba(m.color, 1f))
                ball(0.008f, 0.012f, white)
                ball(h, 0.014f, white)
            }
        }
        return out
    }

    fun draw(viewProjection: FloatArray, markers: List<Marker>, tolerance: Float, planes: Collection<Plane>) {
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(meshProgram)
        val p = GLES20.glGetAttribLocation(meshProgram, "p")
        val mLoc = GLES20.glGetUniformLocation(meshProgram, "m")
        val cLoc = GLES20.glGetUniformLocation(meshProgram, "c")
        GLES20.glEnableVertexAttribArray(p)
        val model = FloatArray(16); val mvp = FloatArray(16)

        GLES20.glDepthMask(false)
        for (plane in planes) {
            val poly = plane.polygon ?: continue
            val n = poly.limit() / 2
            if (n < 3) continue
            val v = FloatArray(n * 3)
            for (i in 0 until n) { v[i * 3] = poly.get(i * 2); v[i * 3 + 2] = poly.get(i * 2 + 1) }
            plane.centerPose.toMatrix(model, 0)
            Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
            GLES20.glUniformMatrix4fv(mLoc, 1, false, mvp, 0)
            GLES20.glUniform4f(cLoc, 0.2f, 0.8f, 1f, 0.15f)
            GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, 0, buffer(v))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, n)
        }

        val all = markers.flatMap { parts(it, tolerance) }
        // Solid parts first, then see-through ones without writing depth.
        for (solid in listOf(true, false)) {
            GLES20.glDepthMask(solid)
            for (part in all) {
                if ((part.color[3] >= 1f) != solid) continue
                Matrix.setIdentityM(model, 0)
                Matrix.translateM(model, 0, part.x, part.y, part.z)
                Matrix.scaleM(model, 0, part.sx, part.sy, part.sz)
                Matrix.multiplyMM(mvp, 0, viewProjection, 0, model, 0)
                GLES20.glUniformMatrix4fv(mLoc, 1, false, mvp, 0)
                GLES20.glUniform4fv(cLoc, 1, part.color, 0)
                part.mesh.position(0)
                GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, 0, part.mesh)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, part.mesh.limit() / 3)
            }
        }
        GLES20.glDisableVertexAttribArray(p)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }
}
