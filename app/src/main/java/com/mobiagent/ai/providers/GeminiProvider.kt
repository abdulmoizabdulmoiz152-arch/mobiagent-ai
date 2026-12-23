package com.mobiagent.ai.providers

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

interface AiProvider {
    val providerId: String
    suspend fun validateKey(apiKey: String): Boolean
    suspend fun generateText(apiKey: String, prompt: String): String
}

class GeminiProvider : AiProvider {
    override val providerId = "gemini"
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    override suspend fun validateKey(apiKey: String): Boolean = try {
        // Lightweight models list call; treat 2xx as valid.
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey")
            .get().build()
        client.newCall(req).execute().use { it.isSuccessful }
    } catch (e: Exception) { false }

    override suspend fun generateText(apiKey: String, prompt: String): String = try {
        val body = JSONObject().apply {
            put("contents", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("parts", org.json.JSONArray().apply { put(JSONObject().put("text", prompt)) })
                })
            })
        }.toString()
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return "Error: ${resp.code}"
            val json = JSONObject(resp.body!!.string())
            json.optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts")?.optJSONObject(0)
                ?.optString("text") ?: "No response"
        }
    } catch (e: Exception) { "Error: ${e.message}" }
}