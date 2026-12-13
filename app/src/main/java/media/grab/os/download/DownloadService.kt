package media.grab.os.download

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import media.grab.os.MediaGrabApp
import media.grab.os.data.model.Download
import media.grab.os.data.model.DownloadFormat
import media.grab.os.data.model.DownloadStatus
import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.data.repository.DownloadRepository
import media.grab.os.extractor.ExtractorRegistry
import media.grab.os.extractor.MediaInfo
import media.grab.os.network.HttpClient
import media.grab.os.notif.NotificationHelper
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service that performs downloads.
 *  1) yt-dlp engine (1000+ sites, real video/audio with the chosen quality).
 *  2) Fallback to meta-scraper + OkHttp for pure image posts.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicInteger(0)
    private lateinit var repo: DownloadRepository

    override fun onCreate() {
        super.onCreate()
        repo = (application as MediaGrabApp).container.downloadRepository
        updateForeground("Starting…", 0)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val url = intent?.getStringExtra(EXTRA_URL)?.trim()
        val formatName = intent?.getStringExtra(EXTRA_FORMAT) ?: DownloadFormat.BEST.name
        val retryId = intent?.getStringExtra(EXTRA_RETRY_ID)
        val format = runCatching { DownloadFormat.valueOf(formatName) }.getOrDefault(DownloadFormat.BEST)
        if (url.isNullOrBlank()) {
            stopIfIdle(); return START_NOT_STICKY
        }
        active.incrementAndGet()
        scope.launch { runDownload(url, format, retryId) }
        return START_NOT_STICKY
    }

    private fun runDownload(url: String, format: DownloadFormat, retryId: String?) {
        val platform = Platform.fromUrl(url)
        val id = retryId ?: UUID.randomUUID().toString()
        val notifId = id.hashCode() and 0xFFFF
        val baseType = when {
            format.isAudio -> MediaType.AUDIO
            format.isGif -> MediaType.GIF
            else -> MediaType.VIDEO
        }

        var item = repo.get(id)?.copy(
            status = DownloadStatus.EXTRACTING, progress = 0, errorMessage = null, mediaType = baseType
        ) ?: Download(
            id = id, url = url, platform = platform,
            status = DownloadStatus.EXTRACTING, mediaType = baseType
        )
        repo.upsert(item)
        updateForeground(platform.displayName, 0)

        // Fast path for X / Twitter: avoids yt-dlp cold start and cleanly detects native GIFs.
        if (platform == Platform.TWITTER && !format.isAudio) {
            val fastResult = runCatching {
                val mediaList = ExtractorRegistry.extract(url)
                val selected = pickMediaForFormat(mediaList, format)
                val shouldUseDirect = format.isGif ||
                    selected.isAnimatedGif ||
                    selected.mediaType == MediaType.GIF ||
                    selected.mediaType == MediaType.IMAGE ||
                    format == DownloadFormat.BEST
                if (!shouldUseDirect) {
                    return@runCatching false
                }
                downloadDirectMedia(item, platform, format, selected, notifId)
                true
            }
            if (fastResult.getOrDefault(false)) {
                stopIfIdle()
                return
            }
            val fastErr = fastResult.exceptionOrNull()
            if (format.isGif && fastErr is NoGifMediaException) {
                finishFailure(item, fastErr.message ?: "No GIF or video found in this X post.", notifId)
                stopIfIdle()
                return
            }
            if (fastErr != null) {
                android.util.Log.w("DownloadService", "Twitter fast path failed, falling back to yt-dlp: ${fastErr.message}")
            }
        }

        var ytError: String? = null
        val ytOk = runCatching {
            item = item.copy(status = DownloadStatus.DOWNLOADING)
            repo.upsert(item)
            val res = YtDlpEngine.download(this, url, cacheDir, format, id) { p ->
                item = item.copy(progress = p)
                repo.upsert(item)
                updateForeground(item.title.ifBlank { platform.displayName }, p)
            }
            val type = when {
                format.isAudio -> MediaType.AUDIO
                format.isGif -> MediaType.GIF
                else -> guessType(res.file.extension)
            }
            val savedUri = FileSaver.saveFile(this, res.file, res.title.ifBlank { defaultName(platform) }, type)
            res.file.parentFile?.deleteRecursively()
            finishSuccess(item.copy(title = res.title, mediaType = type, fileName = res.file.name), savedUri, notifId)
            true
        }.getOrElse {
            ytError = it.message
            android.util.Log.w("DownloadService", "yt-dlp path failed: ${it.message}")
            false
        }

        if (!ytOk) {
            if (format.isAudio) {
                // Audio extraction needs yt-dlp; no meaningful image fallback.
                finishFailure(item, "Audio extraction failed. ${ytError ?: ""}".trim(), notifId)
            } else runCatching {
                item = item.copy(status = DownloadStatus.EXTRACTING)
                repo.upsert(item)
                val mediaList = ExtractorRegistry.extract(url)
                val media = pickMediaForFormat(mediaList, format)
                downloadDirectMedia(item, platform, format, media, notifId)
            }.onFailure { err ->
                val msg = buildString {
                    append(err.message ?: "Download failed.")
                    if (ytError != null) append("  (engine: $ytError)")
                }
                finishFailure(item, msg, notifId)
            }
        }
        stopIfIdle()
    }

    private class NoGifMediaException(message: String) : IllegalStateException(message)

    private fun pickMediaForFormat(mediaList: List<MediaInfo>, format: DownloadFormat): MediaInfo {
        return if (format.isGif) {
            mediaList.firstOrNull { it.isAnimatedGif || it.mediaType == MediaType.GIF }
                ?: mediaList.firstOrNull { it.mediaType == MediaType.VIDEO }
                ?: throw NoGifMediaException("No GIF or video found in this X post.")
        } else {
            mediaList.firstOrNull { it.isAnimatedGif || it.mediaType == MediaType.GIF }
                ?: mediaList.first()
        }
    }

    private fun downloadDirectMedia(
        initialItem: Download,
        platform: Platform,
        format: DownloadFormat,
        media: MediaInfo,
        notifId: Int
    ) {
        val wantGif = format.isGif || (media.isAnimatedGif && format == DownloadFormat.BEST)
        var item = initialItem.copy(
            status = DownloadStatus.DOWNLOADING,
            title = media.title.ifBlank { initialItem.title },
            mediaType = if (wantGif) MediaType.GIF else media.mediaType,
            thumbnailUrl = media.thumbnailUrl
        )
        repo.upsert(item)

        val downloadExt = media.suggestedExtension ?: extOf(media.mediaType)
        val temp = downloadToTemp(media.downloadUrl, downloadExt) { p ->
            item = item.copy(progress = p)
            repo.upsert(item)
            updateForeground(item.title.ifBlank { platform.displayName }, p)
        }

        val baseName = item.title.ifBlank { defaultName(platform) }
        if (wantGif) {
            if (GifConverter.isRealGif(temp)) {
                val saved = FileSaver.saveFile(this, temp, baseName, MediaType.GIF)
                val fileName = FileSaver.buildSafeFileName(baseName, "gif")
                temp.delete()
                finishSuccess(item.copy(mediaType = MediaType.GIF, fileName = fileName), saved, notifId)
                return
            }

            updateForeground("Converting to GIF…", 92)
            val conversion = runCatching { GifConverter.convertToGif(this, temp, cacheDir) }
            val gifFile = conversion.getOrNull()
            if (gifFile != null) {
                temp.delete()
                val saved = FileSaver.saveFile(this, gifFile, baseName, MediaType.GIF)
                val fileName = FileSaver.buildSafeFileName(baseName, "gif")
                gifFile.delete()
                finishSuccess(item.copy(mediaType = MediaType.GIF, fileName = fileName), saved, notifId)
                return
            }

            if (format.isGif) {
                temp.delete()
                throw conversion.exceptionOrNull() ?: IllegalStateException("GIF conversion failed.")
            }

            android.util.Log.w(
                "DownloadService",
                "Auto-GIF conversion failed, saving MP4 instead: ${conversion.exceptionOrNull()?.message}"
            )
            val saved = FileSaver.saveFile(this, temp, baseName, MediaType.VIDEO)
            val fileName = FileSaver.buildSafeFileName(baseName, temp.extension.ifBlank { "mp4" })
            temp.delete()
            finishSuccess(item.copy(mediaType = MediaType.VIDEO, fileName = fileName), saved, notifId)
        } else {
            val saved = FileSaver.saveFile(this, temp, baseName, media.mediaType)
            val fileName = FileSaver.buildSafeFileName(baseName, temp.extension.ifBlank { extOf(media.mediaType) })
            temp.delete()
            finishSuccess(item.copy(mediaType = media.mediaType, fileName = fileName), saved, notifId)
        }
    }

    private fun downloadToTemp(url: String, ext: String, onProgress: (Int) -> Unit): File {
        val temp = File.createTempFile("dl_", ".$ext", cacheDir)
        HttpClient.client.newCall(HttpClient.request(url, mobile = true)).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            val body = resp.body ?: throw IllegalStateException("Empty body")
            val total = body.contentLength()
            body.byteStream().use { input ->
                temp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int; var done = 0L; var lastPct = -1
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read); done += read
                        if (total > 0) {
                            val pct = ((done * 100) / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
        }
        return temp
    }

    private fun finishSuccess(base: Download, uri: String, notifId: Int) {
        val done = base.copy(
            status = DownloadStatus.COMPLETED, progress = 100,
            localUri = uri, completedAt = System.currentTimeMillis(), errorMessage = null
        )
        repo.upsert(done)
        NotificationHelper.notifyDone(this, notifId, done.title.ifBlank { done.platform.displayName },
            true, "Saved to Download/${FileSaver.SUBDIR}/")
    }

    private fun finishFailure(base: Download, message: String, notifId: Int) {
        val failed = base.copy(status = DownloadStatus.FAILED, errorMessage = message)
        repo.upsert(failed)
        NotificationHelper.notifyDone(this, notifId, failed.title.ifBlank { failed.platform.displayName }, false, message)
    }

    private fun updateForeground(title: String, progress: Int) {
        runCatching {
            val n = NotificationHelper.progressNotification(this, title, progress)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NotificationHelper.FOREGROUND_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NotificationHelper.FOREGROUND_ID, n)
            }
        }
    }

    private fun stopIfIdle() {
        if (active.decrementAndGet() <= 0) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
        }
    }

    private fun guessType(ext: String): MediaType = when (ext.lowercase()) {
        "mp4", "webm", "mkv", "mov", "m4v" -> MediaType.VIDEO
        "mp3", "m4a", "aac", "wav", "ogg", "opus" -> MediaType.AUDIO
        "gif" -> MediaType.GIF
        "jpg", "jpeg", "png", "webp" -> MediaType.IMAGE
        else -> MediaType.VIDEO
    }

    private fun extOf(type: MediaType) = when (type) {
        MediaType.VIDEO -> "mp4"
        MediaType.AUDIO -> "m4a"
        MediaType.IMAGE -> "jpg"
        MediaType.GIF -> "gif"
        MediaType.UNKNOWN -> "bin"
    }

    private fun defaultName(platform: Platform) =
        "${platform.displayName.lowercase().replace(Regex("[^a-z0-9]"), "")}_${System.currentTimeMillis()}"

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_FORMAT = "extra_format"
        const val EXTRA_RETRY_ID = "extra_retry_id"

        fun start(context: Context, url: String, format: DownloadFormat = DownloadFormat.BEST, retryId: String? = null) {
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_FORMAT, format.name)
                if (retryId != null) putExtra(EXTRA_RETRY_ID, retryId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }
    }
}
