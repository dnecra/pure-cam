package com.necra.purecam.core

import androidx.compose.runtime.Immutable

enum class Facing { BACK, FRONT }

enum class CaptureMode { PHOTO, VIDEO }

/** Saved framing shared by photo and video capture. */
enum class CaptureAspectMode(val portraitAspect: Float) {
    PORTRAIT_9_16(9f / 16f),
    ORIGINAL(3f / 4f)
}

enum class TimerMode(val seconds: Int) {
    OFF(0),
    THREE(3),
    TEN(10);

    fun next(): TimerMode = when (this) {
        OFF -> THREE
        THREE -> TEN
        TEN -> OFF
    }
}

/**
 * Google Camera-style Live Photos (Android Motion Photo 1.0 `.MP.jpg`).
 * Default is [OFF]; [AUTO] captures an embedded ~1.5 s motion clip when flash is off.
 */
enum class LivePhotoMode {
    OFF,
    AUTO;

    fun toggle(): LivePhotoMode = if (this == OFF) AUTO else OFF
}

/**
 * Distinct white-balance looks ordered cool -> warm.
 *
 * Each preset carries deliberate relative RGB gain multipliers applied via Camera2 manual
 * color-correction gains (anchored to the camera's own live neutral AWB baseline) so every
 * preset produces an unmistakable, consistent look across preview, stills, and video.
 */
enum class WbPreset(
    val label: String,
    val cct: Int,
    val redScale: Float,
    val greenScale: Float,
    val blueScale: Float
) {
    INCANDESCENT("Cool", 2900, redScale = 0.68f, greenScale = 0.98f, blueScale = 1.54f),
    FLUORESCENT("Mint", 4000, redScale = 0.82f, greenScale = 1.14f, blueScale = 1.24f),
    DAYLIGHT("Crisp", 5200, redScale = 1.00f, greenScale = 1.00f, blueScale = 1.08f),
    CLOUDY_DAYLIGHT("Warm", 6500, redScale = 1.26f, greenScale = 1.02f, blueScale = 0.74f),
    TWILIGHT("Golden", 8000, redScale = 1.50f, greenScale = 0.98f, blueScale = 0.54f),
    MOONLIGHT("Amber", 9500, redScale = 1.74f, greenScale = 0.90f, blueScale = 0.40f);

    companion object {
        val CYCLE_ORDER: List<WbPreset> = listOf(
            INCANDESCENT,
            FLUORESCENT,
            DAYLIGHT,
            CLOUDY_DAYLIGHT,
            TWILIGHT,
            MOONLIGHT
        )
    }
}

@Immutable
sealed interface WhiteBalanceMode {
    data object Auto : WhiteBalanceMode
    data class Preset(val preset: WbPreset) : WhiteBalanceMode
}

/** Procedural film effects drawn onto saved stills without altering the camera pipeline. */
enum class OverlayStyle(val label: String) {
    DUST("Dust"),
    BURN_IN("Burn-in"),
    LIGHT_LEAK("Light leak")
}

/** Recording resolution tiers matched against CameraX VideoCapabilities. */
enum class VideoQualityOption(val label: String, val width: Int, val height: Int) {
    UHD_4K("4K", 3840, 2160),
    FHD_1080P("1080p", 1920, 1080),
    HD_720P("720p", 1280, 720)
}

/** One selectable zoom / optical lens stop shown in the lens switcher pill. */
@Immutable
data class LensStop(
    val id: String,
    val label: String,
    val zoomRatio: Float
)
