package app.stillwater.lock

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import app.stillwater.ui.theme.Sw

/** Biometrics with the device PIN/pattern/password as fallback. */
const val LOCK_AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL

fun canUseAppLock(activity: android.content.Context): Boolean =
    BiometricManager.from(activity).canAuthenticate(LOCK_AUTHENTICATORS) == BiometricManager.BIOMETRIC_SUCCESS

fun promptUnlock(activity: FragmentActivity, onSuccess: () -> Unit, onError: (String) -> Unit = {}) {
    val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onError(errString.toString())
    })
    prompt.authenticate(
        BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock Wave Pool")
            .setAllowedAuthenticators(LOCK_AUTHENTICATORS)
            .build(),
    )
}

/** Covers the app until the user authenticates. */
@Composable
fun LockScreen(onUnlocked: () -> Unit) {
    val activity = androidx.activity.compose.LocalActivity.current as? FragmentActivity
    var message by remember { mutableStateOf<String?>(null) }
    fun ask() { activity?.let { promptUnlock(it, onUnlocked) { e -> message = e } } }
    LaunchedEffect(Unit) { ask() }
    // Back leaves the app rather than reaching the screens underneath.
    androidx.activity.compose.BackHandler { activity?.moveTaskToBack(true) }
    Column(
        Modifier.fillMaxSize().background(Sw.Rail)
            // Swallow every touch so nothing under the lock screen can be used.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
    ) {
        Icon(Icons.Rounded.Lock, null, tint = Sw.Accent, modifier = Modifier.size(48.dp))
        Text("Wave Pool is locked", style = MaterialTheme.typography.titleLarge, color = Sw.Text)
        message?.let { Text(it, color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall) }
        Button(onClick = ::ask, shape = MaterialTheme.shapes.medium) { Text("Unlock") }
    }
}
