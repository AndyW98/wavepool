# Troubleshooting & FAQ

## My other device doesn't show up under "Add a device"

Work through these in order:

1. Wave Pool is **open** (on screen) on **both** devices.
2. Both are on the **same Wi-Fi network**: not one on Wi-Fi and one on mobile data, not a guest
   network.
3. On Android 17+, the **local network** permission is allowed on both
   (*Android Settings → Apps → Wave Pool → Permissions*).
4. A **VPN** on either device can hide the local network. Pause it and try again.
5. Some routers block devices from seeing each other ("AP/client isolation", common on guest and
   mesh networks). Check the router's settings.

## A device I added always shows offline (grey)

The same checks as above apply. A device is only online while Wave Pool is open on it. Its
status updates automatically within about 15 seconds of it coming back.

## A video from another device won't play or stops

The other device went offline: it was locked, Wave Pool was closed, or it left the Wi-Fi.
Re-open Wave Pool there and tap **Try again**. For something you'll watch away from home, use
**Download to this device** first.

## A link won't add

Open the failed card to see the reason.

- **A site that used to work fails:** go to **Settings → Link downloader → Update yt-dlp**, then
  tap **Retry** on the video. Sites change often, and yt-dlp updates keep up with them.
- *"Video unavailable"*, *"Private video"*, *"Sign in to confirm…"*: the video isn't publicly
  available, so it can't be downloaded.
- *"No video found at that link"* / *"No downloadable video found on that page"*: neither yt-dlp
  nor a scan of the page found a video. Try **Look more closely** in the add sheet: it also reads pages that
  build their player with scripts.
- *"That page's video is streamed or embedded, and the link downloader couldn't read it"*: the page
  has a video, but yt-dlp couldn't download it. Update yt-dlp and retry.
- *"That link isn't a video"*: the address points to something else, such as an image or a document.
- *"Server responded 403/404"*: the link is private, expired or wrong.

Tap **Retry** after fixing a temporary problem such as a lost connection.

## Downloads sit at "Queued"

- **Queued · waits for Wi-Fi**: *Wi-Fi only* is on (Settings → Downloads) and you're on mobile data.
- Otherwise the simultaneous-downloads limit is reached; they start as others finish. Raise it in
  Settings → Downloads.
- **Paused** items only continue when you tap ▶ on the Downloads screen.

## A subscription isn't adding new videos

Open **Downloads**: the subscription shows when it was last checked and the error, if any. Tap ↻ to
check now. If the error mentions the site, **Update yt-dlp** (Settings → Link downloader). Checks run
every few hours and only add videos published after you subscribed (unless you chose to add
existing ones).

## No subtitles

Turn on **Download subtitles** (Settings → Downloads) *before* adding the video; it only applies to
videos added from sites that offer captions in your language or English. Re-add a video to get its
subtitles.

## Background sharing stops after a while

Some phones stop background work aggressively. In **Settings → Your devices**, tap **Battery
optimisation settings…** and set Wave Pool to *Unrestricted* / *Not optimised*. The notification
must stay visible; dismissing the app from recents doesn't stop it, **Stop sharing** does.

## I can't open the app (app lock)

Unlock with your device's screen lock (PIN, pattern or password) if your fingerprint or face isn't
recognised. That always works, because app lock uses Android's own lock.

## The preview takes a long time the first time

On first launch Wave Pool unpacks the link downloader (Python and yt-dlp) in the background.
Previews are quicker afterwards. Big playlists also take longer to list.

## A linked video ("Keep files where they are") stopped playing

The original file was moved, renamed or deleted, or its storage (for example an SD card) was
removed. Delete the entry and add the file again.

## Where are my videos stored? Are they backed up?

See [Settings → Library storage](settings.md). They're stored only on the device, with no cloud
backup, and **uninstalling the app deletes them**. To keep something, copy it elsewhere first,
or add it with *Keep files where they are* so it stays in your own folders.

## Does watching another device's video use storage on mine?

No. It streams. Only **Download to this device** stores a copy. A PDF from another device is
copied to temporary storage while you read it and removed when you close the reader; it never
enters your library.

## Where do I see what's downloading?

The **Downloads** screen: the ⬇ button in the rail or top bar. See [Downloads](downloads.md).

## Can I use it away from home?

Your own library: yes. Other devices: only when you're on the same network as them.
