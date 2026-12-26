package com.necra.purecam

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import com.necra.purecam.core.JpegExif
import com.necra.purecam.core.MotionPhotoMuxer
import com.necra.purecam.core.OverlayStyle
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Writes camera-produced JPEGs (and Google-compatible `.MP.jpg` Motion Photos) to MediaStore.
 * With no overlays selected, the JPEG pixels stay completely untouched; front-camera mirroring
 * flips only the EXIF Orientation tag losslessly.
 */
class PhotoSaver(
    private val context: Context,
    private val onSaved: (Uri, Int) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "purecam-save") }
    private val closed = AtomicBoolean(false)

    fun save(
        jpeg: ByteArray,
        width: Int,
        height: Int,
        timestamp: Long = System.currentTimeMillis(),
        overlays: Set<OverlayStyle> = emptySet(),
        overlaySeed: Long = System.nanoTime(),
        mirrorHorizontal: Boolean = false,
        motionMp4: ByteArray? = null,
        onPrepared: ((Uri, ByteArray, Long) -> Unit)? = null
    ) {
        if (closed.get()) return
        executor.execute {
            var uri: Uri? = null
            try {
                val oriented = if (overlays.isNotEmpty()) {
                    val rawOrientation = JpegExif.readOrientation(jpeg)
                    val targetOrientation = if (mirrorHorizontal) {
                        JpegExif.mirroredOrientation(rawOrientation)
                    } else {
                        rawOrientation
                    }
                    FilmOverlays.apply(
                        jpeg = jpeg,
                        styles = overlays,
                        seed = overlaySeed,
                        targetOrientation = targetOrientation
                    )
                } else if (mirrorHorizontal) {
                    mirrorJpeg(jpeg) ?: jpeg
                } else {
                    jpeg
                }

                val isMotionPhoto = motionMp4 != null && motionMp4.isNotEmpty()
                val payload = if (isMotionPhoto) {
                    MotionPhotoMuxer.mux(oriented, motionMp4)
                } else {
                    oriented
                }

                val now = System.currentTimeMillis()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestamp))
                // Official Android Motion Photo 1.0 filename convention (`*MP.jpg`) so Google
                // Photos and system galleries immediately recognize and play Live Photos.
                val fileName = if (isMotionPhoto) "IMG_${stamp}.MP.jpg" else "IMG_$stamp.jpg"
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Camera")
                    put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
                    put(MediaStore.Images.Media.DATE_ADDED, now / 1000L)
                    put(MediaStore.Images.Media.DATE_MODIFIED, now / 1000L)
                    put(MediaStore.Images.Media.WIDTH, width)
                    put(MediaStore.Images.Media.HEIGHT, height)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                val resolver = context.contentResolver
                uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("MediaStore insert returned null")
                resolver.openOutputStream(uri)?.use { output ->
                    output.write(payload)
                    output.flush()
                } ?: throw IOException("Could not open MediaStore output")
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null
                )
                mainHandler.post { onSaved(uri, payload.size) }
                onPrepared?.invoke(uri, oriented, timestamp)
            } catch (t: Throwable) {
                Log.e("PureCam/Save", "save failed", t)
                if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
                mainHandler.post { onError(t.message ?: "Could not save photo") }
            }
        }
    }

    /**
     * Atomically replaces an already-saved standard JPEG with a fresh MediaStore Motion Photo 1.0
     * (`.MP.jpg`) entry so Google Photos always scans the complete XMP + MP4 payload on first
     * sight. The initial plain JPEG is only deleted AFTER the new `.MP.jpg` row is fully written
     * and verified published (`IS_PENDING = 0`), so a photo is never lost and "Live Photo saved"
     * is never shown unless the gallery entry genuinely exists.
     */
    fun upgradeToMotionPhoto(
        originalUri: Uri,
        orientedJpeg: ByteArray,
        width: Int,
        height: Int,
        motionMp4: ByteArray,
        timestamp: Long,
        onUpgraded: (Uri) -> Unit
    ) {
        if (closed.get() || motionMp4.isEmpty()) return
        executor.execute {
            val resolver = context.contentResolver
            var newUri: Uri? = null
            try {
                val muxed = MotionPhotoMuxer.mux(orientedJpeg, motionMp4)
                if (muxed.size <= orientedJpeg.size) {
                    throw IOException("MotionPhotoMuxer produced unmuxed payload")
                }

                val now = System.currentTimeMillis()
                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timestamp))
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "IMG_${stamp}.MP.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Camera")
                    put(MediaStore.Images.Media.DATE_TAKEN, timestamp)
                    put(MediaStore.Images.Media.DATE_ADDED, now / 1000L)
                    put(MediaStore.Images.Media.DATE_MODIFIED, now / 1000L)
                    put(MediaStore.Images.Media.WIDTH, width)
                    put(MediaStore.Images.Media.HEIGHT, height)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }

                newUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IOException("MediaStore insert for Motion Photo returned null")
                resolver.openOutputStream(newUri)?.use { output ->
                    output.write(muxed)
                    output.flush()
                } ?: throw IOException("Could not open MediaStore output for Motion Photo")

                val published = resolver.update(
                    newUri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null
                )
                if (published <= 0) {
                    throw IOException("MediaStore failed to publish Motion Photo (rows=$published)")
                }

                // New Motion Photo is live in MediaStore — now cleanly remove the temporary plain still.
                runCatching { resolver.delete(originalUri, null, null) }
                val finalUri = newUri
                mainHandler.post { onUpgraded(finalUri) }
            } catch (t: Throwable) {
                Log.w("PureCam/Save", "Motion Photo upgrade failed; keeping standard JPEG", t)
                if (newUri != null) runCatching { resolver.delete(newUri, null, null) }
            }
        }
    }

    fun shutdown() {
        if (closed.compareAndSet(false, true)) executor.shutdown()
    }

    private fun mirrorJpeg(jpeg: ByteArray): ByteArray? = try {
        val result = jpeg.copyOf()
        val orientation = JpegExif.readOrientation(result)
        if (JpegExif.writeOrientation(result, JpegExif.mirroredOrientation(orientation))) result else null
    } catch (t: Throwable) {
        Log.w("PureCam/Save", "mirrorJpeg failed; saving unflipped", t)
        null
    }
}
