@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.necra.purecam.ui

import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.MeteringPoint
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.SurfaceRequest
import androidx.camera.viewfinder.compose.MutableCoordinateTransformer
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.necra.purecam.core.LensMath
import com.necra.purecam.presentation.CameraSignal
import com.necra.purecam.presentation.CameraViewModel
import com.necra.purecam.presentation.ViewfinderUiState
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val FOCUS_RETICLE_TIMEOUT_MS = 3_200L
private const val ZOOM_BADGE_TIMEOUT_MS = 1_100L
private const val EV_STEP = 0.5f
private const val EV_LIMIT = 2f

/**
 * Compose-native CameraX viewfinder using [CameraXViewfinder] in [ImplementationMode.EMBEDDED]
 * (TextureView-backed) so front/back switches, aspect changes, and rounded-corner clipping stay
 * tear-free and blink-free by holding the last rendered frame until the new camera starts.
 */
@Composable
internal fun PureCameraViewfinder(
    viewModel: CameraViewModel,
    viewfinderState: ViewfinderUiState,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    overlayContent: @Composable () -> Unit
) {
    val surfaceRequest by viewModel.surfaceRequest.collectAsStateWithLifecycle()
    val coordinateTransformer = remember { MutableCoordinateTransformer() }
    val view = LocalView.current

    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var focusPoint by remember(viewfinderState.sessionGeneration) { mutableStateOf<Offset?>(null) }
    var focusPulse by remember(viewfinderState.sessionGeneration) { mutableIntStateOf(0) }
    var zoomGesturePulse by remember { mutableIntStateOf(0) }
    val exposureEv = remember(viewfinderState.sessionGeneration) {
        mutableFloatStateOf(viewModel.exposureCompensationEv)
    }

    val shape = RoundedCornerShape(cornerRadius)

    Box(
        modifier = modifier
            .onSizeChanged { previewSize = it }
            .clip(shape)
            .background(Color.Black)
            .pointerInput(surfaceRequest) {
                detectTapGestures(
                    onTap = { tapOffset ->
                        val req = surfaceRequest ?: return@detectTapGestures
                        val surfacePoint = with(coordinateTransformer) { tapOffset.transform() }
                        val factory = SurfaceOrientedMeteringPointFactory(
                            req.resolution.width.toFloat(),
                            req.resolution.height.toFloat()
                        )
                        val meteringPoint: MeteringPoint = factory.createPoint(
                            surfacePoint.x,
                            surfacePoint.y
                        )
                        viewModel.tapToFocus(meteringPoint)
                        NativeHaptics.tick(view)
                        focusPoint = tapOffset
                        focusPulse++
                    },
                    onDoubleTap = {
                        NativeHaptics.click(view)
                        viewModel.toggleDoubleTapZoom()
                        zoomGesturePulse++
                    }
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, _, zoom, _ ->
                    if (abs(zoom - 1f) > 0.002f) {
                        viewModel.zoomBy(zoom)
                        zoomGesturePulse++
                    }
                }
            }
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f), shape)
    ) {
        surfaceRequest?.let { req ->
            CameraXViewfinder(
                surfaceRequest = req,
                implementationMode = ImplementationMode.EMBEDDED,
                coordinateTransformer = coordinateTransformer,
                contentScale = ContentScale.Crop,
                alignment = Alignment.Center,
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedGridOverlay(visible = viewfinderState.gridVisible)

        // Unified Focus Ring + Exposure Slider (synchronized timeout & haptic detents).
        FocusAndExposureOverlay(
            point = focusPoint,
            pulse = focusPulse,
            viewSize = previewSize,
            supportsEv = viewfinderState.supportsExposureCompensation,
            evState = exposureEv,
            onEvChange = viewModel::setExposureCompensation,
            onDismiss = { focusPoint = null }
        )

        // Live zoom badge that appears only while pinching / double-tapping zoom.
        FloatingZoomBadge(
            viewModel = viewModel,
            gesturePulse = zoomGesturePulse,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 60.dp)
        )

        CaptureShutterBlink(viewModel)
        CountdownOverlay(countdown = viewfinderState.countdown)

        overlayContent()
    }
}

@Composable
private fun FloatingZoomBadge(
    viewModel: CameraViewModel,
    gesturePulse: Int,
    modifier: Modifier = Modifier
) {
    var visible by remember { mutableStateOf(false) }
    val zoom by viewModel.zoomRatio.collectAsStateWithLifecycle()

    LaunchedEffect(gesturePulse) {
        if (gesturePulse > 0) {
            visible = true
            delay(ZOOM_BADGE_TIMEOUT_MS)
            visible = false
        }
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
            scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.86f),
        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
            scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.9f)
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.86f)
        ) {
            Text(
                text = LensMath.formatZoomBadge(zoom),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun FocusAndExposureOverlay(
    point: Offset?,
    pulse: Int,
    viewSize: IntSize,
    supportsEv: Boolean,
    evState: MutableFloatState,
    onEvChange: (Float) -> Unit,
    onDismiss: () -> Unit
) {
    var interactionTick by remember { mutableIntStateOf(0) }
    var isDraggingEv by remember { mutableStateOf(false) }

    LaunchedEffect(point, pulse, interactionTick) {
        if (point != null) {
            delay(FOCUS_RETICLE_TIMEOUT_MS)
            onDismiss()
        }
    }

    val ringScale = remember { Animatable(1.22f) }
    LaunchedEffect(pulse) {
        if (point != null) {
            ringScale.snapTo(1.25f)
            ringScale.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 220)
            )
        }
    }

    AnimatedVisibility(
        visible = point != null,
        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
        exit = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec())
    ) {
        val anchor = point ?: return@AnimatedVisibility
        val density = LocalDensity.current
        val view = LocalView.current
        val ringDiameter = 72.dp
        val ringPx = with(density) { ringDiameter.toPx() }
        val accentColor = MaterialTheme.colorScheme.primary
        val ringColor = MaterialTheme.colorScheme.onSurface

        // Focus ring with crisp Pixel-style subtle lock brackets.
        Canvas(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (anchor.x - ringPx / 2f).roundToInt(),
                        (anchor.y - ringPx / 2f).roundToInt()
                    )
                }
                .size(ringDiameter)
                .graphicsLayer {
                    scaleX = ringScale.value
                    scaleY = ringScale.value
                }
        ) {
            val stroke = 1.75.dp.toPx()
            val radius = size.minDimension / 2f - stroke
            drawCircle(
                color = ringColor.copy(alpha = 0.92f),
                radius = radius,
                style = Stroke(width = stroke)
            )
            // Small center focus dot
            drawCircle(
                color = accentColor.copy(alpha = 0.9f),
                radius = 2.5.dp.toPx()
            )
        }

        if (supportsEv && viewSize.width > 0 && viewSize.height > 0) {
            val trackHeight = 136.dp
            val touchWidth = 40.dp
            val trackHeightPx = with(density) { trackHeight.toPx() }
            val touchWidthPx = with(density) { touchWidth.toPx() }
            val gapPx = with(density) { 10.dp.toPx() }
            val edgePx = with(density) { 12.dp.toPx() }

            var x = anchor.x + ringPx / 2f + gapPx
            if (x + touchWidthPx > viewSize.width - edgePx) {
                x = anchor.x - ringPx / 2f - gapPx - touchWidthPx
            }
            x = x.coerceIn(edgePx, (viewSize.width - touchWidthPx - edgePx).coerceAtLeast(edgePx))
            val y = (anchor.y - trackHeightPx / 2f)
                .coerceIn(edgePx, (viewSize.height - trackHeightPx - edgePx).coerceAtLeast(edgePx))

            val updateFromY: (Float) -> Unit = { yPx ->
                val fraction = (1f - yPx / trackHeightPx).coerceIn(0f, 1f)
                val nextEv = ((-EV_LIMIT + fraction * EV_LIMIT * 2f) / EV_STEP)
                    .roundToInt() * EV_STEP
                if (nextEv != evState.floatValue) {
                    evState.floatValue = nextEv
                    NativeHaptics.tick(view)
                    onEvChange(nextEv)
                }
                interactionTick++
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            ) {
                Box(
                    modifier = Modifier
                        .width(touchWidth)
                        .height(trackHeight)
                        .pointerInput(trackHeightPx) {
                            detectTapGestures { offset -> updateFromY(offset.y) }
                        }
                        .pointerInput(trackHeightPx) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    isDraggingEv = true
                                    updateFromY(offset.y)
                                },
                                onDragEnd = { isDraggingEv = false },
                                onDragCancel = { isDraggingEv = false },
                                onDrag = { change, _ ->
                                    change.consume()
                                    updateFromY(change.position.y)
                                }
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val fraction = ((evState.floatValue + EV_LIMIT) / (EV_LIMIT * 2f)).coerceIn(0f, 1f)
                    val thumbOffsetY = ((0.5f - fraction) * (trackHeightPx - with(density) { 20.dp.toPx() }))

                    // Track line
                    Box(
                        modifier = Modifier
                            .width(2.dp)
                            .height(trackHeight - 16.dp)
                            .clip(CircleShape)
                            .background(ringColor.copy(alpha = 0.48f))
                    )

                    // Sun thumb (drawn cleanly with Canvas so it stays razor-sharp at any DPI)
                    val thumbScale by animateFloatAsState(
                        targetValue = if (isDraggingEv) 1.2f else 1f,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
                        label = "evThumbScale"
                    )
                    Canvas(
                        modifier = Modifier
                            .offset { IntOffset(0, thumbOffsetY.roundToInt()) }
                            .size(20.dp)
                            .graphicsLayer {
                                scaleX = thumbScale
                                scaleY = thumbScale
                            }
                    ) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val coreR = size.minDimension * 0.22f
                        val rayInner = size.minDimension * 0.33f
                        val rayOuter = size.minDimension * 0.46f
                        val sunColor = if (evState.floatValue != 0f) accentColor else ringColor
                        drawCircle(color = sunColor, radius = coreR, center = center)
                        for (i in 0 until 8) {
                            val angle = Math.toRadians(i * 45.0)
                            val dx = cos(angle).toFloat()
                            val dy = sin(angle).toFloat()
                            drawLine(
                                color = sunColor,
                                start = Offset(center.x + dx * rayInner, center.y + dy * rayInner),
                                end = Offset(center.x + dx * rayOuter, center.y + dy * rayOuter),
                                strokeWidth = 1.6.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }

                // Live EV pill when non-zero or dragging
                AnimatedVisibility(
                    visible = isDraggingEv || evState.floatValue != 0f,
                    enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
                ) {
                    val sign = if (evState.floatValue > 0f) "+" else ""
                    Text(
                        text = String.format(Locale.US, "%s%.1f", sign, evState.floatValue),
                        color = accentColor,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CaptureShutterBlink(viewModel: CameraViewModel) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        viewModel.signals.collect { signal ->
            if (signal is CameraSignal.CaptureFlash) {
                alpha.snapTo(0.62f)
                alpha.animateTo(0f, tween(durationMillis = 190))
            }
        }
    }
    if (alpha.value > 0.01f) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = alpha.value))
        )
    }
}

@Composable
private fun AnimatedGridOverlay(visible: Boolean) {
    val gridAlpha by animateFloatAsState(
        targetValue = if (visible) 0.34f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "gridAlpha"
    )
    if (gridAlpha <= 0.005f) return
    val gridColor = MaterialTheme.colorScheme.onSurface.copy(alpha = gridAlpha)
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), stroke)
        drawLine(gridColor, Offset(w * 2f / 3f, 0f), Offset(w * 2f / 3f, h), stroke)
        drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), stroke)
        drawLine(gridColor, Offset(0f, h * 2f / 3f), Offset(w, h * 2f / 3f), stroke)
    }
}

@Composable
private fun CountdownOverlay(countdown: Int?) {
    if (countdown == null) return
    val view = LocalView.current
    LaunchedEffect(countdown) {
        NativeHaptics.tick(view)
    }
    val motionScheme = MaterialTheme.motionScheme
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = countdown,
            transitionSpec = {
                (scaleIn(
                    animationSpec = motionScheme.defaultSpatialSpec(),
                    initialScale = 1.24f
                ) + fadeIn(motionScheme.fastEffectsSpec())) togetherWith
                    fadeOut(motionScheme.fastEffectsSpec())
            },
            label = "countdown"
        ) { value ->
            Text(
                text = value.toString(),
                fontSize = 112.sp,
                fontWeight = FontWeight.Light,
                color = Color.White,
                style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum")
            )
        }
    }
}
