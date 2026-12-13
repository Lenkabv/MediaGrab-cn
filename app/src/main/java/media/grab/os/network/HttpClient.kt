package media.grab.os.network

import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** Shared OkHttp client with tuned connection pooling and browser-like defaults. */
object HttpClient {

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val sharedPool = ConnectionPool(16, 5, TimeUnit.MINUTES)
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(sharedDispatcher)
        .connectionPool(sharedPool)
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /** Creates an isolated cookie-aware client reusing the shared connection pool. */
    fun newCookieClient(): OkHttpClient {
        val jar = object : CookieJar {
            private val store = mutableListOf<Cookie>()

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                synchronized(store) {
                    val now = System.currentTimeMillis()
                    store.removeAll { it.expiresAt < now }
                    for (c in cookies) {
                        store.removeAll { it.name == c.name && it.domain == c.domain && it.path == c.path }
                        if (c.expiresAt >= now) store.add(c)
                    }
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                synchronized(store) {
                    val now = System.currentTimeMillis()
                    store.removeAll { it.expiresAt < now }
                    return store.filter { it.matches(url) }
                }
            }
        }
        return client.newBuilder().cookieJar(jar).build()
    }

    fun request(
        url: String,
        mobile: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap()
    ): Request = Request.Builder()
        .url(url)
        .header("User-Agent", if (mobile) MOBILE_UA else DESKTOP_UA)
        .header("Accept", "*/*")
        .header("Accept-Language", "en-US,en;q=0.9")
        .apply {
            extraHeaders.forEach { (k, v) -> header(k, v) }
        }
        .build()

    fun getString(
        url: String,
        mobile: Boolean = false,
        extraHeaders: Map<String, String> = emptyMap()
    ): String? = runCatching {
        client.newCall(request(url, mobile, extraHeaders)).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else null
        }
    }.getOrNull()

    fun resolveFinalUrl(url: String): String =
        runCatching {
            client.newCall(request(url, mobile = true)).execute().use { it.request.url.toString() }
        }.getOrDefault(url)

    inline fun execute(url: String, mobile: Boolean = false, block: (Response) -> Unit) {
        client.newCall(request(url, mobile)).execute().use(block)
    }
}
