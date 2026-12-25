@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.necra.purecam.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.necra.purecam.R
import com.necra.purecam.core.CaptureMode
import com.necra.purecam.core.LensMath
import com.necra.purecam.core.LensStop
import com.necra.purecam.core.OrientationMath
import com.necra.purecam.core.TimerMode
import com.necra.purecam.core.VideoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val TopControlDiameter = 38.dp
internal val TopControlInset = 10.dp

/**
 * Rotates its child smoothly on the graphics layer (zero relayout) to stay upright as the user
 * tilts the phone. Uses shortest-arc targeting so 270° ↔ 0° turns 90° instead of spinning 270°.
 */
@Composable
internal fun OrientableBox(
    rotationFlow: StateFlow<Int>,
    extraDegrees: Float = 0f,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val deviceDegrees by rotationFlow.collectAsStateWithLifecycle()
    var continuousTarget by remember { mutableFloatStateOf(OrientationMath.iconRotation(deviceDegrees)) }

    LaunchedEffect(deviceDegrees) {
        val rawTarget = OrientationMath.iconRotation(deviceDegrees)
        continuousTarget = OrientationMath.shortestAngleTarget(continuousTarget, rawTarget)
    }

    val animatedAngle by animateFloatAsState(
        targetValue = continuousTarget + extraDegrees,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "iconOrient"
    )

    Box(
        modifier = modifier.graphicsLayer { rotationZ = animatedAngle },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
internal fun TopControlCircle(
    icon: Int,
    description: String,
    rotationFlow: StateFlow<Int>,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true
) {
    val tint by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.34f)
            active -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "topCircleTint"
    )
    val bg by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "topCircleBg"
    )
    Box(
        modifier = Modifier
            .size(TopControlDiameter)
            .clip(CircleShape)
            .background(bg)
            .nativeHapticClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        OrientableBox(rotationFlow = rotationFlow) {
            Icon(
                painter = painterResource(icon),
                contentDescription = description,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
internal fun TimerControlCircle(
    timer: TimerMode,
    rotationFlow: StateFlow<Int>,
    onClick: () -> Unit
) {
    val label = when (timer) {
        TimerMode.OFF -> null
        TimerMode.THREE -> stringResource(R.string.timer_3s)
        TimerMode.TEN -> stringResource(R.string.timer_10s)
    }
    val bg by animateColorAsState(
        targetValue = if (label == null) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f)
        } else {
            MaterialTheme.colorScheme.primary
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "timerBg"
    )
    Box(
        modifier = Modifier
            .size(TopControlDiameter)
            .clip(CircleShape)
            .background(bg)
            .nativeHapticClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val motionScheme = MaterialTheme.motionScheme
        OrientableBox(rotationFlow = rotationFlow) {
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    (fadeIn(motionScheme.fastEffectsSpec()) +
                        scaleIn(motionScheme.fastSpatialSpec(), initialScale = 0.75f)) togetherWith
                        fadeOut(motionScheme.fastEffectsSpec())
                },
                label = "timerGlyph"
            ) { text ->
                if (text == null) {
                    Icon(
                        painter = painterResource(R.drawable.ic_timer),
                        contentDescription = stringResource(R.string.timer),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Text(
                        text = text,
                        color = MaterialTheme.colorScheme.onPrimary,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        )
                    )
                }
            }
        }
    }
}

/**
 * Spring-morphing top status pill. Hugs its label smoothly as transient feedback
 * (WB preset, flash, timer, saved notice) transitions back to the steady-state capture spec.
 */
@Composable
internal fun SpecStatusPill(
    text: String,
    highlighted: Boolean,
    onClick: () -> Unit
) {
    val style = MaterialTheme.typography.labelLarge.copy(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum"
    )
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val contentWidth = remember(text, style, density, textMeasurer) {
        with(density) {
            textMeasurer.measure(text, style = style, maxLines = 1).size.width.toDp()
        }
    }
    val pillWidth by animateDpAsState(
        targetValue = contentWidth + 26.dp,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "specPillWidth"
    )
    val bg by animateColorAsState(
        targetValue = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "specPillBg"
    )
    val textColor by animateColorAsState(
        targetValue = if (highlighted) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.94f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "specPillText"
    )

    Box(
        modifier = Modifier
            .width(pillWidth)
            .height(36.dp)
            .clip(CircleShape)
            .background(bg)
            .nativeHapticClickable(onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        val motionScheme = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = text,
            transitionSpec = {
                fadeIn(motionScheme.fastEffectsSpec()) togetherWith
                    fadeOut(motionScheme.fastEffectsSpec())
            },
            label = "specPillText"
        ) { value ->
            Text(
                text = value,
                color = textColor,
                style = style,
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun RecordingIndicatorPill(
    visible: Boolean,
    durationMs: Long,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()) +
            scaleIn(MaterialTheme.motionScheme.fastSpatialSpec(), initialScale = 0.85f) +
            slideInVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { -it / 3 },
        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()) +
            scaleOut(MaterialTheme.motionScheme.fastSpatialSpec(), targetScale = 0.88f) +
            slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec()) { -it / 4 }
    ) {
        val recordingColor = Color(0xFFEA4335)
        val pulse = rememberInfiniteTransition(label = "recPulse")
        val dotAlpha by pulse.animateFloat(
            initialValue = 1f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(
                animation = tween(650),
                repeatMode = RepeatMode.Reverse
            ),
            label = "recDotAlpha"
        )
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
            modifier = Modifier.height(34.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Canvas(modifier = Modifier.size(8.dp)) {
                    drawCircle(
                        color = recordingColor.copy(alpha = dotAlpha),
                        radius = size.minDimension / 2f,
                        center = Offset(size.width / 2f, size.height / 2f)
                    )
                }
                Text(
                    text = VideoMath.formatDuration(durationMs),
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/**
 * Pixel-style optical lens / zoom switcher pill with a critically-damped, bounce-free GPU glide.
 * Uniform chip widths keep the sliding highlight calm and fluid without width jiggle.
 */
@Composable
internal fun LensSwitcherPill(
    stops: List<LensStop>,
    zoomFlow: StateFlow<Float>,
    enabled: Boolean,
    onSelect: (LensStop) -> Unit
) {
    if (stops.size <= 1) return
    val currentZoom by zoomFlow.collectAsStateWithLifecycle()
    val selectedIdx = remember(stops, currentZoom) {
        LensMath.nearestStopIndex(stops, currentZoom).coerceIn(0, stops.lastIndex)
    }

    val chipWidth = 48.dp
    val density = LocalDensity.current
    val chipWidthPx = with(density) { chipWidth.toPx() }
    val targetOffsetPx = selectedIdx * chipWidthPx

    val indicatorOffsetPx by animateFloatAsState(
        targetValue = targetOffsetPx,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
            stiffness = 280f
        ),
        label = "lensGlideX"
    )

    Surface(
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.42f)
    ) {
        Box(
            modifier = Modifier
                .height(38.dp)
                .padding(3.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(chipWidth)
                    .height(32.dp)
                    .graphicsLayer { translationX = indicatorOffsetPx }
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Row(
                modifier = Modifier.height(32.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                stops.forEachIndexed { index, stop ->
                    val isSelected = index == selectedIdx
                    val textColor by animateColorAsState(
                        targetValue = when {
                            isSelected -> MaterialTheme.colorScheme.onPrimary
                            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            else -> Color.White.copy(alpha = 0.92f)
                        },
                        animationSpec = tween(
                            durationMillis = 220,
                            easing = androidx.compose.animation.core.FastOutSlowInEasing
                        ),
                        label = "lensText"
                    )
                    Box(
                        modifier = Modifier
                            .width(chipWidth)
                            .height(32.dp)
                            .clip(CircleShape)
                            .nativeHapticClickable(enabled = enabled) { onSelect(stop) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stop.label,
                            color = textColor,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

/**
 * Tactile Material 3 Expressive shutter button.
 *
 * Continuously morphs its inner shape (size, corner radius, and color) with spring physics
 * between Photo idle, Photo press, Video ready, and Video recording stop-square — zero abrupt swaps.
 */
@Composable
internal fun ShutterButton(
    capturing: Boolean,
    recording: Boolean,
    videoMode: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val view = LocalView.current

    val outerScale by animateFloatAsState(
        targetValue = if (pressed && !capturing) 0.92f else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "shutterOuterScale"
    )
    val innerSize by animateDpAsState(
        targetValue = when {
            videoMode && recording -> 28.dp
            pressed && !capturing -> 54.dp
            else -> 60.dp
        },
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "shutterInnerSize"
    )
    val innerCorner by animateDpAsState(
        targetValue = if (videoMode && recording) 8.dp else 30.dp,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "shutterInnerCorner"
    )
    val innerColor by animateColorAsState(
        targetValue = when {
            videoMode -> Color(0xFFEA4335)
            else -> MaterialTheme.colorScheme.primary
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "shutterInnerColor"
    )

    Box(
        modifier = Modifier
            .size(78.dp)
            .graphicsLayer {
                scaleX = outerScale
                scaleY = outerScale
            }
            .border(3.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.94f), CircleShape)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !capturing,
                onClick = {
                    NativeHaptics.confirm(view)
                    onClick()
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(innerSize)
                .clip(RoundedCornerShape(innerCorner))
                .background(innerColor),
            contentAlignment = Alignment.Center
        ) {
            AnimatedVisibility(
                visible = capturing && !videoMode,
                enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.5.dp
                )
            }
        }
    }
}

@Composable
internal fun GalleryThumbButton(
    uri: Uri?,
    isVideo: Boolean,
    instantPreview: Bitmap?,
    instantPreviewBaseUri: Uri?,
    rotationFlow: StateFlow<Int>,
    onClick: (Uri) -> Unit
) {
    val context = LocalContext.current
    val loaded by produceState<Pair<Uri?, ImageBitmap?>>(initialValue = null to null, uri) {
        value = uri to withContext(Dispatchers.IO) { loadThumbnail(context, uri, 144) }
    }
    val loadedThumb = loaded.takeIf { it.first == uri }?.second
    val previewImage = remember(instantPreview) { instantPreview?.asImageBitmap() }
    val thumbnail = if (previewImage != null && (uri == instantPreviewBaseUri || loadedThumb == null)) {
        previewImage
    } else {
        loadedThumb
    }

    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f))
            .border(1.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f), CircleShape)
            .nativeHapticClickable(enabled = uri != null) { uri?.let(onClick) },
        contentAlignment = Alignment.Center
    ) {
        val motionScheme = MaterialTheme.motionScheme
        OrientableBox(rotationFlow = rotationFlow, modifier = Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = thumbnail,
                transitionSpec = {
                    (scaleIn(motionScheme.fastSpatialSpec(), initialScale = 0.78f) +
                        fadeIn(motionScheme.fastEffectsSpec())) togetherWith
                        fadeOut(motionScheme.fastEffectsSpec())
                },
                label = "galleryThumb"
            ) { bmp ->
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = stringResource(R.string.gallery),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_photo),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
        if (isVideo && thumbnail != null) {
            val playColor = MaterialTheme.colorScheme.onSurface
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(18.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(7.dp)) {
                    val path = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(size.width, size.height / 2f)
                        lineTo(0f, size.height)
                        close()
                    }
                    drawPath(path, playColor)
                }
            }
        }
    }
}

@Composable
internal fun FlipCameraButton(
    enabled: Boolean,
    rotationFlow: StateFlow<Int>,
    onClick: () -> Unit
) {
    var halfTurns by remember { mutableIntStateOf(0) }
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.78f))
            .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f), CircleShape)
            .nativeHapticClickable(enabled = enabled) {
                halfTurns += 1
                onClick()
            },
        contentAlignment = Alignment.Center
    ) {
        OrientableBox(
            rotationFlow = rotationFlow,
            extraDegrees = halfTurns * 180f
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_flip),
                contentDescription = stringResource(R.string.flip_camera),
                tint = if (enabled) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.34f)
                },
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

/**
 * Bottom action dock outside the viewfinder: Settings | Photo/Video Expressive Pill | White Balance.
 */
@Composable
internal fun BottomActionBar(
    mode: CaptureMode,
    modeEnabled: Boolean,
    wbCycleEnabled: Boolean,
    wbActiveIconRes: Int?,
    rotationFlow: StateFlow<Int>,
    onSelectMode: (CaptureMode) -> Unit,
    onSettings: () -> Unit,
    onWhiteBalance: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp)
            .padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DockCircleButton(
            icon = R.drawable.ic_settings,
            description = stringResource(R.string.settings),
            rotationFlow = rotationFlow,
            onClick = onSettings
        )

        ModeSegmentedPill(
            mode = mode,
            enabled = modeEnabled,
            rotationFlow = rotationFlow,
            onSelect = onSelectMode
        )

        DockCircleButton(
            icon = wbActiveIconRes ?: R.drawable.ic_white_balance,
            description = stringResource(R.string.wb),
            rotationFlow = rotationFlow,
            active = wbActiveIconRes != null,
            enabled = wbCycleEnabled,
            onClick = onWhiteBalance
        )
    }
}

@Composable
private fun DockCircleButton(
    icon: Int,
    description: String,
    rotationFlow: StateFlow<Int>,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true
) {
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f)
            active -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.surfaceContainerHigh
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "dockBtnBg"
    )
    val tint by animateColorAsState(
        targetValue = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            active -> MaterialTheme.colorScheme.onPrimary
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "dockBtnTint"
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(bg)
            .nativeHapticClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        OrientableBox(rotationFlow = rotationFlow) {
            Icon(
                painter = painterResource(icon),
                contentDescription = description,
                tint = tint,
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

@Composable
private fun ModeSegmentedPill(
    mode: CaptureMode,
    enabled: Boolean,
    rotationFlow: StateFlow<Int>,
    onSelect: (CaptureMode) -> Unit
) {
    val activeWidth = 64.dp
    val inactiveWidth = 48.dp
    val gap = 4.dp
    val indicatorOffsetX by animateDpAsState(
        targetValue = if (mode == CaptureMode.PHOTO) 0.dp else inactiveWidth + gap,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "modeIndicatorX"
    )

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Box(
            modifier = Modifier
                .height(48.dp)
                .padding(4.dp)
        ) {
            // Sliding spring active pill indicator
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffsetX)
                    .width(activeWidth)
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ModeSegmentSlot(
                    icon = R.drawable.ic_camera,
                    description = stringResource(R.string.mode_photo),
                    selected = mode == CaptureMode.PHOTO,
                    enabled = enabled,
                    width = if (mode == CaptureMode.PHOTO) activeWidth else inactiveWidth,
                    rotationFlow = rotationFlow,
                    onClick = { onSelect(CaptureMode.PHOTO) }
                )
                ModeSegmentSlot(
                    icon = R.drawable.ic_video,
                    description = stringResource(R.string.mode_video),
                    selected = mode == CaptureMode.VIDEO,
                    enabled = enabled,
                    width = if (mode == CaptureMode.VIDEO) activeWidth else inactiveWidth,
                    rotationFlow = rotationFlow,
                    onClick = { onSelect(CaptureMode.VIDEO) }
                )
            }
        }
    }
}

@Composable
private fun ModeSegmentSlot(
    icon: Int,
    description: String,
    selected: Boolean,
    enabled: Boolean,
    width: androidx.compose.ui.unit.Dp,
    rotationFlow: StateFlow<Int>,
    onClick: () -> Unit
) {
    val animatedWidth by animateDpAsState(
        targetValue = width,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "modeSlotWidth"
    )
    val tint by animateColorAsState(
        targetValue = when {
            selected -> MaterialTheme.colorScheme.onPrimary
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "modeSlotTint"
    )
    Box(
        modifier = Modifier
            .width(animatedWidth)
            .height(40.dp)
            .clip(CircleShape)
            .nativeHapticClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        OrientableBox(rotationFlow = rotationFlow) {
            Icon(
                painter = painterResource(icon),
                contentDescription = description,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}
