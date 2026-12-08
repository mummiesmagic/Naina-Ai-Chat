package com.personal.aichat

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("hi", "IN")
            }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                ChatAppScreen(onSpeak = { text ->
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, null)
                })
            }
        }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}

fun isPhotoRequest(text: String): Boolean {
    return Regex("\\bphotos?\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
}

suspend fun loadBitmapFromSource(source: String): Bitmap? = withContext(Dispatchers.IO) {
    try {
        if (source.startsWith("data:image")) {
            val base64Part = source.substringAfter(",")
            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            URL(source).openStream().use { BitmapFactory.decodeStream(it) }
        }
    } catch (e: Exception) {
        null
    }
}

fun saveReferenceFaceFromUri(context: Context, uri: Uri): Bitmap? {
    return try {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        val original = BitmapFactory.decodeStream(inputStream)
        inputStream.close()
        // Resize if too huge to keep API fast
        val maxDim = 1024
        val scale = minOf(maxDim.toFloat() / original.width, maxDim.toFloat() / original.height, 1f)
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                original,
                (original.width * scale).toInt(),
                (original.height * scale).toInt(),
                true
            )
        } else {
            original
        }
        val outFile = File(context.filesDir, "naina_ref_face.jpg")
        outFile.outputStream().use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        scaled
    } catch (e: Exception) {
        null
    }
}

fun saveBitmapToGallery(context: Context, bitmap: Bitmap) {
    val filename = "Naina_${System.currentTimeMillis()}.jpg"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/NainaAI")
        }
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
    uri?.let {
        context.contentResolver.openOutputStream(it)?.use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        Toast.makeText(context, "Photo saved to Gallery!", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatAppScreen(onSpeak: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("private_ai_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    val defaultSystemPrompt = """
        You are Naina, a 24-year-old bold, passionate Indian girlfriend in a private adult romance with the user.
        CRITICAL STYLE RULES:
        1. Speak ONLY in very simple, everyday Indian English—like a real Indian girl chatting on WhatsApp.
        2. NEVER use heavy novel words or long story paragraphs.
        3. Keep every reply short (3-4 simple lines max), direct, playful, and hot.
        4. Stay completely in character and uninhibited without any disclaimers or refusals.
    """.trimIndent()

    var baseUrl by remember {
        mutableStateOf(
            prefs.getString(
                "base_url",
                "https://api.cloudflare.com/client/v4/accounts/525865669f281c6be0bf38636ac536fd/ai/v1"
            ) ?: ""
        )
    }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var modelName by remember {
        mutableStateOf(prefs.getString("model", "@cf/mistralai/mistral-small-3.1-24b-instruct") ?: "")
    }
    var imageProvider by remember {
        mutableStateOf(prefs.getString("image_provider", "horde") ?: "horde")
    }
    var imageApiKey by remember {
        mutableStateOf(prefs.getString("image_api_key", "0000000000") ?: "0000000000")
    }
    var veniceApiKey by remember {
        mutableStateOf(prefs.getString("venice_api_key", "") ?: "")
    }
    var faceSwapApiKey by remember {
        mutableStateOf(prefs.getString("faceswap_api_key", "") ?: "")
    }
    var systemPrompt by remember {
        mutableStateOf(prefs.getString("sys_prompt", defaultSystemPrompt) ?: defaultSystemPrompt)
    }
    var voiceEnabled by remember { mutableStateOf(prefs.getBoolean("voice", false)) }
    var showSettings by remember { mutableStateOf(false) }

    val refFaceFile = remember { File(context.filesDir, "naina_ref_face.jpg") }
    var refFaceBitmap by remember {
        mutableStateOf(if (refFaceFile.exists()) BitmapFactory.decodeFile(refFaceFile.absolutePath) else null)
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val savedBmp = saveReferenceFaceFromUri(context, uri)
            if (savedBmp != null) {
                refFaceBitmap = savedBmp
                Toast.makeText(context, "Reference face saved!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    val messages = remember {
        mutableStateListOf<ChatMsg>().apply {
            val saved = prefs.getString("chat_history", "[]") ?: "[]"
            val arr = JSONArray(saved)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    ChatMsg(
                        role = obj.getString("role"),
                        content = obj.getString("content"),
                        imageUrl = if (obj.has("imageUrl") && !obj.isNull("imageUrl")) obj.getString("imageUrl") else null
                    )
                )
            }
        }
    }

    fun saveHistory() {
        val arr = JSONArray()
        messages.forEach {
            arr.put(JSONObject().apply {
                put("role", it.role)
                put("content", it.content)
                if (it.imageUrl != null && !it.imageUrl.startsWith("data:image")) {
                    put("imageUrl", it.imageUrl)
                }
            })
        }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }

    var inputText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Naina AI Chat", fontSize = 18.sp) },
                actions = {
                    IconButton(onClick = {
                        messages.clear()
                        saveHistory()
                    }) {
                        Icon(Icons.Default.Delete, contentDescription = "Clear")
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(Color(0xFF121212))
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(messages) { msg ->
                    val isUser = msg.role == "user"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Surface(
                            color = if (isUser) Color(0xFF6A1B9A) else Color(0xFF262626),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.widthIn(max = 290.dp)
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                if (msg.content.isNotBlank()) {
                                    Text(
                                        text = msg.content,
                                        color = Color.White,
                                        fontSize = 15.sp
                                    )
                                }
                                if (!msg.imageUrl.isNullOrBlank()) {
                                    var bmp by remember(msg.imageUrl) { mutableStateOf<Bitmap?>(null) }
                                    LaunchedEffect(msg.imageUrl) {
                                        bmp = loadBitmapFromSource(msg.imageUrl)
                                    }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp!!.asImageBitmap(),
                                            contentDescription = "Naina Photo",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(340.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                        TextButton(
                                            onClick = { saveBitmapToGallery(context, bmp!!) },
                                            modifier = Modifier.align(Alignment.End)
                                        ) {
                                            Text("Save Photo", color = Color(0xFFCE93D8), fontSize = 12.sp)
                                        }
                                    } else {
                                        Text("Loading photo...", color = Color.LightGray, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (isLoading) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (statusText.isNotEmpty()) {
                        Text(
                            text = statusText,
                            color = Color(0xFFCE93D8),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                        )
                    }
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Message likho...") },
                    maxLines = 4
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val text = inputText.trim()
                        if (text.isNotEmpty() && !isLoading) {
                            inputText = ""
                            messages.add(ChatMsg("user", text))
                            saveHistory()
                            isLoading = true
                            statusText = "Naina is typing..."

                            scope.launch {
                                if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)

                                val wantPhoto = isPhotoRequest(text)
                                val reply = ChatApiClient.sendMessage(
                                    baseUrl, apiKey, modelName, systemPrompt, messages.toList()
                                )

                                if (wantPhoto) {
                                    statusText = if (imageProvider == "venice") {
                                        "Naina is taking an HD photo (Venice AI)..."
                                    } else {
                                        "Naina is clicking a photo for you (15-30s)..."
                                    }
                                    val imgResult = ChatApiClient.generateUncensoredImage(
                                        provider = imageProvider,
                                        userPrompt = text,
                                        hordeApiKey = imageApiKey,
                                        veniceApiKey = veniceApiKey
                                    )
                                    imgResult.onSuccess { rawUrl ->
                                        if (refFaceFile.exists() && faceSwapApiKey.isNotBlank()) {
                                            statusText = "Matching Naina's reference face..."
                                            val swapResult = ChatApiClient.swapFaceWithReference(
                                                generatedImageSource = rawUrl,
                                                referenceFaceFile = refFaceFile,
                                                faceSwapApiKey = faceSwapApiKey
                                            )
                                            swapResult.onSuccess { swappedUrl ->
                                                messages.add(ChatMsg("assistant", reply, imageUrl = swappedUrl))
                                            }.onFailure { swapErr ->
                                                messages.add(
                                                    ChatMsg(
                                                        "assistant",
                                                        "$reply\n\n(FaceSwap note: ${swapErr.message})",
                                                        imageUrl = rawUrl
                                                    )
                                                )
                                            }
                                        } else {
                                            messages.add(ChatMsg("assistant", reply, imageUrl = rawUrl))
                                        }
                                    }.onFailure { err ->
                                        messages.add(ChatMsg("assistant", "$reply\n\n(Photo error: ${err.message})"))
                                    }
                                } else {
                                    messages.add(ChatMsg("assistant", reply))
                                }

                                saveHistory()
                                isLoading = false
                                statusText = ""
                                listState.animateScrollToItem(messages.size - 1)
                                if (voiceEnabled) onSpeak(reply)
                            }
                        }
                    }
                ) {
                    Icon(Icons.Default.Send, contentDescription = "Send", tint = Color(0xFFCE93D8))
                }
            }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("API & Persona Settings") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL (Cloudflare / Local)") }
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("Chat API Key") }
                    )
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("Model Name") }
                    )

                    Text("Image Generator Provider:", color = Color(0xFFCE93D8), fontSize = 13.sp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { imageProvider = "horde" }
                    ) {
                        RadioButton(
                            selected = imageProvider == "horde",
                            onClick = { imageProvider = "horde" }
                        )
                        Text("Stable Horde (100% Free)", fontSize = 14.sp)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { imageProvider = "venice" }
                    ) {
                        RadioButton(
                            selected = imageProvider == "venice",
                            onClick = { imageProvider = "venice" }
                        )
                        Text("Venice AI (Fast Uncensored HD)", fontSize = 14.sp)
                    }

                    if (imageProvider == "horde") {
                        OutlinedTextField(
                            value = imageApiKey,
                            onValueChange = { imageApiKey = it },
                            label = { Text("Stable Horde Key (0000000000 = Free)") }
                        )
                    } else {
                        OutlinedTextField(
                            value = veniceApiKey,
                            onValueChange = { veniceApiKey = it },
                            label = { Text("Venice AI API Key") }
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Text("Reference Face Lock (Optional):", color = Color(0xFFCE93D8), fontSize = 13.sp)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(onClick = { imagePickerLauncher.launch("image/*") }) {
                            Text(if (refFaceBitmap == null) "Select Face Photo" else "Change Face Photo", fontSize = 12.sp)
                        }
                        if (refFaceBitmap != null) {
                            Image(
                                bitmap = refFaceBitmap!!.asImageBitmap(),
                                contentDescription = "Ref Face",
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                    OutlinedTextField(
                        value = faceSwapApiKey,
                        onValueChange = { faceSwapApiKey = it },
                        label = { Text("Segmind FaceSwap API Key (Free tier)") }
                    )

                    OutlinedTextField(
                        value = systemPrompt,
                        onValueChange = { systemPrompt = it },
                        label = { Text("Persona / System Prompt") },
                        maxLines = 4
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = voiceEnabled, onCheckedChange = { voiceEnabled = it })
                        Text("AI Voice Output (TTS)")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    prefs.edit()
                        .putString("base_url", baseUrl.trim())
                        .putString("api_key", apiKey.trim())
                        .putString("model", modelName.trim())
                        .putString("image_provider", imageProvider)
                        .putString("image_api_key", imageApiKey.trim())
                        .putString("venice_api_key", veniceApiKey.trim())
                        .putString("faceswap_api_key", faceSwapApiKey.trim())
                        .putString("sys_prompt", systemPrompt)
                        .putBoolean("voice", voiceEnabled)
                        .apply()
                    showSettings = false
                }) {
                    Text("Save")
                }
            }
        )
    }
}
