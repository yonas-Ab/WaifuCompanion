package com.sae.speech.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.sae.speech.api.SpeechError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-memory 16 kHz mono PCM16 audio capture helper tuned for continuous streaming STT.
 */
class AudioCaptureManager(
    private val sampleRateHz: Int = 16000
) {
    private val isCapturing = AtomicBoolean(false)
    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null

    fun hasRecordPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun start(
        context: Context,
        scope: CoroutineScope,
        onSamples: (FloatArray, Int) -> Unit,
        onError: (SpeechError) -> Unit
    ): Boolean {
        if (!hasRecordPermission(context)) {
            onError(SpeechError.PermissionDenied())
            return false
        }
        if (isCapturing.get()) {
            return true
        }

        val minBufferBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferBytes <= 0) {
            onError(SpeechError.AudioCaptureFailed("Unsupported 16 kHz mono audio format on this device."))
            return false
        }

        val bufferBytes = (minBufferBytes * 2).coerceAtLeast(3200)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
        } catch (se: SecurityException) {
            onError(SpeechError.PermissionDenied(se.localizedMessage ?: "Microphone permission denied."))
            return false
        } catch (ex: Exception) {
            onError(SpeechError.AudioCaptureFailed(ex.localizedMessage ?: "Unable to initialize AudioRecord."))
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            onError(SpeechError.AudioCaptureFailed("AudioRecord failed to initialize."))
            return false
        }

        audioRecord = recorder
        isCapturing.set(true)

        captureJob = scope.launch(Dispatchers.IO) {
            val shortBuffer = ShortArray(bufferBytes / 2)
            val floatBuffer = FloatArray(shortBuffer.size)
            try {
                recorder.startRecording()
                while (isActive && isCapturing.get()) {
                    val read = recorder.read(shortBuffer, 0, shortBuffer.size)
                    if (read > 0) {
                        for (i in 0 until read) {
                            floatBuffer[i] = shortBuffer[i] / 32768.0f
                        }
                        val chunk = if (read == floatBuffer.size) {
                            floatBuffer.copyOf()
                        } else {
                            floatBuffer.copyOf(read)
                        }
                        onSamples(chunk, sampleRateHz)
                    } else if (read < 0) {
                        onError(SpeechError.AudioCaptureFailed("Audio read failed (code $read)."))
                        break
                    }
                }
            } catch (se: SecurityException) {
                onError(SpeechError.PermissionDenied(se.localizedMessage ?: "Microphone permission revoked."))
            } catch (ex: Exception) {
                if (isCapturing.get()) {
                    onError(SpeechError.AudioCaptureFailed(ex.localizedMessage ?: "Audio capture interrupted."))
                }
            } finally {
                isCapturing.set(false)
                safeStopAndRelease(recorder)
            }
        }

        return true
    }

    fun stop() {
        isCapturing.set(false)
        captureJob?.cancel()
        captureJob = null
        audioRecord?.let { safeStopAndRelease(it) }
        audioRecord = null
    }

    private fun safeStopAndRelease(recorder: AudioRecord) {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        } catch (_: Exception) {
        }
        try {
            recorder.release()
        } catch (_: Exception) {
        }
    }
}
