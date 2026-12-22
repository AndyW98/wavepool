package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.optimize.OptimizerPause
import app.stillwater.ai.optimize.OptimizerStage
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.testing.FakeOptimizer
import app.stillwater.testing.optimizerPlan
import app.stillwater.testing.optimizerSummary
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h2000dp-port-mdpi")
class OptimizerSectionTest {
    @get:Rule val compose = createComposeRule()

    private val settings get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container.aiSettings
    private var speech by mutableStateOf(SpeechSettings(output = SpeechBackend.ON_DEVICE, onDeviceVoice = "voice-kitten-nano/Bella"))
    private val previews = mutableListOf<String>()
    private var triedIt = 0
    private var opened: String? = null

    @After fun reset() = settings.setEnabled(false)

    private fun show(optimizer: FakeOptimizer): FakeOptimizer {
        val uris = object : UriHandler { override fun openUri(uri: String) { opened = uri } }
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                CompositionLocalProvider(LocalUriHandler provides uris) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        OptimizerSection(optimizer, speech, { speech = it }, { s, onPlaying -> onPlaying(); previews += s.onDeviceVoice }, { triedIt++ })
                    }
                }
            }
        }
        return optimizer
    }

    private fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) = button(text).performClick()
    private fun assertShown(vararg texts: String) = texts.forEach { compose.onNodeWithText(it, substring = true).assertExists() }
    private fun assertHidden(vararg texts: String) = texts.forEach { compose.onNodeWithText(it, substring = true).assertDoesNotExist() }

    @Test fun `the card is first in the AI page and only while AI is on`() {
        settings.setEnabled(false)
        compose.setContent {
            StillwaterTheme(Palettes.default) { Column(Modifier.verticalScroll(rememberScrollState())) { AiSection(FakeOptimizer()) } }
        }
        assertHidden("Optimize my AI")
        compose.runOnIdle { settings.setEnabled(true) }
        val card = compose.onNodeWithText("Optimize my AI").fetchSemanticsNode().positionInRoot.y
        val switch = compose.onNodeWithText("AI assistant").fetchSemanticsNode().positionInRoot.y
        assertEquals(true, card < switch)
    }

    @Test fun `without an optimizer the AI page is as before`() {
        settings.setEnabled(true)
        compose.setContent { StillwaterTheme(Palettes.default) { Column { AiSection(optimizer = null) } } }
        assertShown("AI assistant")
        assertHidden("Optimize my AI")
    }

    @Test fun `one confirmation starts the run, with terms left unaccepted by default`() {
        val optimizer = show(FakeOptimizer())
        compose.onNode(isHeading() and hasText("Optimize my AI")).assertExists()
        button("Optimize").assertHeightIsAtLeast(48.dp).performClick()
        assertShown("Downloads up to 5.9 GB", "Needs 7.4 GB of free space. You have 41.0 GB.", "only downloads on Wi-Fi", "medical advice")
        assertHidden("Supertonic", "Not enough room")
        compose.onNode(isToggleable()).assertIsOff().assertHeightIsAtLeast(48.dp)
        tap("Start")
        assertEquals(listOf(emptySet<String>()), optimizer.started)
        assertHidden("Optimize your AI?")
    }

    @Test fun `accepting the terms passes them to the run`() {
        val optimizer = show(FakeOptimizer())
        tap("Optimize")
        tap("Read the full terms (OpenRAIL-M) ›")
        assertEquals(ModelRegistry.supertonic.licence.url, opened)
        compose.onNodeWithText("I accept these terms").performClick()
        compose.onNode(isToggleable()).assertIsOn()
        tap("Start")
        assertEquals(listOf(setOf(ModelRegistry.supertonic.id)), optimizer.started)
    }

    @Test fun `without enough room it says how much to free up and can't start`() {
        val optimizer = FakeOptimizer().apply { plan = { optimizerPlan(free = 6_050_000_000L, wifiOnly = false, needsAcceptance = emptyList()) } }
        show(optimizer)
        tap("Optimize")
        assertShown("Free up at least 1.4 GB more", "Mobile data is allowed")
        assertHidden("I accept these terms")
        button("Start").assertIsNotEnabled()
        tap("Not now")
        assertHidden("Optimize your AI?")
        assertEquals(emptyList<Set<String>>(), optimizer.started)
    }

    @Test fun `the confirmation names the jobs whose own model is kept`() {
        show(FakeOptimizer().apply { plan = { optimizerPlan(keptCustom = listOf(OptimizerJob.CHAT)) } })
        tap("Optimize")
        assertShown("You added your own model for chat.")
    }

    @Test fun `a check that fails can be tried again`() {
        val optimizer = show(FakeOptimizer().apply { plan = { error("disk") } })
        tap("Optimize")
        assertShown("Couldn't check your device.")
        optimizer.plan = { optimizerPlan() }
        tap("Optimize")
        assertShown("Optimize your AI?")
    }

    @Test fun `progress is announced by step, not by tick, and Stop asks first`() {
        val running = OptimizerState.Running(
            OptimizerStage.TESTING, OptimizerJob.READ_ALOUD, 2, 5, 0.42f, setOf(OptimizerJob.SPEAK_TO_ASSISTANT), 25 * 60_000,
        )
        val optimizer = show(FakeOptimizer(running))
        assertShown("Testing 2 of up to 5", "About 25 minutes left", "42% done")
        val live = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        compose.onNode(live and isHeading() and hasText("Finding your best voice")).assertExists()
        compose.onNode(live and hasText("42% done")).assertDoesNotExist()
        compose.onNode(live and hasText("About 25 minutes left")).assertDoesNotExist()
        compose.onNode(hasText("Reading aloud") and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "In progress")).assertExists()
        tap("Stop")
        tap("Keep going")
        assertEquals(0, optimizer.stops)
        tap("Stop")
        compose.onNode(hasText("Stop") and hasClickAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.isDialog())).performClick()
        assertEquals(1, optimizer.stops)
    }

    @Test fun `a pause says why and hides the time left`() {
        show(FakeOptimizer(OptimizerState.Running(OptimizerStage.DOWNLOADING, OptimizerJob.CHAT, 1, 2, remainingMs = 60_000, pause = OptimizerPause.WIFI)))
        assertShown("Waiting for Wi-Fi. It carries on by itself.")
        assertHidden("left")
    }

    @Test fun `finished shows a line per verdict, and names and figures only under Details`() {
        show(FakeOptimizer(OptimizerState.Finished(optimizerSummary(mixed = true))))
        assertShown(
            "Answers without the internet", "Starts speaking in under a second", "Still uses the model you added",
            "Works, but slowly on this device", "Off. It doesn't run well enough on this device.",
        )
        assertHidden("Gemma", "Kokoro", "tokens")
        tap("Details")
        assertShown("Using Gemma 4 E2B", "11.4 tokens a second", "Pocket TTS: Didn't work: ran out of time", "Crashed: ran out of memory", "Using my-whisper.bin")
        tap("Details")
        assertHidden("Gemma")
    }

    @Test fun `Try it opens the chat and leaves the small card, where Undo still is`() {
        val optimizer = show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())))
        tap("Try it")
        assertEquals(1, triedIt)
        assertEquals(1, optimizer.dismissals)
        assertShown("Optimized on ", "Run again")
        assertHidden("Optimize my AI", "Undo")
        tap("See results")
        button("Undo").assertExists()
    }

    @Test fun `there's nothing to try or undo without a chat or an earlier setup`() {
        val summary = optimizerSummary(canUndo = false)
        show(FakeOptimizer(OptimizerState.Finished(summary.copy(outcomes = summary.outcomes.drop(1)))))
        assertHidden("Try it", "Undo")
    }

    @Test fun `Undo puts the earlier setup back`() {
        val optimizer = show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())))
        tap("Undo")
        assertEquals(listOf(false), optimizer.undos)
        assertShown("Undone. Your AI is set up as it was before.")
        assertHidden("All set")
    }

    @Test fun `Undo asks before it downloads again, and that can be cancelled`() {
        val gate = CompletableDeferred<Unit>()
        val optimizer = show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())).apply { missing = listOf(ModelRegistry.whisperSmall); undoGate = gate })
        tap("Undo")
        assertShown("Download your earlier setup again?")
        tap("Cancel")
        assertEquals(listOf(false), optimizer.undos)
        tap("Undo")
        tap("Download")
        assertEquals(listOf(false, false, true), optimizer.undos)
        tap("Undoing…") // cancels
        button("Undo").assertIsEnabled()
        tap("Undo")
        tap("Download")
        gate.complete(Unit)
        assertShown("Undone.")
    }

    @Test fun `a failed Undo says so and stays available`() {
        show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())).apply { undoFails = true })
        tap("Undo")
        assertShown("Couldn't put your earlier setup back.", "All set")
        button("Undo").assertIsEnabled()
    }

    @Test fun `Hear another switches to the model's next speaker and plays it`() {
        show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())))
        assertShown("Now: Bella")
        tap("Hear another")
        compose.waitForIdle()
        assertEquals("voice-kitten-nano/Bruno", speech.onDeviceVoice)
        assertEquals(listOf("voice-kitten-nano/Bruno"), previews)
        assertShown("Now: Bruno")
    }

    @Test fun `Hear another is hidden when something else reads aloud`() {
        speech = speech.copy(output = SpeechBackend.ANDROID)
        show(FakeOptimizer(OptimizerState.Finished(optimizerSummary())))
        assertHidden("Hear another")
    }

    @Test fun `a failed run says nothing changed and offers another try`() {
        val optimizer = show(FakeOptimizer(OptimizerState.Failed("The download stopped.")))
        assertShown("The download stopped.", "Nothing changed")
        tap("Try again")
        assertShown("Optimize your AI?")
        tap("Not now")
        tap("Close")
        assertEquals(1, optimizer.dismissals)
        assertShown("Optimize my AI")
    }

    @Test fun `the small card runs again and grows back for better models`() {
        val last = optimizerSummary()
        val optimizer = show(FakeOptimizer(OptimizerState.Idle(last)))
        assertHidden("Optimize my AI")
        tap("Run again")
        assertShown("Optimize your AI?")
        tap("Not now")
        compose.runOnIdle { optimizer.state.value = OptimizerState.Idle(last, betterModels = true) }
        assertShown("Optimize my AI", "There's newer AI to try since")
        assertHidden("Run again")
    }

    @Config(sdk = [35], qualifiers = "w360dp-h640dp-port-mdpi", fontScale = 2f)
    @Test fun `with very large text every action can still be reached`() {
        val optimizer = show(FakeOptimizer(OptimizerState.Finished(optimizerSummary(mixed = true))))
        for (label in listOf("Try it", "Hear another", "Undo", "Details", "Done")) button(label).performScrollTo().assertHeightIsAtLeast(48.dp)
        compose.runOnIdle { optimizer.state.value = OptimizerState.Idle() }
        button("Optimize").performScrollTo().performClick()
        button("I accept these terms").performScrollTo().performClick()
        tap("Start")
        assertEquals(1, optimizer.started.size)
    }
}
