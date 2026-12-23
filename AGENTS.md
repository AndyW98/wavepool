# AGENTS.md

Guidance for AI coding agents (and humans) working on **Wave Pool**: a private AI file manager for
Android that other people may install and use; each phone belongs to one person. It keeps a file library
(videos, PDFs, notes and other files), streams between the owner's own devices over the LAN, and has an
optional AI assistant with an in-app browser, on-device models (speech, chat, part isolation) and a
sandboxed Python workspace.
Full docs: `docs/` (published to GitHub Pages). Architecture: `docs/developer/architecture.md`.

> **Product direction:** [docs/DESIGN.md](docs/DESIGN.md) is a short product note. The roadmap lives in the
> GitHub milestones M0–M5 and open product decisions in issue #28. Wave Pool started as a fork of
> Stillwater v2.12.1; Stillwater's music-first design contract no longer applies. Existing security,
> data-integrity and platform constraints remain binding; surface conflicts rather than silently
> overriding them. Do not treat unapproved mockups or assistant proposals as requirements.
>
> **Names in code:** the Kotlin package (`app.stillwater`), class names such as `StillwaterApp` and
> `StillwaterDatabase`, native library names (`libstillwater_*.so`) and on-disk format names still say
> Stillwater. That's deliberate; don't rename them piecemeal. The application id is `app.wavepool`
> and user-visible text says Wave Pool.

## Locked decisions: do not change without the owner's explicit sign-off

1. **Peers come only from an allowlist.** Discovery is automatic (mDNS `_wavepool._tcp`), but only
   install ids added in Settings become sources. No anonymous LAN browsing, no per-session pairing.
2. **Streaming is the default for anything remote.** Viewing or browsing a peer's file never
   copies it. **Download to this device** is explicit and per item (or an explicit multi-select).
   Never add automatic copying from peers (or a future server). Subscriptions apply to pasted links only.
3. **Each install serves its own library** read-only over LAN HTTP. No relaying, WebRTC or cloud.
4. **Local and remote rows never share a list.** Separate tables (`local_files` vs
   `remote_files`), queries scoped per peer; cross-device search is grouped per device.

## Scope boundary

Android only. **Do not** add (without sign-off): web/desktop clients, accounts or cloud sync,
multi-user features, server/Docker offload or server configuration UI. The `LibrarySource` seam is
where a future server source would plug in. Exception signed off by the owner (2026-12-19, issue #78): agent harnesses may run on a
user-managed desktop/homelab execution host over authenticated, encrypted transport with explicit pairing. When unsure whether something is in scope, ask.

AI features are owner-approved (originally in Stillwater's
[issue #6](https://github.com/AndyW98/stillwater/issues/6)). Keep all AI
entry points and requests behind the master switch. The switch defaults to off.

## Where things live

```
app/src/main/java/app/stillwater/
  AppContainer.kt     manual DI graph (no Hilt)       StillwaterApp / MainActivity
  core/model          Origin, StorageMode, Provenance, IngestStatus, FileKind (VIDEO|PDF|MARKDOWN|OTHER), MediaLocation
  ingest              the ONE ingestion pipeline (link paste, file pick, peer download, restore);
                      per-kind probers (VideoProber, PdfProber, OtherProber); PageScanningExtractor finds videos and images on
                      pages (LinkResolver, HtmlTags; PageLoader port + WebViewPageLoader for pages built by scripts, #178)
  extract             LinkExtractor port + yt-dlp implementation (youtubedl-android)
  storage             on-disk layout (DB is the source of truth; files follow it)
  data/db, data/local Room (schema in app/schemas/), LocalLibrary facade, IngestWorker
  source              LibrarySource seam: LocalLibrarySource, RemotePeerSource, SourceRegistry;
                      open() returns an OpenTarget (Video | Pdf | External | DownloadOnly)
  peer                protocol, Ktor LAN server, NSD discovery, PeerManager, SharingService
  ai                  AI settings, encrypted keys, provider, action approvals and chat persistence
  ai/browser          BrowserPage port, a WebView profile and site rules per sandbox (BrowserSandbox), per-site policy
  ai/sandbox          sandboxes: SandboxEntity/SandboxDao (ai_sandboxes), Sandboxes (folders in filesDir/sandboxes/,
                      Default sandbox seeded from the old Python switches, legacy workspace migration), SandboxPolicy
                      (the one sandbox check on every tool call, wired in AiAgent; unknown tools fail closed), SandboxActivityLog
                      (ai_sandbox_activity: per-sandbox log, recorded in AiAgent, redacted there); settings UI in
                      ui/settings/SandboxesSection; ai/workspace keeps files in the sandbox folder
  ai/worktree         parallel tasks' Git worktrees (#84): WorktreeEntity/WorktreeDao (ai_worktrees, schema v29),
                      Worktrees manager, GitRunner/ProcessGitRunner port and WorktreeRules path/branch checks;
                      folders are <sandbox>/.worktrees/<chatId> (hidden, inside the sandbox; not a security
                      boundary). ChatSession resolves a chat's worktree folder for native tools; UI panel is
                      ui/ai/WorktreesPanel.kt (mounted in Code mode's Tasks tab by #91)
  ai/diff             read-only changed-files diff viewer (#104): ChangedFile/GitStatus, GitStatusParser for
                      porcelain v2/v1 -z, DiffParser (unified/combined/binary/large, side-by-side pairing), Diffs
                      (on the phone, or on the chat's host through ai/harness/opencode/OpenCodeGit, #164); UI panel ui/ai/ChangedFilesPanel.kt in Code mode's Changes tab
  ai/harness          harness adapters and execution hosts (#74): HarnessAdapter/HarnessSession/HarnessEvent, ExecutionHost
                      + HostCapabilities, HarnessRegistry.resolve (fail closed), HarnessApprovalGate/HarnessRun (approvals
                      through SandboxPolicy, resume cursor); NativeWavepoolHarness on AndroidExecutionHost is the default;
                      opencode/ (OpenCode over HTTP, #75), remote/PinnedTls (#78), ExecutionHosts + HarnessStore
                      (ai_hosts, ai_harness_sessions); ChatSession.replyThroughHarness runs external chats (#128);
                      termux/ (Set up Termux, #77: TermuxBridge runs only the fixed TermuxScripts via RUN_COMMAND)
  ai/terminal         owner's own terminal (#105, #153): TerminalBackend; LocalShellTerminalBackend (the phone shell, sh in
                      the sandbox or worktree folder) and HostShellTerminalBackend (a PTY over OpenCode's WebSocket on
                      Termux or a paired computer), Terminals (one session per sandbox and chat/user), TerminalAccess
                      (which shell per host), pure TerminalScreenModel/TerminalTextFilter; independent of harnesses,
                      tools and approvals; UI panel ui/ai/TerminalPanel.kt in Code mode's Terminal tab
  ai/phone            phone control (#86): PhoneScreen port + ScreenRead/ScreenNode, ScreenOutline (redacted text outline),
                      PhoneReadScreenAction (phone_read_screen), PhoneDenylist, PhoneControl (grants, indicator, kill switch),
                      PhoneControlService (opt-in AccessibilityService, reads on demand); grant per sandbox (PhoneControlGrant)
  ai/connect          one-click cloud connections: CloudProvider presets (key pages, model preference), OpenRouter PKCE sign-in
  ai/models           on-device model manager: UseCase + ModelRegistry (default model per use case, licence),
                      ModelStore (filesDir/models/), ModelSetupWorker, OnDeviceJobs (one at a time, gate)
  ai/optimize         one-tap optimizer (#177): DeviceOptimizer chooses and sets up the best models for the device it runs on
                      (#173; candidates in ai/models/ModelPool); model tests (#172) run in the process :modeltest
                      (ProcessModelTester, ModelTestService, ModelTestRunner), where StillwaterApp builds no AppContainer
  ai/speech           speech in the chat (AiSpeech, SpeechBackend incl. ON_DEVICE); WhisperEngine (JNI),
                      KokoroEngine and SherpaVoiceEngine (read aloud; models in OnDeviceVoices), RecordingTranscriber + TranscriptionWorker (transcript_of notes)
  ai/provider         HTTP and local text providers, including LlamaEngine (JNI)
  audio               shared Android codec port, PCM utilities and streaming resampling
  versions            Local and peer version metadata, content hashes and PDF ink layers
  recording           Reader microphone sessions and the MediaRecorder port
  isolation           "Isolate a part": CheckpointConverter, StemEngine (JNI), PartIsolator + PartIsolationWorker
  playback downloads subscriptions watch backup lock
  ui                  Compose: theme (Palettes), shell, library, player, reader (PDF), note (Markdown), settings,
                      downloads, storage, isolation, transcription
app/src/main/cpp      native engines, one JNI library each with its own static ggml (hidden symbols, JNI-only
                      exports); top-level CMakeLists.txt adds stems/ (libstillwater_stems.so: BSRoformer.cpp,
                      vendored + patched in bsroformer/PATCHES.md, + checkpoint converter) and whisper/
                      (libstillwater_whisper.so), kokoro/ (libstillwater_kokoro.so), and llama/
                      (libstillwater_llama.so) as separate ExternalProjects; kokoro and llama also have
                      faster arm64 builds, chosen by ai/EngineLibrary.kt from cpu/ (libstillwater_cpu.so); NDK 30.0.16248370 + CMake 3.31.6
app/src/test/         JVM + Robolectric tests (testing/TestLibrary.kt is the shared fixture)
docs/                 MkDocs Material site        scripts/  release + screenshot scripts
```

## Commands

```sh
./gradlew :app:testDebugUnitTest          # all tests (JVM + Robolectric, no device needed)
./gradlew :app:lintDebug                  # must report no errors
./gradlew :app:assembleDebug              # per-ABI APKs in app/build/outputs/apk/debug/
./gradlew :app:koverHtmlReportDebug       # coverage
./scripts/render-screens.sh               # regenerate docs screenshots (retries a known flake)
pip install -r docs/requirements.txt && mkdocs build --strict
```

Toolchain: AGP 9.5 (built-in Kotlin, no `kotlin-android` plugin), Gradle 9.9, Kotlin 2.4,
compileSdk 37.2 (`release(37) { minorApiLevel = 2 }`), minSdk 26, JDK 17+.

## Conventions

- **Commits: Conventional Commits.** Releases are computed from them (semantic-release):
  `feat:` = minor, `fix:`/`perf:` = patch, `!`/`BREAKING CHANGE:` = major; `docs/refactor/test/build/ci/chore`
  don't release. Write user-facing subjects (`feat: add tags`, `fix(player): keep position on rotate`).
  Squash-merged PR titles must follow the same format (checked in CI).
- **Never edit `CHANGELOG.md` or `app/version.properties` by hand.** The release workflow owns them.
- **Database changes:** bump `StillwaterDatabase.version`, add an `AutoMigration(from, to)`, commit the
  new `app/schemas/.../<n>.json`, and bump `MigrationTest.LATEST`.
- **Updates must keep people's data and settings.** Other people install Wave Pool, so an update never loses or
  resets what they already have. Bump `PeerProtocol.VERSION` on breaking changes to the peer protocol.
- **The optimizer adapts to the device it runs on** and is never tuned for a specific device: no phone names and
  no phone-specific settings.
- **Every ingest goes through `IngestPipeline`.** The only per-origin branch is the `MediaAcquirer`.
- UI colours come from `Sw.*` tokens (current `SwPalette`), never hard-coded theme colours.
- Long-running actions use `ProgressButton` (progress fills the button), not a separate bar or spinner.
- Read `StateFlow`s in Compose with `collectAsStateWithLifecycle()`, not `.value` (lint error).
- Add tests with every behaviour change; prefer pure logic + Robolectric over device tests.

## Gotchas (all hit before)

- Compose `combine`/comparators: don't mix `Long` and `Int` (e.g. `?: -1` vs `?: -1L`); it crashes at runtime.
- `StateFlow` won't re-emit an equal value: waiters on a count that dips and rebounds can miss it
  (see `DownloadGate`).
- Suspending DB writes inside a cancelled coroutine are skipped: use `withContext(NonCancellable)`.
- WorkManager unique work uses `KEEP`, so a running download resumed after restart is never cancelled.
- Robolectric native graphics (`ShellRenderTest`) can't share a JVM with other tests or run under the
  Kover agent; it's opt-in (`-Pstillwater.render=true`) and occasionally aborts on start-up, so
  use `scripts/render-screens.sh`.
- Robolectric tests boot `testing/QuietTestApp` (set in `src/test/resources/robolectric.properties`):
  test WorkManager first, no background start-up work. Starting the real app's background jobs in
  tests raced WorkManager's initialisation and failed intermittently on CI runners.
- Migration 8→9 (`MIGRATION_8_9`) is hand-written, not an `AutoMigration`: it moves video columns
  into `video_details`. Don't "simplify" it to an auto-migration; `MigrationTest` covers it.
- Jetpack Ink needs its native library. Use `InkStore<S>` with fake stroke values in JVM tests.
  Check real stylus input and rendering on an Android device.
- Robolectric can't run the real `PdfRenderer`: test PDF code through the `PdfPages` port with a
  fake; real rendering needs a device.
- `app/src/debug` assets include the Room schemas (for `MigrationTestHelper`); release builds don't.
- Robolectric can't render real WebView pages: test browser behavior through `BrowserPage` and
  `WebProfiles` fakes. Check real pages and profile isolation on an Android device.
- Store API keys only through `AiKeyStore`. Test key storage with the injected ports on Robolectric.
- yt-dlp runs only on Android; test extraction through the `LinkExtractor` port with fixtures in
  `app/src/test/resources/ytdlp/`.
- The JVM tests can't load the native engines (`libstillwater_stems.so`, `libstillwater_whisper.so`): test
  through the `StemModel`/`PartSeparator` and `SpeechToText` ports (`AppContainer.speechEngines`) with fakes.
  Recognition and separation themselves need a device.

## Releasing

Push to `main` → `.github/workflows/release.yml` runs tests, then semantic-release builds signed APKs
(`scripts/build-release.sh`), updates `CHANGELOG.md`, tags `vX.Y.Z` and publishes a GitHub Release.
Requires the signing secrets described in `docs/developer/releasing.md`.
