package com.example.myassistant

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(
            perms.toTypedArray()
        )

        if (intent?.action == Intent.ACTION_ASSIST) {
            launchAssistantConversationAndMinimize()
            return
        }

        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AssistantHomeScreen()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_ASSIST) {
            launchAssistantConversationAndMinimize()
        }
    }

    private fun launchAssistantConversationAndMinimize() {
        if (Settings.canDrawOverlays(this)) {
            val svcIntent = Intent(this, FloatingAssistantService::class.java).apply {
                action = FloatingAssistantService.ACTION_START_CONVERSATION
            }
            ContextCompat.startForegroundService(this, svcIntent)
            finish()
        }
    }
}

@Composable
fun AssistantHomeScreen() {
    val context = LocalContext.current
    var wakeWord by remember { mutableStateOf(ConversationManager.getWakeWord(context)) }
    var alwaysListening by remember { mutableStateOf(ConversationManager.isAlwaysListening(context)) }
    var speechLocale by remember { mutableStateOf(ConversationManager.getSpeechLocale(context)) }
    var showApiDialog by remember { mutableStateOf(false) }
    var showWakeDialog by remember { mutableStateOf(false) }
    var showSafetyDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "MyAndroidAssistant",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wake Word: \"$wakeWord\"", fontWeight = FontWeight.SemiBold)
                Text(
                    "Say \"Please activate when I say [name]\" anytime to teach a new wake word by voice. " +
                        "Say \"Thank you\", \"Bye\", or \"That's all\" to end a chat.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Hands-Free Wake Listening")
                    Switch(
                        checked = alwaysListening,
                        onCheckedChange = {
                            alwaysListening = it
                            ConversationManager.setAlwaysListening(context, it)
                        }
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Accent: $speechLocale")
                    TextButton(onClick = {
                        val next = when (speechLocale) {
                            "en-PH" -> "fil-PH"
                            "fil-PH" -> "en-US"
                            else -> "en-PH"
                        }
                        speechLocale = next
                        ConversationManager.setSpeechLocale(context, next)
                    }) {
                        Text("Switch Accent")
                    }
                }
            }
        }

        Button(
            onClick = {
                if (!Settings.canDrawOverlays(context)) {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                } else {
                    val svcIntent = Intent(context, FloatingAssistantService::class.java).apply {
                        action = FloatingAssistantService.ACTION_START_CONVERSATION
                    }
                    ContextCompat.startForegroundService(context, svcIntent)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Start Hands-Free Assistant & Bubble")
        }

        OutlinedButton(
            onClick = {
                val stopIntent = Intent(context, FloatingAssistantService::class.java).apply {
                    action = FloatingAssistantService.ACTION_STOP_SERVICE
                }
                context.startService(stopIntent)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Stop Background Service")
        }

        OutlinedButton(
            onClick = { showWakeDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Edit Wake Word (\"$wakeWord\")")
        }

        OutlinedButton(
            onClick = { showApiDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("API Settings")
        }

        OutlinedButton(
            onClick = { showSafetyDialog = true },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Safety Keywords (${SafetyGuard.getKeywords(context).size} protected)")
        }

        OutlinedButton(
            onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Enable Accessibility Service")
        }

        OutlinedButton(
            onClick = {
                val pm = context.getSystemService(PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
                    val intent = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    )
                    context.startActivity(intent)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Allow Background / Screen-Off Battery")
        }
    }

    if (showWakeDialog) {
        var input by remember { mutableStateOf(wakeWord) }
        AlertDialog(
            onDismissRequest = { showWakeDialog = false },
            title = { Text("Activation Wake Word") },
            text = {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Wake Word (e.g. Maple)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ConversationManager.setWakeWord(context, input)
                    wakeWord = ConversationManager.getWakeWord(context)
                    showWakeDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showWakeDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showApiDialog) {
        val prefs = context.getSharedPreferences("llm_prefs", android.content.Context.MODE_PRIVATE)
        var baseUrl by remember {
            mutableStateOf(prefs.getString("base_url", LlmClient.DEFAULT_BASE_URL) ?: LlmClient.DEFAULT_BASE_URL)
        }
        var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
        var model by remember {
            mutableStateOf(prefs.getString("model", LlmClient.DEFAULT_MODEL) ?: LlmClient.DEFAULT_MODEL)
        }

        AlertDialog(
            onDismissRequest = { showApiDialog = false },
            title = { Text("API Settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key") },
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
                TextButton(onClick = {
                    LlmClient.saveToPrefs(context, baseUrl, apiKey, model)
                    showApiDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showApiDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showSafetyDialog) {
        var keywords by remember { mutableStateOf(SafetyGuard.getKeywords(context)) }
        var newWord by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showSafetyDialog = false },
            title = { Text("Protected Button Words") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newWord,
                            onValueChange = { newWord = it },
                            label = { Text("Add word") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        Button(onClick = {
                            if (newWord.isNotBlank()) {
                                keywords = (keywords + newWord.trim().lowercase()).distinct()
                                SafetyGuard.saveKeywords(context, keywords)
                                newWord = ""
                            }
                        }) { Text("Add") }
                    }
                    Text(
                        text = keywords.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSafetyDialog = false }) { Text("Done") }
            },
            dismissButton = {
                TextButton(onClick = {
                    SafetyGuard.resetToDefaults(context)
                    keywords = SafetyGuard.getKeywords(context)
                }) { Text("Reset") }
            }
        )
    }
}
