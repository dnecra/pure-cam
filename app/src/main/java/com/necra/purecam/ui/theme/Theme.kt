@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.necra.purecam.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Native Material 3 Expressive camera theme.
 *
 * Uses wallpaper-derived [dynamicDarkColorScheme] (Android 14+) and [MotionScheme.expressive]
 * so every spring, bottom sheet, toggle, and pill moves with the exact physics of Android 16
 * and Pixel system apps.
 */
@Composable
fun PureCamTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colorScheme = remember(context) { dynamicDarkColorScheme(context) }
    MaterialExpressiveTheme(
        colorScheme = colorScheme,
        motionScheme = MotionScheme.expressive(),
        content = content
    )
}
