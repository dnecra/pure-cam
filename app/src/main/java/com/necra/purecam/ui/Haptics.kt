package com.necra.purecam.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView

/** Native Android 14+ haptic feedback helpers matching stock Pixel system haptics. */
internal object NativeHaptics {
    fun tick(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun click(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun confirm(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
    }

    fun reject(view: View) {
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
    }
}

/**
 * Clickable modifier with Material 3 ripple indication and crisp native Android haptic feedback.
 */
@Composable
internal fun Modifier.nativeHapticClickable(
    enabled: Boolean = true,
    boundedRipple: Boolean = true,
    onClick: () -> Unit
): Modifier {
    val view = LocalView.current
    val interactionSource = remember { MutableInteractionSource() }
    return clickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = boundedRipple),
        enabled = enabled
    ) {
        NativeHaptics.click(view)
        onClick()
    }
}

@Composable
internal fun hapticAction(action: () -> Unit): () -> Unit {
    val view = LocalView.current
    return remember(action, view) {
        {
            NativeHaptics.click(view)
            action()
        }
    }
}
