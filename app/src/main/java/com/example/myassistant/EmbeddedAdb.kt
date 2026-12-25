package com.example.myassistant

import android.content.Context
import com.indidevs.android.adbeesh.config.AdbSessionConfig
import com.indidevs.android.adbeesh.exceptions.AdbAuthenticationException
import com.indidevs.android.adbeesh.exceptions.AdbNotPairedException
import com.indidevs.android.adbeesh.notifications.NotificationCallback
import com.indidevs.android.adbeesh.notifications.NotificationCodeProvider
import com.indidevs.android.adbeesh.notifications.NotificationFlowConfig
import com.indidevs.android.adbeesh.pairing.AdbPairing
import com.indidevs.android.adbeesh.pairing.AdbPairingStatus
import com.indidevs.android.adbeesh.pairing.AdbPairingWorkflow
import com.indidevs.android.adbeesh.runtime.AdbSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Built-in ADB shell access for Maple (no root, no separate Shizuku app).
// The user pairs once with Android Wireless Debugging. After that Maple runs shell
// commands as the ADB shell user (UID 2000) on the phone.
object EmbeddedAdb {
    private const val ID = "maple"
    private const val PREFS = "maple_adb_prefs"
    private const val KEY_PAIRED = "paired"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    @Volatile
    private var pairing: AdbPairing? = null

    @Volatile
    private var session: AdbSession? = null

    @Volatile
    private var pairingJob: kotlinx.coroutines.Job? = null

    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    private fun config(): AdbSessionConfig = AdbSessionConfig.Builder()
        .identityName("Maple")
        .deviceName("Maple")
        .handshakeTimeoutMs(180_000L)
        .build()

    private fun flowConfig(): NotificationFlowConfig = NotificationFlowConfig.Builder()
        .channel(id = "maple_adb_pairing", name = "Maple ADB Pairing")
        .common {
            title = "Maple ADB Pairing"
            settingsButtonText = "OPEN WIRELESS DEBUGGING"
        }
        .searching {
            title = "Maple: Open Wireless Debugging"
            text = "Tap here, then tap \"Pair device with pairing code\"."
            bigText = "Open Developer options > Wireless debugging, then tap \"Pair device with pairing code\". Keep that dialog open. Maple is waiting for it."
        }
        .awaitingCode {
            title = "Maple: Enter pairing code"
            text = "Enter the 6-digit Wi-Fi pairing code from the dialog."
            inputLabel = "Pairing code"
        }
        .success {
            title = "Maple ADB connected"
            text = "Pairing is done. Return to Maple."
        }
        .build()

    private fun getPairing(context: Context): AdbPairing =
        pairing ?: synchronized(this) {
            pairing ?: AdbPairing.get(
                context.applicationContext,
                id = ID,
                config = config(),
                scope = scope
            ).also { pairing = it }
        }

    fun status(context: Context): StateFlow<AdbPairingStatus> = getPairing(context).status

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPaired(context: Context): Boolean {
        if (prefs(context).getBoolean(KEY_PAIRED, false)) return true
        return getPairing(context).status.value == AdbPairingStatus.PAIRED
    }

    private fun markPaired(context: Context) {
        prefs(context).edit().putBoolean(KEY_PAIRED, true).apply()
    }

    private fun clearPaired(context: Context) {
        prefs(context).edit().putBoolean(KEY_PAIRED, false).apply()
    }

    // Starts the one-time pairing workflow in the background. The user enters the code
    // from the Wireless Debugging dialog into the Maple notification.
    fun startPairing(context: Context) {
        if (pairingJob?.isActive == true) return
        val appContext = context.applicationContext
        _message.value = "Starting pairing. Open Wireless Debugging and tap \"Pair device with pairing code\"."
        pairingJob = scope.launch {
            try {
                val workflow = AdbPairingWorkflow.Builder()
                    .withCodeProvider(NotificationCodeProvider(appContext, flowConfig()))
                    .addCallback(NotificationCallback(appContext, flowConfig()))
                    .build()
                getPairing(appContext).ensurePaired(workflow)
                markPaired(appContext)
                _message.value = "Paired. ADB shell is ready. Tap Test Shell to check."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearPaired(appContext)
                _message.value = "Pairing failed: ${e.message ?: e.javaClass.simpleName}"
            }
        }
    }

    fun unpair(context: Context) {
        val appContext = context.applicationContext
        pairingJob?.cancel()
        pairingJob = null
        dropSession()
        getPairing(appContext).unpair()
        clearPaired(appContext)
        _message.value = "Pairing removed. Wireless Debugging authorization for Maple is gone."
    }

    suspend fun testShell(context: Context): String {
        val out = runShell(context, "id")
        _message.value = out
        return out
    }

    suspend fun runShell(context: Context, command: String, timeoutMs: Long = 20_000L): String {
        return withContext(Dispatchers.IO) {
            lock.withLock {
                try {
                    val s = getLiveSession(context)
                    val result = s.shell(command)
                    val outText = result.output?.trim().orEmpty()
                    val errText = result.error?.trim().orEmpty()
                    buildString {
                        if (outText.isNotEmpty()) append(outText)
                        if (errText.isNotEmpty()) {
                            if (isNotEmpty()) append("\n")
                            append("stderr: $errText")
                        }
                        if (isEmpty()) append("(no output)")
                        append("\n[exit ${result.exitCode}]")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    dropSession()
                    if (e is AdbAuthenticationException || e is AdbNotPairedException) {
                        clearPaired(context)
                    }
                    "ADB shell failed: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
    }

    private suspend fun getLiveSession(context: Context): AdbSession {
        session?.let { s ->
            val alive = runCatching { s.isAlive() }.getOrDefault(false)
            if (alive) return s
        }
        dropSession()
        val opened = getPairing(context).openSession(timeoutMs = 10_000L)
        session = opened
        markPaired(context)
        return opened
    }

    private fun dropSession() {
        try {
            session?.close()
        } catch (ignored: Exception) {
        }
        session = null
    }

    private val DANGEROUS = Regex(
        "(^|[;&|\\s])(rm|rmdir|reboot|shutdown|format|mkfs|dd|wipe|kill|mv|chmod|chown|" +
            "uninstall|pm\\s+(uninstall|clear|disable|revoke|grant)|am\\s+force-stop|" +
            "settings\\s+(put|delete)|setenforce)([\\s;&|]|$)",
        RegexOption.IGNORE_CASE
    )

    fun isDangerousCommand(command: String): Boolean = DANGEROUS.containsMatchIn(command)
}
