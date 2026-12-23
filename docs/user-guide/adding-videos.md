# Adding files

Wave Pool keeps **files**, and four kinds are treated differently:

| Kind | Examples | In the library |
|---|---|---|
| **Videos** | `.mp4`, `.mkv`, `.webm`, `.mov`, … | Thumbnail, duration and size. Plays in Wave Pool's [player](watching.md). |
| **PDFs** | books, manuals, papers | First page as the thumbnail, the page count and size. Reads in Wave Pool's [PDF reader](reading-pdfs.md). |
| **Notes** | Markdown files (`.md`, `.markdown`) | An **MD** badge and the size. Opens rendered in Wave Pool's [notes viewer](notes.md), where you can edit it into new versions. |
| **Other files** | anything else (pictures, `.epub`, `.zip`, `.docx`, …) | A badge with the extension and the size; pictures also get a thumbnail and open in Wave Pool. Select another file and tap **Open with** to use another app. |

You can add them all the same ways: by link, by picking files, from watched folders (videos and
PDFs only) or from another device. Wave Pool tells the kind from the file's type, then its name.

Tap **Add files** while *This device* is selected. One sheet covers both ways of adding.

!!! tip "Fastest way: Share"
    In YouTube, your browser or any app, tap **Share → Add to Wave Pool**. Wave Pool opens with the
    link already pasted and the preview loading.

!!! tip "Receive files from other apps"
    Files can come in from other apps as well. Share a PDF, a recording, an image or a note
    from Files, your mail app, a chat or another app and choose **Add to Wave Pool**, or open a PDF
    and choose **Wave Pool**. See [Receiving files from other apps](#receiving-files-from-other-apps).

At the top, **Folder** chooses where the new files go. It defaults to the folder you're
currently viewing, or *Unsorted*.

## Receiving files from other apps

Other apps can hand files to Wave Pool:

- **Share → Add to Wave Pool** for one or several files: PDFs, recordings and other
  audio, videos, images and Markdown notes. Links still work as before (the link is pasted and previewed).
- **Open with → Wave Pool** for a PDF in a file manager, mail app or chat.

Wave Pool **adds a copy** to *This device* (Unsorted) and shows **Adding 2 files…** while it does. The other app
only lets Wave Pool read the file for a short time, so it can't be linked in place. A PDF then asks what type
of file it is (book or other), like a PDF you pick yourself. Wave Pool never opens a
shared file in another app on its own, and it skips files that are already in your library.

## From a link

Wave Pool reads links the way [MeTube](https://github.com/alexta69/metube) does, using
[yt-dlp](https://github.com/yt-dlp/yt-dlp), so it works with YouTube, Vimeo and
[most video sites](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md), plus direct
links to files. On other pages, it looks for the videos and images the page itself contains.

1. Paste the address into **Link**, or tap the clipboard icon to paste what you've copied.
2. After a moment, a **preview** appears: thumbnail, title, channel/uploader, length and site.
3. Pick a **quality** if offered (**Best**, or a cap such as 1080p or 720p). Only sizes the video
   actually has are shown. Lower quality means smaller files. The pre-selected one is your
   **Default quality** from Settings → Downloads.
4. Tap **Add video** (or the keyboard's done key).

The video appears in the grid immediately with a progress bar. It's downloaded into the library
with the site's title and thumbnail.

**Playlists and channels.** If the link is a playlist, the preview says **Playlist · N videos**
with the first few titles. **Add N videos** adds each one as a separate item, all at the quality
you chose, into the selected folder. Or switch on **Keep checking for new videos** to
[subscribe](downloads.md#subscriptions-new-uploads-automatically).

**Already have it?** The preview warns *Already in your library: "…"* (it recognises the same video
even from a different link, e.g. `youtu.be/…` vs `youtube.com/watch?v=…`) and the button becomes
**Add again**. For playlists, videos you already have are skipped. Picked files with the same name
and size as a video in your library are skipped too.

### Videos and images from any page

![Choosing videos and images found on a page](../assets/screens/phone-add-from-page.png){ .screen }

When yt-dlp doesn't know a site, Wave Pool reads the page and lists the **videos** and **images** on it. Tap items to
choose them, or use **Choose all** and **Choose none**, then tap **Add**. Videos start chosen; images start chosen only
when the page has no video. Items you already have are marked and left out. A page with one video and no images shows a
normal preview labelled **Found on page**.

- Images are saved at the largest size the page offers. Icons and tracking pixels are left out, and at most 200 are
  listed. They get a thumbnail in the library and open in Wave Pool's image viewer.
- Streamed videos are downloaded piece by piece and saved as a single MP4.
- **Look more closely** also loads the page and runs its scripts, out of sight, to find videos and images that only
  appear then. It takes up to half a minute. Wave Pool does this by itself when it finds nothing. The page is loaded
  without your sign-ins, and nothing from it is kept except what you add.

**If the preview says it couldn't read the link,** you can still tap **Add link**, and the card
shows the reason if that fails too.

| Works | Doesn't work |
|---|---|
| Video pages on sites yt-dlp supports, including playlists | Videos behind DRM (most paid streaming services) |
| Direct links to files: videos (`.mp4`, `.webm`, `.mkv`, `.mov`, …), PDFs and other files | Private videos or ones that need you to be signed in |
| Other pages that contain videos or images, including ones built by scripts | Pages that block automated visits |

!!! tip "When a site stops working"
    Video sites change often, which breaks downloaders until they're updated. yt-dlp updates
    itself once a day on Wi-Fi, and when a link fails in a way an update may fix; to update now, go to **Settings → Downloads → Link downloader → Update yt-dlp**,
    then retry the failed video.

!!! note
    Only download videos you have the right to keep. Some sites' terms don't allow downloading.

## From files on the device

1. Choose whether to turn on **Keep files where they are**:
    - **Off (default): copy.** The video is copied into Wave Pool's library. The original stays
      untouched, and you can delete it later if you like.
    - **On: link.** Nothing is copied. Wave Pool indexes the file where it is and plays it from
      there. This saves space, but if you move or delete the original, the video stops playing.
2. Tap **Choose files** and pick one or more files in the system file picker. Videos, PDFs and
   any other file type can be added. A PDF gets its first page as the thumbnail and shows its
   page count; a PDF that can't be opened (damaged or password-protected) fails with
   *Can't open this PDF*.

## While a file is being added

- The card shows **Adding… 42%** with a progress bar (a spinner when the size isn't known yet),
  then **Reading metadata…** while the duration and thumbnail are read.
- It continues in the background with a notification, even if you leave the app.
- When it's done, the card shows the thumbnail and the duration (video), page count (PDF) or
  size.
- Everything in progress is also on the [Downloads](downloads.md) screen, where you can pause,
  resume, retry or cancel. With **Wi-Fi only** on, link downloads wait for Wi-Fi.

## If adding fails

The card turns red with **Couldn't add · tap for details**. Tap it to see the reason, then
**Retry**. Partial downloads are cleaned up automatically. A PDF that can't be read (damaged or
password-protected) fails with *Can't open this PDF*. Delete the card if you don't want it.
