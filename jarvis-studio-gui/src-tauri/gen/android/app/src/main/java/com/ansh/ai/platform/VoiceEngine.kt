package com.ansh.ai.platform

import android.content.Context
import com.ansh.ai.data.models.GeminiVoice
import com.ansh.ai.data.models.SpeechLanguage
import com.ansh.ai.data.models.VoiceSnapshot
import com.ansh.ai.platform.voice.VoiceSessionManager
import kotlinx.coroutines.flow.StateFlow

/**
 * Compatibility facade over the modular low-latency voice pipeline in `com.ansh.ai.platform.voice`:
 * `AudioCaptureEngine` (VAD) → `BargeInController` → `SpeechRecognitionEngine` (STT)
 * → `StreamingResponseEngine` (LLM stream + tools) → `StreamingTtsEngine` (24 kHz output)
 * managed by `VoiceSessionManager` with `AudioFocusController`, background foreground service,
 * smooth Dynamic Island sync & session recovery.
 */
class VoiceEngine(
    context: Context,
    geminiKeyProvider: () -> String?,
    geminiVoiceProvider: () -> GeminiVoice,
    whisperModeProvider: () -> Boolean = { false },
    systemPromptProvider: () -> String,
    onTurnTranscript: (userText: String, assistantText: String) -> Unit,
    onToolCall: (suspend (toolId: String, value: Int, query: String, hour: Int, minute: Int) -> Pair<Boolean, String>)? = null,
    onSessionStateChanged: ((active: Boolean, isMicSession: Boolean) -> Unit)? = null,
    onOverlayUpdate: ((visible: Boolean, active: Boolean, expanded: Boolean, status: String, title: String, body: String) -> Unit)? = null,
) {
    private val manager = VoiceSessionManager(
        context = context,
        geminiKeyProvider = geminiKeyProvider,
        geminiVoiceProvider = geminiVoiceProvider,
        whisperModeProvider = whisperModeProvider,
        systemPromptProvider = systemPromptProvider,
        onTurnTranscript = onTurnTranscript,
        onToolCall = onToolCall,
        onSessionStateChanged = onSessionStateChanged,
        onOverlayUpdate = onOverlayUpdate,
    )

    val snapshot: StateFlow<VoiceSnapshot> = manager.snapshot

    fun startLiveSession(
        language: SpeechLanguage,
        streamMic: Boolean = true,
        initialPrompt: String? = null,
    ) = manager.startLiveSession(language, streamMic, initialPrompt)

    fun isLiveReady(): Boolean = manager.isLiveReady()

    fun sendRealtimeImageFrame(jpegBytes: ByteArray): Boolean = manager.sendRealtimeImageFrame(jpegBytes)

    fun sendPromptWithImage(prompt: String, jpegBytes: ByteArray, language: SpeechLanguage, streamMic: Boolean = true) =
        manager.sendPromptWithImage(prompt, jpegBytes, language, streamMic)

    fun speakViaLive(text: String, language: SpeechLanguage) = manager.speakViaLive(text, language)

    fun setMuted(isMuted: Boolean) = manager.setMuted(isMuted)

    fun applyWhisperVolume(enabled: Boolean) = manager.applyWhisperVolume(enabled)

    fun stopSession(resumeWakeWord: Boolean = true) = manager.stopSession(resumeWakeWord)

    fun release() = manager.release()
}
