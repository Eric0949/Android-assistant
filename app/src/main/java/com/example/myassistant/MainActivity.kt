package com.example.myassistant

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {

    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech

    private var statusText by mutableStateOf("Tap Start Conversation or say \"Maple\"")
    private var continuousMode by mutableStateOf(false)
    private var showApiDialog by mutableStateOf(false)
    private var showSafetyDialog by mutableStateOf(false)
    private var showWakeDialog by mutableStateOf(false)
    private var showAppsDialog by mutableStateOf(false)

    private var currentWakeWord by mutableStateOf("maple")
    private var currentLocale by mutableStateOf("en-PH")
    private var installedAppsList by mutableStateOf<List<Pair<String, String>>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentWakeWord = ConversationManager.getWakeWord(this)
        currentLocale = ConversationManager.getLocale(this)
        installedAppsList = AppIntents.listInstalledApps(this)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(
            perms.toTypedArray()
        )

        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("MyAndroidAssistant", style = MaterialTheme.typography.headlineSmall)
                        Text(
                            text = "Wake word: \"$currentWakeWord\" | Accent: $currentLocale",
                            style = MaterialTheme.typography.labelLarge
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = statusText,
                                modifier = Modifier.padding(16.dp),
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }

                        Button(
                            onClick = {
                                continuousMode = true
                                startListening()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (continuousMode) "Listening (Hands-Free)..."
                                else "Start Hands-Free Conversation"
                            )
                        }

                        OutlinedButton(
                            onClick = { toggleFloatingBubble() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Start Floating Wake-Word Bubble")
                        }

                        OutlinedButton(
                            onClick = {
                                installedAppsList = AppIntents.listInstalledApps(this@MainActivity)
                                showAppsDialog = true
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("View Installed Apps (${installedAppsList.size})")
                        }

                        OutlinedButton(
                            onClick = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Enable Accessibility Service")
                        }

                        OutlinedButton(
                            onClick = { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Enable Messenger Notification Reader")
                        }

                        OutlinedButton(
                            onClick = { requestIgnoreBatteryOptimizations() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Allow Background / Screen-Off Battery")
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = { showApiDialog = true }, modifier = Modifier.weight(1f)) {
                                Text("API Settings")
                            }
                            OutlinedButton(onClick = { showWakeDialog = true }, modifier = Modifier.weight(1f)) {
                                Text("Wake Word")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(onClick = { showSafetyDialog = true }, modifier = Modifier.weight(1f)) {
                                Text("Safety Keywords")
                            }
                            OutlinedButton(
                                onClick = {
                                    val next = when (currentLocale) {
                                        "en-PH" -> "fil-PH"
                                        "fil-PH" -> "en-US"
                                        else -> "en-PH"
                                    }
                                    ConversationManager.setLocale(this@MainActivity, next)
                                    currentLocale = next
                                    statusText = "Accent switched to $next"
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Accent: $currentLocale")
                            }
                        }
                    }

                    if (showApiDialog) ApiSettingsDialog { showApiDialog = false }
                    if (showSafetyDialog) SafetyKeywordsDialog { showSafetyDialog = false }
                    if (showWakeDialog) {
                        WakeWordDialog(
                            currentWord = currentWakeWord,
                            onSave = {
                                ConversationManager.setWakeWord(this@MainActivity, it)
                                currentWakeWord = ConversationManager.getWakeWord(this@MainActivity)
                                showWakeDialog = false
                            },
                            onDismiss = { showWakeDialog = false }
                        )
                    }
                    if (showAppsDialog) {
                        InstalledAppsDialog(
                            apps = installedAppsList,
                            onDismiss = { showAppsDialog = false }
                        )
                    }
                }
            }
        }
    }

    private fun toggleFloatingBubble() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            statusText = "Allow 'Display over other apps', then tap Start Floating Bubble again."
            return
        }
        val i = Intent(this, FloatingAssistantService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        statusText = "Floating bubble started! Say \"$currentWakeWord\" anywhere."
    }

    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } else {
            statusText = "Background battery exemption already active."
        }
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLocale)
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {
                statusText = "Listening ($currentLocale)..."
            }

            override fun onResults(r: Bundle?) {
                val spoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (spoken.isBlank()) {
                    if (continuousMode) startListening()
                    return
                }
                statusText = "You: $spoken"
                val trained = ConversationManager.extractTrainedWakeWord(spoken)
                if (trained != null) {
                    ConversationManager.setWakeWord(this@MainActivity, trained)
                    currentWakeWord = ConversationManager.getWakeWord(this@MainActivity)
                    speakReply("Okay, I will activate when you say $currentWakeWord.")
                    return
                }
                if (ConversationManager.isStopPhrase(spoken)) {
                    continuousMode = false
                    LlmClient.clearHistory()
                    speakReply("Goodbye!")
                    return
                }
                lifecycleScope.launch {
                    val apps = AppIntents.listInstalledAppNames(this@MainActivity)
                    val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot()
                        ?: "Accessibility inactive."
                    val reply = LlmClient.loadFromPrefs(this@MainActivity)
                        .chatWithTools(spoken, "$screen | Installed apps: $apps") { t, a ->
                            ToolExecutor.executeTool(this@MainActivity, t, a)
                        }
                    speakReply(reply)
                }
            }

            override fun onError(e: Int) {
                if (continuousMode) startListening()
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }

    private fun speakReply(text: String) {
        statusText = text
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (continuousMode) runOnUiThread { startListening() }
            }

            @Deprecated("Deprecated")
            override fun onError(id: String?) {
                if (continuousMode) runOnUiThread { startListening() }
            }
        })
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "main_reply")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) tts.language = Locale.US
    }

    override fun onDestroy() {
        speechRecognizer.destroy()
        tts.shutdown()
        super.onDestroy()
    }
}

@Composable
fun ApiSettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("llm_prefs", android.content.Context.MODE_PRIVATE) }
    var baseUrl by remember { mutableStateOf(prefs.getString("base_url", LlmClient.DEFAULT_BASE_URL) ?: "") }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", LlmClient.DEFAULT_MODEL) ?: "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("API Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") })
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("API Key") })
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Model Name") })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                LlmClient.saveToPrefs(ctx, baseUrl, apiKey, model)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun WakeWordDialog(currentWord: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var word by remember { mutableStateOf(currentWord) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Activation Wake Word") },
        text = {
            OutlinedTextField(value = word, onValueChange = { word = it }, label = { Text("Wake word") })
        },
        confirmButton = {
            TextButton(onClick = { if (word.isNotBlank()) onSave(word) }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun SafetyKeywordsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var keywords by remember { mutableStateOf(SafetyGuard.getKeywords(ctx).toList()) }
    var newWord by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Protected Button Keywords") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 300.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = newWord,
                        onValueChange = { newWord = it },
                        label = { Text("Add word") },
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val clean = newWord.trim().lowercase()
                        if (clean.isNotEmpty() && !keywords.contains(clean)) {
                            keywords = keywords + clean
                            SafetyGuard.saveKeywords(ctx, keywords.toSet())
                            newWord = ""
                        }
                    }) { Text("Add") }
                }
                keywords.forEach { kw ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(kw)
                        TextButton(onClick = {
                            keywords = keywords - kw
                            SafetyGuard.saveKeywords(ctx, keywords.toSet())
                        }) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            TextButton(onClick = {
                SafetyGuard.resetToDefaults(ctx)
                keywords = SafetyGuard.getKeywords(ctx).toList()
            }) { Text("Reset") }
        }
    )
}

@Composable
fun InstalledAppsDialog(apps: List<Pair<String, String>>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Installed Apps (${apps.size})") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                apps.forEach { (label, pkg) ->
                    Text(
                        text = "$label ($pkg)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
