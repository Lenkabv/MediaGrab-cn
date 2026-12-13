package media.grab.os.ui.components

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import media.grab.os.data.model.Download
import media.grab.os.data.model.DownloadStatus
import media.grab.os.data.model.MediaType
import media.grab.os.download.MediaOpener
import media.grab.os.i18n.LocalStrings
import media.grab.os.i18n.localizedLabel

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "—"
    val units = arrayOf("B", "KB", "MB", "GB")
    var v = bytes.toDouble(); var i = 0
    while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
    return String.format("%.1f %s", v, units[i])
}

@Composable
fun StatusChip(status: DownloadStatus) {
    val s = LocalStrings.current
    val label = status.localizedLabel(s)
    val color = when (status) {
        DownloadStatus.QUEUED -> Color(0xFF9E9E9E)
        DownloadStatus.EXTRACTING -> Color(0xFFFFB300)
        DownloadStatus.DOWNLOADING -> Color(0xFF3D5AFE)
        DownloadStatus.COMPLETED -> Color(0xFF2E7D32)
        DownloadStatus.FAILED -> Color(0xFFC62828)
    }
    AssistChip(
        onClick = {},
        label = { Text(label) },
        colors = AssistChipDefaults.assistChipColors(labelColor = color)
    )
}

@Composable
fun DownloadRow(
    item: Download,
    onRetry: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    val s = LocalStrings.current
    val context = LocalContext.current
    val isCompleted = item.status == DownloadStatus.COMPLETED && !item.localUri.isNullOrBlank()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .let { mod ->
                if (isCompleted) mod.clickable { MediaOpener.openFile(context, item) } else mod
            },
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MediaThumbnail(item)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = item.title.ifBlank { item.url },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${item.platform.displayName} · ${item.mediaType.localizedLabel(s)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(8.dp))
                StatusChip(item.status)
            }
            if (item.status == DownloadStatus.DOWNLOADING || item.status == DownloadStatus.EXTRACTING) {
                LinearProgressIndicator(
                    progress = { item.progress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                )
            }
            if (item.status == DownloadStatus.FAILED && !item.errorMessage.isNullOrBlank()) {
                Text(
                    text = item.errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 4.dp),
                    maxLines = 3, overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                if (isCompleted) {
                    IconButton(onClick = { MediaOpener.openFile(context, item) }) {
                        Icon(Icons.Filled.OpenInNew, contentDescription = s.openFile)
                    }
                    IconButton(onClick = { MediaOpener.shareFile(context, item) }) {
                        Icon(Icons.Filled.Share, contentDescription = s.shareFile)
                    }
                }
                if (item.status == DownloadStatus.FAILED) {
                    IconButton(onClick = { onRetry(item.id) }) {
                        Icon(Icons.Filled.Refresh, contentDescription = s.retry)
                    }
                }
                IconButton(onClick = { onDelete(item.id) }) {
                    Icon(Icons.Filled.Delete, contentDescription = s.delete)
                }
            }
        }
    }
}

@Composable
private fun MediaThumbnail(item: Download) {
    val icon = when (item.mediaType) {
        MediaType.GIF -> Icons.Filled.Gif
        MediaType.VIDEO -> Icons.Filled.Movie
        MediaType.AUDIO -> Icons.Filled.MusicNote
        MediaType.IMAGE, MediaType.UNKNOWN -> Icons.Filled.Image
    }
    val model: Any? = when {
        !item.thumbnailUrl.isNullOrBlank() -> item.thumbnailUrl
        item.status == DownloadStatus.COMPLETED &&
            (item.mediaType == MediaType.IMAGE || item.mediaType == MediaType.GIF) &&
            !item.localUri.isNullOrBlank() -> Uri.parse(item.localUri)
        else -> null
    }
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp)
        )
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
