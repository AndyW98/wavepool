package app.stillwater.ingest

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkResolverTest {
    @Test fun `prefers og video secure url and resolves relative paths`() {
        val html = """
            <html><head>
            <meta content="Sunset &amp; Waves" property="og:title">
            <meta property='og:video' content='/media/plain.mp4'>
            <meta property="og:video:secure_url" content="https://cdn.example.com/secure.mp4">
            <title>ignored</title>
            </head><body><video src="inline.webm"></video></body></html>
        """.trimIndent()
        val info = LinkResolver.parse("https://example.com/watch/1", html)
        assertEquals("Sunset & Waves", info.title)
        assertEquals(
            listOf("https://cdn.example.com/secure.mp4", "https://example.com/media/plain.mp4", "https://example.com/watch/inline.webm"),
            info.mediaUrls,
        )
    }

    @Test fun `falls back to source elements and title tag`() {
        val html = """<title> My   Clip </title><video><source src="a.m3u8" type="application/x-mpegURL"><source src="b.mp4" type="video/mp4"></video>"""
        val info = LinkResolver.parse("http://h/p/", html)
        assertEquals("My Clip", info.title)
        assertEquals(listOf("http://h/p/b.mp4"), info.mediaUrls)
    }

    @Test fun `ignores blob and data urls`() {
        val info = LinkResolver.parse("https://h/", """<video src="blob:https://h/abc"></video><video src="data:video/mp4;base64,AA"></video>""")
        assertTrue(info.mediaUrls.isEmpty())
    }

    @Test fun `hls and dash sources are streams, not files`() {
        val html = """
            <video><source src="/hls/master.m3u8" type="application/vnd.apple.mpegurl">
            <source src="https://cdn.example.com/d/manifest.mpd" type="application/dash+xml"></video>
            <meta property="og:video" content="https://cdn.example.com/live/index.m3u8?token=1">
        """.trimIndent()
        val info = LinkResolver.parse("https://example.com/watch", html)
        assertTrue(info.mediaUrls.isEmpty())
        assertEquals(
            listOf(
                "https://example.com/hls/master.m3u8",
                "https://cdn.example.com/d/manifest.mpd",
                "https://cdn.example.com/live/index.m3u8?token=1",
            ),
            info.streamUrls,
        )
    }

    @Test fun `finds media urls in player scripts, including json-escaped ones`() {
        val html = """
            <script>jwplayer("p").setup({ file: "https://cdn.example.com/v/clip-720.mp4?e=1&amp;s=2", image: "x.jpg" });</script>
            <script>var cfg = {"sources":[{"src":"https:\/\/media.example.net\/hls\/v.m3u8"}]};</script>
            <img src="https://cdn.example.com/poster.mp4.jpg">
        """.trimIndent()
        val info = LinkResolver.parse("https://example.com/", html)
        assertEquals(listOf("https://cdn.example.com/v/clip-720.mp4?e=1&s=2"), info.mediaUrls)
        assertEquals(listOf("https://media.example.net/hls/v.m3u8"), info.streamUrls)
    }

    @Test fun `iframe embeds are kept, ads and widgets are not`() {
        val html = """
            <iframe src="https://player.vimeo.com/video/123"></iframe>
            <iframe data-src="//www.dailymotion.com/embed/video/x8abc"></iframe>
            <iframe src="https://googleads.g.doubleclick.net/pagead/ads?x=1"></iframe>
            <iframe src="https://www.facebook.com/plugins/like.php?href=x"></iframe>
            <iframe src="about:blank"></iframe>
        """.trimIndent()
        val info = LinkResolver.parse("https://blog.example.org/post", html)
        assertEquals(
            listOf("https://player.vimeo.com/video/123", "https://www.dailymotion.com/embed/video/x8abc"),
            info.embedUrls,
        )
        assertEquals(info.embedUrls, info.all)
    }

    @Test fun `og image becomes the preview image`() {
        val info = LinkResolver.parse("https://h/p", """<meta property="og:image" content="/thumb.jpg">""")
        assertEquals("https://h/thumb.jpg", info.imageUrl)
    }

    @Test fun `manifest detection by url and type`() {
        assertTrue(LinkResolver.isManifest("https://h/a/master.m3u8?x=1"))
        assertTrue(LinkResolver.isManifest("https://h/manifest.MPD"))
        assertTrue(!LinkResolver.isManifest("https://h/a.mp4"))
        assertTrue(LinkResolver.isManifestType("application/x-mpegURL; charset=utf-8"))
        assertTrue(LinkResolver.isManifestType("audio/mpegurl"))
        assertTrue(!LinkResolver.isManifestType("video/mp4"))
    }

    private val at = "https://site.example/blog/post"
    private fun parse(html: String) = LinkResolver.parse(at, html)

    @Test fun `structured data names videos, and a player page is only used without a file`() {
        val page = parse(
            """<script type="application/ld+json">{"@graph":[{"@type":"Article","video":{"@type":["VideoObject"],"name":"Tide &amp; time",
            "contentUrl":"https://cdn.example/tide.mp4","embedUrl":"https://player.example/1"}},
            {"@type":"VideoObject","embedUrl":"https://player.vimeo.com/video/9"}]}</script>
            <script type="application/ld+json">{not json</script>""",
        )
        assertEquals(listOf("https://cdn.example/tide.mp4"), page.mediaUrls)
        assertEquals(listOf("https://player.vimeo.com/video/9"), page.embedUrls)
        assertEquals("Tide & time", page.titles["https://cdn.example/tide.mp4"])
    }

    @Test fun `base, lazy, linked, embedded and relative media are found`() {
        val page = parse(
            """<base href="/media/"><video data-src="lazy.mp4"></video><a href="linked.webm">Get it</a>
            <embed type="video/mp4" src="embedded.mp4"><script>player({file: "/hls/live.m3u8?a=1\u0026b=2", alt: "../up.mp4"})</script>
            <!-- <video src="old.mp4"></video> --><a href="/about">x</a>""",
        )
        assertEquals(
            listOf("media/lazy.mp4", "media/embedded.mp4", "media/linked.webm", "up.mp4").map { "https://site.example/$it" }, page.mediaUrls,
        )
        assertEquals(listOf("https://site.example/hls/live.m3u8?a=1&b=2"), page.streamUrls)
    }

    @Test fun `a second format of one video is an alternate, a second video is not`() {
        val page = parse("""<video><source src="/a.mp4"><source src="/a.webm"></video><video src="/b.mp4"></video>""")
        assertEquals(listOf("https://site.example/a.mp4", "https://site.example/b.mp4"), page.videos)
        assertEquals(setOf("https://site.example/a.webm"), page.alternates)
    }

    @Test fun `an og video that is a player page is an embed`() {
        val page = parse("""<meta property="og:video" content="https://player.example/v/1"><meta property="og:video:type" content="text/html">""")
        assertEquals(emptyList<String>(), page.mediaUrls)
        assertEquals(listOf("https://player.example/v/1"), page.embedUrls)
    }

    @Test fun `the largest version of each image is taken, with a smaller one to show`() {
        val page = parse(
            """<img src="s.jpg" srcset="s.jpg 150w, m.jpg 640w, l.jpg 2048w" alt="Harbour  at dusk">
            <a href="/full/one.jpg"><img src="/thumb/one.jpg" width="80" height="80"></a>
            <picture><source srcset="p-800.webp 800w, p-1600.webp 1600w"><img src="p.jpg"></picture>
            <img src="data:image/gif;base64,R0" data-src="lazy.png"><img src="x1.jpg" srcset="x1.jpg 1x, x2.jpg 2x">
            <a href="/files/listed.png">listed.png</a>""",
        )
        assertEquals(
            listOf("blog/l.jpg", "full/one.jpg", "blog/p-1600.webp", "blog/lazy.png", "blog/x2.jpg", "files/listed.png").map { "https://site.example/$it" },
            page.images.map { it.url },
        )
        assertEquals(PageImage("https://site.example/blog/l.jpg", "https://site.example/blog/m.jpg", "Harbour at dusk"), page.images.first())
        assertEquals("https://site.example/thumb/one.jpg", page.images[1].thumbnailUrl)
    }

    @Test fun `icons, tracking pixels, drawings, templates and wiki pages are not images`() {
        val page = parse(
            """<img src="i.png" width="32" height="32"><img src="/pixel.gif"><img src="/logo.svg"><img src="/img/sprite.png">
            <img src="${'$'}{photo.url}"><img src="{{src}}"><a href="/wiki/File:Boat.jpg">Boat</a><img src="/google-pixel-9.jpg">
            <script>var t = '<img src="/in-script.jpg">'</script>""",
        )
        assertEquals(listOf("https://site.example/google-pixel-9.jpg"), page.images.map { it.url })
    }

    @Test(timeout = 20_000) fun `broken and very long markup is read quickly`() {
        val page = parse("<img alt=\"5\" tall\" src=\"/ok.jpg\"><img src='" + "a".repeat(200_000) + "<video src=/v.mp4>" + "<p \"".repeat(20_000))
        assertTrue("https://site.example/ok.jpg" in page.images.map { it.url })
    }
}
