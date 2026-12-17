package app.stillwater.ui

import app.stillwater.core.model.IngestStatus
import app.stillwater.source.SourceId
import app.stillwater.core.model.FileKind
import app.stillwater.source.FileCard
import app.stillwater.ui.library.ListOptions
import app.stillwater.ui.library.QuickFilter
import app.stillwater.ui.library.SortOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class ListOptionsTest {
    private fun c(
        id: String, title: String = id, added: Long = 0, dur: Long? = null, size: Long? = null, played: Long? = null,
        watched: Boolean = false, resumable: Boolean = false, fav: Boolean = false, status: IngestStatus = IngestStatus.READY,
        kind: FileKind = FileKind.VIDEO, role: app.stillwater.core.model.ContentRole? = null,
    ) = FileCard(SourceId.ThisDevice, id, title, kind, dur, null, size, status, addedAt = added, watched = watched,
        resumable = resumable, lastPlayedAt = played, favorite = fav, role = role)

    private val cards = listOf(
        c("a", "banana", added = 3, dur = 60_000, size = 10, played = 5),
        c("b", "Apple", added = 1, dur = 30 * 60_000, size = 30, watched = true, played = 9),
        c("c", "cherry", added = 2, dur = null, size = null, resumable = true, fav = true, played = 7),
        c("d", "date", added = 4, status = IngestStatus.ACQUIRING),
    )
    private fun ids(o: ListOptions) = o.apply(cards).map { it.id }

    @Test fun sorts() {
        assertEquals(listOf("d", "a", "c", "b"), ids(ListOptions(sort = SortOrder.NEWEST)))
        assertEquals(listOf("b", "c", "a", "d"), ids(ListOptions(sort = SortOrder.OLDEST)))
        assertEquals(listOf("b", "a", "c", "d"), ids(ListOptions(sort = SortOrder.TITLE)))
        assertEquals(listOf("b", "a", "c", "d"), ids(ListOptions(sort = SortOrder.LONGEST)))   // unknown lengths last
        assertEquals(listOf("a", "b", "c", "d"), ids(ListOptions(sort = SortOrder.SHORTEST)))
        assertEquals(listOf("b", "a", "c", "d"), ids(ListOptions(sort = SortOrder.LARGEST)))
        assertEquals(listOf("b", "c", "a", "d"), ids(ListOptions(sort = SortOrder.RECENTLY_WATCHED)))
    }

    @Test fun `filters keep items that are still being added`() {
        assertEquals(setOf("a", "d"), ids(ListOptions(filter = QuickFilter.UNWATCHED)).toSet())
        assertEquals(setOf("c", "d"), ids(ListOptions(filter = QuickFilter.IN_PROGRESS)).toSet())
        assertEquals(setOf("b", "d"), ids(ListOptions(filter = QuickFilter.WATCHED)).toSet())
        assertEquals(setOf("c", "d"), ids(ListOptions(filter = QuickFilter.FAVORITES)).toSet())
        assertEquals(setOf("a", "d"), ids(ListOptions(filter = QuickFilter.SHORT)).toSet())
        assertEquals(setOf("b", "d"), ids(ListOptions(filter = QuickFilter.LONG)).toSet())
    }

    @Test fun `kind filter keeps only that kind and null keeps all`() {
        val mixed = listOf(c("v", kind = FileKind.VIDEO), c("p", kind = FileKind.PDF), c("o", kind = FileKind.OTHER))
        assertEquals(listOf("p"), ListOptions(kind = FileKind.PDF).apply(mixed).map { it.id })
        assertEquals(setOf("v", "p", "o"), ListOptions(kind = null).apply(mixed).map { it.id }.toSet())
    }

    @Test fun `kind chips show only when there is a choice or a filter to clear`() {
        assertEquals(false, app.stillwater.ui.library.showKindChips(setOf(FileKind.VIDEO), null))
        assertEquals(false, app.stillwater.ui.library.showKindChips(emptySet(), null))
        assertEquals(true, app.stillwater.ui.library.showKindChips(setOf(FileKind.VIDEO, FileKind.PDF), null))
        assertEquals(true, app.stillwater.ui.library.showKindChips(setOf(FileKind.PDF), FileKind.PDF))
    }

    @Test fun `card labels per kind`() {
        fun card(kind: FileKind, dur: Long? = null, pages: Int? = null, ext: String? = null, size: Long? = 2048) =
            FileCard(SourceId.ThisDevice, "x", "X", kind, dur, null, size, pageCount = pages, extension = ext)
        assertEquals("1:05", app.stillwater.ui.library.cornerBadge(card(FileKind.VIDEO, dur = 65_000)))
        assertEquals("PDF", app.stillwater.ui.library.cornerBadge(card(FileKind.PDF, pages = 3)))
        assertEquals("ZIP", app.stillwater.ui.library.cornerBadge(card(FileKind.OTHER, ext = "zip")))
        assertEquals(null, app.stillwater.ui.library.cornerBadge(card(FileKind.OTHER)))
        assertEquals("3 pages · 2.0 KB", app.stillwater.ui.library.cardSubtitle(card(FileKind.PDF, pages = 3)))
        assertEquals("1 page · 2.0 KB", app.stillwater.ui.library.cardSubtitle(card(FileKind.PDF, pages = 1)))
        assertEquals("2.0 KB", app.stillwater.ui.library.cardSubtitle(card(FileKind.OTHER, ext = "zip")))
        assertEquals("3 pages · 3 versions · 2.0 KB", app.stillwater.ui.library.cardSubtitle(card(FileKind.PDF, pages = 3).copy(versionCount = 3)))
        assertEquals("1 version · 2.0 KB", app.stillwater.ui.library.cardSubtitle(card(FileKind.OTHER).copy(versionCount = 1)))
    }

    @Test fun `sheet music filter keeps only files marked as sheet music`() {
        val music = listOf(
            c("m", kind = FileKind.PDF, role = app.stillwater.core.model.ContentRole.SHEET_MUSIC),
            c("k", kind = FileKind.PDF, role = app.stillwater.core.model.ContentRole.BOOK),
            c("u", kind = FileKind.PDF),
        )
        assertEquals(listOf("m"), ListOptions(filter = QuickFilter.SHEET_MUSIC).apply(music).map { it.id })
    }

    @Test fun `unclassified files keep every feature`() {
        val r = app.stillwater.core.model.ContentRole
        assertEquals(true, r.isMusic(null)); assertEquals(true, r.isReadable(null))
        assertEquals(true, r.isMusic(app.stillwater.core.model.ContentRole.SHEET_MUSIC))
        assertEquals(false, r.isReadable(app.stillwater.core.model.ContentRole.SHEET_MUSIC))
        assertEquals(false, r.isMusic(app.stillwater.core.model.ContentRole.BOOK))
        assertEquals(true, r.isReadable(app.stillwater.core.model.ContentRole.BOOK))
        assertEquals(false, r.isMusic(app.stillwater.core.model.ContentRole.OTHER))
        assertEquals(false, r.isReadable(app.stillwater.core.model.ContentRole.OTHER))
    }

    @Test fun `music filters combine groups, instruments and genres`() {
        val role = app.stillwater.core.model.ContentRole.SHEET_MUSIC
        val scores = listOf(
            c("a", kind = FileKind.PDF, role = role).copy(musicLabels = setOf(1L, 10L, 20L)), // group 1, clarinet, VGM
            c("b", kind = FileKind.PDF, role = role).copy(musicLabels = setOf(10L, 21L)),     // clarinet, jazz
            c("c", kind = FileKind.PDF, role = role).copy(musicLabels = setOf(1L, 11L, 20L)), // group 1, flute, VGM
        )
        fun ids(m: app.stillwater.ui.library.MusicFilter) =
            ListOptions(filter = QuickFilter.SHEET_MUSIC, music = m, sort = SortOrder.TITLE).apply(scores).map { it.id }
        assertEquals(listOf("a", "b", "c"), ids(app.stillwater.ui.library.MusicFilter()))
        assertEquals(listOf("a", "c"), ids(app.stillwater.ui.library.MusicFilter(group = 1)))
        assertEquals(listOf("a", "b"), ids(app.stillwater.ui.library.MusicFilter(instruments = setOf(10))))
        assertEquals("Clarinet + Video Game Music", listOf("a"), ids(app.stillwater.ui.library.MusicFilter(instruments = setOf(10), genres = setOf(20))))
        assertEquals("any of several instruments", listOf("a", "b", "c"), ids(app.stillwater.ui.library.MusicFilter(instruments = setOf(10, 11))))
        val kept = app.stillwater.ui.library.MusicFilter(group = 1, instruments = setOf(10, 11), genres = setOf(20)).keepOnly(setOf(11, 20))
        assertEquals(app.stillwater.ui.library.MusicFilter(null, setOf(11), setOf(20)), kept)
    }
}
