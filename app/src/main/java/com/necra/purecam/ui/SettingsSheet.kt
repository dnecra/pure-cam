@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.necra.purecam.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.necra.purecam.R
import com.necra.purecam.core.CaptureAspectMode
import com.necra.purecam.core.OverlayStyle
import com.necra.purecam.core.WbPreset
import com.necra.purecam.presentation.CameraViewModel
import kotlinx.coroutines.launch

/**
 * Zero-jank, in-window Material 3 Expressive bottom sheet.
 *
 * Unlike `ModalBottomSheet`, this renders inside the active Compose window (no new Android
 * Dialog window or second SurfaceFlinger buffer allocation over the live SurfaceView) and
 * drives open, interactive 1:1 thumb-drag, and dismiss exclusively via `graphicsLayer`
 * (zero recompositions or layout passes per frame).
 */
@Composable
internal fun PureSettingsSheet(
    visible: Boolean,
    viewModel: CameraViewModel,
    onDismiss: () -> Unit
) {
    // Keep mounted briefly while animating out, then remove cleanly when closed.
    var mounted by remember { mutableStateOf(visible) }
    val progress = remember { Animatable(0f) } // 0 = hidden offscreen, 1 = fully open
    var sheetHeightPx by remember { mutableFloatStateOf(1200f) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            // Let the first frame compose and measure offscreen before starting the spring,
            // preventing any frame-1 composition cost from eating into the open animation.
            androidx.compose.runtime.withFrameNanos { }
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spring(
                    dampingRatio = 0.86f,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
        } else if (mounted) {
            progress.animateTo(
                targetValue = 0f,
                animationSpec = tween(durationMillis = 190)
            )
            mounted = false
        }
    }

    if (!mounted) return

    BackHandler(enabled = visible) {
        onDismiss()
    }

    val state by viewModel.settingsUi.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()
    val view = LocalView.current
    val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.82f).dp

    fun settleDrag(velocityY: Float) {
        scope.launch {
            val shouldClose = progress.value < 0.72f || velocityY > 950f
            if (shouldClose) {
                progress.animateTo(0f, tween(durationMillis = 170))
                mounted = false
                onDismiss()
            } else {
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.85f,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
        }
    }

    val nestedScroll = remember(scrollState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (dy > 0f && scrollState.value == 0) {
                    val deltaProgress = dy / sheetHeightPx.coerceAtLeast(1f)
                    scope.launch {
                        progress.snapTo((progress.value - deltaProgress).coerceIn(0f, 1f))
                    }
                    return Offset(0f, dy)
                }
                if (dy < 0f && progress.value < 1f) {
                    val deltaProgress = dy / sheetHeightPx.coerceAtLeast(1f)
                    scope.launch {
                        progress.snapTo((progress.value - deltaProgress).coerceIn(0f, 1f))
                    }
                    return Offset(0f, dy)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (progress.value < 1f) {
                    settleDrag(available.y)
                    return available
                }
                return Velocity.Zero
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // GPU-only alpha scrim; tapping outside dismisses.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = (progress.value * 0.56f).coerceIn(0f, 0.56f) }
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        // GPU-only translationY sheet surface.
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .onSizeChanged { size ->
                    if (size.height > 0) sheetHeightPx = size.height.toFloat()
                }
                .graphicsLayer {
                    translationY = (1f - progress.value) * sheetHeightPx
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // swallow clicks through sheet body
                )
                .nestedScroll(nestedScroll)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                // Dedicated draggable header + Material 3 drag handle.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { dy ->
                                val deltaProgress = dy / sheetHeightPx.coerceAtLeast(1f)
                                scope.launch {
                                    progress.snapTo((progress.value - deltaProgress).coerceIn(0f, 1f))
                                }
                            },
                            onDragStopped = { velocity -> settleDrag(velocity) }
                        )
                        .padding(top = 12.dp, bottom = 10.dp, start = 20.dp, end = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f))
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.settings),
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                .nativeHapticClickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_close),
                                contentDescription = stringResource(R.string.close),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Scrollable grouped tonal cards (single-pass layout, zero FlowRow, zero font loading).
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState)
                        .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // ---- Capture card ----
                    SettingsCard(title = stringResource(R.string.settings_capture_section)) {
                        SegmentedSettingRow(label = stringResource(R.string.settings_aspect_ratio)) {
                            CaptureAspectMode.entries.forEach { mode ->
                                PillOption(
                                    label = when (mode) {
                                        CaptureAspectMode.PORTRAIT_9_16 -> stringResource(R.string.ratio_9_16)
                                        CaptureAspectMode.ORIGINAL -> stringResource(R.string.ratio_original)
                                    },
                                    selected = state.aspectMode == mode,
                                    enabled = !state.recordingBusy,
                                    onClick = { viewModel.setCaptureAspectMode(mode) }
                                )
                            }
                        }

                        CardDivider()

                        SegmentedSettingRow(label = stringResource(R.string.settings_live_photo)) {
                            com.necra.purecam.core.LivePhotoMode.entries.forEach { mode ->
                                PillOption(
                                    label = when (mode) {
                                        com.necra.purecam.core.LivePhotoMode.OFF -> stringResource(R.string.off)
                                        com.necra.purecam.core.LivePhotoMode.AUTO -> stringResource(R.string.auto)
                                    },
                                    selected = state.livePhotoMode == mode,
                                    enabled = !state.recordingBusy,
                                    onClick = { viewModel.setLivePhotoMode(mode) }
                                )
                            }
                        }

                        CardDivider()

                        SwitchSettingRow(
                            title = stringResource(R.string.settings_front_mirror),
                            subtitle = stringResource(R.string.settings_front_mirror_desc),
                            checked = state.frontMirrorSave,
                            onCheckedChange = {
                                NativeHaptics.tick(view)
                                viewModel.setFrontMirrorSave(it)
                            }
                        )
                    }

                    // ---- Video card ----
                    if (state.supportsVideo && state.availableVideoQualities.isNotEmpty()) {
                        SettingsCard(title = stringResource(R.string.video_section)) {
                            SegmentedSettingRow(label = stringResource(R.string.resolution)) {
                                state.availableVideoQualities.forEach { quality ->
                                    PillOption(
                                        label = quality.label,
                                        selected = state.videoQuality == quality,
                                        enabled = !state.recordingBusy,
                                        onClick = { viewModel.setVideoQuality(quality) }
                                    )
                                }
                            }

                            if (state.availableVideoFps.isNotEmpty()) {
                                CardDivider()
                                SegmentedSettingRow(label = stringResource(R.string.frame_rate)) {
                                    state.availableVideoFps.forEach { fps ->
                                        PillOption(
                                            label = "$fps",
                                            selected = state.videoFps == fps,
                                            enabled = !state.recordingBusy,
                                            onClick = { viewModel.setVideoFps(fps) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ---- White balance cycle card ----
                    if (state.supportedWbPresets.isNotEmpty()) {
                        SettingsCard(
                            title = stringResource(R.string.settings_wb_section),
                            subtitle = stringResource(R.string.settings_wb_desc)
                        ) {
                            val items = remember(state.supportedWbPresets) {
                                listOf<WbPreset?>(null) + state.supportedWbPresets
                            }
                            val rows = remember(items) { items.chunked(3) }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                rows.forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        rowItems.forEach { preset ->
                                            if (preset == null) {
                                                WbGridTile(
                                                    label = stringResource(R.string.auto),
                                                    iconRes = R.drawable.ic_white_balance,
                                                    selected = true,
                                                    enabled = false,
                                                    onClick = {},
                                                    modifier = Modifier.weight(1f)
                                                )
                                            } else {
                                                val selected = preset in state.enabledWbPresets
                                                WbGridTile(
                                                    label = preset.label,
                                                    iconRes = preset.iconRes(),
                                                    selected = selected,
                                                    enabled = true,
                                                    onClick = {
                                                        viewModel.setWbPresetEnabled(preset, !selected)
                                                    },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }
                                        repeat(3 - rowItems.size) {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ---- Film overlays card ----
                    SettingsCard(
                        title = stringResource(R.string.settings_overlay_section),
                        subtitle = stringResource(R.string.settings_overlay_desc)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OverlayStyle.entries.forEach { style ->
                                val selected = style in state.enabledOverlays
                                WbGridTile(
                                    label = style.label,
                                    iconRes = style.iconRes(),
                                    selected = selected,
                                    enabled = true,
                                    onClick = { viewModel.setOverlayEnabled(style, !selected) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    Text(
                        text = "Pure Cam 3.4 · made by Necra",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            content()
        }
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        thickness = 0.8.dp
    )
}

@Composable
private fun SegmentedSettingRow(
    label: String,
    options: @Composable () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            options()
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .nativeHapticClickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun PillOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val textColor = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    Box(
        modifier = Modifier
            .widthIn(min = 48.dp)
            .height(36.dp)
            .clip(CircleShape)
            .background(bg)
            .nativeHapticClickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1
        )
    }
}

@Composable
private fun WbGridTile(
    label: String,
    iconRes: Int,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val tint = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .border(1.2.dp, borderColor, RoundedCornerShape(16.dp))
            .nativeHapticClickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            color = tint,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
