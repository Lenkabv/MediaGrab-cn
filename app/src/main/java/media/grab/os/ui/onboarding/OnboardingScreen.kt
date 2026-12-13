package media.grab.os.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import media.grab.os.i18n.LocalStrings
import media.grab.os.ui.AppViewModel

@Composable
fun OnboardingScreen(vm: AppViewModel, onDone: () -> Unit) {
    val s = LocalStrings.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            FilledTonalButton(onClick = { vm.toggleLanguage() }) {
                Icon(Icons.Filled.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.langToggleShort)
            }
        }
        Icon(
            Icons.Filled.CloudDownload, contentDescription = null,
            modifier = Modifier.size(96.dp).padding(top = 8.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Text(s.onboardingTitle, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(s.onboardingDesc, style = MaterialTheme.typography.bodyMedium)
        Feature(s.onboardingF1Title, s.onboardingF1Body)
        Feature(s.onboardingF2Title, s.onboardingF2Body)
        Feature(s.onboardingF3Title, s.onboardingF3Body)
        Button(onClick = onDone, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Text(s.getStarted)
        }
    }
}

@Composable
private fun Feature(title: String, body: String) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
