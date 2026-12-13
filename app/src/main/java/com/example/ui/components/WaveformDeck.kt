package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.RenderedClipEntity
import com.example.engine.PlaybackState
import java.util.Locale

@Composable
fun WaveformDeck(
    clip: RenderedClipEntity,
    playback: PlaybackState,
    onPlayToggle: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onToggleLoop: () -> Unit,
    onShareWav: () -> Unit,
    onExportWav: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isThisActive = playback.activeFilePath == clip.filePath
    val isPlaying = isThisActive && playback.isPlaying
    val progress = if (isThisActive) playback.progress else 0f
    val currentMs = if (isThisActive) playback.positionMs else 0L
    val totalMs = if (isThisActive && playback.durationMs > 0L) playback.durationMs else clip.durationMs
    val peaks = remember(clip.id, clip.waveformPeaksCsv) {
        clip.parsedPeaks().ifEmpty { List(64) { 0.18f } }
    }

    val isOnnx = clip.engineLabel == "PIPER ONNX"
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val inactiveBarColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.65f)
    val waveformDesc = stringResource(R.string.cd_waveform)

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("waveform_deck_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.dp,
            color = if (isPlaying) secondaryColor.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
        ),
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header: Voice label + Engine badge + Telemetry
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (isPlaying) secondaryColor else primaryColor)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = clip.voiceDisplayName,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!clip.speakerName.isNullOrBlank()) {
                        Text(
                            text = "Speaker: ${clip.speakerName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, top = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (isOnnx) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    }
                ) {
                    Text(
                        text = clip.engineLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isOnnx) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onTertiaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Interactive Oscilloscope Waveform Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(74.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .semantics { contentDescription = waveformDesc }
                    .pointerInput(clip.filePath, isThisActive) {
                        detectTapGestures { offset ->
                            if (size.width > 0) {
                                val fraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                if (!isThisActive) {
                                    onPlayToggle()
                                }
                                onSeekFraction(fraction)
                            }
                        }
                    }
                    .pointerInput(clip.filePath, isThisActive) {
                        detectHorizontalDragGestures { change, _ ->
                            if (size.width > 0) {
                                val fraction = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                onSeekFraction(fraction)
                            }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxWidth().height(58.dp)) {
                    val count = peaks.size.coerceAtLeast(1)
                    val gap = 3.dp.toPx()
                    val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(2f)
                    val centerY = size.height / 2f

                    // Subtle horizontal baseline
                    drawLine(
                        color = inactiveBarColor.copy(alpha = 0.25f),
                        start = Offset(0f, centerY),
                        end = Offset(size.width, centerY),
                        strokeWidth = 1.dp.toPx()
                    )

                    peaks.forEachIndexed { index, amplitude ->
                        val barFraction = index.toFloat() / count.toFloat()
                        val barHeight = (amplitude.coerceIn(0.08f, 1f) * size.height * 0.92f).coerceAtLeast(4f)
                        val x = index * (barWidth + gap)
                        val top = centerY - barHeight / 2f
                        val isPlayed = isThisActive && barFraction <= progress
                        val barColor = when {
                            isPlayed && isOnnx -> secondaryColor
                            isPlayed -> primaryColor
                            else -> inactiveBarColor
                        }
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(x, top),
                            size = Size(barWidth, barHeight),
                            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                        )
                    }

                    if (isThisActive) {
                        val playheadX = (progress * size.width).coerceIn(0f, size.width)
                        drawLine(
                            color = primaryColor,
                            start = Offset(playheadX, 0f),
                            end = Offset(playheadX, size.height),
                            strokeWidth = 2.dp.toPx()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Timecode + Piper Telemetry Readouts
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${formatDuration(currentMs)} / ${formatDuration(totalMs)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "RTF ${String.format(Locale.US, "%.2fx", clip.rtf)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = secondaryColor
                    )
                    Text(
                        text = "${clip.synthesisMs}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${String.format(Locale.US, "%.2f", clip.sampleRate / 1000f)} kHz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Transport & Export Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledIconButton(
                        onClick = onPlayToggle,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("deck_play_pause_button"),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = primaryColor,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.action_pause else R.string.action_play
                            )
                        )
                    }

                    IconButton(
                        onClick = onToggleLoop,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("deck_loop_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Repeat,
                            contentDescription = "Toggle loop playback",
                            tint = if (playback.isLooping) secondaryColor else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    IconButton(
                        onClick = onExportWav,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("deck_export_wav_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = stringResource(R.string.action_export_wav),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    IconButton(
                        onClick = onShareWav,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("deck_share_wav_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.action_share_wav),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    val tenths = ((ms % 1000L) / 100L).coerceIn(0L, 9L)
    return if (min > 0) {
        String.format(Locale.US, "%d:%02d", min, sec)
    } else {
        String.format(Locale.US, "%d.%ds", sec, tenths)
    }
}
