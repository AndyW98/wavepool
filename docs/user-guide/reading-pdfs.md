# Reading PDFs

Tap a PDF in the library and it opens in Wave Pool's own reader. It's meant for things like
sheet music or manuals that you want to keep next to your videos, on this device or on another one.

Use the [sheet-music tools](sheet-music.md) to draw on a PDF, manage versions, print with ink,
or record a performance.

## In the reader

- **Scroll** to move through the pages, top to bottom.
- **Pinch** to zoom, from 1× up to 4×. Once zoomed, drag with one finger to pan; vertical drags
  still move through the document.
- The bar at the top shows the title and **Page 3 of 12**. **Back** returns to the library.
- Pages are drawn as you reach them, so a long document opens quickly.
- Rotating the device keeps your place.
- If a page fails to display, tap **Retry page** on it. The reader keeps your place.

## Turn pages with a pedal or keyboard

A Bluetooth page-turn pedal (AirTurn, PageFlip, Donner and similar) or a keyboard turns pages while
the reader is open. Pedals pair as a Bluetooth keyboard, so pair it in Android's Bluetooth settings first.

| Next page | Previous page |
|---|---|
| Right arrow, Down arrow, Page Down, Space, Enter | Left arrow, Up arrow, Page Up |

Holding a key turns one page, not many, and the first and last page stop where they are. If your pedal
is mounted the other way round, turn on **Swap directions** in **Settings → Library & playback →
Page-turn pedal**. Keys only turn pages while the pages have focus, so they don't interfere with typing
in a dialog.

## Half pages and two pages side by side

By default pages scroll. Open the reader's **⋮ menu** to choose another layout; Wave Pool remembers the
choice on this device.

- **Half pages** (best in portrait). The screen shows the top half of a page above the bottom half. Each
  turn replaces the half you have finished: the first turn puts the top of the next page above the bottom of
  the current one, so you can read on while you finish the bottom; the next turn brings in the bottom of the
  next page. Drag the divider between the halves to move it. Each page keeps its own divider position for
  that score, the way forScore does.
- **Two pages** (landscape, or a tablet or foldable that is wider than it is tall). Pages 1 and 2 show
  together, then 3 and 4, and so on; an odd last page is shown on its own. In portrait this falls back to
  scrolling. For one page at a time, choose **Scroll**.

Pedals and keyboard keys turn in these layouts too (including **Swap directions**), and so do taps when
you aren't drawing: tap the left side to go back, anywhere else to go forward. While drawing, use the pedal
or keys. Pinch to zoom as usual. Drawing works in every layout and lands on the page you draw on, and
**Concert Mode** uses the layout you chose. Outside Concert Mode, your place is saved as the page you are on (the left page in
two-page mode, the page you are finishing in half-page mode).

## Concert Mode

For a performance, open the reader's **⋮ menu** and choose **Concert Mode**. The score goes to
page one, and everything else gets out of the way:

- The top bar, drawing tools, annotation handle and banners are hidden, and the system bars go too (swipe in from the
  screen edge to see them for a moment).
- The screen stays on.
- Drawing is off, so a stray stylus or finger can't mark the score.
- Pedals, keyboards, swiping and scrolling still turn pages.

A small handle sits at the top edge of the screen. Tap it to bring back the title and **Exit Concert
Mode**; they hide again after a few seconds. The Back button also leaves Concert Mode (it closes the
controls first, if they are showing) before it does anything else. Concert Mode is for this reading
session only: the next time you open a score it is off.

Leaving Concert Mode takes you back to the page you were practising on. Page turns during the
performance are never saved as your place, so practice always resumes where you left it.

To play several scores in a row, make a [concert](concerts.md): **Start concert** opens each piece in
Concert Mode at page one, and turning past the last page opens the next one.

## It remembers your page

Wave Pool remembers the last page you were on and reopens the file there. This works for a PDF on
this device and for one you read from another device (the place is stored on *this* device).

## Read a PDF aloud

Wave Pool can read a PDF to you with the voice on your phone. Nothing is sent anywhere, and it works
offline once the voice is installed.
It's offered for books and for PDFs with no file type set, not for sheet music or programmes
(see [file types](organizing.md#file-types-sheet-music-books-and-programmes)).

1. Turn on AI in **Settings → AI** and set up **Read aloud** there (a one-time voice download).
2. In the reader, open **⋮ → Read aloud**. Reading starts at the page you are on.
3. A bar at the top shows the sentence being read. Use it to **pause and resume**, change the **speed**
   (0.75× to 2×, applied from the next sentence), **skip to the next page**, or **stop**.

Good to know:

- Reading follows its own position, so you can scroll or zoom meanwhile without moving it. It stops when
  you leave the reader or the app goes to the background. **Pause** takes effect at the end of the
  sentence being spoken.
- It reads the PDF's own text, in the order the file stores it. Page numbers and headers or footers that
  repeat on every page are skipped, and words split across lines are joined. Columns, footnotes and
  unusual layouts may be read in an odd order.
- A PDF that is only pictures of pages (a scan) has no text to read, and Wave Pool says so rather than
  guessing; it doesn't try to recognise the pictures.
- Reading the text of a PDF needs **Android 15 or later**. On an older phone the PDF still opens and
  displays as usual, and Read aloud explains that it needs a newer Android.
- It also works on a PDF you are viewing from another device. The text is read from the temporary copy
  the reader already has; nothing more is downloaded.

## Viewing a PDF from another device

Open a PDF on one of [your other devices](devices.md) the same way as a local one. Wave Pool first
brings a **temporary copy** over Wi-Fi (the reader shows a spinner while it arrives), because the
reader needs the whole file on this device.

- The copy lives in the app's temporary storage, **not in your library**. It's deleted when you
  close the reader, and any left over are cleared the next time the app starts.
- Nothing is added to your library by reading. To keep the PDF, tap **Download to this device** in
  the reader's top bar (it reads **Downloaded** once the copy is in your library), or long-press it
  in the list and tap ⬇.

## Play along with a converted score

If you converted the PDF with **Convert to MusicXML**, a play bar under the pages plays the music while a
cursor follows it on the page, and the pages turn as it goes. See
[Play along on the original page](practise-with-a-score.md#play-along-on-the-original-page).

## Open a file in another app

Tapping a file always opens it inside Wave Pool: videos in the player, PDFs in the reader, notes in
the note view, MusicXML in the score viewer and photos (JPEG, PNG, WebP, GIF) in the image viewer, where you
pinch to zoom and double-tap to fit. Wave Pool never sends a file to another app on its own.

To use another app, long-press the file to select it and tap **Open with** (↗) in the selection bar.
Android lists the apps that can open it, and you pick one. This works for any single file on this
device. A file Wave Pool has no viewer for (`.epub`, `.zip`, `.docx`, …) shows *Select it and choose
Open with* when you tap it.

On another device, an *other* file can only be downloaded: tap it and confirm **Download ‹name› to
this device?** (or long-press it and tap ⬇). Then use **Open with** on the downloaded copy.

## If a PDF won't open

- *Can't open this PDF* when adding: the file is damaged or password-protected. Remove the
  password and add it again.
- *Couldn't load this PDF from the other device*: the device went offline or left the network
  mid-copy. Check it's online, then tap **Try again**.
- *Couldn't open this PDF* in the reader: tap **Try again**. If it keeps failing, the file may have
  been moved or deleted (see [Troubleshooting](troubleshooting.md)).
