package media.grab.os

import android.app.Application
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import media.grab.os.data.cookies.CookieStore
import media.grab.os.di.AppContainer
import media.grab.os.download.YtDlpEngine
import media.grab.os.notif.NotificationHelper
import kotlin.concurrent.thread

class MediaGrabApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        CookieStore.init(this)
        container = AppContainer(this)
        NotificationHelper.ensureChannel(this)
        // Load persisted language into AppStrings immediately and warm up yt-dlp off main thread.
        thread(start = true, isDaemon = true) {
            runCatching { runBlocking { container.userPreferences.settings.first() } }
            runCatching {
                if (YtDlpEngine.ensureInit(this)) {
                    runCatching { YtDlpEngine.update(this) }
                }
            }
        }
    }
}
