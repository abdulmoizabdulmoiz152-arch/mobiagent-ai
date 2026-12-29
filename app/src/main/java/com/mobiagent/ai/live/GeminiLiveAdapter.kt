package com.mobiagent.ai.live

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

class GeminiLiveAdapter(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
) : LiveConversationProvider {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<LiveEvent>(extraBufferCapacity = 256)
    override val events: SharedFlow<LiveEvent> = _events.asSharedFlow()

    private var socket: WebSocket? = null

    override suspend fun connect(config: LiveConfig) {
        // Pass the API key in the x-goog-api-key header so it never appears in URLs or logs.
        val url = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", config.apiKey.trim())
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val setup = JSONObject()
                val setupObj = JSONObject()
                setupObj.put("model", "models/${config.modelId}")
                val genConfig = JSONObject()
                genConfig.put("responseModalities", JSONArray(config.responseModalities))
                val speech = JSONObject()
                val voice = JSONObject()
                voice.put("voiceName", config.voiceName)
                speech.put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", voice))
                if (!config.languageCode.isNullOrBlank()) speech.put("languageCode", config.languageCode)
                genConfig.put("speechConfig", speech)
                if (config.contextCompression) {
                    setupObj.put("contextWindowCompression", JSONObject().put("slidingWindow", JSONObject()))
                }
                setupObj.put("generationConfig", genConfig)
                if (config.enableInputTranscription) setupObj.put("inputAudioTranscription", JSONObject())
                if (config.enableOutputTranscription) setupObj.put("outputAudioTranscription", JSONObject())
                if (!config.systemInstruction.isNullOrBlank()) {
                    setupObj.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", config.systemInstruction))))
                }
                if (!config.sessionHandle.isNullOrBlank()) {
                    setupObj.put("sessionResumption", JSONObject().put("handle", config.sessionHandle))
                }
                setup.put("setup", setupObj)
                webSocket.send(setup.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleServerMessage(text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handleServerMessage(bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                _events.tryEmit(LiveEvent.Closed(code, reason))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _events.tryEmit(LiveEvent.Error(t.message ?: "WebSocket failure"))
            }
        })
    }

    private fun handleServerMessage(raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (json.has("setupComplete")) {
            _events.tryEmit(LiveEvent.Opened(null))
            return
        }
        val serverContent = json.optJSONObject("serverContent")
        if (serverContent != null) {
            val modelTurn = serverContent.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val inline = part.optJSONObject("inlineData")
                    if (inline != null) {
                        val b64 = inline.optString("data")
                        val pcm = runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                        if (pcm != null) _events.tryEmit(LiveEvent.Audio(pcm))
                    }
                    val txt = part.optString("text")
                    if (txt.isNotBlank()) _events.tryEmit(LiveEvent.Text(txt, true))
                }
            }
            serverContent.optString("inputTranscription").let { /* noop */ }
            val inTr = serverContent.optJSONObject("inputTranscription")?.optString("text")
            if (!inTr.isNullOrBlank()) _events.tryEmit(LiveEvent.Transcription(inTr, true))
            val outTr = serverContent.optJSONObject("outputTranscription")?.optString("text")
            if (!outTr.isNullOrBlank()) _events.tryEmit(LiveEvent.Transcription(outTr, false))
            if (serverContent.optBoolean("turnComplete", false)) {
                _events.tryEmit(LiveEvent.TurnComplete)
            }
            if (serverContent.has("goAway")) {
                val ga = serverContent.optJSONObject("goAway")
                _events.tryEmit(LiveEvent.GoAway(ga?.optLong("timeLeft", 0) ?: 0))
            }
        }
        val resumption = json.optJSONObject("sessionResumptionUpdate")
        if (resumption != null) {
            val handle = resumption.optString("newHandle")
            if (handle.isNotBlank()) _events.tryEmit(LiveEvent.ResumptionHandle(handle))
        }
        val toolCall = json.optJSONObject("toolCall")
        if (toolCall != null) {
            val calls = toolCall.optJSONArray("functionCalls")
            if (calls != null) {
                for (i in 0 until calls.length()) {
                    val fc = calls.optJSONObject(i) ?: continue
                    _events.tryEmit(
                        LiveEvent.ToolCall(
                            name = fc.optString("name"),
                            id = fc.optString("id"),
                            argsJson = fc.optJSONObject("args")?.toString() ?: "{}"
                        )
                    )
                }
            }
        }
    }

    override fun sendAudioPcm16k(pcm: ByteArray) {
        val msg = JSONObject()
        val rt = JSONObject()
        rt.put("audio", JSONObject().put("data", Base64.getEncoder().encodeToString(pcm)).put("mimeType", "audio/pcm;rate=16000"))
        msg.put("realtimeInput", rt)
        socket?.send(msg.toString())
    }

    override fun sendVideoJpeg(jpeg: ByteArray) {
        val msg = JSONObject()
        val rt = JSONObject()
        rt.put("video", JSONObject().put("data", Base64.getEncoder().encodeToString(jpeg)).put("mimeType", "image/jpeg"))
        msg.put("realtimeInput", rt)
        socket?.send(msg.toString())
    }

    override fun sendText(text: String) {
        val msg = JSONObject()
        val rt = JSONObject()
        rt.put("text", text)
        msg.put("realtimeInput", rt)
        socket?.send(msg.toString())
    }

    override fun sendAudioStreamEnd() {
        val msg = JSONObject()
        msg.put("realtimeInput", JSONObject().put("audioStreamEnd", true))
        socket?.send(msg.toString())
    }

    override fun close() {
        socket?.close(1000, "done")
        socket = null
    }
}