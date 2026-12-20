package com.necra.purecam

import android.content.ContentValues
import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.necra.purecam.core.VideoConfig
import com.necra.purecam.core.VideoMath
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records the camera's recorder surface straight into MediaStore. MediaRecorder writes the MP4
 * itself from the frames Camera2 delivers, and the pending MediaStore row is published only after
 * the file has been finalized.
 *
 * Front-camera clips arrive already mirrored on this device, so "As previewed" has to flip them
 * back. MediaRecorder has no mirror option, but flipping after the fact means decoding and
 * re-encoding the whole clip. Instead [LiveVideoMirror] flips each frame on its way into the
 * encoder, so stopping the recorder still finalises the MP4 immediately.
 */
class VideoRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var liveMirror: LiveVideoMirror? = null
    private var descriptor: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var config: VideoConfig? = null
    private var dateTakenMs = 0L
    private var startedAtMs = 0L
    private var started = false

    val isStarted: Boolean get() = started

    fun elapsedMs(): Long =
        if (started) (SystemClock.elapsedRealtime() - startedAtMs).coerceAtLeast(0L) else 0L

    /**
     * Creates the pending MediaStore entry and prepares the encoder. Throws when the device
     * cannot record with the requested audio configuration; the caller may retry silently.
     */
    fun open(
        config: VideoConfig,
        orientationHint: Int,
        withAudio: Boolean,
        mirror: Boolean = false
    ): Surface {
        check(recorder == null) { "Recorder already open" }
        val resolver = context.contentResolver
        val captureTime = System.currentTimeMillis()
        dateTakenMs = captureTime
        this.config = config
        val name = "VID_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(captureTime))}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Camera")
            put(MediaStore.Video.Media.DATE_TAKEN, captureTime)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val row = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore insert returned null")
        uri = row

        try {
            val r = MediaRecorder(context)
            if (withAudio) r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            val pfd = resolver.openFileDescriptor(row, "rw")
                ?: throw IOException("Could not open MediaStore output")
            descriptor = pfd
            @Suppress("DEPRECATION")
            r.setOutputFile(pfd.fileDescriptor)
            r.setVideoEncodingBitRate(config.bitRate)
            r.setVideoFrameRate(config.fps)
            r.setVideoSize(config.size.width, config.size.height)
            r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (withAudio) {
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                r.setAudioEncodingBitRate(128_000)
                r.setAudioSamplingRate(48_000)
                r.setAudioChannels(1)
            }
            r.setOrientationHint(orientationHint)
            r.prepare()
            recorder = r

            // MediaRecorder has no mirror option and post-processing would stall the save, so the
            // flip is applied live while the encoder is fed. The GL pass also rebases the camera
            // timestamps to a zero-based, strictly increasing timeline; absolute timestamps make
            // MediaRecorder write a movie with a huge duration and a broken edit list. If GL
            // cannot be set up the camera still records straight into the encoder, unmirrored.
            val cameraSurface = try {
                LiveVideoMirror(
                    recorderSurface = r.surface,
                    width = config.size.width,
                    height = config.size.height,
                    flipX = mirror && VideoMath.mirrorFlipsX(orientationHint),
                    flipY = mirror && VideoMath.mirrorFlipsY(orientationHint)
                ).also { liveMirror = it }.inputSurface
            } catch (t: Throwable) {
                Log.w("PureCam/Video", "live mirror unavailable; recording directly", t)
                r.surface
            }
            Log.i(
                "PureCam/Video",
                "prepared $name ${config.size} ${config.fps}fps " +
                    "${config.bitRate / 1_000_000.0}Mbps audio=$withAudio orientation=$orientationHint " +
                    "mirror=$mirror"
            )
            return cameraSurface
        } catch (t: Throwable) {
            Log.e("PureCam/Video", "prepare failed", t)
            release(deleteRow = true)
            if (t is IOException) throw t
            throw IOException(t.message ?: "Could not prepare the video recorder", t)
        }
    }

    /** Starts consuming camera frames. Call once the recording session is repeating. */
    fun start() {
        val r = recorder ?: throw IllegalStateException("Recorder is not prepared")
        r.start()
        liveMirror?.start()
        started = true
        startedAtMs = SystemClock.elapsedRealtime()
        Log.i("PureCam/Video", "recording started")
    }

    /** Stops and publishes the pending entry. Throws if the MP4 could not be finalized. */
    fun stop(): Uri {
        val r = recorder ?: throw IllegalStateException("Recorder is not open")
        val row = uri ?: throw IllegalStateException("No MediaStore entry")
        val wasStarted = started
        val durationMs = elapsedMs()
        val savedConfig = config
        val captureTime = dateTakenMs
        started = false
        val stopStart = SystemClock.elapsedRealtime()
        try {
            if (!wasStarted) throw IllegalStateException("Recording never started")
            // Stop feeding frames so the encoder flushes only complete ones, then finalise.
            liveMirror?.stop()
            r.stop()
            Log.i(
                "PureCam/Video",
                "encoder finalised in ${SystemClock.elapsedRealtime() - stopStart}ms"
            )
        } catch (t: Throwable) {
            Log.e("PureCam/Video", "stop failed", t)
            releaseInternal()
            uri = null
            runCatching { context.contentResolver.delete(row, null, null) }
            throw if (t is IOException) t else IOException(t.message ?: "Could not finish the video", t)
        }
        releaseInternal()
        uri = null
        try {
            context.contentResolver.update(
                row,
                ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) },
                null,
                null
            )
        } catch (t: Throwable) {
            Log.w("PureCam/Video", "could not publish $row", t)
        }
        val metadata = ContentValues().apply {
            put(MediaStore.Video.Media.DATE_TAKEN, captureTime)
            put(MediaStore.Video.Media.DURATION, durationMs)
            savedConfig?.let {
                put(MediaStore.Video.Media.WIDTH, it.size.width)
                put(MediaStore.Video.Media.HEIGHT, it.size.height)
            }
        }
        runCatching { context.contentResolver.update(row, metadata, null, null) }
            .onFailure { Log.w("PureCam/Video", "could not update video metadata for $row", it) }
        Log.i("PureCam/Video", "saved $row")
        return row
    }

    /** Drops the recording and its pending MediaStore entry. Safe to call at any time. */
    fun cancel() = release(deleteRow = true)

    /** Releases encoder and file descriptor. The pending row is left alone. */
    fun release(deleteRow: Boolean = false) {
        val row = uri
        uri = null
        started = false
        releaseInternal()
        if (deleteRow && row != null) {
            runCatching { context.contentResolver.delete(row, null, null) }
        }
    }

    private fun releaseInternal() {
        // The mirror renders into the recorder's surface, so tear it down first.
        liveMirror?.release()
        liveMirror = null
        recorder?.let { r ->
            runCatching { r.reset() }
            runCatching { r.release() }
        }
        recorder = null
        config = null
        dateTakenMs = 0L
        runCatching { descriptor?.close() }
        descriptor = null
    }
}
