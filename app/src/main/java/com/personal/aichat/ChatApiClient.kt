package com.personal.aichat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ChatMsg(
    val role: String,
    val content: String,
    val imageUrl: String? = null
)

object ChatApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    suspend fun sendMessage(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<ChatMsg>
    ): String = withContext(Dispatchers.IO) {
        try {
            val messagesArray = JSONArray()
            if (systemPrompt.isNotBlank()) {
                messagesArray.put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
            }
            history.takeLast(14).forEach { msg ->
                messagesArray.put(JSONObject().apply {
                    put("role", msg.role)
                    put("content", msg.content)
                })
            }

            val bodyJson = JSONObject().apply {
                put("model", model.trim())
                put("messages", messagesArray)
                put("temperature", 0.85)
                put("max_tokens", 512)
            }

            val endpoint = baseUrl.trim().trimEnd('/') + "/chat/completions"
            val reqBuilder = Request.Builder()
                .url(endpoint)
                .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))

            if (apiKey.isNotBlank()) {
                reqBuilder.addHeader("Authorization", "Bearer ${apiKey.trim()}")
            }

            client.newCall(reqBuilder.build()).execute().use { res ->
                val raw = res.body?.string() ?: return@withContext "Error: Empty response"
                if (!res.isSuccessful) return@withContext "API Error (${res.code}): $raw"
                val json = JSONObject(raw)
                json.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
            }
        } catch (e: Exception) {
            "Connection Error: ${e.message}"
        }
    }

    suspend fun generateUncensoredImage(
        userPrompt: String,
        hordeApiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val keyToUse = hordeApiKey.trim().ifEmpty { "0000000000" }
            val fullPrompt = "masterpiece, best quality, photorealistic, 8k raw photo, 24 year old gorgeous Indian woman Naina, long dark wavy hair, expressive eyes, natural skin texture, $userPrompt"

            val params = JSONObject().apply {
                put("sampler_name", "k_euler_a")
                put("cfg_scale", 7.0)
                put("width", 512)
                put("height", 768)
                put("steps", 25)
                put("n", 1)
            }

            val payload = JSONObject().apply {
                put("prompt", fullPrompt)
                put("params", params)
                put("nsfw", true)
                put("censor_nsfw", false)
                put("r2", true)
                put("models", JSONArray().apply {
                    put("ICBINP - I Can't Believe It's Not Photography")
                    put("Deliberate")
                    put("Realistic Vision")
                })
            }

            val submitReq = Request.Builder()
                .url("https://aihorde.net/api/v2/generate/async")
                .addHeader("apikey", keyToUse)
                .addHeader("Client-Agent", "NainaAIChat:1.0:android")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            val jobId = client.newCall(submitReq).execute().use { res ->
                val raw = res.body?.string() ?: return@withContext Result.failure(Exception("Empty response"))
                if (!res.isSuccessful) return@withContext Result.failure(Exception("Image API (${res.code}): $raw"))
                JSONObject(raw).getString("id")
            }

            // Poll up to 90 seconds for image completion
            repeat(30) {
                delay(3000)
                val checkReq = Request.Builder()
                    .url("https://aihorde.net/api/v2/generate/status/$jobId")
                    .addHeader("Client-Agent", "NainaAIChat:1.0:android")
                    .get()
                    .build()

                val statusJson = client.newCall(checkReq).execute().use { res ->
                    val raw = res.body?.string() ?: "{}"
                    JSONObject(raw)
                }

                if (statusJson.optBoolean("done", false)) {
                    val gens = statusJson.optJSONArray("generations")
                    if (gens != null && gens.length() > 0) {
                        val imgUrl = gens.getJSONObject(0).getString("img")
                        return@withContext Result.success(imgUrl)
                    }
                }
            }

            Result.failure(Exception("Image queue took too long. Try again!"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
