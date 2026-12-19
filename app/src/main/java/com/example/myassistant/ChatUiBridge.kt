package com.example.myassistant

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateListOf
import java.util.concurrent.atomic.AtomicLong

object ChatUiBridge {
    val messages = mutableStateListOf<ChatMessageItem>()
    private val idGen = AtomicLong(1L)
    private val mainHandler = Handler(Looper.getMainLooper())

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
        links: List<WebLinkCard> = emptyList()
    ) {
        val clean = text.trim()
        if (clean.isEmpty() && bitmap == null && links.isEmpty()) return
        mainHandler.post {
            messages.add(
                ChatMessageItem(
                    id = idGen.getAndIncrement(),
                    isUser = false,
                    text = clean,
                    imageBitmap = bitmap,
                    links = links
                )
            )
        }
    }

    fun clear() {
        mainHandler.post { messages.clear() }
    }
}
