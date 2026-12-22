package com.maha.videodownloader.network

import android.net.Uri
import android.util.Xml
import com.maha.videodownloader.model.StreamType
import com.maha.videodownloader.model.VideoFormatOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Smart multi-format media analyzer:
 * 1. Direct video files (.mp4, .webm, .mkv, .mov) with real Content-Length
 * 2. Non-DRM HLS (.m3u8) master playlists -> extracts 180p/360p/480p/720p/1080p variants
 * 3. Non-DRM DASH (.mpd) XML manifests -> extracts direct BaseURL video representations
 * 4. HTML webpage links -> extracts og:video, <video>, <source>, and embedded media URLs
 */
object MediaAnalyzer {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun analyzeUrl(rawUrl: String, referer: String? = null, depth: Int = 0): List<VideoFormatOption> =
        withContext(Dispatchers.IO) {
            val trimmed = rawUrl.trim()
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                return@withContext emptyList()
            }

            if (trimmed.contains(".m3u8", ignoreCase = true)) {
                return@withContext parseHlsPlaylist(trimmed, referer)
            }
            if (trimmed.contains(".mpd", ignoreCase = true)) {
                return@withContext parseDashManifest(trimmed, referer)
            }

            val headReq = Request.Builder()
                .url(trimmed)
                .head()
                .header("User-Agent", UA)
                .apply { if (!referer.isNullOrBlank()) header("Referer", referer) }
                .build()

            var contentType = ""
            var contentLength = -1L
            var finalUrl = trimmed

            try {
                client.newCall(headReq).execute().use { resp ->
                    contentType = resp.header("Content-Type")?.lowercase().orEmpty()
                    contentLength = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    finalUrl = resp.request.url.toString()
                }
            } catch (_: Exception) {
                // Some servers reject HEAD; fall through to GET/URL check
            }

            if (contentType.contains("mpegurl") || finalUrl.contains(".m3u8", true)) {
                return@withContext parseHlsPlaylist(finalUrl, referer)
            }
            if (contentType.contains("dash+xml") || finalUrl.contains(".mpd", true)) {
                return@withContext parseDashManifest(finalUrl, referer)
            }

            val isDirectVideo = contentType.startsWith("video/") ||
                finalUrl.substringBefore("?").endsWith(".mp4", true) ||
                finalUrl.substringBefore("?").endsWith(".webm", true) ||
                finalUrl.substringBefore("?").endsWith(".mkv", true) ||
                finalUrl.substringBefore("?").endsWith(".mov", true)

            if (isDirectVideo) {
                val title = guessTitle(finalUrl)
                val label = when {
                    contentType.contains("webm") || finalUrl.contains(".webm", true) -> "WebM Video (Direct)"
                    contentType.contains("matroska") || finalUrl.contains(".mkv", true) -> "MKV Video (Direct)"
                    else -> "MP4 Video (Direct)"
                }
                return@withContext listOf(
                    VideoFormatOption(
                        url = finalUrl,
                        title = title,
                        qualityLabel = label,
                        mimeType = if (contentType.startsWith("video/")) contentType else "video/mp4",
                        fileSizeBytes = contentLength,
                        streamType = StreamType.DIRECT,
                        referer = referer
                    )
                )
            }

            // If it's an HTML webpage and we haven't recursed yet, extract embedded media URLs
            if (depth == 0 && (contentType.contains("text/html") || contentType.isBlank())) {
                return@withContext extractFromHtmlPage(finalUrl)
            }

            emptyList()
        }

    private suspend fun extractFromHtmlPage(pageUrl: String): List<VideoFormatOption> {
        val getReq = Request.Builder().url(pageUrl).header("User-Agent", UA).build()
        val html = client.newCall(getReq).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val ct = resp.header("Content-Type")?.lowercase().orEmpty()
            if (ct.startsWith("video/")) {
                return listOf(
                    VideoFormatOption(
                        url = resp.request.url.toString(),
                        title = guessTitle(resp.request.url.toString()),
                        qualityLabel = "Direct Video",
                        mimeType = ct,
                        fileSizeBytes = resp.header("Content-Length")?.toLongOrNull() ?: -1L,
                        streamType = StreamType.DIRECT,
                        referer = pageUrl
                    )
                )
            }
            resp.body?.string()?.take(512_000).orEmpty()
        }
        if (html.isBlank()) return emptyList()

        val candidates = LinkedHashSet<String>()

        // 1. og:video / twitter:player:stream
        val metaRegex = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:video(?::url|:secure_url)?|twitter:player:stream)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        metaRegex.findAll(html).forEach { candidates.add(resolveUrl(pageUrl, it.groupValues[1])) }

        // 2. <video src="..."> or <source src="...">
        val tagRegex = Regex(
            """<(?:video|source)[^>]+src=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        tagRegex.findAll(html).forEach { candidates.add(resolveUrl(pageUrl, it.groupValues[1])) }

        // 3. Direct .mp4 / .m3u8 / .mpd URLs in page markup
        val urlRegex = Regex("""https?://[^"'\s<>]+?\.(?:mp4|m3u8|mpd|webm)(?:\?[^"'\s<>]*)?""", RegexOption.IGNORE_CASE)
        urlRegex.findAll(html).take(8).forEach { candidates.add(it.value.replace("\\/", "/")) }

        val results = mutableListOf<VideoFormatOption>()
        for (c in candidates.take(6)) {
            try {
                results.addAll(analyzeUrl(c, referer = pageUrl, depth = 1))
            } catch (_: Exception) {
            }
        }
        return results.distinctBy { it.url }
    }

    private fun parseHlsPlaylist(m3u8Url: String, referer: String?): List<VideoFormatOption> {
        val req = Request.Builder().url(m3u8Url).header("User-Agent", UA).apply {
            if (!referer.isNullOrBlank()) header("Referer", referer)
        }.build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()

            // Skip DRM-encrypted playlists
            if ((body.contains("KEYFORMAT=", true) && body.contains("urn:uuid:", true)) ||
                body.contains("METHOD=SAMPLE-AES", true)
            ) {
                return emptyList()
            }

            val lines = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val variants = mutableListOf<VideoFormatOption>()
            val baseTitle = guessTitle(m3u8Url)

            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    val height = Regex("""RESOLUTION=\d+x(\d+)""").find(line)?.groupValues?.getOrNull(1)
                    val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.getOrNull(1)?.toLongOrNull()
                    val next = lines.getOrNull(i + 1)
                    if (next != null && !next.startsWith("#")) {
                        val resolved = resolveUrl(m3u8Url, next)
                        val q = when {
                            height != null -> "${height}p"
                            bw != null -> "${bw / 1000} kbps"
                            else -> "Auto"
                        }
                        variants.add(
                            VideoFormatOption(
                                url = resolved,
                                title = "${baseTitle}_$q",
                                qualityLabel = "$q (HLS)",
                                mimeType = "video/mp2t",
                                streamType = StreamType.HLS,
                                referer = referer
                            )
                        )
                    }
                    i += 2
                } else {
                    i++
                }
            }

            if (variants.isNotEmpty()) {
                return variants.sortedByDescending {
                    Regex("""(\d+)p""").find(it.qualityLabel)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                }
            }

            if (body.contains("#EXTINF:")) {
                return listOf(
                    VideoFormatOption(
                        url = m3u8Url,
                        title = baseTitle,
                        qualityLabel = "Default HLS Stream",
                        mimeType = "video/mp2t",
                        streamType = StreamType.HLS,
                        referer = referer
                    )
                )
            }
        }
        return emptyList()
    }

    private fun parseDashManifest(mpdUrl: String, referer: String?): List<VideoFormatOption> {
        val req = Request.Builder().url(mpdUrl).header("User-Agent", UA).apply {
            if (!referer.isNullOrBlank()) header("Referer", referer)
        }.build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val xml = resp.body?.string().orEmpty()
            if (xml.isBlank() || xml.contains("ContentProtection", true)) {
                return emptyList() // Skip DRM-protected DASH manifests
            }

            val options = mutableListOf<VideoFormatOption>()
            val baseTitle = guessTitle(mpdUrl)
            val parser = Xml.newPullParser()
            parser.setInput(StringReader(xml))

            var currentHeight: String? = null
            var currentMime = "video/mp4"
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    when (parser.name) {
                        "AdaptationSet" -> {
                            parser.getAttributeValue(null, "mimeType")?.let { currentMime = it }
                        }
                        "Representation" -> {
                            currentHeight = parser.getAttributeValue(null, "height")
                            parser.getAttributeValue(null, "mimeType")?.let { currentMime = it }
                        }
                        "BaseURL" -> {
                            val text = parser.nextText().trim()
                            if (text.isNotEmpty() && currentMime.startsWith("video/")) {
                                val resolved = resolveUrl(mpdUrl, text)
                                val q = if (currentHeight != null) "${currentHeight}p" else "Video"
                                options.add(
                                    VideoFormatOption(
                                        url = resolved,
                                        title = "${baseTitle}_$q",
                                        qualityLabel = "$q (DASH Direct)",
                                        mimeType = currentMime,
                                        streamType = StreamType.DIRECT,
                                        referer = referer
                                    )
                                )
                            }
                        }
                    }
                }
                event = parser.next()
            }
            return options.distinctBy { it.url }.sortedByDescending {
                Regex("""(\d+)p""").find(it.qualityLabel)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            }
        }
    }

    private fun resolveUrl(base: String, relative: String): String {
        return try {
            URL(URL(base), relative.replace("&amp;", "&")).toString()
        } catch (_: Exception) {
            relative
        }
    }

    private fun guessTitle(url: String): String {
        val seg = Uri.parse(url).lastPathSegment ?: "maha_video"
        val clean = seg.substringBefore("?").substringBeforeLast(".")
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return if (clean.length >= 3) clean else "maha_video_${System.currentTimeMillis()}"
    }
}
