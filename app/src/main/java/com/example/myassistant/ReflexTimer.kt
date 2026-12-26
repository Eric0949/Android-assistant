package com.example.myassistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.UUID

// Simple local timer with cancel support for the Undo Stack.
object ReflexTimer {
    private val handler = Handler(Looper.getMainLooper())
    private val runnables = HashMap<String, Runnable>()

    fun setTimer(context: Context, seconds: Int, label: String): String {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val run = Runnable {
            runnables.remove(id)
            try {
                Toast.makeText(app, "Timer done: $label", Toast.LENGTH_LONG).show()
                if (!AIAvatar.silentMode) AIAvatar.speak("Timer done. $label.", app)
            } catch (ignored: Exception) {
            }
        }
        runnables[id] = run
        handler.postDelayed(run, seconds * 1000L)
        return id
    }

    fun cancel(id: String): Boolean {
        val run = runnables.remove(id) ?: return false
        handler.removeCallbacks(run)
        return true
    }
}
