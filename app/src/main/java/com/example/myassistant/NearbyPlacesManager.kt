package com.example.myassistant

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.*

object NearbyPlacesManager {

    private const val RADIUS_DEFAULT_M = 10000
    private const val RADIUS_FAR_M = 20000
    private const val MAX_PLACES = 3

    private data class Cat(
        val label: String,
        val keywords: List<String>,
        val filters: List<String>,
        val radius: Int = RADIUS_DEFAULT_M,
        val food: Boolean = false
    )

    private val categories: List<Cat> = listOf(
        Cat("food", listOf("hungry", "craving", "burger", "pizza", "food", "restaurant", "eatery", "meal", "fries", "chicken", "taco", "sushi", "ramen", "noodle", "cafe"), listOf("amenity=fast_food", "amenity=restaurant", "amenity=cafe"), food = true),
        Cat("motorcycle store", listOf("motorcycle", "motorbike", "scooter"), listOf("shop=motorcycle", "name~motorcycle|motorbike"), radius = RADIUS_DEFAULT_M),
        Cat("pharmacy", listOf("pharmacy", "drugstore", "medicine", "meds", "drug"), listOf("amenity=pharmacy", "shop=pharmacy")),
        Cat("hospital", listOf("hospital"), listOf("amenity=hospital"), radius = RADIUS_FAR_M),
        Cat("clinic", listOf("clinic", "doctor", "dentist", "dental"), listOf("amenity=clinic", "amenity=doctors", "amenity=dentist"), radius = RADIUS_FAR_M),
        Cat("veterinary", listOf("vet", "veterinary", "animal clinic", "pet clinic"), listOf("amenity=veterinary")),
        Cat("grocery store", listOf("grocery", "supermarket", "groceries", "market"), listOf("shop=supermarket", "shop=grocery")),
        Cat("convenience store", listOf("convenience", "sari sari", "sari-sari", "minimart", "7-eleven", "7 eleven"), listOf("shop=convenience")),
        Cat("gas station", listOf("gas station", "gasoline", "petrol", "fuel", "gasoline station"), listOf("amenity=fuel")),
        Cat("ATM", listOf("atm", "cash machine", "withdraw"), listOf("amenity=atm")),
        Cat("bank", listOf("bank", "banking"), listOf("amenity=bank")),
        Cat("hardware store", listOf("hardware", "tools", "lumber", "construction materials"), listOf("shop=hardware", "shop=doityourself")),
        Cat("electronics store", listOf("electronics", "gadget", "appliance"), listOf("shop=electronics", "shop=appliance")),
        Cat("mobile phone store", listOf("phone store", "cellphone", "mobile phone", "smartphone shop"), listOf("shop=mobile_phone", "shop=telephone")),
        Cat("salon", listOf("salon", "barber", "haircut", "hair cut", "beauty parlor", "parlor"), listOf("shop=hairdresser", "shop=beauty")),
        Cat("laundry", listOf("laundry", "laundromat", "wash and fold"), listOf("shop=laundry")),
        Cat("auto repair", listOf("auto repair", "car repair", "mechanic", "car service", "tire shop", "vulcanizing"), listOf("shop=car_repair", "amenity=car_repair")),
        Cat("police station", listOf("police", "police station"), listOf("amenity=police")),
        Cat("post office", listOf("post office", "postal", "courier", "padala"), listOf("amenity=post_office")),
        Cat("parking", listOf("parking", "parking lot"), listOf("amenity=parking")),
        Cat("school", listOf("school", "university", "college", "campus"), listOf("amenity=school", "amenity=university", "amenity=college")),
        Cat("mall", listOf("mall", "shopping mall", "shopping center"), listOf("shop=mall", "amenity=marketplace")),
        Cat("market", listOf("market", "flea market", "tiangge", "palengke", "flea", "bazaar"), listOf("amenity=marketplace")),
        Cat("department store", listOf("department store", "department"), listOf("shop=department_store")),
        Cat("gym", listOf("gym", "fitness", "workout", "sport center", "sports center", "sport centre", "sports centre"), listOf("leisure=fitness_centre", "leisure=sports_centre", "amenity=gym")),
        Cat("casino", listOf("casino", "gambling"), listOf("amenity=casino")),
        Cat("church", listOf("church", "chapel", "cathedral", "parish"), listOf("amenity=place_of_worship", "building=church")),
        Cat("temple", listOf("temple", "pagoda"), listOf("amenity=place_of_worship")),
        Cat("mosque", listOf("mosque", "masjid"), listOf("amenity=place_of_worship")),
        Cat("synagogue", listOf("synagogue"), listOf("amenity=place_of_worship")),
        Cat("library", listOf("library", "books"), listOf("amenity=library")),
        Cat("museum", listOf("museum", "gallery", "art gallery"), listOf("tourism=museum", "tourism=gallery")),
        Cat("cinema", listOf("cinema", "movie", "movies", "theater", "theatre"), listOf("amenity=cinema", "amenity=theatre")),
        Cat("bar", listOf("bar", "pub", "nightclub", "club", "drinks"), listOf("amenity=bar", "amenity=pub", "amenity=nightclub")),
        Cat("bakery", listOf("bakery", "bread", "cake", "pastry"), listOf("shop=bakery")),
        Cat("butcher", listOf("butcher", "meat shop", "meat store"), listOf("shop=butcher")),
        Cat("fishmonger", listOf("fish market", "seafood", "fish shop"), listOf("shop=seafood", "shop=fishmonger")),
        Cat("car dealer", listOf("car dealer", "car shop", "auto dealer", "buy car", "car store"), listOf("shop=car", "shop=car_repair")),
        Cat("car wash", listOf("car wash", "carwash"), listOf("amenity=car_wash")),
        Cat("car rental", listOf("car rental", "rent a car", "rent car"), listOf("amenity=car_rental")),
        Cat("taxi", listOf("taxi", "cab"), listOf("amenity=taxi")),
        Cat("bus station", listOf("bus station", "bus stop", "bus terminal"), listOf("amenity=bus_station", "highway=bus_stop")),
        Cat("train station", listOf("train station", "railway", "rail station"), listOf("railway=station")),
        Cat("hotel", listOf("hotel", "inn", "lodging", "accommodation", "stay"), listOf("tourism=hotel", "tourism=guest_house", "tourism=hostel")),
        Cat("park", listOf("park", "garden", "playground"), listOf("leisure=park", "leisure=playground")),
        Cat("swimming pool", listOf("swimming pool", "pool"), listOf("leisure=swimming_pool")),
        Cat("stadium", listOf("stadium", "arena", "sports stadium"), listOf("leisure=stadium")),
        Cat("zoo", listOf("zoo", "aquarium"), listOf("tourism=zoo", "tourism=aquarium"))
    )

    fun hasPlacesQuery(text: String): Boolean {
        val t = text.lowercase()
        if (t.contains("hungry") || t.contains("craving") || t.contains("nearby") ||
            t.contains("near me") || t.contains("near my") ||
            t.contains("nearest") || t.contains("closest")) return true
        if (categories.any { c -> c.keywords.any { k -> t.contains(k) } }) return true
        // Generic "buy/find/where" phrasing.
        return Regex("(?i)(buy|find|search|look for|where (is|are|can i))").containsMatchIn(text)
    }

    private fun matchCategory(text: String): Cat? {
        val t = text.lowercase()
        return categories.firstOrNull { c -> c.keywords.any { k -> t.contains(k) } }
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

    private val stopwords = setOf(
        "nearest", "closest", "near", "me", "to", "the", "a", "an", "where", "is", "are",
        "can", "i", "find", "search", "buy", "store", "shop", "branch", "please", "maple",
        "hey", "show", "want", "need", "looking", "for", "in", "at", "around", "my",
        "location", "here", "nearby", "of", "and", "or", "with", "best", "good", "any",
        "some", "this", "that", "which", "what", "who", "open", "now", "there", "do",
        "you", "have", "has", "get", "go", "it", "its", "on", "by", "from"
    )

    private fun genericKeyword(text: String): String {
        val cleaned = text.lowercase().replace(Regex("[^a-z0-9'\\-\\s]"), " ")
        val words = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() && it !in stopwords }
        if (words.isNotEmpty()) return words.take(3).joinToString(" ")
        val m = Regex("(?i)(?:buy|find|search|look for)\\s+(?:a\\s+)?([a-zA-Z ]{3,30})").find(text)
        val kw = m?.groupValues?.get(1)?.trim()?.lowercase() ?: ""
        return if (kw.isNotBlank()) kw.split(" ").first() else "place"
    }

    private fun displayName(keyword: String): String = keyword.split(" ")
        .joinToString(" ") { w -> w.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() } }

    suspend fun findNearby(context: Context, text: String): String =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val cat = matchCategory(text)
            val isFood = cat?.food == true
            val isGeneric = cat == null
            val resolvedCat = cat ?: Cat("place", emptyList(), emptyList())
            val radius = if (isGeneric) RADIUS_DEFAULT_M else resolvedCat.radius
            val label = if (isFood) foodKeyword(text) else if (isGeneric) genericKeyword(text) else resolvedCat.label
            val here = currentLocation(context)
            val lat = here.first
            val lon = here.second
            val city = here.third

            val allPlaces = if (isGeneric) {
                val kw = genericKeyword(text)
                fetchPlaces(lat, lon, listOf("shop~$kw", "name~$kw"), radius, kw)
            } else {
                fetchPlaces(lat, lon, resolvedCat.filters, radius, null)
            }

            val filtered = if (isFood) {
                val kw = foodKeyword(text)
                val f = allPlaces.filter { p ->
                    p.name.contains(kw, ignoreCase = true) ||
                        p.cuisine.contains(kw, ignoreCase = true)
                }
                if (f.isNotEmpty()) f else allPlaces
            } else if (isGeneric) {
                val kw = genericKeyword(text)
                val f = allPlaces.filter { p -> p.name.contains(kw, ignoreCase = true) }
                if (f.isNotEmpty()) f else allPlaces
            } else {
                allPlaces
            }

            if (filtered.isEmpty()) {
                val msg = "No $label found within ${radius / 1000} km of $city."
                showNearbyPopup(context, "No ${displayName(label)} found", msg, null)
                return@withContext msg
            }

            val sorted = filtered
                .map { it to haversineKm(lat, lon, it.lat, it.lon) }
                .sortedBy { it.second }
                .take(MAX_PLACES)

            val durations = fetchDurations(lat, lon, sorted.map { it.first })

            val popupTitle = if (isGeneric) {
                "Nearest ${displayName(label)} to $city"
            } else {
                "${displayName(label)} near $city"
            }
            val sb = StringBuilder()
            val choices = mutableListOf<SearchPopup.PlaceChoice>()
            sb.append("$popupTitle (within ${radius / 1000} km):\n")
            sorted.forEachIndexed { i, (p, dist) ->
                val mins = durations.getOrElse(i) { (dist / 25.0 * 60.0).roundToInt() }
                val addr = if (p.address.isNotBlank()) " - ${p.address}" else ""
                val head = "${i + 1}. ${p.name}$addr - ${"%.1f".format(dist)} km, ~$mins min drive\n"
                sb.append(head)
                val detail = buildString {
                    append("${"%.1f".format(dist)} km · ~$mins min drive")
                    if (p.address.isNotBlank()) append(" · ${p.address}")
                    if (p.hours.isNotBlank()) append("\nOpen: ${p.hours}")
                    if (p.phone.isNotBlank()) append(" · ${p.phone}")
                }
                val query = if (p.address.isNotBlank()) "${p.name}, ${p.address}" else "${p.name}, $city"
                val tag = if (isFood) p.cuisine.ifBlank { foodKeyword(text) } else resolvedCat.label
                choices.add(
                    SearchPopup.PlaceChoice(
                        name = p.name,
                        detail = detail,
                        query = query,
                        distanceLabel = "${"%.1f".format(dist)} km \u00b7 ~$mins min drive",
                        tagLabel = tag,
                        address = p.address,
                        latitude = p.lat,
                        longitude = p.lon,
                        photoUrl = p.image.takeIf { it.isNotBlank() }
                    )
                )
                if (p.hours.isNotBlank()) sb.append("   Hours: ${p.hours}\n")
                if (p.phone.isNotBlank()) sb.append("   Phone: ${p.phone}\n")
                if (p.website.isNotBlank()) sb.append("   Website: ${p.website}\n")
            }
            sb.append("Open Maps to navigate.")
            showNearbyPopup(context, popupTitle, choices)
            sb.toString().trim()
        }

    // Use the phone's real location when the user gave permission. If there is no
    // permission or no fix, fall back to the default city so search still works.
    private suspend fun currentLocation(context: Context): Triple<Double, Double, String> {
        val fix = deviceLocation(context)
        if (fix == null) {
            return Triple(
                ContextBriefingManager.DEFAULT_LAT,
                ContextBriefingManager.DEFAULT_LON,
                ContextBriefingManager.DEFAULT_CITY
            )
        }
        return Triple(fix.first, fix.second, reverseCity(context, fix.first, fix.second))
    }

    private fun hasLocationPermission(context: Context): Boolean {
        val fine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    private suspend fun deviceLocation(context: Context): Pair<Double, Double>? {
        if (!hasLocationPermission(context)) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        var best: Location? = null
        try {
            for (p in lm.getProviders(true)) {
                val l = try {
                    lm.getLastKnownLocation(p)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (best == null || l.time > best.time) best = l
            }
        } catch (_: Exception) {
            // Keep whatever fix was read.
        }
        // A recent last-known fix is good enough and saves time.
        if (best != null && System.currentTimeMillis() - best.time < 2 * 60 * 1000L) {
            return best.latitude to best.longitude
        }
        val providers = try {
            lm.getProviders(true)
        } catch (_: Exception) {
            emptyList()
        }
        val preferred = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { it in providers }
        val fresh = currentFix(lm, preferred)
        val chosen = fresh ?: best ?: return null
        return chosen.latitude to chosen.longitude
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentFix(lm: LocationManager, providers: List<String>): Location? {
        if (providers.isEmpty()) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return withTimeoutOrNull(4500L) {
                for (provider in providers) {
                    val loc = suspendCancellableCoroutine<Location?> { cont ->
                        val signal = CancellationSignal()
                        cont.invokeOnCancellation { signal.cancel() }
                        try {
                            lm.getCurrentLocation(provider, signal, { it.run() }) { location ->
                                if (cont.isActive) cont.resume(location)
                            }
                        } catch (_: Exception) {
                            if (cont.isActive) cont.resume(null)
                        }
                    }
                    if (loc != null) return@withTimeoutOrNull loc
                }
                null
            }
        }
        return withTimeoutOrNull(4500L) {
            suspendCancellableCoroutine<Location?> { cont ->
                var done = false
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        if (done) return
                        done = true
                        try {
                            lm.removeUpdates(this)
                        } catch (_: Exception) {
                            // Ignore cleanup errors.
                        }
                        if (cont.isActive) cont.resume(location)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                cont.invokeOnCancellation {
                    done = true
                    try {
                        lm.removeUpdates(listener)
                    } catch (_: Exception) {
                        // Ignore cleanup errors.
                    }
                }
                try {
                    @Suppress("DEPRECATION")
                    for (p in providers) lm.requestSingleUpdate(p, listener, Looper.getMainLooper())
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    private fun reverseCity(context: Context, lat: Double, lon: Double): String {
        return try {
            @Suppress("DEPRECATION")
            val addr = Geocoder(context, Locale.getDefault()).getFromLocation(lat, lon, 1)
                ?.firstOrNull()
            val name = addr?.locality?.takeIf { it.isNotBlank() }
                ?: addr?.subAdminArea?.takeIf { it.isNotBlank() }
                ?: addr?.adminArea?.takeIf { it.isNotBlank() }
            name ?: "your area"
        } catch (_: Exception) {
            "your area"
        }
    }

    // Show the top 3 results in the floating Maple pop-up card as tappable rows.
    // A tap opens Google Maps to the chosen place.
    // Hidden in stealth and silent modes to keep the screen clean.
    private fun showNearbyPopup(context: Context, title: String, choices: List<SearchPopup.PlaceChoice>) {
        if (WebAiBridge.isPopupHidden()) return
        if (ConversationManager.isStealthModeOn(context)) return
        SearchPopup.finishPlaces(context, title, choices)
    }

    private fun showNearbyPopup(context: Context, title: String, body: String, mapsLink: String?) {
        if (WebAiBridge.isPopupHidden()) return
        if (ConversationManager.isStealthModeOn(context)) return
        SearchPopup.finish(context, title, body, mapsLink)
    }

    private data class Place(
        val name: String,
        val lat: Double,
        val lon: Double,
        val cuisine: String,
        val address: String = "",
        val hours: String = "",
        val phone: String = "",
        val website: String = "",
        val image: String = ""
    )

    private fun fetchPlaces(lat: Double, lon: Double, filters: List<String>, radius: Int, keyword: String?): List<Place> {
        val out = mutableListOf<Place>()
        try {
            val union = StringBuilder()
            for (f in filters) {
                // f like "amenity=pharmacy" or "shop=motorcycle" or "name~motorcycle|motorbike" or "shop~kw"
                val (tag, op, value) = parseFilter(f)
                val safeValue = if (op == "~") {
                    value.replace(Regex("([\\\\^$.*+?()\\[\\]{}|/])"), "\\\\$1")
                } else value
                val tagExpr = if (op == "~") "[$tag~\"$safeValue\",i]" else "[$tag=\"$safeValue\"]"
                union.append("      node$tagExpr(around:$radius,$lat,$lon);\n")
                union.append("      way$tagExpr(around:$radius,$lat,$lon);\n")
            }
            val query = """
                [out:json][timeout:25];
                (
$union
                );
                out center;
            """.trimIndent()
            val endpointList = listOf(
                "https://overpass-api.de/api/interpreter",
                "https://overpass.kumi.systems/api/interpreter",
                "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
            )
            val body = fetchOverpass(endpointList, query) ?: return out
            val root = JSONObject(body)
            val els = root.optJSONArray("elements") ?: JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until els.length()) {
                val e = els.optJSONObject(i) ?: continue
                val tags = e.optJSONObject("tags") ?: continue
                val name = tags.optString("name").trim()
                if (name.isEmpty()) continue
                val (plat, plon) = when {
                    e.has("lat") -> e.optDouble("lat") to e.optDouble("lon")
                    e.optJSONObject("center") != null -> {
                        val c = e.getJSONObject("center")
                        c.optDouble("lat") to c.optDouble("lon")
                    }
                    else -> continue
                }
                // Keep nearby branches of the same chain. Drop only duplicates
                // with the same name and rounded coordinates (about 11 meters).
                val coordKey = "${(plat * 10000).roundToInt()}|${(plon * 10000).roundToInt()}"
                if (!seen.add("${name.lowercase()}|$coordKey")) continue
                val cuisine = tags.optString("cuisine").trim()
                val address = buildString {
                    val street = tags.optString("addr:street").trim()
                    val house = tags.optString("addr:housenumber").trim()
                    val barrio = tags.optString("addr:suburb").trim()
                    val cityT = tags.optString("addr:city").trim()
                    if (street.isNotBlank()) append(if (house.isNotBlank()) "$house " else "").append(street)
                    if (barrio.isNotBlank()) { if (isNotEmpty()) append(", "); append(barrio) }
                    if (cityT.isNotBlank()) { if (isNotEmpty()) append(", "); append(cityT) }
                }
                val hours = tags.optString("opening_hours").trim()
                val phone = tags.optString("phone").trim().ifEmpty { tags.optString("contact:phone").trim() }
                val website = tags.optString("website").trim().ifEmpty { tags.optString("contact:website").trim() }
                val image = tags.optString("image").trim()
                out.add(Place(name, plat, plon, cuisine, address, hours, phone, website, image))
            }
        } catch (ignored: Exception) {
        }
        return out
    }

    private fun fetchOverpass(endpoints: List<String>, query: String): String? {
        val enc = java.net.URLEncoder.encode(query, "UTF-8")
        for (base in endpoints) {
            try {
                val conn = (URL("$base?data=$enc").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12000
                    readTimeout = 20000
                    setRequestProperty("User-Agent", "Maple/1.0")
                }
                val body = try {
                    val code = conn.responseCode
                    if (code in 200..299) {
                        conn.inputStream.bufferedReader().use { it.readText() }
                    } else ""
                } finally {
                    conn.disconnect()
                }
                if (body.isNotBlank()) return body
            } catch (ignored: Exception) {
            }
        }
        return null
    }

    private fun parseFilter(f: String): Triple<String, String, String> {
        // returns (tag, op, value)
        val eq = f.indexOf('=')
        val tilde = f.indexOf('~')
        return if (tilde in 0 until eq || (eq < 0 && tilde >= 0)) {
            val parts = f.split("~", limit = 2)
            Triple(parts[0], "~", parts[1])
        } else {
            val parts = f.split("=", limit = 2)
            Triple(parts[0], "=", parts[1])
        }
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
