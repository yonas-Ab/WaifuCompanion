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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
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
import com.sae.network.AssistantTurnState
import com.sae.network.PendingTranscript
import com.sae.network.SaeCoreConfig
import com.sae.network.SaeCoreConnectionState
import com.sae.speech.controller.SpeechController
import com.sae.speech.controller.SpeechSessionState

/**
 * Reusable Hold-to-Talk bar decoupled from WebView.
 * Can be docked above the bottom navigation bar or embedded inside the floating overlay later.
 */
@Composable
fun HoldToTalkPanel(
    speechController: SpeechController,
    saeCoreState: SaeCoreConnectionState,
    assistantTurn: AssistantTurnState,
    pendingTranscript: PendingTranscript?,
    saeCoreConfig: SaeCoreConfig,
    onSendFinalTranscript: (turnId: String, text: String, config: SaeCoreConfig) -> Unit,
    onRetryPending: () -> Unit,
    onDiscardPending: () -> Unit,
    onCancelAssistantTurn: () -> Unit,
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
    val isFinalizing = speechState is SpeechSessionState.Finalizing

    val buttonContainerColor by animateColorAsState(
        targetValue = when {
            dragCancelling -> MaterialTheme.colorScheme.error
            isRecording -> MaterialTheme.colorScheme.errorContainer
            isInitializing || isFinalizing -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.primaryContainer
        },
        label = "micButtonColor"
    )

    val buttonContentColor by animateColorAsState(
        targetValue = when {
            dragCancelling -> MaterialTheme.colorScheme.onError
            isRecording -> MaterialTheme.colorScheme.onErrorContainer
            isInitializing || isFinalizing -> MaterialTheme.colorScheme.onTertiaryContainer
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
            // Live partial transcript, streaming reply, error, or unsent transcript recovery card
            val partialText = when (val st = speechState) {
                is SpeechSessionState.Recording -> st.partialText
                is SpeechSessionState.Finalizing -> st.partialText
                else -> ""
            }

            AnimatedVisibility(
                visible = isRecording ||
                    isFinalizing ||
                    assistantTurn.isStreaming ||
                    assistantTurn.assistantText.isNotBlank() ||
                    speechState is SpeechSessionState.Error ||
                    pendingTranscript != null ||
                    permissionDeniedNotice
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (speechState is SpeechSessionState.Error || pendingTranscript != null || permissionDeniedNotice) {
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
                            pendingTranscript != null -> {
                                Text(
                                    text = "Transcript saved locally (SaeCore offline): \"${pendingTranscript.text}\"",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = onRetryPending,
                                        modifier = Modifier.testTag("retry_send_transcript_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Retry Send")
                                    }
                                    TextButton(onClick = onDiscardPending) {
                                        Text("Discard")
                                    }
                                }
                            }
                            isRecording -> {
                                Text(
                                    text = if (dragCancelling) {
                                        "Release to cancel recording"
                                    } else if (partialText.isBlank()) {
                                        "Listening (local STT)... Slide left to cancel"
                                    } else {
                                        partialText
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            isFinalizing -> {
                                Text(
                                    text = if (partialText.isBlank()) "Finalizing speech..." else partialText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            assistantTurn.isStreaming || assistantTurn.assistantText.isNotBlank() -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        if (assistantTurn.userText.isNotBlank()) {
                                            Text(
                                                text = "You: ${assistantTurn.userText}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = assistantTurn.assistantText.ifBlank { "SaeCore is thinking..." },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (assistantTurn.isStreaming) {
                                        IconButton(
                                            onClick = onCancelAssistantTurn,
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Cancel SaeCore response",
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Main Hold-to-Talk control row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val saeCoreBadgeColor = when (saeCoreState) {
                    is SaeCoreConnectionState.Connected -> MaterialTheme.colorScheme.primary
                    is SaeCoreConnectionState.Connecting,
                    is SaeCoreConnectionState.Reconnecting -> MaterialTheme.colorScheme.tertiary
                    else -> MaterialTheme.colorScheme.outline
                }

                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(saeCoreBadgeColor)
                )

                val buttonLabel = when {
                    dragCancelling -> "Release to Cancel"
                    isInitializing -> "Preparing STT..."
                    isRecording -> "Listening... Release to Send"
                    isFinalizing -> "Processing..."
                    assistantTurn.isStreaming -> "SaeCore Responding..."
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
                        .pointerInput(speechState) {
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
                                speechController.beginHoldToTalk()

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
                                    speechController.finishHoldToTalk { turnId, finalText ->
                                        onSendFinalTranscript(turnId, finalText, saeCoreConfig)
                                    }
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

                if (isRecording || isInitializing) {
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
