package io.nonfinite.faceplate.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * The last [capacity] samples of a sensor reading, oldest first, for the settings page's graphs. A sample taken while
 * the sensor was off is a gap ([Float.NaN]). Lives only as long as the page that shows it; nothing is stored or sent.
 */
class Timeline(val capacity: Int) {
    private val values = FloatArray(capacity) { Float.NaN }
    private var next = 0

    var size = 0
        private set

    fun add(value: Float?) {
        values[next] = value ?: Float.NaN
        next = (next + 1) % capacity
        if (size < capacity) size++
    }

    /** The sample at [index], 0 being the oldest one kept; NaN for a gap. */
    operator fun get(index: Int): Float {
        require(index in 0 until size) { "index $index, size $size" }
        return values[(next - size + index + capacity) % capacity]
    }

    companion object {
        /**
         * What one sample of the graph shows: the largest reading since the previous sample, so a short clap or a
         * single camera frame of movement isn't lost between two samples. Null (a gap) while the sensor is off.
         */
        fun sample(now: Float?, peakSinceLast: Float): Float? = when {
            now == null -> null
            peakSinceLast.isNaN() -> now
            else -> maxOf(now, peakSinceLast)
        }
    }
}

private const val GRAPH_SAMPLES = 150
private const val GRAPH_TICK_MS = 200L

/** How much time the graph spans, for the texts next to it. */
internal const val GRAPH_SECONDS = (GRAPH_SAMPLES * GRAPH_TICK_MS / 1000).toInt()

/**
 * A rolling graph of what a sensor measured over the last [GRAPH_SECONDS] seconds (newest on the right), with the
 * threshold drawn across it: bars that reach the line are the moments that would have woken the screen. Moving the
 * setting's slider moves the line. It only draws what the detectors measure anyway, and only while it is on screen.
 *
 * [reading] is the current value on the scale 0..[max], or null while the sensor is off ([offText] is shown then).
 */
@Composable
internal fun ThresholdGraph(reading: () -> Float?, threshold: Float, max: Float, offText: String) {
    val read by rememberUpdatedState(reading)
    val timeline = remember { Timeline(GRAPH_SAMPLES) }
    val peak = remember { floatArrayOf(Float.NaN) }
    var frame by remember { mutableIntStateOf(0) }

    // Read during composition, so every new reading between two samples is seen and the largest one kept.
    val current = reading()
    SideEffect { if (current != null && !(current <= peak[0])) peak[0] = current }
    LaunchedEffect(Unit) {
        while (true) {
            delay(GRAPH_TICK_MS)
            timeline.add(Timeline.sample(read(), peak[0]))
            peak[0] = Float.NaN
            frame++
        }
    }

    val below = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val over = MaterialTheme.colorScheme.error
    val line = MaterialTheme.colorScheme.onSurface
    Box(
        Modifier.fillMaxWidth().height(88.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (frame < 0) return@Canvas // reading it redraws the graph on every sample
            val barWidth = size.width / timeline.capacity
            val offset = timeline.capacity - timeline.size // the newest sample sits at the right edge
            for (i in 0 until timeline.size) {
                val v = timeline[i]
                if (v.isNaN()) continue
                // A sliver even at zero, so a quiet room reads as "measuring" rather than "off".
                val h = ((v / max).coerceIn(0f, 1f) * size.height).coerceAtLeast(2f)
                drawRect(
                    color = if (v >= threshold) over else below,
                    topLeft = Offset((offset + i) * barWidth, size.height - h),
                    size = Size(barWidth, h),
                )
            }
            val y = size.height * (1f - (threshold / max).coerceIn(0f, 1f))
            drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
        }
        if (current == null) {
            Text(
                offText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}
