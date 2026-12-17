package app.stillwater.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.lock.LockTimeout
import app.stillwater.lock.canUseAppLock
import app.stillwater.lock.promptUnlock
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.theme.Sw

@Composable
fun ColumnScope.AppLockSection() {
    val lock = appContainer().appLock
    val p by lock.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val available = canUseAppLock(context)

    SectionLabel("Privacy", Modifier.padding(top = 12.dp))
    SettingsCard {
        ToggleRow(
            "App lock",
            if (available) "Ask for your fingerprint, face or screen lock to open Wave Pool."
            else "Set up a screen lock (PIN, pattern or password) in Android settings to use this.",
            p.enabled,
        ) { on ->
            if (!on) lock.update { it.copy(enabled = false) }
            // Confirm it works before turning it on, so you can't lock yourself out.
            else if (available) (activity as? FragmentActivity)?.let { a -> promptUnlock(a, onSuccess = { lock.update { it.copy(enabled = true) } }) }
        }
        if (p.enabled) {
            Row(Modifier.padding(top = 4.dp)) {
                SingleChoiceSegmentedButtonRow {
                    LockTimeout.entries.forEachIndexed { i, t ->
                        SegmentedButton(
                            selected = p.timeout == t, onClick = { lock.update { it.copy(timeout = t) } },
                            shape = SegmentedButtonDefaults.itemShape(i, LockTimeout.entries.size),
                        ) { Text(t.label, style = MaterialTheme.typography.labelMedium) }
                    }
                }
            }
        }
        ToggleRow(
            "Hide in recent apps",
            "Blank Wave Pool in the app switcher. Also blocks screenshots.",
            p.hideInRecents,
        ) { on -> lock.update { it.copy(hideInRecents = on) } }
        if (!available && !p.enabled) Text("App lock unavailable on this device right now.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
    }
}
