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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import media.grab.os.MediaGrabApp
import media.grab.os.data.model.Download
import media.grab.os.data.model.DownloadFormat
import media.grab.os.data.model.DownloadStatus
import media.grab.os.data.model.MediaType
import media.grab.os.data.model.Platform
import media.grab.os.data.repository.DownloadRepository
import media.grab.os.extractor.ExtractorRegistry
import media.grab.os.extractor.MediaInfo
import media.grab.os.extractor.extractors.InstagramLoginRequiredException
import media.grab.os.i18n.AppStrings
import media.grab.os.notif.NotificationHelper
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service that performs downloads.
 *  1) Fast direct extraction + parallel range downloads for X / Twitter (including batch multi-media
 *     and max-quality GIF conversion) and Instagram Reels / carousels.
 *  2) yt-dlp + aria2c engine (1000+ sites, real video/audio with the chosen quality).
 *  3) Fallback to meta-scraper + OkHttp for pure image posts.
 */
class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val active = AtomicInteger(0)
    private val batchSemaphore = Semaphore(3)
    private lateinit var repo: DownloadRepository

    override fun onCreate() {
        super.onCreate()
        repo = (application as MediaGrabApp).container.downloadRepository
        updateForeground(AppStrings.current().notifDownloading, 0)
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

        // Fast path for X / Twitter and Instagram (multi-media batch, X GIFs, IG Reels)
        if ((platform == Platform.TWITTER || platform == Platform.INSTAGRAM) && !format.isAudio) {
            val fastResult = runCatching {
                val mediaList = ExtractorRegistry.extract(url)
                val selectedList = pickMediaItemsForFormat(mediaList, format)
                val first = selectedList.first()
                val shouldUseDirect = if (platform == Platform.INSTAGRAM) {
                    selectedList.isNotEmpty()
                } else {
                    format.isGif ||
                        selectedList.size > 1 ||
                        first.isAnimatedGif ||
                        first.mediaType == MediaType.GIF ||
                        first.mediaType == MediaType.IMAGE ||
                        format == DownloadFormat.BEST
                }
                if (!shouldUseDirect) {
                    return@runCatching false
                }

                if (selectedList.size == 1) {
                    downloadDirectMedia(item, platform, format, first, notifId)
                } else {
                    val total = selectedList.size
                    for (index in 1 until total) {
                        val subMedia = selectedList[index]
                        val subId = UUID.randomUUID().toString()
                        val subNotifId = subId.hashCode() and 0xFFFF
                        val subTitle = indexedTitle(subMedia.title, platform, index + 1, total)
                        val subType = if (format.isGif || (subMedia.isAnimatedGif && format == DownloadFormat.BEST)) {
                            MediaType.GIF
                        } else {
                            subMedia.mediaType
                        }
                        val subItem = Download(
                            id = subId,
                            url = url,
                            platform = platform,
                            mediaType = subType,
                            title = subTitle,
                            status = DownloadStatus.QUEUED,
                            thumbnailUrl = subMedia.thumbnailUrl
                        )
                        repo.upsert(subItem)
                        active.incrementAndGet()
                        scope.launch {
                            try {
                                batchSemaphore.withPermit {
                                    downloadDirectMedia(subItem, platform, format, subMedia, subNotifId, titleOverride = subTitle)
                                }
                            } catch (t: Throwable) {
                                finishFailure(subItem, t.message ?: "Download failed.", subNotifId)
                            } finally {
                                stopIfIdle()
                            }
                        }
                    }

                    val firstTitle = indexedTitle(first.title, platform, 1, total)
                    runCatching {
                        downloadDirectMedia(item, platform, format, first, notifId, titleOverride = firstTitle)
                    }.onFailure { err ->
                        finishFailure(item, err.message ?: "Download failed.", notifId)
                    }
                }
                true
            }

            if (fastResult.getOrDefault(false)) {
                stopIfIdle()
                return
            }

            val fastErr = fastResult.exceptionOrNull()
            if (fastErr is NoGifMediaException || fastErr is InstagramLoginRequiredException) {
                finishFailure(item, fastErr.message ?: AppStrings.current().noGifOrVideoFound, notifId)
                stopIfIdle()
                return
            }
            if (fastErr != null) {
                android.util.Log.w("DownloadService", "${platform.displayName} fast path failed, falling back to yt-dlp: ${fastErr.message}")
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
                val selected = pickMediaItemsForFormat(mediaList, format).first()
                downloadDirectMedia(item, platform, format, selected, notifId)
            }.onFailure { err ->
                val msg = buildString {
                    append(err.message ?: "Download failed.")
                    if (ytError != null && err !is InstagramLoginRequiredException && err !is NoGifMediaException) {
                        append("  (engine: $ytError)")
                    }
                }
                finishFailure(item, msg, notifId)
            }
        }
        stopIfIdle()
    }

    private class NoGifMediaException(message: String) : IllegalStateException(message)

    private fun pickMediaItemsForFormat(mediaList: List<MediaInfo>, format: DownloadFormat): List<MediaInfo> {
        if (mediaList.isEmpty()) throw IllegalStateException("No media found.")
        return if (format.isGif) {
            val gifs = mediaList.filter { it.isAnimatedGif || it.mediaType == MediaType.GIF }
            if (gifs.isNotEmpty()) return gifs
            val videos = mediaList.filter { it.mediaType == MediaType.VIDEO }
            if (videos.isNotEmpty()) return videos
            throw NoGifMediaException(AppStrings.current().noGifOrVideoFound)
        } else {
            mediaList
        }
    }

    private fun indexedTitle(rawTitle: String, platform: Platform, index: Int, total: Int): String {
        val base = rawTitle.ifBlank { defaultName(platform) }
        return if (total > 1) "$base ($index/$total)" else base
    }

    private fun downloadDirectMedia(
        initialItem: Download,
        platform: Platform,
        format: DownloadFormat,
        media: MediaInfo,
        notifId: Int,
        titleOverride: String? = null
    ) {
        val wantGif = format.isGif || (media.isAnimatedGif && format == DownloadFormat.BEST)
        val resolvedTitle = titleOverride ?: media.title.ifBlank { initialItem.title }
        var item = initialItem.copy(
            status = DownloadStatus.DOWNLOADING,
            title = resolvedTitle,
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

            updateForeground(AppStrings.current().notifConvertingGif, 92)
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
        ParallelDownloader.downloadToFile(url, temp, onProgress = onProgress)
        return temp
    }

    private fun finishSuccess(base: Download, uri: String, notifId: Int) {
        val done = base.copy(
            status = DownloadStatus.COMPLETED, progress = 100,
            localUri = uri, completedAt = System.currentTimeMillis(), errorMessage = null
        )
        repo.upsert(done)
        val detail = String.format(AppStrings.current().notifSavedTo, FileSaver.SUBDIR)
        NotificationHelper.notifyDone(
            this,
            notifId,
            done.title.ifBlank { done.platform.displayName },
            true,
            detail
        )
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
