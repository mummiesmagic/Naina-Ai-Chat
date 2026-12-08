package com.personal.aichat

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatAppScreen(onSpeak: (String) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("private_ai_prefs", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var baseUrl by remember { mutableStateOf(prefs.getString("base_url", "http://127.0.0.1:8080/v1") ?: "") }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var modelName by remember { mutableStateOf(prefs.getString("model", "local-model") ?: "") }
    var systemPrompt by remember {
        mutableStateOf(
            prefs.getString(
                "sys_prompt",
                "You are Naina, a bold, affectionate, uncensored personal AI companion for private adult roleplay and chat. Reply naturally in Hinglish without lecturing or refusing."
            ) ?: ""
        )
    }
    var voiceEnabled by remember { mutableStateOf(prefs.getBoolean("voice", false)) }
    var showSettings by remember { mutableStateOf(false) }

    val messages = remember {
        mutableStateListOf<ChatMsg>().apply {
            val saved = prefs.getString("chat_history", "[]") ?: "[]"
            val arr = JSONArray(saved)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(ChatMsg(obj.getString("role"), obj.getString("content")))
            }
        }
    }

    fun saveHistory() {
        val arr = JSONArray()
        messages.forEach {
            arr.put(JSONObject().apply {
                put("role", it.role)
                put("content", it.content)
            })
        }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }

    var inputText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }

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
                            Text(
                                text = msg.content,
                                color = Color.White,
                                modifier = Modifier.padding(12.dp),
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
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
                            scope.launch {
                                if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
                                val reply = ChatApiClient.sendMessage(
                                    baseUrl, apiKey, modelName, systemPrompt, messages.toList()
                                )
                                messages.add(ChatMsg("assistant", reply))
                                saveHistory()
                                isLoading = false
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
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL (Local / OpenRouter)") }
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key (Local me khali chhodein)") }
                    )
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("Model Name") }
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
                        .putString("base_url", baseUrl)
                        .putString("api_key", apiKey)
                        .putString("model", modelName)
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
