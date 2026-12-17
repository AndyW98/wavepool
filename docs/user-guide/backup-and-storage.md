# Backup & storage

## Why back up

Files (videos, PDFs and others) copied or downloaded into Wave Pool live in the app's own storage, which **Android deletes
when the app is uninstalled**. A backup lets you move to a new phone or reinstall without losing
your library.

## Back up

**Settings → Backup → Back up now**:

1. Choose whether to **Include files** (the size is shown). Without them, the backup is
   small: folders, titles, links, tags, favourites, watch progress and last-read pages, subscriptions and your device list. Files that came from a link can then be downloaded again on restore.
2. **Choose where to save**: the system file picker opens with the name
   `wave-pool-backup-<date>.zip`. Save it anywhere you can pick: an SD card, a USB drive, or a
   folder your cloud app syncs. The backup is **one `.zip` file**, so it is easy to copy, move or share.

Inside the zip:

```
wave-pool-backup-2026-11-28.zip
  stillwater-backup.json          everything except the files (compressed)
  videos/Trips/Beach day.mp4      (if included) readable names, by folder
  files/Trips/Bach prelude.pdf    PDFs and other files go under files/
  videos/Unsorted/…
```

Videos and PDFs are stored as they are (they are already compressed), so the zip is about as
big as the files. It is written straight to the place you picked, with no temporary copy, so a
large library doesn't need spare space on the phone. If a backup is stopped or fails, the
unfinished file is deleted.

Progress shows in Settings and in a notification. The last backup's date and file name are shown there.

## Restore

**Settings → Backup → Restore…**, then pick a backup `.zip`. Older backups
were folders: choose **Old backup folder** and pick the backup folder to restore those. Before anything
happens you see what will be done:

- **copied from the backup**: files that are in the backup;
- **downloaded again from their links**: no file in the backup, but it came from a link
  (switch **Re-download videos without a file** off to skip these);
- **linked files reconnected**: files you'd kept in place, if the file is still readable;
- **skipped**, with the reason: already in your library, downloaded from another device
  (download it again from there), or no file and no link.

Restored files keep their titles, dates, folders, tags, favourites and watch progress, and appear in
**Downloads** while they're copied back in. Nothing already in your library is replaced, so
restoring twice is harmless.

When you restore from a zip, each file is unpacked into temporary app storage just before it is
copied into your library, and that space is freed the next time you restore. Downloaded AI models
are never part of a backup.

## Storage

**Settings → Library & playback → Library storage → Manage storage** shows:

- how much the library uses, next to other apps and free space on the device;
- usage **by folder** and the **biggest files** (with 🗑 to delete);
- **Clean up**: **Delete watched videos** (copied/downloaded ones you've finished; linked files are
  never touched) and **Clear failed downloads**.
- the **Trash** (below).

### Trash

When the assistant deletes a file from your library, the file goes to the **Trash** instead. A file
in the Trash is hidden from your library, search, folder and tag counts, and your other devices, but
nothing about it is lost: its tags, folder, versions and data stay as they were. In **Manage
storage → Trash**:

- **Restore** (↺) puts the file back where it was (in **Unsorted** if you deleted its folder meanwhile).
  A download that was still running comes back paused in **Downloads**.
- **Delete for good** (🗑) removes one file; **Empty** removes everything in the Trash. Both ask first
  and can't be undone.

Files are deleted for good on their own after 30 days in the Trash. Files you delete yourself are
deleted straight away, as before. The Trash isn't included in backups.
