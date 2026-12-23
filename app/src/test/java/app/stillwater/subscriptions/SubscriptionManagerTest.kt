package app.stillwater.subscriptions

import app.stillwater.data.local.FolderFilter
import app.stillwater.extract.Downloaded
import app.stillwater.extract.LinkExtractor
import app.stillwater.extract.LinkInfo
import app.stillwater.extract.Quality
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubscriptionManagerTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var t: TestLibrary
    private var listing: LinkInfo = LinkInfo.Playlist("Channel", "https://site/c", null, emptyList())
    private var fail: Exception? = null
    private val extractor = object : LinkExtractor {
        override suspend fun inspect(url: String, referer: String?): LinkInfo = fail?.let { throw it } ?: listing
        override suspend fun download(url: String, quality: Quality, outDir: File, baseName: String, subtitleLangs: List<String>, referer: String?, onProgress: suspend (Float?) -> Unit): Downloaded = error("unused")
        override suspend fun version() = null
        override suspend fun update() = false
    }
    private lateinit var m: SubscriptionManager

    private fun entries(vararg ids: String) = ids.map { LinkInfo.Entry("https://site/v/$it", "Video $it", null) }
    private fun playlist(vararg ids: String) = LinkInfo.Playlist("Channel", "https://site/c", "Uploader", entries(*ids))

    @Before fun setUp() {
        t = TestLibrary(tmp.newFolder("lib"))
        m = SubscriptionManager(t.db.subscriptions(), extractor, t.library) { 42 }
    }

    @After fun tearDown() = t.close()

    private suspend fun titles() = t.library.videos(FolderFilter.All).first().map { it.title }.toSet()

    @Test fun `subscribing without backfill only adds future uploads`() = runTest {
        val folder = t.library.createFolder("Channel")
        val id = m.subscribe(playlist("1", "2"), folder, "P720", addExisting = false)
        assertEquals(emptySet<String>(), titles())

        listing = playlist("3", "1", "2")
        assertEquals(1, m.check(t.db.subscriptions().all().single()).added)
        assertEquals(setOf("Video 3"), titles())
        val row = t.db.localFiles().all().single().file
        assertEquals(folder, row.folderId)
        assertEquals("P720", row.downloadQuality)

        assertEquals(0, m.checkAll()) // nothing new the second time
        assertEquals(42L, t.db.subscriptions().all().single { it.id == id }.lastCheckedAt)
    }

    @Test fun `backfill, duplicate subscribe, failures and unsubscribe`() = runTest {
        val id = m.subscribe(playlist("1", "2"), null, null, addExisting = true)
        assertEquals(setOf("Video 1", "Video 2"), titles())
        assertEquals(id, m.subscribe(playlist("1", "2"), null, null, addExisting = true)) // same url: no duplicate
        assertEquals(2, titles().size)

        fail = IOException("HTTP Error 404")
        val r = m.check(t.db.subscriptions().all().single())
        assertEquals("HTTP Error 404", r.error)
        assertEquals("HTTP Error 404", t.db.subscriptions().all().single().lastError)

        fail = null
        listing = playlist("1", "2", "4")
        m.check(t.db.subscriptions().all().single())
        assertNull(t.db.subscriptions().all().single().lastError)

        m.unsubscribe(id)
        assertEquals(0, t.db.subscriptions().all().size)
        assertEquals(3, titles().size) // downloaded videos stay
    }

    @Test fun `what a page scan found is never taken for new uploads`() = runTest {
        m.subscribe(playlist("a"), null, null, addExisting = false)
        listing = LinkInfo.Playlist("Channel", "https://site/c", null, listOf(LinkInfo.Entry("https://site/logo.jpg", "x", null, LinkInfo.MediaType.IMAGE)), foundOnPage = true)
        val result = m.check(t.db.subscriptions().all().single())
        assertEquals(0, result.added)
        assertTrue(result.error != null)
        assertTrue(titles().isEmpty())
    }
}
