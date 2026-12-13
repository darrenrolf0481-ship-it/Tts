package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.PiperVoiceEntity
import com.example.data.local.RenderedClipEntity
import com.example.ui.PiperUiState
import com.example.ui.components.PhonemeInspectorCard
import com.example.ui.components.PiperParameterSlider
import com.example.ui.components.VoiceSelectionDropdown
import com.example.ui.components.WaveformDeck
import java.util.Locale

private data class SamplePrompt(val label: String, val text: String)

private val samplePrompts = listOf(
    SamplePrompt(
        "Home Assistant",
        "Good morning. The living room temperature is 21 degrees, and all kitchen lights are off."
    ),
    SamplePrompt(
        "Pangram",
        "The quick brown fox jumps over the lazy dog while Piper renders local neural speech."
    ),
    SamplePrompt(
        "News Brief",
        "Breaking local update: Fast neural text to speech is now running completely offline on Android."
    ),
    SamplePrompt(
        "IPA Escape",
        "Say hello to [[ ˈpaɪpɚ ]] running locally with zero cloud latency!"
    )
)

private val speechRatePresets = listOf(0.75f, 1.0f, 1.25f, 1.5f)

@Composable
fun SynthesizeScreen(
    uiState: PiperUiState,
    onTextChanged: (String) -> Unit,
    onSynthesize: () -> Unit,
    onSelectVoice: (PiperVoiceEntity) -> Unit,
    onSelectDeviceTts: () -> Unit,
    onPreviewSelectedVoice: () -> Unit,
    onSelectSpeaker: (Int) -> Unit,
    onUpdateParameters: (Float, Float, Float, Float) -> Unit,
    onResetParameters: () -> Unit,
    onOpenVoicesHub: () -> Unit,
    onPlayClip: (RenderedClipEntity) -> Unit,
    onSeekPlayback: (Float) -> Unit,
    onToggleLoop: () -> Unit,
    onShareClip: (RenderedClipEntity) -> Unit,
    onExportClip: (RenderedClipEntity) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showVitsTuning by remember { mutableStateOf(false) }

    // Convert Piper length_scale (0.5..2.0, where lower = faster) to intuitive speech rate (0.5x..2.0x, where higher = faster)
    val speechRate = (1.0f / uiState.settings.lengthScale.coerceIn(0.5f, 2.0f)).coerceIn(0.5f, 2.0f)

    val latestClip = uiState.latestClip
    val isLatestPlaying = latestClip != null &&
        uiState.playback.activeFilePath == latestClip.filePath &&
        uiState.playback.isPlaying
    val isPreviewPlaying = uiState.activePreviewFilePath != null &&
        uiState.playback.activeFilePath == uiState.activePreviewFilePath &&
        uiState.playback.isPlaying

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Compact Studio Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_piper_logo_1797182886591),
                        contentDescription = stringResource(R.string.cd_app_logo),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(R.string.studio_title),
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = stringResource(R.string.studio_subtitle),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = if (uiState.activeVoice != null) "ONNX READY" else "LOCAL",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (uiState.activeVoice != null) {
                            MaterialTheme.colorScheme.secondary
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            // MAIN TEXT-TO-SPEECH STUDIO CARD
            // Contains all 4 core controls above the fold:
            // 1) Text Input Box, 2) Voice Selection Dropdown, 3) Speech Rate Slider, 4) Play / Synthesize Button
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("main_tts_studio_card"),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    // 1. Voice Selection Dropdown + Voice Preview Button
                    VoiceSelectionDropdown(
                        activeVoice = uiState.activeVoice,
                        installedVoices = uiState.installedVoices,
                        featuredVoices = uiState.allVoices,
                        activeDownloads = uiState.activeDownloads,
                        isPreviewLoading = uiState.isPreviewingVoice,
                        isPreviewPlaying = isPreviewPlaying,
                        onPreviewVoice = onPreviewSelectedVoice,
                        onSelectVoice = onSelectVoice,
                        onSelectDeviceTts = onSelectDeviceTts,
                        onOpenVoicesHub = onOpenVoicesHub
                    )

                    // Multi-speaker quick selector when an installed multi-speaker model is chosen
                    if (uiState.availableSpeakers.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "${stringResource(R.string.param_speaker_id)} (${uiState.activeVoice?.numSpeakers ?: 1})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                uiState.availableSpeakers.forEach { speaker ->
                                    FilterChip(
                                        selected = uiState.settings.speakerId == speaker.id,
                                        onClick = { onSelectSpeaker(speaker.id) },
                                        label = { Text(speaker.label) },
                                        modifier = Modifier.testTag("speaker_chip_${speaker.id}")
                                    )
                                }
                            }
                        }
                    }

                    // 2. Text Input Box
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.text_input_label),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${uiState.inputText.length} chars",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (uiState.inputText.isNotEmpty()) {
                                    IconButton(
                                        onClick = { onTextChanged("") },
                                        modifier = Modifier
                                            .size(36.dp)
                                            .testTag("clear_script_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.action_clear),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = uiState.inputText,
                            onValueChange = onTextChanged,
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.text_input_placeholder),
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            minLines = 4,
                            maxLines = 8,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                                focusedContainerColor = MaterialTheme.colorScheme.background,
                                unfocusedContainerColor = MaterialTheme.colorScheme.background
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("script_text_input")
                        )

                        // Quick sample scripts
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            samplePrompts.forEach { sample ->
                                AssistChip(
                                    onClick = { onTextChanged(sample.text) },
                                    label = { Text(sample.label, style = MaterialTheme.typography.labelMedium) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.AutoFixHigh,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    },
                                    modifier = Modifier.testTag("sample_prompt_${sample.label.lowercase().replace(' ', '_')}")
                                )
                            }
                        }
                    }

                    // 3. Speech Rate Slider (right inside the main Studio card)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        PiperParameterSlider(
                            title = "Speech Rate",
                            subtitle = "0.5x slower · 1.0x normal · 2.0x faster (length_scale ${String.format(Locale.US, "%.2f", uiState.settings.lengthScale)})",
                            value = speechRate,
                            valueRange = 0.50f..2.00f,
                            formattedValue = String.format(Locale.US, "%.2fx", speechRate),
                            onValueChange = { newRate ->
                                val mappedLengthScale = (1.0f / newRate.coerceIn(0.5f, 2.0f)).coerceIn(0.5f, 2.0f)
                                onUpdateParameters(
                                    mappedLengthScale,
                                    uiState.settings.noiseScale,
                                    uiState.settings.noiseW,
                                    uiState.settings.sentenceSilence
                                )
                            },
                            testTagName = "slider_speech_rate"
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            speechRatePresets.forEach { preset ->
                                val isClose = kotlin.math.abs(speechRate - preset) < 0.04f
                                FilterChip(
                                    selected = isClose,
                                    onClick = {
                                        val mappedLengthScale = (1.0f / preset).coerceIn(0.5f, 2.0f)
                                        onUpdateParameters(
                                            mappedLengthScale,
                                            uiState.settings.noiseScale,
                                            uiState.settings.noiseW,
                                            uiState.settings.sentenceSilence
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = String.format(Locale.US, "%.2gx", preset),
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    },
                                    modifier = Modifier.testTag("rate_preset_${(preset * 100).toInt()}")
                                )
                            }
                        }
                    }

                    // Inline Error Banner
                    AnimatedVisibility(visible = !uiState.errorMessage.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uiState.errorMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = onDismissError,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    // 4. Primary Play / Synthesize Action Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onSynthesize,
                            enabled = !uiState.isSynthesizing && uiState.inputText.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 15.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("synthesize_speech_button")
                        ) {
                            if (uiState.isSynthesizing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = stringResource(R.string.action_synthesizing),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Synthesize & Play",
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        }

                        if (latestClip != null) {
                            FilledTonalIconButton(
                                onClick = { onPlayClip(latestClip) },
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = if (isLatestPlaying) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant
                                    },
                                    contentColor = if (isLatestPlaying) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                ),
                                modifier = Modifier
                                    .size(54.dp)
                                    .testTag("studio_replay_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (isLatestPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(
                                        if (isLatestPlaying) R.string.action_pause else R.string.action_play
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // Latest Rendered Audio Waveform Deck
            latestClip?.let { latest ->
                WaveformDeck(
                    clip = latest,
                    playback = uiState.playback,
                    onPlayToggle = { onPlayClip(latest) },
                    onSeekFraction = onSeekPlayback,
                    onToggleLoop = onToggleLoop,
                    onShareWav = { onShareClip(latest) },
                    onExportWav = { onExportClip(latest) }
                )
            }

            // Collapsible Fine-Tune Piper VITS Parameters (noise_scale, noise_w, sentence_silence)
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Piper VITS Tuning",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = onResetParameters,
                                modifier = Modifier.testTag("reset_params_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = "Reset Piper parameters",
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Reset")
                            }
                            IconButton(
                                onClick = { showVitsTuning = !showVitsTuning },
                                modifier = Modifier.testTag("toggle_params_button")
                            ) {
                                Icon(
                                    imageVector = if (showVitsTuning) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (showVitsTuning) "Collapse tuning" else "Expand tuning"
                                )
                            }
                        }
                    }

                    AnimatedVisibility(visible = showVitsTuning) {
                        Column(
                            modifier = Modifier.padding(top = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PiperParameterSlider(
                                title = stringResource(R.string.param_noise_scale),
                                subtitle = "Generator stochastic variation & vocal inflection",
                                value = uiState.settings.noiseScale,
                                valueRange = 0.0f..1.0f,
                                formattedValue = String.format(Locale.US, "%.3f", uiState.settings.noiseScale),
                                onValueChange = {
                                    onUpdateParameters(
                                        uiState.settings.lengthScale,
                                        it,
                                        uiState.settings.noiseW,
                                        uiState.settings.sentenceSilence
                                    )
                                },
                                testTagName = "slider_noise_scale"
                            )

                            PiperParameterSlider(
                                title = stringResource(R.string.param_noise_w),
                                subtitle = "Phoneme duration & rhythmic variance",
                                value = uiState.settings.noiseW,
                                valueRange = 0.0f..1.0f,
                                formattedValue = String.format(Locale.US, "%.2f", uiState.settings.noiseW),
                                onValueChange = {
                                    onUpdateParameters(
                                        uiState.settings.lengthScale,
                                        uiState.settings.noiseScale,
                                        it,
                                        uiState.settings.sentenceSilence
                                    )
                                },
                                testTagName = "slider_noise_w"
                            )

                            PiperParameterSlider(
                                title = stringResource(R.string.param_sentence_silence),
                                subtitle = "Silence appended after each punctuated sentence",
                                value = uiState.settings.sentenceSilence,
                                valueRange = 0.0f..1.5f,
                                formattedValue = String.format(Locale.US, "%.2fs", uiState.settings.sentenceSilence),
                                onValueChange = {
                                    onUpdateParameters(
                                        uiState.settings.lengthScale,
                                        uiState.settings.noiseScale,
                                        uiState.settings.noiseW,
                                        it
                                    )
                                },
                                testTagName = "slider_sentence_silence"
                            )
                        }
                    }
                }
            }

            // Live IPA Phoneme Pipeline Inspector
            PhonemeInspectorCard(
                phonemePreview = uiState.phonemePreview,
                onInsertRawIpaExample = {
                    onTextChanged("Piper speaks [[ ˈnʊɹəl spiːtʃ ]] completely offline.")
                }
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
