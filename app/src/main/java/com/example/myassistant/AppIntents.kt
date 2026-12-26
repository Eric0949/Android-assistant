package com.example.myassistant

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

object AppIntents {

    suspend fun navigateGoogleMaps(context: Context, destination: String): Boolean {
        return try {
            val svc = AssistantAccessibilityService.instance
            val activePkg = svc?.dumpScreenSnapshot().orEmpty()

            if (svc != null && activePkg.contains("com.google.android.apps.maps")) {
                withContext(Dispatchers.Main) {
                    svc.clickByText("Exit navigation") ||
                        svc.clickByText("Exit") ||
                        svc.clickByText("Close")
                }
                delay(700)
            }

            val encoded = Uri.encode(destination)
            val navUri = Uri.parse("google.navigation:q=$encoded&mode=d")
            val navIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            context.startActivity(navIntent)
            true
        } catch (_: Exception) {
            try {
                val geoUri = Uri.parse("geo:0,0?q=${Uri.encode(destination)}")
                val fallback = Intent(Intent.ACTION_VIEW, geoUri).apply {
                    setPackage("com.google.android.apps.maps")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallback)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    fun searchInApp(context: Context, appNameOrPackage: String, query: String): Boolean {
        val pkg = resolvePackageName(context, appNameOrPackage) ?: return false
        return try {
            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage(pkg)
                putExtra(SearchManager.QUERY, query)
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (searchIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(searchIntent)
                return true
            }

            val encoded = Uri.encode(query)
            val deepUri = when {
                pkg.contains("shopee") -> Uri.parse("shopee://search?keyword=$encoded")
                pkg.contains("lazada") -> Uri.parse("lazada://search?q=$encoded")
                else -> null
            }

            if (deepUri != null) {
                val viewIntent = Intent(Intent.ACTION_VIEW, deepUri).apply {
                    setPackage(pkg)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (viewIntent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(viewIntent)
                    return true
                }
            }

            openApp(context, pkg)
        } catch (_: Exception) {
            openApp(context, pkg)
        }
    }

    fun resolvePackageName(context: Context, packageOrName: String): String? {
        val pm = context.packageManager
        val query = packageOrName.trim()
        if (pm.getLaunchIntentForPackage(query) != null) return query

        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        val lower = query.lowercase()

        val match = apps.firstOrNull {
            it.loadLabel(pm).toString().trim().lowercase() == lower
        } ?: apps.firstOrNull {
            it.loadLabel(pm).toString().trim().lowercase().contains(lower)
        }
        return match?.activityInfo?.packageName
    }

    fun openApp(context: Context, packageOrName: String): Boolean {
        val pkg = resolvePackageName(context, packageOrName) ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(launchIntent)
        return true
    }

    // Open the Maple chat screen. Used by the floating bubble shortcut and the voice command.
    fun openMapleInterface(context: Context): Boolean {
        return try {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // Voice and typed command that asks Maple to open its own chat screen.
    fun isOpenInterfaceCommand(text: String): Boolean {
        val lower = text.trim().lowercase().trim('.', '!', '?', ',')
        return lower in OPEN_INTERFACE_PHRASES
    }

    private val OPEN_INTERFACE_PHRASES = setOf(
        "tap the floating bubble",
        "tap floating bubble",
        "tap the bubble",
        "open the floating bubble",
        "open maple",
        "open maple app",
        "open maple interface",
        "open interface",
        "open the interface",
        "open maple chat"
    )

    fun listInstalledApps(context: Context): List<Pair<String, String>> {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        return pm.queryIntentActivities(mainIntent, 0)
            .map {
                it.loadLabel(pm).toString().trim() to it.activityInfo.packageName
            }
            .filter { it.first.isNotEmpty() }
            .distinctBy { it.second }
            .sortedBy { it.first.lowercase() }
    }

    fun listInstalledAppNames(context: Context): String {
        return listInstalledApps(context).joinToString(", ") { it.first }
    }

    fun setAlarm(context: Context, hour: Int, minutes: Int, label: String): Boolean {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minutes)
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
