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
    var status by mutableStateOf("")
        private set

    private val idGen = AtomicLong(1L)
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmName("updateResponding")
    fun setResponding(active: Boolean) {
        mainHandler.post { isResponding = active }
    }

    fun updateStatus(text: String) {
        mainHandler.post { status = text }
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
        images: List<Bitmap> = emptyList()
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
                    extraImages = images
                )
            )
        }
    }

    fun clear() {
        mainHandler.post { messages.clear() }
    }
}
