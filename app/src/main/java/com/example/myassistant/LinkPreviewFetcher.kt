package com.example.myassistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

// Lightweight Open Graph / meta-tag scraper for the floating result popup.
// It only reads a page and an image for display. It does no scam or safety check.
// Callers must keep their own ScamShield check before they show a link.
data class LinkPreview(
    val url: String,
    val domain: String,
    val title: String,
    val description: String,
    val imageUrl: String?,
    val thumbnail: Bitmap?
)

object LinkPreviewFetcher {
    private const val MAX_HTML_BYTES = 180 * 1024
    private const val MAX_IMAGE_BYTES = 3 * 1024 * 1024
    private const val TIMEOUT_MS = 6000
    private const val MAX_DIMENSION = 480
    private const val MAX_REDIRECTS = 5
    private const val USER_AGENT = "Mozilla/5.0 (Android) Maple/1.0"

    private val META_TAG = Regex("(?is)<meta\\b[^>]*>")
    private val ATTR = Regex("(?is)([a-z_:][-a-z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))")
    private val TITLE_TAG = Regex("(?is)<title[^>]*>(.*?)</title>")

    suspend fun fetch(rawUrl: String): LinkPreview? = withContext(Dispatchers.IO) {
        try {
            doFetch(rawUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            domainOnly(rawUrl)
        }
    }

    // Public so the nearby-places card can load place photos the same safe way.
    suspend fun fetchImage(imageUrl: String): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val bytes = getBytes(imageUrl.trim(), MAX_IMAGE_BYTES, "image/*")?.second
            if (bytes == null || bytes.isEmpty()) null else decodeThumbnail(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun doFetch(rawUrl: String): LinkPreview? {
        val cleaned = normalizeUrl(rawUrl)
        if (cleaned.isEmpty()) return null
        val fallbackDomain = domainOf(cleaned)
        var finalUrl = cleaned
        var title = ""
        var description = ""
        var siteName = ""
        var imageUrl: String? = null

        try {
            val page = getBytes(cleaned, MAX_HTML_BYTES, "text/html,application/xhtml+xml")
            if (page != null) {
                finalUrl = page.first
                val html = String(page.second, Charsets.UTF_8)
                val meta = parseMeta(html)
                siteName = decodeEntities(meta["og:site_name"].orEmpty())
                title = decodeEntities(meta["og:title"].orEmpty()).ifBlank {
                    decodeEntities(TITLE_TAG.find(html)?.groupValues?.getOrNull(1).orEmpty())
                }
                description = decodeEntities(meta["og:description"].orEmpty()).ifBlank {
                    decodeEntities(meta["description"].orEmpty())
                }
                val rawImage = meta["og:image:secure_url"].orEmpty()
                    .ifBlank { meta["og:image"].orEmpty() }
                    .ifBlank { meta["twitter:image"].orEmpty() }
                imageUrl = resolveUrl(finalUrl, decodeEntities(rawImage))
            }
        } catch (_: Exception) {
            // Keep whatever partial data was read.
        }

        var thumbnail: Bitmap? = null
        val image = imageUrl
        if (!image.isNullOrBlank()) {
            try {
                val bytes = getBytes(image, MAX_IMAGE_BYTES, "image/*")?.second
                if (bytes != null) thumbnail = decodeThumbnail(bytes)
            } catch (_: Exception) {
                thumbnail = null
            }
        }

        val domain = siteName.trim().ifBlank { fallbackDomain }
        if (title.isBlank() && description.isBlank() && thumbnail == null && domain.isBlank()) {
            return null
        }
        return LinkPreview(
            url = finalUrl,
            domain = domain,
            title = title,
            description = description,
            imageUrl = image,
            thumbnail = thumbnail
        )
    }

    private fun domainOnly(rawUrl: String): LinkPreview? {
        return try {
            val cleaned = normalizeUrl(rawUrl)
            val domain = domainOf(cleaned)
            if (domain.isBlank()) null
            else LinkPreview(cleaned, domain, "", "", null, null)
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeUrl(rawUrl: String): String {
        var value = rawUrl.trim()
        if (value.isEmpty()) return ""
        if (value.startsWith("//")) value = "https:$value"
        if (!value.startsWith("http://", ignoreCase = true) &&
            !value.startsWith("https://", ignoreCase = true)
        ) {
            value = "https://$value"
        }
        return if (isHttp(value)) value else ""
    }

    private fun isHttp(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun domainOf(url: String): String {
        val host = try {
            URI(url).host.orEmpty()
        } catch (_: Exception) {
            ""
        }.ifBlank {
            url.substringAfter("://", url)
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringBefore(':')
        }
        return host.lowercase().removePrefix("www.").trim('.')
    }

    // Capped HTTP GET that follows redirects by hand so http->https works too.
    private fun getBytes(url: String, limit: Int, accept: String): Pair<String, ByteArray>? {
        var current = url
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            if (!isHttp(current)) return null
            val conn = try {
                URL(current).openConnection() as? HttpURLConnection
            } catch (_: Exception) {
                null
            } ?: return null
            try {
                conn.requestMethod = "GET"
                conn.connectTimeout = TIMEOUT_MS
                conn.readTimeout = TIMEOUT_MS
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", USER_AGENT)
                conn.setRequestProperty("Accept", accept)
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.8")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    if (location.isNullOrBlank()) return null
                    val next = resolveUrl(current, location) ?: return null
                    current = next
                    redirects++
                    continue
                }
                if (code !in 200..299) return null
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                conn.inputStream.use { input ->
                    while (total < limit) {
                        val want = minOf(buffer.size, limit - total)
                        val read = input.read(buffer, 0, want)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                }
                return current to out.toByteArray()
            } catch (_: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
        return null
    }

    private fun parseMeta(html: String): Map<String, String> {
        val out = HashMap<String, String>()
        for (tag in META_TAG.findAll(html)) {
            val attrs = HashMap<String, String>()
            for (m in ATTR.findAll(tag.value)) {
                val name = m.groupValues[1].lowercase()
                val value = m.groupValues[2]
                    .ifEmpty { m.groupValues[3] }
                    .ifEmpty { m.groupValues[4] }
                attrs[name] = value
            }
            val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"] ?: "").lowercase()
            if (key.isNotEmpty() && !out.containsKey(key)) {
                out[key] = attrs["content"].orEmpty()
            }
        }
        return out
    }

    private val NUMERIC_ENTITY = Regex("&#(?:x([0-9a-fA-F]+)|(\\d+));")

    private fun decodeEntities(input: String): String {
        if (input.isEmpty() || !input.contains('&')) return input.trim()
        var out = input
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&#x2F;", "/")
        out = NUMERIC_ENTITY.replace(out) { m ->
            val code = m.groupValues[1].toIntOrNull(16) ?: m.groupValues[2].toIntOrNull(10)
            if (code != null && code in 32..0x10FFFF) {
                String(Character.toChars(code))
            } else {
                m.value
            }
        }
        out = out.replace("&amp;", "&")
        return out.replace(Regex("\\s+"), " ").trim()
    }

    private fun resolveUrl(base: String, ref: String): String? {
        val raw = ref.trim()
        if (raw.isEmpty()) return null
        return try {
            val resolved = URI(base).resolve(raw.replace(" ", "%20")).toString()
            if (isHttp(resolved)) resolved else null
        } catch (_: Exception) {
            if (isHttp(raw)) raw else null
        }
    }

    private fun decodeThumbnail(bytes: ByteArray): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null

        var sample = 1
        while (width / sample > MAX_DIMENSION || height / sample > MAX_DIMENSION) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } ?: return null

        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide <= MAX_DIMENSION) return bitmap
        return try {
            val scale = MAX_DIMENSION.toFloat() / maxSide.toFloat()
            val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
            val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
            if (scaled !== bitmap) bitmap.recycle()
            scaled
        } catch (_: Exception) {
            bitmap
        }
    }
}
