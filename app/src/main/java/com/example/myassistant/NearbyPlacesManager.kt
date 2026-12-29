package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

object NearbyPlacesManager {

    private const val RADIUS_M = 10000
    private const val MAX_PLACES = 10

    fun hasPlacesQuery(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("hungry") || t.contains("craving") ||
            t.contains("nearby") || t.contains("near me") || t.contains("near my") ||
            Regex("(?i)(want (a |to eat )?(burger|pizza|food|meal|fries|motorcycle|motorbike|scooter|car)|" +
                "find.*(burger|restaurant|food|eatery|motorcycle|motorbike|shop|store)|" +
                "where.*(buy|store|shop).*(motorcycle|motorbike|scooter|car|food|burger))").containsMatchIn(text)
    }

    private enum class Category { FOOD, MOTORCYCLE, GENERIC }

    private fun categoryOf(text: String): Category {
        val t = text.lowercase()
        return when {
            t.contains("motorcycle") || t.contains("motorbike") || t.contains("scooter") -> Category.MOTORCYCLE
            t.contains("hungry") || t.contains("craving") || t.contains("burger") ||
                t.contains("pizza") || t.contains("food") || t.contains("restaurant") ||
                t.contains("eatery") || t.contains("meal") -> Category.FOOD
            else -> Category.GENERIC
        }
    }

    // A short label for the place type.
    private fun placeLabel(cat: Category, text: String): String = when (cat) {
        Category.FOOD -> foodKeyword(text)
        Category.MOTORCYCLE -> "motorcycle store"
        Category.GENERIC -> "store"
    }

    private fun foodKeyword(text: String): String {
        val t = text.lowercase()
        return when {
            t.contains("pizza") -> "pizza"
            t.contains("burger") -> "burger"
            t.contains("chicken") -> "chicken"
            t.contains("taco") -> "taco"
            t.contains("sushi") -> "sushi"
            t.contains("ramen") -> "ramen"
            t.contains("noodle") -> "noodles"
            else -> "food"
        }
    }

    // Extract a search keyword for generic category.
    private fun genericKeyword(text: String): String {
        // Take the noun after "buy" or "find" or use the whole text fallback.
        val m = Regex("(?i)(?:buy|find|search|look for)\\s+(?:a\\s+)?([a-zA-Z ]{3,30})").find(text)
        val kw = m?.groupValues?.get(1)?.trim()?.lowercase() ?: ""
        return if (kw.isNotBlank()) kw.split(" ").first() else "shop"
    }

    suspend fun findNearby(context: Context, text: String): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val cat = categoryOf(text)
            val lat = ContextBriefingManager.DEFAULT_LAT
            val lon = ContextBriefingManager.DEFAULT_LON
            val city = ContextBriefingManager.DEFAULT_CITY
            val label = placeLabel(cat, text)

            val allPlaces = fetchPlaces(lat, lon, cat, text)
            val filtered = when (cat) {
                Category.FOOD -> {
                    val kw = foodKeyword(text)
                    val f = allPlaces.filter { p ->
                        p.name.contains(kw, ignoreCase = true) ||
                            p.cuisine.contains(kw, ignoreCase = true)
                    }
                    if (f.isNotEmpty()) f else allPlaces
                }
                Category.MOTORCYCLE -> allPlaces
                Category.GENERIC -> {
                    val kw = genericKeyword(text)
                    val f = allPlaces.filter { p -> p.name.contains(kw, ignoreCase = true) }
                    if (f.isNotEmpty()) f else allPlaces
                }
            }
            if (filtered.isEmpty()) {
                return@withContext "No $label found within ${RADIUS_M / 1000} km of $city."
            }

            val sorted = filtered
                .map { it to haversineKm(lat, lon, it.lat, it.lon) }
                .sortedBy { it.second }
                .take(MAX_PLACES)

            val durations = fetchDurations(lat, lon, sorted.map { it.first })

            val sb = StringBuilder()
            sb.append("$label places near $city (within ${RADIUS_M / 1000} km):\n")
            sorted.forEachIndexed { i, (p, dist) ->
                val mins = durations.getOrElse(i) { (dist / 25.0 * 60.0).roundToInt() }
                sb.append("${i + 1}. ${p.name} - ${"%.1f".format(dist)} km, ~$mins min drive\n")
            }
            sb.append("Open Maps to navigate to a store.")
            sb.toString().trim()
        }

    private data class Place(val name: String, val lat: Double, val lon: Double, val cuisine: String)

    private fun fetchPlaces(lat: Double, lon: Double, cat: Category, text: String): List<Place> {
        val out = mutableListOf<Place>()
        try {
            val query = when (cat) {
                Category.FOOD -> """
                    [out:json][timeout:25];
                    (
                      node["amenity"~"fast_food|restaurant|cafe"](around:$RADIUS_M,$lat,$lon);
                    );
                    out center;
                """.trimIndent()
                Category.MOTORCYCLE -> """
                    [out:json][timeout:25];
                    (
                      node["shop"="motorcycle"](around:$RADIUS_M,$lat,$lon);
                      node["name"~"motorcycle|motorbike",i](around:$RADIUS_M,$lat,$lon);
                      way["shop"="motorcycle"](around:$RADIUS_M,$lat,$lon);
                    );
                    out center;
                """.trimIndent()
                Category.GENERIC -> {
                    val kw = genericKeyword(text)
                    """
                    [out:json][timeout:25];
                    (
                      node["shop"~"$kw",i](around:$RADIUS_M,$lat,$lon);
                      node["name"~"$kw",i](around:$RADIUS_M,$lat,$lon);
                    );
                    out center;
                    """.trimIndent()
                }
            }
            val url = "https://overpass-api.de/api/interpreter?data=" +
                java.net.URLEncoder.encode(query, "UTF-8")
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty("User-Agent", "Maple/1.0")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val root = JSONObject(body)
            val els = root.optJSONArray("elements") ?: JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until els.length()) {
                val e = els.optJSONObject(i) ?: continue
                val tags = e.optJSONObject("tags") ?: continue
                val name = tags.optString("name").trim()
                if (name.isEmpty()) continue
                if (!seen.add(name.lowercase())) continue
                val (plat, plon) = when {
                    e.has("lat") -> e.optDouble("lat") to e.optDouble("lon")
                    e.optJSONObject("center") != null -> {
                        val c = e.getJSONObject("center")
                        c.optDouble("lat") to c.optDouble("lon")
                    }
                    else -> continue
                }
                val cuisine = tags.optString("cuisine").trim()
                out.add(Place(name, plat, plon, cuisine))
            }
        } catch (ignored: Exception) {
        }
        return out
    }

    private fun fetchDurations(srcLat: Double, srcLon: Double, places: List<Place>): List<Int> {
        val result = MutableList(places.size) { 0 }
        if (places.isEmpty()) return result
        try {
            val coords = buildString {
                append("$srcLon,$srcLat")
                places.forEach { append(";${it.lon},${it.lat}") }
            }
            val url = "https://router.project-osrm.org/table/v1/driving/$coords?sources=0&annotations=duration"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 20000
                setRequestProperty("User-Agent", "Maple/1.0")
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val root = JSONObject(body)
            val durations = root.optJSONArray("durations")?.optJSONArray(0) ?: JSONArray()
            for (i in places.indices) {
                val sec = durations.optDouble(i + 1, Double.NaN)
                if (!sec.isNaN()) {
                    result[i] = (sec / 60.0).roundToInt().coerceAtLeast(1)
                } else {
                    val dist = haversineKm(srcLat, srcLon, places[i].lat, places[i].lon)
                    result[i] = (dist / 25.0 * 60.0).roundToInt().coerceAtLeast(1)
                }
            }
        } catch (ignored: Exception) {
            places.forEachIndexed { i, p ->
                val dist = haversineKm(srcLat, srcLon, p.lat, p.lon)
                result[i] = (dist / 25.0 * 60.0).roundToInt().coerceAtLeast(1)
            }
        }
        return result
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}

// Backward-compatible alias used by older call sites.
object NearbyFoodManager {
    fun hasFoodQuery(text: String): Boolean = NearbyPlacesManager.hasPlacesQuery(text)
    suspend fun findNearbyFood(context: Context, text: String): String =
        NearbyPlacesManager.findNearby(context, text)
}
