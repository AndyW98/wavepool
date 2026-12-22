package app.stillwater.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.phone.PhoneControlConnection
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

/** What Settings → AI → Phone control says and offers (#86). Pure, so each state is tested without the UI. */
data class PhoneControlCard(
    val status: String,
    /** Steps for Android 13+'s restricted settings, shown while the service is off; null otherwise. */
    val restrictedHelp: String? = null,
    /** Shown when Advanced Protection is on (Android 16+). */
    val advancedProtection: String? = null,
    val showAppInfo: Boolean = false,
    /** The kill switch: shown while any sandbox grants phone control or the service is on. */
    val showStop: Boolean = false,
)

/** The disclosure shown before the owner turns on Android's Accessibility setting (policy review §5.3). */
const val PHONE_CONTROL_DISCLOSURE =
    "Wave Pool can read the text on your screen when a chat in a sandbox you allowed asks for it. What it reads is sent to " +
        "that chat's model: your AI provider, or nothing leaves this phone if the sandbox uses On-device model only. " +
        "Password fields are never read, and neither are Wave Pool itself, the lock screen, or banking, password-manager " +
        "and authenticator apps. It taps and types only for a sandbox set to Read and act. You can stop it at any time."

const val RESTRICTED_SETTINGS_HELP =
    "Android 13 and later restrict Accessibility for apps installed from an APK. If Android says the setting is " +
        "restricted: open App info, tap ⋮ (More), choose Allow restricted settings and confirm, then come back and " +
        "turn on Wave Pool phone control in Accessibility. On some phones the option appears only after a first blocked try."

const val ADVANCED_PROTECTION_HELP =
    "Advanced Protection is on, which may allow only verified accessibility tools. Wave Pool isn't one, so Android may " +
        "not let you turn phone control on while Advanced Protection is on."

fun phoneControlCard(
    serviceEnabled: Boolean, connected: Boolean, anyGrant: Boolean, sdk: Int, advancedProtection: Boolean = false,
): PhoneControlCard {
    val on = serviceEnabled || connected
    val status = when {
        !on -> "Off in Android. To use it, turn on Wave Pool phone control in Accessibility settings, then choose " +
            "Read screen for a sandbox below."
        !connected -> "On in Android, starting…"
        !anyGrant -> "On in Android, but no sandbox allows it, so it reads nothing. Choose Read screen for a sandbox below."
        else -> "On. Chats in sandboxes that allow it can read your screen; a notification shows while it's on."
    }
    val restricted = !on && sdk >= Build.VERSION_CODES.TIRAMISU
    return PhoneControlCard(
        status = status,
        restrictedHelp = RESTRICTED_SETTINGS_HELP.takeIf { restricted },
        advancedProtection = ADVANCED_PROTECTION_HELP.takeIf { advancedProtection && !on },
        showAppInfo = restricted,
        showStop = on || anyGrant,
    )
}

/** Whether Android lists Wave Pool's accessibility service as turned on. */
internal fun phoneControlServiceEnabled(context: Context): Boolean = PhoneControlConnection.enabledIn(
    Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
    PhoneControlConnection.component(context),
)

/** Whether Advanced Protection (Android 16+) is on; false when Android can't say. */
internal fun advancedProtectionEnabled(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
    return runCatching {
        context.getSystemService(android.security.advancedprotection.AdvancedProtectionManager::class.java)
            ?.isAdvancedProtectionEnabled == true
    }.getOrDefault(false)
}

/**
 * Settings → AI → Phone control (#86): what it does, Android's Accessibility switch (with the restricted-settings steps
 * for APK installs), its status and the kill switch. Shown only while AI is on.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhoneControlSection() {
    val c = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    // The Accessibility switch changes outside Wave Pool: look again whenever Settings comes back.
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val connected by c.phoneControl.connected.collectAsStateWithLifecycle()
    val anyGrant by remember { c.sandboxes.observeAnyPhoneControl() }.collectAsStateWithLifecycle(false)
    val enabled = remember(refresh, connected) { phoneControlServiceEnabled(context) }
    val protected = remember(refresh) { advancedProtectionEnabled(context) }
    val card = phoneControlCard(enabled, connected, anyGrant, Build.VERSION.SDK_INT, protected)

    SectionLabel("Phone control", Modifier.padding(top = 12.dp))
    SettingsCard {
        Text(PHONE_CONTROL_DISCLOSURE, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        Text(card.status, style = MaterialTheme.typography.bodyMedium)
        card.advancedProtection?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.Danger) }
        card.restrictedHelp?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }) { Text("Accessibility settings") }
            if (card.showAppInfo) TextButton(onClick = {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }
            }) { Text("App info") }
            if (card.showStop) TextButton(onClick = { scope.launch { c.phoneControl.stop() } }) {
                Text("Stop phone control", color = Sw.Danger)
            }
        }
    }
}
