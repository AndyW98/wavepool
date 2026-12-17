package app.stillwater.ui.score

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import app.stillwater.ui.SystemBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EditOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.audio.AudioTrackPcmPlayer
import app.stillwater.score.MusicXml
import app.stillwater.score.MusicXmlScore
import app.stillwater.score.PlayStep
import app.stillwater.score.ScorePlayback
import app.stillwater.score.ScorePlayer
import app.stillwater.score.Transposition
import kotlinx.coroutines.delay
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.stillwater.score.ScoreEditor
import app.stillwater.source.SourceId
import app.stillwater.ui.appContainer
import app.stillwater.ui.openExternally
import app.stillwater.ui.theme.Sw
import app.stillwater.versions.VersionRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Shows a MusicXML file inside Stillwater (#48) and edits it (#72): **Edit** turns on tapping a note to select it, and
 * a toolbar changes it. Edits are saved as versions (the original stays). Rendering is offline with the bundled
 * OpenSheetMusicDisplay (assets/osmd, BSD-3-Clause) in a WebView that can't load anything from the network.
 * "Open with another app" goes through [openExternally]. Rendering and tapping need a device; the editing logic
 * ([ScoreEditor], [app.stillwater.score.MusicXmlScore]) is unit-tested.
 */
@Composable
fun ScoreScreen(
    fileId: String, onBack: () -> Unit, onMessage: (String) -> Unit, handleSystemBack: Boolean = true,
) {
    val container = appContainer()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var editor by remember { mutableStateOf<ScoreEditor?>(null) }
    var parent by remember { mutableStateOf<VersionRef?>(null) }
    var status by remember { mutableStateOf<String?>("Loading…") }
    var editing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var confirmLeave by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    // Bumped after every edit so the screen redraws from the (non-observable) editor.
    var revision by remember { mutableIntStateOf(0) }
    // Practice playback (#49): the audio is a port; the settings below are per visit.
    val player = remember { ScorePlayer(AudioTrackPcmPlayer()) }
    var playState by remember { mutableStateOf(ScorePlayer.State.STOPPED) }
    var playStep by remember { mutableStateOf<PlayStep?>(null) }
    var tempo by remember { mutableIntStateOf(100) }
    var metronome by remember { mutableStateOf(false) }
    var countIn by remember { mutableStateOf(false) }
    val prefs by container.playerPrefs.value.collectAsStateWithLifecycle()
    var sound by remember { mutableStateOf(true) }
    var concert by remember { mutableStateOf(true) }
    var startAt by remember { mutableStateOf<Pair<Int, Double>?>(null) }
    fun stopPlayback() { player.stop(); playState = ScorePlayer.State.STOPPED; playStep = null }
    DisposableEffect(Unit) { onDispose { player.stop() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopPlayback() }
    LaunchedEffect(playState) {
        while (playState == ScorePlayer.State.PLAYING) { playStep = player.current(); delay(40) }
    }

    LaunchedEffect(fileId) {
        val versions = container.localVersions.scores
        val latest = versions.observe(fileId).first().filter { it.local && it.available }.maxByOrNull { it.createdAt }
        val text = withContext(Dispatchers.IO) {
            val file = container.localLibrary.get(fileId) ?: return@withContext null
            title = file.title
            runCatching {
                latest?.let { versions.read(it) } ?: run {
                    val (path, uri) = container.localLibrary.mediaFileOrUri(file)
                    val compressed = file.mimeType == MusicXml.MXL_MIME ||
                        path?.extension.equals("mxl", ignoreCase = true) ||
                        uri?.substringBefore('?')?.endsWith(".mxl", ignoreCase = true) == true
                    MusicXml.read(compressed) {
                        path?.inputStream() ?: uri?.let { context.contentResolver.openInputStream(android.net.Uri.parse(it)) }
                            ?: throw java.io.FileNotFoundException()
                    }
                }
            }.getOrNull()
        }
        if (text == null) status = "This score can't be read." else {
            editor = ScoreEditor(text).also { e ->
                tempo = runCatching { e.settings().tempo }.getOrNull()?.coerceIn(40, 208) ?: 100
            }
            parent = latest?.let { VersionRef.Local(it.id) }
        }
    }

    val dirty = editor?.isDirty == true
    BackHandler(enabled = handleSystemBack) { if (dirty) confirmLeave = true else onBack() }

    fun save(then: () -> Unit = {}) {
        val e = editor ?: return
        saving = true
        scope.launch {
            try {
                val id = container.localVersions.scores.save(fileId, parent, e.xml, null)
                parent = VersionRef.Local(id)
                e.markSaved()
                revision++
                onMessage("Saved a new version")
                then()
            } catch (ex: Exception) {
                onMessage("Couldn't save the version (${ex.message ?: ex.javaClass.simpleName})")
            } finally {
                saving = false
            }
        }
    }

    // The score is never a full-screen mode: whatever hid the bars before (video fullscreen), show them.
    SystemBars(hidden = false)
    Column(Modifier.fillMaxSize().background(Sw.Content).windowInsetsPadding(WindowInsets.safeDrawing)) {
        ScoreTopBar(
            title = title, loaded = editor != null, editing = editing,
            onBack = { if (dirty) confirmLeave = true else onBack() },
            onSettings = { showSettings = true },
            onToggleEdit = { on ->
                editing = on
                if (on) stopPlayback()
                if (!on) { editor?.select(null); revision++ }
            },
            onOpenExternally = {
                scope.launch {
                    val target = container.sources.source(SourceId.ThisDevice)?.shareTarget(fileId)
                    if (target == null || !openExternally(context, target)) onMessage("No app on this device can open this file")
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.White /* paper behind the engraving */)) {
            editor?.let { e ->
                val sel = e.selectedNote()
                val shown = playStep?.let { it.measure to it.onset } ?: if (editing) sel?.let { it.measure to it.onset } else startAt
                ScoreWebView(e.xml, shown, editing, revision,
                    onSelect = { m, onset -> if (e.selectAt(m, onset)) revision++ },
                    onPick = { m, onset -> if (player.state == ScorePlayer.State.STOPPED) startAt = m to onset }) { error -> status = error }
            }
            status?.let { Text(it, Modifier.align(Alignment.Center), color = Color.DarkGray) }
        }
        editor?.let { e ->
            if (editing) EditPanel(e, revision, saving, onChanged = { revision++ }, onSave = { save() })
            else PlaybackBar(
                state = playState, tempo = tempo, onTempo = { tempo = it },
                metronome = metronome, onMetronome = { metronome = it }, countIn = countIn, onCountIn = { countIn = it },
                skipRests = prefs.skipRestBars, onSkipRests = { on -> container.playerPrefs.update { it.copy(skipRestBars = on) } },
                hasRestBars = remember(e.xml) { runCatching { ScorePlayback.restOnlyMeasures(MusicXmlScore.parse(e.xml)).isNotEmpty() }.getOrDefault(false) },
                sound = sound, onSound = { sound = it }, concert = concert, onConcert = { concert = it },
                transposes = remember(e.xml) { runCatching { e.settings().transposition != Transposition.CONCERT }.getOrDefault(false) },
                startBar = startAt?.let { it.first + 1 }, onClearStart = { startAt = null },
                onPlayPause = {
                    when (playState) {
                        ScorePlayer.State.PLAYING -> { player.pause(); playState = ScorePlayer.State.PAUSED }
                        ScorePlayer.State.PAUSED -> { player.resume(); playState = ScorePlayer.State.PLAYING }
                        ScorePlayer.State.STOPPED -> runCatching {
                            val plan = ScorePlayback.plan(MusicXmlScore.parse(e.xml), tempo, concert, startAt?.first ?: 0, countIn, metronome, prefs.skipRestBars)
                            if (plan.totalMs <= 0) { onMessage("Nothing to play here"); return@runCatching }
                            player.play(plan, sound) { playState = ScorePlayer.State.STOPPED; playStep = null }
                            playState = ScorePlayer.State.PLAYING
                        }.onFailure { onMessage("Couldn't play this score (${it.message ?: it.javaClass.simpleName})") }
                    }
                },
                onStop = { stopPlayback() },
            )
        }
    }

    if (showSettings) editor?.let { e ->
        ScoreSettingsSheet(e.settings(), onApply = { new ->
            e.setSettings(new)
            revision++
            showSettings = false
            editing = true // so Save version is at hand
        }, onDismiss = { showSettings = false })
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            containerColor = Sw.Sidebar,
            title = { Text("Save your changes?") },
            text = { Text("Saving keeps them as a new version; the earlier one stays.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; save(onBack) }) { Text("Save") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmLeave = false; onBack() }) { Text("Discard", color = Sw.Danger) }
                    TextButton(onClick = { confirmLeave = false }) { Text("Cancel") }
                }
            },
        )
    }
}

/**
 * The OSMD page. [xml] is drawn whenever it changes; [selected] is highlighted; with [editing] on, a tap selects the
 * nearest note ([onSelect] gets its index in [app.stillwater.score.MusicXmlScore.notes] order). [onStatus] gets null
 * once drawn, or an error message.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ScoreWebView(
    xml: String, selected: Pair<Int, Double>?, editing: Boolean, revision: Int,
    onSelect: (measure: Int, onset: Double) -> Unit, onPick: (measure: Int, onset: Double) -> Unit, onStatus: (String?) -> Unit,
) {
    val pick by rememberUpdatedState(onPick)
    val select by rememberUpdatedState(onSelect)
    val status by rememberUpdatedState(onStatus)
    var ready by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<String?>(null) }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                addJavascriptInterface(ScoreBridge(
                    onDone = { error -> post { status(error.takeIf { it.isNotBlank() }?.let { "This MusicXML couldn't be shown: $it" }) } },
                    onSelect = { m, onset -> post { select(m, onset) } },
                    onPick = { m, onset -> post { pick(m, onset) } },
                ), "Stillwater")
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) { ready = true }
                }
                loadDataWithBaseURL(BASE_URL, scorePage(), "text/html", "utf-8", null)
            }
        },
        update = { web ->
            if (!ready) return@AndroidView
            @Suppress("UNUSED_EXPRESSION") revision
            web.evaluateJavascript("setEditing(${editing})", null)
            val (m, onset) = selected ?: (-1 to 0.0)
            if (shown != xml) {
                shown = xml
                web.evaluateJavascript("show(${JSONObject.quote(xml)}, $m, $onset)", null)
            } else {
                web.evaluateJavascript("highlight($m, $onset)", null)
            }
        },
    )
}

/** Called from the page: drawing done (empty) or failed (the error); a note tapped while editing, by position. */
private class ScoreBridge(
    private val onDone: (String) -> Unit, private val onSelect: (Int, Double) -> Unit, private val onPick: (Int, Double) -> Unit,
) {
    @JavascriptInterface fun done(error: String) = onDone(error)
    @JavascriptInterface fun select(measure: Int, onset: Double) = onSelect(measure, onset)
    @JavascriptInterface fun pick(measure: Int, onset: Double) = onPick(measure, onset)
}

private const val BASE_URL = "file:///android_asset/osmd/"

/**
 * The viewer page. Notes are indexed by walking OSMD's cursor and keeping, at each step, the first note of voice 1
 * that isn't a grace note: the same order as [app.stillwater.score.MusicXmlScore.notes] for single-staff parts.
 */
internal fun scorePage(): String = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>body{margin:0;background:#fff}#score{padding:8px}</style>
<script src="opensheetmusicdisplay.min.js"></script></head>
<body><div id="score"></div><script>
// Each drawn note of voice 1 with its measure (0-based) and onset in whole notes within that measure: the same
// position the editing model gives each note, so a tap never selects by counting.
var osmd = null, notes = [], editing = false, colored = null;
function setEditing(on) { editing = on; }
function show(xml, m, onset) {
  try {
    if (!osmd) osmd = new opensheetmusicdisplay.OpenSheetMusicDisplay("score", {autoResize: true, backend: "svg", drawTitle: true});
    osmd.load(xml).then(function () { osmd.render(); indexNotes(); colored = null; highlight(m, onset); Stillwater.done(""); },
                        function (e) { Stillwater.done(String(e)); });
  } catch (e) { Stillwater.done(String(e)); }
}
function indexNotes() {
  notes = [];
  var c = osmd.cursor; if (!c) return;
  c.reset();
  while (!c.iterator.EndReached) {
    var ves = c.iterator.CurrentVoiceEntries || [];
    for (var i = 0; i < ves.length; i++) {
      var ve = ves[i];
      if (ve.IsGrace || !ve.Notes || !ve.Notes.length) continue;
      if (ve.ParentVoice && ve.ParentVoice.VoiceId !== 1) continue;
      var measure = ve.ParentSourceStaffEntry.VerticalContainerParent.ParentMeasure.measureListIndex;
      notes.push({ g: osmd.rules.GNote(ve.Notes[0]), m: measure, t: ve.Timestamp.RealValue });
      break;
    }
    c.next();
  }
  c.reset(); c.hide();
}
function elementOf(n) { return n && n.g && n.g.getSVGGElement ? n.g.getSVGGElement() : null; }
/** The notehead's box when there is one (a stem or flag shouldn't pull a tap towards a neighbour). */
function boxOf(el) { var head = el.querySelector(".vf-notehead"); return (head || el).getBoundingClientRect(); }
function paint(el, color) {
  if (!el) return;
  var parts = el.querySelectorAll("path, ellipse, rect");
  for (var i = 0; i < parts.length; i++) {
    if (color) { parts[i].setAttribute("data-old-fill", parts[i].getAttribute("fill") || ""); parts[i].setAttribute("fill", color); }
    else { var f = parts[i].getAttribute("data-old-fill"); if (f) parts[i].setAttribute("fill", f); else parts[i].removeAttribute("fill"); }
  }
}
function highlight(m, onset) {
  if (colored) { paint(colored, null); colored = null; }
  for (var i = 0; i < notes.length; i++) {
    if (notes[i].m === m && Math.abs(notes[i].t - onset) < 1e-6) { colored = elementOf(notes[i]); paint(colored, "#1E88E5"); return; }
  }
}
document.addEventListener("click", function (ev) {
  if (!notes.length) return;
  var best = null, bestD = Infinity;
  for (var i = 0; i < notes.length; i++) {
    var el = elementOf(notes[i]); if (!el) continue;
    var r = boxOf(el);
    var dx = ev.clientX - (r.left + r.width / 2), dy = ev.clientY - (r.top + r.height / 2);
    var d = dx * dx + dy * dy;
    if (d < bestD) { bestD = d; best = notes[i]; }
  }
  if (best) { if (editing) Stillwater.select(best.m, best.t); else Stillwater.pick(best.m, best.t); }
});
</script></body></html>"""

/**
 * Practice controls under the score (#49): play or pause, tempo, and switches for the metronome, a one-bar count-in,
 * the notes' sound, skipping bars where the part only rests (when there are any) and (for a transposing part) concert or written pitch. A tap on a note while not editing sets the
 * bar to start from. Playing the notes and the cursor need a device; the timing is [ScorePlayback].
 */
@Composable
private fun PlaybackBar(
    state: ScorePlayer.State, tempo: Int, onTempo: (Int) -> Unit,
    metronome: Boolean, onMetronome: (Boolean) -> Unit, countIn: Boolean, onCountIn: (Boolean) -> Unit,
    skipRests: Boolean, onSkipRests: (Boolean) -> Unit, hasRestBars: Boolean,
    sound: Boolean, onSound: (Boolean) -> Unit, concert: Boolean, onConcert: (Boolean) -> Unit, transposes: Boolean,
    startBar: Int?, onClearStart: () -> Unit, onPlayPause: () -> Unit, onStop: () -> Unit,
) {
    val idle = state == ScorePlayer.State.STOPPED
    Column(Modifier.fillMaxWidth().background(Sw.Sidebar).padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPlayPause) {
                val playing = state == ScorePlayer.State.PLAYING
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play")
            }
            if (!idle) TextButton(onClick = onStop) { Text("Stop") }
            Text("$tempo", style = MaterialTheme.typography.labelLarge)
            Slider(
                value = tempo.toFloat(), onValueChange = { onTempo(it.toInt().coerceIn(40, 208)) }, valueRange = 40f..208f,
                enabled = idle, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text(startBar?.let { "From bar $it" } ?: "From the start", style = MaterialTheme.typography.labelMedium)
            if (startBar != null && idle) TextButton(onClick = onClearStart) { Text("Clear") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(metronome, { onMetronome(!metronome) }, { Text("Metronome") }, Modifier.padding(end = 8.dp), enabled = idle)
            FilterChip(countIn, { onCountIn(!countIn) }, { Text("Count-in") }, Modifier.padding(end = 8.dp), enabled = idle)
            if (hasRestBars) FilterChip(skipRests, { onSkipRests(!skipRests) }, { Text("Skip rests") }, Modifier.padding(end = 8.dp), enabled = idle)
            FilterChip(sound, { onSound(!sound) }, { Text("Notes") }, Modifier.padding(end = 8.dp), enabled = idle)
            if (transposes) FilterChip(concert, { onConcert(!concert) }, { Text(if (concert) "Concert pitch" else "Written pitch") }, enabled = idle)
        }
    }
}

/** The header: always carries a visible Back, which asks about unsaved edits first. */
@Composable
internal fun ScoreTopBar(
    title: String, loaded: Boolean, editing: Boolean,
    onBack: () -> Unit, onSettings: () -> Unit, onToggleEdit: (Boolean) -> Unit, onOpenExternally: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        if (loaded) {
            IconButton(onClick = onSettings) { Icon(Icons.Rounded.Tune, "Score settings") }
            IconToggleButton(checked = editing, onCheckedChange = onToggleEdit) {
                Icon(if (editing) Icons.Rounded.EditOff else Icons.Rounded.Edit, if (editing) "Stop editing" else "Edit")
            }
        }
        IconButton(onClick = onOpenExternally) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open with another app") }
    }
}
