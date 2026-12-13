package media.grab.os.data.cookies

import android.content.Context
import android.webkit.CookieManager
import java.io.File

/**
 * Persists Instagram session cookies captured from WebView in Netscape cookies.txt format
 * so both [media.grab.os.extractor.extractors.InstagramExtractor] and `yt-dlp --cookies`
 * can access restricted/login-gated Reels.
 */
object CookieStore {

    private const val INSTAGRAM_FILE = "cookies_instagram.txt"

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun igFile(context: Context): File = File(context.filesDir, INSTAGRAM_FILE)

    fun saveInstagramCookiesFromWebView(context: Context, rawCookieHeader: String): Boolean {
        val map = parseCookieHeader(rawCookieHeader)
        if (!map.containsKey("sessionid") || map["sessionid"].isNullOrBlank()) {
            return false
        }
        val content = toNetscapeCookieFile(map)
        igFile(context).writeText(content)
        return true
    }

    fun saveInstagramCookiesFlexible(context: Context, rawInput: String): Boolean {
        val map = parseFlexibleCookieInput(rawInput)
        if (map["sessionid"].isNullOrBlank()) return false
        igFile(context).writeText(toNetscapeCookieFile(map))
        return true
    }

    fun hasInstagramSession(context: Context? = appContext): Boolean {
        val ctx = context ?: return false
        val f = igFile(ctx)
        if (!f.isFile) return false
        return runCatching { f.readText().contains("\tsessionid\t") }.getOrDefault(false)
    }

    fun getInstagramCookieFile(context: Context? = appContext): File? {
        val ctx = context ?: return null
        val f = igFile(ctx)
        return f.takeIf { it.isFile && it.length() > 0 && hasInstagramSession(ctx) }
    }

    fun getInstagramCookieHeader(context: Context? = appContext): String? {
        val file = getInstagramCookieFile(context) ?: return null
        val pairs = runCatching {
            file.readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { line ->
                    val parts = line.split('\t')
                    if (parts.size >= 7) "${parts[5]}=${parts[6]}" else null
                }
        }.getOrNull().orEmpty()
        return pairs.takeIf { it.isNotEmpty() }?.joinToString("; ")
    }

    fun getInstagramCsrfToken(context: Context? = appContext): String? {
        val file = getInstagramCookieFile(context) ?: return null
        return runCatching {
            file.readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .map { it.split('\t') }
                .firstOrNull { it.size >= 7 && it[5] == "csrftoken" }
                ?.get(6)
        }.getOrNull()
    }

    fun clearInstagramCookies(context: Context) {
        runCatching { igFile(context).delete() }
        runCatching {
            CookieManager.getInstance().apply {
                removeAllCookies(null)
                flush()
            }
        }
    }

    internal fun parseFlexibleCookieInput(raw: String): Map<String, String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyMap()

        if (trimmed.contains('\t')) {
            val netscapeMap = LinkedHashMap<String, String>()
            trimmed.lineSequence().forEach { line ->
                val cleanLine = if (line.startsWith("#HttpOnly_", ignoreCase = true)) {
                    line.substring(10)
                } else {
                    line
                }
                if (cleanLine.isBlank() || cleanLine.startsWith("#")) return@forEach
                val parts = cleanLine.split('\t')
                if (parts.size >= 7 && parts[0].contains("instagram.com", ignoreCase = true)) {
                    val name = parts[5].trim()
                    val value = parts[6].trim()
                    if (name.isNotEmpty()) netscapeMap[name] = value
                }
            }
            if (netscapeMap.isNotEmpty()) return netscapeMap
        }

        if (trimmed.contains('=')) {
            val cleaned = trimmed.replaceFirst(Regex("""^cookie:\s*""", RegexOption.IGNORE_CASE), "")
            return parseCookieHeader(cleaned)
        }

        return if (!trimmed.any { it.isWhitespace() || it == ';' }) {
            mapOf("sessionid" to trimmed)
        } else {
            emptyMap()
        }
    }

    internal fun parseCookieHeader(raw: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        raw.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val k = trimmed.substring(0, eq).trim()
                val v = trimmed.substring(eq + 1).trim()
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    internal fun toNetscapeCookieFile(cookies: Map<String, String>): String {
        val expiry = (System.currentTimeMillis() / 1000L) + 365L * 24L * 3600L
        return buildString {
            append("# Netscape HTTP Cookie File\n")
            cookies.forEach { (name, value) ->
                append(".instagram.com\tTRUE\t/\tTRUE\t").append(expiry)
                    .append('\t').append(name).append('\t').append(value).append('\n')
            }
        }
    }
}
