package uk.co.aaronburt.rtsp.ui.live

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uk.co.aaronburt.rtsp.R
import uk.co.aaronburt.rtsp.ptz.PtzPreset
import uk.co.aaronburt.rtsp.ui.theme.Danger

/** Turns a touch at [position] in a pad of [size] pixels into pan and tilt speeds, in steps of 0.1. */
internal fun joystickSpeeds(position: Offset, size: Float): Pair<Float, Float> {
    if (size <= 0f) return 0f to 0f
    val radius = size / 2f
    var x = (position.x - radius) / radius
    var y = (radius - position.y) / radius
    val length = hypot(x, y)
    if (length > 1f) {
        x /= length
        y /= length
    }
    // A small dead zone in the middle, so a light touch does not nudge the camera.
    if (hypot(x, y) < 0.15f) return 0f to 0f
    fun step(value: Float) = (value * 10f).roundToInt() / 10f
    return step(x) to step(y)
}

/** The PTZ panel on the live screen: a joystick for pan and tilt, zoom buttons and the camera's presets. */
@Composable
internal fun PtzPanel(
    presets: List<PtzPreset>,
    error: String?,
    onMove: (pan: Float, tilt: Float, zoom: Float) -> Unit,
    onStop: () -> Unit,
    onPreset: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val move by rememberUpdatedState(onMove)
    val stop by rememberUpdatedState(onStop)
    val scope = rememberCoroutineScope()
    // TalkBack users get short nudges instead of a held joystick.
    fun nudge(pan: Float, tilt: Float, zoom: Float): Boolean {
        scope.launch {
            move(pan, tilt, zoom)
            delay(NUDGE_MS)
            stop()
        }
        return true
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = stringResource(R.string.ptz_title), style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                val panLeft = stringResource(R.string.ptz_pan_left)
                val panRight = stringResource(R.string.ptz_pan_right)
                val tiltUp = stringResource(R.string.ptz_tilt_up)
                val tiltDown = stringResource(R.string.ptz_tilt_down)
                Joystick(
                    onMove = { pan, tilt -> move(pan, tilt, 0f) },
                    onRelease = { stop() },
                    modifier = Modifier.semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(panLeft) { nudge(-0.5f, 0f, 0f) },
                            CustomAccessibilityAction(panRight) { nudge(0.5f, 0f, 0f) },
                            CustomAccessibilityAction(tiltUp) { nudge(0f, 0.5f, 0f) },
                            CustomAccessibilityAction(tiltDown) { nudge(0f, -0.5f, 0f) },
                        )
                    },
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HoldButton(label = "+", description = stringResource(R.string.ptz_zoom_in),
                        onPress = { move(0f, 0f, 0.5f) }, onRelease = { stop() }, onNudge = { nudge(0f, 0f, 0.5f) })
                    HoldButton(label = "−", description = stringResource(R.string.ptz_zoom_out),
                        onPress = { move(0f, 0f, -0.5f) }, onRelease = { stop() }, onNudge = { nudge(0f, 0f, -0.5f) })
                }
            }
            if (presets.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { preset ->
                        OutlinedButton(onClick = { onPreset(preset.token) }) { Text(preset.label, maxLines = 1) }
                    }
                }
            }
            error?.let {
                Text(text = stringResource(R.string.ptz_failed, it), style = MaterialTheme.typography.bodySmall, color = Danger)
            }
        }
    }
}

@Composable
private fun Joystick(onMove: (Float, Float) -> Unit, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    val padSize = 150.dp
    val knobSize = 52.dp
    val density = LocalDensity.current
    var knob by remember { mutableStateOf(Offset.Zero) }
    val description = stringResource(R.string.ptz_joystick)
    Box(
        modifier = modifier
            .size(padSize)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    var last = 0f to 0f
                    fun update(position: Offset) {
                        val speeds = joystickSpeeds(position, size.width.toFloat())
                        knob = Offset(speeds.first, -speeds.second)
                        if (speeds != last) {
                            last = speeds
                            onMove(speeds.first, speeds.second)
                        }
                    }
                    val down = awaitFirstDown()
                    down.consume()
                    update(down.position)
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.positionChange() != Offset.Zero) change.consume()
                        update(change.position)
                    }
                    knob = Offset.Zero
                    onRelease()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val travel = with(density) { ((padSize - knobSize) / 2).toPx() }
        Box(
            modifier = Modifier
                .offset { IntOffset((knob.x * travel).roundToInt(), (knob.y * travel).roundToInt()) }
                .size(knobSize)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

@Composable
private fun HoldButton(label: String, description: String, onPress: () -> Unit, onRelease: () -> Unit, onNudge: () -> Unit) {
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val nudge by rememberUpdatedState(onNudge)
    Box(
        modifier = Modifier
            .size(52.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = description
                customActions = listOf(CustomAccessibilityAction(description) { nudge(); true })
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    press()
                    tryAwaitRelease()
                    release()
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, fontSize = 24.sp, fontWeight = FontWeight.Medium)
    }
}

private const val NUDGE_MS = 400L
