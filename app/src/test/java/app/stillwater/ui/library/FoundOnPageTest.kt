package app.stillwater.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.extract.LinkInfo.Entry
import app.stillwater.extract.LinkInfo.MediaType
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FoundOnPageTest {
    @get:Rule val compose = createComposeRule()

    private val entries = listOf(
        Entry("https://s/a.mp4", "Harbour", 61.0),
        Entry("https://s/b.mp4", "Advert", null, suggested = false),
        Entry("https://s/1.jpg", "Pier", null, MediaType.IMAGE, suggested = false),
        Entry("https://s/2.jpg", "Boats", null, MediaType.IMAGE, suggested = false),
    )

    @Test fun `the likely items that aren't in the library start chosen`() {
        assertEquals(listOf(0), suggestedItems(entries, emptySet()))
        assertEquals(emptyList<Int>(), suggestedItems(entries, setOf("https://s/a.mp4")))
    }

    @Test fun `items are chosen one by one or all together, but not ones already in the library`() {
        var chosen by mutableStateOf(suggestedItems(entries, emptySet()))
        compose.setContent { FoundOnPage(entries, setOf("https://s/2.jpg"), chosen) { chosen = it } }
        compose.onNodeWithText("Harbour").assertIsOn()
        compose.onNodeWithText("Advert").assertIsOff().performClick()
        compose.onNodeWithContentDescription("Pier").assertIsOff().performClick().assertIsOn()
        compose.onNodeWithContentDescription("Boats, already in your library").assertIsNotEnabled()
        assertEquals(setOf(0, 1, 2), compose.runOnIdle { chosen.toSet() })
        compose.onNodeWithText("Images · 1 of 2").assertExists()
    }
}
