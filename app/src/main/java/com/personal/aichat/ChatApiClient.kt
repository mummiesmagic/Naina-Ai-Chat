package com.personal.aichat

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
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
                if (!res.isSuccessful) return@withContext "API Error (${res.code}):$raw"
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
                if (!res.isSuccessful) return Result.failure(Exception("Venice API (${res.code}):$raw"))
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
                if (!res.isSuccessful) return Result.failure(Exception("Image API (${res.code}):$raw"))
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

    private fun uploadToGradioSpace(spaceBaseUrl: String, file: File, hfToken: String): String {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("files", file.name, file.asRequestBody("image/jpeg".toMediaType()))
            .build()

        val reqBuilder = Request.Builder()
            .url("$spaceBaseUrl/gradio_api/upload")
            .post(body)
        if (hfToken.isNotBlank()) {
            reqBuilder.addHeader("Authorization", "Bearer ${hfToken.trim()}")
        }

        client.newCall(reqBuilder.build()).execute().use { res ->
            val raw = res.body?.string() ?: throw Exception("Upload empty")
            if (!res.isSuccessful) throw Exception("Upload (${res.code}):$raw")
            return JSONArray(raw).getString(0)
        }
    }

    suspend fun swapFaceWithHuggingFace(
        generatedImageSource: String,
        referenceFaceFile: File,
        cacheDir: File,
        hfToken: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val tempTarget = File(cacheDir, "temp_target_${System.currentTimeMillis()}.jpg")
        try {
            // Save generated image to temp file
            if (generatedImageSource.startsWith("data:image")) {
                val b64 = generatedImageSource.substringAfter(",")
                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                tempTarget.writeBytes(bytes)
            } else {
                URL(generatedImageSource).openStream().use { input ->
                    tempTarget.outputStream().use { output -> input.copyTo(output) }
                }
            }

            val spaceUrl = "https://tonyassi-face-swap.hf.space"
            val srcServerPath = uploadToGradioSpace(spaceUrl, referenceFaceFile, hfToken)
            val dstServerPath = uploadToGradioSpace(spaceUrl, tempTarget, hfToken)

            val dataArray = JSONArray().apply {
                put(JSONObject().apply {
                    put("path", srcServerPath)
                    put("meta", JSONObject().apply { put("_type", "gradio.FileData") })
                })
                put(JSONObject().apply {
                    put("path", dstServerPath)
                    put("meta", JSONObject().apply { put("_type", "gradio.FileData") })
                })
            }

            val callPayload = JSONObject().apply { put("data", dataArray) }
            val callBuilder = Request.Builder()
                .url("$spaceUrl/gradio_api/call/swap_faces")
                .post(callPayload.toString().toRequestBody("application/json".toMediaType()))
            if (hfToken.isNotBlank()) {
                callBuilder.addHeader("Authorization", "Bearer ${hfToken.trim()}")
            }

            val eventId = client.newCall(callBuilder.build()).execute().use { res ->
                val raw = res.body?.string() ?: return@withContext Result.failure(Exception("HF call empty"))
                if (!res.isSuccessful) return@withContext Result.failure(Exception("HF Space (${res.code}):$raw"))
                JSONObject(raw).getString("event_id")
            }

            val sseBuilder = Request.Builder()
                .url("$spaceUrl/gradio_api/call/swap_faces/$eventId")
                .get()
            if (hfToken.isNotBlank()) {
                sseBuilder.addHeader("Authorization", "Bearer ${hfToken.trim()}")
            }

            client.newCall(sseBuilder.build()).execute().use { res ->
                val sseText = res.body?.string() ?: return@withContext Result.failure(Exception("HF stream empty"))
                val lines = sseText.lines()
                for (i in lines.indices) {
                    if (lines[i].startsWith("event: complete") && i + 1 < lines.size) {
                        val dataLine = lines[i + 1].removePrefix("data:").trim()
                        val outArr = JSONArray(dataLine)
                        val fileObj = outArr.getJSONObject(0)
                        val resultUrl = fileObj.optString("url", "").ifEmpty {
                            val p = fileObj.optString("path", "")
                            if (p.isNotEmpty()) "$spaceUrl/gradio_api/file=$p" else ""
                        }
                        if (resultUrl.isNotEmpty()) {
                            return@withContext Result.success(resultUrl)
                        }
                    } else if (lines[i].startsWith("event: error")) {
                        return@withContext Result.failure(Exception("HF Space busy/error"))
                    }
                }
                Result.failure(Exception("HF Space timeout"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (tempTarget.exists()) tempTarget.delete()
        }
    }
}
