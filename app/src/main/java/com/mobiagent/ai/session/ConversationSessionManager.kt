package com.mobiagent.ai.session

import com.mobiagent.ai.assistant.AssistantState
import com.mobiagent.ai.assistant.AssistantStateStore
import com.mobiagent.ai.audio.AudioCapturePipeline
import com.mobiagent.ai.audio.AudioPlayback
import com.mobiagent.ai.live.GeminiLiveAdapter
import com.mobiagent.ai.live.LiveConfig
import com.mobiagent.ai.live.LiveEvent
import com.mobiagent.ai.memory.MemoryRepository
import com.mobiagent.ai.security.SecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class ConversationSessionManager(
    private val context: android.content.Context,
    private val stateStore: AssistantStateStore,
    private val secretStore: SecretStore,
    private val modelIdProvider: () -> String,
    private val localeProvider: () -> String,
    private val memoryRepository: MemoryRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val adapter = GeminiLiveAdapter()
    private var capture: AudioCapturePipeline? = null
    private var playback: AudioPlayback? = null
    private var idleJob: Job? = null
    private val active = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    private var sessionHandle: String? = null
    private val transcript = StringBuilder()

    fun isActive(): Boolean = active.get()

    fun start() {
        if (active.get()) return
        active.set(true)
        stateStore.set(AssistantState.ACTIVE)
        scope.launch { connect(initial = true) }
    }

    private suspend fun connect(initial: Boolean) {
        val key = secretStore.load("gemini_key")?.reveal() ?: run {
            stateStore.set(AssistantState.ERROR)
            active.set(false)
            return
        }
        stateStore.set(if (initial) AssistantState.RECONNECTING else AssistantState.RECONNECTING)
        try {
            adapter.connect(
                LiveConfig(
                    apiKey = key,
                    modelId = modelIdProvider(),
                    languageCode = localeProvider(),
                    systemInstruction = "You are MobiAgent. Reply in the user's language. Be concise. Current conversation summary: ${transcript.toString().takeLast(1200)}",
                    sessionHandle = sessionHandle
                )
            )
        } catch (e: Exception) {
            stateStore.set(AssistantState.ERROR)
            return
        }
        scope.launch {
            adapter.events.collect { event ->
                when (event) {
                    is LiveEvent.Opened -> {
                        stateStore.set(AssistantState.LISTENING_WAKE)
                        startCapture()
                        resetIdleTimer()
                    }
                    is LiveEvent.Audio -> {
                        speaking.set(true)
                        stateStore.set(AssistantState.SPEAKING)
                        capture?.stop()
                        if (playback == null) playback = AudioPlayback(24000)
                        playback?.write(event.pcm24k)
                    }
                    is LiveEvent.TurnComplete -> {
                        speaking.set(false)
                        stateStore.set(AssistantState.LISTENING_USER)
                        playback?.stop()
                        playback = null
                        startCapture()
                        resetIdleTimer()
                    }
                    is LiveEvent.Transcription -> {
                        if (event.input) transcript.append("User: ").append(event.text).append('\n')
                        else transcript.append("Assistant: ").append(event.text).append('\n')
                    }
                    is LiveEvent.ResumptionHandle -> sessionHandle = event.handle
                    is LiveEvent.GoAway -> stateStore.set(AssistantState.RECONNECTING)
                    is LiveEvent.Closed -> {
                        if (active.get()) scope.launch { connect(initial = false) }
                    }
                    is LiveEvent.Error -> stateStore.set(AssistantState.ERROR)
                    else -> {}
                }
            }
        }
    }

    fun onWake(phrase: String) {
        if (!active.get()) return
        transcript.append("[wake: $phrase]\n")
        stateStore.set(AssistantState.LISTENING_USER)
        if (capture?.isRunning != true) startCapture()
        resetIdleTimer()
    }

    private fun startCapture() {
        if (speaking.get()) return
        val c = AudioCapturePipeline(context) { pcm ->
            if (!speaking.get() && active.get()) {
                adapter.sendAudioPcm16k(pcm)
                stateStore.set(AssistantState.LISTENING_USER)
            }
        }
        capture?.stop()
        capture = c
        c.start()
    }

    private fun resetIdleTimer() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(45_000)
            if (active.get() && !speaking.get()) {
                capture?.stop()
                adapter.close()
                stateStore.set(AssistantState.LISTENING_WAKE)
            }
        }
    }

    fun onScreenFrame(jpeg: ByteArray) {
        if (isActive()) {
            adapter.sendVideoJpeg(jpeg)
        }
    }

    fun sendText(text: String) {
        if (!active.get()) return
        transcript.append("User: $text\n")
        scope.launch { runCatching { memoryRepository?.save("context", text, "low", "chat") } }
        adapter.sendText(text)
        stateStore.set(AssistantState.THINKING)
    }

    fun stop() {
        active.set(false)
        idleJob?.cancel()
        capture?.stop()
        capture = null
        playback?.stop()
        playback = null
        adapter.close()
        stateStore.set(AssistantState.OFF)
    }
}