package io.nonfinite.faceplate.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Choosing where the hidden taps that open the settings are counted, on top of the dashboard itself: the square is
 * the spot at its real size. Drag it (or tap a place) and double-tap it to save; [onSave] gets the centre as a share
 * of the width and height.
 */
@Composable
internal fun TapSpotPicker(startX: Float, startY: Float, taps: Int, onSave: (Float, Float) -> Unit, onCancel: () -> Unit) {
    BackHandler(onBack = onCancel)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val side = TapSpot.side(width, height)
        // The centre in pixels; computed again when the screen turns.
        var x by remember(width, height) { mutableFloatStateOf(TapSpot.center(startX, width, side)) }
        var y by remember(width, height) { mutableFloatStateOf(TapSpot.center(startY, height, side)) }
        fun moveTo(newX: Float, newY: Float) {
            x = TapSpot.center(newX / width.coerceAtLeast(1), width, side)
            y = TapSpot.center(newY / height.coerceAtLeast(1), height, side)
        }
        val save by rememberUpdatedState { onSave(x / width.coerceAtLeast(1), y / height.coerceAtLeast(1)) }
        val accent = MaterialTheme.colorScheme.primary

        // The dimmed dashboard: a tap moves the square there.
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f))
                .pointerInput(width, height) { detectTapGestures(onTap = { moveTo(it.x, it.y) }) },
        )
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), contentAlignment = if (y < height / 2f) Alignment.BottomCenter else Alignment.TopCenter) {
            Card(Modifier.widthIn(max = 560.dp)) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Where to tap for the settings", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Drag the square to the place, or tap the place. Double-tap the square to save. " +
                            "Afterwards $taps quick taps there open the settings. The taps reach the dashboard too, so an empty place is best.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { save() }) { Text("Save") }
                        OutlinedButton(onClick = { moveTo(0f, 0f) }) { Text("Top-left corner") }
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
            }
        }
        Box(
            Modifier
                .offset { IntOffset((x - side / 2).roundToInt(), (y - side / 2).roundToInt()) }
                .size(with(LocalDensity.current) { side.toDp() })
                .background(accent.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                .border(3.dp, accent, RoundedCornerShape(12.dp))
                .pointerInput(width, height) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        moveTo(x + drag.x, y + drag.y)
                    }
                }
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { save() }) },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(28.dp).background(accent, CircleShape))
        }
    }
}
