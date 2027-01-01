package com.example.myassistant

import android.Manifest
import android.app.AlertDialog as AndroidAlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object HudStyleStore {
    private const val PREFS = "maple_hud_prefs"
    private const val KEY_PALETTE = "hud_palette"
    private const val KEY_DISPLAY = "hud_display"

    val palettes = listOf("GOLD", "CRIMSON", "CYAN", "EMERALD")
    val displays = listOf("HEXAGRAM", "SPHERE", "RING")

    fun getPalette(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PALETTE, "GOLD")
            .orEmpty()
            .ifBlank { "GOLD" }

    fun setPalette(context: Context, palette: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PALETTE, palette)
            .apply()
    }

    fun getDisplay(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DISPLAY, "HEXAGRAM")
            .orEmpty()
            .ifBlank { "HEXAGRAM" }

    fun setDisplay(context: Context, display: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_DISPLAY, display)
            .apply()
    }

    fun composeColors(palette: String): Pair<Color, Color> = when (palette) {
        "CRIMSON" -> Color(0xFFEF4444) to Color(0xFFF59E0B)
        "CYAN" -> Color(0xFF06B6D4) to Color(0xFF60A5FA)
        "EMERALD" -> Color(0xFF10B981) to Color(0xFF84CC16)
        else -> Color(0xFFFFB81C) to Color(0xFFEA580C)
    }

    fun rgbTriples(palette: String): Pair<Triple<Int, Int, Int>, Triple<Int, Int, Int>> = when (palette) {
        "CRIMSON" -> Triple(239, 68, 68) to Triple(245, 158, 11)
        "CYAN" -> Triple(6, 182, 212) to Triple(96, 165, 250)
        "EMERALD" -> Triple(16, 185, 129) to Triple(132, 204, 22)
        else -> Triple(255, 184, 28) to Triple(234, 88, 12)
    }
}

private data class ModeUiPalette(
    val accent: Color,
    val secondary: Color,
    val background: Color,
    val surface: Color,
    val variant: Color,
    val onSurface: Color,
    val muted: Color,
    val border: Color
)

private fun modePalette(mode: MapleHudMode): ModeUiPalette = when (mode) {
    MapleHudMode.STANDARD -> ModeUiPalette(
        accent = Color(0xFF38BDF8),
        secondary = Color(0xFF6366F1),
        background = Color(0xFF04121E),
        surface = Color(0xFF0A1C2C),
        variant = Color(0xFF10283C),
        onSurface = Color(0xFFE6F4FF),
        muted = Color(0xFF8FB3CC),
        border = Color(0xFF1E4059)
    )
    MapleHudMode.STEALTH -> ModeUiPalette(
        accent = Color(0xFF10B981),
        secondary = Color(0xFF34D399),
        background = Color(0xFF03140F),
        surface = Color(0xFF072018),
        variant = Color(0xFF0C3024),
        onSurface = Color(0xFFE6FFF7),
        muted = Color(0xFF7FB8A4),
        border = Color(0xFF14503C)
    )
    MapleHudMode.SILENT -> ModeUiPalette(
        accent = Color(0xFF94A3B8),
        secondary = Color(0xFF64748B),
        background = Color(0xFF0D1015),
        surface = Color(0xFF161A21),
        variant = Color(0xFF1F252E),
        onSurface = Color(0xFFE2E8F0),
        muted = Color(0xFF7C8798),
        border = Color(0xFF2C3440)
    )
    MapleHudMode.AUTOPILOT -> ModeUiPalette(
        accent = Color(0xFFF59E0B),
        secondary = Color(0xFFFBBF24),
        background = Color(0xFF171004),
        surface = Color(0xFF231908),
        variant = Color(0xFF33250C),
        onSurface = Color(0xFFFFF4DB),
        muted = Color(0xFFC7A76A),
        border = Color(0xFF553D14)
    )
}

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var speechRecognizer: SpeechRecognizer? = null
    private lateinit var tts: TextToSpeech

    private val messages = ChatUiBridge.messages
    private var promptInput by mutableStateOf("")
    private var clipboardText by mutableStateOf("")
    private var lastDismissedClipboard by mutableStateOf("")
    private var isGenerating by mutableStateOf(false)
    private var isListening by mutableStateOf(false)
    private var speakReplies by mutableStateOf(false)
    private var activeVideoUrl by mutableStateOf<String?>(null)
    private var attachedPhoto by mutableStateOf<Bitmap?>(null)
    private var attachedDocName by mutableStateOf("")

    private var showControlsSheet by mutableStateOf(false)
    private var showPersonaDialog by mutableStateOf(false)
    private var showHudCustomDialog by mutableStateOf(false)
    private var showWebAiDialog by mutableStateOf(false)
    private var showUiAgentDialog by mutableStateOf(false)
    private var showApiDialog by mutableStateOf(false)
    private var showSafetyDialog by mutableStateOf(false)
    private var showPrivacyRulesDialog by mutableStateOf(false)
    private var showActionHistoryDialog by mutableStateOf(false)
    private var showChecklistDialog by mutableStateOf(false)
    private var showBillsDialog by mutableStateOf(false)
    private var showWakeDialog by mutableStateOf(false)
    private var showAppsDialog by mutableStateOf(false)
    private var showMemoryDialog by mutableStateOf(false)
    private var showVoiceEnrollDialog by mutableStateOf(false)
    private var voiceEnrollRunning by mutableStateOf(false)
    private var voiceEnrollResult by mutableStateOf<String?>(null)
    private var voiceEnrollNotice by mutableStateOf<String?>(null)
    private var voiceEnrollState by mutableStateOf(VoiceProfileManager.EnrollmentUiState())

    private var currentWakeWord by mutableStateOf("maple")
    private var currentLocale by mutableStateOf("en-PH")
    private var hudPalette by mutableStateOf("GOLD")
    private var hudDisplay by mutableStateOf("HEXAGRAM")
    private var stealthColor by mutableStateOf(ModeColorPreset.CRIMSON)
    private var stealthMark by mutableStateOf(ModeMark.SLASH)
    private var silentColor by mutableStateOf(ModeColorPreset.SLATE)
    private var silentMark by mutableStateOf(ModeMark.BAR)
    private var normalColor by mutableStateOf(ModeColorPreset.DEFAULT)
    private var normalMark by mutableStateOf(ModeMark.NONE)
    private var avatarStyle by mutableStateOf(MapleAvatarStyle.HOLO)
    private var voiceStyle by mutableStateOf(MapleVoiceStyle.MAN)
    private var liveHudStyle by mutableStateOf(MapleLiveHudStyle.ORB)
    private var waveConfig by mutableStateOf(HudConfig())
    private var showWaveDialog by mutableStateOf(false)
    private var liveScreenObserve by mutableStateOf(true)
    private var hideCommandPrompt by mutableStateOf(true)
    private var installedAppsList by mutableStateOf(emptyList<Pair<String, String>>())
    private var voiceLockEnabled by mutableStateOf(false)
    private var autoReplyEnabled by mutableStateOf(false)
    private var autopilotEnabled by mutableStateOf(false)
    private var quietModeEnabled by mutableStateOf(true)
    private var enrolledPitchHz by mutableFloatStateOf(0f)
    private var voiceProfileNames by mutableStateOf(emptyList<String>())

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                capturePhotoLauncher.launch(null)
            } else {
                appendAssistantMessage("Camera permission is required to take a photo.")
            }
        }

    private val capturePhotoLauncher =
        registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bmp ->
            if (bmp != null) {
                attachedPhoto = bmp
                RichMediaHelper.pendingPhotoBitmap = bmp
                ChatUiBridge.addAssistant("Photo captured. Ask me to analyze it, read its text, or edit it.", bitmap = bmp)
            }
        }

    private val pickPhotoLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                val bmp = try {
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                } catch (ignored: Exception) {
                    null
                }
                if (bmp != null) {
                    attachedPhoto = bmp
                    RichMediaHelper.pendingPhotoBitmap = bmp
                    ChatUiBridge.addAssistant("Photo attached. Ask me to analyze it, read its text, or edit it.", bitmap = bmp)
                }
            }
        }

    private val pickDocLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                val name = try {
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                } catch (ignored: Exception) {
                    null
                } ?: "document"
                val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "document" }
                val dest = java.io.File(cacheDir, "maple_input_$safe")
                val ok = try {
                    contentResolver.openInputStream(uri)?.use { input ->
                        dest.outputStream().use { output -> input.copyTo(output) }
                    }
                    true
                } catch (ignored: Exception) {
                    false
                }
                if (ok) {
                    DocumentStore.pendingPath = dest.absolutePath
                    DocumentStore.pendingName = name
                    attachedDocName = name
                    ChatUiBridge.addAssistant("Document attached: $name. Ask me to summarize it, read it, translate, or edit it.")
                } else {
                    ChatUiBridge.addAssistant("Could not open that file.")
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WebAiBridge.registerHostActivity(this)
        currentWakeWord = ConversationManager.getWakeWord(this)
        currentLocale = ConversationManager.getLocale(this)
        hudPalette = HudStyleStore.getPalette(this)
        hudDisplay = HudStyleStore.getDisplay(this)
        ModeLookStore.load(this)
        stealthColor = ModeLookStore.getStealthColor(this)
        stealthMark = ModeLookStore.getStealthMark(this)
        silentColor = ModeLookStore.getSilentColor(this)
        silentMark = ModeLookStore.getSilentMark(this)
        normalColor = ModeLookStore.getNormalColor(this)
        normalMark = ModeLookStore.getNormalMark(this)
        avatarStyle = MaplePersonaStore.getAvatar(this)
        voiceStyle = MaplePersonaStore.getVoice(this)
        liveHudStyle = MaplePersonaStore.getLiveHud(this)
        waveConfig = HudVisualizer.config(this)
        liveScreenObserve = MaplePersonaStore.isLiveObserveEnabled(this)
        hideCommandPrompt = MaplePersonaStore.isCommandPromptHidden(this)
        installedAppsList = AppIntents.listInstalledApps(this)
        voiceLockEnabled = VoiceProfileManager.isVoiceLockEnabled(this)
        autoReplyEnabled = StyleMemoryStore.isAutoReplyEnabled(this)
        autopilotEnabled = Autopilot.isEnabled(this)
        quietModeEnabled = BatteryQuietMode.isEnabled(this)
        enrolledPitchHz = VoiceProfileManager.getEnrolledPitch(this)
        voiceProfileNames = VoiceProfileManager.listVoiceProfiles(this).map { it.name }

        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}.launch(perms.toTypedArray())

        tts = TextToSpeech(this, this)
        speechRecognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (ignored: Exception) {
            null
        }

        setContent {
            // Mode-reactive theme: STANDARD sky, STEALTH emerald, SILENT slate, AUTOPILOT amber.
            var activeHudMode by remember { mutableStateOf(AIAvatar.hudMode) }
            var liveRunning by remember { mutableStateOf(FloatingAssistantService.isLiveSessionActive()) }
            var avatarConfigRev by remember { mutableStateOf(0) }
            LaunchedEffect(Unit) {
                while (true) {
                    val m = AIAvatar.hudMode
                    if (m != activeHudMode) activeHudMode = m
                    val r = FloatingAssistantService.isLiveSessionActive()
                    if (r != liveRunning) liveRunning = r
                    delay(300)
                }
            }
            val modePal = modePalette(activeHudMode)
            val primaryAccent = modePal.accent
            val secondaryAccent = modePal.secondary
            val themeColors = darkColorScheme(
                primary = primaryAccent,
                onPrimary = Color.Black,
                secondary = secondaryAccent,
                background = modePal.background,
                surface = modePal.surface,
                surfaceVariant = modePal.variant,
                onBackground = Color.White,
                onSurface = modePal.onSurface,
                onSurfaceVariant = modePal.muted,
                outline = modePal.border
            )
            MaterialTheme(colorScheme = themeColors) {
                Surface(modifier = Modifier.fillMaxSize(), color = themeColors.background) {
                    val listState = rememberLazyListState()
                    var showAttachMenu by remember { mutableStateOf(false) }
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
                                .background(themeColors.surface)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MapleReactiveAvatar(
                                    responding = isGenerating || ChatUiBridge.isResponding,
                                    size = 36.dp,
                                    style = avatarStyle,
                                    mode = activeHudMode,
                                    configRev = avatarConfigRev
                                )
                                Column {
                                    Text(
                                        text = "Maple",
                                        fontSize = 22.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = themeColors.onBackground
                                    )
                                    Text(
                                        text = "Say \"$currentWakeWord\" to start",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = themeColors.onSurfaceVariant
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilledTonalButton(
                                    onClick = { toggleFloatingHudService() },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text("HUD", style = MaterialTheme.typography.labelMedium)
                                }
                                OutlinedButton(
                                    onClick = { autopilotEnabled = Autopilot.isEnabled(this@MainActivity); showControlsSheet = true },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(50)
                                ) {
                                    Text("Settings", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        // Mode tabs: one strip for all four HUD modes.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(themeColors.surface)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                MapleHudMode.STANDARD,
                                MapleHudMode.STEALTH,
                                MapleHudMode.SILENT,
                                MapleHudMode.AUTOPILOT
                            ).forEach { mode ->
                                val active = mode == activeHudMode
                                val tabColor = modePalette(mode).accent
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(
                                            if (active) tabColor.copy(alpha = 0.22f)
                                            else Color.Transparent
                                        )
                                        .border(
                                            1.dp,
                                            if (active) tabColor else themeColors.outline.copy(alpha = 0.5f),
                                            RoundedCornerShape(12.dp)
                                        )
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.label.uppercase(),
                                        color = if (active) tabColor else themeColors.onSurfaceVariant,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                        // Autopilot HUD: no idle Start Conversation button, only a hands-free status.
                        if (activeHudMode == MapleHudMode.AUTOPILOT) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(modePal.variant)
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (liveRunning) "Hands-free autopilot is live"
                                    else "Hands-free autopilot is active",
                                    color = modePal.onSurface,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                if (liveRunning) {
                                    OutlinedButton(
                                        onClick = { FloatingAssistantService.cancelLiveSession() },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        shape = RoundedCornerShape(50)
                                    ) {
                                        Text("End Live / Cancel", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        if (messages.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                MapleReactiveAvatar(
                                    responding = isGenerating || ChatUiBridge.isResponding,
                                    size = 190.dp,
                                    style = avatarStyle,
                                    mode = activeHudMode,
                                    configRev = avatarConfigRev
                                )
                                Spacer(modifier = Modifier.height(18.dp))
                                Text(
                                    text = "What can I help you with?",
                                    fontSize = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = themeColors.onBackground
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Ask Maple to search the web, open apps, send replies, or generate media.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = themeColors.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    StarterChip("$currentWakeWord generate an image of a neon motorcycle at night", primaryAccent) {
                                        submitUserPrompt(it)
                                    }
                                    StarterChip("$currentWakeWord generate a short video of a motorcycle ride at sunrise", primaryAccent) {
                                        submitUserPrompt(it)
                                    }
                                    StarterChip("$currentWakeWord compare Honda Click 125 vs Yamaha Mio Gear vs Suzuki Burgman", primaryAccent) {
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
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                items(messages, key = { it.id }) { item ->
                                    ChatBubbleRow(
                                        item = item,
                                        primaryColor = primaryAccent,
                                        secondaryColor = secondaryAccent,
                                        onOpenLink = { card -> openWebOrVideo(card) }
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(visible = messages.isNotEmpty() && (isGenerating || ChatUiBridge.isResponding)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                MapleReactiveAvatar(
                                    responding = ChatUiBridge.isResponding || isGenerating,
                                    size = 76.dp,
                                    style = avatarStyle,
                                    mode = activeHudMode,
                                    configRev = avatarConfigRev
                                )
                            }
                        }
                        if (attachedDocName.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(themeColors.surfaceVariant)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "DOC",
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = primaryAccent
                                    )
                                    Text(
                                        text = attachedDocName,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = themeColors.onSurface,
                                        maxLines = 1
                                    )
                                }
                                TextButton(onClick = {
                                    attachedDocName = ""
                                    DocumentStore.pendingPath = null
                                    DocumentStore.pendingName = ""
                                }) {
                                    Text("Clear")
                                }
                            }
                        }
                        attachedPhoto?.let { thumb ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(themeColors.surfaceVariant)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(
                                        bitmap = thumb.asImageBitmap(),
                                        contentDescription = "Attached photo",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                    )
                                    Text(
                                        text = "Photo ready (analyze or edit)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = themeColors.onSurface
                                    )
                                }
                                TextButton(onClick = {
                                    attachedPhoto = null
                                    RichMediaHelper.pendingPhotoBitmap = null
                                }) {
                                    Text("Clear")
                                }
                            }
                        }
                        if (clipboardText.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(themeColors.surfaceVariant)
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Copied: " + clipboardText.replace("\n", " ").take(60),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = themeColors.onSurface,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    promptInput = clipboardText
                                    clipboardText = ""
                                }) { Text("Paste") }
                                if (clipboardText.contains("http", true) ||
                                    clipboardText.contains("www.", true)
                                ) {
                                    TextButton(onClick = {
                                        val clip = clipboardText
                                        clipboardText = ""
                                        submitUserPrompt("scan this link $clip")
                                    }) { Text("Check link") }
                                }
                                TextButton(onClick = {
                                    lastDismissedClipboard = clipboardText
                                    clipboardText = ""
                                }) { Text("Dismiss") }
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(themeColors.background)
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box {
                                FilledTonalButton(
                                    onClick = { showAttachMenu = true },
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.size(42.dp)
                                ) {
                                    Text("+", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                }
                                DropdownMenu(
                                    expanded = showAttachMenu,
                                    onDismissRequest = { showAttachMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Camera") },
                                        onClick = {
                                            showAttachMenu = false
                                            if (ContextCompat.checkSelfPermission(
                                                    this@MainActivity,
                                                    Manifest.permission.CAMERA
                                                ) == PackageManager.PERMISSION_GRANTED
                                            ) {
                                                capturePhotoLauncher.launch(null)
                                            } else {
                                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Photo") },
                                        onClick = {
                                            showAttachMenu = false
                                            pickPhotoLauncher.launch("image/*")
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Document") },
                                        onClick = {
                                            showAttachMenu = false
                                            pickDocLauncher.launch(
                                                arrayOf(
                                                    "application/pdf",
                                                    "text/*",
                                                    "application/msword",
                                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                                    "application/vnd.ms-excel",
                                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                                )
                                            )
                                        }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = promptInput,
                                onValueChange = { promptInput = it },
                                placeholder = { Text("Ask Maple anything...") },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(28.dp),
                                maxLines = 4
                            )
                            Button(
                                onClick = {
                                    val text = promptInput.trim()
                                    if (!isGenerating && (text.isNotEmpty() || attachedPhoto != null || attachedDocName.isNotBlank())) {
                                        promptInput = ""
                                        speakReplies = false
                                        val autoText = when {
                                            text.isNotEmpty() -> text
                                            attachedDocName.isNotBlank() -> "$currentWakeWord summarize this document."
                                            else -> "$currentWakeWord analyze this photo and read any visible text."
                                        }
                                        submitUserPrompt(autoText)
                                    }
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(0.dp),
                                modifier = Modifier.size(42.dp)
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
                                        .height(240.dp)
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
                            hudPalette = hudPalette,
                            hudDisplay = hudDisplay,
                            avatarLabel = avatarStyle.label,
                            voiceLabel = voiceStyle.label,
                            voiceLockEnabled = voiceLockEnabled,
                            autoReplyEnabled = autoReplyEnabled,
                            autopilotEnabled = autopilotEnabled,
                            enrolledPitchHz = enrolledPitchHz,
                            voiceProfileNames = voiceProfileNames,
                            appCount = installedAppsList.size,
                            onEnrollVoice = {
                                speechRecognizer?.cancel()
                                showControlsSheet = false
                                voiceEnrollResult = null
                                voiceEnrollNotice = null
                                voiceEnrollRunning = false
                                voiceEnrollState = VoiceProfileManager.EnrollmentUiState()
                                showVoiceEnrollDialog = true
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
                            onToggleAutopilot = {
                                val next = !autopilotEnabled
                                Autopilot.setEnabled(this@MainActivity, next)
                                autopilotEnabled = next
                            },
                            quietModeEnabled = quietModeEnabled,
                            onToggleQuietMode = {
                                val next = !quietModeEnabled
                                BatteryQuietMode.setEnabled(this@MainActivity, next)
                                quietModeEnabled = next
                            },
                            onOpenBills = { showControlsSheet = false; showBillsDialog = true },
                            onCycleLocale = {
                                val next = when (currentLocale) {
                                    "en-PH" -> "fil-PH"
                                    "fil-PH" -> "en-US"
                                    else -> "en-PH"
                                }
                                ConversationManager.setLocale(this@MainActivity, next)
                                currentLocale = next
                            },
                            onOpenPersona = { showControlsSheet = false; showPersonaDialog = true },
                            onOpenHudCustom = { showControlsSheet = false; showHudCustomDialog = true },
                            onOpenWaveCustom = {
                                waveConfig = HudVisualizer.config(this@MainActivity)
                                showControlsSheet = false
                                showWaveDialog = true
                            },
                            onOpenWebAi = { showControlsSheet = false; showWebAiDialog = true },
                            onOpenUiAgent = { showControlsSheet = false; showUiAgentDialog = true },
                            onOpenApi = { showControlsSheet = false; showApiDialog = true },
                            onOpenWake = { showControlsSheet = false; showWakeDialog = true },
                            onOpenMemory = { showControlsSheet = false; showMemoryDialog = true },
                            onOpenApps = {
                                installedAppsList = AppIntents.listInstalledApps(this@MainActivity)
                                showControlsSheet = false
                                showAppsDialog = true
                            },
                            onOpenSafety = { showControlsSheet = false; showSafetyDialog = true },
                            onOpenPrivacyRules = {
                                installedAppsList = AppIntents.listInstalledApps(this@MainActivity)
                                showControlsSheet = false
                                showPrivacyRulesDialog = true
                            },
                            onOpenActionHistory = { showControlsSheet = false; showActionHistoryDialog = true },
                            onOpenChecklist = { showControlsSheet = false; showChecklistDialog = true },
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
                    if (showPersonaDialog) {
                        AvatarAndVoiceDialog(
                            currentAvatar = avatarStyle,
                            currentVoice = voiceStyle,
                            currentLiveHud = liveHudStyle,
                            currentLiveObserve = liveScreenObserve,
                            onToggleLiveObserve = {
                                val next = !liveScreenObserve
                                MaplePersonaStore.setLiveObserveEnabled(this@MainActivity, next)
                                liveScreenObserve = next
                            },
                            currentHidePrompt = hideCommandPrompt,
                            onToggleHidePrompt = {
                                val next = !hideCommandPrompt
                                MaplePersonaStore.setCommandPromptHidden(this@MainActivity, next)
                                hideCommandPrompt = next
                            },
                            currentAvatarMotion = MaplePersonaStore.getAvatarMotion(this@MainActivity),
                            currentAvatarFollowMode = MaplePersonaStore.isAvatarColorFollowingMode(this@MainActivity),
                            currentAvatarAccent = MaplePersonaStore.getAvatarAccentColor(this@MainActivity),
                            currentAvatarSize = MaplePersonaStore.getAvatarSize(this@MainActivity),
                            currentAvatarRings = MaplePersonaStore.isAvatarRingsEnabled(this@MainActivity),
                            currentAvatarParticles = MaplePersonaStore.isAvatarParticlesEnabled(this@MainActivity),
                            currentVadMs = GeminiLiveClient.userVadSilenceMs(this@MainActivity),
                            onSelectAvatarMotion = { motion ->
                                MaplePersonaStore.setAvatarMotion(this@MainActivity, motion)
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onSelectAvatarColorFollow = { follow ->
                                MaplePersonaStore.setAvatarColorFollowMode(this@MainActivity, follow)
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onSelectAvatarAccent = { hex ->
                                MaplePersonaStore.setAvatarAccentColor(this@MainActivity, hex)
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onSelectAvatarSize = { sizeKey ->
                                MaplePersonaStore.setAvatarSize(this@MainActivity, sizeKey)
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onToggleAvatarRings = {
                                MaplePersonaStore.setAvatarRingsEnabled(this@MainActivity, !MaplePersonaStore.isAvatarRingsEnabled(this@MainActivity))
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onToggleAvatarParticles = {
                                MaplePersonaStore.setAvatarParticlesEnabled(this@MainActivity, !MaplePersonaStore.isAvatarParticlesEnabled(this@MainActivity))
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onSelectVadMs = { ms ->
                                GeminiLiveClient.setUserVadSilenceMs(this@MainActivity, ms)
                                avatarConfigRev++
                            },
                            onSelectAvatar = { chosen ->
                                avatarStyle = chosen
                                MaplePersonaStore.setAvatar(this@MainActivity, chosen)
                                avatarConfigRev++
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onSelectVoice = { chosen ->
                                voiceStyle = chosen
                                MaplePersonaStore.setVoice(this@MainActivity, chosen)
                                tts.setPitch(chosen.playbackPitch)
                                tts.setSpeechRate(chosen.playbackSpeed)
                            },
                            onSelectLiveHud = { chosen ->
                                liveHudStyle = chosen
                                MaplePersonaStore.setLiveHud(this@MainActivity, chosen)
                            },
                            onDismiss = { showPersonaDialog = false }
                        )
                    }
                    if (showHudCustomDialog) {
                        HudCustomizeDialog(
                            currentPalette = hudPalette,
                            currentDisplay = hudDisplay,
                            currentStealthColor = stealthColor,
                            currentStealthMark = stealthMark,
                            currentSilentColor = silentColor,
                            currentSilentMark = silentMark,
                            currentNormalColor = normalColor,
                            currentNormalMark = normalMark,
                            onSelectPalette = {
                                hudPalette = it
                                HudStyleStore.setPalette(this@MainActivity, it)
                            },
                            onSelectDisplay = {
                                hudDisplay = it
                                HudStyleStore.setDisplay(this@MainActivity, it)
                            },
                            onSelectStealthColor = {
                                stealthColor = it
                                ModeLookStore.setStealthColor(this@MainActivity, it)
                            },
                            onSelectStealthMark = {
                                stealthMark = it
                                ModeLookStore.setStealthMark(this@MainActivity, it)
                            },
                            onSelectSilentColor = {
                                silentColor = it
                                ModeLookStore.setSilentColor(this@MainActivity, it)
                            },
                            onSelectSilentMark = {
                                silentMark = it
                                ModeLookStore.setSilentMark(this@MainActivity, it)
                            },
                            onSelectNormalColor = {
                                normalColor = it
                                ModeLookStore.setNormalColor(this@MainActivity, it)
                            },
                            onSelectNormalMark = {
                                normalMark = it
                                ModeLookStore.setNormalMark(this@MainActivity, it)
                            },
                            onDismiss = { showHudCustomDialog = false }
                        )
                    }
                    if (showWaveDialog) {
                        WaveCustomizeDialog(
                            config = waveConfig,
                            onChange = { updated ->
                                waveConfig = updated
                                HudVisualizer.updateConfig(this@MainActivity, updated)
                                FloatingAssistantService.refreshWaveHudView()
                            },
                            onDismiss = { showWaveDialog = false }
                        )
                    }
                    if (showWebAiDialog) WebAiBrowserDialog { showWebAiDialog = false }
                    if (showUiAgentDialog) UiAgentDialog { showUiAgentDialog = false }
                    if (showApiDialog) ApiSettingsDialog { showApiDialog = false }
                    if (showSafetyDialog) SafetyKeywordsDialog { showSafetyDialog = false }
                    if (showPrivacyRulesDialog) {
                        AppPrivacyRulesDialog(installedAppsList) { showPrivacyRulesDialog = false }
                    }
                    if (showActionHistoryDialog) {
                        ActionHistoryDialog { showActionHistoryDialog = false }
                    }
                    if (showChecklistDialog) {
                        InspectionChecklistDialog(attachedPhoto) { showChecklistDialog = false }
                    }
                    if (showBillsDialog) {
                        BillsDialog { showBillsDialog = false }
                    }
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
                    if (showVoiceEnrollDialog) {
                        VoiceEnrollDialog(
                            state = voiceEnrollState,
                            result = voiceEnrollResult,
                            running = voiceEnrollRunning,
                            voiceNames = voiceProfileNames,
                            notice = voiceEnrollNotice,
                            onDeleteVoice = { name ->
                                if (!voiceEnrollRunning) {
                                    lifecycleScope.launch {
                                        val res = VoiceProfileManager.deleteVoiceProfile(this@MainActivity, name)
                                        voiceLockEnabled = VoiceProfileManager.isVoiceLockEnabled(this@MainActivity)
                                        enrolledPitchHz = VoiceProfileManager.getEnrolledPitch(this@MainActivity)
                                        voiceProfileNames = VoiceProfileManager.listVoiceProfiles(this@MainActivity).map { it.name }
                                        voiceEnrollNotice = res
                                    }
                                }
                            },
                            onStart = { name ->
                                if (!voiceEnrollRunning) {
                                    voiceEnrollRunning = true
                                    voiceEnrollResult = null
                                    voiceEnrollNotice = null
                                    lifecycleScope.launch {
                                        val res = VoiceProfileManager.enrollVoice(
                                            context = this@MainActivity,
                                            voiceName = name,
                                            onProgress = { progress ->
                                                runOnUiThread { voiceEnrollState = progress }
                                            }
                                        )
                                        voiceLockEnabled = VoiceProfileManager.isVoiceLockEnabled(this@MainActivity)
                                        enrolledPitchHz = VoiceProfileManager.getEnrolledPitch(this@MainActivity)
                                        voiceProfileNames = VoiceProfileManager.listVoiceProfiles(this@MainActivity).map { it.name }
                                        voiceEnrollRunning = false
                                        voiceEnrollResult = res
                                        appendAssistantMessage(res)
                                    }
                                }
                            },
                            onDismiss = { showVoiceEnrollDialog = false }
                        )
                    }
                    SafetyFindingsDialog()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        FloatingAssistantService.setAppInForeground(this, true)
    }

    override fun onStop() {
        FloatingAssistantService.setAppInForeground(this, false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshClipboardPreview()
    }

    private fun refreshClipboardPreview() {
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val clip = cm?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0).coerceToText(this)?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() && text.length <= 400 &&
                    text != lastDismissedClipboard && text != promptInput.trim()
                ) {
                    clipboardText = text
                }
            }
        } catch (ignored: Exception) {
        }
    }

    private fun appendAssistantMessage(
        text: String,
        bitmap: Bitmap? = null,
        links: List<WebLinkCard> = emptyList(),
        silent: Boolean = false,
        images: List<Bitmap> = emptyList(),
        safetyBatchId: String = ""
    ) {
        if (silent) return
        ChatUiBridge.addAssistant(text, bitmap = bitmap, links = links, images = images, safetyBatchId = safetyBatchId)
        if (speakReplies && text.isNotBlank()) {
            ChatUiBridge.setResponding(true)
            tts.setPitch(voiceStyle.playbackPitch)
            tts.setSpeechRate(voiceStyle.playbackSpeed)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "maple_chat_reply")
        } else if (text.isNotBlank() || bitmap != null) {
            ChatUiBridge.setResponding(true)
            window.decorView.postDelayed({ ChatUiBridge.setResponding(false) }, 2600L)
        }
    }

    private fun bitmapToUploadJpeg(bitmap: Bitmap): ByteArray {
        val maxSide = 1280
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longest > maxSide) {
            val scale = maxSide.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 86, out)
        if (scaled !== bitmap) scaled.recycle()
        return out.toByteArray()
    }

    private fun isExplicitPhotoEditInstruction(text: String): Boolean {
        val lower = text.trim().lowercase()
        val editVerbs = Regex("""^(edit|retouch|recolor|remove|replace|change|enhance|blur|crop|brighten|darken|make\s+(the|this|it))\b""")
        val analyzeVerbs = Regex("""\b(analyze|analyse|describe|explain|identify|what|who|where|how|read|ocr|check|translate|price|spec|summary|summarize|solve|answer)\b""")
        return editVerbs.containsMatchIn(lower) && !analyzeVerbs.containsMatchIn(lower)
    }

    private fun submitUserPrompt(rawText: String, skipSafetyGate: Boolean = false) {
        val text = rawText.trim()
        if (text.isEmpty() || isGenerating) return
        val wakeWord = ConversationManager.getWakeWord(this)
        if (ConversationManager.isStealthOffCommand(text, wakeWord)) {
            ConversationManager.setStealthMode(this, false)
            ChatUiBridge.addUser(text)
            appendAssistantMessage("Stealth mode is off.")
            return
        }
        val stealthOnCommand = ConversationManager.isStealthCommand(text, wakeWord)
        if (stealthOnCommand) ConversationManager.setStealthMode(this, true)
        val stealth = ConversationManager.isStealthModeOn(this)
        val hasLeadingWake = ConversationManager.hasLeadingWakeWord(text, wakeWord)
        if (stealth && !stealthOnCommand && !hasLeadingWake) {
            ChatUiBridge.addUser(text)
            appendAssistantMessage("Stealth mode needs the wake word at the start. Example: \"$wakeWord open Google Maps\".")
            return
        }
        val command = when {
            stealthOnCommand -> ConversationManager.stripStealthKeyword(text, wakeWord)
            hasLeadingWake -> ConversationManager.stripLeadingWakeWord(text, wakeWord).orEmpty()
            else -> text
        }
        if (command.isBlank()) {
            if (stealth) appendAssistantMessage("Stealth mode is on.")
            else appendAssistantMessage("Add the command after \"$wakeWord\". Example: \"$wakeWord open Google Maps\".")
            return
        }
        val trained = ConversationManager.extractTrainedWakeWord(command)
        if (trained != null) {
            ConversationManager.setWakeWord(this, trained)
            currentWakeWord = ConversationManager.getWakeWord(this)
            if (!stealth) {
                ChatUiBridge.addUser(text)
                appendAssistantMessage("Wake word updated to $currentWakeWord.")
            }
            return
        }
        if (!stealth) ChatUiBridge.addUser(text)
        if (AppIntents.isOpenInterfaceCommand(command)) {
            if (!stealth) appendAssistantMessage("Opening Maple.")
            AppIntents.openMapleInterface(this)
            return
        }
        // Typed prompts go through the same hard-coded safety gate as voice.
        if (!skipSafetyGate) {
            val route = FastDecisionRouter.classifyRoute(
                context = this,
                rawPrompt = command,
                hasPendingPhoto = PhotoAnalyzer.hasPendingPhoto(this),
                isOnline = LlmClient.isOnline(this)
            )
            when (route) {
                FastDecisionRouter.Route.EMERGENCY_STOP -> {
                    ActionSafetyGate.triggerEmergencyStop()
                    appendAssistantMessage("Stopped.", silent = stealth)
                    return
                }
                FastDecisionRouter.Route.CONFIRM_YES -> {
                    if (ActionSafetyGate.confirmPending()) return
                }
                FastDecisionRouter.Route.CONFIRM_NO -> {
                    if (ActionSafetyGate.cancelPending()) {
                        appendAssistantMessage("Cancelled.", silent = stealth)
                        return
                    }
                }
                else -> {
                    val decision = ActionSafetyGate.assessAction(this, command)
                    if (decision.requiresPrompt) {
                        ActionSafetyGate.requestConfirmation(
                            decision = decision,
                            onConfirmed = {
                                runOnUiThread { submitUserPrompt(command, skipSafetyGate = true) }
                            }
                        )
                        appendAssistantMessage(
                            ActionSafetyGate.getPendingPromptText(),
                            silent = stealth
                        )
                        return
                    }
                }
            }
        }
        ChatUiBridge.updateStatus("Executing command...")
        isGenerating = true
        val currentPhoto = attachedPhoto ?: RichMediaHelper.pendingPhotoBitmap
        lifecycleScope.launch {
            Autopilot.startTask()
            EmotionalResonance.analyzeText(command)
            // Shadow Mode / Co-Pilot Debate: two voices plus one verdict.
            if (CopilotDebate.isDebateCommand(command)) {
                ChatUiBridge.updateStatus("Debating...")
                val script = CopilotDebate.buildScript(
                    this@MainActivity,
                    CopilotDebate.extractSubject(command)
                )
                isGenerating = false
                ChatUiBridge.updateStatus("")
                appendAssistantMessage(script.fullText, silent = stealth)
                if (!stealth) CopilotDebate.speakScript(this@MainActivity, script)
                return@launch
            }
            // Dual-Brain: Reflex Brain handles local actions and quick facts at once.
            val wantsMedia = RichMediaHelper.isImageGenerationPrompt(command) ||
                RichMediaHelper.isVideoGenerationPrompt(command)
            if (!wantsMedia && currentPhoto == null) {
                // Built-in SO1-SO4 / PCO guide, SAFETY and ENVIRONMENTAL finding detection + one-tap save.
                val safetyEnv = SafetyEnvAnalyzer.handleCommandWithAi(this@MainActivity, command)
                if (safetyEnv != null) {
                    isGenerating = false
                    ChatUiBridge.updateStatus("")
                    appendAssistantMessage(safetyEnv.reply, silent = stealth, safetyBatchId = safetyEnv.batchId)
                    if (!stealth && safetyEnv.findingCount > 1 && safetyEnv.batchId.isNotBlank()) {
                        SafetyFindingsStore.openPopup(safetyEnv.batchId)
                    }
                    return@launch
                }
                val reflexReply = DualBrainRouter.tryReflex(this@MainActivity, command)
                if (reflexReply != null) {
                    isGenerating = false
                    ChatUiBridge.updateStatus("")
                    appendAssistantMessage(reflexReply, silent = stealth)
                    return@launch
                }
            }
            if (DualBrainRouter.route(command) == DualBrainRouter.Brain.DEEP) {
                ChatUiBridge.updateStatus("Thinking...")
            }
            if (stealth) {
                val localReply = LocalCommandEngine.tryExecuteLocally(this@MainActivity, command)
                if (localReply != null) {
                    isGenerating = false
                    return@launch
                }
            }
            val webCfg = WebAiBridge.loadConfig(this@MainActivity)
            val searchIntent = AgentRouter.selectAgentForQuery(command) == AgentRole.WEB_SEARCH
            // Use the Web AI bridge for web answers only. Image prompts go through generateImageBitmap,
            // which uses Web AI when enabled and falls back to Gemini.
            // App commands stay on the local agent and tools.
            val wantsWebAi = searchIntent && !RichMediaHelper.isImageGenerationPrompt(command)
            if (!stealth && webCfg.enabled && wantsWebAi && !RichMediaHelper.isVideoGenerationPrompt(command)) {
                if (!LlmClient.isOnline(this@MainActivity)) {
                    val cached = SearchCache.find(this@MainActivity, command)
                    if (cached != null) {
                        isGenerating = false
                        ChatUiBridge.updateStatus("")
                        appendAssistantMessage(cached, silent = stealth)
                        MemoryExtractor.scheduleExtract(this@MainActivity, command, cached)
                        return@launch
                    }
                }
                val searchPrompt = buildString {
                    val packet = OpinionContext.buildPacket(
                        this@MainActivity,
                        command,
                        liveSituation = "Visible screen: " +
                            (AssistantAccessibilityService.instance?.dumpScreenSnapshot(12).orEmpty())
                    )
                    val rules = OpinionContext.buildRuleBlock(this@MainActivity, command)
                    if (packet.isNotBlank()) append(packet).append("\n\n")
                    if (rules.isNotBlank()) append(rules).append("\n\n")
                    append(command)
                }
                val jpegBytes = currentPhoto?.let { bitmapToUploadJpeg(it) }
                val result = try {
                    WebAiBridge.askWebsiteAgent(
                        context = this@MainActivity,
                        prompt = searchPrompt,
                        jpegBytes = jpegBytes,
                        onProgress = { ChatUiBridge.updateStatus(it) },
                        showPopup = searchIntent
                    )
                } catch (e: Exception) {
                    WebAiResult(false, "Web search failed: ${e.message ?: "unknown error"}")
                }
                var webReply = result.reply.ifBlank {
                    if (result.ok) "Web AI returned an empty reply. Try the search again."
                    else "Web search failed. Open Web AI URL Bridge and check the sign in."
                }
                if (result.ok) {
                    if (webReply.isNotBlank()) SearchCache.put(this@MainActivity, command, webReply)
                } else {
                    val cached = SearchCache.find(this@MainActivity, command)
                    if (cached != null) webReply = cached
                }
                val linkCards = if (result.ok) RichMediaHelper.extractLinksFromReply(command, webReply) else emptyList()
                val videoCards = result.videos.map { uri ->
                    WebLinkCard(title = "Play Web AI video", url = uri, isVideo = true)
                }
                val cards = linkCards + videoCards
                isGenerating = false
                ChatUiBridge.updateStatus("")
                appendAssistantMessage(
                    webReply,
                    bitmap = result.images.firstOrNull(),
                    links = cards,
                    silent = stealth,
                    images = if (result.images.size > 1) result.images.drop(1) else emptyList()
                )
                MemoryExtractor.scheduleExtract(this@MainActivity, command, webReply)
                return@launch
            }
            when {
                RichMediaHelper.isVideoGenerationPrompt(command) -> {
                    val (videoUri, caption) = RichMediaHelper.generateShortVideo(this@MainActivity, command)
                    val cards = if (videoUri != null) {
                        listOf(WebLinkCard(title = "Play generated clip", url = videoUri, isVideo = true))
                    } else {
                        emptyList()
                    }
                    isGenerating = false
                    appendAssistantMessage(caption, links = cards, silent = stealth)
                }
                currentPhoto != null && isExplicitPhotoEditInstruction(command) -> {
                    val (bmp, caption) = RichMediaHelper.editPhotoBitmap(this@MainActivity, command, currentPhoto)
                    if (bmp != null) attachedPhoto = bmp
                    isGenerating = false
                    appendAssistantMessage(caption, bitmap = bmp, silent = stealth)
                }
                currentPhoto != null && !RichMediaHelper.isImageGenerationPrompt(command) &&
                    (command.isBlank() || EhsKnowledge.looksLikeEhsInspection(command) || PhotoAnalyzer.isSafetyQuestion(command)) -> {
                    // EHS photo inspection: strict JSON analyzer with offline fallback.
                    val jpegBytes = bitmapToUploadJpeg(currentPhoto)
                    val ehsPhoto = SafetyEnvAnalyzer.inspectPhotoDetailed(
                        context = this@MainActivity,
                        text = command,
                        jpegBytes = jpegBytes,
                        source = "chat photo",
                        savePrimary = false
                    )
                    isGenerating = false
                    appendAssistantMessage(ehsPhoto.reply, silent = stealth, safetyBatchId = ehsPhoto.batchId)
                    if (!stealth && ehsPhoto.findingCount > 1 && ehsPhoto.batchId.isNotBlank()) {
                        SafetyFindingsStore.openPopup(ehsPhoto.batchId)
                    }
                }
                currentPhoto != null && !RichMediaHelper.isImageGenerationPrompt(command) -> {
                    val jpegBytes = bitmapToUploadJpeg(currentPhoto)
                    val result: Pair<Boolean, String> = RichMediaHelper.analyzeImageJpeg(
                        context = this@MainActivity,
                        jpegBytes = jpegBytes,
                        prompt = "Analyze this uploaded photo carefully and answer the user's request (include any readable text, numbers, prices in PHP when relevant, or items visible): $command"
                    )
                    val cards = if (result.first) RichMediaHelper.extractLinksFromReply(command, result.second) else emptyList()
                    isGenerating = false
                    appendAssistantMessage(result.second, links = cards, silent = stealth)
                }
                RichMediaHelper.isImageGenerationPrompt(command) -> {
                    val (bmp, caption) = RichMediaHelper.generateImageBitmap(this@MainActivity, command)
                    if (bmp != null) attachedPhoto = bmp
                    isGenerating = false
                    appendAssistantMessage(caption, bitmap = bmp, silent = stealth)
                }
                else -> {
                    val apps = AppIntents.listInstalledAppNames(this@MainActivity)
                    val screen = AssistantAccessibilityService.instance?.dumpScreenSnapshot(60)
                        ?: "Accessibility inactive."
                    val screenContext = "$screen | Installed apps: $apps"
                    val agent = AgentRouter.selectAgentForQuery(command)
                    ChatUiBridge.updateStatus("${agent.title} is working...")
                    val uiAgent = UiAgentStore.load(this@MainActivity)
                    val reply = if (uiAgent.enabled) {
                        val (ok, agentText) = UiAgentStore.runUiAgent(
                            this@MainActivity,
                            command,
                            screenContext
                        )
                        if (ok) {
                            agentText
                        } else {
                            val fallback = LlmClient.loadFromPrefs(this@MainActivity).chatWithTools(
                                this@MainActivity,
                                command,
                                screenContext
                            ) { t, a ->
                                ToolExecutor.executeTool(this@MainActivity, t, a)
                            }
                            "$agentText\n\nFallback:\n$fallback"
                        }
                    } else {
                        LlmClient.loadFromPrefs(this@MainActivity).chatWithTools(
                            this@MainActivity,
                            command,
                            screenContext
                        ) { t, a ->
                            ToolExecutor.executeTool(this@MainActivity, t, a)
                        }
                    }
                    val cards = RichMediaHelper.extractLinksFromReply(command, reply)
                    isGenerating = false
                    appendAssistantMessage(reply, links = cards, silent = stealth)
                    MemoryExtractor.scheduleExtract(this@MainActivity, command, reply)
                }
            }
        }
    }

    private fun openWebOrVideo(card: WebLinkCard) {
        if (card.isVideo || card.url.startsWith("file://") || card.url.lowercase().endsWith(".mp4")) {
            activeVideoUrl = card.url
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(card.url)))
        } catch (ignored: Exception) {
        }
    }

    private fun toggleFloatingHudService() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            appendAssistantMessage("Enable Display over other apps, then tap HUD again.")
            return
        }
        if (FloatingAssistantService.isRunning) {
            startService(
                Intent(this, FloatingAssistantService::class.java).apply {
                    action = FloatingAssistantService.ACTION_STOP
                }
            )
            appendAssistantMessage("Ultron HUD stopped.")
            return
        }
        val i = Intent(this, FloatingAssistantService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        // Ask Android to keep the assistant running in the background.
        requestIgnoreBatteryOptimizations()
        appendAssistantMessage("Ultron HUD armed (${avatarStyle.label} / ${voiceStyle.label}). Say $currentWakeWord to begin.")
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
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            isListening = false
            appendAssistantMessage("Microphone permission is required for voice input.")
            return
        }
        val recognizer = speechRecognizer ?: try {
            SpeechRecognizer.createSpeechRecognizer(this).also { speechRecognizer = it }
        } catch (ignored: Exception) {
            null
        }
        if (recognizer == null) {
            isListening = false
            return
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentLocale)
        }
        recognizer.setRecognitionListener(object : RecognitionListener {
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
        recognizer.startListening(intent)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.language = Locale.US
            tts.setPitch(voiceStyle.playbackPitch)
            tts.setSpeechRate(voiceStyle.playbackSpeed)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {
                    ChatUiBridge.setResponding(true)
                }
                override fun onDone(id: String?) {
                    ChatUiBridge.setResponding(false)
                }
                @Deprecated("Deprecated")
                override fun onError(id: String?) {
                    ChatUiBridge.setResponding(false)
                }
            })
        }
    }

    override fun onDestroy() {
        WebAiBridge.registerHostActivity(null)
        if (!FloatingAssistantService.isRunning) WebAiBridge.destroyWebViews()
        speechRecognizer?.destroy()
        speechRecognizer = null
        tts.shutdown()
        super.onDestroy()
    }
}

@Composable
private fun MapleReactiveAvatar(
    responding: Boolean,
    size: Dp = 180.dp,
    style: MapleAvatarStyle = MapleAvatarStyle.NEURAL_ORB,
    mode: MapleHudMode = AIAvatar.hudMode,
    configRev: Int = 0,
    modifier: Modifier = Modifier
) {
    val ctx = LocalContext.current
    if (configRev < 0) return
    MaplePersonaStore.refreshAvatarRuntime(ctx)
    val motion = MaplePersonaStore.getAvatarMotion(ctx)
    val follow = MaplePersonaStore.isAvatarColorFollowingMode(ctx)
    val pal = modePalette(mode)
    val accent = if (follow) pal.accent else try {
        Color(android.graphics.Color.parseColor(MaplePersonaStore.getAvatarAccentColor(ctx)))
    } catch (ignored: Exception) {
        pal.accent
    }
    val secondary = if (follow) pal.secondary else accent.copy(alpha = 0.75f)
    val sizeScale = when (MaplePersonaStore.getAvatarSize(ctx)) {
        "S" -> 0.86f
        "L" -> 1.12f
        else -> 1f
    }
    val drawStyle = if (style == MapleAvatarStyle.HOLO) MapleAvatarStyle.NEURAL_ORB else style
    // Silent mode stays calm and still. Idle avatars also pause redraws to save battery.
    val silentStill = mode == MapleHudMode.SILENT
    val active = !silentStill && (responding || AIAvatar.state != AvatarState.IDLE)
    val duration = (2600 / motion.speed).toInt().coerceAtLeast(600)
    val phase: Float = if (active) {
        val tr = rememberInfiniteTransition(label = "maple_avatar_phase")
        val p by tr.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = duration, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "avatar_phase"
        )
        p
    } else if (silentStill) 12f else 40f
    val pulse: Float = if (active) {
        val tr2 = rememberInfiniteTransition(label = "maple_avatar_pulse")
        val p by tr2.animateFloat(
            initialValue = 0.95f,
            targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (responding) 560 else (1400f / motion.speed).toInt().coerceAtLeast(400),
                    easing = FastOutSlowInEasing
                ),
                repeatMode = RepeatMode.Reverse
            ),
            label = "avatar_pulse"
        )
        p
    } else 1f
    Canvas(modifier = modifier.size(size)) {
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = this.size.minDimension * 0.40f * sizeScale * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    accent.copy(alpha = if (silentStill) 0.10f else 0.24f),
                    Color.Transparent
                ),
                center = c,
                radius = radius * 1.9f
            ),
            radius = radius * 1.9f,
            center = c
        )
        drawIntoCanvas { canvas ->
            MaplePersonaStore.drawAvatar(
                canvas = canvas.nativeCanvas,
                style = drawStyle,
                cx = c.x,
                cy = c.y,
                radius = radius,
                responding = responding && !silentStill,
                phase = Math.toRadians(phase.toDouble()).toFloat(),
                primaryColor = accent.toArgb(),
                accentColor = secondary.toArgb()
            )
        }
        if (silentStill) {
            // Subtle mute indicator for Silent mode.
            val mx = c.x + radius * 0.62f
            val my = c.y + radius * 0.62f
            drawLine(
                color = Color.White.copy(alpha = 0.85f),
                start = Offset(mx - radius * 0.08f, my - radius * 0.08f),
                end = Offset(mx + radius * 0.08f, my + radius * 0.08f),
                strokeWidth = 2.4f,
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color.White.copy(alpha = 0.85f),
                start = Offset(mx + radius * 0.08f, my - radius * 0.08f),
                end = Offset(mx - radius * 0.08f, my + radius * 0.08f),
                strokeWidth = 2.4f,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun SiriOrb(
    responding: Boolean,
    size: Dp = 180.dp,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "siri_orb")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (responding) 2600 else 6200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "siri_orb_phase"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (responding) 520 else 1400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "siri_orb_pulse"
    )
    Canvas(modifier = modifier.size(size)) {
        val c = Offset(this.size.width / 2f, this.size.height / 2f)
        val r = (this.size.minDimension * 0.34f) * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color(0x550A84FF), Color.Transparent),
                center = c,
                radius = r * 1.9f
            ),
            radius = r * 1.9f,
            center = c
        )
        val colors = listOf(
            Color(0xFF0A84FF),
            Color(0xFFBF5AF2),
            Color(0xFFFF375F),
            Color(0xFF30D1FF)
        )
        for (i in colors.indices) {
            val dir = if (i % 2 == 0) 1.0 else -0.8
            val a = Math.toRadians(phase * dir + i * 90.0)
            val off = Offset(
                x = c.x + (cos(a) * r * 0.42).toFloat(),
                y = c.y + (sin(a) * r * 0.36).toFloat()
            )
            val col = colors[i]
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        col.copy(alpha = if (responding) 0.95f else 0.82f),
                        col.copy(alpha = 0.45f),
                        Color.Transparent
                    ),
                    center = off,
                    radius = r * (1.08f + if (responding) 0.10f else 0f)
                ),
                radius = r * 1.1f,
                center = off
            )
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = 0.72f), Color.Transparent),
                center = c,
                radius = r * 0.55f
            ),
            radius = r * 0.55f,
            center = c
        )
    }
}

@Composable
private fun UltronCustomHologram(
    responding: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    displayStyle: String,
    avatarStyle: MapleAvatarStyle = MapleAvatarStyle.HOLO
) {
    val geometry = remember {
        val count = 34
        val goldenAngle = PI * (3.0 - sqrt(5.0))
        val pts = List(count) { i ->
            val y = 1f - (i.toFloat() / (count - 1).toFloat()) * 2f
            val ringR = sqrt((1.0 - y * y).coerceAtLeast(0.0)).toFloat()
            val theta = goldenAngle * i
            Triple((cos(theta) * ringR).toFloat(), y, (sin(theta) * ringR).toFloat())
        }
        val links = ArrayList<Pair<Int, Int>>()
        for (i in 0 until count) {
            for (j in i + 1 until count) {
                val dx = pts[i].first - pts[j].first
                val dy = pts[i].second - pts[j].second
                val dz = pts[i].third - pts[j].third
                if (dx * dx + dy * dy + dz * dz <= 0.56f) {
                    links.add(i to j)
                }
            }
        }
        pts to links
    }
    val transition = rememberInfiniteTransition(label = "ultron_custom_hud")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (responding) 2600 else 5600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "hud_spin"
    )
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (responding) 520 else 1350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hud_pulse"
    )
    Canvas(modifier = Modifier.size(164.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = (size.minDimension * 0.38f) * pulse
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    primaryColor.copy(alpha = if (responding) 0.42f else 0.25f),
                    secondaryColor.copy(alpha = 0.10f),
                    Color.Transparent
                ),
                center = center,
                radius = radius * 1.28f
            ),
            radius = radius * 1.28f,
            center = center
        )
        if (avatarStyle != MapleAvatarStyle.HOLO) {
            val animPhase = Math.toRadians((angle * 2.0).toDouble()).toFloat()
            drawIntoCanvas { canvas ->
                MaplePersonaStore.drawAvatar(
                    canvas = canvas.nativeCanvas,
                    style = avatarStyle,
                    cx = center.x,
                    cy = center.y,
                    radius = radius,
                    responding = responding,
                    phase = animPhase,
                    primaryColor = primaryColor.toArgb(),
                    accentColor = secondaryColor.toArgb()
                )
            }
            return@Canvas
        }
        if (displayStyle == "RING") {
            val outer = radius * 0.92f
            val inner = radius * 0.64f
            for (s in 0 until 4) {
                drawArc(
                    color = primaryColor.copy(alpha = 0.9f),
                    startAngle = angle + s * 90f,
                    sweepAngle = 58f,
                    useCenter = false,
                    topLeft = Offset(center.x - outer, center.y - outer),
                    size = Size(outer * 2f, outer * 2f),
                    style = Stroke(width = 6f, cap = StrokeCap.Round)
                )
            }
            for (s in 0 until 3) {
                drawArc(
                    color = secondaryColor.copy(alpha = 0.85f),
                    startAngle = -angle * 1.4f + s * 120f,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = Offset(center.x - inner, center.y - inner),
                    size = Size(inner * 2f, inner * 2f),
                    style = Stroke(width = 4f, cap = StrokeCap.Round)
                )
            }
            drawCircle(color = primaryColor, radius = radius * 0.16f, center = center)
            return@Canvas
        }
        val yaw = Math.toRadians(angle.toDouble()).toFloat()
        val pitch = 0.28f + sin(yaw * 0.6f) * 0.16f
        val cosY = cos(yaw)
        val sinY = sin(yaw)
        val cosX = cos(pitch)
        val sinX = sin(pitch)
        val camDist = 2.85f
        val projected = geometry.first.map { (nx, ny, nz) ->
            val x1 = nx * cosY + nz * sinY
            val z1 = -nx * sinY + nz * cosY
            val y2 = ny * cosX - z1 * sinX
            val z2 = ny * sinX + z1 * cosX
            val persp = camDist / (camDist - z2)
            Triple(center.x + x1 * radius * persp, center.y + y2 * radius * persp, ((z2 + 1f) * 0.5f).coerceIn(0f, 1f))
        }
        for ((a, b) in geometry.second) {
            val pa = projected[a]
            val pb = projected[b]
            val avgDepth = (pa.third + pb.third) * 0.5f
            val alpha = (0.14f + avgDepth * 0.72f).coerceIn(0.10f, 0.90f)
            drawLine(
                color = (if (avgDepth > 0.6f) primaryColor else secondaryColor).copy(alpha = alpha),
                start = Offset(pa.first, pa.second),
                end = Offset(pb.first, pb.second),
                strokeWidth = 1.1f + avgDepth * 1.9f,
                cap = StrokeCap.Round
            )
        }
        for ((sx, sy, depth) in projected) {
            drawCircle(
                color = (if (depth > 0.72f) Color(0xFFFFF4D6) else primaryColor)
                    .copy(alpha = (0.28f + depth * 0.72f).coerceIn(0.25f, 1f)),
                radius = 1.9f + depth * 3.2f,
                center = Offset(sx, sy)
            )
        }
        if (displayStyle == "HEXAGRAM") {
            val spinRad = Math.toRadians(angle.toDouble()) - PI / 2.0
            for (triOffset in listOf(0.0, PI)) {
                val pts = List(3) { i ->
                    val theta = spinRad + triOffset + i * (2.0 * PI / 3.0)
                    Offset(
                        x = center.x + (cos(theta) * radius * 0.62f).toFloat(),
                        y = center.y + (sin(theta) * radius * 0.62f).toFloat()
                    )
                }
                for (i in 0 until 3) {
                    drawLine(
                        color = primaryColor.copy(alpha = 0.95f),
                        start = pts[i],
                        end = pts[(i + 1) % 3],
                        strokeWidth = 3.2f,
                        cap = StrokeCap.Round
                    )
                }
            }
            val projY = center.y + radius * 1.05f
            drawOval(
                color = primaryColor.copy(alpha = 0.75f),
                topLeft = Offset(center.x - radius * 0.72f, projY - radius * 0.14f),
                size = Size(radius * 1.44f, radius * 0.28f),
                style = Stroke(width = 2.6f)
            )
        }
    }
}

@Composable
fun AvatarAndVoiceDialog(
    currentAvatar: MapleAvatarStyle,
    currentVoice: MapleVoiceStyle,
    currentLiveHud: MapleLiveHudStyle,
    currentLiveObserve: Boolean,
    onToggleLiveObserve: () -> Unit,
    currentHidePrompt: Boolean,
    onToggleHidePrompt: () -> Unit,
    onSelectAvatar: (MapleAvatarStyle) -> Unit,
    onSelectVoice: (MapleVoiceStyle) -> Unit,
    onSelectLiveHud: (MapleLiveHudStyle) -> Unit,
    currentAvatarMotion: AvatarMotion = AvatarMotion.BALANCED,
    currentAvatarFollowMode: Boolean = true,
    currentAvatarAccent: String = "#38BDF8",
    currentAvatarSize: String = "M",
    currentAvatarRings: Boolean = true,
    currentAvatarParticles: Boolean = true,
    currentVadMs: Int = GeminiLiveClient.VAD_SILENCE_DURATION_MS,
    onSelectAvatarMotion: (AvatarMotion) -> Unit = {},
    onSelectAvatarColorFollow: (Boolean) -> Unit = {},
    onSelectAvatarAccent: (String) -> Unit = {},
    onSelectAvatarSize: (String) -> Unit = {},
    onToggleAvatarRings: () -> Unit = {},
    onToggleAvatarParticles: () -> Unit = {},
    onSelectVadMs: (Int) -> Unit = {},
    onDismiss: () -> Unit
) {
    val upgradeContext = LocalContext.current
    var selfUpgrades by remember { mutableStateOf(SelfUpgradeStore.list(upgradeContext)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Maple Customize") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Live HUD Display", style = MaterialTheme.typography.titleSmall)
                MapleLiveHudStyle.entries.forEach { hud ->
                    OutlinedButton(
                        onClick = { onSelectLiveHud(hud) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (hud == currentLiveHud) "${hud.label} (Active)" else hud.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("AI Avatar Style", style = MaterialTheme.typography.titleSmall)
                listOf(
                    MapleAvatarStyle.NEURAL_ORB,
                    MapleAvatarStyle.SYNAPSE_IRIS,
                    MapleAvatarStyle.HARMONIC_WAVE,
                    MapleAvatarStyle.QUANTUM_LATTICE
                ).forEach { avatar ->
                    OutlinedButton(
                        onClick = { onSelectAvatar(avatar) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (avatar == currentAvatar) "${avatar.label} (Active)" else avatar.label)
                    }
                }
                Text("Avatar Motion", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AvatarMotion.entries.forEach { motion ->
                        OutlinedButton(onClick = { onSelectAvatarMotion(motion) }) {
                            Text(if (motion == currentAvatarMotion) "${motion.label}*" else motion.label)
                        }
                    }
                }
                Text("Avatar Color", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onSelectAvatarColorFollow(true) }) {
                        Text(if (currentAvatarFollowMode) "Follow Mode*" else "Follow Mode")
                    }
                    OutlinedButton(onClick = { onSelectAvatarColorFollow(false) }) {
                        Text(if (!currentAvatarFollowMode) "Custom*" else "Custom")
                    }
                }
                if (!currentAvatarFollowMode) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MaplePersonaStore.AVATAR_ACCENT_CHOICES.split(',').forEach { hex ->
                            val c = try { Color(android.graphics.Color.parseColor(hex)) } catch (e: Exception) { Color.White }
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(c)
                                    .border(
                                        if (hex == currentAvatarAccent) 3.dp else 1.dp,
                                        if (hex == currentAvatarAccent) Color.White else Color.Gray,
                                        CircleShape
                                    )
                                    .clickable { onSelectAvatarAccent(hex) }
                            )
                        }
                    }
                }
                Text("Avatar Size", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("S", "M", "L").forEach { sizeKey ->
                        OutlinedButton(onClick = { onSelectAvatarSize(sizeKey) }) {
                            Text(if (sizeKey == currentAvatarSize) "$sizeKey*" else sizeKey)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = onToggleAvatarRings, modifier = Modifier.weight(1f)) {
                        Text(if (currentAvatarRings) "Rings: ON" else "Rings: OFF")
                    }
                    OutlinedButton(onClick = onToggleAvatarParticles, modifier = Modifier.weight(1f)) {
                        Text(if (currentAvatarParticles) "Particles: ON" else "Particles: OFF")
                    }
                }
                Text("Voice End Silence: $currentVadMs ms", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = currentVadMs.toFloat(),
                    onValueChange = { onSelectVadMs(it.toInt()) },
                    valueRange = GeminiLiveClient.VAD_SILENCE_MIN_MS.toFloat()..GeminiLiveClient.VAD_SILENCE_MAX_MS.toFloat(),
                    steps = 9
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text("Legacy Avatars", style = MaterialTheme.typography.titleSmall)
                MapleAvatarStyle.entries.filter {
                    it != MapleAvatarStyle.NEURAL_ORB && it != MapleAvatarStyle.SYNAPSE_IRIS &&
                        it != MapleAvatarStyle.HARMONIC_WAVE && it != MapleAvatarStyle.QUANTUM_LATTICE
                }.forEach { avatar ->
                    OutlinedButton(
                        onClick = { onSelectAvatar(avatar) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (avatar == currentAvatar) "${avatar.label} (Active)" else avatar.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Voice Style", style = MaterialTheme.typography.titleSmall)
                MapleVoiceStyle.entries.forEach { voice ->
                    OutlinedButton(
                        onClick = { onSelectVoice(voice) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (voice == currentVoice) "${voice.label} (Active)" else voice.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Live Screen Observe", style = MaterialTheme.typography.titleSmall)
                OutlinedButton(
                    onClick = onToggleLiveObserve,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (currentLiveObserve) "Live Screen Observe: ON (tap to turn off)"
                        else "Live Screen Observe: OFF (tap to turn on)"
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Command Prompt", style = MaterialTheme.typography.titleSmall)
                OutlinedButton(
                    onClick = onToggleHidePrompt,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (currentHidePrompt) "Maple Prompt: HIDDEN (tap to show)"
                        else "Maple Prompt: SHOWN (tap to hide)"
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Self Upgrades (${selfUpgrades.size})", style = MaterialTheme.typography.titleSmall)
                if (selfUpgrades.isEmpty()) {
                    Text(
                        "No self-upgrades yet. Ask Maple to upgrade itself, for example: Maple, upgrade yourself to always answer in one short sentence.",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    selfUpgrades.forEach { upgrade ->
                        Text(
                            "${upgrade.title}: ${upgrade.instruction}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            SelfUpgradeStore.clear(upgradeContext)
                            selfUpgrades = emptyList()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear self-upgrades")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun HudCustomizeDialog(
    currentPalette: String,
    currentDisplay: String,
    currentStealthColor: ModeColorPreset,
    currentStealthMark: ModeMark,
    currentSilentColor: ModeColorPreset,
    currentSilentMark: ModeMark,
    currentNormalColor: ModeColorPreset,
    currentNormalMark: ModeMark,
    onSelectPalette: (String) -> Unit,
    onSelectDisplay: (String) -> Unit,
    onSelectStealthColor: (ModeColorPreset) -> Unit,
    onSelectStealthMark: (ModeMark) -> Unit,
    onSelectSilentColor: (ModeColorPreset) -> Unit,
    onSelectSilentMark: (ModeMark) -> Unit,
    onSelectNormalColor: (ModeColorPreset) -> Unit,
    onSelectNormalMark: (ModeMark) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Customize Ultron HUD") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Color Theme", style = MaterialTheme.typography.titleSmall)
                HudStyleStore.palettes.forEach { pal ->
                    val selected = pal == currentPalette
                    OutlinedButton(
                        onClick = { onSelectPalette(pal) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "$pal (Active)" else pal)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("HUD Display Style", style = MaterialTheme.typography.titleSmall)
                HudStyleStore.displays.forEach { disp ->
                    val selected = disp == currentDisplay
                    OutlinedButton(
                        onClick = { onSelectDisplay(disp) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "$disp (Active)" else disp)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Stealth Mode Color", style = MaterialTheme.typography.titleSmall)
                ModeColorPreset.entries.filter { it != ModeColorPreset.DEFAULT }.forEach { preset ->
                    val selected = preset == currentStealthColor
                    OutlinedButton(
                        onClick = { onSelectStealthColor(preset) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${preset.label} (Active)" else preset.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Stealth Mode Mark", style = MaterialTheme.typography.titleSmall)
                ModeMark.entries.forEach { mark ->
                    val selected = mark == currentStealthMark
                    OutlinedButton(
                        onClick = { onSelectStealthMark(mark) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${mark.label} (Active)" else mark.label)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Silent Mode Color", style = MaterialTheme.typography.titleSmall)
                ModeColorPreset.entries.filter { it != ModeColorPreset.DEFAULT }.forEach { preset ->
                    val selected = preset == currentSilentColor
                    OutlinedButton(
                        onClick = { onSelectSilentColor(preset) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${preset.label} (Active)" else preset.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Silent Mode Mark", style = MaterialTheme.typography.titleSmall)
                ModeMark.entries.forEach { mark ->
                    val selected = mark == currentSilentMark
                    OutlinedButton(
                        onClick = { onSelectSilentMark(mark) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${mark.label} (Active)" else mark.label)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text("Normal Mode Color", style = MaterialTheme.typography.titleSmall)
                ModeColorPreset.entries.forEach { preset ->
                    val selected = preset == currentNormalColor
                    OutlinedButton(
                        onClick = { onSelectNormalColor(preset) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${preset.label} (Active)" else preset.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Normal Mode Mark", style = MaterialTheme.typography.titleSmall)
                ModeMark.entries.forEach { mark ->
                    val selected = mark == currentNormalMark
                    OutlinedButton(
                        onClick = { onSelectNormalMark(mark) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (selected) "${mark.label} (Active)" else mark.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun WaveCustomizeDialog(
    config: HudConfig,
    onChange: (HudConfig) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Voice Waves") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("Wave Style", style = MaterialTheme.typography.titleSmall)
                WaveStyle.entries.forEach { style ->
                    OutlinedButton(
                        onClick = { onChange(config.copy(waveStyle = style)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (style == config.waveStyle) "${style.label} (Active)" else style.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Color Theme", style = MaterialTheme.typography.titleSmall)
                WaveColorTheme.entries.forEach { theme ->
                    OutlinedButton(
                        onClick = { onChange(config.copy(theme = theme)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (theme == config.theme) "${theme.label} (Active)" else theme.label)
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text("Scale: ${String.format(Locale.US, "%.2f", config.scale)}", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.scale,
                    valueRange = HudVisualizer.SCALE_MIN..HudVisualizer.SCALE_MAX,
                    onValueChange = { onChange(config.copy(scale = it)) }
                )
                Text("Glow: ${String.format(Locale.US, "%.2f", config.glowIntensity)}", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.glowIntensity,
                    valueRange = HudVisualizer.GLOW_MIN..HudVisualizer.GLOW_MAX,
                    onValueChange = { onChange(config.copy(glowIntensity = it)) }
                )
                Text("Sensitivity: ${String.format(Locale.US, "%.2f", config.sensitivity)}", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.sensitivity,
                    valueRange = HudVisualizer.SENSITIVITY_MIN..HudVisualizer.SENSITIVITY_MAX,
                    onValueChange = { onChange(config.copy(sensitivity = it)) }
                )
                Text("Backdrop: ${config.backdropAlpha}", style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = config.backdropAlpha.toFloat(),
                    valueRange = HudVisualizer.BACKDROP_MIN.toFloat()..HudVisualizer.BACKDROP_MAX.toFloat(),
                    onValueChange = { onChange(config.copy(backdropAlpha = it.toInt())) }
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedButton(
                    onClick = { onChange(config.copy(waveOnlyMode = !config.waveOnlyMode)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (config.waveOnlyMode) "Wave Only Mode: ON" else "Wave Only Mode: OFF") }
                OutlinedButton(
                    onClick = { onChange(config.copy(overlayWaveOnAvatar = !config.overlayWaveOnAvatar)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (config.overlayWaveOnAvatar) "Overlay Wave on Avatar: ON" else "Overlay Wave on Avatar: OFF") }
                OutlinedButton(
                    onClick = { onChange(config.copy(showStatusLabel = !config.showStatusLabel)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (config.showStatusLabel) "Show Status Label: ON" else "Show Status Label: OFF") }
                OutlinedButton(
                    onClick = { onChange(config.copy(bubbleWaveEnabled = !config.bubbleWaveEnabled)) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (config.bubbleWaveEnabled) "Bubble Wave: ON" else "Bubble Wave: OFF") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

@Composable
private fun SafetyFindingInlineCard(
    card: SafetyFindingsStore.Card,
    onSave: (() -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "#${card.number} of ${card.total} | ${ehsCategoryLabel(card.category)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = card.severity,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = safetySeverityColor(card.severity)
                )
            }
            Text(
                text = card.finding,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (card.regulation.isNotBlank()) {
                Text(
                    text = "Reference: ${card.regulation}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (card.impact.isNotBlank()) {
                Text(
                    text = "Impact: ${card.impact}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (card.correctiveAction.isNotBlank()) {
                Text(
                    text = "Fix: ${card.correctiveAction}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (card.saved || onSave != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (card.saved) {
                        Text(
                            text = card.savedLabel.ifBlank { "Saved" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else if (onSave != null) {
                        TextButton(
                            onClick = onSave,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text("Save", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

private fun safetySeverityColor(severity: String): Color = when (severity.uppercase()) {
    SafetyReportManager.SEVERITY_CRITICAL -> Color(0xFFFF453A)
    SafetyReportManager.SEVERITY_HIGH -> Color(0xFFFF9F0A)
    SafetyReportManager.SEVERITY_MEDIUM -> Color(0xFFFFD60A)
    else -> Color(0xFF64D2FF)
}

private fun ehsCategoryLabel(category: String): String =
    if (category.equals(EhsKnowledge.CATEGORY_ENVIRONMENTAL, true)) "Environmental" else "Safety"

private fun ehsJpegBytes(bitmap: Bitmap): ByteArray {
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)
    return out.toByteArray()
}

@Composable
private fun SafetyFindingsDialog() {
    if (!SafetyFindingsStore.popupVisible) return
    val ctx = LocalContext.current
    val batchId = SafetyFindingsStore.activeBatchId
    val cards = SafetyFindingsStore.cardsFor(batchId)
    val filter = SafetyFindingsStore.popupFilter
    val filtered = if (filter == "ALL") cards else cards.filter { it.category.equals(filter, true) }
    val savedCount = cards.count { it.saved }
    var notice by remember(batchId) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { SafetyFindingsStore.closePopup() },
        title = { Text("Findings (${cards.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "ALL" to "All",
                        SafetyEnvReference.CATEGORY_SAFETY to "Safety",
                        SafetyEnvReference.CATEGORY_ENVIRONMENTAL to "Environmental"
                    ).forEach { (key, label) ->
                        val selected = filter == key
                        val padding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        if (selected) {
                            Button(onClick = { SafetyFindingsStore.setFilter(key) }, contentPadding = padding) {
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            OutlinedButton(onClick = { SafetyFindingsStore.setFilter(key) }, contentPadding = padding) {
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Text(
                    text = "$savedCount of ${cards.size} saved",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (filtered.isEmpty()) {
                        Text("No findings for this category.", style = MaterialTheme.typography.bodySmall)
                    }
                    filtered.forEach { card ->
                        SafetyFindingInlineCard(
                            card = card,
                            onSave = { notice = SafetyFindingsStore.saveCard(ctx, card.id) }
                        )
                    }
                }
                if (notice.isNotBlank()) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { notice = SafetyFindingsStore.saveAll(ctx, batchId) },
                enabled = cards.any { !it.saved }
            ) {
                Text(if (cards.any { !it.saved }) "Save all to report" else "All saved")
            }
        },
        dismissButton = {
            TextButton(onClick = { SafetyFindingsStore.closePopup() }) { Text("Close") }
        }
    )
}

@Composable
private fun StarterChip(text: String, accentColor: Color, onClick: (String) -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accentColor.copy(alpha = 0.34f), RoundedCornerShape(14.dp))
            .clickable { onClick(text) },
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun ChatBubbleRow(
    item: ChatMessageItem,
    primaryColor: Color,
    secondaryColor: Color,
    onOpenLink: (WebLinkCard) -> Unit
) {
    val ctx = LocalContext.current
    fun copyText() {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Maple reply", item.text))
        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
    }
    val findingCards = if (!item.isUser && item.safetyBatchId.isNotBlank()) {
        SafetyFindingsStore.cardsFor(item.safetyBatchId)
    } else emptyList()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (item.isUser) Arrangement.End else Arrangement.Start
    ) {
        val bubbleShape = RoundedCornerShape(22.dp)
        Card(
            modifier = Modifier.widthIn(max = 320.dp),
            shape = bubbleShape,
            colors = CardDefaults.cardColors(
                containerColor = if (item.isUser) Color(0xFF0A84FF) else Color(0xFF1C1C1E)
            )
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (findingCards.isNotEmpty()) {
                    Text(
                        text = "Safety & Environmental findings",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = primaryColor
                    )
                    findingCards.forEach { card ->
                        SafetyFindingInlineCard(
                            card = card,
                            onSave = { SafetyFindingsStore.saveCard(ctx, card.id) }
                        )
                    }
                    OutlinedButton(
                        onClick = { SafetyFindingsStore.openPopup(item.safetyBatchId) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("View all (${findingCards.size})", style = MaterialTheme.typography.labelSmall)
                    }
                } else {
                    SelectionContainer {
                        Text(
                            text = item.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                if (!item.isUser && item.text.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Text(
                            text = "Copy",
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { copyText() }
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = primaryColor
                        )
                    }
                }
                val bubbleImages = listOfNotNull(item.imageBitmap) + item.extraImages
                bubbleImages.forEach { bmp ->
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
                        color = MaterialTheme.colorScheme.surfaceVariant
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
                                color = if (card.isVideo) secondaryColor else primaryColor
                            )
                            Text(
                                text = if (card.isVideo) "PLAY" else "WEB",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceEnrollDialog(
    state: VoiceProfileManager.EnrollmentUiState,
    result: String?,
    running: Boolean,
    voiceNames: List<String>,
    notice: String? = null,
    onDeleteVoice: (String) -> Unit = {},
    onStart: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val phase = state.phase
    val finished = result != null && !running
    var voiceName by remember { mutableStateOf("") }
    val progress = if (state.durationMs > 0) {
        (state.elapsedMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val secondsLeft = ((state.durationMs - state.elapsedMs + 999) / 1000).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Voice Enrollment") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (voiceNames.isNotEmpty() && !finished && phase == VoiceProfileManager.EnrollmentPhase.PREPARE) {
                    Text(
                        "Registered voices:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    voiceNames.forEach { name ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = { onDeleteVoice(name) },
                                enabled = !running
                            ) { Text("Delete") }
                        }
                    }
                }
                if (notice != null && !finished) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (!running && phase == VoiceProfileManager.EnrollmentPhase.PREPARE) {
                    OutlinedTextField(
                        value = voiceName,
                        onValueChange = { voiceName = it },
                        label = { Text("Person name") },
                        placeholder = { Text("Example: Ana") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Type the name of the person who will speak. Use the same name again to update that voice.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Text(
                    "Say this exact phrase for every sample:",
                    style = MaterialTheme.typography.labelLarge
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "\"${VoiceProfileManager.ENROLL_PHRASE}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                when {
                    finished -> {
                        Text(result.orEmpty(), style = MaterialTheme.typography.bodyMedium)
                    }
                    phase == VoiceProfileManager.EnrollmentPhase.PREPARE -> {
                        Text(
                            "You will say the phrase ${state.totalSamples} times. Wait for SPEAK NOW, then read the phrase. Stop when the bar is full.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    phase == VoiceProfileManager.EnrollmentPhase.COUNTDOWN -> {
                        Text(
                            "Sample ${state.sampleIndex} of ${state.totalSamples}",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            "Get ready... ${state.countdownSec}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text("Do not speak yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    phase == VoiceProfileManager.EnrollmentPhase.SPEAK -> {
                        Text(
                            "SPEAK NOW - Sample ${state.sampleIndex} of ${state.totalSamples}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            "Seconds left: $secondsLeft. Stop speaking when the bar is full.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    phase == VoiceProfileManager.EnrollmentPhase.CAPTURED -> {
                        Text(
                            "STOP SPEAKING",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(state.message, style = MaterialTheme.typography.bodyMedium)
                        if (state.sampleIndex < state.totalSamples) {
                            Text(
                                "Wait for the next countdown before you speak again.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    phase == VoiceProfileManager.EnrollmentPhase.RETRY -> {
                        Text(
                            "STOP SPEAKING - Sample not accepted",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(state.message, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Wait for the next countdown, then try again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    else -> {
                        Text("Preparing voice enrollment...", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            when {
                finished -> TextButton(onClick = onDismiss) { Text("Close") }
                !running && phase == VoiceProfileManager.EnrollmentPhase.PREPARE -> {
                    Button(
                        onClick = { onStart(voiceName.trim()) },
                        enabled = voiceName.isNotBlank()
                    ) { Text("Start Enrollment") }
                }
                else -> TextButton(onClick = {}, enabled = false) { Text("Recording...") }
            }
        },
        dismissButton = {
            if (!running && phase == VoiceProfileManager.EnrollmentPhase.PREPARE) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
private fun ControlsDialog(
    currentWakeWord: String,
    currentLocale: String,
    hudPalette: String,
    hudDisplay: String,
    avatarLabel: String,
    voiceLabel: String,
    voiceLockEnabled: Boolean,
    autoReplyEnabled: Boolean,
    autopilotEnabled: Boolean,
    quietModeEnabled: Boolean,
    onToggleQuietMode: () -> Unit,
    onOpenBills: () -> Unit,
    enrolledPitchHz: Float,
    voiceProfileNames: List<String>,
    appCount: Int,
    onEnrollVoice: () -> Unit,
    onToggleVoiceLock: () -> Unit,
    onToggleAutoReply: () -> Unit,
    onToggleAutopilot: () -> Unit,
    onCycleLocale: () -> Unit,
    onOpenPersona: () -> Unit,
    onOpenHudCustom: () -> Unit,
    onOpenWaveCustom: () -> Unit,
    onOpenWebAi: () -> Unit,
    onOpenUiAgent: () -> Unit,
    onOpenApi: () -> Unit,
    onOpenWake: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenSafety: () -> Unit,
    onOpenPrivacyRules: () -> Unit,
    onOpenActionHistory: () -> Unit,
    onOpenChecklist: () -> Unit,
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
                OutlinedButton(onClick = onOpenPersona, modifier = Modifier.fillMaxWidth()) {
                    Text("Maple Customize (HUD / Avatar / Voice)")
                }
                OutlinedButton(onClick = onOpenWebAi, modifier = Modifier.fillMaxWidth()) {
                    Text("Web AI URL Bridge (No API Key)")
                }
                OutlinedButton(onClick = onOpenUiAgent, modifier = Modifier.fillMaxWidth()) {
                    Text("Dedicated UI Agent")
                }
                OutlinedButton(onClick = onOpenHudCustom, modifier = Modifier.fillMaxWidth()) {
                    Text("HUD Theme & Style ($hudPalette / $hudDisplay)")
                }
                OutlinedButton(onClick = onOpenWaveCustom, modifier = Modifier.fillMaxWidth()) {
                    Text("Voice Waves (Mode-Synced)")
                }
                OutlinedButton(onClick = onEnrollVoice, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        when {
                            voiceProfileNames.isNotEmpty() ->
                                "Voice Biometrics (${voiceProfileNames.size}: ${voiceProfileNames.joinToString(", ")})"
                            enrolledPitchHz > 0f -> "Add Voice (${enrolledPitchHz.toInt()}Hz)"
                            else -> "Enroll Voice (say it 5 times)"
                        }
                    )
                }
                OutlinedButton(onClick = onToggleVoiceLock, modifier = Modifier.fillMaxWidth()) {
                    Text(if (voiceLockEnabled) "Voice Lock: ON" else "Voice Lock: OFF")
                }
                OutlinedButton(onClick = onToggleAutoReply, modifier = Modifier.fillMaxWidth()) {
                    Text(if (autoReplyEnabled) "Auto-Send Replies: ON" else "Auto-Send Replies: OFF")
                }
                OutlinedButton(onClick = onToggleAutopilot, modifier = Modifier.fillMaxWidth()) {
                    Text(if (autopilotEnabled) "Autopilot Mode: ON" else "Autopilot Mode: OFF")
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
                OutlinedButton(onClick = onOpenPrivacyRules, modifier = Modifier.fillMaxWidth()) {
                    Text("Per-App Privacy Rules")
                }
                OutlinedButton(onClick = onOpenActionHistory, modifier = Modifier.fillMaxWidth()) {
                    Text("Action History & Undo")
                }
                OutlinedButton(onClick = onOpenChecklist, modifier = Modifier.fillMaxWidth()) {
                    Text("Safety & Env (SO / PCO)")
                }
                OutlinedButton(onClick = onOpenBills, modifier = Modifier.fillMaxWidth()) {
                    Text("Bills & Due Dates")
                }
                OutlinedButton(onClick = onToggleQuietMode, modifier = Modifier.fillMaxWidth()) {
                    Text(if (quietModeEnabled) "Battery Quiet Mode: ON" else "Battery Quiet Mode: OFF")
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
private fun AppPrivacyRulesDialog(
    apps: List<Pair<String, String>>,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf(AppPrivacyRules.getAll(ctx)) }
    val filtered = remember(query, apps) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) apps.take(80)
        else apps.filter { it.first.lowercase().contains(q) || it.second.lowercase().contains(q) }.take(80)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Per-App Privacy Rules") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Tap a rule to change it. ALLOW = normal rules. ASK = confirm every action. NEVER = block screenshots and actions.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search app") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Column(
                    modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    filtered.forEach { (label, pkg) ->
                        val rule = rules[pkg] ?: AppPrivacyRules.RULE_ALLOW
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(label, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    pkg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(onClick = {
                                val next = when (rule) {
                                    AppPrivacyRules.RULE_ALLOW -> AppPrivacyRules.RULE_ASK
                                    AppPrivacyRules.RULE_ASK -> AppPrivacyRules.RULE_NEVER
                                    else -> AppPrivacyRules.RULE_ALLOW
                                }
                                AppPrivacyRules.setRule(ctx, pkg, next)
                                rules = AppPrivacyRules.getAll(ctx)
                            }) { Text(rule) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun ActionHistoryDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(ActionHistoryStore.search(ctx, "")) }
    var notice by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Action History & Undo") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        entries = ActionHistoryStore.search(ctx, it)
                    },
                    label = { Text("Search history") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (notice.isNotBlank()) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Column(
                    modifier = Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (entries.isEmpty()) {
                        Text("No actions yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    entries.forEach { entry ->
                        Text(ActionHistoryStore.formatLine(entry), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        notice = UndoStack.undoLast(ctx) ?: "Nothing to undo."
                        entries = ActionHistoryStore.search(ctx, query)
                    }) { Text("Undo last") }
                    OutlinedButton(onClick = {
                        ActionHistoryStore.clear(ctx)
                        entries = emptyList()
                        notice = "History cleared."
                    }) { Text("Clear") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun BillsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var bills by remember { mutableStateOf(BillTracker.bills(ctx)) }
    var notice by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Bills & Due Dates") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Say: add bill electric 1500 due 2027-01-05. Or say: paid bill electric. Maple reminds you on the due date.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (notice.isNotBlank()) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Column(
                    modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (bills.isEmpty()) {
                        Text("No bills saved yet.", style = MaterialTheme.typography.bodySmall)
                    }
                    bills.forEach { bill ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val amount = if (bill.amount.isBlank()) "" else " ${bill.amount}"
                            val status = if (bill.paid) "paid" else bill.dueDate
                            Text(
                                "${bill.name}$amount - $status",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            if (!bill.paid) {
                                TextButton(onClick = {
                                    BillTracker.markPaid(ctx, bill.name)
                                    bills = BillTracker.bills(ctx)
                                    notice = "${bill.name} marked as paid."
                                }) { Text("Paid") }
                            }
                            TextButton(onClick = {
                                BillTracker.remove(ctx, bill.name)
                                bills = BillTracker.bills(ctx)
                                notice = "Deleted ${bill.name}."
                            }) { Text("Delete") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        BillTracker.clear(ctx)
                        bills = emptyList()
                        notice = "All bills cleared."
                    }) { Text("Clear all") }
                    OutlinedButton(onClick = {
                        bills = BillTracker.bills(ctx)
                        notice = ""
                    }) { Text("Refresh") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
private fun InspectionChecklistDialog(attachedPhoto: Bitmap?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var categoryFilter by remember { mutableStateOf("ALL") }
    var items by remember { mutableStateOf(InspectionChecklist.items(ctx)) }
    var allItems by remember { mutableStateOf(InspectionChecklist.items(ctx)) }
    var input by remember { mutableStateOf("") }
    var referenceInput by remember { mutableStateOf("") }
    var formCategory by remember { mutableStateOf("AUTO") }
    var categoryMenu by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var showReference by remember { mutableStateOf(false) }
    var referenceTab by remember { mutableStateOf("SO") }
    var detecting by remember { mutableStateOf(false) }
    val revision = SafetyFindingsStore.revision
    fun refresh() {
        allItems = InspectionChecklist.items(ctx)
        items = InspectionChecklist.items(ctx, categoryFilter)
    }
    LaunchedEffect(revision, categoryFilter) { refresh() }
    val latestBatchId = SafetyFindingsStore.latestDetectionBatchId
    val latestCards = SafetyFindingsStore.cardsFor(latestBatchId)
    val safetyCount = allItems.count { it.category == EhsKnowledge.CATEGORY_SAFETY }
    val envCount = allItems.count { it.category == EhsKnowledge.CATEGORY_ENVIRONMENTAL }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Safety & Env") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 500.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "SO1-SO4 (DOLE RA 11058 / OSHS) and PCO (DENR-EMB DAO 2014-02). Type or attach a photo; Maple detects SAFETY and ENVIRONMENTAL findings with severity, reference, impact, and corrective action.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = { showReference = !showReference },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (showReference) "Hide Safety Officer & PCO Knowledge Reference"
                        else "Safety Officer & PCO Knowledge Reference",
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                if (showReference) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("SO" to "Safety Officer (SO)", "PCO" to "PCO").forEach { (id, label) ->
                            val selected = referenceTab == id
                            val padding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            if (selected) {
                                Button(onClick = { referenceTab = id }, contentPadding = padding) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                }
                            } else {
                                OutlinedButton(onClick = { referenceTab = id }, contentPadding = padding) {
                                    Text(label, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = EhsKnowledge.roleGuideText(referenceTab),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Finding (e.g. no helmet; oil leak near drain)") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 2
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        OutlinedButton(
                            onClick = { categoryMenu = true },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                when (formCategory) {
                                    EhsKnowledge.CATEGORY_SAFETY -> "Safety (OSH)"
                                    EhsKnowledge.CATEGORY_ENVIRONMENTAL -> "Environmental (PCO)"
                                    else -> "Auto detect"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                        DropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                            listOf(
                                "AUTO" to "Auto detect",
                                EhsKnowledge.CATEGORY_SAFETY to "Safety (OSH)",
                                EhsKnowledge.CATEGORY_ENVIRONMENTAL to "Environmental (PCO)"
                            ).forEach { (key, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = { formCategory = key; categoryMenu = false }
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = referenceInput,
                        onValueChange = { referenceInput = it },
                        label = { Text("Regulation Reference") },
                        singleLine = true,
                        modifier = Modifier.weight(1.4f)
                    )
                }
                Button(
                    onClick = {
                        val q = input.trim()
                        if (q.isBlank()) {
                            notice = "Type a safety or environmental finding first."
                        } else {
                            val cat = if (formCategory == "AUTO") "" else formCategory
                            val res = SafetyEnvAnalyzer.recordFindingDetailed(
                                ctx, q, source = "tab",
                                forceCategory = cat,
                                referenceOverride = referenceInput.trim()
                            )
                            notice = res.reply.take(500)
                            input = ""
                            refresh()
                            if (res.findingCount > 1 && res.batchId.isNotBlank()) {
                                SafetyFindingsStore.openPopup(res.batchId)
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Analyze & Save") }
                OutlinedButton(
                    onClick = {
                        if (!detecting) {
                            val q = input.trim()
                            val bmp = attachedPhoto
                            if (q.isBlank() && bmp == null) {
                                notice = "Type a finding or attach a photo first."
                            } else {
                                detecting = true
                                notice = "Detecting safety and environmental findings..."
                                scope.launch {
                                    val res = if (bmp != null) {
                                        SafetyEnvAnalyzer.inspectPhotoDetailed(
                                            ctx, q, ehsJpegBytes(bmp),
                                            source = "Safety & Env tab", savePrimary = false
                                        )
                                    } else {
                                        SafetyEnvAnalyzer.detectAndPublish(
                                            ctx, q, source = "Safety & Env tab", savePrimary = false
                                        )
                                    }
                                    detecting = false
                                    notice = res.reply.take(500)
                                    refresh()
                                    if (res.findingCount > 1 && res.batchId.isNotBlank()) {
                                        SafetyFindingsStore.openPopup(res.batchId)
                                    }
                                }
                            }
                        }
                    },
                    enabled = !detecting,
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (detecting) "Detecting..." else "AI Detect Safety & Env Findings") }
                if (notice.isNotBlank()) {
                    Text(notice, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                // Report filter tabs with live counts.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        "ALL" to "All (${allItems.size})",
                        EhsKnowledge.CATEGORY_SAFETY to "Safety ($safetyCount)",
                        EhsKnowledge.CATEGORY_ENVIRONMENTAL to "Environmental ($envCount)"
                    ).forEach { (key, label) ->
                        val selected = categoryFilter == key
                        val padding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        if (selected) {
                            Button(onClick = { categoryFilter = key; refresh() }, contentPadding = padding) {
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            OutlinedButton(onClick = { categoryFilter = key; refresh() }, contentPadding = padding) {
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (latestCards.isNotEmpty()) "Latest detection (${latestCards.size})" else "Saved findings (${items.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    val buttonCount = if (latestCards.isNotEmpty()) latestCards.size else items.size
                    OutlinedButton(
                        onClick = {
                            val opened = if (latestCards.isNotEmpty() && latestBatchId.isNotBlank()) {
                                SafetyFindingsStore.openPopup(latestBatchId)
                                true
                            } else if (items.isNotEmpty()) {
                                SafetyFindingsStore.openChecklistPopup(ctx)
                            } else false
                            if (!opened) notice = "No findings to show yet."
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) { Text("View all ($buttonCount)", style = MaterialTheme.typography.labelSmall) }
                }
                if (latestCards.isNotEmpty()) {
                    latestCards.forEach { card ->
                        SafetyFindingInlineCard(
                            card = card,
                            onSave = {
                                notice = SafetyFindingsStore.saveCard(ctx, card.id)
                                refresh()
                            }
                        )
                    }
                    Text("Saved findings", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                if (items.isEmpty()) {
                    Text("No findings for this category yet.", style = MaterialTheme.typography.bodySmall)
                }
                items.forEach { item ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "#${item.itemNumber} | ${ehsCategoryLabel(item.category)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = item.severity,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = safetySeverityColor(item.severity)
                                )
                            }
                            val photo = if (item.photoPath.isNullOrBlank()) "" else " (photo)"
                            Text(
                                text = item.finding + photo,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            val ref = item.reference.ifBlank { item.regulation }
                            if (ref.isNotBlank()) {
                                Text(
                                    text = "Reference: $ref",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (item.impact.isNotBlank()) {
                                Text(
                                    text = "Impact: ${item.impact}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (item.correctiveAction.isNotBlank()) {
                                Text(
                                    text = "Fix: ${item.correctiveAction}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        val cat = if (categoryFilter == "ALL") "" else categoryFilter
                        val (_, msg) = InspectionChecklist.exportPdf(ctx, cat)
                        notice = msg
                        refresh()
                    }) { Text("Make PDF") }
                    OutlinedButton(onClick = {
                        val cat = if (categoryFilter == "ALL") "" else categoryFilter
                        val (_, msg) = InspectionChecklist.exportCsv(ctx, cat)
                        notice = msg
                        refresh()
                    }) { Text("Export CSV") }
                    OutlinedButton(onClick = {
                        val cat = if (categoryFilter == "ALL") "" else categoryFilter
                        val file = SafetyReportManager.exportDailyPdf(ctx, SafetyReportManager.todayKey(), cat)
                        notice = if (file != null) "Report PDF saved: ${file.name}" else "Could not save report PDF."
                        refresh()
                    }) { Text("Report PDF") }
                }
                OutlinedButton(onClick = {
                    InspectionChecklist.clear(ctx)
                    refresh()
                    notice = "Checklist cleared."
                }) { Text("Clear") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
fun WebAiBrowserDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val dialogView = LocalView.current
    DisposableEffect(Unit) {
        var parent = dialogView.parent
        while (parent != null) {
            if (parent is DialogWindowProvider) {
                parent.window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
                )
                parent.window.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                break
            }
            parent = parent.parent
        }
        onDispose {}
    }
    val initial = remember { WebAiBridge.loadConfig(ctx) }
    var enabled by remember { mutableStateOf(initial.enabled) }
    var siteUrl by remember { mutableStateOf(initial.siteUrl) }
    var summarize by remember { mutableStateOf(initial.summarizeReply) }
    var loadedUrl by remember { mutableStateOf(initial.siteUrl) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Web AI URL Bridge (No API Key)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { enabled = !enabled },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (enabled) "Bridge: ON" else "Bridge: OFF")
                    }
                    OutlinedButton(
                        onClick = { summarize = !summarize },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (summarize) "Summary: ON" else "Summary: OFF")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = siteUrl,
                        onValueChange = { siteUrl = it },
                        label = { Text("AI Website URL") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        WebAiBridge.saveConfig(ctx, WebAiConfig(enabled, siteUrl, summarize))
                        WebAiBridge.reloadConfiguredUrl(ctx)
                        loadedUrl = WebAiBridge.normalizeUrl(siteUrl)
                    }) {
                        Text("Load")
                    }
                }
                AndroidView(
                    factory = { c ->
                        val wv = WebAiBridge.getOrCreateWebView(c)
                        WebAiBridge.prepareForDialog(c, wv)
                        WebAiBridge.restoreWebViewForDialog(wv)
                        wv.setOnTouchListener { v, _ ->
                            v.requestFocus()
                            v.postDelayed({
                                val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                                imm?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
                            }, 120L)
                            false
                        }
                        wv
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                WebAiBridge.saveConfig(ctx, WebAiConfig(enabled, siteUrl, summarize))
                if (WebAiBridge.normalizeUrl(siteUrl) != loadedUrl) {
                    WebAiBridge.reloadConfiguredUrl(ctx)
                }
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun UiAgentDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val initial = remember { UiAgentStore.load(ctx) }
    var enabled by remember { mutableStateOf(initial.enabled) }
    var label by remember { mutableStateOf(initial.label) }
    var modelId by remember { mutableStateOf(initial.modelId) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var systemPrompt by remember { mutableStateOf(initial.systemPrompt) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Dedicated UI Agent") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 400.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { enabled = !enabled },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (enabled) "UI Agent Override: ON" else "UI Agent Override: OFF")
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Display Name") }
                )
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("Model ID (e.g. gemini-decision-1)") }
                )
                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text("Optional Custom Base URL") }
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("Optional Separate API Key") }
                )
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it },
                    label = { Text("Agent Instructions") },
                    maxLines = 4
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                UiAgentStore.save(
                    ctx,
                    UiAgentConfig(enabled, label, baseUrl, apiKey, modelId, systemPrompt)
                )
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun ApiSettingsDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { SecurePrefs.get(ctx, "llm_prefs") }
    var baseUrl by remember { mutableStateOf(prefs.getString("base_url", LlmClient.DEFAULT_BASE_URL) ?: "") }
    var apiKey by remember { mutableStateOf(prefs.getString("api_key", "") ?: "") }
    var model by remember { mutableStateOf(LlmClient.normalizeModel(prefs.getString("model", LlmClient.DEFAULT_MODEL) ?: "")) }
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
    var graph by remember { mutableStateOf(EchoMemoryGraph.buildGraph(ctx)) }
    var graphHints by remember { mutableStateOf(EchoMemoryGraph.suggestions(ctx)) }
    var localAiOn by remember { mutableStateOf(LocalAiBridge.isEnabled(ctx)) }
    var localAiWeb by remember { mutableStateOf(LocalAiBridge.isWebAccessEnabled(ctx)) }
    fun refreshGraph() {
        graph = EchoMemoryGraph.buildGraph(ctx)
        graphHints = EchoMemoryGraph.suggestions(ctx)
    }
    fun editGraphNode(node: EchoMemoryGraph.Node) {
        val input = EditText(ctx).apply {
            setText(node.detail)
            setSelection(text.length)
        }
        AndroidAlertDialog.Builder(ctx)
            .setTitle("Edit ${node.type.label}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                if (EchoMemoryGraph.updateNode(ctx, node.memoryId, input.text.toString())) refreshGraph()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
    fun addGraphNode() {
        val input = EditText(ctx).apply { hint = "Person, project, promise, or note" }
        AndroidAlertDialog.Builder(ctx)
            .setTitle("Add to Memory Graph")
            .setView(input)
            .setPositiveButton("Add") { _, _ ->
                if (EchoMemoryGraph.addNode(ctx, EchoMemoryGraph.NodeType.PROJECT, input.text.toString()) != null) {
                    refreshGraph()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Memory & Routines") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Local AI (optional): ${if (localAiOn) "ON" else "OFF"}",
                        style = MaterialTheme.typography.titleSmall
                    )
                    TextButton(onClick = {
                        val next = !localAiOn
                        LocalAiBridge.setEnabled(ctx, next)
                        localAiOn = next
                    }) { Text(if (localAiOn) "Turn off" else "Turn on") }
                }
                if (localAiOn) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Web & shop search in Local AI", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = {
                            val next = !localAiWeb
                            LocalAiBridge.setWebAccessEnabled(ctx, next)
                            localAiWeb = next
                        }) { Text(if (localAiWeb) "ON" else "OFF") }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Memory Graph (Echo Memory)", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { addGraphNode() }) { Text("Add") }
                }
                graphHints.forEach { hint ->
                    Text("• $hint", style = MaterialTheme.typography.bodySmall)
                }
                graph.forEach { node ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${node.type.label} · ${node.label}${if (node.pinned) " · PINNED" else ""}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(node.detail, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(onClick = {
                                if (node.pinned) EchoMemoryGraph.unpin(ctx, node.id) else EchoMemoryGraph.pin(ctx, node.id)
                                refreshGraph()
                            }) { Text(if (node.pinned) "Unpin" else "Pin") }
                            if (node.type != EchoMemoryGraph.NodeType.DATE) {
                                TextButton(onClick = { editGraphNode(node) }) { Text("Edit") }
                                TextButton(onClick = {
                                    EchoMemoryGraph.deleteNode(ctx, node.memoryId)
                                    refreshGraph()
                                }) { Text("Delete") }
                            }
                        }
                    }
                }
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
