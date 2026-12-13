package media.grab.os.ui.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import media.grab.os.data.cookies.CookieStore
import media.grab.os.i18n.AppStrings
import media.grab.os.network.HttpClient
import media.grab.os.ui.theme.MediaGrabTheme

class InstagramLoginActivity : ComponentActivity() {

    private var savedAndClosing = false
    private var webViewRef: WebView? = null

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = AppStrings.current()
        setContent {
            MediaGrabTheme(darkTheme = isSystemInDarkTheme()) {
                var loading by remember { mutableStateOf(true) }
                var progress by remember { mutableIntStateOf(0) }
                var desktopMode by remember { mutableStateOf(false) }
                var errorText by remember { mutableStateOf<String?>(null) }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text(s.instagramLoginTitle) },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.Filled.Close, contentDescription = s.cancel)
                                }
                            },
                            actions = {
                                IconButton(onClick = {
                                    errorText = null
                                    webViewRef?.reload()
                                }) {
                                    Icon(Icons.Filled.Refresh, contentDescription = s.reload)
                                }
                                IconButton(onClick = {
                                    desktopMode = !desktopMode
                                    errorText = null
                                    webViewRef?.apply {
                                        settings.userAgentString =
                                            if (desktopMode) HttpClient.DESKTOP_UA else HttpClient.MOBILE_UA
                                        reload()
                                    }
                                }) {
                                    Icon(
                                        imageVector = if (desktopMode) Icons.Filled.PhoneAndroid else Icons.Filled.DesktopWindows,
                                        contentDescription = if (desktopMode) s.switchMobileMode else s.switchDesktopMode
                                    )
                                }
                                TextButton(onClick = { tryCaptureCookies(showToastOnFail = true) }) {
                                    Text(s.instagramLoginDone)
                                }
                            }
                        )
                    }
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                    val cm = CookieManager.getInstance()
                                    cm.setAcceptCookie(true)
                                    cm.setAcceptThirdPartyCookies(this, true)

                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        databaseEnabled = true
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        javaScriptCanOpenWindowsAutomatically = true
                                        setSupportMultipleWindows(false)
                                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        cacheMode = WebSettings.LOAD_DEFAULT
                                        userAgentString = HttpClient.MOBILE_UA
                                    }

                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                            progress = newProgress
                                            loading = newProgress < 100
                                        }
                                    }

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): Boolean {
                                            val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                            // Keep navigation inside WebView for http(s); block intent:// / instagram:// deep links
                                            return scheme != "http" && scheme != "https"
                                        }

                                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                            errorText = null
                                            loading = true
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            loading = false
                                            tryCaptureCookies(showToastOnFail = false)
                                        }

                                        override fun doUpdateVisitedHistory(
                                            view: WebView?,
                                            url: String?,
                                            isReload: Boolean
                                        ) {
                                            super.doUpdateVisitedHistory(view, url, isReload)
                                            tryCaptureCookies(showToastOnFail = false)
                                        }

                                        override fun onReceivedError(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                            error: WebResourceError?
                                        ) {
                                            if (request?.isForMainFrame == true) {
                                                loading = false
                                                errorText = error?.description?.toString() ?: "Error"
                                            }
                                        }
                                    }

                                    webViewRef = this
                                    loadUrl("https://www.instagram.com/accounts/login/")
                                }
                            }
                        )

                        Column(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                            if (loading) {
                                LinearProgressIndicator(
                                    progress = { (progress.coerceIn(0, 100)) / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            errorText?.let { err ->
                                Card(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.errorContainer
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${s.webLoadErrorPrefix}$err",
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = {
                                            errorText = null
                                            webViewRef?.reload()
                                        }) {
                                            Text(s.reload)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        webViewRef?.apply {
            stopLoading()
            destroy()
        }
        webViewRef = null
        super.onDestroy()
    }

    private fun tryCaptureCookies(showToastOnFail: Boolean): Boolean {
        if (savedAndClosing) return true
        val cm = CookieManager.getInstance()
        cm.flush()
        val combined = listOfNotNull(
            cm.getCookie("https://www.instagram.com"),
            cm.getCookie("https://instagram.com")
        ).filter { it.isNotBlank() }.joinToString("; ")

        if (combined.contains("sessionid=")) {
            val ok = CookieStore.saveInstagramCookiesFromWebView(this, combined)
            if (ok) {
                savedAndClosing = true
                Toast.makeText(this, AppStrings.current().instagramLoginSuccessToast, Toast.LENGTH_SHORT).show()
                setResult(RESULT_OK)
                finish()
                return true
            }
        }
        if (showToastOnFail) {
            Toast.makeText(this, AppStrings.current().instagramLoginNotYetToast, Toast.LENGTH_SHORT).show()
        }
        return false
    }
}
