package app.stillwater.ui

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IncomingShareTest {
    private val pdf = Uri.parse("content://mail.example/attachments/Etude.pdf")
    private val xml = Uri.parse("content://files.example/scores/Song.musicxml")

    @Test fun `a link shared as text goes to the link flow`() {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://youtu.be/abc")
        assertEquals(IncomingShare.Text("https://youtu.be/abc"), IncomingShare.parse(intent))
    }

    @Test fun `a link stays a link even when the sharing app adds a thumbnail stream`() {
        val intent = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, "https://example.com/v").putExtra(Intent.EXTRA_STREAM, pdf)
        assertEquals(IncomingShare.Text("https://example.com/v"), IncomingShare.parse(intent))
    }

    @Test fun `a single shared file is a file even with a generic type`() {
        val intent = Intent(Intent.ACTION_SEND).setType("*/*").putExtra(Intent.EXTRA_STREAM, pdf)
        assertEquals(IncomingShare.Files(listOf(pdf)), IncomingShare.parse(intent))
    }

    @Test fun `a text file with no text extra is a file`() {
        val md = Uri.parse("content://notes.example/n/readme.md")
        val intent = Intent(Intent.ACTION_SEND).setType("text/markdown").putExtra(Intent.EXTRA_STREAM, md)
        assertEquals(IncomingShare.Files(listOf(md)), IncomingShare.parse(intent))
    }

    @Test fun `send with neither text nor stream is ignored`() {
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_SEND).setType("image/png")))
    }

    @Test fun `several shared files keep their order and drop duplicates`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(pdf, xml, pdf))
        assertEquals(IncomingShare.Files(listOf(pdf, xml)), IncomingShare.parse(intent))
    }

    @Test fun `several files fall back to the clip data`() {
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/pdf")
        intent.clipData = android.content.ClipData.newRawUri("files", pdf).apply { addItem(android.content.ClipData.Item(xml)) }
        assertEquals(IncomingShare.Files(listOf(pdf, xml)), IncomingShare.parse(intent))
    }

    @Test fun `open with for a PDF content uri is a file`() {
        assertEquals(IncomingShare.Files(listOf(pdf)), IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(pdf, "application/pdf")))
        // A provider that labels a PDF as generic data is recognised by the name.
        assertEquals(IncomingShare.Files(listOf(pdf)), IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(pdf, "application/octet-stream")))
    }

    @Test fun `open with no longer takes MusicXML, which Wave Pool can't show`() {
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(xml, "application/vnd.recordare.musicxml+xml")))
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(xml, "application/octet-stream")))
    }

    @Test fun `open with ignores other types and non-content uris`() {
        val png = Uri.parse("content://x/pic.png")
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(png, "image/png")))
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("file:///sdcard/a.pdf"), "application/pdf")))
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("https://x/a.pdf"), "application/pdf")))
    }

    @Test fun `other actions and null are ignored`() {
        assertNull(IncomingShare.parse(null))
        assertNull(IncomingShare.parse(Intent(Intent.ACTION_MAIN)))
    }

    /** Reports a display name and size like a mail app or file manager does. */
    class NamedProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
            if (uri.lastPathSegment == "broken") throw SecurityException("no grant")
            if (uri.lastPathSegment == "nameless") return null
            return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>("Etude No. 3.pdf", 1234L)) }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
    }

    @Test fun `picked files carry the display name and size, with the last path segment as a fallback`() {
        Robolectric.setupContentProvider(NamedProvider::class.java, "named.example")
        val resolver = ApplicationProvider.getApplicationContext<android.app.Application>().contentResolver
        val named = Uri.parse("content://named.example/doc/1")
        val nameless = Uri.parse("content://named.example/doc/nameless")
        val broken = Uri.parse("content://named.example/doc/broken")
        val picked = IncomingShare.pick(resolver, listOf(named, nameless, broken))
        assertEquals(PickedFile(named.toString(), "Etude No. 3.pdf", 1234L), picked[0])
        assertEquals(PickedFile(nameless.toString(), "nameless", null), picked[1])
        assertEquals(PickedFile(broken.toString(), "broken", null), picked[2])
    }

    @Test fun `shared files are copied into staging right away, unreadable ones are skipped, and staging is cleaned after ingest`() {
        val dir = java.nio.file.Files.createTempDirectory("share").toFile()
        val source = java.io.File(dir, "Etude.pdf").apply { writeText("%PDF-fake") }
        val storage = app.stillwater.storage.LibraryStorage(java.io.File(dir, "lib"))
        val resolver = ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver
        val staged = IncomingShare.stage(resolver, listOf(
            PickedFile(Uri.fromFile(source).toString(), "Etude.pdf", 9),
            PickedFile(Uri.fromFile(java.io.File(dir, "gone.pdf")).toString(), "gone.pdf", 1),
        ), storage::newSharedInput)
        assertEquals(1, staged.size)
        val copy = java.io.File(java.net.URI(staged.single().uri))
        assertEquals("%PDF-fake", copy.readText())
        assertEquals("pdf", copy.extension)
        assertEquals("Etude.pdf", staged.single().displayName)
        // #119: the copy keeps the real name, so the import is titled "Etude", not after a temporary file.
        assertEquals("Etude.pdf", copy.name)
        val staging = copy.parentFile!!.parentFile!!
        assertEquals("the failed copy leaves nothing behind", 1, staging.listFiles()!!.size)
        assertEquals(1, copy.parentFile!!.listFiles()!!.size)
        storage.deleteRecordingInput(staged.single().uri)
        assertEquals(false, copy.exists())
        assertEquals("its folder goes too", false, copy.parentFile!!.exists())
        assertEquals("odd names are kept as they are", "weird.name with space", storage.newSharedInput("weird.name with space").name)
    }

    @Test fun `two shared files with the same name don't collide`() {
        val dir = java.nio.file.Files.createTempDirectory("share").toFile()
        val storage = app.stillwater.storage.LibraryStorage(java.io.File(dir, "lib"))
        val a = storage.newSharedInput("Etude.pdf")
        val b = storage.newSharedInput("Etude.pdf")
        assertEquals("Etude.pdf", a.name)
        assertEquals("Etude.pdf", b.name)
        assertEquals(false, a.absolutePath == b.absolutePath)
    }

    @Test fun `shared file names are made safe`() {
        assertEquals("Etude No. 3.pdf", app.stillwater.storage.sharedFileName("Etude No. 3.pdf"))
        assertEquals("secret.pdf", app.stillwater.storage.sharedFileName("../../secret.pdf"))
        assertEquals("ab.pdf", app.stillwater.storage.sharedFileName("a:b*?.pdf"))
        assertEquals("Song.musicxml", app.stillwater.storage.sharedFileName("Song.MUSICXML"))
        assertEquals("shared", app.stillwater.storage.sharedFileName(null))
        assertEquals("shared", app.stillwater.storage.sharedFileName("   "))
        assertEquals(100, app.stillwater.storage.sharedFileName("x".repeat(300)).length)
        assertEquals("shared.pdf", app.stillwater.storage.sharedFileName(".pdf"))
    }
}
