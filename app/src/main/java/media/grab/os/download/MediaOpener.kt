package media.grab.os.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import media.grab.os.data.model.Download
import media.grab.os.i18n.AppStrings
import java.io.File

/** Helpers for opening and sharing completed downloads safely across Android versions. */
object MediaOpener {

    fun openFile(context: Context, item: Download) {
        val s = AppStrings.current()
        val uri = resolveUri(context, item.localUri)
        if (uri == null) {
            Toast.makeText(context, s.fileMissingToast, Toast.LENGTH_SHORT).show()
            return
        }
        val ext = item.fileName.substringAfterLast('.', "")
        val mime = FileSaver.mimeFor(item.mediaType, ext)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, s.cannotOpenToast, Toast.LENGTH_SHORT).show()
        }
    }

    fun shareFile(context: Context, item: Download) {
        val s = AppStrings.current()
        val uri = resolveUri(context, item.localUri)
        if (uri == null) {
            Toast.makeText(context, s.fileMissingToast, Toast.LENGTH_SHORT).show()
            return
        }
        val ext = item.fileName.substringAfterLast('.', "")
        val mime = FileSaver.mimeFor(item.mediaType, ext)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, s.shareFile).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(chooser)
        }.onFailure {
            Toast.makeText(context, s.cannotShareToast, Toast.LENGTH_SHORT).show()
        }
    }

    private fun resolveUri(context: Context, localUri: String?): Uri? {
        if (localUri.isNullOrBlank()) return null
        val parsed = Uri.parse(localUri)
        if (parsed.scheme == "content") return parsed
        val file = if (parsed.scheme == "file") {
            parsed.path?.let { File(it) }
        } else {
            File(localUri)
        }
        if (file == null || !file.exists()) return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }
}
