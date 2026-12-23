# Videos and images from pages: design

Iteration 17. Extends [page scraping](2026-11-28-page-scraping-design.md).

**Asked for (Andy, 2026-12-23):** "I'd also like to expand the video scraping to be more robust, and for it to also
scrape images."

## Goals

- Find more of the videos a page publishes, and download them when the site checks where a request comes from.
- Offer the page's images too, and let the owner choose what to add.
- Save images through the same pipeline as every other link, with a thumbnail in the library.

**Not goals:** getting around sign-ins, paywalls or DRM; following a site's other pages; adding anything the owner
didn't choose.

## Weak spots found in the code

| Today | Change |
|---|---|
| Files on a page are fetched with no `Referer` and an `okhttp` User-Agent, so sites that check them answer 403 | Send the page as `Referer` and the phone's browser User-Agent; pass `Referer` to yt-dlp |
| Only `<meta>`, `<video>`, `<source>`, `<iframe>` and absolute media URLs in the source are read | Also `<base>`, JSON-LD `contentUrl`/`embedUrl`, lazy attributes (`data-src`…), links to media files, `<embed>`/`<object>`, relative URLs in player configs |
| Every iframe counts as a video | Look one level inside; one that isn't a known player and holds no media is listed but not selected |
| A page that builds its player with JavaScript finds nothing | Load the page in a hidden, isolated WebView and read what it requests |
| "Add N videos" adds everything | A list with thumbnails and a choice per item |
| An outdated yt-dlp just fails | On a failed read, update it at most once an hour (not on metered data) and try again |

## Approaches for pages built with JavaScript

1. **A hidden WebView, used when the plain read finds nothing or the owner taps "Look more closely"** (chosen). No new
   dependency, and it sees what the page really requests.
2. Always use the WebView. Finds the most, but every link takes seconds longer and runs the page's scripts.
3. Only improve the parser. Quick, but these pages stay unreadable.

## Behaviour

- Order: yt-dlp, then the plain page read, then (only if nothing was found) the WebView. **Look more closely** runs all
  three and merges them.
- Videos start selected. Images start selected only when the page has no video. At most 200 images are listed.
- The largest version of an image is taken: the linked file, else the largest `srcset` candidate, else `src`. Images
  declared smaller than 100 pixels, `data:` images, SVG, icons and tracking pixels are skipped.
- An image stays `FileKind.OTHER` with its image type, as picked images are now. It opens in the existing image viewer.
- The page's address is stored in the row's existing `pageUrl`, so a download that resumes later still sends it. No
  database change.

## Isolation of the WebView

A WebView profile of its own, deleted after each use; without multi-profile support this step is skipped. No file or
content access, no permissions, no downloads, no JavaScript interface, muted, at most 15 seconds. It never uses the
assistant browser's profiles or sign-ins.

## Testing

Parser, merging, headers and the choice list: JVM and Robolectric tests with a local web server. The WebView sits behind
the `PageLoader` port. **Needs a phone:** the WebView step and real sites.
