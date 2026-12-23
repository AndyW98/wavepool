# Design decisions

## Locked decisions

These need explicit sign-off from the owner before they change.

1. **Peers come only from an allowlist.**
    - Discovery is automatic (mDNS), but only installs added in Settings become sources.
    - No anonymous LAN browsing, and no per-session pairing.
2. **Streaming is the default for anything remote.**
    - Browsing or viewing a peer's file never copies it.
    - **Download to this device** is explicit and per item.
    - The same rule will apply to a future server source.
3. **Each install serves its own library over LAN HTTP.**
    - That's the whole P2P mechanism: no relaying, WebRTC or cloud.

## Other decisions

| Decision | Why |
|---|---|
| Room is the source of truth; files follow it | Fast queries for browsing and search. Folders can be renamed without touching files. |
| Local and remote rows in separate tables (`local_files` vs `remote_files`) | Makes it structurally impossible to mix them into one list. |
| One ingestion pipeline; the only branch is the acquirer | Links, files and peer downloads behave identically downstream. |
| App-specific storage as the library root | No storage permission needed. Paths are relative, so a user-chosen root (SAF) can be added later. |
| Serve and discover only while the app is in the foreground | No always-on service or notification. A trade-off: a device must be open to be streamed from. |
| No authentication on the LAN endpoint | One person's devices on a trusted home network. Cleartext HTTP is enabled for that. |
| Manual DI (`AppContainer`) instead of Hilt | Small graph, less build machinery. |
| Current toolchain (AGP 9, compileSdk 37) | Current AndroidX releases require it. |
| yt-dlp (via youtubedl-android) for pasted links | The same engine MeTube uses, covering thousands of sites. The cost is about 50 MB of native runtime per ABI, so APKs are split per ABI. Users can update yt-dlp in Settings. |
| Background sharing is opt-in | Locked decision 3 unchanged (each install serves its own library); this only keeps serving when the app isn't open. Off by default because of battery cost; visible notification. Approved by the owner. |
| Peer PDFs are viewed from a temporary copy | `PdfRenderer` needs a local file; the copy lives in the cache, is deleted when the reader closes, and is never added to the library. Clarifies locked decision 2. Approved by the owner. |
| A peer's other files are download-only | Handing a LAN URL to another app, or caching the bytes, would bend locked decision 2. It can be downloaded (explicitly, per item), and the downloaded copy can then be opened with **Open with**. |
| Tapping a file never opens another app | Catch-all apps (file managers, terminals) register for every type, so handing files out automatically kept picking the wrong app. Tapping opens Wave Pool's own view; another app is always an explicit **Open with** (Android's chooser). |
| Watched folders add videos and PDFs only | So upgrading doesn't flood libraries with `.srt`, `.nfo` and `.jpg` files that sit next to videos. No setting for it. |
| Subscriptions apply to pasted links only | Locked decision 2 unchanged: nothing from peers (or a future server) is ever copied automatically. Approved by the owner. |
| Cross-device search is grouped per device | Keeps "never mix local and remote rows into one unified list". Approved by the owner. |
| App lock uses the system credential | No PIN of our own to store or forget; requires a device screen lock. |
| Built-in page scanner as a fallback | Finds files, HLS/DASH streams, embeds and images on pages yt-dlp doesn't recognise, in the preview and on download. |
| A hidden WebView for pages built by scripts (Iteration 17; replaces "no headless browser") | The owner asked for more robust scraping, and a plain read can't see these pages. It runs only when nothing else was found or on **Look more closely**, because it is slower and runs the page's scripts. Its profile is separate and deleted after each use. |
| yt-dlp updates itself daily (unmetered networks) | The bundled copy ages quickly and sites change often; MeTube always runs a current yt-dlp. |
| Agent harnesses may run on a user-managed remote host | Iteration 10 (#78). The owner signed off on this exception to the server-offload non-goal on 2026-12-19. It covers only agent harness execution on the owner's own desktop or homelab, over authenticated, encrypted transport with explicit pairing. Library files are still never served from or copied to a server. |
| Other people may install and use the app | Decided by the owner on 2026-12-22 (#167). Each phone still belongs to one person: no accounts, cloud sync or multi-user features. Updates must keep people's data and settings. |
| The optimizer adapts to the device it runs on | Decided by the owner on 2026-12-22 (#167). It is never tuned for a specific device: no phone names, no phone-specific settings. |

## AI assistant

- **Use a small provider interface.** The OpenAI-compatible implementation reuses OkHttp and
  kotlinx.serialization, with `okhttp-sse` for streaming. Additional provider types can implement
  the same interface. The agent and its approval policy stay in Wave Pool.
- **Use public libraries for encryption and Markdown.** Tink encrypts API keys with a
  Keystore-backed keyset. The multiplatform Markdown renderer formats streamed replies in Compose
  and renders Markdown notes; its Coil 3 module loads a note's web pictures.
- **Markdown notes save edits as versions, not over the file.** A note's versions hold its whole
  text (notes are small), so a version shows without its ancestors. Web pictures stay off unless
  the owner allows them per note or in Settings. There are no preview tables for notes: cards
  show an MD badge, which avoided a schema change.
- **Keep AI optional and local to this install.** AI starts off. The configured endpoint receives
  conversation input and any attached context when the owner sends it. AI tables and key material
  stay outside the backup format and peer catalog.
- **Use Android System WebView for visible browser use.** AndroidX WebKit provides isolated
  profiles through the already installed engine. Bundling GeckoView would add another engine
  and increase APK size. Mozilla Readability extracts article text from the visible page.
- **Give each sandbox its own browser profile (#25).** Sign-ins and storage stay separate from
  other sandboxes and from the Python sandbox. Each session still starts clean, as the owner chose:
  the profile is deleted when the page ends (whether sign-ins should last within a sandbox is an
  open question in #28). Site exceptions belong to a sandbox
  too; the Browse and Interact tiers stay global. Offer browser use only on WebViews with
  multi-profile support: without it the browser is refused rather than sharing, or repeatedly
  clearing, the default profile.
- **Keep web use visible and owner-controlled.** Replace DuckDuckGo HTML scraping with a browser
  the owner can watch and take over. The owner handles robot checks. Downloads use the approved
  queue action.

## File versions

- **Keep the original and version layers separate.** Each save adds an immutable overlay with
  one parent. Erasures belong to the new overlay. Branches can share a parent.
- **Use content hashes for version roots.** An identical PDF shares its version tree across
  devices, even when library IDs and file names differ. The reader resolves the default
  version once per open.
- **Use Android print and Jetpack Ink.** Jetpack Ink handles stroke input and serialization.
  Android handles print destinations, including saving to PDF.
- Branch merging and audio editing are deferred.


## Non-goals (for now)

- Web or desktop clients.
- Accounts, cloud sync, or multi-user features.
- Server / Docker offload of the library (deferred; the `LibrarySource` seam is ready for it). Agent harness execution on a user-managed host is the signed-off exception (see above).
- Circumventing DRM.
