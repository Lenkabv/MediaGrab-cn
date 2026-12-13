package media.grab.os.extractor.extractors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.extractor.Extractor
import media.grab.os.extractor.MediaInfo
import media.grab.os.extractor.MetaScraper
import media.grab.os.network.HttpClient
import java.net.URI

/**
 * Extracts media (animated GIFs, videos, and photos) from X / Twitter posts without login
 * by querying FxTwitter, VxTwitter, and Twitter Syndication APIs before falling back to MetaScraper.
 */
class TwitterExtractor : Extractor {
    override val platform = Platform.TWITTER

    override fun canHandle(url: String) = Platform.fromUrl(url) == Platform.TWITTER

    override fun extract(url: String): List<MediaInfo> {
        val trimmed = url.trim()
        val host = runCatching { URI(trimmed).host?.lowercase() }.getOrNull().orEmpty()

        // Direct twimg CDN media URLs
        if (host.endsWith("video.twimg.com")) {
            val isGif = isTwitterGifUrl(trimmed)
            return listOf(
                MediaInfo(
                    downloadUrl = trimmed,
                    mediaType = if (isGif) MediaType.GIF else MediaType.VIDEO,
                    title = if (isGif) "x_gif" else "x_video",
                    suggestedExtension = "mp4",
                    isAnimatedGif = isGif
                )
            )
        }
        if (host.endsWith("pbs.twimg.com")) {
            val highRes = upgradeTwitterImageUrl(trimmed)
            return listOf(
                MediaInfo(
                    downloadUrl = highRes,
                    mediaType = MediaType.IMAGE,
                    title = "x_image",
                    suggestedExtension = guessImageExt(highRes)
                )
            )
        }

        var resolvedUrl = trimmed
        var tweetId = extractTweetId(resolvedUrl)
        if (tweetId == null && (host == "t.co" || host.endsWith(".t.co"))) {
            resolvedUrl = HttpClient.resolveFinalUrl(trimmed)
            tweetId = extractTweetId(resolvedUrl)
        }

        if (tweetId != null) {
            HttpClient.getString("https://api.fxtwitter.com/status/$tweetId")?.let { body ->
                val list = parseFxTwitter(body, tweetId)
                if (list.isNotEmpty()) return list
            }
            HttpClient.getString("https://api.vxtwitter.com/Twitter/status/$tweetId")?.let { body ->
                val list = parseVxTwitter(body, tweetId)
                if (list.isNotEmpty()) return list
            }
            val token = syndicationToken(tweetId)
            HttpClient.getString("https://cdn.syndication.twimg.com/tweet-result?id=$tweetId&lang=en&token=$token")?.let { body ->
                val list = parseSyndication(body, tweetId)
                if (list.isNotEmpty()) return list
            }
        }

        return MetaScraper.scrape(resolvedUrl, mobile = false)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val tweetIdRegex = Regex("""/status(?:es)?/(\d+)""")
        private val urlInTextRegex = Regex("""https?://\S+""")
        private val whitespaceRegex = Regex("""\s+""")

        internal fun extractTweetId(url: String): String? =
            tweetIdRegex.find(url)?.groupValues?.getOrNull(1)

        internal fun isTwitterGifUrl(url: String): Boolean =
            url.contains("/tweet_video/", ignoreCase = true)

        internal fun syndicationToken(tweetId: String): String {
            val idVal = tweetId.toDoubleOrNull() ?: return "1"
            val value = (idVal / 1e15) * Math.PI
            val intPart = value.toLong()
            var frac = value - intPart
            val sb = StringBuilder(intPart.toString(36))
            repeat(12) {
                frac *= 36.0
                val digit = frac.toInt().coerceIn(0, 35)
                sb.append(digit.toString(36))
                frac -= digit
            }
            return sb.toString().filter { it != '0' && it != '.' }.ifEmpty { "1" }
        }

        internal fun parseFxTwitter(body: String, tweetId: String): List<MediaInfo> {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull()?.jsonObject
                ?: return emptyList()
            val tweet = root["tweet"]?.jsonObject ?: return emptyList()
            val screenName = tweet["author"]?.jsonObject?.get("screen_name")?.jsonPrimitive?.contentOrNull
            val text = tweet["text"]?.jsonPrimitive?.contentOrNull
            val title = buildTitle(screenName, text, tweetId)

            val mediaObj = tweet["media"]?.jsonObject?.takeIf { hasAnyFxMedia(it) }
                ?: tweet["quote"]?.jsonObject?.get("media")?.jsonObject
                ?: return emptyList()

            val entries = mediaObj["all"]?.jsonArray?.takeIf { it.isNotEmpty() }?.toList()
                ?: (mediaObj["videos"]?.jsonArray.orEmpty() + mediaObj["photos"]?.jsonArray.orEmpty())

            val seen = LinkedHashSet<String>()
            val results = mutableListOf<MediaInfo>()
            for (el in entries) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val bestVariantUrl = obj["variants"]?.jsonArray
                    ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                    ?.filter { it["content_type"]?.jsonPrimitive?.contentOrNull == "video/mp4" }
                    ?.maxByOrNull { it["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L }
                    ?.get("url")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
                val mediaUrl = bestVariantUrl
                    ?: obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: continue
                if (!seen.add(mediaUrl)) continue
                val rawType = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val thumb = obj["thumbnail_url"]?.jsonPrimitive?.contentOrNull
                results += classifyMedia(mediaUrl, rawType, title, thumb)
            }
            return results
        }

        internal fun parseVxTwitter(body: String, tweetId: String): List<MediaInfo> {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull()?.jsonObject
                ?: return emptyList()
            val screenName = root["user_screen_name"]?.jsonPrimitive?.contentOrNull
            val text = root["text"]?.jsonPrimitive?.contentOrNull
            val title = buildTitle(screenName, text, tweetId)

            val seen = LinkedHashSet<String>()
            val results = mutableListOf<MediaInfo>()

            val extended = root["media_extended"]?.jsonArray
            if (extended != null && extended.isNotEmpty()) {
                for (el in extended) {
                    val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                    val mediaUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                    if (!seen.add(mediaUrl)) continue
                    val rawType = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                    val thumb = obj["thumbnail_url"]?.jsonPrimitive?.contentOrNull
                    results += classifyMedia(mediaUrl, rawType, title, thumb)
                }
            }

            if (results.isEmpty()) {
                val urls = root["mediaURLs"]?.jsonArray.orEmpty()
                for (el in urls) {
                    val mediaUrl = el.jsonPrimitive.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
                    if (!seen.add(mediaUrl)) continue
                    results += classifyMedia(mediaUrl, rawType = "", title = title, thumb = null)
                }
            }
            return results
        }

        internal fun parseSyndication(body: String, tweetId: String): List<MediaInfo> {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull()?.jsonObject
                ?: return emptyList()
            val screenName = root["user"]?.jsonObject?.get("screen_name")?.jsonPrimitive?.contentOrNull
            val text = root["text"]?.jsonPrimitive?.contentOrNull
            val title = buildTitle(screenName, text, tweetId)

            val details = root["mediaDetails"]?.jsonArray?.takeIf { it.isNotEmpty() }
                ?: root["quoted_tweet"]?.jsonObject?.get("mediaDetails")?.jsonArray
                ?: return emptyList()

            val seen = LinkedHashSet<String>()
            val results = mutableListOf<MediaInfo>()
            for (el in details) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val type = obj["type"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
                val thumb = obj["media_url_https"]?.jsonPrimitive?.contentOrNull

                when (type) {
                    "animated_gif", "video" -> {
                        val variants = obj["video_info"]?.jsonObject?.get("variants")?.jsonArray ?: continue
                        val bestUrl = variants
                            .mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                            .filter { it["content_type"]?.jsonPrimitive?.contentOrNull == "video/mp4" }
                            .maxByOrNull { it["bitrate"]?.jsonPrimitive?.longOrNull ?: 0L }
                            ?.get("url")?.jsonPrimitive?.contentOrNull
                            ?.takeIf { it.isNotBlank() }
                            ?: continue
                        if (!seen.add(bestUrl)) continue
                        val isGif = type == "animated_gif" || isTwitterGifUrl(bestUrl)
                        results += MediaInfo(
                            downloadUrl = bestUrl,
                            mediaType = if (isGif) MediaType.GIF else MediaType.VIDEO,
                            title = title,
                            thumbnailUrl = thumb,
                            suggestedExtension = "mp4",
                            isAnimatedGif = isGif
                        )
                    }
                    "photo" -> {
                        val rawUrl = thumb?.takeIf { it.isNotBlank() } ?: continue
                        val photoUrl = upgradeTwitterImageUrl(rawUrl)
                        if (!seen.add(photoUrl)) continue
                        results += MediaInfo(
                            downloadUrl = photoUrl,
                            mediaType = MediaType.IMAGE,
                            title = title,
                            thumbnailUrl = rawUrl,
                            suggestedExtension = guessImageExt(photoUrl)
                        )
                    }
                }
            }
            return results
        }

        private fun hasAnyFxMedia(media: JsonObject): Boolean {
            val all = media["all"]?.jsonArray
            val videos = media["videos"]?.jsonArray
            val photos = media["photos"]?.jsonArray
            return (all != null && all.isNotEmpty()) ||
                (videos != null && videos.isNotEmpty()) ||
                (photos != null && photos.isNotEmpty())
        }

        private fun classifyMedia(
            mediaUrl: String,
            rawType: String,
            title: String,
            thumb: String?
        ): MediaInfo {
            val isGif = rawType == "gif" || rawType == "animated_gif" || isTwitterGifUrl(mediaUrl)
            return when {
                isGif -> MediaInfo(
                    downloadUrl = mediaUrl,
                    mediaType = MediaType.GIF,
                    title = title,
                    thumbnailUrl = thumb,
                    suggestedExtension = "mp4",
                    isAnimatedGif = true
                )
                rawType == "video" || (rawType.isEmpty() && mediaUrl.contains(".mp4", ignoreCase = true)) -> MediaInfo(
                    downloadUrl = mediaUrl,
                    mediaType = MediaType.VIDEO,
                    title = title,
                    thumbnailUrl = thumb,
                    suggestedExtension = "mp4"
                )
                else -> {
                    val upgraded = upgradeTwitterImageUrl(mediaUrl)
                    MediaInfo(
                        downloadUrl = upgraded,
                        mediaType = MediaType.IMAGE,
                        title = title,
                        thumbnailUrl = thumb ?: upgraded,
                        suggestedExtension = guessImageExt(upgraded)
                    )
                }
            }
        }

        internal fun upgradeTwitterImageUrl(url: String): String {
            if (!url.contains("pbs.twimg.com/media/", ignoreCase = true)) return url
            return when {
                url.contains("name=", ignoreCase = true) ->
                    url.replace(Regex("""name=[^&]+""", RegexOption.IGNORE_CASE), "name=orig")
                url.contains("?") -> "$url&name=orig"
                else -> "$url?name=orig"
            }
        }

        private fun buildTitle(screenName: String?, text: String?, tweetId: String): String {
            val cleanText = text.orEmpty()
                .replace(urlInTextRegex, "")
                .replace(whitespaceRegex, " ")
                .trim()
            val handle = screenName?.trim()?.takeIf { it.isNotEmpty() }
            val combined = when {
                handle != null && cleanText.isNotEmpty() -> "@$handle - $cleanText"
                handle != null -> "x_${handle}_$tweetId"
                cleanText.isNotEmpty() -> cleanText
                else -> "x_$tweetId"
            }
            return combined.take(80).trim()
        }

        private fun guessImageExt(url: String): String {
            val lower = url.lowercase()
            return when {
                lower.contains("format=png") || lower.substringBefore("?").endsWith(".png") -> "png"
                lower.contains("format=webp") || lower.substringBefore("?").endsWith(".webp") -> "webp"
                lower.contains("format=gif") || lower.substringBefore("?").endsWith(".gif") -> "gif"
                else -> "jpg"
            }
        }
    }
}
