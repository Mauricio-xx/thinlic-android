package cl.mont.thinlic.app.ui.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.mont.thinlic.app.session.DesktopController
import cl.mont.thinlic.app.session.FitState
import cl.mont.thinlic.transport.quality.ColorDepth
import cl.mont.thinlic.transport.quality.QualityPreset
import kotlin.math.roundToInt

/**
 * Whether the remote desktop takes this screen's size, and how large its
 * contents look. Applies at once; folding or unfolding re-fits it.
 */
@Composable
fun ResolutionPanel(desktop: DesktopController, modifier: Modifier = Modifier) {
    val fit by desktop.fit.collectAsState()
    val size by desktop.desktopSize.collectAsState()

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Fit desktop to screen", style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        !fit.supported -> "This server cannot change its resolution."
                        fit.refused -> "The server refused the last size."
                        else -> "Remote desktop: ${size.first ?: "?"} × ${size.second ?: "?"}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Switch(checked = fit.enabled, onCheckedChange = desktop::setFit, enabled = fit.supported)
        }
        if (fit.enabled && fit.supported) {
            Text("Scale", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FitState.SCALES.forEach { scale ->
                    FilterChip(
                        selected = fit.scale == scale,
                        onClick = { desktop.setFitScale(scale) },
                        label = { Text("${(scale * 100).roundToInt()}%") },
                    )
                }
            }
            Text(
                "Larger scale: bigger text, less room on the desktop. Applies on the inner screen; " +
                    "the cover screen keeps the same desktop and lets you zoom.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * Image quality for the link at hand. Changes apply to the running session at
 * the next screen update, without reconnecting.
 */
@Composable
fun QualityPanel(desktop: DesktopController, modifier: Modifier = Modifier) {
    val q by desktop.quality.collectAsState()
    var advanced by rememberSaveable { mutableStateOf(false) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Image quality", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            QualityPreset.entries.forEach { preset ->
                FilterChip(
                    selected = q.preset == preset,
                    onClick = { desktop.setPreset(preset) },
                    label = { Text(preset.label) },
                )
            }
        }
        Text(status(q.preset, q.autoStep, q.throughputKbps), style = MaterialTheme.typography.bodySmall)

        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide advanced settings" else "Advanced settings") }
        if (!advanced) return@Column

        val s = q.effective
        Text("Colours", style = MaterialTheme.typography.labelLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            ColorDepth.entries.forEachIndexed { i, depth ->
                SegmentedButton(
                    selected = s.colorDepth == depth,
                    onClick = { desktop.setCustom(s.copy(colorDepth = depth)) },
                    shape = SegmentedButtonDefaults.itemShape(i, ColorDepth.entries.size),
                ) { Text(if (depth.bitsPerPixel == 32) "24-bit" else "${depth.bitsPerPixel}-bit") }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("JPEG (lossy)", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Switch(
                checked = s.jpegQuality != null,
                onCheckedChange = { on -> desktop.setCustom(s.copy(jpegQuality = if (on) 6 else null)) },
                enabled = s.colorDepth == ColorDepth.Full,
            )
        }
        val jpeg = s.jpegQuality
        if (jpeg != null && s.colorDepth == ColorDepth.Full) {
            LabeledSlider("JPEG quality", jpeg, 0..9) { desktop.setCustom(s.copy(jpegQuality = it)) }
        }
        if (s.colorDepth != ColorDepth.Full) {
            Text("JPEG is only used with 24-bit colour.", style = MaterialTheme.typography.bodySmall)
        }
        LabeledSlider("Compression", s.compressionLevel, 0..9) { desktop.setCustom(s.copy(compressionLevel = it)) }

        Text("Frames per second", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null, 60, 30, 15, 10, 5).forEach { fps ->
                FilterChip(
                    selected = s.maxFps == fps,
                    onClick = { desktop.setCustom(s.copy(maxFps = fps)) },
                    label = { Text(fps?.toString() ?: "Unlimited") },
                )
            }
        }
    }
}

@Composable
private fun LabeledSlider(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    var dragging by rememberSaveable(value) { mutableStateOf(value.toFloat()) }
    Column {
        Text("$label: ${dragging.roundToInt()}", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = dragging,
            onValueChange = { dragging = it },
            // Applied on release, so the server is not flooded mid-drag.
            onValueChangeFinished = { onChange(dragging.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = range.last - range.first - 1,
        )
    }
}

private fun status(preset: QualityPreset?, step: QualityPreset?, kbps: Double?): String {
    val speed = kbps?.let { if (it >= 1000) "%.1f Mbit/s".format(it / 1000) else "${it.roundToInt()} kbit/s" }
    return when {
        preset == QualityPreset.Auto && step != null ->
            "Auto chose “${step.label}”" + (speed?.let { " · measured link: $it" } ?: " · measuring the link…")
        preset == null -> "Custom" + (speed?.let { " · $it" } ?: "")
        else -> speed?.let { "Measured link: $it" } ?: "Measuring the link…"
    }
}
