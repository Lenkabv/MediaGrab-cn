package media.grab.os.download

import android.content.Context
import android.util.Log
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import media.grab.os.data.cookies.CookieStore
import media.grab.os.data.model.DownloadFormat
import media.grab.os.data.model.Platform
import java.io.File

/**
 * Wraps yt-dlp (via youtubedl-android). Supports 1000+ sites, accelerates HTTP/HTTPS
 * transfers with aria2c when available, and merges best video+audio with ffmpeg.
 */
object YtDlpEngine {

    private const val TAG = "YtDlpEngine"

    @Volatile private var initialized = false
    @Volatile private var updated = false
    @Volatile private var aria2cReady = false
    @Volatile var lastInitError: String? = null
        private set
    @Volatile var ytdlpVersion: String? = null
        private set

    fun ensureInit(context: Context): Boolean {
        if (initialized) return true
        synchronized(this) {
            if (initialized) return true
            return try {
                val appCtx = context.applicationContext
                YoutubeDL.getInstance().init(appCtx)
                runCatching { FFmpeg.getInstance().init(appCtx) }
                aria2cReady = runCatching { Aria2c.getInstance().init(appCtx) }.isSuccess
                initialized = true
                lastInitError = null
                ytdlpVersion = runCatching { YoutubeDL.getInstance().version(appCtx) }.getOrNull()
                true
            } catch (t: Throwable) {
                lastInitError = t.message
                Log.e(TAG, "yt-dlp init failed", t)
                false
            }
        }
    }

    /** Pull the latest yt-dlp extractors. Safe to call repeatedly; cheap if already current. */
    fun update(context: Context, force: Boolean = false): String {
        if (!ensureInit(context)) return "Engine not available: ${lastInitError ?: "init failed"}"
        if (updated && !force) return "Already updated this session (yt-dlp ${ytdlpVersion ?: "?"})"
        return try {
            val status = YoutubeDL.getInstance()
                .updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.STABLE)
            updated = true
            ytdlpVersion = runCatching { YoutubeDL.getInstance().version(context.applicationContext) }.getOrNull()
            when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Updated to yt-dlp ${ytdlpVersion ?: "latest"}"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Already up to date (yt-dlp ${ytdlpVersion ?: "?"})"
                else -> "Update finished"
            }
        } catch (t: Throwable) {
            Log.w(TAG, "yt-dlp update failed", t)
            "Update failed: ${t.message}"
        }
    }

    data class YtResult(val file: File, val title: String)

    private fun formatSelector(format: DownloadFormat): String = when (format) {
        DownloadFormat.BEST -> "bv*+ba/b"
        DownloadFormat.Q1080 -> "bv*[height<=1080]+ba/b[height<=1080]/b"
        DownloadFormat.Q720 -> "bv*[height<=720]+ba/b[height<=720]/b"
        DownloadFormat.Q480 -> "bv*[height<=480]+ba/b[height<=480]/b"
        DownloadFormat.AUDIO_M4A, DownloadFormat.AUDIO_MP3 -> "bestaudio/best"
        DownloadFormat.GIF -> "bv*[ext=mp4]/bv*/b"
    }

    private fun buildRequest(
        context: Context,
        url: String,
        outputDir: File,
        format: DownloadFormat,
        useAria2c: Boolean,
        recodeToGif: Boolean = false
    ): YoutubeDLRequest = YoutubeDLRequest(url).apply {
        addOption("-o", File(outputDir, "%(title).80s.%(ext)s").absolutePath)
        addOption("--no-playlist")
        addOption("--no-mtime")
        addOption("--restrict-filenames")
        addOption("--no-warnings")
        addOption("--no-part")
        addOption("--concurrent-fragments", "8")
        addOption("--retries", "5")
        addOption("--fragment-retries", "5")
        addOption("--buffer-size", "16K")
        addOption("-f", formatSelector(format))

        if (Platform.fromUrl(url) == Platform.INSTAGRAM) {
            CookieStore.getInstagramCookieFile(context)?.let { cookieFile ->
                addOption("--cookies", cookieFile.absolutePath)
            }
        }

        if (useAria2c && aria2cReady && !format.isAudio && !recodeToGif) {
            addOption("--downloader", "http:aria2c")
            addOption("--downloader", "https:aria2c")
            addOption(
                "--downloader-args",
                "aria2c:-x 8 -s 8 -k 1M --file-allocation=none --max-tries=3 --retry-wait=1"
            )
        }

        when {
            recodeToGif -> addOption("--recode-video", "gif")
            format.isAudio -> {
                addOption("-x")
                addOption("--audio-format", if (format == DownloadFormat.AUDIO_MP3) "mp3" else "m4a")
            }
            else -> addOption("--merge-output-format", "mp4")
        }
    }

    fun download(
        context: Context,
        url: String,
        parentDir: File,
        format: DownloadFormat,
        processId: String,
        onProgress: (Int) -> Unit
    ): YtResult {
        if (!ensureInit(context)) {
            throw IllegalStateException("yt-dlp not available: ${lastInitError ?: "init failed"}")
        }

        val workDir = File(parentDir, "yt_$processId").apply {
            deleteRecursively(); mkdirs()
        }

        val tryAria2c = aria2cReady && !format.isAudio
        val request = buildRequest(context, url, workDir, format, useAria2c = tryAria2c)
        runCatching {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, _ ->
                if (progress >= 0f) onProgress(progress.toInt().coerceIn(0, 100))
            }
        }.onFailure { err ->
            if (!tryAria2c) throw err
            Log.w(TAG, "aria2c download failed, retrying with native yt-dlp downloader: ${err.message}")
            workDir.deleteRecursively()
            workDir.mkdirs()
            val fallbackReq = buildRequest(context, url, workDir, format, useAria2c = false)
            YoutubeDL.getInstance().execute(fallbackReq, "${processId}_native") { progress, _, _ ->
                if (progress >= 0f) onProgress(progress.toInt().coerceIn(0, 100))
            }
        }

        // The merged video (or the extracted audio) is the largest file in the work dir.
        val produced = workDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("yt-dlp produced no file.")

        val title = produced.nameWithoutExtension.replace('_', ' ').trim()
        if (format.isGif) {
            if (GifConverter.isRealGif(produced)) {
                return YtResult(produced, title)
            }
            val converted = runCatching {
                GifConverter.convertToGif(context, produced, workDir)
            }.getOrElse { convErr ->
                Log.w(TAG, "Direct FFmpeg GIF conversion failed, trying yt-dlp --recode-video gif: ${convErr.message}")
                val recodeDir = File(workDir, "recode").apply { mkdirs() }
                val recodeReq = buildRequest(context, url, recodeDir, format, useAria2c = false, recodeToGif = true)
                YoutubeDL.getInstance().execute(recodeReq, "${processId}_gif") { _, _, _ -> }
                val recoded = recodeDir.listFiles()
                    ?.firstOrNull { it.isFile && it.length() > 0 && GifConverter.isRealGif(it) }
                    ?: throw convErr
                produced.delete()
                return YtResult(recoded, title)
            }
            produced.delete()
            return YtResult(converted, title)
        }
        return YtResult(produced, title)
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        runCatching { YoutubeDL.getInstance().destroyProcessById("${processId}_native") }
    }
}
