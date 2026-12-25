package com.necra.purecam.data

import android.content.Context
import android.net.Uri
import com.necra.purecam.core.CaptureAspectMode
import com.necra.purecam.core.LivePhotoMode
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.TimerMode
import com.necra.purecam.core.VideoMath
import com.necra.purecam.core.VideoQualityOption
import com.necra.purecam.core.WbPreset
import com.necra.purecam.core.WhiteBalanceMode

class UiPreferences(context: Context) {

    private val prefs = context.getSharedPreferences("rawcam_ui", Context.MODE_PRIVATE)

    var gridVisible: Boolean
        get() = prefs.getBoolean(KEY_GRID, false)
        set(value) = prefs.edit().putBoolean(KEY_GRID, value).apply()

    var timer: TimerMode
        get() = runCatching {
            TimerMode.valueOf(prefs.getString(KEY_TIMER, null) ?: TimerMode.OFF.name)
        }.getOrDefault(TimerMode.OFF)
        set(value) = prefs.edit().putString(KEY_TIMER, value.name).apply()

    /** Default is OFF per user preference; toggles between OFF and AUTO. */
    var livePhotoMode: LivePhotoMode
        get() = runCatching {
            LivePhotoMode.valueOf(prefs.getString(KEY_LIVE_PHOTO, null) ?: LivePhotoMode.OFF.name)
        }.getOrDefault(LivePhotoMode.OFF)
        set(value) = prefs.edit().putString(KEY_LIVE_PHOTO, value.name).apply()

    var lastPhoto: Uri?
        get() = prefs.getString(KEY_LAST_PHOTO, null)?.let(Uri::parse)
        set(value) = prefs.edit().putString(KEY_LAST_PHOTO, value?.toString()).apply()

    var lastMediaIsVideo: Boolean
        get() = prefs.getBoolean(KEY_LAST_MEDIA_VIDEO, false)
        set(value) = prefs.edit().putBoolean(KEY_LAST_MEDIA_VIDEO, value).apply()

    var videoQuality: VideoQualityOption
        get() = runCatching {
            VideoQualityOption.valueOf(
                prefs.getString(KEY_VIDEO_QUALITY, null) ?: VideoQualityOption.FHD_1080P.name
            )
        }.getOrDefault(VideoQualityOption.FHD_1080P)
        set(value) = prefs.edit().putString(KEY_VIDEO_QUALITY, value.name).apply()

    var videoFps: Int
        get() = prefs.getInt(KEY_VIDEO_FPS, VideoMath.DEFAULT_FPS)
        set(value) = prefs.edit().putInt(KEY_VIDEO_FPS, value).apply()

    var aspectMode: CaptureAspectMode
        get() = runCatching {
            CaptureAspectMode.valueOf(
                prefs.getString(KEY_ASPECT_MODE, CaptureAspectMode.PORTRAIT_9_16.name)
                    ?: CaptureAspectMode.PORTRAIT_9_16.name
            )
        }.getOrDefault(CaptureAspectMode.PORTRAIT_9_16)
        set(value) = prefs.edit().putString(KEY_ASPECT_MODE, value.name).apply()

    var whiteBalance: WhiteBalanceMode
        get() = when (prefs.getString(KEY_WB_MODE, null)) {
            WB_PRESET -> runCatching {
                WhiteBalanceMode.Preset(
                    WbPreset.valueOf(prefs.getString(KEY_WB_PRESET, WbPreset.CLOUDY_DAYLIGHT.name)!!)
                )
            }.getOrDefault(WhiteBalanceMode.Auto)
            else -> WhiteBalanceMode.Auto
        }
        set(value) {
            val edit = prefs.edit()
            when (value) {
                WhiteBalanceMode.Auto -> edit.putString(KEY_WB_MODE, WB_AUTO)
                is WhiteBalanceMode.Preset -> edit
                    .putString(KEY_WB_MODE, WB_PRESET)
                    .putString(KEY_WB_PRESET, value.preset.name)
            }
            edit.apply()
        }

    var enabledWbPresets: Set<WbPreset>
        get() {
            val stored = prefs.getStringSet(KEY_ENABLED_WB_PRESETS, null)
                ?: return DEFAULT_ENABLED_WB_PRESETS
            return stored.mapNotNull { name ->
                runCatching { WbPreset.valueOf(name) }.getOrNull()
            }.toSet()
        }
        set(value) = prefs.edit()
            .putStringSet(KEY_ENABLED_WB_PRESETS, value.map { it.name }.toSet())
            .apply()

    var enabledOverlays: Set<OverlayStyle>
        get() {
            val stored = prefs.getStringSet(KEY_ENABLED_OVERLAYS, null) ?: return emptySet()
            return stored.mapNotNull { name ->
                runCatching { OverlayStyle.valueOf(name) }.getOrNull()
            }.toSet()
        }
        set(value) = prefs.edit()
            .putStringSet(KEY_ENABLED_OVERLAYS, value.map { it.name }.toSet())
            .apply()

    var frontCameraFlipSave: Boolean
        get() = prefs.getBoolean(KEY_FRONT_FLIP_SAVE, true)
        set(value) = prefs.edit().putBoolean(KEY_FRONT_FLIP_SAVE, value).apply()

    private companion object {
        const val KEY_GRID = "grid"
        const val KEY_TIMER = "timer"
        const val KEY_LIVE_PHOTO = "live_photo_mode"
        const val KEY_LAST_PHOTO = "last_photo_uri"
        const val KEY_LAST_MEDIA_VIDEO = "last_media_video"
        const val KEY_VIDEO_QUALITY = "video_quality"
        const val KEY_VIDEO_FPS = "video_fps"
        const val KEY_ASPECT_MODE = "capture_aspect_mode"
        const val KEY_WB_MODE = "white_balance_mode"
        const val KEY_WB_PRESET = "white_balance_preset"
        const val KEY_ENABLED_WB_PRESETS = "enabled_wb_presets"
        const val KEY_ENABLED_OVERLAYS = "enabled_overlays"
        const val KEY_FRONT_FLIP_SAVE = "front_camera_flip_save"
        const val WB_AUTO = "auto"
        const val WB_PRESET = "preset"
        val DEFAULT_ENABLED_WB_PRESETS = setOf(
            WbPreset.INCANDESCENT,
            WbPreset.CLOUDY_DAYLIGHT,
            WbPreset.TWILIGHT
        )
    }
}
