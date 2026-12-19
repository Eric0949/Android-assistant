package com.example.myassistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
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
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.Locale

private val MapleTheme = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF082F49),
    secondary = Color(0xFFC084FC),
    background = Color(0xFF0B1120),
    surface = Color(0xFF172033),
    surfaceVariant = Color(0xFF22304A),
    onBackground = Color(0xFFF8FAFC),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8)
)

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private lateinit var speechRecognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech

    private val messages = ChatUiBridge.messages
    private var promptInput by mutableStateOf("")
    private var isGenerating by mutableStateOf(false)
    private var isListening by mutableStateOf(false)
    private var speakReplies by mutableStateOf(false)
    private var activeVideoUrl by mutableStateOf<String?>(null)

    private var showControlsSheet by mutableStateOf(false)
    private var showApiDialog by mutableStateOf(false)
    private var showSafetyDialog by mutableStateOf(false)
    private var showWakeDialog by mutableStateOf(false)
    private var showAppsDialog by mutableStateOf(false)
    private var showMemoryDialog by mutableStateOf(false)

    private var currentWakeWord by mutableStateOf("maple")
    private var currentLocale by mutableStateOf("en-PH")
    private var installedAppsList by mutableStateOf(emptyList<Pair<String, String>>())
    private var voiceLockEnabled by mutableStateOf(false)
    private var autoReplyEnabled by mutableStateOf(false)
    private var enrolledPitchHz by mutableFloatStateOf(0f)

    // Lifecycle & speech setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentWakeWord = ConversationManager.getWakeWord(this)
        currentLocale = ConversationManager.getLocale(this)
        installedAppsList = AppIntents.listInstalledApps(this)
        voiceLockEnabled = VoiceProfileManager.isVoiceLockEnabled(this)
        autoReplyEnabled = StyleMemoryStore.isAutoReplyEnabled(this)
        enrolledPitchHz = VoiceProfileManager.getEnrolledPitch(this)

        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(perms.toTypedArray())

        tts = TextToSpeech(this, this)
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)

        setContent {
            MaterialTheme(colorScheme = MapleTheme) {
                Surface(modifier = Modifier.fillMaxSize(), color = MapleTheme.background) {
                    val listState = rememberLazyListState()
                    LaunchedEffect(messages.size, isGenerating) {
                        if (messages.isNotEmpty()) {
                            listState.animateScrollToItem(messages.size - 1)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .imePadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MapleTheme.surface)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(if (isGenerating) MapleTheme.secondary else MapleTheme.primary)
                                )
                                Column {
                                    Text(
                                        text = "Maple",
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MapleTheme.onBackground
                                    )
                                    Text(
                                        text = "Wake: $currentWakeWord • $currentLocale",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MapleTheme.onSurfaceVariant
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilledTonalButton(
                                    onClick = { toggleFloatingBubble() },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text("Orb", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = { showControlsSheet = true },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text("Settings", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }

                        if (messages.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "Ask Maple anything",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MapleTheme.onBackground
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Search the web, generate images, find videos, or launch the Live orb.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MapleTheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(18.dp))
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StarterChip("Generate an image of a neon motorcycle at night") {
                                        submitUserPrompt(it)
                                    }
                                    StarterChip("Find YouTube videos about motorcycle maintenance") {
                                        submitUserPrompt(it)
                                    }
                                    StarterChip("Best scenic motorcycle routes in Bulacan") {
                                        submitUserPrompt(it)
                                    }
                                }
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(messages, key = { it.id }) { item ->
                                    ChatBubbleRow(
                                        item = item,
                                        onOpenLink = { card -> openWebOrVideo(card) }
                                    )
                                }
                                if (isGenerating) {
                                    item {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.padding(start = 6.dp, top = 4.dp)
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = MapleTheme.primary
                                            )
                                            Text(
                                                text = "Thinking...",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MapleTheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MapleTheme.surface)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = promptInput,
                                onValueChange = { promptInput = it },
                                placeholder = { Text("Message Maple or say generate image...") },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(24.dp),
                                maxLines = 4
                            )
                            FilledTonalButton(
                                onClick = {
                                    if (isListening) {
                                        isListening = false
                                        speechRecognizer.cancel()
                                    } else {
                                        isListening = true
                                        speakReplies = true
                                        startListening()
                                    }
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.size(46.dp)
                            ) {
                                Text(if (isListening) "..." else "Mic", style = MaterialTheme.typography.labelSmall)
                            }
                            Button(
                                onClick = {
                                    val text = promptInput.trim()
                                    if (text.isNotEmpty() && !isGenerating) {
                                        promptInput = ""
                                        speakReplies = false
                                        submitUserPrompt(text)
                                    }
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.size(46.dp)
                            ) {
                                Text("Go", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    activeVideoUrl?.let { videoUrl ->
                        AlertDialog(
                            onDismissRequest = { activeVideoUrl = null },
                            title = { Text("Video Player") },
                            text = {
                                AndroidView(
                                    factory = { ctx ->
                                        VideoView(ctx).apply {
                                            setVideoURI(Uri.parse(videoUrl))
                                            setOnPreparedListener { mp ->
                                                mp.isLooping = false
                                                start()
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(220.dp)
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = { activeVideoUrl = null }) { Text("Close") }
                            }
                        )
                    }

                    if (showControlsSheet) {
                        ControlsDialog(
                            currentWakeWord = currentWakeWord,
                            currentLocale = currentLocale,
                            voiceLockEnabled = voiceLockEnabled,
                            autoReplyEnabled = autoReplyEnabled,
                            enrolledPitchHz = enrolledPitchHz,
                            appCount = installedAppsList.size,
                            onEnrollVoice = {
                                speechRecognizer.cancel()
                                lifecycleScope.launch {
                                    val res = VoiceProfileManager.enrollOwnerVoice(this@MainActivity)
                                    voiceLockEnabled = VoiceProfileManager.isVoiceLockEnabled(this@MainActivity)
                                    enrolledPitchHz = VoiceProfileManager.getEnrolledPitch(this@MainActivity)
                                    appendAssistantMessage(res)
                                }
                            },
                            onToggleVoiceLock = {
                                val next = !voiceLockEnabled
                                VoiceProfileManager.setVoiceLockEnabled(this@MainActivity, next)
                                voiceLockEnabled = next
                            },
                            onToggleAutoReply = {
                                val next = !autoReplyEnabled
                                StyleMemoryStore.setAutoReplyEnabled(this@MainActivity, next)
                                autoReplyEnabled = next
                            },
                            onCycleLocale = {
                                val next = when (currentLocale) {
                                    "en-PH" -> "fil-PH"
                                    "fil-PH" -> "en-US"
                                    else -> "en-PH"
                                }
                                ConversationManager.setLocale(this@MainActivity, next)
                                currentLocale = next
                            },
                            onOpenApi = { showControlsSheet = false; showApiDialog = true },
                            onOpenWake = { showControlsSheet = false; showWakeDialog = true },
                            onOpenMemory = { showControlsSheet = false; showMemoryDialog = true },
                            onOpenApps = {
                                installedAppsList = AppIntents.listInstalledApps(this@MainActivity)
                                showControlsSheet = false
                                showAppsDialog = true
                            },
                            onOpenSafety = { showControlsSheet = false; showSafetyDialog = true },
                            onOpenAccessibility = {
                                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            onOpenNotifications = {
                                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                            },
                            onOpenBattery = { requestIgnoreBatteryOptimizations() },
                            onClearChat = {
                                ChatUiBridge.clear()
                                LlmClient.clearHistory()
                                showControlsSheet = false
                            },
                            onDismiss = { showControlsSheet = false }
                        )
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
                    if (showAppsDialog) InstalledAppsDialog(installedAppsList) { showAppsDialog = false }
                    if (showMemoryDialog) MemoryAndRoutinesDialog { showMemoryDialog = false }
                }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {}
                @Deprecated("Deprecated")
                override fun onError(id: String?) {}
            })
        }
    }

    override fun onDestroy() {
        speechRecognizer.destroy()
        tts.shutdown()
        super.onDestroy()
    }

    // Messaging & assistant actions

    private fun appendAssistantMessage(
        text: String,
        bitmap: Bitmap? = null,
        links: List<WebLinkCard> = emptyList()
    ) {
        ChatUiBridge.addAssistant(text, bitmap = bitmap, links = links)
        if (speakReplies && text.isNotBlank()) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "maple_chat_reply")
        }
    }

    private fun submitUserPrompt(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || isGenerating) return
        ChatUiBridge.addUser(text)
        val trained = ConversationManager.extractTrainedWakeWord(text)
        if (trained != null) {
            ConversationManager.setWakeWord(this, trained)
            currentWakeWord = ConversationManager.getWakeWord(this)
            appendAssistantMessage("Wake word updated to $currentWakeWord.")
            return
        }
        isGenerating = true
        lifecycleScope.launch {
            if (RichMediaHelper.isImageGenerationPrompt(text)) {
                val (bmp, caption) = RichMediaHelper.generateImageBitmap(this@MainActivity, text)
                isGenerating = false
                appendAssistantMessage(caption, bitmap = bmp)
            } else {
                val apps = AppIntents.listInstalledAppNames(this@MainActivity)
                val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(25)
                    ?: "Accessibility inactive."
                val reply = LlmClient.loadFromPrefs(this@MainActivity).chatWithTools(
                    this@MainActivity,
                    text,
                    "$screen | Installed apps: $apps"
                ) { t, a ->
                    ToolExecutor.executeTool(this@MainActivity, t, a)
                }
                val cards = RichMediaHelper.extractLinksFromReply(text, reply)
                isGenerating = false
                appendAssistantMessage(reply, links = cards)
            }
        }
    }

    private fun openWebOrVideo(card: WebLinkCard) {
        if (card.url.lowercase().endsWith(".mp4")) {
            activeVideoUrl = card.url
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.url)))
        } catch (ignored: Exception) {
        }
    }

    private fun toggleFloatingBubble() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            appendAssistantMessage("Enable Display over other apps, then tap Orb again.")
            return
        }
        val i = Intent(this, FloatingAssistantService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        appendAssistantMessage("Floating Live orb started. Say $currentWakeWord or tap it over any app.")
    }

    private fun requestIgnoreBatteryOptimizations() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } else {
            appendAssistantMessage("Background battery exemption is already active.")
        }
    }

    private fun startListening() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLocale)
        }
        speechRecognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onResults(r: Bundle?) {
                isListening = false
                val spoken = r?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (spoken.isNotBlank()) submitUserPrompt(spoken)
            }
            override fun onError(e: Int) { isListening = false }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        speechRecognizer.startListening(intent)
    }
}

// Chat UI components

@Composable
private fun StarterChip(text: String, onClick: (String) -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick(text) },
        shape = RoundedCornerShape(14.dp),
        color = MapleTheme.surface
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MapleTheme.onSurface
        )
    }
}

@Composable
private fun ChatBubbleRow(item: ChatMessageItem, onOpenLink: (WebLinkCard) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (item.isUser) Arrangement.End else Arrangement.Start
    ) {
        Card(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (item.isUser) 18.dp else 4.dp,
                bottomEnd = if (item.isUser) 4.dp else 18.dp
            ),
            colors = CardDefaults.cardColors(
                containerColor = if (item.isUser) Color(0xFF1D4ED8) else MapleTheme.surface
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MapleTheme.onSurface
                )
                item.imageBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.text,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(12.dp))
                    )
                }
                item.links.forEach { card ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenLink(card) },
                        shape = RoundedCornerShape(10.dp),
                        color = MapleTheme.surfaceVariant
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = card.title,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (card.isVideo) MapleTheme.secondary else MapleTheme.primary
                            )
                            Text(
                                text = if (card.isVideo) "PLAY" else "WEB",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MapleTheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

// Settings & configuration dialogs

@Composable
private fun ControlsDialog(
    currentWakeWord: String,
    currentLocale: String,
    voiceLockEnabled: Boolean,
    autoReplyEnabled: Boolean,
    enrolledPitchHz: Float,
    appCount: Int,
    onEnrollVoice: () -> Unit,
    onToggleVoiceLock: () -> Unit,
    onToggleAutoReply: () -> Unit,
    onCycleLocale: () -> Unit,
    onOpenApi: () -> Unit,
    onOpenWake: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenSafety: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenBattery: () -> Unit,
    onClearChat: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Maple Settings") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(onClick = onEnrollVoice, modifier = Modifier.fillMaxWidth()) {
                    Text(if (enrolledPitchHz > 0f) "Re-enroll Voice (${enrolledPitchHz.toInt()}Hz)" else "Enroll Owner Voice")
                }
                OutlinedButton(onClick = onToggleVoiceLock, modifier = Modifier.fillMaxWidth()) {
                    Text(if (voiceLockEnabled) "Voice Lock: ON" else "Voice Lock: OFF")
                }
                OutlinedButton(onClick = onToggleAutoReply, modifier = Modifier.fillMaxWidth()) {
                    Text(if (autoReplyEnabled) "Auto-Send Replies: ON" else "Auto-Send Replies: OFF")
                }
                OutlinedButton(onClick = onCycleLocale, modifier = Modifier.fillMaxWidth()) {
                    Text("Accent: $currentLocale")
                }
                OutlinedButton(onClick = onOpenApi, modifier = Modifier.fillMaxWidth()) {
                    Text("API Pool")
                }
                OutlinedButton(onClick = onOpenWake, modifier = Modifier.fillMaxWidth()) {
                    Text("Wake Word ($currentWakeWord)")
                }
                OutlinedButton(onClick = onOpenMemory, modifier = Modifier.fillMaxWidth()) {
                    Text("Memory & Routines")
                }
                OutlinedButton(onClick = onOpenApps, modifier = Modifier.fillMaxWidth()) {
                    Text("Installed Apps ($appCount)")
                }
                OutlinedButton(onClick = onOpenSafety, modifier = Modifier.fillMaxWidth()) {
                    Text("Protected Action Keywords")
                }
                OutlinedButton(onClick = onOpenAccessibility, modifier = Modifier.fillMaxWidth()) {
                    Text("Accessibility Screen Control")
                }
                OutlinedButton(onClick = onOpenNotifications, modifier = Modifier.fillMaxWidth()) {
                    Text("Messenger, Viber & SMS Reader")
                }
                OutlinedButton(onClick = onOpenBattery, modifier = Modifier.fillMaxWidth()) {
                    Text("Unrestricted Background Battery")
                }
                TextButton(onClick = onClearChat, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear Chat History")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
fun ApiSettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("llm_prefs", Context.MODE_PRIVATE) }
    var baseUrl by remember { mutableStateOf(prefs.getString("base_url", LlmClient.DEFAULT_BASE_URL) ?: "") }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var model by remember { mutableStateOf(prefs.getString("model", LlmClient.DEFAULT_MODEL) ?: "") }
    var bUrl by remember { mutableStateOf("") }
    var bKey by remember { mutableStateOf("") }
    var bModel by remember { mutableStateOf("") }
    var pool by remember { mutableStateOf(ApiPoolManager.getAllEndpoints(ctx)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Primary & Backup AI Pool (${pool.size})") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Primary AI", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Primary Base URL") })
                OutlinedTextField(value = apiKey, onValueChange = { apiKey = it }, label = { Text("Primary API Key") })
                OutlinedTextField(value = model, onValueChange = { model = it }, label = { Text("Primary Model") })
                Spacer(modifier = Modifier.height(6.dp))
                Text("Backup AI (Auto-Switch on 429)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(value = bUrl, onValueChange = { bUrl = it }, label = { Text("Backup Base URL") })
                OutlinedTextField(value = bKey, onValueChange = { bKey = it }, label = { Text("Backup API Key") })
                OutlinedTextField(value = bModel, onValueChange = { bModel = it }, label = { Text("Backup Model") })
                Button(
                    onClick = {
                        if (bUrl.isNotBlank() && bKey.isNotBlank() && bModel.isNotBlank()) {
                            ApiPoolManager.addBackup(ctx, bUrl, bKey, bModel)
                            pool = ApiPoolManager.getAllEndpoints(ctx)
                            bUrl = ""
                            bKey = ""
                            bModel = ""
                        }
                    },
                    colors = ButtonDefaults.buttonColors()
                ) { Text("Add Backup") }
                pool.forEachIndexed { idx, ep ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(ep.label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        if (idx > 0) {
                            TextButton(onClick = {
                                ApiPoolManager.removeBackupAt(ctx, idx - 1)
                                pool = ApiPoolManager.getAllEndpoints(ctx)
                            }) { Text("Remove") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                LlmClient.saveToPrefs(ctx, baseUrl, apiKey, model)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun WakeWordDialog(currentWord: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var word by remember { mutableStateOf(currentWord) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Activation Wake Word") },
        text = { OutlinedTextField(value = word, onValueChange = { word = it }, label = { Text("Wake word") }) },
        confirmButton = { TextButton(onClick = { if (word.isNotBlank()) onSave(word) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun SafetyKeywordsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var keywords by remember { mutableStateOf(SafetyGuard.getKeywords(ctx).toList()) }
    var newWord by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Protected Keywords") },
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
                        label = { Text("Keyword") },
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        val clean = newWord.trim().lowercase()
                        if (clean.isNotEmpty() && !keywords.contains(clean)) {
                            keywords = keywords + clean
                            SafetyGuard.saveKeywords(ctx, keywords)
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
                            SafetyGuard.saveKeywords(ctx, keywords)
                        }) { Text("Remove") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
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
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun MemoryAndRoutinesDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var facts by remember { mutableStateOf(MemoryStore.getFacts(ctx)) }
    var routines by remember { mutableStateOf(MemoryStore.getRoutines(ctx).toList()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Memory & Routines") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Facts (${facts.size})", style = MaterialTheme.typography.titleSmall)
                facts.forEach { f ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(f, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            MemoryStore.removeFact(ctx, f)
                            facts = MemoryStore.getFacts(ctx)
                        }) { Text("Forget") }
                    }
                }
                Text("Routines (${routines.size})", style = MaterialTheme.typography.titleSmall)
                routines.forEach { (trig, steps) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("$trig -> $steps", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            MemoryStore.removeRoutine(ctx, trig)
                            routines = MemoryStore.getRoutines(ctx).toList()
                        }) { Text("Delete") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
