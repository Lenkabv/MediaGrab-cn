package media.grab.os.download

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Converts short video clips (such as X/Twitter animated GIFs served as MP4) into true
 * animated `.gif` files using the bundled FFmpeg binary from `youtubedl-android`.
 */
object GifConverter {

    private const val TAG = "GifConverter"
    private const val TIMEOUT_SECONDS = 120L

    fun isRealGif(file: File): Boolean {
        if (!file.exists() || file.length() < 6) return false
        val header = ByteArray(6)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        if (read < 6) return false
        val sig = String(header, Charsets.US_ASCII)
        return sig == "GIF87a" || sig == "GIF89a"
    }

    /**
     * Converts [inputVideo] to an animated `.gif`.
     * Passing `maxWidth <= 0` and `fps <= 0` preserves original resolution and frame rate
     * with a 256-color full-statistics palette for maximum GIF quality.
     */
    fun convertToGif(
        context: Context,
        inputVideo: File,
        outputDir: File,
        maxWidth: Int = 0,
        fps: Int = 0
    ): File {
        if (!inputVideo.exists() || inputVideo.length() <= 0) {
            throw IllegalArgumentException("Input video file is missing or empty.")
        }
        YtDlpEngine.ensureInit(context)
        val ffmpeg = findFfmpegBinary(context)
            ?: throw IllegalStateException("FFmpeg binary not found.")

        val ldLibraryPath = buildLdLibraryPath(context)
        if (!outputDir.exists()) outputDir.mkdirs()
        val output = File.createTempFile("gif_", ".gif", outputDir)

        val prefixFilters = mutableListOf<String>()
        if (fps > 0) prefixFilters += "fps=$fps"
        if (maxWidth > 0) prefixFilters += "scale='min($maxWidth,iw)':-1:flags=lanczos"
        val prefix = if (prefixFilters.isEmpty()) "" else prefixFilters.joinToString(",") + ","

        val attempts = listOf(
            // Attempt 1: Maximum quality (native resolution + framerate when maxWidth/fps <= 0)
            listOf(
                ffmpeg.absolutePath,
                "-y",
                "-i", inputVideo.absolutePath,
                "-vf", "${prefix}split[s0][s1];[s0]palettegen=max_colors=256:stats_mode=full[p];[s1][p]paletteuse=dither=sierra2_4a",
                "-loop", "0",
                output.absolutePath
            ),
            // Attempt 2: High-quality fallback capped at 1080px for very large inputs
            listOf(
                ffmpeg.absolutePath,
                "-y",
                "-i", inputVideo.absolutePath,
                "-vf", "scale='min(1080,iw)':-1:flags=lanczos,split[s0][s1];[s0]palettegen=max_colors=256:stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3",
                "-loop", "0",
                output.absolutePath
            ),
            // Attempt 3: Universal compatibility fallback
            listOf(
                ffmpeg.absolutePath,
                "-y",
                "-i", inputVideo.absolutePath,
                "-vf", "scale='min(720,iw)':-1:flags=lanczos",
                "-loop", "0",
                output.absolutePath
            )
        )

        var lastOutput = ""
        for ((index, cmd) in attempts.withIndex()) {
            if (output.exists()) output.delete()
            val (exitCode, logs) = runFfmpeg(cmd, ldLibraryPath)
            lastOutput = logs
            if (exitCode == 0 && output.exists() && output.length() > 0 && isRealGif(output)) {
                return output
            }
            Log.w(TAG, "FFmpeg GIF attempt ${index + 1} failed (exit=$exitCode): ${logs.takeLast(400)}")
        }

        output.delete()
        throw IllegalStateException("FFmpeg GIF conversion failed: ${lastOutput.takeLast(300)}")
    }

    private fun runFfmpeg(command: List<String>, ldLibraryPath: String): Pair<Int, String> {
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        if (ldLibraryPath.isNotBlank()) {
            pb.environment()["LD_LIBRARY_PATH"] = ldLibraryPath
        }
        val process = pb.start()
        val outputBuf = StringBuilder()
        val readerThread = Thread {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (outputBuf.length > 8192) {
                            outputBuf.delete(0, 4096)
                        }
                        outputBuf.append(line).append('\n')
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        val finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            runCatching { readerThread.join(1000) }
            return -1 to "Timed out after ${TIMEOUT_SECONDS}s\n$outputBuf"
        }
        runCatching { readerThread.join(2000) }
        return process.exitValue() to outputBuf.toString()
    }

    private fun findFfmpegBinary(context: Context): File? {
        val candidates = listOf(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
            File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        )
        for (c in candidates) {
            if (c.isFile && c.canExecute()) return c
            if (c.isFile) {
                runCatching { c.setExecutable(true) }
                if (c.canExecute()) return c
            }
        }
        val root = File(context.noBackupFilesDir, "youtubedl-android")
        if (root.exists()) {
            val found = root.walkTopDown()
                .firstOrNull { it.isFile && (it.name == "ffmpeg" || it.name == "libffmpeg.so") }
            if (found != null) {
                runCatching { found.setExecutable(true) }
                return found
            }
        }
        return null
    }

    private fun buildLdLibraryPath(context: Context): String {
        val dirs = listOfNotNull(
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.isDirectory }?.absolutePath,
            File(context.noBackupFilesDir, "youtubedl-android/packages/python/usr/lib").takeIf { it.isDirectory }?.absolutePath,
            File(context.filesDir, "youtubedl-android/packages/ffmpeg/usr/lib").takeIf { it.isDirectory }?.absolutePath,
            context.applicationInfo.nativeLibraryDir?.takeIf { it.isNotBlank() && File(it).isDirectory },
            System.getenv("LD_LIBRARY_PATH")?.takeIf { it.isNotBlank() }
        )
        return dirs.distinct().joinToString(File.pathSeparator)
    }
}
