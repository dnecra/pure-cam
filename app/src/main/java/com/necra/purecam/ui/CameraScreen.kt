@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.necra.purecam.ui

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.necra.purecam.R
import com.necra.purecam.core.CaptureMode
import com.necra.purecam.core.WhiteBalanceMode
import com.necra.purecam.presentation.CameraSignal
import com.necra.purecam.presentation.CameraViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val STATUS_PILL_DURATION_MS = 2_200L

@Composable
internal fun CameraScreen(
    viewModel: CameraViewModel,
    onOpenMedia: (Uri) -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val bindConfig by viewModel.bindConfig.collectAsStateWithLifecycle()
    val viewfinderState by viewModel.viewfinderUi.collectAsStateWithLifecycle()
    val controlsState by viewModel.controlsUi.collectAsStateWithLifecycle()

    LaunchedEffect(lifecycleOwner, bindConfig) {
        viewModel.bindCamera(lifecycleOwner, bindConfig)
    }

    var settingsOpen by remember(viewfinderState.sessionGeneration) { mutableStateOf(false) }
    var transientStatus by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.signals.collect { signal ->
            if (signal is CameraSignal.StatusPill) {
                transientStatus = signal.text
            }
        }
    }
    LaunchedEffect(transientStatus) {
        if (transientStatus != null) {
            delay(STATUS_PILL_DURATION_MS)
            transientStatus = null
        }
    }

    val animatedAspect by animateFloatAsState(
        targetValue = viewfinderState.aspectRatio,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "viewfinderAspect"
    )
    val surfaceBg = MaterialTheme.colorScheme.surfaceDim
    val viewfinderRadius = TopControlDiameter / 2f + TopControlInset

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(surfaceBg)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // ---- Viewfinder & overlaid shutter dock ----
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                PureCameraViewfinder(
                    viewModel = viewModel,
                    viewfinderState = viewfinderState,
                    cornerRadius = viewfinderRadius,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .fitAspectRatio(animatedAspect)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(104.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Black.copy(alpha = 0.48f), Color.Transparent)
                                )
                            )
                    )

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(210.dp)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.56f))
                                )
                            )
                    )

                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = TopControlInset, vertical = TopControlInset),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TopControlCircle(
                                icon = R.drawable.ic_grid,
                                description = stringResource(R.string.grid),
                                rotationFlow = viewModel.deviceRotation,
                                active = controlsState.gridVisible,
                                onClick = viewModel::toggleGrid
                            )
                            TopControlCircle(
                                icon = if (controlsState.flashOn) R.drawable.ic_flash_on else R.drawable.ic_flash_off,
                                description = stringResource(R.string.flash),
                                rotationFlow = viewModel.deviceRotation,
                                active = controlsState.flashOn,
                                enabled = controlsState.flashAvailable,
                                onClick = viewModel::toggleFlash
                            )
                            TimerControlCircle(
                                timer = controlsState.timer,
                                rotationFlow = viewModel.deviceRotation,
                                onClick = viewModel::cycleTimer
                            )
                            if (controlsState.captureMode == CaptureMode.PHOTO) {
                                TopControlCircle(
                                    icon = R.drawable.ic_live_photo,
                                    description = stringResource(R.string.live_photo),
                                    rotationFlow = viewModel.deviceRotation,
                                    active = controlsState.livePhotoMode == com.necra.purecam.core.LivePhotoMode.AUTO &&
                                        !controlsState.flashOn,
                                    enabled = !controlsState.busy,
                                    onClick = viewModel::toggleLivePhoto
                                )
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        SpecStatusPill(
                            text = transientStatus ?: controlsState.steadySpecLabel,
                            highlighted = transientStatus != null,
                            onClick = { settingsOpen = true }
                        )
                    }

                    RecordingPillSlot(
                        viewModel = viewModel,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 60.dp)
                    )
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    AnimatedVisibility(
                        visible = controlsState.lensStops.size > 1,
                        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
                    ) {
                        LensSwitcherPill(
                            stops = controlsState.lensStops,
                            zoomFlow = viewModel.zoomRatio,
                            enabled = !controlsState.busy,
                            onSelect = viewModel::selectLensStop
                        )
                    }

                    ShutterRowSlot(
                        viewModel = viewModel,
                        canFlip = controlsState.canFlip,
                        onOpenMedia = onOpenMedia
                    )
                }
            }

            val wbActiveIconRes = (controlsState.wbMode as? WhiteBalanceMode.Preset)?.preset?.iconRes()
            BottomActionBar(
                mode = controlsState.captureMode,
                modeEnabled = controlsState.supportsVideo && !controlsState.busy,
                wbCycleEnabled = controlsState.wbCycleEnabled,
                wbActiveIconRes = wbActiveIconRes,
                rotationFlow = viewModel.deviceRotation,
                onSelectMode = viewModel::setCaptureMode,
                onSettings = { settingsOpen = true },
                onWhiteBalance = viewModel::cycleWhiteBalance,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
            )
        }

        // In-window GPU-animated settings sheet (zero Dialog window overhead).
        PureSettingsSheet(
            visible = settingsOpen,
            viewModel = viewModel,
            onDismiss = { settingsOpen = false }
        )
    }
}

@Composable
private fun RecordingPillSlot(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier
) {
    val captureState by viewModel.captureUi.collectAsStateWithLifecycle()
    RecordingIndicatorPill(
        visible = captureState.recording,
        durationMs = captureState.recordingDurationMs,
        modifier = modifier
    )
}

@Composable
private fun ShutterRowSlot(
    viewModel: CameraViewModel,
    canFlip: Boolean,
    onOpenMedia: (Uri) -> Unit
) {
    val captureState by viewModel.captureUi.collectAsStateWithLifecycle()

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GalleryThumbButton(
            uri = captureState.lastMediaUri,
            isVideo = captureState.lastMediaIsVideo,
            instantPreview = captureState.instantPreview,
            instantPreviewBaseUri = captureState.instantPreviewBaseUri,
            rotationFlow = viewModel.deviceRotation,
            onClick = onOpenMedia
        )

        ShutterButton(
            capturing = captureState.capturing,
            recording = captureState.recording,
            videoMode = captureState.captureMode == CaptureMode.VIDEO,
            onClick = { viewModel.onShutter() }
        )

        FlipCameraButton(
            enabled = canFlip && !captureState.recording && !captureState.capturing,
            rotationFlow = viewModel.deviceRotation,
            onClick = viewModel::flipCamera
        )
    }
}

private fun Modifier.fitAspectRatio(aspect: Float): Modifier = layout { measurable, constraints ->
    val ratio = aspect.coerceIn(0.25f, 4f)
    val maxW = constraints.maxWidth
    val maxH = constraints.maxHeight
    val byHeight = (maxH * ratio).roundToInt()
    val width = if (byHeight in 1..maxW) byHeight else maxW
    val height = (width / ratio).roundToInt().coerceIn(1, maxH)
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}
