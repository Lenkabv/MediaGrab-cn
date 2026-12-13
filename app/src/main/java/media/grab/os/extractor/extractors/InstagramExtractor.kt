package media.grab.os.extractor.extractors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import media.grab.os.data.cookies.CookieStore
import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.extractor.ExtractionException
import media.grab.os.extractor.Extractor
import media.grab.os.extractor.MediaInfo
import media.grab.os.extractor.MetaScraper
import media.grab.os.i18n.AppStrings
import media.grab.os.network.HttpClient
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.math.BigInteger
import java.net.URI

class InstagramLoginRequiredException(message: String) : ExtractionException(message)

/**
 * Extracts Instagram Reels, posts, and carousels:
 *  1) If user has signed into Instagram in Settings, queries `/api/v1/media/{id}/info/`
 *     with stored session cookies (supports age/audience-restricted Reels).
 *  2) Otherwise queries Instagram's logged-out GraphQL + embed endpoints and detects
 *     gating cleanly so the UI can guide the user to sign in.
 */
class InstagramExtractor : Extractor {
    override val platform = Platform.INSTAGRAM

    override fun canHandle(url: String) = Platform.fromUrl(url) == Platform.INSTAGRAM

    override fun extract(url: String): List<MediaInfo> {
        val trimmed = url.trim()
        val host = runCatching { URI(trimmed).host?.lowercase() }.getOrNull().orEmpty()
        if (host.contains("cdninstagram.com")) {
            val isVid = trimmed.contains(".mp4", ignoreCase = true)
            return listOf(
                MediaInfo(
                    downloadUrl = trimmed,
                    mediaType = if (isVid) MediaType.VIDEO else MediaType.IMAGE,
                    title = if (isVid) "instagram_video" else "instagram_image",
                    suggestedExtension = if (isVid) "mp4" else guessImageExt(trimmed)
                )
            )
        }

        val shortcode = extractShortcode(trimmed)
        var isGated = false

        if (shortcode != null) {
            val mediaId = shortcodeToMediaId(shortcode)

            // 1) Authenticated private API if session cookies are available
            val cookieHeader = CookieStore.getInstagramCookieHeader()
            if (!cookieHeader.isNullOrBlank()) {
                val csrf = CookieStore.getInstagramCsrfToken().orEmpty()
                val req = Request.Builder()
                    .url("https://www.instagram.com/api/v1/media/$mediaId/info/")
                    .header("User-Agent", HttpClient.DESKTOP_UA)
                    .header("Accept", "application/json, */*")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("X-IG-App-ID", IG_APP_ID)
                    .header("X-CSRFToken", csrf)
                    .header("Cookie", cookieHeader)
                    .header("Referer", "https://www.instagram.com/reel/$shortcode/")
                    .build()
                val body = runCatching {
                    HttpClient.client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.string() else null
                    }
                }.getOrNull()
                if (!body.isNullOrBlank()) {
                    val items = parseMediaInfoJson(body, shortcode)
                    if (items.isNotEmpty()) return items
                }
            }

            // 2) Logged-out session flow (PolarisLoggedOutDesktopWWWPostRootContentQuery)
            val cookieClient = HttpClient.newCookieClient()
            val homeHtml = runCatching {
                cookieClient.newCall(HttpClient.request("https://www.instagram.com/")).execute().use {
                    if (it.isSuccessful) it.body?.string() else null
                }
            }.getOrNull().orEmpty()

            val lsd = Regex("\"LSD\",\\[\\],\\{\"token\":\"([^\"]+)\"\\}")
                .find(homeHtml)?.groupValues?.getOrNull(1)
                ?: Regex("\"l\":\"([^\"]+)\"").find(homeHtml)?.groupValues?.getOrNull(1)
                ?: "AVqbxe3J_YA"

            val rulingBody = runCatching {
                val req = HttpClient.request(
                    "https://www.instagram.com/api/v1/web/get_ruling_for_content/?content_type=MEDIA&target_id=$mediaId",
                    extraHeaders = mapOf(
                        "X-IG-App-ID" to IG_APP_ID,
                        "Referer" to "https://www.instagram.com/reel/$shortcode/"
                    )
                )
                cookieClient.newCall(req).execute().use { if (it.isSuccessful) it.body?.string() else null }
            }.getOrNull()

            if (!rulingBody.isNullOrBlank()) {
                isGated = isRulingGated(rulingBody)
            }

            val csrfCookie = "https://www.instagram.com".toHttpUrlOrNull()?.let { httpUrl ->
                cookieClient.cookieJar.loadForRequest(httpUrl).firstOrNull { it.name == "csrftoken" }?.value
            }.orEmpty()

            val form = FormBody.Builder()
                .add("lsd", lsd)
                .add("fb_api_caller_class", "RelayModern")
                .add("fb_api_req_friendly_name", "PolarisLoggedOutDesktopWWWPostRootContentQuery")
                .add("server_timestamps", "true")
                .add("variables", """{"media_id":"$mediaId"}""")
                .add("doc_id", "27130156389949648")
                .build()

            val gqlReq = Request.Builder()
                .url("https://www.instagram.com/api/graphql")
                .post(form)
                .header("User-Agent", HttpClient.DESKTOP_UA)
                .header("Accept", "*/*")
                .header("X-IG-App-ID", IG_APP_ID)
                .header("X-FB-Friendly-Name", "PolarisLoggedOutDesktopWWWPostRootContentQuery")
                .header("X-CSRFToken", csrfCookie)
                .header("X-FB-LSD", lsd)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", "https://www.instagram.com/reel/$shortcode/")
                .build()

            val gqlBody = runCatching {
                cookieClient.newCall(gqlReq).execute().use { if (it.isSuccessful) it.body?.string() else null }
            }.getOrNull()

            if (!gqlBody.isNullOrBlank()) {
                val gqlItems = parseGraphQlJson(gqlBody, shortcode)
                if (gqlItems.isNotEmpty()) return gqlItems
            }

            // 3) Embed captioned fallback
            val embedHtml = HttpClient.getString("https://www.instagram.com/p/$shortcode/embed/captioned/")
            if (!embedHtml.isNullOrBlank()) {
                val embedItems = parseEmbedHtml(embedHtml, shortcode)
                if (embedItems.isNotEmpty()) return embedItems
            }
        }

        val scraped = runCatching { MetaScraper.scrape(trimmed, mobile = true) }
        scraped.getOrNull()?.let { if (it.isNotEmpty()) return it }

        if (isGated && !CookieStore.hasInstagramSession()) {
            throw InstagramLoginRequiredException(AppStrings.current().instagramLoginRequired)
        }
        throw scraped.exceptionOrNull() ?: ExtractionException("Could not extract Instagram media.")
    }

    companion object {
        private const val IG_APP_ID = "936619743392459"
        private const val SHORTCODE_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val json = Json { ignoreUnknownKeys = true }
        private val shortcodeRegex = Regex(
            """instagram\.com/(?:[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""",
            RegexOption.IGNORE_CASE
        )

        internal fun extractShortcode(url: String): String? =
            shortcodeRegex.find(url)?.groupValues?.getOrNull(1)

        internal fun shortcodeToMediaId(shortcode: String): String {
            var id = BigInteger.ZERO
            val base = BigInteger.valueOf(64L)
            for (ch in shortcode) {
                val idx = SHORTCODE_ALPHABET.indexOf(ch)
                if (idx >= 0) {
                    id = id.multiply(base).add(BigInteger.valueOf(idx.toLong()))
                }
            }
            return id.toString()
        }

        internal fun isRulingGated(rulingBody: String): Boolean {
            val root = runCatching { json.parseToJsonElement(rulingBody).jsonObject }.getOrNull()
            if (root != null) {
                val gating = root["gating_type_thrift"]
                if (gating != null && gating !is JsonNull) return true
                val title = root["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.contains("isn't available to everyone", ignoreCase = true) ||
                    title.contains("Restricted", ignoreCase = true)
                ) {
                    return true
                }
            }
            return rulingBody.contains("isn't available to everyone", ignoreCase = true) ||
                rulingBody.contains("Restricted Video", ignoreCase = true)
        }

        internal fun parseMediaInfoJson(body: String, shortcode: String): List<MediaInfo> {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return emptyList()
            val item = root["items"]?.jsonArray?.firstOrNull()?.jsonObject ?: return emptyList()
            val username = item["user"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
            val caption = item["caption"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            val title = buildTitle(username, caption, shortcode)

            val carousel = item["carousel_media"]?.jsonArray?.takeIf { it.isNotEmpty() }
            val nodes = carousel?.mapNotNull { runCatching { it.jsonObject }.getOrNull() } ?: listOf(item)
            return nodes.mapNotNull { parseMediaNode(it, title) }
        }

        internal fun parseGraphQlJson(body: String, shortcode: String): List<MediaInfo> {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: return emptyList()
            val data = root["data"]?.jsonObject ?: return emptyList()

            val polaris = data["xig_polaris_media"]?.jsonObject
                ?.get("if_not_gated_logged_out")?.jsonObject
            if (polaris != null) {
                val username = polaris["user"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
                val caption = polaris["caption"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
                val title = buildTitle(username, caption, shortcode)
                val carousel = polaris["carousel_media"]?.jsonArray?.takeIf { it.isNotEmpty() }
                val nodes = carousel?.mapNotNull { runCatching { it.jsonObject }.getOrNull() } ?: listOf(polaris)
                val parsed = nodes.mapNotNull { parseMediaNode(it, title) }
                if (parsed.isNotEmpty()) return parsed
            }

            val xdt = data["xdt_shortcode_media"]?.jsonObject ?: return emptyList()
            val username = xdt["owner"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
            val caption = xdt["edge_media_to_caption"]?.jsonObject
                ?.get("edges")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("node")?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            val title = buildTitle(username, caption, shortcode)

            val sidecar = xdt["edge_sidecar_to_children"]?.jsonObject
                ?.get("edges")?.jsonArray?.takeIf { it.isNotEmpty() }
            val nodes = sidecar?.mapNotNull {
                runCatching { it.jsonObject["node"]?.jsonObject }.getOrNull()
            } ?: listOf(xdt)

            return nodes.mapNotNull { node ->
                val isVid = node["is_video"]?.jsonPrimitive?.booleanOrNull == true
                val thumb = node["display_url"]?.jsonPrimitive?.contentOrNull
                val vidUrl = node["video_url"]?.jsonPrimitive?.contentOrNull
                when {
                    isVid && !vidUrl.isNullOrBlank() -> MediaInfo(vidUrl, MediaType.VIDEO, title, thumb, "mp4")
                    !thumb.isNullOrBlank() -> MediaInfo(thumb, MediaType.IMAGE, title, thumb, guessImageExt(thumb))
                    else -> null
                }
            }
        }

        internal fun parseEmbedHtml(html: String, shortcode: String): List<MediaInfo> {
            val title = "ig_$shortcode"
            val vidMatch = Regex("\"video_url\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
                ?: Regex("""<video[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.getOrNull(1)
            if (!vidMatch.isNullOrBlank()) {
                val url = unescapeJsonUrl(vidMatch)
                return listOf(MediaInfo(url, MediaType.VIDEO, title, suggestedExtension = "mp4"))
            }
            val imgMatch = Regex("\"display_url\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1)
            if (!imgMatch.isNullOrBlank()) {
                val url = unescapeJsonUrl(imgMatch)
                return listOf(MediaInfo(url, MediaType.IMAGE, title, thumbnailUrl = url, suggestedExtension = guessImageExt(url)))
            }
            return emptyList()
        }

        private fun parseMediaNode(node: JsonObject, title: String): MediaInfo? {
            val videoUrl = node["video_versions"]?.jsonArray
                ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                ?.maxByOrNull { pixelArea(it) }
                ?.get("url")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }

            val thumbUrl = node["image_versions2"]?.jsonObject
                ?.get("candidates")?.jsonArray
                ?.mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                ?.maxByOrNull { pixelArea(it) }
                ?.get("url")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: node["display_url"]?.jsonPrimitive?.contentOrNull

            return when {
                videoUrl != null -> MediaInfo(videoUrl, MediaType.VIDEO, title, thumbUrl, "mp4")
                thumbUrl != null -> MediaInfo(thumbUrl, MediaType.IMAGE, title, thumbUrl, guessImageExt(thumbUrl))
                else -> null
            }
        }

        private fun pixelArea(obj: JsonObject): Long {
            val w = obj["width"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
            val h = obj["height"]?.jsonPrimitive?.intOrNull?.toLong() ?: 0L
            return w * h
        }

        private fun unescapeJsonUrl(raw: String): String = raw
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .trim()

        private fun buildTitle(username: String?, caption: String?, shortcode: String): String {
            val cleanCaption = caption.orEmpty().replace(Regex("""\s+"""), " ").trim()
            val user = username?.trim()?.takeIf { it.isNotEmpty() }
            val combined = when {
                user != null && cleanCaption.isNotEmpty() -> "@$user - $cleanCaption"
                user != null -> "ig_${user}_$shortcode"
                cleanCaption.isNotEmpty() -> cleanCaption
                else -> "ig_$shortcode"
            }
            return combined.take(80).trim()
        }

        private fun guessImageExt(url: String): String {
            val lower = url.substringBefore("?").lowercase()
            return when {
                lower.endsWith(".png") -> "png"
                lower.endsWith(".webp") -> "webp"
                else -> "jpg"
            }
        }
    }
}
