package com.necra.purecam.camera

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import com.necra.purecam.core.MotionMath
import java.io.File

/**
 * Samples coarse 32×18 block-averaged grayscale frames from a recorded motion clip (skipping
 * the first 25% where shutter-tap hand wobble happens) to decide whether the scene had genuine
 * subject movement.
 */
object MotionDetector {

    private const val TAG = "PureCam/Motion"
    private const val SAMPLE_WIDTH = 32
    private const val SAMPLE_HEIGHT = 18

    fun hasSignificantMotion(mp4File: File): Boolean {
        if (!mp4File.exists() || mp4File.length() < 4_096L) return false
        val retriever = MediaMetadataRetriever()
        val frames = ArrayList<IntArray>(4)
        return try {
            retriever.setDataSource(mp4File.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            if (durationMs < 400L) return false

            // Skip the initial 25% to ignore physical shutter-tap wobble.
            val sampleFractions = floatArrayOf(0.25f, 0.48f, 0.72f, 0.94f)
            val pixels = IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT)
            for (fraction in sampleFractions) {
                val timeUs = (durationMs * fraction * 1000f).toLong()
                val bmp = retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    SAMPLE_WIDTH,
                    SAMPLE_HEIGHT
                ) ?: continue
                try {
                    val scaled = if (bmp.width == SAMPLE_WIDTH && bmp.height == SAMPLE_HEIGHT) {
                        bmp
                    } else {
                        Bitmap.createScaledBitmap(bmp, SAMPLE_WIDTH, SAMPLE_HEIGHT, true)
                    }
                    try {
                        scaled.getPixels(pixels, 0, SAMPLE_WIDTH, 0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
                        val luma = IntArray(pixels.size) { i ->
                            val c = pixels[i]
                            val r = (c shr 16) and 0xFF
                            val g = (c shr 8) and 0xFF
                            val b = c and 0xFF
                            (77 * r + 150 * g + 29 * b) shr 8
                        }
                        frames.add(luma)
                    } finally {
                        if (scaled !== bmp) scaled.recycle()
                    }
                } finally {
                    bmp.recycle()
                }
            }

            val score = MotionMath.analyze(frames)
            Log.i(
                TAG,
                "motion check frames=${frames.size} changed=${"%.1f".format(score.maxChangedFraction * 100f)}% " +
                    "meanDiff=${"%.2f".format(score.maxMeanAbsDiff)} intervals=${score.activeIntervals} " +
                    "live=${score.hasSignificantMotion}"
            )
            score.hasSignificantMotion
        } catch (t: Throwable) {
            Log.w(TAG, "motion detection failed; keeping standard photo", t)
            false
        } finally {
            runCatching { retriever.release() }
        }
    }
}
