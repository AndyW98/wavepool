package app.stillwater.ui.browser

import android.content.ActivityNotFoundException
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.browser.BrowserDownloadEvent
import app.stillwater.ai.browser.BrowserDownloads
import app.stillwater.ai.browser.BrowserPage
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.browser.WebViewBrowserPage
import app.stillwater.ui.shell.PanelGap
import app.stillwater.ui.theme.Sw
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
/**
 * The browser in place of the current screen. [onHide] (#90) puts the screen back and keeps the session running; the
 * Tools menu's Browser, or the assistant using the page, shows it again. **End browser session** ends it.
 */
internal fun BrowserPane(page: BrowserPage, session: BrowserSession, modifier: Modifier = Modifier, onHide: (() -> Unit)? = null) {
    val pageState by page.state.collectAsStateWithLifecycle()
    val owner by session.ownerInControl.collectAsStateWithLifecycle()
    val sandbox by session.sandbox.collectAsStateWithLifecycle()
    val webPage = page as? WebViewBrowserPage
    val pageUrl = pageState?.url?.takeUnless { it == "about:blank" }.orEmpty()
    var address by remember(page) { mutableStateOf(pageUrl) }
    var focused by remember { mutableStateOf(false) }
    var badAddress by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val debug by app.stillwater.ui.appContainer().debugSettings.enabled.collectAsStateWithLifecycle()
    var details by remember { mutableStateOf<String?>(null) }
    details?.let { text ->
        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { details = null },
            title = { Text("Browser details") },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { details = null }) { Text("Close") } },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                    details = null
                }) { Text("Copy") }
            },
            containerColor = Sw.Sidebar,
        )
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(pageUrl, focused) { if (!focused) address = pageUrl }
    val go = {
        val url = browserAddress(address)
        badAddress = url == null && address.isNotBlank()
        if (url != null) {
            focus.clearFocus()
            session.takeOver()
            webPage?.ownerOpen(url)
        }
    }

    Column(modifier.fillMaxSize().background(Sw.Content)) {
        Row(
            Modifier.fillMaxWidth().background(Sw.Card).padding(horizontal = PanelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            onHide?.let { BrowserButton(Icons.Rounded.Close, "Hide browser", it) }
            BrowserButton(Icons.AutoMirrored.Rounded.ArrowBack, "Back") { session.takeOver(); webPage?.ownerNavigate("back") }
            BrowserButton(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") { session.takeOver(); webPage?.ownerNavigate("forward") }
            BrowserButton(Icons.Rounded.Refresh, "Reload") { session.takeOver(); webPage?.ownerNavigate("reload") }
            BrowserButton(Icons.Rounded.Stop, "Stop loading") { webPage?.ownerStop() }
            // #25: whose sign-ins this page uses.
            sandbox?.let {
                Text(
                    it.name, Modifier.padding(start = PanelGap),
                    style = MaterialTheme.typography.labelSmall, color = Sw.TextDim, maxLines = 1,
                )
            }
            if (pageState?.title?.isNotBlank() == true) {
                Text(
                    pageState?.title.orEmpty(), Modifier.weight(1f).padding(start = PanelGap),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            } else {
                Box(Modifier.weight(1f))
            }
            Box {
                BrowserButton(Icons.Rounded.MoreVert, "Browser options") { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("End browser session") }, onClick = { menu = false; session.end() })
                    if (debug && webPage != null) {
                        DropdownMenuItem(text = { Text("Browser details") }, onClick = { menu = false; details = webPage.diagnostics().format() })
                    }
                }
            }
        }
        OutlinedTextField(
            value = address,
            onValueChange = { address = it; badAddress = false },
            modifier = Modifier.fillMaxWidth().padding(horizontal = PanelGap).onFocusChanged { focused = it.isFocused },
            label = { Text("Address or search") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go() }),
            trailingIcon = { BrowserButton(Icons.Rounded.Search, "Go", go) },
            isError = badAddress,
            supportingText = if (badAddress) ({ Text("Enter an HTTP or HTTPS address.") }) else null,
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = PanelGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val status = when {
                owner -> "You're in control"
                pageState?.challenge == true -> "Robot check · Take over to continue"
                else -> "Assistant is browsing…"
            }
            Text(status, Modifier.weight(1f), color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
            if (owner) TextButton(onClick = session::handBack) { Text("Hand back") }
            else TextButton(onClick = session::takeOver) { Text("Take over") }
        }
        if (pageState?.download != null) {
            Text(
                "Downloads are saved in ${sandbox?.name ?: "the sandbox"} › ${BrowserDownloads.FOLDER}, not your library.",
                Modifier.padding(horizontal = PanelGap, vertical = 4.dp), color = Sw.TextMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        HorizontalDivider(color = Sw.Hairline)
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (webPage != null) key(webPage) { BrowserViewport(webPage) }
            else Text(pageState?.title ?: "Enter an address or search", Modifier.align(Alignment.Center), color = Sw.TextMuted)
        }
    }
}

/** #27: the snackbar for a browser download: where it is going, where it went, or why it didn't. */
internal fun browserDownloadMessage(event: BrowserDownloadEvent): String = when (event) {
    is BrowserDownloadEvent.Started -> "Downloading ${event.name} to ${event.sandbox.name} › ${BrowserDownloads.FOLDER}…"
    is BrowserDownloadEvent.Saved ->
        "Saved ${event.path.substringAfterLast('/')} in ${event.sandbox.name} › ${event.path.substringBeforeLast('/', "").ifEmpty { "top folder" }}. " +
            "Copy it to your library from there."
    is BrowserDownloadEvent.Failed -> event.message
}

@Composable
private fun BrowserButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = label, tint = Sw.TextDim) }
}

@Composable
private fun BrowserViewport(page: WebViewBrowserPage) {
    val activity = LocalActivity.current ?: return
    var resultCallback by remember(page) { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        resultCallback?.onReceiveValue(
            if (page.ownerInControl()) WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data) else null,
        )
        resultCallback = null
    }
    DisposableEffect(page, activity) {
        page.attachActivity(activity)
        page.chooseFile = { intent, callback ->
            resultCallback?.onReceiveValue(null)
            resultCallback = callback
            try {
                picker.launch(intent)
            } catch (_: ActivityNotFoundException) {
                resultCallback = null
                callback.onReceiveValue(null)
            }
        }
        onDispose {
            resultCallback?.onReceiveValue(null)
            resultCallback = null
            page.chooseFile = null
            page.detachActivity()
        }
    }
    AndroidView(factory = { page.attachActivity(activity); page.view }, modifier = Modifier.fillMaxSize())
}

internal fun browserAddress(input: String): String? {
    val text = input.trim().takeIf(String::isNotEmpty) ?: return null
    if ("://" in text) return text.toHttpUrlOrNull()?.toString()
    val candidate = if (text.any(Char::isWhitespace)) null else "https://$text".toHttpUrlOrNull()
    if (candidate != null && ('.' in candidate.host || ':' in candidate.host || candidate.host == "localhost")) {
        return candidate.toString()
    }
    return "https://duckduckgo.com/".toHttpUrl().newBuilder().addQueryParameter("q", text).build().toString()
}
