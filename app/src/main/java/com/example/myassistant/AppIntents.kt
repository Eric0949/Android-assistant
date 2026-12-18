package com.example.myassistant

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock

object AppIntents {

    fun navigateGoogleMaps(context: Context, destination: String): Boolean {
        return try {
            val uri = Uri.parse("google.navigation:q=${Uri.encode(destination)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage("com.google.android.apps.maps")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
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
                pkg.contains("youtube") ->
                    Uri.parse("https://youtube.com")
                pkg.contains("netflix") ->
                    Uri.parse("https://netflix.com")
                pkg.contains("shopee") ->
                    Uri.parse("shopee://search?keyword=$encoded")
                pkg.contains("lazada") ->
                    Uri.parse("lazada://search?q=$encoded")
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
        } catch (e: Exception) {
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
        } catch (e: Exception) {
            false
        }
    }
}
