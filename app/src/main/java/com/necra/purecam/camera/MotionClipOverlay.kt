package com.necra.purecam.camera

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import com.necra.purecam.FilmOverlays
import com.necra.purecam.OverlayLayers
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.OverlayTransformMath
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Hardware-accelerated GPU overlay compositor for Live Photo MP4 motion clips.
 *
 * Decodes the short (~1.5 s HD) clip straight into an OpenGL ES [SurfaceTexture], composites the
 * exact same procedural film overlays (`BURN_IN` multiply + screen, `LIGHT_LEAK` screen, `DUST`
 * marks + animated 35mm grain) aligned to the track rotation using the shared per-shot seed, and
 * encodes directly through a hardware H.264 [MediaCodec] input surface — zero CPU pixel copies.
 */
internal object MotionClipOverlay {

    private const val TAG = "PureCam/ClipOverlay"
    private const val EGL_RECORDABLE_ANDROID = 0x3142
    private const val OUTPUT_BITRATE = 6_000_000
    private const val TIMEOUT_US = 10_000L
    private const val FRAME_WAIT_MS = 1_500L

    fun apply(
        inputFile: File,
        outputFile: File,
        styles: Set<OverlayStyle>,
        seed: Long
    ): Boolean {
        if (styles.isEmpty() || !inputFile.exists() || inputFile.length() < 4_096L) return false

        var extractor: MediaExtractor? = null
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var renderer: GlOverlayRenderer? = null
        var decoderSurface: Surface? = null
        var surfaceTexture: SurfaceTexture? = null
        var encoderSurface: Surface? = null
        var frameThread: HandlerThread? = null

        try {
            extractor = MediaExtractor().apply { setDataSource(inputFile.absolutePath) }
            var videoTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    videoTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (videoTrackIndex < 0 || inputFormat == null) return false
            extractor.selectTrack(videoTrackIndex)

            val inputMime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val rawW = inputFormat.getInteger(MediaFormat.KEY_WIDTH)
            val rawH = inputFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val encW = rawW and 1.inv()
            val encH = rawH and 1.inv()
            if (encW <= 0 || encH <= 0) return false

            val rotation = readRotation(inputFormat, inputFile)
            val frameRate = if (inputFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                runCatching { inputFormat.getInteger(MediaFormat.KEY_FRAME_RATE) }.getOrDefault(30)
            } else {
                30
            }.coerceIn(15, 60)

            val (displayW, displayH) = OverlayTransformMath.displaySizeForRotation(encW, encH, rotation)
            val layers = FilmOverlays.renderOverlayLayers(displayW, displayH, styles, seed)

            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, encW, encH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, OUTPUT_BITRATE)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = encoder.createInputSurface()
            encoder.start()

            renderer = GlOverlayRenderer(
                encoderSurface = encoderSurface,
                encWidth = encW,
                encHeight = encH,
                displayWidth = displayW,
                displayHeight = displayH,
                rotationDegrees = rotation,
                layers = layers
            )
            layers.recycle()

            val frameSync = Object()
            var frameAvailable = false
            frameThread = HandlerThread("purecam-overlay-gl").apply { start() }
            surfaceTexture = SurfaceTexture(renderer.videoTextureId).apply {
                setOnFrameAvailableListener({
                    synchronized(frameSync) {
                        frameAvailable = true
                        frameSync.notifyAll()
                    }
                }, Handler(frameThread.looper))
            }
            decoderSurface = Surface(surfaceTexture)

            decoder = MediaCodec.createDecoderByType(inputMime)
            // Keep decoded buffers in raw encoded orientation so muxer.setOrientationHint(rotation)
            // is the single source of truth and never double-rotates on Pixel/C2 decoders.
            inputFormat.setInteger(MediaFormat.KEY_ROTATION, 0)
            decoder.configure(inputFormat, decoderSurface, null, 0)
            decoder.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer.setOrientationHint(rotation)

            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            val stMatrix = FloatArray(16)
            var muxerTrackIndex = -1
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var frameCount = 0
            val deadlineMs = System.currentTimeMillis() + 12_000L

            while (!encoderDone) {
                if (System.currentTimeMillis() > deadlineMs) {
                    Log.w(TAG, "Live Photo overlay pass timed out after $frameCount frames")
                    return false
                }
                // 1. Feed compressed samples into decoder.
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            val ptsUs = extractor.sampleTime
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                            extractor.advance()
                        }
                    }
                }

                // 2. Drain decoded frames -> render with GL overlay -> push to encoder surface.
                if (!decoderDone) {
                    val decIdx = decoder.dequeueOutputBuffer(decInfo, TIMEOUT_US)
                    when {
                        decIdx >= 0 -> {
                            val doRender = decInfo.size > 0
                            if (doRender) {
                                synchronized(frameSync) { frameAvailable = false }
                            }
                            decoder.releaseOutputBuffer(decIdx, doRender)
                            if (doRender) {
                                val gotFrame = synchronized(frameSync) {
                                    val deadline = System.currentTimeMillis() + FRAME_WAIT_MS
                                    while (!frameAvailable) {
                                        val remaining = deadline - System.currentTimeMillis()
                                        if (remaining <= 0L) break
                                        frameSync.wait(remaining)
                                    }
                                    frameAvailable
                                }
                                if (gotFrame) {
                                    surfaceTexture.updateTexImage()
                                    surfaceTexture.getTransformMatrix(stMatrix)
                                    renderer.drawFrame(
                                        stMatrix = stMatrix,
                                        grainSeed = ((seed and 0xFFFFL) + frameCount * 7919L).toFloat(),
                                        presentationTimeNs = decInfo.presentationTimeUs * 1_000L
                                    )
                                    frameCount++
                                }
                            }
                            if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                decoderDone = true
                                encoder.signalEndOfInputStream()
                            }
                        }
                        decIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    }
                }

                // 3. Drain H.264 encoder into MediaMuxer.
                drainEncoder@ while (true) {
                    val encIdx = encoder.dequeueOutputBuffer(encInfo, if (decoderDone) TIMEOUT_US else 0L)
                    when {
                        encIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> break@drainEncoder
                        encIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                muxerTrackIndex = muxer.addTrack(encoder.outputFormat)
                                muxer.start()
                                muxerStarted = true
                            }
                        }
                        encIdx >= 0 -> {
                            val outBuf = encoder.getOutputBuffer(encIdx)
                            if (outBuf != null && encInfo.size > 0 &&
                                (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                muxerStarted
                            ) {
                                outBuf.position(encInfo.offset)
                                outBuf.limit(encInfo.offset + encInfo.size)
                                muxer.writeSampleData(muxerTrackIndex, outBuf, encInfo)
                            }
                            encoder.releaseOutputBuffer(encIdx, false)
                            if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                encoderDone = true
                                break@drainEncoder
                            }
                        }
                    }
                }
            }

            return frameCount > 0 && outputFile.exists() && outputFile.length() > 4_096L
        } catch (t: Throwable) {
            Log.w(TAG, "Live Photo GPU overlay pass failed; falling back to un-overlaid clip", t)
            runCatching { outputFile.delete() }
            return false
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor?.release() }
            runCatching { decoderSurface?.release() }
            runCatching { surfaceTexture?.release() }
            runCatching { renderer?.release() }
            runCatching { encoderSurface?.release() }
            runCatching { frameThread?.quitSafely() }
        }
    }

    private fun readRotation(format: MediaFormat, file: File): Int {
        if (format.containsKey(MediaFormat.KEY_ROTATION)) {
            runCatching { return format.getInteger(MediaFormat.KEY_ROTATION) }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull() ?: 0
        } catch (_: Throwable) {
            0
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Minimal EGL 1.4 + OpenGL ES 2.0 quad renderer that composites the decoded video frame with
     * pre-rendered Multiply, Screen, and Dust textures plus animated 35mm Overlay grain.
     */
    private class GlOverlayRenderer(
        encoderSurface: Surface,
        private val encWidth: Int,
        private val encHeight: Int,
        displayWidth: Int,
        displayHeight: Int,
        rotationDegrees: Int,
        layers: OverlayLayers
    ) {
        private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0

        val videoTextureId: Int
        private val multTexId: Int
        private val screenTexId: Int
        private val dustTexId: Int
        private val hasMult: Float = if (layers.multiplyBitmap != null) 1f else 0f
        private val hasScreen: Float = if (layers.screenBitmap != null) 1f else 0f
        private val hasDust: Float = if (layers.dustBitmap != null) 1f else 0f
        private val hasGrain: Float = if (layers.hasGrain) 1f else 0f
        private val grainScaleX: Float
        private val grainScaleY: Float

        private val vertexBuffer = ByteBuffer.allocateDirect(4 * 6 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        private val aPosLoc: Int
        private val aGlUvLoc: Int
        private val aOvUvLoc: Int
        private val uStMatrixLoc: Int
        private val uVideoTexLoc: Int
        private val uMultTexLoc: Int
        private val uScreenTexLoc: Int
        private val uDustTexLoc: Int
        private val uHasMultLoc: Int
        private val uHasScreenLoc: Int
        private val uHasDustLoc: Int
        private val uHasGrainLoc: Int
        private val uGrainScaleLoc: Int
        private val uGrainSeedLoc: Int

        init {
            eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(
                EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0) &&
                    numConfigs[0] > 0
            ) { "eglChooseConfig failed" }

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            eglContext = EGL14.eglCreateContext(
                eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0
            )
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }

            eglSurface = EGL14.eglCreateWindowSurface(
                eglDisplay, configs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0
            )
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
            check(EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                "eglMakeCurrent failed"
            }

            // Match FilmOverlays.drawGrain scale (long side capped at 900).
            val longSide = max(displayWidth, displayHeight).toFloat()
            val gW = longSide.coerceAtMost(900f).coerceAtLeast(320f)
            val gH = (gW * displayHeight / displayWidth.coerceAtLeast(1)).coerceAtLeast(1f)
            grainScaleX = gW
            grainScaleY = gH

            // Triangle strip corners: BL, BR, TL, TR.
            // bufUv has (0,0) at top-left and (1,1) at bottom-right; glUv has (0,0) at bottom-left.
            val (blDx, blDy) = OverlayTransformMath.bufferToDisplayUv(0f, 1f, rotationDegrees)
            val (brDx, brDy) = OverlayTransformMath.bufferToDisplayUv(1f, 1f, rotationDegrees)
            val (tlDx, tlDy) = OverlayTransformMath.bufferToDisplayUv(0f, 0f, rotationDegrees)
            val (trDx, trDy) = OverlayTransformMath.bufferToDisplayUv(1f, 0f, rotationDegrees)

            val verts = floatArrayOf(
                // x,    y,   glU, glV, ovU,  ovV
                -1f, -1f, 0f, 0f, blDx, blDy,
                 1f, -1f, 1f, 0f, brDx, brDy,
                -1f,  1f, 0f, 1f, tlDx, tlDy,
                 1f,  1f, 1f, 1f, trDx, trDy
            )
            vertexBuffer.put(verts).position(0)

            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            aPosLoc = GLES20.glGetAttribLocation(program, "aPosition")
            aGlUvLoc = GLES20.glGetAttribLocation(program, "aGlUv")
            aOvUvLoc = GLES20.glGetAttribLocation(program, "aOvUv")
            uStMatrixLoc = GLES20.glGetUniformLocation(program, "uStMatrix")
            uVideoTexLoc = GLES20.glGetUniformLocation(program, "uVideoTex")
            uMultTexLoc = GLES20.glGetUniformLocation(program, "uMultTex")
            uScreenTexLoc = GLES20.glGetUniformLocation(program, "uScreenTex")
            uDustTexLoc = GLES20.glGetUniformLocation(program, "uDustTex")
            uHasMultLoc = GLES20.glGetUniformLocation(program, "uHasMult")
            uHasScreenLoc = GLES20.glGetUniformLocation(program, "uHasScreen")
            uHasDustLoc = GLES20.glGetUniformLocation(program, "uHasDust")
            uHasGrainLoc = GLES20.glGetUniformLocation(program, "uHasGrain")
            uGrainScaleLoc = GLES20.glGetUniformLocation(program, "uGrainScale")
            uGrainSeedLoc = GLES20.glGetUniformLocation(program, "uGrainSeed")

            videoTextureId = createExternalTexture()
            multTexId = uploadBitmapTexture(layers.multiplyBitmap)
            screenTexId = uploadBitmapTexture(layers.screenBitmap)
            dustTexId = uploadBitmapTexture(layers.dustBitmap)
        }

        fun drawFrame(stMatrix: FloatArray, grainSeed: Float, presentationTimeNs: Long) {
            GLES20.glViewport(0, 0, encWidth, encHeight)
            GLES20.glUseProgram(program)

            val stride = 6 * 4
            vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            vertexBuffer.position(2)
            GLES20.glEnableVertexAttribArray(aGlUvLoc)
            GLES20.glVertexAttribPointer(aGlUvLoc, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            vertexBuffer.position(4)
            GLES20.glEnableVertexAttribArray(aOvUvLoc)
            GLES20.glVertexAttribPointer(aOvUvLoc, 2, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            GLES20.glUniformMatrix4fv(uStMatrixLoc, 1, false, stMatrix, 0)
            GLES20.glUniform1f(uHasMultLoc, hasMult)
            GLES20.glUniform1f(uHasScreenLoc, hasScreen)
            GLES20.glUniform1f(uHasDustLoc, hasDust)
            GLES20.glUniform1f(uHasGrainLoc, hasGrain)
            GLES20.glUniform2f(uGrainScaleLoc, grainScaleX, grainScaleY)
            GLES20.glUniform1f(uGrainSeedLoc, grainSeed)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTextureId)
            GLES20.glUniform1i(uVideoTexLoc, 0)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, multTexId)
            GLES20.glUniform1i(uMultTexLoc, 1)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, screenTexId)
            GLES20.glUniform1i(uScreenTexLoc, 2)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, dustTexId)
            GLES20.glUniform1i(uDustTexLoc, 3)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            EGLExt.eglPresentationTimeANDROID(eglDisplay, eglSurface, presentationTimeNs)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
        }

        fun release() {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                val texIds = intArrayOf(videoTextureId, multTexId, screenTexId, dustTexId)
                GLES20.glDeleteTextures(texIds.size, texIds, 0)
                if (program != 0) GLES20.glDeleteProgram(program)
                EGL14.eglMakeCurrent(
                    eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
            eglDisplay = EGL14.EGL_NO_DISPLAY
            eglContext = EGL14.EGL_NO_CONTEXT
            eglSurface = EGL14.EGL_NO_SURFACE
        }

        private fun createExternalTexture(): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
            )
            return ids[0]
        }

        private fun uploadBitmapTexture(bitmap: Bitmap?): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            if (bitmap != null) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            } else {
                val px = ByteBuffer.allocateDirect(4).apply { putInt(0); position(0) }
                GLES20.glTexImage2D(
                    GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, px
                )
            }
            return ids[0]
        }

        private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
            val vShader = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
            val fShader = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vShader)
            GLES20.glAttachShader(prog, fShader)
            GLES20.glLinkProgram(prog)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
            GLES20.glDeleteShader(vShader)
            GLES20.glDeleteShader(fShader)
            check(linkStatus[0] == GLES20.GL_TRUE) {
                "GL program link failed: ${GLES20.glGetProgramInfoLog(prog)}"
            }
            return prog
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val compiled = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
            check(compiled[0] == GLES20.GL_TRUE) {
                "GL shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}"
            }
            return shader
        }
    }

    private const val VERTEX_SHADER = """
        attribute vec2 aPosition;
        attribute vec2 aGlUv;
        attribute vec2 aOvUv;
        uniform mat4 uStMatrix;
        varying vec2 vVideoUv;
        varying vec2 vOverlayUv;
        void main() {
            gl_Position = vec4(aPosition, 0.0, 1.0);
            vVideoUv = (uStMatrix * vec4(aGlUv, 0.0, 1.0)).xy;
            vOverlayUv = aOvUv;
        }
    """

    private const val FRAGMENT_SHADER = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vVideoUv;
        varying vec2 vOverlayUv;
        uniform samplerExternalOES uVideoTex;
        uniform sampler2D uMultTex;
        uniform sampler2D uScreenTex;
        uniform sampler2D uDustTex;
        uniform float uHasMult;
        uniform float uHasScreen;
        uniform float uHasDust;
        uniform float uHasGrain;
        uniform vec2 uGrainScale;
        uniform float uGrainSeed;

        float overlayChannel(float b, float g) {
            return b < 0.5 ? (2.0 * b * g) : (1.0 - 2.0 * (1.0 - b) * (1.0 - g));
        }

        float hash12(vec2 p) {
            vec3 p3 = fract(vec3(p.xyx) * 0.1031);
            p3 += dot(p3, p3.yzx + 33.33);
            return fract((p3.x + p3.y) * p3.z);
        }

        void main() {
            vec3 color = texture2D(uVideoTex, vVideoUv).rgb;

            if (uHasMult > 0.5) {
                vec3 mult = texture2D(uMultTex, vOverlayUv).rgb;
                color = color * mult;
            }

            if (uHasScreen > 0.5) {
                vec3 scr = texture2D(uScreenTex, vOverlayUv).rgb;
                color = 1.0 - (1.0 - color) * (1.0 - scr);
            }

            if (uHasGrain > 0.5) {
                vec2 cell = floor(vOverlayUv * uGrainScale);
                float n = hash12(cell + vec2(uGrainSeed * 0.13, uGrainSeed * 0.29));
                float g = (96.0 + n * 63.0) / 255.0;
                vec3 ov = vec3(
                    overlayChannel(color.r, g),
                    overlayChannel(color.g, g),
                    overlayChannel(color.b, g)
                );
                color = mix(color, ov, 55.0 / 255.0);
            }

            if (uHasDust > 0.5) {
                vec4 dust = texture2D(uDustTex, vOverlayUv);
                color = dust.rgb + color * (1.0 - dust.a);
            }

            gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
        }
    """
}
