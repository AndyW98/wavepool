# Architecture

One Android app module, `:app`, written in Kotlin with Jetpack Compose. Dependencies are wired by
hand in `AppContainer` (one instance per process, owned by `StillwaterApp`).

```
app.stillwater
├── core/model        Origin (REMOTE_LINK | LOCAL_FILE), FileKind (VIDEO | PDF | MARKDOWN | OTHER), StorageMode, Provenance (LOCAL | PEER), MediaLocation
├── ingest            the ingestion pipeline (shared by link paste and file pick)
├── extract           LinkExtractor port + yt-dlp implementation, JSON parsing, quality
├── storage           LibraryStorage: on-disk layout under the library root
├── data/db           Room entities/DAOs (schema v9)
├── playback          resume positions (PlaybackStore, ResumePolicy), player prefs
├── downloads         download prefs and the DownloadGate concurrency limit
├── subscriptions     playlist/channel subscriptions + periodic worker
├── watch             watched device folders + periodic worker
├── backup            manifest, exporter, restore planner/restorer, BackupWorker
├── lock              app lock policy and biometric prompt
├── data/local        LocalLibrary facade, RoomIngestIndex, IngestWorker (WorkManager)
├── source            LibrarySource seam: LocalLibrarySource, RemotePeerSource, SourceRegistry
├── peer              protocol, LAN server, NSD discovery, PeerManager, PeerNetworking
├── ai/models         on-device model manager: use cases, registry, store, set-up worker, job rules
├── ai/optimize       the optimizer: comfort limits, run, switch-over and undo, worker
├── ai/speech         speech in the chat, Whisper transcription and Kokoro read aloud
├── isolation         "Isolate a part": stem engine, checkpoint converter, worker
└── ui                Compose: theme, adaptive shell, grid, add sheet, player, PDF reader, settings
```

## The `LibrarySource` seam

Everything the UI shows comes from a `LibrarySource`: folders, a filtered/searchable list of
`FileCard`s (any kind), details, and `open(id)`, which returns an `OpenTarget`. Two
implementations exist:

| Source | Provenance | Writable | Playback URI |
|---|---|---|---|
| `LocalLibrarySource` | `LOCAL` | yes | `file://…` (managed) or `content://…` (linked) |
| `RemotePeerSource` | `PEER` | no | `http://<peer>/api/v1/files/<id>/stream` (video, PDF copy, download) |

### Opening a file: `OpenTarget`

`AppViewModel.openFile` routes by the card's kind, and `LibrarySource.open` answers with what to do:

| Kind | `OpenTarget` | Where it goes |
|---|---|---|
| `VIDEO` | `Video` (URI, MIME type, subtitles) | `PlayerScreen` (ExoPlayer); peers stream |
| `PDF` | `Pdf` (URI, last page, `isRemote`) | `PdfReaderScreen` |
| `OTHER`, this device | `External` (URI, MIME type) | `ACTION_VIEW` intent from `MainActivity` ("Open with…") |
| `OTHER`, a peer's | `DownloadOnly` | Nothing opens; tapping says to download it first (multi-select ⬇) |

An item that isn't `READY` yet (or failed) is not opened; a message says so instead.

`PdfReaderViewModel` owns the `PdfRenderer` document (through the `PdfPages` port, with a
`PageCache` of bitmaps) so rotation keeps the position. For a peer's PDF, `PeerViewCache` first
streams `/api/v1/files/{id}/stream` into `cacheDir/peer-view/`, because `PdfRenderer` needs a
seekable file. The copy is deleted when the reader closes and any leftovers when the app starts;
it never enters the library (locked decision 2). The last page is stored in `pdf_details` for
local files and under `peer/<installId>/<id>` in `playback_state` for a peer's.

Reader layouts (#31): `PageSequencer` is the pure turn logic for `ReadingMode` SCROLL / HALF_PAGE / TWO_UP
(a step per turn; half-page steps alternate "replace the top half" and "replace the bottom half", two-up steps
are page pairs). `PagedPages` lays the same `Page` composables out per step: a half is a crop (`layout`
modifier) of the full page, so the ink canvas keeps full-page coordinates and strokes map as in the scrolling
layout; `FitLayout` scales the layer down to fit the screen. Turns come from `pageTurnKeys(swapped, onTurn)`
(the pedal path, shared with scrolling) and taps. The chosen mode (global) and each document's `HalfDividers`
(per page, `ReaderLayoutPrefs`, SharedPreferences `reader_layout`) are device preferences, not database
state. Two-up only applies when the screen is wider than tall (`effectiveMode`).

The PDF reader opens a fresh document and bitmap cache when the same PDF is reopened (Stillwater #89).
An in-progress render finishes before its document closes. A page's display lease keeps its
bitmap alive through disposal, and the next visit uses its own cache. **Retry page** repeats a
failed page render at the same reading position.

Read aloud for PDFs (#66): `PdfDoc.pageText(index)` returns the embedded text layer (no OCR) through
`PdfRenderer.Page.getTextContents()`, Android 15 / API 35+ only (null below that, "" for a scan).
`PdfSpeechText` tidies it (hyphens, whitespace, page numbers, repeated headers), and `PdfReadAloud`
reads it sentence by sentence on one voice engine (`OnDeviceReadAloud.withSpeaker`), with pause, speed and
next-page; its position is independent of scrolling. `pdfReadAloudOffered` is the single gate for the menu item.

`SourceRegistry` holds "This device" plus one source per allowlisted peer; that list is the
rail. A future server source would be a third implementation with its own `SourceId` and
`Provenance` values and its own catalog table, following the same streaming-by-default rule.

## Ingestion: one pipeline

```text
Paste link ─┐
            ├─▶ IngestRequest ─▶ IngestNormalizer ─▶ IngestSpec
Pick files ─┘                                          │
                                       submit(): PENDING row (grid)
                                                       │
                                       IngestWorker ─▶ process()
                                                       │
                     REMOTE_LINK ─▶ HttpLinkAcquirer ──┤
                     LOCAL_FILE  ─▶ ContentUriAcquirer ┤
                                                       ▼
                              FileKinds.detect ─▶ kind
                                                       │
                     VIDEO ─▶ VideoProber ─────────────┤
                     PDF   ─▶ PdfProber (PdfPages) ────┤
                     OTHER ─▶ OtherProber ─────────────┤
                                                       ▼
                                                READY / FAILED
```

- `submit()` validates the request and writes a `PENDING` row straight away, so the grid shows it.
- `IngestWorker` (WorkManager, `dataSync` foreground) calls `process()`: acquire bytes, decide the
  file's kind (`FileKinds.detect`: a MIME type naming a video or PDF wins, else the stored file's
  extension, so `application/x-matroska` + `.mkv` is a video), run that
  kind's `FileProber`, then mark the row `READY` with its kind and details row (`video_details` or
  `pdf_details`). On failure it marks it `FAILED` and deletes partial files.
    - `VideoProber`: duration, dimensions and one thumbnail frame. Best-effort: a video it can't
      parse is still `READY`.
    - `PdfProber`: page count and page 1 as the thumbnail (640 px long edge, on white), through the
      `PdfPages` port (`AndroidPdfPages` wraps `PdfRenderer`). A PDF it can't open throws
      `UnreadableFileException`, so the item ends `FAILED` with *Can't open this PDF*.
    - `OtherProber`: a picture gets a small upright copy as its thumbnail; any other file, nothing beyond the size
      and MIME type the acquirer found. `TextProber` does the same for Markdown, without a thumbnail.
- **The only branches are which `MediaAcquirer` runs (by origin) and which `FileProber` runs (by
  kind).** Downstream code doesn't know whether a file came from a link or a file pick.
- Watched folders only pick up videos and PDFs. A folder watched before PDFs were supported gets a
  one-time PDF baseline on its first scan (`PdfBaselines`, a prefs flag per folder): unless it was
  added with "add what's already there" (inferred: every file seen then is in the library), the PDFs
  already present are marked seen without being added. Folders added now set the flag at creation.
- For links, `SmartLinkAcquirer` routes as follows:
    - Direct file URLs of any type (anything that isn't an HTML page, e.g. a video or a PDF) and
      peer downloads (checked with HEAD, or a 1-byte ranged GET) go to `HttpLinkAcquirer`.
    - HLS/DASH manifests (`.m3u8`, `.mpd`, `audio/mpegurl`…) are never direct files.
    - Everything else goes to the `LinkExtractor` at the quality stored on the row. That is
      `PageScanningExtractor` around yt-dlp (see below).
    - If that reports *Unsupported URL*, `HttpLinkAcquirer` downloads the page's first direct file.
    - A site thumbnail fetched by the acquirer takes precedence over the grabbed frame.
- Downloading a peer's video is a `Link` request with an explicit title and a stable
  `stillwater-peer://<installId>/<videoId>` provenance URL.
  That provenance tells the acquirer to expect a video (`PeerProvenance.expectedKind`), so a
  peer that reports a generic type still yields a probed `.mp4`. The peer server sends `video/*`
  for a generic type too.

## Link extraction (yt-dlp)

- `YtDlpLinkExtractor` wraps [youtubedl-android](https://github.com/JunkFood02/youtubedl-android),
  which bundles CPython, yt-dlp, QuickJS and ffmpeg as native libraries.
- `inspect()` runs `--dump-single-json --flat-playlist`, parsed by `YtDlpJson` into
  `LinkInfo.Single` or `LinkInfo.Playlist`. That's the preview in the add sheet.
- `download()` runs:

  ```
  -f <Quality.formatSelector()> -S ext:mp4:m4a --merge-output-format mp4 --no-playlist
  -o <tmp>/<videoId>.%(ext)s --print after_move:filepath
  ```

  Cancelling the coroutine kills the process.
- Playlists are expanded in `AppViewModel.addPlaylist`, one `IngestRequest.Link` per entry.
- The runtime is unpacked once, in the background at app start (`warmUp`). `warmUp` then updates
  yt-dlp (`updateYoutubeDL(STABLE)`) when `YtDlpUpdatePolicy` says a day has passed, unless the
  network is metered. **Update yt-dlp** in Settings does the same on demand.

### Scanning pages yt-dlp doesn't know

`PageScanningExtractor` (the app's `LinkExtractor`) asks yt-dlp first. When yt-dlp finds nothing,
it fetches the page and `LinkResolver` lists what it holds (`HtmlTags` reads the tags in one pass, because pages are
untrusted and can be large or broken):

| Kind | Where it's found | Downloaded by |
|---|---|---|
| Direct files | `og:video`, `twitter:player:stream`, `<video>`, `<source type="video/…">`, JSON-LD `contentUrl`, lazy attributes, links to video files, `.mp4`/`.webm`/… URLs and paths in the page source (JSON-escaped too) | `HttpLinkAcquirer` |
| Streams | `<source>` with an HLS/DASH type, `.m3u8`/`.mpd` URLs | yt-dlp (segments merged by ffmpeg) |
| Embeds | `<iframe src/data-src>`, `<embed>`, `<object>`, JSON-LD `embedUrl`, minus ads, analytics and social widgets. A frame that isn't a known player is looked into, one level deep | yt-dlp |
| Images | `<img>`, `<picture>`, lazy attributes, links to image files, `og:image`, JSON-LD; the largest version of each, at most 200. Icons, SVG and tracking pixels are skipped | `HttpLinkAcquirer` |

- `inspect`: one video and no images becomes `LinkInfo.Single` with site `Page`, or yt-dlp's own description of
  a lone stream or embed. Anything else becomes `LinkInfo.Playlist(foundOnPage = true)`, which
  the add sheet shows as a pick list (`FoundOnPage.kt`; no subscribing). `Entry.suggested` says what starts chosen:
  videos, or images when there is no video. When yt-dlp recognised the site and gave a reason ("private video"),
  images alone don't hide it. A subscription check ignores a scanned page, so it never adds one by itself.
- `lookCloser` (**Look more closely**, and by itself when nothing was found) merges yt-dlp, the plain page and the page
  after its scripts ran. `WebViewPageLoader` loads that in a WebView that is never shown, with a profile of its own that
  is deleted afterwards: no sign-ins, files, permissions, downloads, dialogs or sound, and about 25 seconds at most. It
  notes the videos and streams the page and its frames ask for, scrolls for lazy images, and returns the elements.
  Without multi-profile support the step is skipped. Downloads never use it.
- `WebRequests` sends pages and files the phone's browser User-Agent, and `Referer` as a browser would (nothing from
  https to http, only the site's address to another site). The page an item was picked from is kept in the row's
  `pageUrl`, so a resumed download sends it too; yt-dlp gets it through `--add-headers`.
- When yt-dlp fails the way an outdated copy does (`YtDlpUpdatePolicy.mayHelp`), it is updated and the read is tried once
  more: at most hourly, and not on metered networks.
- `download` of a page yt-dlp rejects retries its first stream or embed through yt-dlp.
- Because of the native payload, the app builds one APK per ABI (`splits.abi`) with
  `jniLibs.useLegacyPackaging = true`. The library executes those binaries from the extracted
  native library directory.

## Storage and the index

The Room database is the source of truth; files follow it.

```
<root>/library/unsorted/<videoId>.<ext>     <root>/thumbnails/<videoId>.jpg
<root>/library/f<folderId>/<videoId>.<ext>  <root>/tmp/<videoId>.part
```

- `<root>` is `Context.getExternalFilesDir(null)`, app-specific storage that needs no permission.
- Paths are stored relative to `<root>`, so a user-chosen root (SAF) could be added later without
  rewriting rows.
- Folder directories are keyed by id, so renaming a folder never touches files.
- `LibraryStorage.resolve` refuses paths that escape the root.

**Tables**

| Table | Holds |
|---|---|
| `folders` | This device's folders. |
| `local_files` | This device's library (provenance `LOCAL`), one row per file with its `kind`, including downloads from peers. Also `favorite`, `downloadQuality`, `pageUrl` (canonical URL for duplicate detection), and `role` (`ContentRole`: book, other; null = unclassified, which keeps every feature; #65). `trashedAt` (#18, schema 21): when the file was moved to the Trash, null otherwise; see **Trash** below. |
| `video_details`, `pdf_details` | Per-kind details of a local file, keyed by `fileId` (cascade on delete): duration and dimensions for videos, page count and last page for PDFs. |
| `tags`, `file_tags` | Tags and their files (cascade on delete). Local only. |
| `playback_state` | Resume position / watched per key `local/<id>` or `peer/<installId>/<id>`. Kept apart from catalogs so peer refreshes don't wipe it. |
| `peers` | The allowlist: install id, last-seen device name. |
| `remote_files`, `remote_video_details`, `remote_pdf_details`, `remote_folders` | Per-peer cached catalogs (provenance `PEER`), details keyed by `(peerId, remoteId)`. Every query is scoped to one peer. |
| `subscriptions`, `subscription_seen` | Followed playlists/channels and entries already added. |
| `watched_folders`, `watched_folder_seen` | Watched device folders and files already added. |

Local and remote rows live in different tables and are never combined into one list. Schema
changes use Room auto-migrations, except 8 → 9 (`MIGRATION_8_9`, hand-written because it moves
columns into the details tables) and 27 → 28 (`migration27To28`, binds chats without a sandbox to Default, #136);
`StillwaterDatabase.migrations()` lists the hand-written ones. Schemas are exported to `app/schemas/` and checked by
`MigrationTest`. 17 → 18 (`RemoveConcerts` spec) drops the old Stillwater `concerts` and `concert_pieces`
tables (#4) and turns the removed `CONCERT_PROGRAM` content type into `OTHER`. 18 → 19 (`RemoveMusicLabels` spec)
drops the `music_labels` and `file_music_labels` tables (#7) and turns the removed `SHEET_MUSIC` content type into
`OTHER`. The 15 → 16 migration that created those tables no longer seeds starter genres.

**Trash** (#18, 20 → 21 adds `local_files.trashedAt`). A soft delete: `LocalLibrary.moveToTrash` sets
`trashedAt` (and pauses an unfinished download, cancelling its work), `restoreFromTrash` clears it,
`deleteFromTrash`/`emptyTrash` run the normal `deleteVideo`, and `purgeTrash` (at start-up, in
`StillwaterApp.startBackgroundWork`) deletes rows trashed more than `LocalLibrary.TRASH_DAYS` (30) days ago.
A trashed row keeps its bytes, details, tags, links and versions. Every browsing query filters
`trashedAt IS NULL`: the list, favourites and tag lists, folder/total/unsorted and tag counts, `allReady`
(the LAN snapshot), the download queue, failed/unfinished, recordings of a file, and the interactive
duplicate checks (`findByUrl`, `findByTitleAndSize`, `copyOf`). `LocalLibrary.get` and `video` return null for a
trashed row, so the player, readers, the LAN server's `openFile`, thumbnails and versions, and the assistant's
tools treat it as gone; `trash()`/`trashed(id)` read it. `matchingUrls`/`matchingInputs` (subscriptions and
watched folders) still count trashed rows, so a trashed file isn't added again automatically. Backups skip
trashed rows. Storage counts a trashed file's bytes until it's deleted for good. Only the assistant's
`trash_library_file` moves files to the Trash; the owner's own deletes are still immediate. The Trash UI is a
section of `StorageScreen`.

## Peers

```text
 Device A (viewer)                                Device B (owner)
       │                                  LibraryServer on an ephemeral port
       │ ◀──── mDNS _wavepool._tcp, TXT id=<installId> ───────│
       │ id on the allowlist? otherwise ignore                 │
       │ ── GET /api/v1/info ──────────────────────────────▶   │  health check (id must match)
       │ ── GET /api/v1/library ───────────────────────────▶   │  cached in remote_files
       │ ── GET /api/v1/videos/{id}/stream  Range: bytes=… ─▶  │   (PDFs and downloads: /files/{id}/stream)
       │ ◀──────────────────────────── 206 Partial Content ─── │
```

- **`NsdPeerDiscovery`** advertises this install and browses for others, resolving one at a time.
  Devices not on the allowlist are dropped unless Settings' *Add a device* screen is open.
- **`PeerManager`** joins the allowlist, discovery results and a 15-second `/info` health check
  into `PeerState`s, and publishes one source per allowlisted peer to the registry.
- **`LibraryServer`** (Ktor CIO) serves **only this device's own ready files** (all kinds under
  `/api/v1/files/…`, videos also under `/api/v1/videos/…`), read-only, with single-range support. It never relays other peers' content.
- **`PeerNetworking`** starts and stops the server and discovery with the app's foreground
  lifecycle (`ProcessLifecycleOwner`).
- **`RemotePeerSource`** refreshes a peer's catalog every 30 s, but only while some screen
  observes it and the peer is online.

## Queue, downloads and background work

| Job | Runs | Notes |
|---|---|---|
| `IngestWorker` (one per item) | On demand | Passes through `DownloadGate` (simultaneous limit). Link downloads require a network (unmetered with *Wi-Fi only*); local copies don't. `PAUSED` items are skipped; pausing keeps partial data. |
| `SubscriptionWorker` | Every 6 h | `SubscriptionManager.checkAll()` queues unseen entries. |
| `WatchFolderWorker` | Every 6 h (+ app start) | `WatchFolders.scanAll()` queues unseen files (link or copy). |
| `BackupWorker` | On demand | Export to a SAF `.zip` / plan+restore from a `.zip` or an old folder; foreground with progress; deletes a partial zip on failure or cancel. |
| `SharingService` | Opt-in | Foreground `specialUse` service; keeps `PeerNetworking` running after the app leaves the foreground, with Wi-Fi + partial wake locks. |

## Backup format

`stillwater-backup.json` (`BackupManifest`, `format = 1`; unknown fields ignored, newer formats
rejected) (the manifest is the same whatever the container) plus optional `videos/<Folder>/<Title>.<ext>` and `files/<Folder>/<Title>.<ext>` copies. Every item,
videos included, is one entry in the manifest's `files` list; a `videos` list from an earlier
backup is still read on restore. `RestorePlanner` decides, per file, copy
from backup / re-download from link / relink a still-readable reference / skip (with reason). Entries whose id isn't `[A-Za-z0-9_-]{1,128}` (`SafeIds`) are skipped, and `LibraryStorage` refuses such ids in any path it builds.

Container: `BackupTarget` has three implementations. `ZipBackupTarget` writes the default
single `.zip` (the manifest and layers DEFLATED, media STORED with a CRC first pass; streamed to the SAF
document, no temp copy; written last so a zip with a manifest is complete). `ZipBackupSource` reads one
(through `/proc/self/fd` for seekable providers, a cache copy otherwise), rejects archives with `..`,
absolute or backslash entry names (`BackupPaths`), and stages a media entry in
`noBackupFilesDir/backup-restore/` only when the restorer asks for its URI; `LibraryStorage` deletes
each staged file once it's ingested, and a restore purges leftovers older than a week. `FileBackupTarget` /
`DocumentTreeTarget` read the old folder layout (restore only from the UI). `filesDir/models/` is never
exported because the exporter walks database rows, not directories.
Restored items go through the normal pipeline with their **original ids** (`RestoreInfo`), so
playback state, tags and favourites re-attach. Older manifests' `musicLabels` and `musicLinks` are ignored
(the manifest is read with `ignoreUnknownKeys`), and a removed content type (`SHEET_MUSIC`, `CONCERT_PROGRAM`)
restores as `OTHER`, as the migrations do (`restoredRole`).

## AI assistant

`ai/` contains the optional assistant. `AppContainer` wires its settings, client, Room DAO,
key store, provider and action registry. The master switch defaults to off. `AiClient` gates
model requests and cancels active jobs when the switch turns off or the owner deletes AI data.

`AiProvider` exposes model listing and streaming chat. `OpenAiCompatibleProvider` implements
Chat Completions with OkHttp, SSE and kotlinx.serialization. `AiKeyStore` wraps an AEAD keyset
with the Android Keystore master key and binds each encrypted API key to its connection ID.
Connections hold ciphertext. The provider decrypts the key in memory when building a request.

`ai/connect` makes cloud connections one-click (#69). `CloudProvider` holds each provider's
OpenAI-compatible base URL, key page, plain-language steps and a model preference applied to the
provider's live model list. No model ids are stored, so new releases are picked up and retired ones
are never requested. `forKey` recognises a pasted key by its documented prefix. `OpenRouterSignIn`
runs OpenRouter's OAuth PKCE flow. OpenRouter accepts `https` or `localhost` callbacks, so a
Ktor listener binds `127.0.0.1` on a random port. The listener owns its coroutine scope so startup
can return while CIO accepts the callback. The attempt stops the listener after a valid callback,
cancellation, or a five-minute wait. It exchanges a received code at `/api/v1/auth/keys`. `AiSettingsViewModel.signInWithOpenRouter` runs it in
`viewModelScope`, so a rotation doesn't cancel it. The wait sits outside `AiClient.request`, so turning
AI off isn't held up. Connections are ordinary `OPENAI_COMPATIBLE` rows, with no schema change.
The browser round trip and each key page URL need checking on a device.

Room has ten `ai_*` tables for connections, chats, messages, approval tiers, site exceptions (per sandbox), sandboxes, sandbox activity, harness sessions, execution hosts and worktrees. The activity-scoped
chat view model holds a `ChatSession` per active conversation. Sessions persist the transcript,
tool calls and results. Draft replies become stopped replies on cancellation or restore. The
approval card is kept in memory.

**Live task status (#93).** `ChatSession.task` is a `LiveTask` (`ai/agent/LiveTask.kt`): a pure value folded
from the reply's `AgentEvent`s (`LiveTask.on`) plus the owner's decision on an approval card (`decided`, which
records a denial as a step) and how the reply's job ended (`stopped`, `ended(error)`). Steps come from
`ActionStarted`/`ActionResult`; a step's state comes from `actionOutcome` (the same text rules as the sandbox
activity log). Calls the sandbox refuses before they start emit no `ActionStarted`, so they show only in the
transcript's **N actions**. Sessions publish their task to `AppContainer.assistantStatus` (`AssistantStatus`,
active tasks only), which the shell reads for its strip; its `openRequest` is how the strip's **Open chat**
reaches `ChatViewModel`, which selects that chat. The UI (`ui/ai/LiveStatus.kt`) is `LiveTaskCard` with a
`TaskDensity` per mode (`taskDensity`: voice call → `VOICE`, full-screen chat → `FULL`, companion → `COMPACT`)
and pure text helpers (`taskSummary`, `callSummary`, `formatElapsed`) covered by `LiveStatusTest`.

**Working in the background (#146).** Sessions run in `AppContainer.chatSessionScope` (app scope), so closing or
switching Wave Pool's screens never cancels them, but without a foreground service Android froze or stopped the
backgrounded process and a streaming reply stalled and failed. `AssistantKeepAlive` (started in
`StillwaterApp.startBackgroundWork`) folds `assistantStatus.tasks` into a `Work(working, waiting)` count and holds
`AssistantWorkService` (foreground, `specialUse`, notification channel `assistant_work`) while any task is active,
releasing it as soon as none is. The service holds a partial wake lock (10-minute timeout, renewed on each change)
only while a chat is working, not while all are waiting for an approval or paused. Android 12+ only lets a
foreground service start from the app in front; replies start there, and a refused start is logged. Not done yet:
recovering a reply after Android kills the process anyway, and checking the browser tool (a hidden WebView) in the
background. Both, and the service itself under battery management, need a device.

`AiAgent` offers actions from the registry that the chat's sandbox allows (see **Policy check** under
Sandboxes) according to their approval tiers. An action defaults to
Allow when read-only and Ask otherwise. The agent checks the tier before executing, returns
results to the model, and allows each reply `AiAgent.MAX_TOOL_ROUNDS` (25) tool rounds (#147). A round is one model
response and every tool call in it, so a response that asks for several calls at once is still one round. After the
last allowed round the agent emits `AgentEvent.Paused` before asking the model again, instead of failing: every
round is already recorded, nothing is half run. `LiveTask` ends as `STOPPED` with `recoverable` and
`pausedAfterRounds`; `ChatSession` keeps the turn as its retry turn and deletes the empty draft, so the task card's
**Continue** (`ChatSession.retry`) sends the same turn again with the saved tool rounds from history and no new user
message. Nothing is re-executed, each Continue grants another 25 rounds, and only the owner can press it; dismissing
the card drops it. A paused reply isn't offered again after the app restarts (sending a new message carries on).
The first action searches
the local library index. Chat context uses source metadata, with an optional JPEG from the
reader's open `PdfPages` document. The stored image attachment is represented by its page number.

### Chat execution targets

A chat belongs to a sandbox. The sandbox can store separate execution-host and harness IDs,
and the chat can override either one. Null values inherit from the sandbox and then the built-in
Android host and Wave Pool harness. The model endpoint is selected separately. A chat whose
execution target is unavailable fails before opening its model provider.
`HarnessRegistry` (`ai/harness`, `AppContainer.harnesses`) resolves the target to a host and harness adapter,
or to a reason it is unavailable; the built-in target resolves to the native Wave Pool harness, which keeps running
through `AiAgent`. Hosts that can't enforce the sandbox's settings are unavailable. See
[Harness adapters and execution hosts](harnesses.md).

The app owns chat sessions and their in-flight replies so reopening a screen reconnects to the
same job and approval prompt. Room stores chat history and completed tool rounds. If the process
dies, reopening a chat marks an unfinished draft as stopped and never automatically replays it.
A saved model checkpoint can be continued explicitly, with prior tool results restored from
history. A draft interrupted during an action cannot be continued automatically or from the
task card. An approval is discarded if its sandbox or execution target changes while awaiting a decision.
A transient model connection failure can retry the current request once when it has produced
no text or tool calls. Completed tool rounds stay in the request history.

### Sandboxes (`ai/sandbox`)

A sandbox is a named folder of the assistant's own plus the capability settings for chats in it.
It is not a view onto the library: library access is one of its settings
([#28](https://github.com/AndyW98/wavepool/issues/28) assumption).

- **Table** `ai_sandboxes` (`SandboxEntity`, `SandboxDao`, schema v20): `id`, `name`, `folder`,
  `createdAt`, `updatedAt`, and the settings `network` and `codeExecution` (`SandboxSwitch`:
  `OFF`/`ASK`/`ON`), `libraryAccess` (`SandboxLibraryAccess`: `NONE`/`READ_ONLY`/`READ_WRITE`) and
  `browser` (boolean), and `onDeviceOnly` (boolean, schema v23, #24). Every setting defaults to off or none, in the entity and as SQL column defaults.
  `SandboxPolicy` enforces them on every tool call (see **Policy check** below), and Python's folder and
  network requests follow the chat's sandbox (see **Workspace and Python** below). `SandboxSettings` is the settings as one value
  (`SandboxEntity.settings`, `withSettings`). `Sandboxes.setNetwork/setLibraryAccess/setCodeExecution/setBrowser/setOnDeviceOnly`
  update one column and `updatedAt`; `Sandboxes.observe(id)` follows one sandbox.
- **Settings screen** `ui/settings/SandboxesSection.kt`: Settings → AI → Sandboxes, shown only while AI
  is on. Lists every sandbox (Default first) with a one-line summary; tapping one opens its controls,
  **Rename** and (not for Default) **Delete sandbox**, which confirms with the chat count
  (`AiDao.countChatsInSandbox`) and a **Delete its N chats too** checkbox (unticked by default):
  `Sandboxes.delete(id, deleteChats)`. **New sandbox** creates one.
- **Chat list (#155, #156)** `ui/ai/SandboxSidebar.kt` (`SessionPanel`, `SessionRow`) and `ChatOptionsMenu.kt`: a compact **+**
  (`NEW_CHAT`, 48 dp, with a tooltip) beside the search field replaces the old New chat row; it calls
  `newChatIn(sandbox.id, …)`. Each row's text area is `combinedClickable` (tap opens, long-press opens the menu) with
  a `CustomAccessibilityAction` "Chat options", and a separate **⋮** button ("Chat options for <title>") opens the
  same `ChatOptionsMenu`: rename, pin/unpin, export (`ChatViewModel.exportData`, the chat panel's
  `ChatExportDialog`) and delete behind a confirmation (disabled while the chat runs). There is no move action.
- **Session binding (#136)** `ui/ai/ChatSandboxBar.kt`: a chat is bound to the sandbox it was created in for
  life. Nothing changes `ai_chats.sandboxId` after the insert: there is no DAO query for it and no view-model
  call (`SandboxesTest` checks both). The bar under the chat header shows the sandbox name and `sandboxSummary`
  as information, with **Sandbox options**: **New chat in another sandbox…** (`ChatViewModel.newChatIn`, or
  `createSandbox` for **New sandbox…**) starts a new chat bound there, optionally carrying the old chat's
  unsent draft (`drafts` saved state) and nothing else (no messages, connection, instructions, files or
  grants), and **Sandbox settings**. `AiSettings.lastSandboxId` is "the sandbox last chosen for new chats"
  (Default kept as null; cleared by "Delete all AI data"): `newChat` uses it if it still exists, else Default
  (`ChatViewModel.sandboxForNewChat`, always an explicit id). It never retargets an existing chat. Branches
  copy their chat's sandbox. `AiAgent` still reads the chat's sandbox settings every round, so a change to the
  sandbox's own settings applies mid-reply.
- **Removed sandbox**: since database 31 `ai_chats.sandboxId` has no foreign key (auto-migration 30 → 31), so
  **Delete sandbox** can keep the chats (`SandboxDao.delete(id, deleteChats = false)`): they keep the deleted
  id, which is neither null nor Default, and so are "removed" by `Sandboxes.isRemoved`/`sandboxRemoved`
  (migration 28's null → Default rewrite is not repeated; nothing re-binds them). With `deleteChats = true` the
  DAO deletes the chats itself; the sandbox's `ai_worktrees` rows always go (their folders do). A chat row whose
  sandbox is gone is also what a row read before a delete looks like. Enforcement fails closed
  (`settingsForChat` → `ALL_OFF`, no folder, no browser, `executionTargetForChat` → null), and
  `Sandboxes.isRemoved` makes `ChatSession` refuse the turn before any model request (`SANDBOX_REMOVED`). The UI
  (`sandboxRemoved`) shows **Sandbox removed**, disables the composer, voice, branching and retry, and offers
  **Continue in a new chat** (`ChatViewModel.continueInNewChat`: the sandbox for new chats, else Default,
  with the draft). `chatSandbox` never substitutes Default for a removed sandbox.
- **Folders** live in `filesDir/sandboxes/<folder>/` (app-private, not the library). `folder` is one path
  segment matching `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`; `Sandboxes.folderOf` refuses anything else. New
  sandboxes use their UUID id as the folder name. The database is the source of truth; folders follow it.
- **Chats** have `ai_chats.sandboxId`, still nullable in the schema. New chats always store an id (Default's
  is `default`); migration 27 → 28 (`migration27To28`, hand-written because it changes rows, not the schema)
  writes `default` into rows that had null and, if such rows exist and Default's row doesn't, inserts Default
  with the settings `ensureDefault` would have seeded (`StillwaterDatabase.create(context, defaultSandbox)`,
  passed from `AppContainer`), so the foreign key held. Readers still treat null as Default. Migration 30 → 31 drops that
  foreign key (see Removed sandbox): deleting a sandbox deletes its chats only when asked.
- **Default** (id and folder `default`) always exists. `Sandboxes.ensureDefault()` inserts it on first use
  (fresh install, upgrade, or after "Delete all AI data") rather than in a Room callback; the only other
  insert is migration 27 → 28's, with the same settings, when old chats need the row. The first call also moves the pre-sandbox workspace (a JSON map in the
  `assistant_workspace` preferences) into Default's folder as real files, never overwriting a file
  that exists, and then removes the preference. Default can't be deleted.
- **File manager** (#17) `ui/sandbox/`: while AI is on, the library sidebar (`FolderList` in
  `ui/shell/AppShell.kt`) has a **Sandboxes** section, and without the sidebar `FolderChips` ends with one chip
  per sandbox. `AppViewModel.sandboxes` is `Sandboxes.observe()` (after `ensureDefault`) while
  `aiSettings.enabled`, else empty, and turning AI off drops `Screen.Sandbox`/`Screen.SandboxFile` from the back
  stack. `Screen.Sandbox(sandboxId, path)` is one folder (one stack entry per folder, so Back goes up);
  `SandboxBrowserViewModel` lists it with `SandboxFiles.children(path)` (one level, folders first, hidden names,
  links and invalid names left out, like `walk`) plus `usage()`, as a snapshot reloaded on resume, on
  **Refresh** and after a delete. Delete asks first (`pendingDelete`), then runs `SandboxFiles.delete(path,
  recursive = true)` inside `SandboxLocks.withLock`, so it waits for a running tool call or Python run; the
  confirm button is a `ProgressButton` while it waits. Text files (by extension or a `text/` type) open in
  `Screen.SandboxFile` (`SandboxTextScreen`: strict UTF-8, first 512 KiB, NUL or invalid bytes → "Open with");
  everything else goes to `openExternally` as a FileProvider URI (`file_paths.xml` has
  `<files-path name="sandboxes" path="sandboxes/">`, read grants only), and **Share…** uses `ShareFiles`. The
  in-app reader, player, note and image viewers take library rows (`SourceId` + file id), so sandbox PDFs,
  videos, notes and images use **Open with** for now. Sandbox files are never inserted into `local_files`: they
  don't appear in library lists, search, peers' listings or the assistant's library tools (locked decision 4
  keeps local, remote and sandbox rows apart).
- **Default's settings are seeded once**, when `ensureDefault` inserts the row, from the
  `defaultSettings` lambda (`AppContainer` passes `Sandboxes.seedDefault` over the old global switches'
  stored values, `AiSettings.legacyPythonSandbox`/`legacySandboxNetwork`: the `sandbox` and `sandbox_network`
  booleans in the `ai` preferences), so enforcing per-sandbox settings doesn't take
  away what the assistant could do before: code execution `ON` if the Python sandbox was on (`ON`, not
  `ASK`, because each run already has its own approval), network `ON` if sandbox network access was also
  on, library `READ_WRITE` (search and open were always offered, and so was `queue_download`, which writes
  to the library and keeps its Ask approval), browser on (always offered while AI is on, where WebView
  supports it). With the stored values absent (new installs, and after "Delete all AI data", which
  removes them with `forgetLegacySandboxSwitches` before Default is recreated) Default is: network off,
  library read and write, code off, browser on. An existing Default row is never re-seeded. Every other new
  sandbox starts all off. The global switches themselves were removed in #14 (no setters, no UI): only
  these stored values are read, and only for this seed.
- **Network boundary** (#126). The trusted model client sends chat requests to the configured
  connection endpoint regardless of the sandbox tool-network switch. It does not follow redirects.
  The Python worker can request HTTP through a separate, uncredentialed client. Kotlin checks and
  audits the attempt before the client can resolve the hostname or open a connection. The worker
  origin only serves bundled assets and applies a same-origin content security policy. The HTTP
  client returns redirects to code instead of following them, so the next destination needs a new
  request. The download tool also needs both Network and library write access. Browser calls follow
  the sandbox Network switch, and revoking access closes its WebView and discards the session profile.
  A request already sent cannot be recalled. Downloads approved and transferred to the library
  queue are managed by that queue.
- **Process isolation limits.** Android grants network access to the app UID. These controls cover
  the app's supported tool and browser paths. The owner's terminal (#105, below) is a separate,
  owner-operated shell and isn't an assistant tool, so these settings don't limit it.
  A future native or remote runtime must enforce sandbox egress at its process or host boundary
  before Wave Pool hands it operations. It must grant model access through a dedicated provider
  channel and preserve approval and audit boundaries.
- **Workspace and Python** (#14). `AiAgent` runs every non-plugin tool inside `withContext(SandboxCall(...))`
  (`ai/sandbox/SandboxCall.kt`): a coroutine context element with the chat's sandbox `folder` and `settings`
  lambdas and an `ask` hook onto the chat's approval card. `ChatSession` resolves the folder from the chat's
  `sandboxId` (`Sandboxes.folderForChat(id)`) on every call, like the settings, so a chat that switches
  sandbox between rounds moves with it; nothing is cached. `AiWorkspace` reads the folder from that context
  once per call (a call with no `SandboxCall` is refused) and holds the sandbox folder's lock around each
  call, so tools and Python runs in one sandbox are serialised and different sandboxes never wait for each
  other. The locks live in `SandboxLocks` (`ai/workspace/SandboxLocks.kt`: a `Mutex` per folder, keyed by
  canonical path), one instance in `AppContainer.sandboxLocks`, shared with the file manager's Sandboxes view
  so the owner's deletes and the assistant's tools never interleave.

    **Files** (#16) are real files on disk, any type, in nested folders. `SandboxFiles` (one folder) does the
    work; `SandboxPath.normalize` checks every path first: relative, `/`-separated, empty and `.` segments
    dropped; refused when absolute, with `..`, a backslash or control character, a segment starting with `.`
    (hidden and internal names, such as the `.<name>.tmp` files writes go through), a name over 128 bytes,
    a path over 512 characters or more than 16 levels deep. `SandboxFiles.resolve` then refuses a symbolic
    link at any level and anything whose canonical path isn't under the folder. Old flat workspace files
    (`[A-Za-z0-9][A-Za-z0-9._-]{0,63}`) are valid paths, so existing folders need no migration; the tools
    still accept the old `name` argument as an alias of `path` for plugins saved before #16.

    | Tool | Does | Limits (`SandboxLimits`) |
    | --- | --- | --- |
    | `list_sandbox_files` | recursive list with sizes, optionally from `path`, plus usage | 500 entries per call |
    | `read_sandbox_file` | UTF-8 text from byte `offset`, `length` bytes, cut on character boundaries, with a "read on" note | 16 KiB default, 64 KiB max; NUL bytes or invalid UTF-8 → a description (type, size) |
    | `write_sandbox_file` | create or replace a text file, creating folders | 1 MiB per write |
    | `delete_sandbox_file` | a file or empty folder; a non-empty one with `recursive: true` | |
    | `make_sandbox_folder` | a folder and its parents | |
    | `move_sandbox_file` | move or rename within the sandbox; never replaces, never into itself | |
    | `run_python` | a saved script (`path`) or inline `code` | script 256 KiB |

    Writes go through a hidden temp file and a rename. Every sandbox has a 256 MiB quota (all files,
    hidden ones included); a write or Python result that would go over it is refused whole.

    **Python** gets a copy: `SandboxFiles.pythonSnapshot` takes every folder and the files, in path order,
    that fit 8 MiB each, 16 MiB in all and 1,000 files (the rest are named in the tool's answer).
    `PythonRunner.run(PythonInput(code, files, folders), network)` returns a `PythonResult` with the files
    that are new or different (`changed`), the given files that are gone (`deleted`) and every folder.
    `SandboxFiles.applyPython` validates all of it first (paths, the same size limits, the quota, no file
    over a folder) and saves nothing on any failure; it deletes only files Python was given, creates new
    folders and removes given folders that are gone if they are empty. `WebViewPythonRunner` moves the
    input and the result between the app and the page as JSON with base64 contents in 512K-character chunks
    (`stillwaterInputChunk`, `stillwaterResultChunk`, never splitting a surrogate pair), and the time spent
    copying doesn't count toward the time limit. `worker.mjs` writes the files into Pyodide's in-memory
    `/workspace`, runs the code there, walks it afterwards (skipping names starting with `.` and links), and
    sends back only what changed; `control.js` checks the shape and limits before the app checks again.

    Python's network is a `PythonNetwork` built per run. When it starts offline, every well-formed bridge
    request is refused and logged by the app, even if the sandbox is later enabled during that run.
    In a run started with network access, each request goes through `SandboxCall.networkRefusal` before
    `SandboxHttp` sends it: `Denied` → refused with the policy's reason,
    `NeedsAsk` → the agent's `decide` with a `PendingApproval` whose action is the display-only
    `SandboxCall.NETWORK_REQUEST`, arguments `{"method","url"}` and `sandboxReason` (no "Always allow"; the
    sandbox is read again after the card), `Allowed` → sent. No `NeedsApproval` event is emitted for these
    prompts, because the request comes from the runner's main-thread context, outside the flow's own.
    `WebViewPythonRunner` and `control.js` pause their time limits while a request is pending. The runner is
    cancelled only when the AI master switch goes off; turning a sandbox's Network off applies at the next
    request. The registry (`assistantActionRegistry`) always lists the workspace tools and every enabled
    plugin; there is no global gate, so `SandboxPolicy` (`CODE`) alone decides per chat.
- **On-device model only** (`OnDeviceOnly`, #24). A separate setting from `network` (which stays about
  code), enforced on model requests, not tool calls. No fallback to the cloud anywhere:
  - `ChatSession` chooses the chat's connection with `OnDeviceOnly.connectionFor`: the chat's own (or the
    default) one if it is `ON_DEVICE`, else the default on-device one, else the oldest; none gives
    `OnDeviceOnly.NO_LOCAL_MODEL`. `ChatSession.connection()` is the same choice for `ChatViewModel.send`
    (image support) and the chat panel, which shows that connection and disables cloud ones in its picker.
    After building the provider it refuses one whose `AiProvider.onDevice` is false (only
    `LocalModelProvider` says true, so a new provider fails closed).
  - `AiAgent.run` reads the sandbox again before every round's `provider.chat` and ends with
    `OnDeviceOnly.CLOUD_REFUSED` if the setting is on and the provider isn't on-device.
  - Chat speech: `ChatSpeechControls` reads `ChatSession.onDeviceOnly()` right before every
    `AiSpeech.listen/speak/speakStream`, which refuse (`OnDeviceOnly.speechRefusal`) every backend except
    `OFF` and `ON_DEVICE` before recording or sending anything (`ANDROID` too: Android's recogniser may
    use its provider's servers). Context summaries (#23) are written by the on-device provider itself.
  - UI: a switch in `SandboxesSection`, "· On-device model only" at the end of `sandboxSummary`, and
    `OnDeviceOnlyBadge` under `ChatSandboxBar`.
- **Policy check** (`SandboxPolicy`, #12). One pure function decides every tool call from the chat's
  `SandboxSettings`: `Allowed`, `NeedsAsk(reason)` or `Denied(reason)`. Each tool maps to a set of
  `SandboxCapability` values (`SandboxPolicy.capabilitiesOf`; one for most tools, two for the copy tools of #19);
  a tool needing several is denied if any is (the first in enum order gives the reason), else asks if any asks,
  else is allowed. A tool with no mapping is denied (fail closed), so a new tool must be added to
  `SandboxPolicy.BUILT_IN` (or be a `BrowserAction`) before it can be offered.

    | Capability | Tools | Allowed when |
    | --- | --- | --- |
    | `LIBRARY_READ` | `search_library`, `open_library_file` | library Read only or Read and write |
    | `LIBRARY_WRITE` | `queue_download`, `create_library_note`, `rename_library_file`, `move_library_file`, `tag_library_file`, `trash_library_file` | library Read and write |
    | `CODE` | `list_sandbox_files`, `read_sandbox_file`, `write_sandbox_file`, `delete_sandbox_file`, `make_sandbox_folder`, `move_sandbox_file`, `run_python` | Run code On (Ask → `NeedsAsk`) |
    | `LIBRARY_WRITE` + `CODE` | `copy_sandbox_file_to_library` | library Read and write, and Run code On (Ask → `NeedsAsk`) |
    | `LIBRARY_READ` + `CODE` | `copy_library_file_to_sandbox` | library Read only or Read and write, and Run code On (Ask → `NeedsAsk`) |
    | `BROWSER` + `NETWORK` | every `browser_*` (`BrowserAction`, `SandboxPolicy.BROWSER_NEEDS`) | Browser on, and Network On (Ask → `NeedsAsk`, asked once per new host in a browser session: see **Browser and Network (#26)**) |
    | `NETWORK` | Python HTTP requests, web download submissions and browser tools | Network On (Ask → `NeedsAsk`) |
    | `NONE` | `create_plugin` (saves a disabled plugin for review; its approval is Ask) | always |

    The sandbox file tools follow **Run code** because the folder is the code sandbox's folder.
    A plugin (`AiActionSequence`) is denied when any step is (an unknown, removed or nested-plugin step
    included) and otherwise allowed; each step is checked again as it runs, which is where a step's Ask
    prompts. `assistantActionRegistry` (`ai/agent/AssistantTools.kt`) builds the real tool list, and
    `SandboxToolCoverageTest` fails if any tool in it has no capability.

    **Library write tools** (#18, `ai/actions/LibraryWriteActions.kt`), all `LIBRARY_WRITE` and `readOnly =
    false` (so their default tier is Ask): `create_library_note` (title, Markdown text, optional folder:
    `LocalLibrary.addNote` stages a `.md` file and submits an `IngestRequest.File` with `expectedKind =
    MARKDOWN`, so it goes through `IngestPipeline` like any import), `rename_library_file`,
    `move_library_file` (a folder name, created if missing; blank or "Unsorted" for none), `tag_library_file`
    (`add`/`remove` lists; new tags are created) and `trash_library_file` (the Trash, never a hard delete).
    They take the ids `search_library` returns and look them up with `LocalLibrary.get`, so only
    `local_files` rows outside the Trash can be named; peers' files live in `remote_files` and never match.
    They aren't plugin steps.

    **Copying between a sandbox and the library** (#19, `ai/workspace/SandboxLibraryCopy.kt`, one instance in
    `AppContainer.sandboxCopy`). Both directions hold the sandbox folder's lock (`SandboxLocks`) while they touch
    the folder, so they wait for a running tool call or Python run and for the file manager's deletes.

    - **To the library** (`toLibrary`): `SandboxFiles.file(path)` (path rules, no links, not a folder) is copied to
      `LibraryStorage.newSharedInput(name)` under the lock; after the lock, the library folder is chosen (only
      now, so a missing file makes no folder) and `LocalLibrary.addStagedCopy` submits an `IngestRequest.File`
      (`keepInPlace = false`, `displayName` = the file's name, so the kind and title come from it) to
      `IngestPipeline`. The pipeline deletes the staged copy once the managed copy exists; a refused folder
      deletes it straight away. The sandbox file stays.
    - **To a sandbox** (`toSandbox`): the id goes through `LocalLibrary.get`, so a file in the Trash or a peer's
      file (in `remote_files`, never `local_files`) gives the same "no file with that ID" refusal. Only `READY`
      files are copied: a managed one from `LocalLibrary.mediaFileOrUri`'s file, a linked (`REFERENCE`) one
      through the `openUri` port (`ContentResolver.openInputStream` in the app; a revoked grant is refused).
      The name is the title made safe (`sharedFileName`; slashes become `-`, no leading `.`, short enough for
      " (999)") plus the managed copy's extension. `SandboxFiles.copyIn` checks the folder (created if missing,
      refused if a file is in the way), checks the known size against the 256 MiB quota, picks the first free
      name (`name.ext`, `name (2).ext` … `name (999).ext`: never replaces anything), streams the bytes into a
      hidden `.copy-*.tmp` file while counting them against the room left (so a linked file larger than its
      recorded size is still refused), and renames it into place.

    The assistant's tools (`SandboxCopyActions`, `readOnly = false`, so their default tier is Ask) work in the
    chat's own sandbox from the `SandboxCall`: `copy_sandbox_file_to_library` (`path`, optional library
    `folder` name, created if missing, via `LocalLibrary.folderChoice`) and `copy_library_file_to_sandbox`
    (`file_id` from `search_library`, optional sandbox `folder` path). By hand: **Copy to library** in a
    sandbox file's ⋮ menu (`SandboxBrowserViewModel.copyToLibrary`, into Unsorted) and **Copy to sandbox…** in
    the library selection bar's ⋮ menu (`AppViewModel.copySelectedToSandbox`, into the top of the chosen
    sandbox's folder; offered only while AI is on, since `AppViewModel.sandboxes` is empty otherwise, and only
    for this device's files). Neither is a plugin step.

    The check is wired in one place, `AiAgent`. `ChatSession` passes a `sandbox` lambda that reads the
    chat's row and `Sandboxes.settingsForChat(sandboxId)` on every call (a deleted chat, or a sandbox
    deleted after the row was read, gets `ALL_OFF` and no folder; never Default's), so a
    change mid-chat applies to the next round and the next call. Each round, `Denied` tools are left out
    of the request, together with `provider.allowsTool` (a provider-side filter; no current provider
    narrows the list, so cloud and on-device models get the same tools, #21). Each call is checked before the approval step: `Denied` returns
    `Not allowed in this chat's sandbox: <reason>` as the tool result; `NeedsAsk` turns an Allow tier into
    a prompt (`PendingApproval.sandboxReason`, shown on the card, which then has no "Always allow"; an
    "always" decision is treated as once). After a prompt the sandbox is read again and a now-`Denied` call
    is refused. Approval tiers (allow / ask / never) still apply on top.
- **Activity log** (#20). `ai_sandbox_activity` (`SandboxActivityEntity`, `SandboxActivityDao`, schema v22) holds one
  row per thing done in a sandbox: `sandboxId` (foreign key to `ai_sandboxes`, `ON DELETE CASCADE`), `at`, `actor`
  (`ASSISTANT`/`OWNER`), `kind` (`TOOL`, `NETWORK`, `PYTHON_RUN`, `FILE`, `DOWNLOAD` for #27 browser downloads; stored
  as text, so no schema change), `chatId` (not a foreign key, so the log
  outlives a chat; null for the owner), `action` (tool id, HTTP method, `python`, `browser_download`, or `delete`/`copy_to_library`/
  `copy_to_sandbox`), `summary`, `outcome` (`DONE`, `REFUSED` by the sandbox, `DENIED` by the owner, `FAILED`),
  `result`, and `durationMs`/`filesChanged` for Python runs. Indexed on `(sandboxId, at)`.
    - **One recording point for tool calls.** `AiAgent.runAction`/`runBrowser` wrap the call and pass a
      `SandboxActivity.ToolCall` (tool id, raw arguments, outcome, result) to the `activity` callback of
      `AiAgent.run`: invalid or unknown → `FAILED`, sandbox `Denied` (before or after the card) → `REFUSED`,
      Never tier or Deny on the card → `DENIED`, a thrown exception → `FAILED` (then rethrown), otherwise from the
      result text (`Couldn't…`, "Nothing was copied." → `FAILED`). A plugin's steps go through `runAction` again,
      so each step is its own row; the plugin row takes its last step's outcome. A cancelled call isn't logged.
    - **Python** reports through the `SandboxCall.record` hook the agent puts in the context: `AiWorkspace` adds a
      `NetworkRequest` per request (refused by the sandbox, denied on the card, or sent with its HTTP status or
      error) and a `PythonRun` per run (monotonic duration, changed + deleted files; a failed run keeps only
      the traceback's last line).
    - **Owner actions.** `SandboxBrowserViewModel.confirmDelete`/`copyToLibrary` and
      `AppViewModel.copySelectedToSandbox` call `SandboxActivityLog.owner`.
    - **`SandboxActivityLog`** (`AppContainer.sandboxActivity`) resolves nothing itself: `ChatSession` records in
      the sandbox the chat is in when the entry is made (null → Default). It records nothing while the AI master
      switch is off, drops entries for a sandbox that no longer exists (`SandboxActivityDao.record` checks inside a
      transaction), and never lets a database error break the action (logged and dropped; written under
      `NonCancellable`). Each insert prunes that sandbox to its newest 1,000 rows and 90 days;
      `StillwaterApp` also runs `pruneOld()` at start-up.
    - **Redaction** happens once, in `SandboxActivityLog`: argument summaries show at most six keys, values cut to
      60 characters and the line to 200; content keys (`text`, `code`, `content`, `body`, `data`, `headers`, …) keep
      only their length; keys that look secret (`key`, `token`, `secret`, `password`, `auth`, `cookie`, …) show
      `(hidden)`; URLs keep host and path only (no scheme, user info, query or fragment); values matching
      bearer tokens, `key=…`, `sk-…`, `ghp_…`, `AIza…`, `xox…-`, JWTs or any 32+ character alphanumeric run become
      `•••`. A successful result of a content tool (`read_sandbox_file`, `list_sandbox_files`, `run_python`,
      `open_library_file`, `search_library`, `browser_*`) or any multi-line or long result is stored as
      "Returned N characters"; other results keep a redacted first line of at most 120 characters.
    - **UI** `ui/sandbox/SandboxActivityScreen.kt` (`Screen.SandboxActivity`, closed with the other sandbox
      screens when AI is turned off): reached from **Activity** in each sandbox's settings and the history icon in
      the sandbox folder header; newest first, grouped by local day, with **Clear activity** (confirmed;
      `SandboxActivityDao.clear`).
- **Deletion and backup.** "Delete all AI data" deletes every `ai_sandbox_activity` and `ai_sandboxes` row
  (`AiDao.wipeAll`, after the chats) and the whole `filesDir/sandboxes/` tree plus the old preference (`Sandboxes.deleteAllFiles`).
  Sandboxes are not in library backups (the exporter walks library rows) and the app sets
  `allowBackup="false"`, like the rest of the AI data.

### Phone control (`ai/phone`, #86)

Reading the phone's screen through an opt-in `AccessibilityService`. Policy background and the rules this follows:
[phone-control-policy.md](phone-control-policy.md).

- **Grant.** `SandboxEntity.phoneControl` / `SandboxSettings.phoneControl`: `PhoneControlGrant` OFF (default) / READ /
  READ_AND_ACT (database 30, an auto-migration with default `OFF`). `SandboxSettings.ALL_ON` keeps it OFF: phone
  control is never implied. `SandboxCapability.PHONE_READ` (Read screen or Read and act) and `PHONE_ACT` (Read and act
  only) in `SandboxPolicy`; `phone_read_screen` maps to `PHONE_READ`, and #87's action tools map to `PHONE_ACT`, so they
  are refused under Read. Unknown tools still fail closed.
- **Port.** `PhoneScreen.read(): ScreenRead` (`Window(ScreenSnapshot)`, `NotConnected`, `NotAllowed`, `NoWindow`,
  `Locked`). `ScreenSnapshot`/`ScreenNode` are plain copies of the node tree, so everything above the port is
  JVM-tested with fakes. `AccessibilityPhoneScreen` reads through `PhoneControlConnection.service`.
- **Service.** `PhoneControlService` (`res/xml/phone_control_service.xml`): `canRetrieveWindowContent` only; no
  key-event filtering, gestures, screenshots or `isAccessibilityTool`. It handles no events: `snapshot()` reads
  `rootInActiveWindow` on demand (refusing while the keyguard is locked), capped at 40 levels and 1,500 nodes, and
  only when `PhoneControl.allowed()` (AI on and some sandbox grants it). While connected and granted it posts an
  ongoing notification (`PhoneControl.notification`, "reading" while a read runs) whose **Stop** goes to
  `PhoneControlStopReceiver`.
- **Tool.** `PhoneReadScreenAction` (`phone_read_screen`, read-only, default tier Allow): checks the master switch and
  the chat's sandbox again through `SandboxCall`, reads inside `PhoneControl.observing` (the indicator), and refuses
  Wave Pool's own package, the lock screen and `PhoneDenylist` packages (finance, password managers, authenticators;
  exact names or `prefix.`). An empty outline is reported as unreadable, never guessed at.
- **Outline.** `ScreenOutline.build`: first line `Screen of <label> (<package>)`, then a data-not-instructions note,
  then one line per listed node, `[n] role "text" hint … flags #viewId @l,t,r,b`. Silent containers are skipped,
  invisible subtrees dropped, at most 300 nodes / 8,000 characters, cut at a node boundary with a count. Redaction
  (`redaction`): `isPassword`, password input types, `isAccessibilityDataSensitive` and editable fields whose id or
  hint names a password, PIN, OTP, card number or security code (word-based).
- **Logging.** `SandboxActivityLog.summarizeResult` keeps only "Read the screen of <app>" for a successful read; the
  refusal messages hold no screen text. `LiveTask.labelFor` shows the step as "Read your screen".
- **Kill switch.** `PhoneControl.stop()`: `Sandboxes.revokeAllPhoneControl()` plus `disableSelf()`; from the
  notification, from **Stop phone control** in Settings → AI → Phone control (`ui/settings/PhoneControlSection.kt`)
  and when AI is turned off (`AiSettings.onDisabled`).
- **Onboarding.** `phoneControlCard(...)` (pure): status from `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` and the
  connection, restricted-settings steps and **App info** on Android 13+ while the service is off, and an Advanced
  Protection note when `AdvancedProtectionManager.isAdvancedProtectionEnabled()` (API 36,
  `QUERY_ADVANCED_PROTECTION_MODE`) says so.
- **Acting (#87).** Six tools, all `PHONE_ACT` (Read and act only): `phone_open_app`, `phone_open_link`, `phone_tap`,
  `phone_type`, `phone_scroll`, `phone_navigate` (`PhoneActActions.kt`). They implement `PhoneActAction`, which
  `AiAgent.attemptPhone` runs in two steps around the approval: `prepare` (fresh read, checks, classification, a
  `PhonePlan` with a `PhoneConfirmation`) and `perform` (re-read, re-check, act). `run` alone never acts.
  Port: `PhoneHands` beside `PhoneScreen` (read, `perform(node, NodeOp)`, `global`, `launch(PhoneIntent)`, `apps`);
  `AccessibilityPhoneHands` keeps an identity map from the latest read's `ScreenNode`s to their
  `AccessibilityNodeInfo`s and uses node actions only (`ACTION_CLICK`, walking up to 6 parents in the same package to a
  clickable one; `ACTION_SET_TEXT`; `ACTION_SCROLL_FORWARD/BACKWARD`) and `performGlobalAction` (Back/Home/Recents).
  No `dispatchGesture`, so the service XML still has no `canPerformGestures`. Opening uses only intents Wave Pool builds
  (`PhoneIntent`: launcher entry, `ACTION_VIEW` http(s) with `CATEGORY_BROWSABLE`, `ACTION_DIAL`, `ACTION_SENDTO`
  mailto/sms, store `ACTION_VIEW`), started from the service (`<queries>` lists launcher activities).
- **Interference (#87).** `RememberingPhoneScreen` wraps the read tool's screen and stores `PhoneScreenMemory`: per chat
  (`SandboxCall.chatId`, #165), the package,
  window-title hash and one SHA-256 fingerprint per listed node (`ScreenOutline.Outline.nodes`, description without
  bounds, so a node that only moved still matches; the view id is part of the description). `prepare` refuses when
  there was no read, the package or window changed, or `[n]` no longer fingerprints the same; `perform` re-reads (after
  a short settle if Wave Pool's overlay was still in front) and refuses if the package, window or target changed, or if
  re-classification finds a category the owner wasn't asked about. Every act and Stop clear every
  chat's read and start a new era, so each act needs a fresh read in its own chat; a read or a plan from an earlier era
  is refused. `PhoneActContext.screen` lets one tool use the screen at a time, from an act's last check until it is done. A `false` from Android is reported as blocked and the model is told to stop; nothing falls back to
  gestures, coordinates or screenshots. Protected (`isAccessibilityDataSensitive`) targets are refused; typing into
  redacted fields is refused.
- **Confirmations (#88).** `PhoneSensitivity` implements the taxonomy of the policy review (§4) as `SensitiveCategory`
  plus `UNSURE`. Intents are classified from the intent (reliable); screen acts from the package, the target's label
  (own text, else its children's) and view id, and screen-wide phrases, money amounts and secret fields. Every signal
  only adds to the set. Approval rule in `AiAgent.attemptPhone`: Never refuses; tap, type and open ask every time with
  `canAlwaysAllow = false` whatever the tool's tier (a saved Allow is ignored, Always allow is never saved); scroll and
  navigate (`navigation = true`) follow the tool's tier, including Always allow, only when nothing sensitive is found,
  otherwise they ask with no Always allow. Rationale: what a tap does depends on the screen, which the classifier reads
  only heuristically; scrolling and Back/Home/Recents don't change data on their own. The sandbox is checked again after
  the answer, and `perform` checks `stopCount`.
- **Where the owner answers.** The chat's `ApprovalCard` shows `PendingApproval.phone` (`PhoneConfirmationDetails`)
  instead of raw arguments. `PhoneControl.openConfirmation` also publishes it as `PhoneControl.pending`;
  `PhoneConfirmationOverlayHost` shows it over the app in front as a `TYPE_ACCESSIBILITY_OVERLAY` Compose window (not
  while Wave Pool is in front; buttons filter obscured touches). `PendingApproval.external` carries that answer, and
  `ChatSession.ask` selects between it and the card. `PhoneControl.stop()` answers it false, bumps `stopCount` and
  clears the memory.
- **Act denylist.** `PhoneDenylist.actRefusal`: the read denylist plus `READ_ONLY` (Settings, permission controller,
  package installers, app stores, system UI, Play services). Back counts as acting in the app; Home and Recents are
  allowed anywhere except the lock screen.
- **Indicator and log.** `PhoneControl.acting` drives the notification ("The assistant is using your phone");
  `LiveTask.labelFor` names each act tool. `SandboxActivityLog.phoneArguments` keeps only target, direction, action and
  app (typed text as its length, a link as its scheme); the result's first line, all the log keeps, names the act, the
  app, the first category and whether the owner confirmed.
- **Needs a device.** Acting on real apps (node actions, the overlay, intent launches and background-activity rules),
  the real service against other apps, the restricted-settings flow, the notification, Advanced
  Protection, `FLAG_SECURE` and `accessibilityDataSensitive` behaviour can't be tested in Robolectric.

### User terminal (#105, #153)

The owner's own shell, reached from the terminal panel (`ui/ai/TerminalPanel.kt`), is separate from the assistant's
harnesses, tools and approvals: nothing in `AiAgent`, the action registry or a `HarnessAdapter` can open, drive or
see it. A manual terminal therefore works while no harness exists, and harness execution is unchanged.

- **Port and backend (`ai/terminal`).** `TerminalBackend.open(target, limits)` returns `TerminalOpen.Opened(handle)`,
  `Refused(reason)` or `Unsupported(reason)`; `TerminalHandle` has a capped `StateFlow<TerminalOutput>`, a
  `StateFlow<TerminalState>`, `write(text)`, `resize(cols, rows)` and `close()`. `LocalShellTerminalBackend` is the
  only backend in this slice: it starts `/system/bin/sh` directly with `ProcessBuilder` (no command string to inject
  into, merged stdout/stderr, `TERM=dumb`) in the sandbox folder from an injected `folderOf` resolver (in
  `AppContainer`, `sandboxes::folderForChat`). A `TerminalTarget.workingDir` override (an active worktree, #91) is
  canonicalised, must be an existing folder and must stay inside the sandbox folder;
  `TerminalAccess.resolveWorkingDir` refuses rather than guessing.
  Output is kept in a `TerminalBuffer` capped at 2,000 lines and about 200 KiB (and 4,096 characters per line), and
  the reader runs in the app scope so closing a panel doesn't kill a running command. Closing stops the process
  (`close()` sends SIGTERM and kills it after two seconds); the shell is line-oriented with no prompt, because
  there is no PTY.
- **Sessions (`Terminals`, `AppContainer.terminals`).** One persistent session per `(sandboxId, owner)`, where the
  owner is `"user"` or a chat id (`TerminalKey`). Opening is the owner's explicit action from the panel (**Start
  terminal** is the confirmation); `open` reuses a running session and replaces an ended or refused one; `close`,
  `closeSandbox` and `closeAll` end processes. Turning AI off (`aiSettings.onDisabled`), deleting a sandbox
  (`Sandboxes.onDeleted`) and "Delete all AI data" close the matching sessions so no shell is left behind.
- **Access and wording.** `TerminalAccess` is pure policy. Code mode passes the chat's or sandbox's execution host
  and its kind (`TerminalTarget.hostKind`); `availability` names the shell: This phone gets the **Phone shell
  (sh)**, said plainly to be Android's `sh`, not Termux and not Bash (kept, because it is honestly what the built-in
  environment has); Termux and paired computers get a PTY from their OpenCode server (`HostShellTerminalBackend`,
  see [Harnesses](harnesses.md#terminal-on-an-opencode-host-153)) in the sandbox's folder there; a host that isn't
  saved any more gets `TerminalState.Unsupported` and **Open terminal** is disabled with the reason, never a silent
  local shell. `Terminals` routes by host (`backend` for the phone, `hostBackend` + `hostOf` for OpenCode hosts).
  `TerminalAccess.notice` / `terminalNotice(sandboxName, host, cwd)` states: *"This terminal is yours: commands run
  outside the agent's approvals and aren't in the agent's task log."* and shows host, sandbox, folder, connection
  and permissions. A terminal is **owner-operated and is not a sandbox boundary**: its commands are not checked by
  `SandboxPolicy`, need no approval, and are not written to the sandbox activity log or the agent's task card.
- **Panel model and UI.** `TerminalScreenModel` is pure: folds capped `TerminalOutput` snapshots into a transcript,
  adds local `$ command` echoes on submit (the pipe shell doesn't echo input), keeps capped input history with
  Up/Down and a draft, clear, copy text and status labels. `TerminalPanel` is mounted in Code mode's Terminal tab
  (#91, below) and takes `Terminals`, the `TerminalTarget`, sandbox name and an optional chat id; it shows the
  notice and host/cwd/permissions before a **Start terminal** button, then a
  monospace selectable output area and an input row with Run, history and copy/clear/stop buttons.
- **Limitations.** The phone shell has no PTY: no prompt, colours, cursor keys or Ctrl-C; `resize` is a no-op note.
  A host's PTY (`TerminalHandle.interactive`) echoes input itself (no local echo), takes Ctrl-C (`interrupt`) and
  applies resizes; output is plain text (escape sequences dropped), so full-screen programs don't render. The changed-files diff viewer (#104,
  below) shows the shell's edits in the sandbox/worktree folder; #91 mounts both panels in Code mode.
  Needs checking on a real device: starting `/system/bin/sh` from the app process, interactive stdin over the pipe,
  output and exit observation, capping under noisy commands, killing a shell with a child process, and deleting a
  sandbox folder while its shell session is closing.

### AI worktrees (#84)

Parallel tasks (#84) let two chats in the same sandbox edit a Git repository without stepping on each
other. A **worktree** is a Git worktree folder inside the sandbox folder, `.worktrees/<chatId>`, on its
own branch `wavepool/<chatId>`, branching from the branch the sandbox folder had checked out.

**Not a security boundary.** A worktree is only a different folder under the same sandbox folder: the
sandbox's settings, approvals, activity log and quotas still apply to every tool call. `WorktreeRules`
keeps every path inside the sandbox folder (canonical-path check, no `..`, no symlink out, only
`.worktrees/<safe id>`), and the dot-folder rule in `SandboxPath` hides `.worktrees/` from the file
manager and the assistant's sandbox file tools.

- **Table** `ai_worktrees` (`WorktreeEntity`, `WorktreeDao`, schema v29, auto-migration 28 → 29): one row
  per chat (`chatId` primary key, foreign key to `ai_chats.id` `ON DELETE CASCADE`), `sandboxId` (indexed),
  `branch`, `baseBranch`, `path` (relative to the sandbox folder), `createdAt`, `updatedAt`, `state`
  (`ACTIVE`/`MERGED`/`REMOVED`) and `mergeStatus` (`UNKNOWN`/`CLEAN`/`CONFLICT`/`MERGED`/`UNAVAILABLE`).
  Deleting a chat deletes its row; deleting a sandbox deletes its worktree rows (and its chats only when asked, see Removed sandbox); `AiDao.wipeAll` deletes
  `ai_worktrees` before the chats, and "Delete all AI data" removes the sandbox folders (including
  `.worktrees/`) whole.
- **Git port** `ai/worktree/GitRunner` (`GitResult`: exit code, stdout, stderr or an unavailable error).
  `ProcessGitRunner` runs the device's `git -C <dir> <arg>…` with `ProcessBuilder`, never a shell: arguments
  are separate, output is capped, stdout and stderr are drained concurrently, and the process has a
  timeout. A missing `git` (`IOException`, the usual case on Android outside Termux) returns `UNAVAILABLE`
  rather than crashing, so worktrees show as unavailable with a clear reason. Branch and path names are
  validated by `WorktreeRules`: safe chat ids `[A-Za-z0-9][A-Za-z0-9_-]{0,63}`, branch names
  `[A-Za-z0-9][A-Za-z0-9._/_-]{0,127}` with no leading `-`, `..`, `@{`, control characters, hidden or
  `.lock` segments and no trailing `.` or `/`.
- **`Worktrees`** (`ai/worktree/Worktrees.kt`) serialises operations with one mutex and returns a typed
  `WorktreeOutcome` (`Done`, `Refused`, `Unavailable`, `Failed`) with a user-facing `message`:
  - `inspect(dir)` / `available(dir)`: the folder itself must be the repository root
    (`rev-parse --show-toplevel` compared by canonical path), with Git available; a sandbox folder nested
    in a larger repository is refused so a worktree can't touch files outside the sandbox. The current
    branch comes from `symbolic-ref --short HEAD`, then `branch --show-current`.
  - `createForChat(chatId, sandboxId, sandboxDir, baseBranch?)`: `git worktree add -b <branch> <path>
    <base>`, saving the record only when Git succeeds; a detached repository without a branch to branch
    from is refused.
  - `refresh(chatId)` / `refreshAll(sandboxId)`: `rev-parse` each branch; the same commit is `CLEAN` (a
    fresh branch, not merged); otherwise `merge-base --is-ancestor <branch> <base>` marks `MERGED`;
    otherwise `merge-tree --write-tree <base> <branch>` maps exit 0 → `CLEAN`, 1 → `CONFLICT`, anything
    else (an older Git) → `UNKNOWN`. Missing Git, branch or base stores `UNAVAILABLE`. The status and
    `updatedAt` are saved.
  - `merge(chatId)`: refuses a removed or merged worktree, a missing folder, uncommitted changes in the
    worktree (`status --porcelain`), missing branches, a sandbox folder not checked out on `baseBranch`,
    a branch at the base commit (no new commits), or a detected conflict. A branch the base already
    contains is marked `MERGED`. Otherwise `git merge --no-edit <branch>` in the sandbox folder; a failure
    runs `git merge --abort` and is returned (conflicts as `Refused`, otherwise `Failed`); success marks
    the record `MERGED`. The folder and branch stay for an explicit `remove`.
  - `remove(chatId)`: `git worktree remove --force <path>` (pruning a stale registration if needed) and
    marks the record `REMOVED`; the branch is deliberately kept. A missing worktree, or one in a missing
    sandbox folder, still marks the record removed; missing Git returns `UNAVAILABLE`.
- **Chat folder resolution.** `ChatSession` keeps the sandbox's settings, policy, activity log and browser
  on `sandboxId`. A new optional `worktreeFolderFor(chatId, sandboxFolder)` resolves the worktree folder on
  every tool call (`Worktrees.activeFolder`: only an `ACTIVE` row, canonical path inside the sandbox folder,
  and an existing directory), otherwise the sandbox folder. `ChatViewModel.sessionFor` wires it, so the
  native tools and Python work in the worktree while the sandbox policy still applies. The sandbox locks
  (`SandboxLocks`) are keyed by folder, so two chats in different worktrees don't share one.
- **Starting and steering a task.** `ChatViewModel.newParallelTask(fromChatId)` creates a new chat in the
  same sandbox (the original chat and its binding are never changed, #136), selects it, then calls
  `createForChat`; if no worktree can be created the chat still opens and `worktreeMessage` explains why.
  `refreshWorktree`, `refreshWorktrees`, `mergeWorktree` and `removeWorktree` run through the manager
  (`merge`/`remove` refuse while that chat is replying) and publish their outcome; `worktreeList`,
  `worktreesFor` and `worktreeFor` expose records as flows. `ui/ai/WorktreesPanel.kt` (with the pure
  `WorktreesModel.kt`) is a standalone panel mounted in Code mode's Tasks tab (#91, below): current branch,
  folder and merge status,
  Refresh, Start a parallel task, Merge and Remove (each destructive action behind an `AlertDialog`), and
  the other tasks in the sandbox with running/needs-approval activity. It uses `Sw.*` tokens only.
- **Limitations and device validation.** Worktrees use the Git of the host the chat
  runs on (#164, [Git on an OpenCode host](harnesses.md#git-on-an-opencode-host-84-104-164)). A device without `git` shows worktrees as unavailable. Deleting a
  chat or sandbox removes its `ai_worktrees` row (and so its Remove action) but leaves the worktree folder
  and branch on disk; remove them first if you want them deleted ("Delete all AI data" removes the whole
  sandbox folder). Real
  `git worktree add`/`merge`/`merge-tree`, old-Git fallbacks and a device without `git` need checking on an
  Android device; `WorktreesTest` uses a fake `GitRunner`, `WorktreeRulesTest` covers the rules,
  `WorktreeStoreTest` the Room cascades, `WorktreesPanelModelTest` the panel model and `MigrationTest`
  checks 28 → 29.

### Changed-files diff viewer (#104)

Code mode's **Changed files** panel (`ui/ai/ChangedFilesPanel.kt`) shows a read-only Git diff for the chat's
active worktree (when it has one) or its sandbox folder. It is standalone with a pure `ChangedFilesModel.kt` and
mounts in Code mode's Changes tab (#91, below). Nothing in it stages, discards or edits files, and inspecting a
diff never touches `ChatSession` or the chat's draft.

- **Data model and parsers (`ai/diff`).** `ChangedFile` (`path`, `oldPath`, `status` from `ChangeStatus`:
  added/modified/deleted/renamed/copied/type changed/conflict, `staged`/`unstaged`, `untracked`, optional
  `additions`/`deletions`) and `GitStatus` (branch, detached, oid, upstream, ahead/behind, files). A path changed
  on both sides appears once per side with that side's status; untracked files are unstaged `ADDED`. The parsers
  in `GitStatusParser` handle `git status --porcelain=v2 --branch -uall -z` (NUL-separated records and paths, so
  spaces need no unquoting; a rename/copy source is the following NUL token) and the older
  `--porcelain -uall -z` fallback. `DiffParser` parses unified diffs, `--no-index` added files, combined conflict
  diffs (`diff --cc`, `@@@`), renames/copies, mode changes, binary markers and `\ No newline at end of file`,
  preserving paths with spaces (including git's trailing tab on `---`/`+++`) and C-quoted paths. Malformed input
  is kept as metadata or ignored, never thrown.
- **Limits and safe fallbacks.** Diffs are capped at 200 KiB or 5,000 lines per file (`MAX_DIFF_CHARS` /
  `MAX_DIFF_LINES`); `AppContainer.diffs` gives the diff `ProcessGitRunner` a slightly larger output cap so an
  oversized diff arrives over the cap and becomes the `Large` fallback rather than being silently cut off
  mid-hunk. Binary diffs (or `GIT binary patch`) become the `Binary` fallback; neither ever renders raw content.
- **Side-by-side model.** `sideBySideRows(hunk)` pairs a change block's deletions with its additions row by row
  (null on the shorter side), puts context lines on both sides and spans meta lines. `unifiedItems`,
  `sideBySideItems` and `hunkStartIndexes` drive the list and hunk navigation.
- **`Diffs` (`ai/diff/Diffs.kt`, `AppContainer.diffs`).** Takes the `GitRunner` port, `Worktrees` and the
  sandbox-folder resolver (`Sandboxes::folderForChat`). For a chat it resolves the active worktree folder first
  (`Worktrees.activeFolder(chatId, sandboxFolder) ?: sandboxFolder`), requires the folder itself to be the
  repository root (`rev-parse --show-toplevel`, compared canonically; a folder inside a larger repository is
  refused so a diff can't reach outside the sandbox), then loads status (porcelain v2, falling back to v1 plus
  `symbolic-ref`/`branch --show-current`; detached HEAD is reported) and filters `.worktrees/…` entries. Missing
  Git, a missing folder or a non-repository returns a typed `Unavailable` with a message; a Git failure is
  `Failed`. Git is always invoked with fixed separate arguments, never a shell.
- **Per-file diffs.** Staged entries run
  `git diff --cached --no-ext-diff --no-color --unified=3 --find-renames -- <path>`; unstaged entries run
  `git diff --no-ext-diff --no-color --unified=3 -- <path>`; untracked files run
  `git diff --no-index --no-color --unified=3 -- /dev/null <path>` (exit code 1 means they differ, not an error);
  conflicted files use the plain working-tree diff because `--cached` only prints `* Unmerged path`, showing the
  combined conflict diff. The whitespace toggle adds `--ignore-all-space` to every kind. Paths must be safe
  relative repository paths (no absolute, `.`/`..`, control characters or empty segments) and pass a canonical
  containment check inside the folder, so a symlink can't escape it. For a renamed or copied entry both its old
  and new paths are passed as pathspecs (the old path is re-validated by the same safe-path and
  canonical-containment checks) so Git emits rename/copy headers.
- **Panel (`ChangedFilesPanel.kt`, model `ChangedFilesModel.kt`).** The header shows the scope line (worktree and
  base branch, or sandbox folder and branch/detached HEAD, plus "Local host (this phone)"), **Refresh**, summary
  counts by status, an Unstaged/Staged `SwSegmented` selector with counts, **Ignore whitespace** and **Side by
  side** chips (side-by-side is enabled at 600 dp and wider, with an explanation below it on phones). The list
  shows a status badge, renamed `old → new` paths, an untracked marker and stats when present. The diff shows
  line numbers, monospace syntax highlighting reusing `chatCodeTokens`, added/deleted backgrounds and markers
  from `Sw.*` tokens only, hunk headers with Previous/Next hunk buttons that scroll the list, and a file
  additions/removals header. Phones scroll the panel as a whole with the list above the diff; wide screens show them side by side. Loading,
  "No uncommitted changes", not a Git repository / Git unavailable, refresh error, large and binary states have
  explicit readable text.
- **Refresh.** The panel reloads on `refreshKey` changes (so #91 can pass an agent task's steps), when it becomes
  RESUMED again, every 4 s while RESUMED (so terminal or file-editor changes appear without harness events) and
  on **Refresh**. Each new trigger cancels the previous load, so loads don't overlap; the selected file's diff
  reloads with the new status. State lives in the composable and stops when it leaves composition.
- **Limitations and device validation.** On a host (#164) the panel names it in the scope line and
  refreshes every 20 seconds instead of every few. Read-only: no staging or
  discarding. The file list shows no per-file `--numstat` stats (only the diff header's counts). Needs checking
  on a device with Git: real porcelain v2 and the v1 fallback, `--no-index` untracked files, combined conflict
  diffs, worktree scope, large/binary fallbacks, and the panel's layout, TalkBack labels, hunk scrolling and
  side-by-side breakpoint in Code mode. Pure tests: `DiffParserTest`, `GitStatusParserTest`,
  `ChangedFilesTest` (fake `GitRunner`) and `ChangedFilesModelTest`.

### Workspace modes (#91)

The chat workspace (`ui/ai/ProjectWorkspace.kt`, revealed beneath the chat by swipe, **Files and browser** or the
workspace's Restore chat bar) has two modes over the **same chat**:

- **Standard** is Iteration 11's calm workspace: **Files** (the chat's sandbox folder, path navigation, **Activity**
  and the **File scope** menu for Sandbox files / Library and peers / Downloads) and **Browser** (the existing
  `BrowserPane`, refusal messages and **Open sandbox browser**).
- **Code** adds the Iteration 12 panels: **Files** (the same sandbox folder, plus a scope note when the chat has an
  active worktree, `Worktree: wavepool/<id> · .worktrees/<chatId>`), **Changes** (#104's read-only
  `ChangedFilesPanel`, scoped to the active worktree else the sandbox folder), **Tasks** (#84's `WorktreesPanel`
  with Refresh, Start a parallel task, Merge and Remove after confirmation, and the other parallel tasks with
  their live activity) and **Terminal** (#105's owner-operated `TerminalPanel`, separate from the assistant's tools
  and approvals). Files and Browser are not offered together with Code's tabs: switching to Code hides any
  presented sandbox page, and returning to Standard's Browser tab re-presents it.

**State and chat-first behaviour.** `WorkspaceModes.kt` is the pure model: `WorkspaceMode` (`STANDARD`/`CODE`),
`WorkspaceTab` (`FILES`, `BROWSER`, `CHANGES`, `TASKS`, `TERMINAL`), `tabsFor`, `defaultTab` (Files in both
modes), `browserAvailable` (Standard only), `tabFor` (keeps a tab that exists in the mode, else that mode's
default, so Standard/Browser → Code falls back to Files and Code/Terminal → Standard falls back to Files),
`standardTabFor`, `worktreeScopeLabel` and `worktreeFolder`. The mode and the selected Code tab are
`rememberSaveable(chat.id)` inside the chat's `SaveableStateProvider("project-${chat.id}")` in `ChatContents`;
Standard's tab is driven by the existing per-chat `browserTabs` list so the browser's open/hide flow is unchanged.
Hiding and restoring the workspace, rotating, or switching chats keeps each chat's mode and tab. Switching modes
never creates or changes a `ChatSession`: history, draft, running task, pending approval and scroll stay on the
same chat, and the Restore chat bar stays at the bottom. Back goes up a sandbox folder first when a subfolder
is open, then restores the chat at the root. `ChatPanel` passes
`container.terminals` to `ChatViewModel`, and `ProjectWorkspace` takes the view model so it can collect
`vm.chats`, `vm.worktreesFor(sandbox)`, `vm.liveTasks`, `vm.worktreeMessage`, `vm.worktreeFor(chat.id)` and
`vm.terminals` and call `vm.select`, `newParallelTask`, `refreshWorktree`, `mergeWorktree` and `removeWorktree`.
Tapping another task in Tasks opens that chat (`vm.select`); drafts stay keyed by chat in the view model.

**Scope and limits.** Changes, Tasks and the terminal follow where the chat runs (#153, #164). The
terminal is owner-operated: it is not checked by `SandboxPolicy`,
needs no approval and isn't logged in the agent's task card; its starting folder is the active worktree when
there is one (`worktreeFolder` resolves it inside the sandbox with `WorktreeRules.resolveInside`) and the sandbox
folder otherwise, and `TerminalAccess` refuses a missing folder gracefully. Its session is keyed per
(sandbox, chat id) in `Terminals`, so it survives tab and mode switches. The chat header's **⋮** menu has
**Open terminal**, which reveals the workspace on Code mode's Terminal tab; Code mode passes the chat's or
sandbox's execution host to `TerminalTarget`, so a remote/Termux target shows `TerminalAccess`' refusal rather
than running locally. Worktree availability is probed when the Tasks tab opens (`Worktrees.available`), and
`WorktreesUiState.supported` shows the missing-Git message when needed; an open Tasks tab also refreshes the
current chat's worktree status. Worktrees still refuse merge/remove while that chat is replying
(`ChatViewModel.isBusy`). A chat whose sandbox was removed shows the unavailable text in
Files/Changes/Terminal and the worktree panel's message, and the workspace itself remains read-only-safe.
`ui/ai/WorkspaceModes.kt` tests cover the pure model in `WorkspaceModesTest`. Device checks still
needed: the Standard | Code row on a phone at 360 dp with TalkBack (the tab row scrolls horizontally), switching
modes with a browser page open, a phone keyboard open/closed, the Changes/Tasks/Terminal panels at their real
sizes (Terminal's outer scroll plus its capped output box), and the Restore chat bar staying reachable.

## Isolate a part (on-device separation)

`isolation/` turns a recording into a new recording of one instrument, entirely on the phone. It is
gated by the AI master switch only; turning AI off cancels its jobs and model set-ups.

- **Native engine.** `app/src/main/cpp/stems` builds `libstillwater_stems.so` (see "Native engines" below)
  from vendored BSRoformer.cpp plus ggml (CPU backend, fetched pinned by `FetchContent`) and a
  checkpoint converter. Our changes to the vendored engine (compute only the selected stem, cancellation
  and others) are listed in `cpp/bsroformer/PATCHES.md`, each marked `Stillwater patch` in the source.
  `StemEngine` is the JNI wrapper behind the `StemModel` port; it checks the CPU features first and fails
  with an `IOException` when the device can't run it.
- **Model.** Set up through the shared model manager (`ai/models`, below) as the `ISOLATE_PART` use case;
  its preparation step is the checkpoint conversion.
- **On-device conversion.** MVSep publishes a PyTorch `.ckpt`. `CheckpointConverter` (native, no PyTorch)
  reads its zip and pickle, streams one tensor at a time and writes the `q8_0` GGUF the engine loads, so
  no converted file is hosted anywhere.
- **Separation.** `GgufStemSeparator` implements `PartSeparator` over the engine; `MvsepStems` maps an
  instrument name (with aliases) to one of the 53 stems, and the engine loads only that stem's mask
  estimator (patch 6). `PartIsolator` decodes to mono PCM through the `AudioCodec` port (16-bit, float,
  24-bit or 32-bit decoder output), separates overlapping chunks into a work folder in
  `noBackupFilesDir/part-isolation/` (named for the job, the separator and the model file, so a stopped job
  resumes and a changed model starts afresh), crossfades them and encodes AAC. It checks free space first
  (about 3.5 x the decoded size) and deletes the decoded input once every chunk exists, and each chunk once
  it is crossfaded.
- **Job.** `PartIsolationScheduler` enqueues unique work per recording and instrument (linear back-off
  of a minute) and exposes an `IsolationStatus` (running, waiting or the latest failure with its reason);
  `PartIsolationWorker` runs one job at a time (`OnDeviceJobs.oneAtATime`, shared with transcription, so two
  models never load at once),
  waits while a recording is in progress and, when one starts mid-job, cancels the separation and retries
  later with its work folder kept. It runs as a foreground service (media processing type on API 35+) with
  a determinate notification and hands the result to `LocalLibrary.addPart`, which ingests it through the
  normal pipeline with a `part_of` link to the recording (an `added` marker in the work folder stops a
  rerun after a kill from adding it twice). Failures are logged and returned as the work's `error` output.
  Without a ready model the worker fails with "Set up Isolate a part first".
- **UI.** `ui/isolation/IsolatePartSheet` (entry in the player for this device's ready files,
  suggestions from recent use (`InstrumentHistory`) and `MvsepStems.suggestions`, a **Set up** button
  while the model is missing) and `IsolatePartProgress` (the line under the player, with Cancel or Dismiss).
  "Delete all AI data" also deletes `filesDir/models/` and the instrument history.

Speed and memory on real phones, library loading on each ABI and the notification flow need a device.

### Assistant browser

`ai/browser` exposes eight tools over the `BrowserPage` port. `WebViewBrowserPage` uses Android
System WebView and Mozilla Readability. The shell shows it in place of the centre content (opened
from the header Tools menu, #90, or a chat's **Open browser**) and acknowledges visibility before the
assistant can drive it. The session is available on the chat home, library, player, reader and note,
with a docked chat on wide layouts and a collapsible sheet on phones.

**Browser per sandbox (#25).** Each sandbox has its own AndroidX WebKit profile,
`BrowserSandbox.profileName(id, createdAt)` = `sandbox-<id>-<createdAt>`: the creation time makes a
sandbox recreated under the same id (Default after "Delete all AI data") start clean even if the old
profile couldn't be deleted yet. `BrowserSession` runs at most one page, for one `BrowserSandbox`
(`session.sandbox`). `start(sandbox)` reuses that sandbox's page or ends another sandbox's page first,
then opens a page in the sandbox's profile; `activeFor(sandboxId)` never returns another sandbox's
page. `end()` destroys the WebView and keeps the profile. `forget(sandboxId)` (from
`Sandboxes.delete`, through its `onDeleted` hook) and `forgetAll()` ("Delete all AI data") delete
profiles; a profile still in use is retried on the next start or end, and
`AppContainer.sweepBrowserProfiles()` deletes, at start-up with AI on, profiles of sandboxes that no
longer exist and the per-session `assistant-*` profiles from before #25.

The agent resolves the chat's sandbox for every browser call (`ChatSession` → `Sandboxes.browserSandboxForChat`:
Default for none, null for a deleted sandbox, which refuses the call) and runs the tool inside a
`BrowserCall` coroutine-context element. `BrowserActions` refuses a call without one, so a page is
only ever used for its own sandbox. `AiAgent.currentHost(sandboxId)` reads the host of that sandbox's
page only.

Browser support requires `MULTI_PROFILE`. Without it the browser is refused everywhere: the default
profile is shared with the app's other WebViews, and clearing it on every sandbox switch could still
leave state behind (service workers, HTTP cache) or wipe it under another WebView, so refusing is the
safer fallback. Each sandbox's **Browser** setting says so.

`AiAgent` checks Browse or Interact against the destination for `browser_open` and the committed
host for other tools. Site rules (`ai_site_rules`, keyed by `sandboxId`, `host`, `capability`) apply
only in their sandbox; "Always allow on this site" writes one for the chat's sandbox. They have no
foreign key (Default's row is created lazily), so `SandboxDao.delete` deletes them in the same
transaction. Capability tiers (`ai_approvals`) stay global. A parent Never rule overrides subdomain allowances. Main-frame cross-host
navigation is gated during assistant control. Form POSTs require Take over, so the owner can
submit them directly. Download links are saved in the sandbox (see **Browser downloads (#27)**).

**Browser and Network (#26).** Every `BrowserAction` needs `BROWSER` and `NETWORK`, so with Network Off the
`browser_*` tools aren't offered and a forced call gets the policy's refusal. The owner can't open the browser
for such a sandbox either: `SandboxPolicy.ownerBrowserRefusal(name, settings)` is shown in a snackbar from the
**Browser** tab (`AppShell.openBrowser`) and under the disabled **Open browser** item of the assistant's options
menu. `AppContainer.followBrowserNetwork()` (started in `StillwaterApp.startBackgroundWork`) watches the
sandboxes and calls `BrowserSession.enforceNetwork`, which ends the running page when its sandbox's Network is
now Off.

With Network "Ask each time" the agent asks once per host and session, not per call: `AiAgent.attemptBrowser`
asks (reason `AiAgent.BROWSER_NETWORK_ASK`, `PendingApproval.canAlwaysAllow = true`) unless the host is in
`BrowserSession.networkApproved(sandbox, host)` (hosts the owner allowed in this session, kept per profile and
dropped when that sandbox's session ends or another sandbox's session starts) or the sandbox has a Browse
site exception of Allow (`AiApprovals.siteAllowsBrowse`). Allow once and Always allow record the host with
`approveNetwork`; Always allow also writes the site exception (Browse, plus the action's own capability). The
page's own navigation (links, redirects, back/forward) goes through `BrowserActions.gate`, which reads the
sandbox's Network again from the `BrowserCall` (`BrowserCall.network`): Off is Never, Ask is Ask (the model is
told to request the host with `browser_open`) for a host neither approved in the session nor always allowed,
On is the Browse tier as before. Owner navigation after Take over isn't gated, as before. A host the owner
visited and then handed back still asks before the assistant's first call on it.

**Browser downloads (#27).** A download never enters the library on its own. `WebViewBrowserPage`'s
`DownloadListener` builds a `BrowserDownloadRequest` (URL, user agent, Content-Disposition, MIME type, whether the
owner was in control, the page's allowed host, and a cookie lookup on the sandbox's profile `CookieManager`) and
calls `BrowserPage.onDownload`; `BrowserSession.start` routes it, only while that page runs, to
`AppContainer.browserDownloads.start(sandbox, request)`. `BrowserDownloads`:

- refuses it when the sandbox's Network is Off (read again before every request);
- fetches it with the `DownloadFetcher` port (`OkHttpDownloadFetcher`: GET with the page's user agent; redirects
  followed by hand, at most 5, never HTTPS → HTTP, each hop's host checked before it is requested and sent only
  its own cookies) into a temporary file in `cacheDir/browser-downloads/`, at most the sandbox quota. The owner's
  downloads aren't gated; an assistant download may fetch from the page's host, and from another host only if
  `BrowserActions.gate` says Allow;
- names the file with `BrowserDownloads.fileName` (Content-Disposition `filename*` then `filename`, else the URL's
  last segment, else `download`; only the last segment is kept, reserved and control characters dropped, no
  leading `.`, the MIME type's extension added when there is none, fitted with `SandboxLibraryCopy.fitName`);
- moves it in with `SandboxFiles.copyIn("Downloads", …)` under the sandbox's `SandboxLocks` lock (the fetch itself
  runs without the lock), so the quota applies and a taken name becomes "name (2).ext";
- records a `SandboxActivity.BrowserDownload` (kind `DOWNLOAD`, action `browser_download`, actor `OWNER` or
  `ASSISTANT`, the URL as host and path) and emits `BrowserDownloadEvent`s. `AppShell` shows them as snackbars;
  **Show** on a saved one opens `Screen.Sandbox(id, "Downloads")`, where **Copy to library** is. At most two
  downloads run at once. The assistant's tool result for a download says it is being saved under `Downloads/`
  (`BrowserActions.DOWNLOAD_SAVED`); it can add it to the library with `copy_sandbox_file_to_library`.

Tests: `BrowserDownloadsTest` (fake fetcher), `OkHttpDownloadFetcherTest` (MockWebServer),
`BrowserSessionTest`. The WebView listener, real cookies and a device download need checking on a device.

Browser tool responses label page content as untrusted. The transcript stores tool text and a
screenshot marker. Image bytes stay in the live model request.

## On-device models (`ai/models`)

The model manager every on-device AI feature shares. All of it sits behind the AI master switch: turning
AI off cancels set-ups and model jobs, and "Delete all AI data" deletes `filesDir/models/`.

- **Use cases as data.** `UseCase` lists what the owner can ask for (`ISOLATE_PART`, `SPEAK_TO_ASSISTANT`,
  `TRANSCRIBE_RECORDINGS`, `READ_ALOUD`, `CHAT_ON_DEVICE`, `LIVE_SPEECH`); `available` is false until the app has the
  engine (Settings offers only available ones). `ModelRegistry.defaultFor(useCase)` is each default
  `ModelSpec`: downloads (URL, file name, nullable size and SHA-256, checked when known), a `ModelPreparation`
  (`NONE`: the download is the model; or an engine-specific step such as the BS-RoFormer checkpoint
  conversion, registered as a `ModelPreparer` in `AppContainer`), the installed file name, its `ModelFormat`
  (GGUF or whisper.cpp ggml, checked by header for "Use a file from this device"; `SHERPA_ONNX` models are
  several files and are never offered under "Customise models"), and its licence and source for the
  licences screen. A model of several files has an installed file inside its own folder
  (`sherpa-zipformer-en-20m/tokens.txt`); `ModelStore.delete` removes the whole folder. Defaults come only from public, ungated sources. Use cases with the same
  default model share its installed file.
- **Store and set-up.** `ModelStore` keeps each use case's state (`ModelState`: Missing, Downloading,
  Preparing, Ready or Failed), its tick in Settings, an optional custom file, and Wi-Fi-only (on by
  default), in `filesDir/models/` (app-private: never in the library, peer catalogs or backups).
  `ModelSetupWorker` runs `ModelSetup` (resumable `Range` downloads, free-space check, SHA-256, preparation)
  as unique work per use case. `setUpFirstMessage(useCase)` is the error a feature shows without its model.
- **Pool and choice (#171).** `ModelPool.candidates(job)` lists the models the optimizer may test for an `OptimizerJob`,
  best quality first: spec, the use case it installs under, languages, licence status and free memory needed. The voices'
  order is a placeholder until people have compared them by listening. Only the chat memory figures are rules the app
  applies (`localMemoryRequirement`); the others are estimates. `LIVE_SPEECH` isn't in the pool: it's an English-only
  preview that voice mode uses in place of Whisper when it's installed, while the microphone button still needs Whisper.
  Gemma 4 E4B, Qwen3.5 2B and Whisper large v3 turbo (#175) are candidates only, never defaults; [Model
  licences](model-licences.md#candidates-added-in-175) has the evidence for the order and what wasn't tested.
  `ModelStore.choose(useCase, specId)` saves which one a use case has; `defaultSpec`, `activeSpec`, `defaultFile` and
  `readyFile` follow it, and with nothing saved they return the app's defaults as before. Keep a retired model in the
  pool as `LEFT_OUT`, because a saved choice of a model that's gone from it falls back to the default.
- **Models under test (#171).** `ModelStore.fetchCandidate` runs `ModelSetup` into `filesDir/models/.candidates/<spec id>/`
  (`download/`, then `unfinished/`, renamed to `ready/` when complete), so the models in use don't change. `adopt` renames
  the result into place and chooses it; `discardCandidate` deletes it. An installed model is tested where it is.
  A custom model stays in use whatever is chosen beneath it (`usesCustom`). A file goes only when no other use case has it
  as its model: `delete` keeps a Whisper file that the other speech use case has and marks it removed for this one, and
  `deleteIfUnused` clears a replaced model. "Delete all AI data" removes the choices and the staging folder too.
- **Testing a model (#172).** `AppContainer.modelTester` (`ai/optimize/ProcessModelTester`) runs each test in a new
  process, `:modeltest`, through the unexported bound service `ModelTestService`. A model that crashes, hangs or runs out
  of memory ends only that process: the test returns `ModelTestResult.Failed`, with `crashed` for a death. Cancelling a
  test, a time-out and turning AI off kill the process. `StillwaterApp.onCreate` returns early there, so it has no
  `AppContainer`, database or start-up work. Before a test, the tester waits for the device to cool (`HeatGate`: heat
  forecast, else thermal status, else a fixed rest; at most 5 minutes) and for voice, chat and recording to finish, then
  frees the app's own voice and chat model. `ModelTestRunner` does the work in the test process and
  `ModelTestScoring.kt` holds the scoring. What each test measures is in [Testing](testing.md#model-tests-172).
- **Optimizer (#173).** `DeviceOptimizer` (`AppContainer.optimizer`) implements the `Optimizer` contract in `ai/optimize`.
    - **Choosing.** For each job it tests candidates best first and keeps the first one within `ComfortLimits`, else the one
      with the lowest `totalMs` that works correctly (`SLOW`), else nothing (`OFF`). The smallest Whisper and chat models get
      a quick test first; a larger model is skipped only when its estimate misses the limit more than four times over. Then
      it compares thread counts (`ModelStore.threads`, used wherever an engine is opened) and tests listening, chat and
      reading aloud together, stepping the heaviest down if they fall behind.
    - **Resuming.** `RunRecord` holds only measurements, saved after every test. A restarted run executes the same code and
      takes finished tests from the record. A test that was begun twice without an end (the app died each time) counts as
      failed. `OptimizerFiles` are in `noBackupFilesDir/optimizer/`, each replaced whole.
    - **Switching.** `SetupSwitch` writes a `SwitchJournal` (old setup, new setup, models to adopt and delete) before it
      changes anything. All steps can be repeated, so `recover()` at the app's start completes a switch that was cut short;
      if one can't be completed the old setup is put back. Replaced models are deleted only after that. Undo is the same
      switch the other way. The test ends the "process" at every step of both.
    - **A job that is `OFF`** has its speech setting turned off, so it isn't left with a server. The exception is reading aloud with
      Android's own voice, which stays (`KEPT_ANDROID`, owner's decision 2026-12-23): the app's voices are English only. Chat connections stay.
    - **Background.** `OptimizerWorker` is a dataSync foreground job. Android 15+ allows those 6 hours in 24 in the
      background; WorkManager then stops the job and queues it again, and the run resumes. While it waits for a network
      the job ends and a constrained one takes over. Turning AI off stops the run and deletes its record and downloads;
      "Delete all AI data" also deletes the last result and its undo.
    - **Not done.** Conversation length isn't tuned: `LOCAL_CONTEXT_TOKENS` is one constant for the engine, the message and
      tool budgets and the connection row.
- **Jobs.** `OnDeviceJobs` holds the rules every model job follows: one at a time in the process
  (`oneAtATime`), `gate()` (stop with AI off, wait while recording or more urgent model work runs),
  `runUnlessRecording` and the work-folder rule (only the app's own cancel deletes it; a system stop resumes).
- **Priorities (#95).** `OnDeviceScheduler` (`AppContainer.onDeviceScheduler`) ranks model work by `JobPriority`:
  `VOICE` (sherpa-onnx live recognition, whisper.cpp questions in the chat, Kokoro read-aloud sessions), then
  `CHAT` (`LocalChatModel.use`), then `BACKGROUND` (transcription and part isolation workers). Interactive work
  never waits: it holds a lease (`hold`) while it runs. Background workers watch
  `AppContainer.backgroundJobsMustWait()` (recording, or any voice or chat lease) in `gate()` and
  `runUnlessRecording`, so they retry with their work folder kept instead of loading a second large model next
  to a conversation. Voice work runs on `voiceDispatcher`: a small pool whose threads call
  `Process.setThreadPriority(-4)` (`THREAD_PRIORITY_DISPLAY`) on start, ahead of the chat model's ordinary
  threads but behind rendering and audio playback; whisper.cpp, Kokoro and sherpa-onnx start their worker
  threads from the calling thread, which passes the nice value on. The chat model isn't paused while voice
  runs (in voice mode they work together); it just gets less CPU. Measure the effect with the on-device model
  benchmark ([Testing](testing.md#on-device-model-benchmark-95)).
- **UI.** `ui/settings/AiModelsSection` ("What do you want to use it for?", "Customise models ›") and
  Settings → About → **Open-source licences** (`ui/settings/LicencesSection`, engines plus every model in
  the registry, with the use cases it can serve).

## Native engines (`app/src/main/cpp`)

One top-level `CMakeLists.txt` adds one subdirectory per engine, and each engine is its own JNI library
with its own pinned ggml, linked statically with hidden symbols (`-fvisibility=hidden`,
`--exclude-libs,ALL`): only `Java_*` entry points are exported, so engines that pin different ggml
revisions never clash. Always Release (`-DCMAKE_BUILD_TYPE=Release`), `c++_static`, NDK 30.0.16248370,
CMake 3.31.6; the ABIs (arm64-v8a, armeabi-v7a, x86_64) come from the APK splits. ggml is CPU-only, without
OpenMP or host-specific code. x86_64 is built for the ABI's SSE4.2; the arm64 builds are in the table.

| Directory | Library | Engine | arm64 builds |
|---|---|---|---|
| `stems/` (sources in `bsroformer/`, `convert/`, `jni/`) | `libstillwater_stems.so` | BSRoformer.cpp + checkpoint converter on ggml pinned by `FetchContent` | ARMv8.2-A with dot product |
| `whisper/` | `libstillwater_whisper.so` | whisper.cpp `v1.9.6` with the ggml it bundles | ARMv8.2-A with dot product |
| `kokoro/` | `libstillwater_kokoro.so` | TTS.cpp with its older ggml fork, changed by `android-kokoro.patch` | baseline, `_dotprod` |
| `llama/` | `libstillwater_llama.so` | llama.cpp with the ggml it bundles | baseline, `_dotprod`, `_i8mm` |
| `cpu/` | `libstillwater_cpu.so` | none: reports the processor's features | baseline |

- **Stems and whisper** have one arm64 build. Each checks for dot product before any ggml code runs and
  reports that the device isn't supported without it.
- **Kokoro and llama** also run on arm64 processors without dot product. Each has a build for the plain ABI
  and faster ones beside it (`libstillwater_llama_i8mm.so` and so on) with the same JNI entry points.
  `loadEngine` (`ai/EngineLibrary.kt`) loads exactly one: the best build whose instructions
  `libstillwater_cpu.so` reports, or the next one down to the baseline if a library doesn't load. Only
  ggml's `ggml-cpu` library is compiled again for a faster build; the rest is linked from the baseline build.
- **Kokoro has no i8mm build.** Its older ggml can write past a result when threads get an odd number of
  rows with those kernels. SVE and SME aren't used by any engine.

whisper.cpp is an `ExternalProject` (its own CMake run with the same toolchain, ABI and platform),
because its bundled ggml defines the same target names as the stems engine's ggml; only its static
`whisper`, `ggml`, `ggml-base` and `ggml-cpu` libraries are built and linked into the JNI library. Kokoro
and llama are built the same way.

## Speech to text (`ai/speech`, whisper.cpp)

- **Model files.** Whisper base and small use the public, revision-pinned Hugging Face GGML downloads.
  Setup verifies the published byte count and SHA-256 before installing a default model.
- **Engine.** `WhisperEngine` (JNI) implements the `SpeechToText` port: `open(model, threads)`,
  `transcribe(pcm16kMono, language, prompt)` returning `TranscriptSegment`s (start and end in ms, text) with
  whisper's own context carried between calls on one engine, a sticky `cancel()` (whisper's abort callback)
  and `close()`. Language `null` means auto-detect. `AppContainer.speechEngines` opens it with a use case's
  ready model, or throws `ModelNotReadyException`; tests swap in a fake engine. The JVM tests can't load the
  native library, so recognition itself is checked only on a device.
- **Speak to the assistant.** `SpeechBackend.ON_DEVICE` ("On this device") selects local speech to text. `AiSpeech.listen` records with
  `recordSpeech()` (16 kHz mono WAV), and `OnDeviceSpeech` converts it to floats and transcribes it with the
  `SPEAK_TO_ASSISTANT` model (loaded per question, freed afterwards; cancelling the chat cancels the engine).
  Without the model it raises an `AiProviderException` pointing to Settings → AI.
- **Transcribe recordings.** `TranscriptionScheduler` enqueues unique work per recording;
  `TranscriptionWorker` follows the `OnDeviceJobs` rules, opens the `TRANSCRIBE_RECORDINGS` model and runs
  `RecordingTranscriber`: decode through the shared `audio.AudioCodec` port to 16 kHz mono in a work folder in
  `noBackupFilesDir/transcription/` (named for the recording and the model file), then 30 s chunks (a short
  tail joins the one before; silent chunks are skipped), each saved as `seg-<i>.tsv` with times from the
  start of the recording, so a stopped job resumes after the last finished chunk (primed with the text
  before it). `TranscriptNote.markdown` turns the segments into "‹title› — transcript" with `[mm:ss]`
  (`[h:mm:ss]` from an hour) timestamps, and `LocalLibrary.addTranscript` ingests it through the pipeline as
  a Markdown note linked `transcript_of` the recording (`VersionDao.observeRecordings` lists it under the
  recording with the parts). `ui/transcription/TranscribeSheet` is the player entry (**Transcribe…**, AI on
  only) and the progress line under the player.

## Speech recognition backends (`ai/speech/asr`, #72)

One interface over every speech recognition engine, so the benchmark and voice mode pick one by id
instead of branching on engines.

- **Interface.** `SpeechRecognitionBackend.recognize(audio: Flow<FloatArray>, language)` takes 16 kHz mono
  chunks and returns a `Flow<AsrEvent>`: `Partial` (the best guess so far) and one or more `Final`s, then
  completes; hearing nothing completes with no final, a failure is an `AsrException`. `AsrCapabilities` says
  whether partials stream and whether the backend keeps audio on the phone (`offline`).
  `unavailableReason()` says why it can't run now. `AppContainer.asrBackends` lists them.
- **Android** (`AndroidSpeechBackend`, ids `android` and `android-on-device`). `SpeechRecognizer` (the default
  service, or `createOnDeviceSpeechRecognizer` on Android 12+ with `EXTRA_PREFER_OFFLINE`), fed through
  `EXTRA_AUDIO_SOURCE` as 16-bit PCM over a pipe (Android 13+), so it hears the same clip as the other
  backends. The default service is never assumed to be offline or to keep listening after a pause; errors keep
  their reason (`androidErrorName`: network, language not downloaded, busy, …).
- **Whisper** (`WhisperBackend`, `whisper`). The existing `SpeechEngines`/`SpeechToText` with the
  `SPEAK_TO_ASSISTANT` model: it collects the whole utterance and emits one final (no partials).
- **sherpa-onnx streaming** (`SherpaStreamingBackend`, `sherpa`). Decodes each chunk as it arrives through the
  `StreamingDecoder` port (`SherpaOnnxDecoder` in the app, fakes in tests): partials while audio arrives, a
  final at each endpoint (pause), 0.3 s of silence and a final flush at the end. The engine is the sherpa-onnx
  2.0.4 release AAR (with its own ONNX Runtime), fetched from the GitHub release through an ivy repository in
  `settings.gradle.kts` with its SHA-256 pinned in `app/build.gradle.kts` (`verifySherpaOnnx` runs before
  every build). Only `libsherpa-onnx-jni.so` and `libonnxruntime.so` are packaged.
- **Live speech model.** `UseCase.LIVE_SPEECH` downloads the sherpa-onnx `asr-models` release
  `sherpa-onnx-streaming-zipformer-en-20M-2023-02-17.tar.bz2` (128 MB, size and SHA-256 pinned).
  `ModelPreparation.SHERPA_ARCHIVE` (`SherpaArchive`, commons-compress) keeps only the int8 encoder, decoder,
  joiner, `tokens.txt` and the test clips (about 44 MB), renamed to `encoder.int8.onnx` …, in a staging folder
  that is renamed into place when complete. English only; trained on LibriSpeech.
- **Benchmark.** `AsrBenchmark` feeds a clip in 100 ms chunks at real-time pace and records, per run: time to
  the first result, time from the end of the audio to the last final, partial count, word error rate against
  the clip's reference (`wordErrorRate`), this process's CPU time, the backend's offline claim and whether the
  phone had a network. `report` writes a Markdown table and a mean per backend. See
  [Testing](testing.md#speech-recognition-benchmark-72) for running it on a phone.

## File versions

The `file_versions` table stores local version metadata and parent pointers. A PDF ink version
adds an immutable `versions/<id>.ink` overlay. The reader renders the unchanged PDF and its
selected chain of overlays in order. Ink format 2 records erasures as references to ancestor
strokes, so a child can hide a stroke without editing a saved ancestor.

`file_hashes` records SHA-256 roots. Version listings join on that hash while keeping peer
metadata in `remote_file_versions`. The reader streams required peer layers into memory.
Peer catalogs serve local versions only. The reader pins its initial version selection when
opening and autosaves drafts after two idle minutes, when leaving, or when going into the
background.

A Markdown note's version (`MARKDOWN_TEXT`) stores the note's whole text at `versions/<id>.md`,
so a version needs no ancestors to be shown. `LocalVersions.notes` and `PeerVersions.notes` expose
them as `NoteVersions`. Peers serve a version's payload of either kind from the same route
(`/api/v1/files/{id}/versions/{versionId}/ink`); older apps skip version kinds they don't know.
`NoteViewModel` never writes the original: an edit is saved as a new version on top of the one
shown. The note screen reads the original into memory (at most 1 MB), including a peer's note, so
viewing never stores a copy. Web pictures go through Coil only when the owner allows them.

The print adapter flattens the selected branch through `PrintedPdfDocument`. It renders one
bitmap per page and recycles it before requesting the next. `TakeRecorder` uses the Android
microphone through a `Recorder` port (see [Recording](#recording)).

### Recording

`recording/` holds one microphone session per install, started from **Reader options → Record
audio…** (`ui/reader/RecordingControls.kt`: `RecordOptionsDialog`, `StopRecordingAction`,
`RecordingIndicator`, `RecordingsDialog`). `TakeRecorder.start` takes any `LocalFile`, and the take is
linked `recording_of` that file; the reader is the only entry point today (local PDFs). Nothing in it touches
the database schema.

- **Profiles and sources (#26).** `RecordingQuality` (`STANDARD`, `HIGH`, remembered by
  `RecordingPrefs`) maps through `RecordingProfiles.candidates` to AAC profiles (sample rate,
  channels, bitrate), filtered by what the chosen `InputDevice` reports. `RecordingProfiles.attempts`
  orders the configurations to try: each profile on `AudioSource.UNPROCESSED` first when
  `PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED` is `"true"`, then `MIC`, then the same on the default
  input. `TakeRecorder.startTake` tries them until `Recorder.start(out, config)` succeeds and
  tells the person recording when it fell back.
- **Inputs.** `InputDevices` (`AndroidInputDevices`: `AudioManager.getDevices(GET_DEVICES_INPUTS)` plus an
  `AudioDeviceCallback` flow) lists built-in, USB and wired inputs. A device is remembered by `key`
  (type, name, address), not by its id, which changes on every plug-in. `setPreferredDevice` is used on
  API 28+ only; below that the list is hidden. While a take runs on a chosen device, `InputSelection.change`
  detects its removal and the person recording is told; the platform reroutes the recording.
- **Level meter (#27).** `LevelMath` (peak, RMS, dB position, clip threshold -0.1 dBFS) and `MeterState`
  (current, average, peak hold, latched clip flag, advice) are pure. During a take the meter polls
  `Recorder.peak()` (`MediaRecorder.getMaxAmplitude`: peak only, so the "average" is a smoothed peak). The
  **Sound check** (`SoundCheck`) reads an `AudioRecord` behind the `LevelInput` port and computes peak and
  RMS from the samples. It stops when a take starts; the two never share the microphone. There is no gain
  control: Android has no API for it, and USB interfaces have their own knob.
- **Crash safety (#30).** The recorder writes **ADTS** (`OutputFormat.AAC_ADTS`) to
  `noBackupFilesDir/recordings-in-progress/<id>.aac`. `TakeStore.begin` writes `<id>.take` (a `Properties`
  marker: `fileId` and `fileTitle` of the linked file, folder, start time; markers with the older
  `scoreId`/`scoreTitle` keys are still read) first. `Adts` scans the stream and trims a torn last
  frame. On stop, `TakeIngest` wraps the stream into an M4A with `AacRemuxer` (`MediaExtractor` +
  `MediaMuxer`, no re-encode) in the normal recording staging area, ingests it with the `recording_of`
  link, and only then removes the take's files. `RecordingRecovery` runs from
  `StillwaterApp.startBackgroundWork`: every marker (and any `.aac` without one) goes through the same
  `TakeIngest`. A missing or corrupt marker can still yield an unlinked recording. Read or
  staging failures preserve the source audio for another launch. A stable library ID derived from
  the take ID makes admission and its file link idempotent. Existing queued files retain their
  staging input for the normal startup ingest recovery.
- **Background recording (Stillwater #25).** `RecordingPrefs.keepRunning` (Settings › Library & playback › Recording, default off) decides.
  When on, the Record action (foreground, from the dialog) calls `RecordingService.start`, a foreground service of type
  `microphone` (`FOREGROUND_SERVICE_MICROPHONE`), then `TakeRecorder.start(..., background = true)`. The recorder stays the
  process-wide owner of the take (so the reader only observes it and leaving the reader doesn't stop it); the service keeps
  the process alive and renders `BackgroundRecordingSession` (pure state machine over `TakeRecorder.state`/`busy`):
  `RecordingNotification.content` gives the title and elapsed time, **Stop** calls the same `TakeRecorder.stop`, and the
  service ends only when `busy` is false, i.e. after ingest, so crash-recovery markers are removed by `TakeIngest` as before.
  `StopRecordingAction` stops on `ON_STOP`/dispose only for non-`background` takes. If notifications are off or the start is
  refused, the take is foreground-only. The service is `START_NOT_STICKY`: if it is killed, `RecordingRecovery` picks the take
  up at next launch. It holds audio focus (`GAIN_TRANSIENT_MAY_DUCK`); a loss marks the notification "may be silent" and never
  stops the take. Tests: `BackgroundRecordingTest`, `RecordingServiceTest`.
- **Limits.** A stream with only a torn frame is reported as empty. `Preflight` estimates free
  space as three copies of a 90-minute take and warns below 20% battery
  while not charging; it never blocks. Lossless (WAV/FLAC) recording is not implemented.
- **Tests.** `LevelsTest`, `SoundCheckTest`, `RecordingProfilesTest`, `AdtsAndPreflightTest`,
  `RecordingRecoveryTest` and `TakeRecorderTest` use fakes for `Recorder`, `LevelInput`, `InputDevices` and
  `AudioFinalizer`. Real levels, USB microphones, `MediaExtractor`/`MediaMuxer` on ADTS and process death
  need a device.

Backup format 1 carries local version rows, their original ink bytes, and recording links.
Peer metadata is refreshed from peers. The backup includes ink layers even when copies of
original files are excluded.



### Images

- **Images** (`ui/image/ImageViewerScreen`): JPEG/PNG/WebP/GIF/BMP on this device open in-app (`Screen.Image`),
  decoded upright by their EXIF orientation and scaled to at most 2000 px on the long edge (`decodeUprightPhoto`,
  `ui/image/UprightPhoto.kt`, tested in `UprightPhotoTest`).

## Interop with other apps (share, receive, save a copy)

All of it is user-initiated and goes through the existing seams; no peer or database changes.

- **Receive** (`ui/IncomingShare.kt`): `MainActivity` has intent filters for `ACTION_SEND` (specific types plus `*/*`),
  `ACTION_SEND_MULTIPLE` and `ACTION_VIEW` (`application/pdf` content URIs).
  `IncomingShare.parse(intent)` is pure and returns `Text` (the existing link flow; text with an
  `EXTRA_TEXT` always wins over a stream) or `Files(uris)`. `IncomingShare.pick` reads `OpenableColumns`
  names and sizes. `AppViewModel.addSharedFiles` calls `addFiles(keepInPlace = false)`: a copy through the one
  `IngestPipeline`, because the grant on a received URI is temporary. PDFs then get the usual role question.
- **Share** (`ui/ShareFiles.kt`): `AppViewModel.shareSelected` takes `LibrarySource.shareTarget` for each file
  (FileProvider `content://` URIs, with `externalType` deciding the MIME type, so MusicXML is
  `application/vnd.recordare.musicxml+xml`) and emits `UiEvent.Share`. `ShareFiles.intent` builds `ACTION_SEND` or
  `ACTION_SEND_MULTIPLE` with `EXTRA_STREAM`, `ClipData` and `FLAG_GRANT_READ_URI_PERMISSION`; the activity wraps it in
  `Intent.createChooser`. Recordings (`recording_of` links, `READY` only) are never added silently: `SharePrompt`
  asks first. Only `ThisDevice` can share; a peer's files must be downloaded first (locked decision 2).
- **Save a copy**: `UiEvent.SaveCopy` launches `CreateDocumentOfType` (`ACTION_CREATE_DOCUMENT` with the file's own
  type and name); `AppViewModel.saveCopyTo` copies the bytes on `Dispatchers.IO` through the `ContentIo` port.
- Receivers see the stored file name (`<id>.<ext>`) from the FileProvider, not the title; the extension is
  preserved. The FileProvider paths (`res/xml/file_paths.xml`) are unchanged.

MusicXML (`.musicxml`, `.mxl`) is an ordinary `FileKind.OTHER` file: it is listed in the library and opened with
**Open with** in another app; `externalType` still gives it its MusicXML media type so notation apps are offered.

## UI

- **`StillwaterRoot`** picks a layout from the window width class:
    - Expanded: rail + sidebar + content.
    - Medium: rail + folder chips.
    - Compact: drawer + top bar.
- **One sidebar** (#149, #152, #159): `AppRail` (`ui/shell/AppSidebar.kt`) is the only navigation rail: Chat, this
  device (`LOCAL_FILES`) and peers, the sandbox tiles (`SandboxTile`) and **New sandbox**, then Downloads and the
  one global Settings at the foot. `sidebarMode(widthClass)` puts it at the screen's edge (`PERMANENT`, medium and
  expanded) or in the phone's `SidebarDrawer` (`DRAWER`, compact), which the chat (beside the session list) and
  the library (beside the folders) both use. `SandboxSidebar` is now only the selected sandbox's session list; the
  rail is passed in as a slot. The rail and `ChatPanel` share one `ChatViewModel` (`rememberChatViewModel`), so the
  selected sandbox is the chat's (`sidebarSandboxId`, persisted as `lastSandboxId`); the chat drawer's open state
  is a `rememberSaveable` in `StillwaterRoot`, so it survives rotation, folding and recreation. `RailHooks` let
  each host react (close a drawer, open the chat's sidebar after picking a sandbox from the library). Tests:
  `UnifiedSidebarUiTest`, with the reusable `ShellWidth` qualifiers in `app/src/test/.../ui/ShellWidths.kt`.
- Navigation is a small back stack in `AppViewModel` (Chat, Library, Player, Reader, Note, Image, Settings,
  Downloads, Storage, the sandbox screens). Its root is the home screen (#89): `Screen.Chat` while
  `aiSettings.enabled`, otherwise `Screen.Library`. `canGoBack` (stack size > 1) enables the shell's
  `BackHandler`, so Back on the home screen leaves the app. Turning AI on puts `Chat` under the current stack;
  turning it off drops `Chat` and the sandbox screens and makes `Library` the root again. Shares, opened files
  and source picks (`selectSource`, `handleSharedText`, `addSharedFiles`) reset to `libraryStack()` =
  `[Chat, Library]` or `[Library]`; `openLibrary()` and `goHome()` are the Tools menu's Files and the
  rail's Chat button (and, on phones and medium widths, the library's sparkle: see below). The stack itself isn't saved across process death: the app restarts on the home screen.
- The chat home (`HomeChat` in `AppShell`) is `ChatPanel` with `onFocus`/`onDismiss` null (no full-screen or
  close buttons) and the Tools menu (and on phones Settings) as header `actions`. It shares the activity-scoped
  `ChatViewModel` with the companion panel. The open chat is reopened from `AiSettings.lastChatId`
  (`ChatViewModel.select` stores it, `selectRecent` prefers it); drafts live in the view model's
  `SavedStateHandle` (`draft`/`setDraft`) as well as the composer's `rememberSaveable`, so they follow the chat
  between home and panel and survive process death. The home is wrapped in its own `SaveableStateHolder` and
  isn't composed while the app is locked, which keeps its scroll and draft for after unlocking. With AI off
  nothing of the chat is composed, so no AI request or model load can start from the home screen.
- **Header Tools menu (#90).** `ui/shell/ShellTools.kt`: `ShellTool` (FILES, BROWSER) and the pure
  `shellTools(aiEnabled, current, browserSupported, browserRefusal, browserOpen, browserSandbox)`, which lists
  Files always and Browser only with AI on, disabled with the reason when `browser.supported()` is false
  (`BrowserActions.UNSUPPORTED`) or `SandboxPolicy.ownerBrowserRefusal` refuses the last-picked sandbox (an open
  session can always be shown again, as the old tab could). `ToolsMenuButton` is a 48dp `IconButton` ("Tools",
  "Expanded"/"Collapsed" state) over an `SwMenu`; the current screen's row is `selected`. It hides itself when
  the menu would hold only the current screen, so with AI off nothing shows. `StillwaterRoot` builds the list
  and passes the button as a slot to `HomeChat`, `LibraryPane` (wide) and `CompactLibrary`; selecting Files
  calls `openLibrary()`, Browser starts the owner session (`openBrowser(lastSandboxId)`) or shows the open
  one. The browser replaces the centre content where it can host (`browserHost`: chat home, library, player,
  reader, note); `BrowserPane`'s **Hide browser** (`onHide`) and Back hide it and keep the session. Player,
  reader and note have no Tools button: their companion chat's **Open browser** and the assistant's reveal
  show the browser there. To add a tool (phone control, #64; its settings live in Settings → AI → Phone control for now), add a `ShellTool` case, its rule in
  `shellTools` and its action in `StillwaterRoot`'s `openTool`.
- **The library's sparkle (#90).** With AI on, the library's chat button docks the companion chat on
  Expanded widths (side by side with the files); on Compact and Medium, where it would be a sheet over the
  files showing the same file-less chat as the home, it calls `goHome()` instead. Player, reader and note
  keep the companion chat, which is about their file.
- **One file browser (#151).** `ui/files/` is the shared browser for every place that lists files.
  `FileBrowserModel.kt` is pure: `FileSourceKind` (LIBRARY, PEER, SANDBOX), `FileCapabilities` (what a source
  allows: `library(aiOn)`, `PEER`, `sandbox(copyToLibrary)`; `readOnly` when nothing can change), and
  `FileBrowserSource` (kind, name, capabilities, peer `online`, worktree `scope`) whose `label` is the
  always-visible storage context ("This device · Library", "<peer> · streamed · read-only" / "· offline",
  "Sandbox: <name> · files"); `FileBrowserNav` builds breadcrumbs (`sandboxCrumbs(path)`, `libraryCrumbs`),
  `parent`, and `arrange(entries, EntrySort, query)` (folders first; name, largest or type; name filter).
  `FileBrowser.kt` draws `FileBrowserFrame` (tag `file-browser`): `StorageContextBar` (tag
  `file-browser-context`, read as "Storage: <label>", with the worktree note under it), `Breadcrumbs`, the
  subtitle, `FileSearchField` (inline from 560dp, a search button below that), the source's actions, a
  `controls` slot and the content; plus `EntrySortControls` and `FileEntryRow`, whose ⋮ only lists the
  source's capabilities. Mounts: `LibraryPane` (wide and compact, this device or a peer: the FAB, folder
  chips, selection-bar actions, favourites filter and **All devices** come from the capabilities; the
  compact app bar keeps the search), `SandboxFolderScreen` (the file manager's `Screen.Sandbox`, with a Back
  button and `AppViewModel.openSandboxFolder` for crumbs, which pops back to that folder's screen when it is
  in the stack) and the chat workspace's Standard and Code **Files** (`ProjectWorkspace.SandboxFiles` →
  `SandboxFolderScreen(showBack = false)`, crumbs set the saved path). Each mount shows one source's rows:
  library cards come from that source's `LibrarySource`, sandbox entries from `SandboxFiles`, and
  cross-device search stays `SearchGroup`s (locked decision 4). Tests: `FileBrowserModelTest`,
  `FileBrowserUiTest`; renders `phone-sandbox-files`, `foldable-sandbox-files`.
- Sorting and filtering are a pure `ListOptions.apply(cards)` shared by all sources; multi-select
  state and bulk actions live in `AppViewModel`.
- Cross-device search combines each source's own `videos(All, query)` flow into
  `SearchGroup`s, one per device, never merged.
- Picture-in-picture: `PipController` (CompositionLocal) connects the player screen and `MainActivity`.
- App lock: `AppLock` (pure timing policy) + `LockScreen` overlay using `BiometricPrompt` with
  `BIOMETRIC_WEAK | DEVICE_CREDENTIAL`; `MainActivity` is a `FragmentActivity` for the prompt.
- Colours come from the selected `SwPalette` (`ui/theme/Palettes.kt`), provided through a
  CompositionLocal. `Sw.*` tokens read it, and `ThemeStore` persists the choice.
- `PlayerViewModel` owns the `ExoPlayer`, so playback survives rotation.
- The theme (`ui/theme/Theme.kt`) defines layered surfaces (rail < sidebar < content < card <
  elevated) and a single teal accent.
  Spacing, corner, border and size tokens and the compact shared controls (`SwSelect`, `SwSegmented`,
  `SwCard`, `SwToggleRow`) are described in [Design system](design-system.md).

## Read aloud (`ai/speech`, TTS.cpp and sherpa-onnx)

Kokoro uses TTS.cpp at `c04c77a` and its pinned ggml fork in `libstillwater_kokoro.so`.
CMake builds it separately with the CPU backend and excludes eSpeak. The Android patch fixes
upstream resource ownership, allocates graphs for the current sentence, and supports speed
through predicted phoneme durations. The default model is the ungated Kokoro 82M Q8 GGUF
with its built-in English phonemizer. The registry pins its revision, size and SHA-256.

`OnDeviceReadAloud` holds at most one voice model. It synthesizes sentence-sized chunks and releases the
`AudioTrack` when playback stops; the model stays loaded for a while (see "One engine at a time" below).
Cancellation signals ggml to stop the current synthesis graph before freeing the runner. Markdown read aloud parses the displayed version
locally and skips link destinations and fenced code.

### On-device voice models (#163)

`OnDeviceVoices` lists the models to choose from. Kokoro is `UseCase.READ_ALOUD`; the others are use cases with
`extraVoice = true`, so `ModelStore` can hold several at once, and they are offered under Speech rather than in the
list of uses. They run through `SherpaVoiceEngine` on the bundled sherpa-onnx AAR (2.0.4, `OfflineTts`).
`SpeechSettings.onDeviceVoice` holds an `OnDeviceVoice.key`: a plain Kokoro voice id, or `<use case id>/<voice>`.
`onDeviceVoices` remembers the last voice of each model.

- **Installing.** `ModelPreparation.SHERPA_VOICE` (`SherpaVoiceArchive`) keeps a release's top-level files and adds
  the extra downloads. sherpa-onnx 2 no longer includes eSpeak, so the releases' `espeak-ng-data` is skipped, and
  KittenTTS and Piper get `lexicon-en-us.txt` and the `english_tn.fst` text rules instead. Everything is pinned by
  size and SHA-256.
- **Unknown words.** sherpa-onnx skips a word the lexicon doesn't have, without an error. `SpokenWords` rewrites such
  words before synthesis: split into known words, else spelled out.
- **One engine at a time.** `OnDeviceReadAloud` opens the engine the voice names and never tries another model.
  `stopCurrent()` ends the read in progress when the model is changed, deleted, tested or compared.
  sherpa-onnx can only be stopped between chunks of audio, so its engine is closed when the current one ends.
- **Kept loaded (#169).** After a read the engine stays for `RELEASE_GRACE_MS` (60 s: a turn of a conversation),
  so the next read of the same model doesn't load it again. Before each read the `files` check refuses with AI off or
  the model not set up, and a changed file loads afresh. It is closed first for another model; by `releaseNow` when
  AI is turned off, when Android is short of memory (`StillwaterApp.onTrimMemory`, `isShortOfMemory`), before
  `ModelStore` deletes or replaces its files (`onFilesChanging`), and when the chat model's memory guard would
  otherwise refuse (`ensureMemoryAfterFreeing`). A read in progress isn't interrupted by those except for AI off;
  its engine is closed when it ends. An engine stopped or failed while synthesizing is closed, never reused (both
  engines' stop flags are sticky).
- **Pocket TTS** speaks in the voice of a reference clip: Alba McKenna's from Kyutai's voice collection (CC BY 4.0),
  pinned to a revision. The clips in the sherpa-onnx release state no licence and aren't installed. There is no way to
  supply another clip, so the app can't clone a voice. It ignores the speed setting.
- **Licences.** KittenTTS is Apache-2.0, Supertonic 3 is OpenRAIL-M (use restrictions), Pocket TTS is CC BY 4.0 and
  Piper's Kristin is trained from scratch on public domain LibriVox recordings. Several other Piper voices start from
  the Lessac data, which has its own research licence. The licence of `lexicon-en-us.txt` isn't stated where it is
  published. Phonon isn't offered.
- **Measuring.** `OnDeviceReadAloud.measure` closes a kept engine, times a cold load, the first sentence cold and warm and the whole sample,
  and samples memory and CPU through `DeviceProbe`. `DeviceBenchmarkActivity` uses the chosen voice, which covers
  reading aloud while the chat model writes.

### Streaming read-aloud

Chat speech goes through `AiSpeech.speakStream(text: Flow<String>, …)`, where each emission is the whole
reply so far (`liveReplyText` follows the chat's messages after the prompt until the turn ends;
`speak(text)` is the one-emission case). `SpeechChunker` (`StreamingSpeech.kt`) turns the growing text into
speakable chunks: complete lines and sentence ends only (not `3.5`, `e.g.`, `Dr.`, list markers), a
partial line only up to a point where its Markdown is complete, fenced code skipped, link targets, URLs,
emphasis, headings, table pipes and HTML dropped, a line end becoming a pause. The first chunk may end at
a clause so speech starts quickly; later chunks group the sentences already in, up to 220 characters.
`speakPipelined` maps chunks through the provider's synthesis and a rendezvous buffer to `play`, so
chunk N plays while N+1 is synthesised and nothing further is prepared. Cancelling the caller cancels both
sides: Kokoro's graph stops, the `AudioTrack`/`MediaPlayer`/TTS engine are released.

### Text-to-speech providers (#73)

Speech output is pluggable and independent of the chat model. `TtsProvider` (`TtsProvider.kt`) is one engine:
its `backend` (the `SpeechSettings.output` choice it serves), `onDevice` (true only if text and audio never
leave the phone), `voices()`, `selectedVoice`/`withVoice` (each provider keeps its own voice field in
`SpeechSettings`) and `speak(chunks, settings, connection, onPlaying)`, which owns synthesis and playback.
`AiSpeech.tts` (`TtsProviders`) holds one provider per backend:

| Backend | Provider | Voice setting | Synthesis / playback |
| --- | --- | --- | --- |
| `ANDROID` | `AndroidTtsProvider` (`AndroidTts.kt`) | `androidVoice` (engine voice name, null = default) | one `TextToSpeech` for the read, `setVoice` + `setSpeechRate` |
| `SERVER` | `ServerTtsProvider` | `voice` (typed; `listsVoices` is false) | `/audio/speech` per chunk (`speed` sent only when not 1), `MediaPlayer` |
| `ON_DEVICE` | `OnDeviceTtsProvider` | `onDeviceVoice` (an `OnDeviceVoice.key`: model and voice) | `OnDeviceReadAloud.speakStream`, `AudioTrack` |
| `ELEVENLABS` | `ElevenLabsTtsProvider` (`ElevenLabsTts.kt`) | `elevenLabsVoice` (voice id) + `elevenLabsModel` | `POST /v1/text-to-speech/{voice}` per chunk (MP3 44.1 kHz/128 kbps), `MediaPlayer` |

`SpeechSettings.speechRate` (stored as `speech_rate`, kept in 0.5–2 by `clampSpeechRate`) applies to every
provider. `AiSpeech.speakStream` refuses Off-device speech for an on-device-only sandbox twice: the
backend rule in `OnDeviceOnly.speechRefusal`, then the provider's `onDevice` flag, so a provider added later
fails closed. Providers never fall back to another one, so nothing paid or cloud-based is used unless chosen.
A new provider adds a `SpeechBackend` entry with `listens = false`, implements `TtsProvider` and is passed to
`AiSpeech` (`extraTts`), as ElevenLabs is. Settings → AI → Speech lists Android's
installed voices (`androidVoiceChoices`: phone language first, offline before online, uninstalled hidden).
Tests use fake engines and `TtsProviderTest`; real voices, rates and audio need a device.

**ElevenLabs (#103).** `AppContainer.elevenLabs` is passed to `AiSpeech` as `extraTts`. Its key is not a chat
connection: `ElevenLabsKey` keeps it as `AiKeyStore` ciphertext (associated data `speech:elevenlabs`) in the
`ai_elevenlabs` preferences, and forgets it on **Remove key**, **Reset keys** (`AiSettingsViewModel.onKeysReset`)
and **Delete all AI data** (`deleteLocalAiData`); a key the reset key set can't decrypt is dropped with a
"enter it again" message. Every request checks the AI master switch first and sends the key only as `xi-api-key`.
Voices come from `GET /v2/voices` (up to 5 pages of 100); **Settings** shows this period's character use from
`GET /v1/user/subscription` when the key may read it. Speed is `voice_settings.speed`, clamped to ElevenLabs'
0.7–1.2 (`elevenLabsSpeed`) and sent only when not 1. Error replies become short messages by status
(`elevenLabsError`: `invalid_api_key`, `quota_exceeded`, 404, 422, 429); the reply body is never shown or logged.
`onDevice` is false, so on-device-only sandboxes refuse it. Each sentence is a separate request rather than
ElevenLabs' streaming endpoint, so playback is pipelined like the server provider. `ElevenLabsTtsTest` covers
it against `MockWebServer`; real voices and playback need a device and a key.

### Voice mode

**Voice calls outlive the chat screen (#93).** `AppContainer.voiceCalls` (`VoiceCalls`) holds the one call under
way: `ChatSpeechControls` launches voice mode in `VoiceCalls.scope` (the app scope on the main thread) instead of
its own composition scope and registers it with `begin`; its `finally` calls `finished`. A chat screen opened later
picks the call up from `VoiceCalls.active` when the chat matches. The shell (`AssistantStrip`, `stripTarget`) shows
the call and the most urgent live task (`mostUrgent`: waiting for approval first) while the chat isn't visible,
and ends the call on `ON_STOP` and when the app locks; `AiSettings.onDisabled` ends it too. Background voice is not
in scope here.

`VoiceConversation` (`ai/speech`) owns the continuous conversation (#67). Listening and replying run as two
coroutines side by side, so the user can keep talking while the agent thinks, runs tools or speaks:

- **Ears** (`VoiceEars`, `VoiceEars.kt`) listen until cancelled and emit `VoiceInput`: `Partial` (live
  transcript, shown as `heard`), `Transcribing`, and `Utterance`. `StreamingEars` feeds one open microphone
  (`microphoneAudio`: `AudioRecord` with `VOICE_COMMUNICATION`, plus `AcousticEchoCanceler` and
  `NoiseSuppressor` where available, 100 ms chunks) into a streaming `SpeechRecognitionBackend` (sherpa-onnx);
  each endpoint ends an utterance without closing the microphone, and push to talk ends the recognizer's input
  so it finishes the utterance, then a new recognition starts on the same channel. `UtteranceEars` loops over
  `AiSpeech.listen` (Android services, audio server, Whisper). `chooseVoiceEars` picks streaming only when
  speech to text is `ON_DEVICE` and `UseCase.LIVE_SPEECH` is set up.
- **Duplex:** `StreamingEars.fullDuplex` is true, so the microphone stays on while the reply plays;
  `UtteranceEars` is half duplex (no echo cancellation), so `VoiceConversation` cancels its `hear()` while the
  reply is audible (from the first `onPlaying` to the end of `speak`). Either way `hear()` is cancelled while
  `approvalPending` is true, so nothing said can race an approval card.
- **Echo guard:** with full duplex ears, a partial or utterance that arrives while speaking (or within
  `ECHO_TAIL_MS` after) and whose words are mostly words of the reply (`isLikelyEcho`, 75 %) is dropped.
- **Turns:** utterances go into `queued`. The turn loop waits for a non-empty queue (and for no pending
  approval), sends everything queued joined by spaces through `ask`, and speaks the streamed reply with
  `speakStream`. Utterances that arrive meanwhile never cancel the turn (`ChatSession.send` refuses while busy
  anyway); they are sent together as the next turn once the reply, its tools and its speech are done.
- **Stop speaking vs stop work (#68):** the reply's `speak` runs in its own child job (`voice`) of the turn.
  `stopSpeaking()` sets `speechStopped` and cancels only that job; the turn then collects the rest of the reply
  text quietly (`ask`'s flow is re-collected; it ends when the chat's turn finishes), so the agent, its tools
  and approvals carry on and the queue is sent when it is done. `speechStopped` resets at the next turn.
  `stopTask()` cancels the turn's coroutine and calls `stopReply` (the chat's Stop); the queue is kept.
- **Barge-in:** with full duplex ears, while the reply plays a non-echo partial that is a stop phrase or has
  `BARGE_IN_WORDS` (2) words, or any non-echo utterance, calls `stopSpeaking()`. While a turn runs, an utterance
  that `isStopSpeakingCommand` ("stop", "be quiet", "that's enough", with fillers like "okay"/"please") only
  silences and is not queued. No voice phrase calls `stopTask()`.
- It ends with an `AiProviderException` when `aiEnabled` turns false (the request is also cancelled by
  `AiClient`), and with the ears' error if the microphone or recognizer fails.

All ports are plain lambdas or interfaces, so `VoiceConversationTest` and `VoiceEarsTest` drive it with fakes.
The chat panel's `ChatSpeechControls` builds it from the chat's connection and the speech settings and shows
`VoiceModeBar` (phase, live transcript, what waits to be sent, **Stop speaking** while speaking, **Stop task**
while a turn runs). Scheduling ASR, TTS and the LLM on the device is #95.

### Voice waveform

`SpeechLevels` (owned by `AppContainer`, exposed as `AiSpeech.levels`) holds two `StateFlow<Float>` levels,
`input` and `output`, 0..1. `audioLevel` (pure, `SpeechLevels.kt`) is the RMS of a buffer in dBFS mapped
linearly from -50 dB. Sources: `recordSpeech` measures each 20 ms `AudioRecord` read; Android recognition
maps `onRmsChanged`; the on-device voices' `playSpeechPcm` measures the 50 ms of samples at the `AudioTrack` play head;
Android TTS measures `onAudioAvailable` PCM (slightly ahead of what is heard); the server's `MediaPlayer`
uses a `Visualizer` on its session when microphone permission is granted, else no level. Each source resets
to 0 when it stops. `ui/ai/VoiceWaveform` draws seven bars from `waveformBars(mode, level, phase,
reducedMotion)` (pure): `LISTENING` (`Sw.Accent`) and `SPEAKING` (`Sw.Text`) follow the level with a small
ripple, `WAITING` (`Sw.TextMuted`) is a slow wave; with animations off (`rememberReducedMotion`) there is
no ripple or idle motion. The canvas's content description is the mode ("Listening", "Speaking",
"Thinking"). It is used by dictation, reading aloud and `VoiceModeBar`.

## Local chat (llama.cpp)

The on-device connection type uses the normal provider, chat history and approval interfaces.
`LocalModelProvider` passes requests through a JNI port backed by llama.cpp v1.1.0. The engine uses
the model's Jinja template, streams parsed reply text and uses the upstream parser for tool calls.
The on-device model gets the same tools as a cloud model (#21): whatever the chat's sandbox, the approval
tiers and the connection's **Can use tools** switch allow, including sandbox files and Python, library
writes, copies, browser tools and plugins (not `browser_screenshot`, since it can't see images).
`LocalModelProvider` passes them to llama.cpp as Chat Completions `tools` JSON; the model's Jinja
template renders them in its own format and the upstream parser (and its lazy grammar) reads the calls.
Calls to tools the request didn't offer are dropped, and `AiAgent` checks each call again. A model whose
template has no tool support (`supports_tool_calls` false, e.g. some imported GGUFs) gets a plain text
prompt and no tools.

Tool schemas are large for a 4,096-token context, so `LocalToolSchemas.fit` estimates the `tools` JSON
at four characters per token (Kotlin has no tokenizer for the model) and, above
`LOCAL_TOOL_BUDGET_TOKENS` (1,024, a quarter of the context), sends every tool in compact form: the
name, the first sentence of the description (at most 80 characters) and the parameters' names, types,
enum values and `required` list, without parameter descriptions, limits or nested object shapes. Nothing
is dropped: which tools are offered stays the sandbox's decision. Measured by `SandboxMatrixTest` on the
real registry (estimates, before the template's own wrapping):

| Tools offered | Count | Full | Compact |
|---|---|---|---|
| Library read only (`search_library`, `open_library_file`) | 2 | about 150, sent in full | — |
| Every built-in tool a text-only model can get | 25 | about 2,300 | about 1,600 |
| The same plus the test's 12 plugins | 37 | about 2,900 | about 2,100 |

With the whole set the compact list takes about 40 % of the context. The engine reports the real prompt
size (`AiEvent.InputUsage`), which the chat's context meter shows; check it, and how well the models
call tools from the compact list, on a device (#22).

Small models call tools less reliably, so every reply's calls go through `ToolCallAttempts` (#22)
before the agent sees them:

1. **Calls written as text.** When the template's parser found no call, a reply that is nothing but
   calls written as JSON (`{"name": …, "arguments": …}`, an array of them, `<tool_call>` tags or a
   code fence) is read by `TextToolCalls`. While tools are offered, `LeadingCallHoldback` holds back
   the start of a reply that could be such a call (it begins with `{`, `[`, `<tool_call>` or
   ```` ``` ````), so raw JSON isn't shown; prose streams as before.
2. **Validation.** `ToolCallValidator` checks each call against the tool's full schema (not the
   compact one the model saw): unknown tool, arguments that aren't a JSON object, a missing
   required argument, wrong type (`string`, `integer`, `number`, `boolean`, `array`, `object`),
   a value outside `enum`, `minItems`/`maxItems`, array items and nested objects, and unknown
   arguments where the schema has `"additionalProperties": false`. A blank or double-encoded
   (JSON string) argument object is unwrapped; an optional argument sent as `null` is accepted.
   Other keywords are left to the tool, which still checks its own arguments.
3. **Retry.** If any call is invalid, nothing runs: the request is sent again with the model's
   reply (as text, since a template may refuse malformed `tool_calls`) and a short user-role
   correction listing each problem, each named tool's arguments
   (`search_library {"query": string (required), …}`) and the expected format. At most
   `LOCAL_TOOL_RETRIES` (2) times, and not after Stop. After that the valid calls go on and the
   invalid ones are dropped with a one-line note in the reply. Calls to tools the request didn't
   offer are invalid too, so they are corrected rather than silently dropped.

Only the first try streams. A retry's text is held and shown once at the end, only if nothing was
shown yet or the retry answered in text instead of calling a tool. Each try reports its prompt size,
so the context meter shows the last one. The correction wording, and whether retries help each
model, are measured on a phone with the tool-call benchmark (see [Testing](testing.md)); no
results are recorded yet.

### Fitting chats into the local context (#23)

Before each reply `LocalModelProvider` runs the request through `LocalContextBudget.fit` (pure, in
`ai/provider/LocalContextBudget.kt`). The budget for the messages is `localMessageBudget(tools)`: the
4,096-token context minus the 768-token reply (`LOCAL_REPLY_TOKENS`, matching `kReplyTokens` in the JNI
code), a 128-token template margin and the (possibly compact) tools. With every built-in tool compact
that leaves the conversation roughly 800 to 1,400 tokens; with no tools 3,200.

- **Counting.** Kotlin has no tokenizer for the model and the engine has no counting port yet, so
  `ConservativeTokenCounter` (behind the `TokenCounter` interface) over-counts: one token per 3.5 ASCII
  characters and one per other character, plus 8 per message for the template. The engine still refuses
  a prompt that is really too long ("The local chat context is full"). A native token count could
  replace the estimate behind the same interface.
- **Shortening.** The system message is capped at 40 % of the budget and any other message at 30 %; the
  latest turn (newest user message and the tool rounds after it) is halved further until it fits.
  `shortenText` keeps about three quarters from the start and a quarter from the end, with a
  `[… N characters cut to fit the on-device model's context …]` marker, and never splits a surrogate pair.
- **Turns.** Messages are grouped into turns that start at a user message, so an assistant's tool calls
  are never separated from their results and the kept part starts with a user message (some templates
  require it). The latest turn always stays; earlier turns stay newest first while they fit.
- **Summaries.** Older turns go to a `TurnSummariser`. `EngineSummariser` asks the loaded model itself (no
  tools, at most 120 words) inside the same `LocalChatModel.use`, so Stop also stops it, and a stopped
  summary is never cached. The summary is appended to the system message after `SUMMARY_HEADER`. When a
  summary is needed the cut leaves about a third of the room free (`REFILL_SHARE_PERCENT`), and later
  replies first look for a cached summary of a prefix that still fits, so the summary isn't rewritten
  every turn. `LocalSummaryCache` (an in-memory LRU of 32, keyed by a SHA-256 of the messages, held by
  `AppContainer.localChatSummaries` and cleared by the AI switch) also lets a new summary start from the
  longest already-summarised prefix. If summarising fails or returns nothing, the older turns are dropped
  and the system message says how many were left out.
- **Telling the owner.** What was cut is a `ContextCut`, sent as `AiEvent.Fitted` before the reply,
  forwarded by `AiAgent` as `AgentEvent.ContextFitted` and held by `ChatSession.contextCut` (reset for
  every request round). `ChatPanel` shows it with `ContextCutNotice` above the message box. Only the
  request is fitted: the stored chat, exports and server connections still get every message in full.

The CPU context is limited to 4,096 tokens and a reply to 768 tokens; each reply gets a fresh
context and processes the whole conversation again. `LocalChatModel` keeps one model loaded between
replies (so tool rounds and follow-ups don't reload it) and frees it 15 seconds after the chat panel
closes or the app goes to the background, at once when AI is turned off, and when the model file
changes. Stop (or cancelling the request) sets an abort flag that ends model loading, prompt
processing and generation. Before loading, the memory guard compares available RAM with the file
size plus working memory and refuses with a message that names both. The JNI library calls back
through `LlamaEvents.emit`, which `proguard-rules.pro` keeps.

The device's total RAM selects the default chat model: Gemma from 8 GB phones (about 7 GB
reported), else Qwen, because Gemma needs about 4.1 GB free. Google's Gemma 4 E2B QAT model
(3,349,516,256 bytes) and the compact Qwen3.5 0.8B model (532,517,120 bytes) are Apache-2.0.
We verified both pinned URLs with anonymous byte-range requests. They are installed through
the same app-private model store as the speech models.

## App updates

About checks the public GitHub Releases API on demand. `ReleaseCatalog` filters drafts and optional
prereleases, compares versions, and selects an asset for the device's ABI using the release
workflow's filename convention. `AppUpdates` fetches the selected APK and its SHA-256 through
fixed repository URLs. It bounds the response sizes and removes partial downloads on failure
or cancellation. Before the APK reaches the installer's dedicated FileProvider directory, Android's
package parser must report the expected package name, version and signing certificates. Store-installed apps and devices
with installation restrictions use their own update path. Android owns the final install and consent.

### Creating a sandbox with its settings (#157)

`Sandboxes.create(name, NewSandboxConfig)` writes the sandbox's settings, `Runs on` target and default model in the
same insert as the row, so a new sandbox is never visible half-configured. `NewSandboxDialog` (`ui/ai`) is the only
create UI (sidebar **+**, a chat's **New sandbox…**, Settings → AI → Sandboxes). Its **Options** show
`SandboxSettingFields` (`ui/settings/SandboxesSection.kt`), the same composable the sandbox settings dialog uses, so
the two can't drift: add a setting there once. The create form keeps its choices in a `NewSandboxConfig` saved across
rotation; the edit form writes each change straight to the saved sandbox.
