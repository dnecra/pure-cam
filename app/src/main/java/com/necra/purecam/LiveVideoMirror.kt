package com.necra.purecam

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.necra.purecam.core.VideoMath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Mirrors the live camera stream on its way to the MediaRecorder input surface.
 *
 * MediaRecorder has no mirror option, and flipping a finished clip means decoding and
 * re-encoding it, which takes far longer than real time. Rendering the camera frames through a
 * one-pass GL flip leaves the encoder untouched, so [VideoRecorder.stop] finalises the already
 * mirrored MP4 immediately, exactly like an unmirrored recording.
 *
 * The flip axes come from [com.necra.purecam.core.VideoMath.mirrorFlipsX] because the encoder
 * stores frames in sensor orientation and the container applies the rotation hint on playback.
 *
 * It also rebases the camera's absolute timestamps to a zero-based, strictly increasing
 * timeline: the encoder writes whatever presentation time it receives, and absolute values
 * (nanoseconds since boot) end up as a multi-hour movie duration in the MP4 header.
 */
internal class LiveVideoMirror(
    recorderSurface: Surface,
    private val width: Int,
    private val height: Int,
    private val flipX: Boolean,
    private val flipY: Boolean
) {
    private val thread = HandlerThread("PureCam/LiveMirror").apply { start() }
    private val handler = Handler(thread.looper)
    private val ready = CountDownLatch(1)

    private var egl: EglState? = null
    private var surfaceTexture: SurfaceTexture? = null
    private var renderer: FrameRenderer? = null
    private var cameraSurface: Surface? = null
    private var active = false
    private var failed = false
    private var mirroredFrames = 0

    // Camera timestamps are absolute clock values. The encoder timeline must start at zero
    // and never repeat a value, or MediaRecorder writes a movie with a huge duration.
    private var firstTimestampNs = -1L
    private var lastTimestampNs = -1L

    /** Surface the camera session draws into; the frames are copied to the recorder from GL. */
    val inputSurface: Surface

    init {
        var error: Throwable? = null
        handler.post {
            try {
                val state = EglState(recorderSurface).apply { makeCurrent() }
                val textureId = state.createExternalTexture()
                val texture = SurfaceTexture(textureId).apply {
                    setDefaultBufferSize(width, height)
                    setOnFrameAvailableListener({ onFrameAvailable() }, handler)
                }
                egl = state
                surfaceTexture = texture
                cameraSurface = Surface(texture)
                renderer = FrameRenderer(textureId, width, height, flipX, flipY)
            } catch (t: Throwable) {
                error = t
            } finally {
                ready.countDown()
            }
        }
        if (!ready.await(2, TimeUnit.SECONDS)) {
            error = IllegalStateException("timed out preparing the live mirror")
        }
        val surface = cameraSurface
        if (error != null || surface == null) {
            handler.post { releaseGl() }
            thread.quitSafely()
            throw IllegalStateException("Could not prepare the live mirror", error)
        }
        inputSurface = surface
        Log.i(
            "PureCam/LiveMirror",
            "mirroring ${width}x$height flipX=$flipX flipY=$flipY"
        )
    }

    /** Starts copying frames. Call after the MediaRecorder itself has started. */
    fun start() {
        val done = CountDownLatch(1)
        handler.post {
            active = true
            done.countDown()
        }
        done.await(1, TimeUnit.SECONDS)
    }

    /**
     * Stops copying frames. Call before the MediaRecorder itself is stopped. Waits for any
     * in-flight frame so the encoder is not torn down mid-swap.
     */
    fun stop() {
        val done = CountDownLatch(1)
        handler.post {
            active = false
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
    }

    fun release() {
        handler.post { releaseGl() }
        thread.quitSafely()
        runCatching { thread.join(1_000) }
    }

    private fun onFrameAvailable() {
        val texture = surfaceTexture ?: return
        if (failed) {
            runCatching { texture.updateTexImage() }
            return
        }
        try {
            texture.updateTexImage()
            if (active) {
                renderer?.draw(texture)
                egl?.swapBuffers(relativeTimestamp(texture.timestamp))
                mirroredFrames++
            }
        } catch (t: Throwable) {
            // Keep draining frames so the camera never stalls; the clip may then be unmirrored.
            failed = true
            Log.e("PureCam/LiveMirror", "live mirror frame failed", t)
        }
    }

    /** Zero-based presentation time for the encoder, strictly increasing. */
    private fun relativeTimestamp(rawNs: Long): Long {
        if (firstTimestampNs < 0) firstTimestampNs = rawNs
        val rebased = VideoMath.monotonicTimestamp(
            VideoMath.rebaseTimestamp(rawNs, firstTimestampNs),
            lastTimestampNs
        )
        lastTimestampNs = rebased
        return rebased
    }

    private fun releaseGl() {
        if (mirroredFrames > 0) {
            Log.i("PureCam/LiveMirror", "mirrored $mirroredFrames frames")
            mirroredFrames = 0
        }
        runCatching { renderer?.release() }
        renderer = null
        runCatching { surfaceTexture?.release() }
        surfaceTexture = null
        cameraSurface?.let { surface ->
            cameraSurface = null
            runCatching { surface.release() }
        }
        runCatching { egl?.release() }
        egl = null
        active = false
    }

    private class EglState(window: Surface) {
        private val display: EGLDisplay
        private val context: EGLContext
        private val surface: EGLSurface

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }

            val configAttrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                // EGL_ANDROID_recordable: guarantees the surface can be consumed by an encoder.
                0x3142, 1,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(
                EGL14.eglChooseConfig(display, configAttrs, 0, configs, 0, 1, count, 0) &&
                    count[0] > 0 && configs[0] != null
            ) { "no EGL config" }
            val config = configs[0]!!

            context = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                0
            )
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

            surface = EGL14.eglCreateWindowSurface(
                display,
                config,
                window,
                intArrayOf(EGL14.EGL_NONE),
                0
            )
            check(surface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
        }

        fun makeCurrent() {
            check(EGL14.eglMakeCurrent(display, surface, surface, context)) {
                "eglMakeCurrent failed"
            }
        }

        fun createExternalTexture(): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            check(ids[0] != 0) { "could not create texture" }
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MIN_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_MAG_FILTER,
                GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_S,
                GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
                GLES20.GL_TEXTURE_WRAP_T,
                GLES20.GL_CLAMP_TO_EDGE
            )
            return ids[0]
        }

        fun swapBuffers(timestampNs: Long) {
            EGLExt.eglPresentationTimeANDROID(display, surface, timestampNs)
            check(EGL14.eglSwapBuffers(display, surface)) { "eglSwapBuffers failed" }
        }

        fun release() {
            EGL14.eglMakeCurrent(
                display,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_SURFACE,
                EGL14.EGL_NO_CONTEXT
            )
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
    }

    private class FrameRenderer(
        private val textureId: Int,
        private val viewportWidth: Int,
        private val viewportHeight: Int,
        flipX: Boolean,
        flipY: Boolean
    ) {
        private val program: Int
        private val positionSlot: Int
        private val texCoordSlot: Int
        private val texMatrixSlot: Int
        private val samplerSlot: Int
        private val vertices: FloatBuffer
        private val texMatrix = FloatArray(16)

        init {
            program = link(
                """
                attribute vec4 aPosition;
                attribute vec2 aTexCoord;
                uniform mat4 uTexMatrix;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = aPosition;
                    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
                }
                """.trimIndent(),
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES sTexture;
                void main() {
                    gl_FragColor = texture2D(sTexture, vTexCoord);
                }
                """.trimIndent()
            )
            positionSlot = GLES20.glGetAttribLocation(program, "aPosition")
            texCoordSlot = GLES20.glGetAttribLocation(program, "aTexCoord")
            texMatrixSlot = GLES20.glGetUniformLocation(program, "uTexMatrix")
            samplerSlot = GLES20.glGetUniformLocation(program, "sTexture")

            // Flip the quad itself. The SurfaceTexture transform (which may carry a crop inset)
            // stays untouched and the mirror is exact.
            val x0 = if (flipX) 1f else -1f
            val y0 = if (flipY) 1f else -1f
            val data = floatArrayOf(
                x0, y0, 0f, 0f,
                -x0, y0, 1f, 0f,
                x0, -y0, 0f, 1f,
                -x0, -y0, 1f, 1f
            )
            vertices = ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(data)
                    position(0)
                }
        }

        fun draw(surfaceTexture: SurfaceTexture) {
            surfaceTexture.getTransformMatrix(texMatrix)

            GLES20.glUseProgram(program)
            GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
            GLES20.glUniform1i(samplerSlot, 0)
            GLES20.glUniformMatrix4fv(texMatrixSlot, 1, false, texMatrix, 0)

            vertices.position(0)
            GLES20.glVertexAttribPointer(
                positionSlot, 2, GLES20.GL_FLOAT, false, 4 * 4, vertices
            )
            vertices.position(2)
            GLES20.glVertexAttribPointer(
                texCoordSlot, 2, GLES20.GL_FLOAT, false, 4 * 4, vertices
            )
            GLES20.glEnableVertexAttribArray(positionSlot)
            GLES20.glEnableVertexAttribArray(texCoordSlot)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(positionSlot)
            GLES20.glDisableVertexAttribArray(texCoordSlot)
        }

        fun release() {
            GLES20.glDeleteProgram(program)
        }

        private fun link(vertexSource: String, fragmentSource: String): Int {
            val vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource)
            val fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
            val id = GLES20.glCreateProgram()
            GLES20.glAttachShader(id, vertex)
            GLES20.glAttachShader(id, fragment)
            GLES20.glLinkProgram(id)
            val status = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, status, 0)
            GLES20.glDeleteShader(vertex)
            GLES20.glDeleteShader(fragment)
            check(status[0] == GLES20.GL_TRUE) { "could not link mirror program" }
            return id
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) {
                "mirror shader failed: ${GLES20.glGetShaderInfoLog(shader)}"
            }
            return shader
        }
    }
}
