package com.example.myassistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var llmClient: LlmClient

    private var statusText by mutableStateOf("Tap Speak or start the Floating Bubble")
    private var isProcessing by mutableStateOf(false)
    private var showApiDialog by mutableStateOf(false)
    private var showSafetyDialog by mutableStateOf(false)
    private var overlayRunning by mutableStateOf(false)

    private var baseUrl by mutableStateOf("https://api.openai.com/v1")
    private var apiKey by mutableStateOf("")
    private var modelName by mutableStateOf("gpt-4o-mini")
    private var safetyKeywords by mutableStateOf<List<String>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("assistant_prefs", Context.MODE_PRIVATE)
        baseUrl = prefs.getString("base_url", "https://api.openai.com/v1") ?: "https://api.openai.com/v1"
        apiKey = prefs.getString("api_key", "") ?: ""
        modelName = prefs.getString("model_name", "gpt-4o-mini") ?: "gpt-4o-mini"
        safetyKeywords = SafetyGuard.getKeywords(this)

        llmClient = LlmClient(baseUrl = baseUrl, apiKey = apiKey, model = modelName)
        overlayRunning = FloatingAssistantService.isRunning

        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(
            Manifest.permission.RECORD_AUDIO
        )

        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(24.dp))

                        Button(
                            onClick = { startListening() },
                            enabled = !isProcessing,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isProcessing) "Thinking..." else "Speak Now")
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Button(
                            onClick = { toggleFloatingBubble() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (overlayRunning) "Stop Floating Bubble"
                                else "Start Floating Bubble (Over Apps)"
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        OutlinedButton(
                            onClick = { showApiDialog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("API Settings")
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedButton(
                            onClick = {
                                safetyKeywords = SafetyGuard.getKeywords(this@MainActivity)
                                showSafetyDialog = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Safety Keywords (${safetyKeywords.size} protected)")
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        OutlinedButton(
                            onClick = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Enable Accessibility Service")
                        }
                    }

                    if (showApiDialog) {
                        ApiSettingsDialog(
                            initialUrl = baseUrl,
                            initialKey = apiKey,
                            initialModel = modelName,
                            onDismiss = { showApiDialog = false },
                            onSave = { newUrl, newKey, newModel ->
                                baseUrl = newUrl.trim()
                                apiKey = newKey.trim()
                                modelName = newModel.trim()

                                llmClient.baseUrl = baseUrl
                                llmClient.apiKey = apiKey
                                llmClient.model = modelName

                                prefs.edit()
                                    .putString("base_url", baseUrl)
                                    .putString("api_key", apiKey)
                                    .putString("model_name", modelName)
                                    .apply()

                                showApiDialog = false
                                statusText = "API settings saved."
                            }
                        )
                    }

                    if (showSafetyDialog) {
                        SafetyKeywordsDialog(
                            keywords = safetyKeywords,
                            onDismiss = { showSafetyDialog = false },
                            onSave = { updated ->
                                SafetyGuard.saveKeywords(this@MainActivity, updated)
                                safetyKeywords = SafetyGuard.getKeywords(this@MainActivity)
                                showSafetyDialog = false
                                statusText = "Saved ${safetyKeywords.size} protected keywords."
                            },
                            onReset = {
                                safetyKeywords = SafetyGuard.resetToDefaults(this@MainActivity)
                                statusText = "Reset safety keywords to defaults."
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        overlayRunning = FloatingAssistantService.isRunning
    }

    private fun toggleFloatingBubble() {
        if (!Settings.canDrawOverlays(this)) {
            statusText = "Allow 'Display over other apps' first."
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        val serviceIntent = Intent(this, FloatingAssistantService::class.java)
        if (FloatingAssistantService.isRunning) {
            stopService(serviceIntent)
            overlayRunning = false
            statusText = "Floating bubble stopped."
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            overlayRunning = true
            statusText = "Floating bubble started! Open Maps, Messenger, or TikTok."
        }
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
        }

        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                statusText = "Listening..."
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    statusText = "You: $spoken"
                    handleCommandWithLlm(spoken)
                }
            }

            override fun onError(error: Int) {
                statusText = "Speech error code: $error"
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        speechRecognizer.startListening(intent)
    }

    private fun handleCommandWithLlm(prompt: String) {
        isProcessing = true
        lifecycleScope.launch {
            try {
                val snapshot = AssistantAccessibilityService.instance?.dumpScreenSnapshot().orEmpty()
                val reply = llmClient.chatWithTools(
                    userPrompt = prompt,
                    initialScreenSnapshot = snapshot
                ) { toolCall ->
                    ToolExecutor.execute(this@MainActivity, toolCall)
                }
                respond(reply)
            } catch (e: Exception) {
                respond("Error: ${e.message ?: "Request failed"}")
            } finally {
                isProcessing = false
            }
        }
    }

    private fun respond(reply: String) {
        statusText = reply
        tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "assistant_reply")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
        }
    }

    override fun onDestroy() {
        speechRecognizer.destroy()
        tts.shutdown()
        super.onDestroy()
    }
}

@Composable
fun ApiSettingsDialog(
    initialUrl: String,
    initialKey: String,
    initialModel: String,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var url by remember { mutableStateOf(initialUrl) }
    var key by remember { mutableStateOf(initialKey) }
    var model by remember { mutableStateOf(initialModel) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("LLM Endpoint Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Base URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Model Name") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(url, key, model) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun SafetyKeywordsDialog(
    keywords: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
    onReset: () -> Unit
) {
    var currentList by remember(keywords) { mutableStateOf(keywords) }
    var newWord by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Protected Button Keywords") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Tapping any button matching these words triggers a confirmation popup:",
                    style = MaterialTheme.typography.bodySmall
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newWord,
                        onValueChange = { newWord = it },
                        label = { Text("Add keyword") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val cleaned = newWord.trim().lowercase()
                            if (cleaned.isNotEmpty() && !currentList.contains(cleaned)) {
                                currentList = currentList + cleaned
                            }
                            newWord = ""
                        }
                    ) {
                        Text("Add")
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(currentList) { word ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(text = word, style = MaterialTheme.typography.bodyMedium)
                            TextButton(
                                onClick = { currentList = currentList.filterNot { it == word } }
                            ) {
                                Text("Remove")
                            }
                        }
                    }
                }

                TextButton(
                    onClick = {
                        onReset()
                        currentList = SafetyGuard.defaultKeywords
                    }
                ) {
                    Text("Reset to Defaults")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(currentList) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
