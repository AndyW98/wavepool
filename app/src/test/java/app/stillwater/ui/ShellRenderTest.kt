package app.stillwater.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.provider.Settings
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Surface
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.core.app.ApplicationProvider
import app.stillwater.AppContainer
import app.stillwater.StillwaterApp
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.optimize.OptimizerPause
import app.stillwater.ai.optimize.OptimizerStage
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.FolderEntity
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.data.db.PdfDetailsEntity
import app.stillwater.data.db.VideoDetailsEntity
import app.stillwater.data.db.PeerEntity
import app.stillwater.data.local.FolderFilter
import app.stillwater.source.LibrarySource
import app.stillwater.source.SourceEntry
import kotlinx.coroutines.flow.map
import app.stillwater.source.SourceId
import app.stillwater.testing.FakeOptimizer
import app.stillwater.testing.optimizerPlan
import app.stillwater.testing.optimizerSummary
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.settings.SettingsPage
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import app.stillwater.ui.theme.Sw
import app.stillwater.ui.theme.SwPalette
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Gives the rendered "This device" a realistic name instead of Robolectric's model string. */
class RenderTestApp : app.stillwater.testing.QuietTestApp() {
    override fun onCreate() {
        // Initialise Robolectric's native runtime (SQLite + graphics) on the main thread first. If a
        // background coroutine (e.g. a Room query started by the app) gets there first, native init
        // fails with "JniConstants: Class not found: java/nio/FloatBuffer" and the JVM aborts.
        android.database.sqlite.SQLiteDatabase.create(null).close()
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).recycle()
        Settings.Global.putString(contentResolver, Settings.Global.DEVICE_NAME, "Pixel Tablet")
        super.onCreate()
    }
}

/**
 * Renders the real app shell with seeded sample data to PNGs in app/build/shell-renders/, used
 * as documentation screenshots. Opt-in (see app/build.gradle.kts):
 *   ./scripts/render-screens.sh
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Legacy SQLite keeps Room's background threads off Robolectric's native runtime, which may
// only be initialised once and from the main thread (see RenderTestApp).
@org.robolectric.annotation.SQLiteMode(org.robolectric.annotation.SQLiteMode.Mode.LEGACY)
@Config(sdk = [35], application = RenderTestApp::class)
class ShellRenderTest {
    @get:Rule val compose = createComposeRule()

    @Before fun onlyWhenRequested() = assumeTrue(System.getProperty("stillwater.render") == "true")

    private val c: AppContainer get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    private fun seed() = runBlocking {
        val db = c.db
        val trips = db.folders().insert(FolderEntity(name = "Trips", createdAt = 0))
        db.folders().insert(FolderEntity(name = "Family", createdAt = 0))
        db.folders().insert(FolderEntity(name = "Projects", createdAt = 0))
        db.peers().upsert(PeerEntity("a", "Living-room Tablet", 0))
        db.peers().upsert(PeerEntity("b", "Old Pixel", 0))
        val colors = listOf(0xFF2B5876 to 0xFF4E4376, 0xFF134E5E to 0xFF71B280, 0xFF614385 to 0xFF516395,
            0xFF8E2DE2 to 0xFF4A00E0, 0xFF3A6073 to 0xFF16222A, 0xFFDA4453 to 0xFF89216B)
        val titles = listOf("Lisbon sunset walk", "Kayaking the bay", "Grandma's 90th", "Night market", "Snow day", "Encore, live")
        // Watch progress: two in progress, one watched.
        c.playback.save(app.stillwater.playback.PlaybackKeys.local("v1"), 700_000, 1_204_000)
        c.playback.save(app.stillwater.playback.PlaybackKeys.local("v2"), 1_100_000, 3_725_000)
        c.playback.setWatched(app.stillwater.playback.PlaybackKeys.local("v3"), true, 45_000)
        titles.forEachIndexed { i, t ->
            val id = "v$i"
            val thumb = c.storage.thumbnailFile(id)
            val bmp = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, 320f, 180f, colors[i].first.toInt(), colors[i].second.toInt(), Shader.TileMode.CLAMP)
            })
            thumb.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            val adding = i == 5
            db.localFiles().insert(
                LocalFileEntity(
                    id = id, title = t, titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                    input = "", sourceUrl = null, location = "library/unsorted/$id.mp4", folderId = if (i < 2) trips else null,
                    sizeBytes = (i + 1) * 48_000_000L, mimeType = "video/mp4",
                    thumbnailPath = if (adding) null else c.storage.relativize(thumb),
                    addedAt = 1_764_300_000_000L - i * 86_400_000L, // late Nov 2025, a day apart
                    status = if (adding) IngestStatus.ACQUIRING else IngestStatus.READY,
                    progress = if (adding) 0.42f else null, error = null,
                ),
            )
            db.details().upsertVideo(
                VideoDetailsEntity(id, if (adding) null else listOf(83_000L, 1_204_000L, 3_725_000L, 45_000L, 611_000L)[i], 1920, 1080),
            )
        }

        // One PDF (first-page thumbnail) and one other file, so the kind badges show in the pictures.
        val pdfThumb = c.storage.thumbnailFile("pdf1")
        Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888).also { bmp ->
            Canvas(bmp).drawPaint(Paint().apply { color = 0xFFF4F1EA.toInt() })
            pdfThumb.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        db.localFiles().insert(
            LocalFileEntity(
                id = "pdf1", title = "Trip itinerary", titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                input = "", sourceUrl = null, location = "library/unsorted/pdf1.pdf", folderId = null,
                sizeBytes = 2_400_000L, mimeType = "application/pdf", thumbnailPath = c.storage.relativize(pdfThumb),
                addedAt = 1_764_300_000_000L - 7 * 86_400_000L, status = IngestStatus.READY, progress = null, error = null,
                kind = FileKind.PDF,
            ),
        )
        db.details().upsertPdf(PdfDetailsEntity("pdf1", 12))
        db.localFiles().insert(
            LocalFileEntity(
                id = "doc1", title = "Backup archive", titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                input = "", sourceUrl = null, location = "library/unsorted/doc1.zip", folderId = null,
                sizeBytes = 18_500_000L, mimeType = "application/zip", thumbnailPath = null,
                addedAt = 1_764_300_000_000L - 8 * 86_400_000L, status = IngestStatus.READY, progress = null, error = null,
                kind = FileKind.OTHER,
            ),
        )
    }

    /** Stand-in peer library for the picture: this device's ready videos, like a real peer would list. */
    private fun peerLike(local: LibrarySource) = object : LibrarySource by local {
        override val id = SourceId.Peer("a")
        override val readOnly = true
        override fun files(filter: FolderFilter, query: String) =
            local.files(filter, query).map { l -> l.filter { it.status == IngestStatus.READY } }
    }

    private fun render(
        name: String,
        width: WindowWidthSizeClass,
        onlinePeer: Boolean = true,
        palette: SwPalette = Palettes.default,
        browser: app.stillwater.ai.browser.BrowserSession = c.browserSession,
        /** Waits (in real time) for content that arrives asynchronously, e.g. from Room flows. */
        waitForText: String? = null,
        beforeCapture: () -> Unit = {},
        setup: (AppViewModel) -> Unit = {},
    ) {
        seed()
        val vm = AppViewModel(c)
        compose.setContent { StillwaterTheme(palette) { StillwaterRoot(vm, width, browser) } }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        if (onlinePeer) {
            // One peer online, one offline (there is no real LAN in a unit test).
            val local = c.sources.source(SourceId.ThisDevice)!!
            c.sources.setRemote(
                listOf(
                    SourceEntry(SourceId.Peer("a"), "Living-room Tablet", true) to peerLike(local),
                    SourceEntry(SourceId.Peer("b"), "Old Pixel", false) to peerLike(local),
                ),
            )
        }
        setup(vm)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        waitForText?.let { text ->
            compose.waitUntil(15_000) {
                compose.mainClock.advanceTimeBy(100)
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
        }
        beforeCapture()
        compose.waitForIdle()
        val out = File("build/shell-renders").apply { mkdirs() }
        File(out, "$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletLibrary() {
        render("tablet-library", WindowWidthSizeClass.Expanded, waitForText = "Lisbon sunset walk")
        compose.onNodeWithContentDescription("AI assistant").assertDoesNotExist()
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletAiLibrary() {
        render("tablet-library-ai", WindowWidthSizeClass.Expanded, waitForText = "Lisbon sunset walk") { c.aiSettings.setEnabled(true) }
        compose.onNodeWithContentDescription("AI assistant").assertExists()
    }

    /** With AI on before the app starts, it opens to the chat (#89). */
    private fun renderChatHome(
        name: String, width: WindowWidthSizeClass, palette: SwPalette = Palettes.default,
        onHost: Boolean = false, withVoice: Boolean = false, showWorkspace: Boolean = false,
    ) {
        c.aiSettings.setEnabled(true)
        if (withVoice) c.aiSettings.setSpeech(SpeechSettings(input = SpeechBackend.ANDROID, output = SpeechBackend.ANDROID))
        runBlocking {
            if (onHost) saveHost()
            val dao = c.db.ai()
            dao.upsertConnection(app.stillwater.ai.data.AiConnectionEntity(
                "local", "Local model", app.stillwater.ai.data.AiProviderType.OPENAI_COMPATIBLE,
                "http://127.0.0.1/v1", "demo", null, isDefault = true, createdAt = 1, contextWindowTokens = 8192,
            ))
            dao.createChat(app.stillwater.ai.data.AiChatEntity("chat", "Trip planning", "local", 1, 1))
            dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                "user", "chat", app.stillwater.ai.data.AiRole.USER, "What's in my trip folder?", null, 1,
            ))
            if (onHost) dao.setChatExecutionTarget("chat", "host-1", app.stillwater.ai.harness.opencode.OpenCodeAdapter.ID)
            dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                "answer", "chat", app.stillwater.ai.data.AiRole.ASSISTANT,
                "Your **Trip** folder has the itinerary PDF and two videos from the beach.", null, 2,
            ))
        }
        c.aiSettings.setLastChatId("chat")
        render(name, width, palette = palette, waitForText = "itinerary PDF", beforeCapture = {
            if (showWorkspace) {
                compose.onNodeWithContentDescription("Files and browser").performClick()
                compose.waitUntil(15_000) { compose.onAllNodesWithText("Sandbox files").fetchSemanticsNodes().isNotEmpty() }
            }
        })
    }

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneChatHome() = renderChatHome("phone-chat-home", WindowWidthSizeClass.Compact)

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneChatComposer() = renderChatHome("phone-chat-composer", WindowWidthSizeClass.Compact, withVoice = true)

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneChatWorkspace() = renderChatHome("phone-chat-workspace", WindowWidthSizeClass.Compact, showWorkspace = true)

    /** #128: a chat that runs in OpenCode on a paired host. */
    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneChatRunsOn() = renderChatHome("phone-chat-runs-on", WindowWidthSizeClass.Compact, onHost = true)

    /** #78: a paired host in Settings → AI → Hosts. */
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletSettingsHosts() {
        runBlocking { saveHost() }
        render("tablet-settings-hosts", WindowWidthSizeClass.Expanded, onlinePeer = false, waitForText = "Homelab") {
            c.aiSettings.setEnabled(true)
            it.open(Screen.Settings(SettingsPage.Ai))
            compose.onNodeWithText("Add host").performScrollTo()
        }
    }

    /** What a page offers, in the add sheet: its video chosen, and pictures to pick from. */
    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneAddFromPage() {
        val page = "https://harbour.example/day-out"
        val pictures = (0 until 7).map { i ->
            val file = File(File("build/shell-renders").apply { mkdirs() }.absoluteFile.parentFile, "found-$i.png")
            val bitmap = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
            val paint = android.graphics.Paint().apply {
                shader = android.graphics.LinearGradient(0f, 0f, 60f + 20 * i, 200f, android.graphics.Color.HSVToColor(floatArrayOf(190f + 22 * i, 0.55f, 0.95f)),
                    android.graphics.Color.HSVToColor(floatArrayOf(230f + 18 * i, 0.7f, 0.35f)), android.graphics.Shader.TileMode.CLAMP)
            }
            android.graphics.Canvas(bitmap).drawRect(0f, 0f, 200f, 200f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            file.toURI().toString().replace("file:/", "file:///")
        }
        val found = app.stillwater.extract.LinkInfo.Playlist(
            "A day out at the harbour", page, null, foundOnPage = true,
            entries = listOf(app.stillwater.extract.LinkInfo.Entry("https://harbour.example/v/tour.mp4", "Harbour tour", 192.0, thumbnailUrl = pictures[0])) +
                listOf("Pier", "Boats", "Lighthouse", "Market", "Gulls", "Sunset").mapIndexed { i, name ->
                    app.stillwater.extract.LinkInfo.Entry(
                        "https://harbour.example/i/$i.jpg", name, null, app.stillwater.extract.LinkInfo.MediaType.IMAGE, pictures[i + 1], suggested = i == 1 || i == 5,
                    )
                },
        )
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                // The panel without its bottom sheet: that is a window of its own, which a render can't capture.
                androidx.compose.material3.Surface(color = app.stillwater.ui.theme.Sw.Sidebar) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().padding(top = 24.dp)) { app.stillwater.ui.library.AddFilesPanel(
                    folders = null, initialFolderId = null, preview = LinkPreview.Ready(page, found), initialUrl = page, onUrlChanged = {},
                    onDismiss = {}, onAddLink = { _, _, _ -> }, onAddPlaylist = { _, _, _ -> }, onAddFiles = { _, _, _ -> },
                ) }
                }
            }
        }
        repeat(20) { compose.mainClock.advanceTimeBy(200); compose.waitForIdle(); Thread.sleep(100) }
        val out = File("build/shell-renders").apply { mkdirs() }
        File(out, "phone-add-from-page.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    // #77: Set up Termux, with Termux installed and Wave Pool allowed to run commands in it.
    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneSettingsTermux() {
        val application = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        org.robolectric.Shadows.shadowOf(application.packageManager).installPackage(
            android.content.pm.PackageInfo().apply { packageName = app.stillwater.ai.harness.termux.TermuxBridge.PACKAGE },
        )
        org.robolectric.Shadows.shadowOf(application).grantPermissions(app.stillwater.ai.harness.termux.TermuxBridge.PERMISSION)
        render("phone-settings-termux", WindowWidthSizeClass.Compact, onlinePeer = false, waitForText = "Set up Termux") {
            c.aiSettings.setEnabled(true)
            it.open(Screen.Settings(SettingsPage.Ai))
            // #154: Add host opens on Termux on this phone, straight into the automatic setup.
            compose.onNodeWithText("Add host").performScrollTo().performClick()
        }
    }

    // #86: Settings → AI → Phone control while Android's Accessibility switch is still off (restricted-settings help).
    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneSettingsPhoneControl() {
        render("phone-settings-phone-control", WindowWidthSizeClass.Compact, onlinePeer = false, waitForText = "Accessibility settings") {
            c.aiSettings.setEnabled(true)
            it.open(Screen.Settings(SettingsPage.Ai))
            compose.onNodeWithText("Accessibility settings").performScrollTo()
        }
    }

    // #163: Settings → AI → Speech: the voice model and voice for reading aloud, and the comparison of two models.
    @Config(qualifiers = "w412dp-h1100dp-port-xhdpi")
    @Test fun phoneSettingsVoices() {
        for (useCase in listOf(UseCase.READ_ALOUD, UseCase.VOICE_KITTEN_NANO)) {
            c.modelStore.defaultFile(useCase).apply { parentFile!!.mkdirs(); writeText("model") }
            c.modelStore.finishSetup(useCase)
        }
        render("phone-settings-voices", WindowWidthSizeClass.Compact, onlinePeer = false, waitForText = "Compare voices", beforeCapture = {
            compose.onNodeWithText("Compare voices ›").performScrollTo().performClick()
            compose.mainClock.advanceTimeBy(500)
            compose.onNodeWithText("Measure all").performScrollTo()
        }) {
            c.aiSettings.setEnabled(true)
            c.aiSettings.setSpeech(SpeechSettings(output = SpeechBackend.ON_DEVICE, onDeviceVoice = "voice-kitten-nano/Bella"))
            it.open(Screen.Settings(SettingsPage.Ai))
        }
    }

    /**
     * #174: every state of "Optimize my AI" at the top of Settings → AI, dark and light, to build/optimizer-renders/ for
     * review. [docs] also saves the pictures the user guide shows.
     */
    private fun renderOptimizer(prefix: String, width: WindowWidthSizeClass, docs: Boolean = false) {
        c.aiSettings.setEnabled(true)
        c.aiSettings.setSpeech(SpeechSettings(output = SpeechBackend.ON_DEVICE))
        val optimizer = FakeOptimizer()
        var palette by mutableStateOf(Palettes.default)
        var shot by mutableStateOf("")
        compose.setContent {
            StillwaterTheme(palette) {
                Surface(color = Sw.Content) {
                    androidx.compose.runtime.key(shot) {
                        app.stillwater.ui.settings.SettingsScreen(onBack = {}, widthClass = width, page = SettingsPage.Ai, optimizer = optimizer)
                    }
                }
            }
        }
        fun capture(name: String, state: OptimizerState, dialog: Boolean = false, act: () -> Unit = {}) {
            optimizer.state.value = state
            shot = name + palette.id
            compose.waitForIdle()
            act()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            val node = if (dialog) compose.onNode(androidx.compose.ui.test.isDialog()) else compose.onRoot()
            val picture = node.captureToImage().asAndroidBitmap()
            val save = { dir: String, file: String ->
                File(File(dir).apply { mkdirs() }, "$file.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            save("build/optimizer-renders", "$prefix-$name-${if (palette.isDark) "dark" else "light"}")
            if (docs && palette == Palettes.default && name in setOf("start", "running", "finished")) save("build/shell-renders", "$prefix-optimizer-$name")
        }
        val summary = optimizerSummary()
        val mixed = optimizerSummary(mixed = true)
        val running = OptimizerState.Running(
            OptimizerStage.TESTING, OptimizerJob.READ_ALOUD, 2, 5, 0.42f, setOf(OptimizerJob.SPEAK_TO_ASSISTANT), 25 * 60_000,
        )
        for (p in listOf(Palettes.default, Palettes.Daylight)) {
            palette = p
            capture("start", OptimizerState.Idle())
            capture("confirm", OptimizerState.Idle(), dialog = true) { compose.onNodeWithText("Optimize").performScrollTo().performClick() }
            compose.onNodeWithText("Not now").performClick()
            optimizer.plan = { optimizerPlan(free = 6_050_000_000L, wifiOnly = false, needsAcceptance = emptyList(), keptCustom = listOf(OptimizerJob.CHAT)) }
            capture("no-room", OptimizerState.Idle(), dialog = true) { compose.onNodeWithText("Optimize").performScrollTo().performClick() }
            compose.onNodeWithText("Not now").performClick()
            optimizer.plan = { optimizerPlan() }
            capture("running", running)
            capture("paused", running.copy(stage = OptimizerStage.DOWNLOADING, pause = OptimizerPause.WIFI))
            capture("finished", OptimizerState.Finished(summary))
            capture("finished-mixed", OptimizerState.Finished(mixed))
            capture("details", OptimizerState.Finished(mixed)) {
                compose.onNodeWithText("Details").performScrollTo().performClick()
                compose.onNodeWithText("Done").performScrollTo()
            }
            capture("failed", OptimizerState.Failed("A download stopped because the connection was lost."))
            capture("last-run", OptimizerState.Idle(summary))
            capture("better", OptimizerState.Idle(summary, betterModels = true))
        }
    }

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneOptimizer() = renderOptimizer("phone", WindowWidthSizeClass.Compact, docs = true)

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi", fontScale = 2f)
    @Test fun phoneOptimizerLargeText() = renderOptimizer("phone-large-text", WindowWidthSizeClass.Compact)

    @Config(qualifiers = "w673dp-h841dp-port-xhdpi")
    @Test fun foldableOptimizer() = renderOptimizer("foldable", WindowWidthSizeClass.Medium)

    @Config(qualifiers = "w673dp-h841dp-port-xhdpi", fontScale = 2f)
    @Test fun foldableOptimizerLargeText() = renderOptimizer("foldable-large-text", WindowWidthSizeClass.Medium)

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletOptimizer() = renderOptimizer("tablet", WindowWidthSizeClass.Expanded)

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi", fontScale = 2f)
    @Test fun tabletOptimizerLargeText() = renderOptimizer("tablet-large-text", WindowWidthSizeClass.Expanded)

    // #88: a phone act's confirmation: the chat's approval card and the overlay shown over the app in front.
    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneControlConfirmation() {
        val confirmation = app.stillwater.ai.phone.PhoneConfirmation(
            "WhatsApp (com.whatsapp)", "Tap", "Send",
            categories = setOf(app.stillwater.ai.phone.SensitiveCategory.MESSAGES),
        )
        val tap = app.stillwater.ai.phone.phoneActTools(
            app.stillwater.ai.phone.PhoneActContext(
                app.stillwater.ai.phone.AccessibilityPhoneHands { false }, c.phoneControl, { true }, "app.wavepool",
            ),
        ).first { it.id == "phone_tap" }
        val approval = app.stillwater.ai.agent.PendingApproval(
            tap, """{"target":4}""", canAlwaysAllow = false, sandboxName = "Default", phone = confirmation,
        )
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                androidx.compose.foundation.layout.Column(
                    androidx.compose.ui.Modifier.background(Sw.Content).padding(12.dp),
                ) {
                    app.stillwater.ui.ai.ApprovalCard(approval) {}
                    androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(24.dp))
                    app.stillwater.ui.ai.PhoneConfirmationOverlay(confirmation.copy(action = "Type into", target = "Message", typedText = "See you at 6", categories = emptySet())) {}
                }
            }
        }
        compose.waitForIdle()
        val out = File("build/shell-renders").apply { mkdirs() }
        File(out, "phone-control-confirmation.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private suspend fun saveHost() = c.db.harness().saveHost(
        app.stillwater.ai.harness.ExecutionHostEntity(
            "host-1", "REMOTE", "Homelab", "https://homelab.local:4096/", "/home/owner/wavepool",
            List(32) { "AB" }.joinToString(":"), null, 1,
        ),
    )

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletChatHome() = renderChatHome("tablet-chat-home", WindowWidthSizeClass.Expanded)

    // #94: the chat-first shell on an unfolded foldable (medium width) and in the light palette.
    @Config(qualifiers = "w673dp-h841dp-port-xhdpi")
    @Test fun foldableChatHome() = renderChatHome("foldable-chat-home", WindowWidthSizeClass.Medium)

    @Config(qualifiers = "w673dp-h841dp-port-xhdpi")
    @Test fun foldableLibrary() = render(
        "foldable-library", WindowWidthSizeClass.Medium, beforeCapture = ::awaitSandboxRail,
    ) { c.aiSettings.setEnabled(true) }

    @Config(qualifiers = "w900dp-h673dp-land-mdpi")
    @Test fun foldableLandscapeLibrary() = render(
        "foldable-landscape-library", WindowWidthSizeClass.Expanded, beforeCapture = ::awaitSandboxRail,
    ) { c.aiSettings.setEnabled(true) }

    private fun awaitSandboxRail() {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Default sandbox").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneChatHomeDaylight() = renderChatHome("phone-chat-home-daylight", WindowWidthSizeClass.Compact, Palettes.Daylight)

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletChatHomeDaylight() = renderChatHome("tablet-chat-home-daylight", WindowWidthSizeClass.Expanded, Palettes.Daylight)

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletAssistantWorkspace() {
        render("tablet-assistant-workspace", WindowWidthSizeClass.Expanded, waitForText = "Lisbon sunset walk") {
            c.aiSettings.setEnabled(true)
            c.aiSettings.setSpeech(SpeechSettings(input = SpeechBackend.ANDROID, output = SpeechBackend.ANDROID))
            val dao = c.db.ai()
            runBlocking {
                dao.upsertConnection(app.stillwater.ai.data.AiConnectionEntity(
                    "local", "Local model", app.stillwater.ai.data.AiProviderType.OPENAI_COMPATIBLE,
                    "http://127.0.0.1/v1", "demo", null, isDefault = true, createdAt = 1, contextWindowTokens = 8192,
                ))
                dao.createChat(app.stillwater.ai.data.AiChatEntity("chat", "Library help", "local", 1, 1))
                dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                    "user", "chat", app.stillwater.ai.data.AiRole.USER, "Can you find my trip itinerary?", null, 1,
                ))
                dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                    "search", "chat", app.stillwater.ai.data.AiRole.ASSISTANT, "",
                    """{"toolCalls":[{"id":"search","name":"search_library","argumentsJson":"{}"}]}""", 2,
                ))
                dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                    "result", "chat", app.stillwater.ai.data.AiRole.TOOL, "Trip itinerary found.", """{"toolCallId":"search"}""", 2,
                ))
                dao.insertMessage(app.stillwater.ai.data.AiMessageEntity(
                    "answer", "chat", app.stillwater.ai.data.AiRole.ASSISTANT,
                    "I found **Trip itinerary**, a PDF in your library.\n\n```text\nTrip itinerary.pdf\n```", null, 3,
                ))
            }
            val left = compose.onNodeWithContentDescription("Collapse folders sidebar")
            val expandLeft = compose.onNodeWithContentDescription("Expand folders sidebar")
            val assistant = compose.onNodeWithContentDescription("AI assistant")
            val collapseRight = compose.onNodeWithContentDescription("Collapse assistant sidebar")
            left.performClick()
            expandLeft.assertExists()
            expandLeft.performClick()
            left.assertExists()
            assistant.performClick()
            collapseRight.assertExists().performClick()
            collapseRight.assertDoesNotExist()
            assistant.performClick()
            collapseRight.assertExists()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText("Can you find my trip itinerary?").fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithContentDescription("Read aloud").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("Dictate").assertExists()
            compose.onNodeWithContentDescription("Voice mode").assertExists()
            compose.onNodeWithContentDescription("Read aloud").assertExists()
            compose.onNodeWithText("Chats").performClick()
            compose.onNodeWithText("Search chats").performTextInput("itinerary")
            compose.onNodeWithContentDescription("Open chat Library help").performClick()
            compose.onNodeWithContentDescription("Edit in new chat").assertExists()
            compose.onNodeWithText("Message").performTextInput("Draft while reading")
            compose.onNodeWithContentDescription("Full-screen chat").performClick()
            compose.onNodeWithText("Draft while reading").assertExists()
            compose.onNodeWithText("1 action").performClick()
            compose.onNodeWithText("Trip itinerary found.").assertExists()
            compose.onNodeWithText("1 action").performClick()
            compose.onNodeWithContentDescription("Copy code").assertExists()
            compose.onNodeWithContentDescription("Return to companion chat").performClick()
            compose.onNodeWithText("Draft while reading").assertExists()
        }
        compose.onNodeWithContentDescription("Message options").performClick()
        compose.onNodeWithText("Branch in new chat").assertExists()
        compose.onNodeWithText("Regenerate in new chat").assertExists()
    }

    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    @Test fun phoneVideoContextControls() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                var frames by remember { mutableStateOf(emptyList<app.stillwater.ui.ai.VideoFrame>()) }
                var watch by remember { mutableStateOf(false) }
                Surface(modifier = Modifier.fillMaxWidth(), color = Sw.Card, contentColor = Sw.Text) {
                    androidx.compose.foundation.layout.Column {
                        app.stillwater.ui.ai.VideoContextControls(
                            watch, onCapture = { frames = listOf(app.stillwater.ui.ai.VideoFrame(2000, byteArrayOf())) },
                            onWatching = { watch = it },
                        )
                        app.stillwater.ui.ai.ComposerAttachments(
                            null, null, false, frames, true,
                            onRemovePage = {}, onRemoveFrame = { id -> frames = frames.filterNot { it.positionMs == id } },
                        )
                    }
                }
            }
        }
        val frame = compose.onNodeWithContentDescription("Send frame")
        val watch = compose.onNodeWithContentDescription("Watch together")
        watch.assertIsOff().performClick().assertIsOn()
        frame.performClick()
        compose.onNodeWithContentDescription("Remove Frame 0:02").assertExists().performClick()
        compose.onNodeWithContentDescription("Remove Frame 0:02").assertDoesNotExist()
        watch.assertIsOn()
        compose.onNodeWithText("Send frame").assertDoesNotExist()
        compose.onNodeWithText("Watch together").assertDoesNotExist()
        val out = File("build/video-context-review.png")
        out.outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Config(qualifiers = "w360dp-h800dp-port-mdpi")
    @Test fun phoneLiveStatus() {
        // #93: the live task card in each density, the call strip, and the shell's strip.
        val search = app.stillwater.ai.agent.LiveTask("chat", System.currentTimeMillis() - 12_000)
            .on(app.stillwater.ai.agent.AgentEvent.ActionStarted("search_library"))
            .on(app.stillwater.ai.agent.AgentEvent.ActionResult("search_library", "Found 3 files: Trip itinerary, Backup archive, Notes"))
            .on(app.stillwater.ai.agent.AgentEvent.ActionStarted("read_file"))
        val failed = search.on(app.stillwater.ai.agent.AgentEvent.Failed("The server is busy. Try again in a moment."))
        val calls = app.stillwater.ai.speech.VoiceCalls(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()))
        val call = calls.begin(
            "chat",
            app.stillwater.ai.speech.VoiceConversation(
                ears = app.stillwater.ai.speech.UtteranceEars(listen = { kotlinx.coroutines.awaitCancellation() }, finish = {}),
                ask = { kotlinx.coroutines.flow.emptyFlow() }, speak = { _, _ -> }, stopReply = {},
                aiEnabled = kotlinx.coroutines.flow.flowOf(true), approvalPending = kotlinx.coroutines.flow.flowOf(false),
            ),
            null,
        )
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Surface(modifier = Modifier.fillMaxWidth(), color = Sw.Card, contentColor = Sw.Text) {
                    androidx.compose.foundation.layout.Column(
                        Modifier.padding(12.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                    ) {
                        app.stillwater.ui.shell.AssistantStrip(call, search.copy(chatId = "other"), onOpen = {}, onEndCall = {})
                        app.stillwater.ui.ai.LiveTaskCard(search, app.stillwater.ui.ai.TaskDensity.FULL, onRetry = null, onDismiss = {})
                        app.stillwater.ui.ai.LiveTaskCard(search, app.stillwater.ui.ai.TaskDensity.COMPACT, onRetry = null, onDismiss = {})
                        app.stillwater.ui.ai.LiveTaskCard(failed, app.stillwater.ui.ai.TaskDensity.COMPACT, onRetry = {}, onDismiss = {})
                        app.stillwater.ui.ai.VoiceCallStrip(app.stillwater.ai.speech.VoicePhase.LISTENING, call.startedAt)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        // Full shows the steps at once; compact shows them on a tap.
        compose.onAllNodesWithText("Found 3 files", substring = true).assertCountEquals(1)
        compose.onAllNodesWithText("Running read file", substring = true)[2].performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodesWithText("Found 3 files", substring = true).assertCountEquals(2)
        compose.onNodeWithText("Retry").assertExists()
        compose.onNodeWithText("The server is busy. Try again in a moment.").assertExists()
        compose.onAllNodesWithText("Open chat").assertCountEquals(2)
        val out = File("build/shell-renders").apply { mkdirs() }
        File(out, "phone-live-status.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletBrowser() {
        val fixture = BrowserFixture()
        render("tablet-browser", WindowWidthSizeClass.Expanded, browser = fixture.session) {
            c.aiSettings.setEnabled(true)
            compose.onNodeWithContentDescription("AI assistant").performClick()
            compose.onNodeWithContentDescription("Assistant options").performClick()
            compose.onNodeWithText("Open browser").performClick()
            compose.runOnIdle {
                runBlocking { fixture.page.open("https://example.com/stillwater-guide") }
                fixture.session.handBack()
            }
            compose.onNodeWithText("Hand back").assertDoesNotExist()
            compose.onNodeWithText("Take over").assertExists()
        }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletPeer() = render("tablet-peer", WindowWidthSizeClass.Expanded, waitForText = "Lisbon sunset walk") { it.selectSource(SourceId.Peer("a")) }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletSettings() = render("tablet-settings", WindowWidthSizeClass.Expanded, onlinePeer = false) { it.open(Screen.Settings()) }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletSettingsDevices() = render("tablet-settings-devices", WindowWidthSizeClass.Expanded) {
        it.open(Screen.Settings(SettingsPage.Devices))
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletSettingsAi() = render("tablet-settings-ai", WindowWidthSizeClass.Expanded, onlinePeer = false) {
        c.aiSettings.setEnabled(true)
        it.open(Screen.Settings(SettingsPage.Ai))
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletSettingsAbout() = render("tablet-settings-about", WindowWidthSizeClass.Expanded, onlinePeer = false) {
        it.open(Screen.Settings(SettingsPage.About))
    }

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneSettings() = render("phone-settings", WindowWidthSizeClass.Compact, onlinePeer = false) {
        it.open(Screen.Settings(SettingsPage.Library))
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletDownloads() = render("tablet-downloads", WindowWidthSizeClass.Expanded) {
        runBlocking {
            val dao = c.db.localFiles()
            fun row(id: String, title: String, status: IngestStatus, progress: Float?, error: String?) = LocalFileEntity(
                id = id, title = title, titleIsExplicit = true, origin = Origin.REMOTE_LINK, storageMode = StorageMode.MANAGED,
                input = "https://example.com/$id", sourceUrl = "https://example.com/$id", location = null, folderId = null,
                sizeBytes = null, mimeType = null, thumbnailPath = null,
                addedAt = 1_764_400_000_000L, status = status, progress = progress, error = error,
            )
            dao.insert(row("q1", "Mountain timelapse", IngestStatus.PENDING, null, null))
            dao.insert(row("p1", "Cooking: fresh pasta", IngestStatus.PAUSED, 0.18f, null))
            dao.insert(row("f1", "Old talk upload", IngestStatus.FAILED, null, "Video unavailable. This video is private"))
        }
        it.open(Screen.Downloads)
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletListSelect() = render("tablet-list-select", WindowWidthSizeClass.Expanded) {
        runBlocking { c.localLibrary.setFavorite("v0", true) }
        c.viewPrefs.update { o -> o.copy(view = app.stillwater.ui.library.ViewMode.LIST, sort = app.stillwater.ui.library.SortOrder.TITLE) }
        it.toggleSelect("v1"); it.toggleSelect("v2")
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletDaylight() = render("tablet-daylight", WindowWidthSizeClass.Expanded, palette = Palettes.Daylight, waitForText = "Lisbon sunset walk")

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phonePlum() = render("phone-plum", WindowWidthSizeClass.Compact, palette = Palettes.Plum, waitForText = "Lisbon sunset walk")
    @Test fun phoneRoyalPurple() = render("phone-royal-purple", WindowWidthSizeClass.Compact, palette = Palettes.RoyalPurple, waitForText = "Lisbon sunset walk")
    @Test fun phoneRoyalBlue() = render("phone-royal-blue", WindowWidthSizeClass.Compact, palette = Palettes.RoyalBlue, waitForText = "Lisbon sunset walk")

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneLibrary() = render("phone-library", WindowWidthSizeClass.Compact, waitForText = "Lisbon sunset walk")

    /** #151: a sandbox in the same file browser as the library, on a phone and on an unfolded foldable. */
    private fun renderSandboxFiles(name: String, width: WindowWidthSizeClass) {
        c.aiSettings.setEnabled(true)
        val folder = runBlocking { c.sandboxes.defaultFolder() }
        java.io.File(folder, "trip/photos").mkdirs()
        java.io.File(folder, "trip/itinerary.md").writeText("# Trip\nDay 1: beach")
        java.io.File(folder, "budget.csv").writeText("item,cost\nhotel,420")
        java.io.File(folder, "plan.py").writeText("print('plan')")
        render(name, width, onlinePeer = false, waitForText = "budget.csv") {
            it.open(Screen.Sandbox(app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID))
        }
    }

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneSandboxFiles() = renderSandboxFiles("phone-sandbox-files", WindowWidthSizeClass.Compact)

    @Config(qualifiers = "w673dp-h841dp-port-xhdpi")
    @Test fun foldableSandboxFiles() = renderSandboxFiles("foldable-sandbox-files", WindowWidthSizeClass.Medium)

    @Config(qualifiers = "w900dp-h673dp-land-mdpi")
    @Test fun foldableLandscapeSandboxFiles() =
        renderSandboxFiles("foldable-landscape-sandbox-files", WindowWidthSizeClass.Expanded)

    @Config(qualifiers = "w412dp-h900dp-port-xhdpi")
    @Test fun phoneReaderPageRetry() {
        val pdf = File(c.libraryRoot, "gavotte.pdf").apply { writeBytes("%PDF-1.4".toByteArray()) }
        val pages = object : app.stillwater.ingest.PdfPages {
            override fun open(fd: android.os.ParcelFileDescriptor) = object : app.stillwater.ingest.PdfDoc {
                override val pageCount = 1
                override fun renderPage(index: Int, maxEdge: Int): Bitmap = error("Fake page render failure")
                override fun close() = fd.close()
            }
        }
        val vm = app.stillwater.ui.reader.PdfReaderViewModel<String>(
            app.stillwater.source.OpenTarget.Pdf(android.net.Uri.fromFile(pdf).toString(), "Gavotte", 0, false), pages, onPage = {},
        )
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                app.stillwater.ui.reader.ReaderContent(vm, "Gavotte", null, onBack = {}, layoutKey = "render-page-retry")
            }
        }
        val out = File("build/shell-renders").apply { mkdirs() }
        fun captureRetry(name: String, count: Int) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Retry page").fetchSemanticsNodes().size == count }
            File(out, name).outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        captureRetry("phone-reader-page-retry.png", 1)
        compose.onNodeWithContentDescription("Reader options").performClick()
        compose.onNodeWithText("Half pages").performClick()
        captureRetry("phone-reader-half-page-retry.png", 2)
        vm.close()
    }

    /**
     * The PDF reader drawing on a PDF, with a saved ink layer and a draft. Ink's native code and the real
     * PdfRenderer don't run here, so the pages, the layer and the strokes are fakes ("x,y x,y …" in page units).
     */
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun tabletReaderInk() {
        val pdf = File(c.libraryRoot, "manual.pdf").apply { writeBytes("%PDF-1.4".toByteArray()) }
        val sheet = object : app.stillwater.ingest.PdfPages {
            override fun open(fd: android.os.ParcelFileDescriptor) = object : app.stillwater.ingest.PdfDoc {
                override val pageCount = 3
                override fun renderPage(index: Int, maxEdge: Int): Bitmap {
                    val w = (maxEdge / 1.4142f).toInt(); val bmp = Bitmap.createBitmap(w, maxEdge, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp).apply { drawColor(android.graphics.Color.WHITE) }
                    // Grey bars standing in for lines of text, in paragraphs of five.
                    val line = Paint().apply { color = android.graphics.Color.LTGRAY; strokeWidth = w * 0.008f }
                    for (row in 0 until 40) {
                        val y = w * (0.12f + row * 0.032f + (row / 5) * 0.03f)
                        val end = if (row % 5 == 4) 0.6f else 0.92f
                        canvas.drawLine(w * 0.08f, y, w * end, y, line)
                    }
                    return bmp
                }
                override fun close() = fd.close()
            }
        }
        fun draw(canvas: Canvas, strokes: List<String>, width: Float) {
            for (s in strokes) {
                val (colour, points) = s.split(":")
                val path = android.graphics.Path()
                points.split(" ").map { it.split(",").map { v -> v.toFloat() * width / 1000f } }.forEachIndexed { i, (x, y) ->
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                canvas.drawPath(path, Paint().apply {
                    color = colour.toLong(16).toInt(); style = Paint.Style.STROKE; strokeWidth = width / 300f
                    isAntiAlias = true; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
                })
            }
        }
        val layer = File(c.libraryRoot, "layer.ink")
        val store = object : app.stillwater.versions.InkStore<String> {
            override fun save(path: File, layer: app.stillwater.versions.InkLayer<String>) = Unit
            override fun load(path: File) = app.stillwater.versions.InkLayer(mapOf(
                0 to listOf("FFD32F2F:150,175 210,160 270,175", "FF1565C0:600,330 640,300 680,330 640,360 600,330", "FF1B1B1F:820,470 860,470"),
            ))
        }
        val nodes = listOf(
            app.stillwater.versions.VersionNode("v1", null, "Lesson notes", "Pixel Tablet", 1_764_300_000_000L, true, true),
            app.stillwater.versions.VersionNode("v2", app.stillwater.versions.VersionRef.Local("v1"), "Final", "Pixel Tablet", 1_764_400_000_000L, true, true),
        )
        val versions = object : app.stillwater.versions.Versions<String> {
            override fun observe(fileId: String) = kotlinx.coroutines.flow.flowOf(nodes)
            override suspend fun save(fileId: String, parent: app.stillwater.versions.VersionRef?, layer: app.stillwater.versions.InkLayer<String>, name: String?) = "v3"
            override fun layerFile(node: app.stillwater.versions.VersionNode) = layer
        }
        val ink = object : app.stillwater.ui.reader.InkCanvas<String> {
            override fun draw(canvas: Canvas, strokes: List<String>, pageWidthPx: Float) = draw(canvas, strokes, pageWidthPx)
            override fun hits(stroke: String, x: Float, y: Float, radius: Float) = false
            override fun splitOutside(stroke: String, x: Float, y: Float, radius: Float): List<String>? = null
            @androidx.compose.runtime.Composable
            override fun Input(
                tool: app.stillwater.ui.reader.InkTool, fingerDraws: Boolean, onStroke: (String) -> Unit,
                onErase: (Float, Float) -> Unit, modifier: androidx.compose.ui.Modifier, onEraseGesture: (Boolean) -> Unit,
            ) = androidx.compose.foundation.layout.Box(modifier)
        }
        val vm = app.stillwater.ui.reader.PdfReaderViewModel(
            app.stillwater.source.OpenTarget.Pdf(android.net.Uri.fromFile(pdf).toString(), "Bike repair manual", 0, false),
            sheet, onPage = {}, fileId = "manual", versions = versions,
            renderer = app.stillwater.versions.InkPageRenderer(store) { canvas, strokes -> draw(canvas, strokes, canvas.width.toFloat()) },
        )
        vm.addStroke(0, "FF1565C0:380,300 400,280 420,300 440,280 460,300")
        compose.setContent {
            StillwaterTheme(Palettes.default) { app.stillwater.ui.reader.ReaderContent(vm, "Bike repair manual", ink, onBack = {}) }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Draw").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        val out = File("build/shell-renders").apply { mkdirs() }
        File(out, "tablet-reader-ink.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        vm.close()
    }
}
