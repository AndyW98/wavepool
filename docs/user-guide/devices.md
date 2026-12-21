# Your other devices

Every install of Wave Pool shares its own library with your other installs on the same Wi-Fi.
Their libraries appear in the source rail. Their videos **stream** to the device you're holding, and their PDFs open from a temporary copy.

## What you need

- Wave Pool installed on each device.
- All devices on the **same Wi-Fi network**. Guest networks and some mesh or "AP isolation"
  settings stop devices from seeing each other.
- Wave Pool **open** on the device you want to stream from, **or** *Keep sharing in the
  background* turned on there (see below).
- On Android 17+, the **local network** permission allowed on each device.

## Add a device (once)

1. Open Wave Pool on both devices.
2. On the device you're holding, open **Settings** (the gear at the foot of the sidebar's rail; on a phone open the drawer first).
3. Under **Add a device**, wait for the other device to appear. It's listed by its **device
   name**, the name set in Android under *Settings → About phone → Device name*.
4. Tap **Add**.

![Settings](../assets/screens/tablet-settings-devices.png){ .screen }

The device moves to **Your devices** and appears in the rail. From then on it connects
automatically whenever both are on the network; there's nothing to pair again. Do the same on
the other device if you also want to browse in the other direction.

!!! info "Only devices you've added"
    Wave Pool only looks for devices that are on your list. Other devices on the network are
    shown only while the **Add a device** section is open, and never appear as sources.

## Browse and stream

Tap the device in the rail. Its folders and files appear, marked **read-only**. Open a video and it plays straight away, streamed over Wi-Fi. **Nothing is added to your library just by browsing or watching.**

- **Videos** stream.
- **PDFs** open in the [reader](reading-pdfs.md#viewing-a-pdf-from-another-device) from a temporary copy that's deleted when you close it.
- **Notes** open in the [notes viewer](notes.md#notes-on-another-device), read into memory and never stored here. You can read any of their versions but not edit them.
- **Other files** can't be opened from there. Tapping one asks **Download ‹name› to this device?**; once it's downloaded, select the copy and tap **Open with**. If you already have it, you'll see *Already on this device*.

The dot next to a device in the rail and in Settings shows its status:

- **Green, "Online · streams on demand"**: reachable; you can browse and play.
- **Grey, "Not on the network right now"**: Wave Pool isn't open there, it's on another network,
  or it's off. Its library is hidden until it comes back, which happens automatically.

## Search all your devices

While searching, tap **All devices** to see matches from this device and every online device,
each under its own name. Tap a result to play it (from another device it streams).

## Keep a copy: Download to this device

On another device's video, tap **Download to this device** under the player. In the PDF reader,
tap **Download to this device** in the top bar; for an other file, tap it and confirm. It downloads
into your own library (in *Unsorted*) with its progress shown, then the video's button reads
**On this device** and the reader's reads **Downloaded**.
The copy belongs to this device: it's playable offline and can be moved, renamed or deleted like
any of your files. Its info card says **Downloaded from <device>**.

Downloads only happen when you ask: one file at a time as above, or any files by long-pressing to
select them and tapping ⬇ in the selection bar. Already-downloaded files are skipped. Your place in
a video, its *watched* mark and its subtitles carry over.

## Keep sharing in the background

Normally a device shares its library only while Wave Pool is open on it. To keep, say, an old
tablet available as a library, turn on **Settings → Your devices → Keep sharing in the
background** on *that* device:

- a **"Sharing your library"** notification shows while it's on, with **Stop sharing**;
- Wi-Fi and the processor are kept awake so other devices can stream with the screen off, which
  uses more battery. It's best on a device that stays plugged in;
- if sharing stops after a while, use **Battery optimisation settings…** there and set Wave Pool
  to *Unrestricted* / *Not optimised*.

## Remove a device

In **Settings → Your devices**, tap **⊖** next to it and confirm. It disappears from the rail and
its cached file list is forgotten. Files you downloaded from it stay on this device.

## Privacy on your network

Sharing has no password; it relies on your home network being private. While Wave Pool is
sharing (app open, or background sharing on), any device on the same network that finds it can list
and read its files. Don't share on public or shared Wi-Fi. Closing the app stops sharing unless
background sharing is on.
