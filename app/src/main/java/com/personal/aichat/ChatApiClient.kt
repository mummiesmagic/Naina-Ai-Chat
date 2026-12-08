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
        provider: String,
        userPrompt: String,
        hordeApiKey: String,
        veniceApiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val fullPrompt = "masterpiece, best quality, photorealistic, 8k raw photo, 24 year old gorgeous Indian woman Naina, long dark wavy hair, expressive eyes, natural skin texture, $userPrompt"

        if (provider == "venice") {
            generateWithVenice(fullPrompt, veniceApiKey)
        } else {
            generateWithStableHorde(fullPrompt, hordeApiKey)
        }
    }

    private fun generateWithVenice(
        fullPrompt: String,
        veniceApiKey: String
    ): Result<String> {
        return try {
            val key = veniceApiKey.trim()
            if (key.isEmpty()) {
                return Result.failure(Exception("Venice AI API Key khali hai! Settings me key dalein ya Stable Horde chunein."))
            }

            val payload = JSONObject().apply {
                put("model", "lustify-sdxl")
                put("prompt", fullPrompt)
                put("negative_prompt", "blurry, lowres, deformed, ugly, cartoon, anime, watermark, censored")
                put("width", 768)
                put("height", 1024)
                put("steps", 25)
                put("safe_mode", false)
                put("hide_watermark", true)
            }

            val req = Request.Builder()
                .url("https://api.venice.ai/api/v1/image/generate")
                .addHeader("Authorization", "Bearer $key")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string() ?: return Result.failure(Exception("Empty response from Venice AI"))
                if (!res.isSuccessful) return Result.failure(Exception("Venice API (${res.code}): $raw"))
                val json = JSONObject(raw)
                val images = json.optJSONArray("images")
                if (images != null && images.length() > 0) {
                    val imgData = images.getString(0)
                    val formatted = if (imgData.startsWith("http") || imgData.startsWith("data:")) {
                        imgData
                    } else {
                        "data:image/png;base64,$imgData"
                    }
                    Result.success(formatted)
                } else {
                    Result.failure(Exception("Venice AI returned no image"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun generateWithStableHorde(
        fullPrompt: String,
        hordeApiKey: String
    ): Result<String> {
        return try {
            val keyToUse = hordeApiKey.trim().ifEmpty { "0000000000" }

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
                val raw = res.body?.string() ?: return Result.failure(Exception("Empty response"))
                if (!res.isSuccessful) return Result.failure(Exception("Image API (${res.code}): $raw"))
                JSONObject(raw).getString("id")
            }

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
                        return Result.success(imgUrl)
                    }
                }
            }

            Result.failure(Exception("Image queue took too long. Try again!"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
