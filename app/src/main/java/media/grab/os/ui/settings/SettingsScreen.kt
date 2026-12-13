package media.grab.os.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import media.grab.os.data.cookies.CookieStore
import media.grab.os.data.preferences.AccessMode
import media.grab.os.data.preferences.AppLanguage
import media.grab.os.data.preferences.ThemeMode
import media.grab.os.download.YtDlpEngine
import media.grab.os.i18n.LocalStrings
import media.grab.os.i18n.localizedLabel
import media.grab.os.privileged.RootHelper
import media.grab.os.privileged.ShizukuHelper
import media.grab.os.ui.AppViewModel
import media.grab.os.ui.login.InstagramLoginActivity

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val s = LocalStrings.current
    val context = LocalContext.current
    val settings by vm.settings.collectAsState()
    var engineMsg by remember { mutableStateOf("") }
    var updating by remember { mutableStateOf(false) }
    var igLoggedIn by remember { mutableStateOf(CookieStore.hasInstagramSession(context)) }
    var showCookieDialog by remember { mutableStateOf(false) }
    var cookieInput by remember { mutableStateOf("") }

    val igLoginLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        igLoggedIn = CookieStore.hasInstagramSession(context)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(s.settingsTitle, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        SettingsCard(s.appearanceSection) {
            Text(s.languageLabel, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = settings.language == AppLanguage.ZH,
                    onClick = { vm.setLanguage(AppLanguage.ZH) },
                    label = { Text(s.languageZh) }
                )
                FilterChip(
                    selected = settings.language == AppLanguage.EN,
                    onClick = { vm.setLanguage(AppLanguage.EN) },
                    label = { Text(s.languageEn) }
                )
            }
            HorizontalDivider()
            Text(s.themeLabel, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { vm.setTheme(mode) },
                        label = { Text(mode.localizedLabel(s)) }
                    )
                }
            }
        }

        SettingsCard(s.instagramSection) {
            Text(
                s.instagramAccountDesc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = if (igLoggedIn) s.instagramLoggedIn else s.instagramNotLoggedIn,
                style = MaterialTheme.typography.bodySmall,
                color = if (igLoggedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { igLoginLauncher.launch(Intent(context, InstagramLoginActivity::class.java)) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (igLoggedIn) s.instagramReloginBtn else s.instagramLoginBtn)
            }
            OutlinedButton(
                onClick = {
                    cookieInput = ""
                    showCookieDialog = true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(s.instagramImportCookieBtn)
            }
            if (igLoggedIn) {
                TextButton(
                    onClick = {
                        CookieStore.clearInstagramCookies(context)
                        igLoggedIn = false
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(s.instagramLogoutBtn)
                }
            }
        }

        SettingsCard(s.engineSection) {
            Text(
                s.engineDesc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("${s.engineVersionPrefix}${YtDlpEngine.ytdlpVersion ?: s.initializing}", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = {
                    if (!updating) {
                        updating = true; engineMsg = s.updating
                        vm.updateEngine { result -> engineMsg = result; updating = false }
                    }
                },
                enabled = !updating,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (updating) {
                    CircularProgressIndicator(Modifier.padding(end = 8.dp).size(18.dp), strokeWidth = 2.dp)
                    Text(s.updating)
                } else Text(s.updateEngineBtn)
            }
            if (engineMsg.isNotBlank()) {
                Text(engineMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }

        SettingsCard(s.accessSection) {
            Text(
                s.accessDesc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccessMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.accessMode == mode,
                        onClick = { vm.setAccessMode(mode) },
                        label = { Text(mode.localizedLabel(s)) }
                    )
                }
            }
            HorizontalDivider()
            Text("Shizuku: ${ShizukuHelper.statusText()}", style = MaterialTheme.typography.bodySmall)
            Text("Root: ${RootHelper.statusText()}", style = MaterialTheme.typography.bodySmall)
        }

        SettingsCard(s.permissionsSection) {
            OutlinedButton(onClick = { openAppNotificationSettings(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(s.notifSettings)
            }
            OutlinedButton(onClick = { openAccessibilitySettings(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(s.accessibilitySettings)
            }
            OutlinedButton(onClick = { openOverlaySettings(context) }, modifier = Modifier.fillMaxWidth()) {
                Text(s.overlaySettings)
            }
        }

        SettingsCard(s.aboutSection) {
            Text("MediaGrab v1.0.2", style = MaterialTheme.typography.bodyMedium)
            Text(
                s.aboutDesc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = { openUrl(context, "https://github.com/omersusin/MediaGrab") },
                modifier = Modifier.fillMaxWidth()
            ) { Text(s.sourceCodeBtn) }
            OutlinedButton(
                onClick = { openUrl(context, "https://www.gnu.org/licenses/gpl-3.0.html") },
                modifier = Modifier.fillMaxWidth()
            ) { Text(s.licenseBtn) }
        }
    }

    if (showCookieDialog) {
        AlertDialog(
            onDismissRequest = { showCookieDialog = false },
            title = { Text(s.instagramImportCookieTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        s.instagramImportCookieHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = cookieInput,
                        onValueChange = { cookieInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text(s.instagramImportCookiePlaceholder) },
                        maxLines = 6
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (CookieStore.saveInstagramCookiesFlexible(context, cookieInput)) {
                            igLoggedIn = true
                            showCookieDialog = false
                            Toast.makeText(context, s.instagramLoginSuccessToast, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, s.instagramLoginNotYetToast, Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = cookieInput.isNotBlank()
                ) {
                    Text(s.saveBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCookieDialog = false }) {
                    Text(s.cancel)
                }
            }
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

private fun openAppNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    runCatching { context.startActivity(intent) }
}

private fun openAccessibilitySettings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
}

private fun openOverlaySettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(intent) }
}
