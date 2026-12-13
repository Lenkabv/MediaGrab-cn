package media.grab.os.ui.login

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import media.grab.os.data.cookies.CookieStore
import media.grab.os.i18n.AppStrings
import media.grab.os.ui.theme.MediaGrabTheme

class InstagramLoginActivity : ComponentActivity() {

    private var savedAndClosing = false

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = AppStrings.current()
        setContent {
            MediaGrabTheme(darkTheme = isSystemInDarkTheme()) {
                var loading by remember { mutableStateOf(true) }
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
                                TextButton(onClick = {
                                    if (!tryCaptureCookies(showToastOnFail = true)) {
                                        // User stays on login page until sessionid is captured
                                    }
                                }) {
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
                                    val cm = CookieManager.getInstance()
                                    cm.setAcceptCookie(true)
                                    cm.setAcceptThirdPartyCookies(this, true)
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.useWideViewPort = true
                                    settings.loadWithOverviewMode = true
                                    webViewClient = object : WebViewClient() {
                                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                            loading = true
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            loading = false
                                            tryCaptureCookies(showToastOnFail = false)
                                        }
                                    }
                                    loadUrl("https://www.instagram.com/accounts/login/")
                                }
                            }
                        )
                        if (loading) {
                            LinearProgressIndicator(modifier = Modifier.align(androidx.compose.ui.Alignment.TopCenter))
                        }
                    }
                }
            }
        }
    }

    private fun tryCaptureCookies(showToastOnFail: Boolean): Boolean {
        if (savedAndClosing) return true
        val cm = CookieManager.getInstance()
        cm.flush()
        val raw = cm.getCookie("https://www.instagram.com").orEmpty()
        if (raw.contains("sessionid=")) {
            val ok = CookieStore.saveInstagramCookiesFromWebView(this, raw)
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
