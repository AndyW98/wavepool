package app.stillwater.ui.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.ProgressButton
import app.stillwater.ui.theme.Sw
import app.stillwater.update.AndroidUpdates
import app.stillwater.update.AppUpdate
import app.stillwater.update.AppUpdates
import app.stillwater.update.RELEASES_WEB
import app.stillwater.update.UpdateCheck
import app.stillwater.update.UpdateException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

private data class UpdatesState(
    val prereleases: Boolean,
    val checking: Boolean = false,
    val progress: Float? = null,
    val available: AppUpdate? = null,
    val verified: File? = null,
    val message: String? = null,
) {
    val busy get() = checking || progress != null
}

private class UpdatesViewModel(
    context: Context,
    http: OkHttpClient,
    val platform: AndroidUpdates,
) : ViewModel() {
    private val prefs = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    private val client by lazy { AppUpdates(http, context.cacheDir, platform.installed(), platform::inspect) }
    private val _state = MutableStateFlow(UpdatesState(prefs.getBoolean("prereleases", false)))
    val state = _state.asStateFlow()
    private var operation: Job? = null

    fun setPrereleases(enabled: Boolean) {
        if (_state.value.busy) return
        prefs.edit().putBoolean("prereleases", enabled).apply()
        _state.value = UpdatesState(enabled)
    }

    fun check() {
        val prereleases = _state.value.prereleases
        if (_state.value.busy) return
        _state.value = UpdatesState(prereleases, checking = true)
        operation = viewModelScope.launch {
            try {
                _state.value = when (val result = client.check(Build.SUPPORTED_ABIS.toList(), prereleases)) {
                    UpdateCheck.Current -> UpdatesState(prereleases, message = "Wave Pool is up to date.")
                    UpdateCheck.NoCompatiblePackage -> UpdatesState(prereleases, message = "No compatible APK is available for the newer releases.")
                    is UpdateCheck.Available -> UpdatesState(prereleases, available = result.update)
                }
            } catch (e: UpdateException) {
                _state.value = UpdatesState(prereleases, message = e.message)
            } finally {
                _state.update { it.copy(checking = false) }
            }
        }
    }

    fun download(update: AppUpdate) {
        if (_state.value.busy || _state.value.available != update) return
        _state.update { it.copy(progress = 0f, message = null, verified = null) }
        operation = viewModelScope.launch {
            try {
                val file = client.download(update) { progress -> _state.update { it.copy(progress = progress) } }
                _state.update { it.copy(verified = file) }
            } catch (e: CancellationException) {
                message("Download cancelled.")
                throw e
            } catch (e: IOException) {
                message(if (e is UpdateException) e.message.orEmpty() else "Couldn't save the update on this device.")
            } finally {
                _state.update { it.copy(progress = null) }
            }
        }
    }

    fun cancelDownload() { operation?.cancel() }

    fun message(text: String) { _state.update { it.copy(message = text) } }
}

@Composable
internal fun UpdatesSection() {
    val c = appContainer()
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val platform = remember(context.applicationContext) { AndroidUpdates(context.applicationContext) }
    if (remember(platform) { platform.usesStoreOrPolicy() }) {
        Text("Get updates through the store or device administrator that installed Wave Pool.", color = Sw.TextMuted)
        return
    }
    val vm: UpdatesViewModel = viewModel {
        UpdatesViewModel(context.applicationContext, c.http, platform)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    AiToggle("Include prereleases", state.prereleases, enabled = !state.busy, onChange = vm::setPrereleases)
    ProgressButton(
        "Check for updates", onClick = vm::check, running = state.checking,
        runningLabel = "Checking for updates…", enabled = !state.busy,
    )
    val update = state.available
    if (update != null) {
        Text(
            buildList {
                add("Wave Pool ${update.version}")
                if (update.prerelease) add("Prerelease")
                update.date?.let(::add)
                add("${(update.apk.size / 1_000_000.0).roundToInt()} MB")
            }.joinToString(" · "),
            style = MaterialTheme.typography.titleSmall,
        )
        if (update.notes.isNotBlank()) {
            Text(
                update.notes.trim().take(2_000), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
                maxLines = 10, overflow = TextOverflow.Ellipsis,
            )
        }
        val progress = state.progress
        val verified = state.verified
        if (verified == null) {
            ProgressButton(
                "Download update", onClick = { vm.download(update) },
                running = progress != null, progress = progress, onCancel = vm::cancelDownload,
                runningLabel = "Downloading ${((progress ?: 0f) * 100).roundToInt()}%",
            )
        } else {
            ProgressButton("Install update", onClick = {
                runCatching {
                    val intent = vm.platform.installIntent(verified)
                    context.startActivity(intent)
                    if (intent.action == Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES) {
                        vm.message("Allow installs from Wave Pool, then return and tap Install update again.")
                    }
                }.onFailure { error ->
                    vm.message((error as? UpdateException)?.message ?: "Couldn't open Android's installer.")
                }
            })
        }
    }
    TextButton(onClick = {
        runCatching { uri.openUri(update?.releaseUrl ?: RELEASES_WEB) }
            .onFailure { vm.message("Couldn't open the release page.") }
    }) { Text("GitHub release notes") }
    state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted) }
}
