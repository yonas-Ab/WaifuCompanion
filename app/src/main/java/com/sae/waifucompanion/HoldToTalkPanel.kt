package com.sae.waifucompanion

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.sae.speech.controller.SpeechController
import com.sae.speech.controller.SpeechSessionState

/**
 * Reusable Hold-to-Talk bar that streams live partial previews (`window.saePreviewSTT`)
 * and submits finalized speech chunks directly into the loaded Sae WebView.
 */
@Composable
fun HoldToTalkPanel(
    speechController: SpeechController,
    isWebViewReady: Boolean,
    onPartialTranscript: (String) -> Unit,
    onSendFinalTranscript: (turnId: String, text: String) -> Unit,
    onOpenSpeechSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val cancelThresholdPx = with(density) { 72.dp.toPx() }

    val speechState by speechController.sessionState.collectAsState()
    val modelState by speechController.modelManager.state.collectAsState()
    val selectedEngineId by speechController.selectedEngineId.collectAsState()
    val activeFactory = remember(selectedEngineId) {
        speechController.registry.getById(selectedEngineId) ?: speechController.registry.defaultFactory()
    }
    var permissionDeniedNotice by remember { mutableStateOf(false) }
    var dragCancelling by remember { mutableStateOf(false) }
    val currentOnPartial by rememberUpdatedState(onPartialTranscript)
    val currentOnFinal by rememberUpdatedState(onSendFinalTranscript)

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionDeniedNotice = !granted
        if (granted) {
            speechController.clearError()
        }
    }

    val isRecording = speechState is SpeechSessionState.Recording
    val isInitializing = speechState is SpeechSessionState.Initializing
    val isPausedForAudio = speechState is SpeechSessionState.PausedForAudio
    val isFinalizing = speechState is SpeechSessionState.Finalizing

    val buttonContainerColor by animateColorAsState(
        targetValue = when {
            dragCancelling -> MaterialTheme.colorScheme.error
            isRecording -> MaterialTheme.colorScheme.errorContainer
            isPausedForAudio || isInitializing || isFinalizing -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.primaryContainer
        },
        label = "micButtonColor"
    )

    val buttonContentColor by animateColorAsState(
        targetValue = when {
            dragCancelling -> MaterialTheme.colorScheme.onError
            isRecording -> MaterialTheme.colorScheme.onErrorContainer
            isPausedForAudio || isInitializing || isFinalizing -> MaterialTheme.colorScheme.onTertiaryContainer
            else -> MaterialTheme.colorScheme.onPrimaryContainer
        },
        label = "micContentColor"
    )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val partialText = when (val st = speechState) {
                is SpeechSessionState.Recording -> st.partialText
                is SpeechSessionState.Finalizing -> st.partialText
                else -> ""
            }

            AnimatedVisibility(
                visible = isRecording ||
                    isPausedForAudio ||
                    isFinalizing ||
                    speechState is SpeechSessionState.Error ||
                    permissionDeniedNotice
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (speechState is SpeechSessionState.Error || permissionDeniedNotice) {
                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        when {
                            permissionDeniedNotice -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Microphone permission is needed to use Hold-to-Talk.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                                    ) {
                                        Text("Allow")
                                    }
                                }
                            }
                            speechState is SpeechSessionState.Error -> {
                                val err = speechState as SpeechSessionState.Error
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = AppIcons.ErrorOutline,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = err.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Row {
                                        if (err.message.contains("model", ignoreCase = true) ||
                                            err.message.contains("Sherpa", ignoreCase = true)
                                        ) {
                                            TextButton(onClick = onOpenSpeechSettings) {
                                                Text("Models")
                                            }
                                        }
                                        IconButton(
                                            onClick = { speechController.clearError() },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Dismiss speech error",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            isPausedForAudio -> {
                                Text(
                                    text = "Mic paused while Sae is speaking to prevent echo...",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            isRecording -> {
                                Text(
                                    text = if (dragCancelling) {
                                        "Release to cancel recording"
                                    } else if (partialText.isBlank()) {
                                        "Listening... Pause briefly to send a chunk, or slide left to cancel"
                                    } else {
                                        partialText
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            isFinalizing -> {
                                Text(
                                    text = if (partialText.isBlank()) "Sending speech..." else partialText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            if (isWebViewReady) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.outline
                            }
                        )
                )

                val buttonLabel = when {
                    dragCancelling -> "Release to Cancel"
                    isInitializing -> "Preparing STT..."
                    isPausedForAudio -> "Paused (Audio Playing)..."
                    isRecording -> "Listening... Release to Send"
                    isFinalizing -> "Sending..."
                    activeFactory.capabilities.requiresLocalModel && modelState.activeModelId == null ->
                        "Hold to Talk (No Model)"
                    else -> "Hold to Talk"
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(buttonContainerColor)
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val hasPerm = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasPerm) {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                    return@awaitEachGesture
                                }

                                dragCancelling = false
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                speechController.beginHoldToTalk(
                                    onPartialPreview = { partial -> currentOnPartial(partial) },
                                    onChunkFinalized = { id, text -> currentOnFinal(id, text) }
                                )

                                var cancelledByGesture = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        break
                                    }
                                    val dx = change.position.x - down.position.x
                                    val dy = change.position.y - down.position.y
                                    val shouldCancel = dx < -cancelThresholdPx || dy < -cancelThresholdPx
                                    if (shouldCancel != dragCancelling) {
                                        dragCancelling = shouldCancel
                                    }
                                    cancelledByGesture = shouldCancel
                                }

                                dragCancelling = false
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (cancelledByGesture) {
                                    speechController.cancelHoldToTalk()
                                } else {
                                    speechController.finishHoldToTalk(
                                        onFinalized = { id, text -> currentOnFinal(id, text) }
                                    )
                                }
                            }
                        }
                        .testTag("hold_to_talk_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    ) {
                        when {
                            isInitializing || isFinalizing -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = buttonContentColor
                                )
                            }
                            isRecording -> {
                                Icon(
                                    imageVector = AppIcons.GraphicEq,
                                    contentDescription = "Recording active",
                                    tint = buttonContentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = AppIcons.Mic,
                                    contentDescription = "Hold to talk",
                                    tint = buttonContentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                        Text(
                            text = buttonLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = buttonContentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (isRecording || isInitializing || isPausedForAudio) {
                    IconButton(
                        onClick = { speechController.cancelHoldToTalk() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("cancel_stt_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel speech recording",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    IconButton(
                        onClick = onOpenSpeechSettings,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("open_speech_models_shortcut")
                    ) {
                        Icon(
                            imageVector = AppIcons.Tune,
                            contentDescription = "Configure speech engine and models",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
