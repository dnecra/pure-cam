package com.necra.purecam.ui

import androidx.annotation.DrawableRes
import com.necra.purecam.R
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.WbPreset

@DrawableRes
internal fun WbPreset.iconRes(): Int = when (this) {
    WbPreset.INCANDESCENT -> R.drawable.ic_wb_tungsten
    WbPreset.FLUORESCENT -> R.drawable.ic_wb_fluorescent
    WbPreset.DAYLIGHT -> R.drawable.ic_wb_daylight
    WbPreset.CLOUDY_DAYLIGHT -> R.drawable.ic_wb_cloudy
    WbPreset.TWILIGHT -> R.drawable.ic_wb_sunset
    WbPreset.MOONLIGHT -> R.drawable.ic_wb_shade
}

@DrawableRes
internal fun OverlayStyle.iconRes(): Int = when (this) {
    OverlayStyle.DUST -> R.drawable.ic_overlay_dust
    OverlayStyle.BURN_IN -> R.drawable.ic_overlay_burn
    OverlayStyle.LIGHT_LEAK -> R.drawable.ic_overlay_leak
}
