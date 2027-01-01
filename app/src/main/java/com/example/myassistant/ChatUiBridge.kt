package com.example.myassistant

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicLong

object ChatUiBridge {
    val messages = mutableStateListOf<ChatMessageItem>()
    var isResponding by mutableStateOf(false)
        private set

    @Volatile
    var lastAssistantText: String = ""
        private set
    var status by mutableStateOf("")
        private set

    // Optional live overlay hooks (set by FloatingAssistantService during a live session).
    @Volatile
    var liveAssistantListener: ((String, List<WebLinkCard>) -> Unit)? = null
    @Volatile
    var liveStatusListener: ((String) -> Unit)? = null

    private val idGen = AtomicLong(1L)
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmName("updateResponding")
    fun setResponding(active: Boolean) {
        if (isResponding == active) return
        mainHandler.post { if (isResponding != active) isResponding = active }
    }

    fun updateStatus(text: String) {
        mainHandler.post {
            status = text
            if (text.isNotBlank()) liveStatusListener?.invoke(text)
        }
    }

    fun addUser(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            if (messages.lastOrNull()?.let { it.isUser && it.text == clean } == true) return@post
            messages.add(
                ChatMessageItem(
                    id = idGen.getAndIncrement(),
                    isUser = true,
                    text = clean
                )
            )
        }
    }

    fun addAssistant(
        text: String,
        bitmap: Bitmap? = null,
        links: List<WebLinkCard> = emptyList(),
        images: List<Bitmap> = emptyList(),
        safetyBatchId: String = ""
    ) {
        val clean = text.trim()
        if (clean.isEmpty() && bitmap == null && links.isEmpty() && images.isEmpty()) return
        mainHandler.post {
            messages.add(
                ChatMessageItem(
                    id = idGen.getAndIncrement(),
                    isUser = false,
                    text = clean,
                    imageBitmap = bitmap,
                    links = links,
                    extraImages = images,
                    safetyBatchId = safetyBatchId
                )
            )
            if (clean.isNotEmpty()) {
            lastAssistantText = clean
            liveAssistantListener?.invoke(clean, links)
        }
        }
    }

    // Live assistant card: shows the reply while the Web AI page is still writing.
    private var streamingMessageId: Long? = null

    fun startStreamingAssistant(text: String = "") {
        val clean = text.trim()
        mainHandler.post {
            val id = idGen.getAndIncrement()
            streamingMessageId = id
            messages.add(
                ChatMessageItem(
                    id = id,
                    isUser = false,
                    text = clean
                )
            )
        }
    }

    fun updateStreamingAssistant(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            val id = streamingMessageId ?: return@post
            val idx = messages.indexOfFirst { it.id == id }
            if (idx >= 0 && messages[idx].text != clean) {
                messages[idx] = messages[idx].copy(text = clean)
            }
        }
    }

    fun finishStreamingAssistant(
        text: String,
        bitmap: Bitmap? = null,
        links: List<WebLinkCard> = emptyList(),
        images: List<Bitmap> = emptyList(),
        safetyBatchId: String = ""
    ) {
        val clean = text.trim()
        mainHandler.post {
            val id = streamingMessageId
            streamingMessageId = null
            val idx = if (id != null) messages.indexOfFirst { it.id == id } else -1
            if (idx >= 0) {
                val finalText = clean.ifEmpty { messages[idx].text }
                messages[idx] = messages[idx].copy(
                    text = finalText,
                    imageBitmap = bitmap,
                    links = links,
                    extraImages = images,
                    safetyBatchId = safetyBatchId.ifBlank { messages[idx].safetyBatchId }
                )
                if (finalText.isNotEmpty()) {
                    lastAssistantText = finalText
                    liveAssistantListener?.invoke(finalText, links)
                }
            } else {
                addAssistant(text, bitmap = bitmap, links = links, images = images, safetyBatchId = safetyBatchId)
            }
        }
    }

    fun clear() {
        mainHandler.post {
            streamingMessageId = null
            messages.clear()
        }
    }
}
