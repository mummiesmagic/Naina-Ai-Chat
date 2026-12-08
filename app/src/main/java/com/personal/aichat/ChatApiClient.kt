package com.personal.aichat

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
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
        // Matched to reference girl's dusky skin, oval face, and long wavy dark hair
        val fullPrompt = "masterpiece, best quality, photorealistic, 8k raw photo, 24 year old dusky wheatish Indian woman, oval face, thick arched eyebrows, large expressive dark brown eyes, full lips, long voluminous wavy dark brown-black hair parted to the side, natural skin texture, $userPrompt"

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
                put("post_processing", JSONArray().apply { put("GFPGAN") })
            }

            val payload = JSONObject().apply {
                put("prompt", "$fullPrompt ### ugly, deformed face, bad eyes, blurry, cartoon, 3d render, censored")
                put("params", params)
                put("nsfw", true)
                put("censor_nsfw", false)
                put("r2", true)
                put("models", JSONArray().apply {
                    put("ICBINP - I Can't Believe It's Not Photography")
                    put("AbsoluteReality")
                    put("CyberRealistic")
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

    suspend fun swapFaceWithReference(
        generatedImageSource: String,
        referenceFaceFile: File,
        faceSwapApiKey: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val key = faceSwapApiKey.trim()
            if (key.isEmpty()) {
                return@withContext Result.failure(Exception("Face Swap API key missing"))
            }

            // Convert reference face file to base64
            val refBytes = referenceFaceFile.readBytes()
            val refBase64 = Base64.encodeToString(refBytes, Base64.NO_WRAP)

            // Convert generated image (URL or data URI) to raw base64
            val targetBase64 = if (generatedImageSource.startsWith("data:image")) {
                generatedImageSource.substringAfter(",")
            } else {
                val bytes = URL(generatedImageSource).openStream().use { it.readBytes() }
                Base64.encodeToString(bytes, Base64.NO_WRAP)
            }

            // Segmind Uncensored FaceSwap v2 API
            val payload = JSONObject().apply {
                put("source_img", refBase64)
                put("target_img", targetBase64)
                put("input_faces_index", 0)
                put("source_faces_index", 0)
                put("face_restore", "codeformer-v0.1.0.pth")
                put("interpolation", "Bilinear")
                put("detection_face_order", "large-small")
                put("facedetection", "retinaface_resnet50")
                put("detect_gender_input", "no")
                put("detect_gender_source", "no")
                put("face_restore_weight", 0.75)
                put("image_format", "jpeg")
                put("image_quality", 95)
                put("base64", true)
            }

            val req = Request.Builder()
                .url("https://api.segmind.com/v1/faceswap-v2")
                .addHeader("x-api-key", key)
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { res ->
                val raw = res.body?.string() ?: return@withContext Result.failure(Exception("Empty face-swap response"))
                if (!res.isSuccessful) return@withContext Result.failure(Exception("FaceSwap (${res.code}): $raw"))
                val json = JSONObject(raw)
                val swappedB64 = json.optString("image", "")
                if (swappedB64.isNotEmpty()) {
                    Result.success("data:image/jpeg;base64,$swappedB64")
                } else {
                    Result.failure(Exception("FaceSwap returned empty image"))
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
