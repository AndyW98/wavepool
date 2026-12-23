# Testing

All tests are JVM unit tests under `app/src/test/`. Tests that need Android APIs (Room,
`ContentResolver`, Compose rendering) run on **Robolectric**, so no emulator or device is needed.

```sh
./gradlew :app:testDebugUnitTest
```

Run a single class or test:

```sh
./gradlew :app:testDebugUnitTest --tests 'app.stillwater.peer.PeerManagerTest'
./gradlew :app:testDebugUnitTest --tests '*IngestPipelineTest.*retry*'
```

## What's covered

| Area | Tests | Highlights |
|---|---|---|
| Ingestion | `IngestPipelineTest`, `NormalizerAndMediaTypesTest`, `LinkResolverTest`, `HttpLinkAcquirerTest`, `OtherProberTest`, `ContentUriAcquirerTest`, `PdfProberTest`, `FileDetailsTest` | Links and files share one pipeline. Copy vs. reference. Title priority. Failures clean up partial files. `og:video` pages. HTTP errors. Streams, player-script URLs, embeds and widgets in pages; manifests never saved as files. The prober is chosen by kind: PDFs get a page count and first-page thumbnail, other files neither; an unreadable PDF fails the item. Direct PDF links download; web pages never do. |
| Link extraction | `YtDlpJsonTest`, `QualityTest`, `SmartLinkAcquirerTest`, `PageScanningExtractorTest`, `YtDlpUpdatePolicyTest` | Parsing real yt-dlp output (fixtures in `src/test/resources/ytdlp/`). Relative thumbnails. Playlists. Quality caps offered only for real stream heights. Format selectors validated against yt-dlp. Routing between direct, yt-dlp and the fallback parser. Site thumbnails. Progress throttling. Streaming playlists routed to yt-dlp. Page scanning: one video, several, a lone embed, yt-dlp errors kept, stream fallback on download. Daily update policy. |
| Themes | `ThemeStoreTest` | Persistence, unknown-id fallback, unique palette ids. |
| Storage | `LibraryStorageTest` | Folder layout, moves, extension sanitizing, path-escape guard. |
| Database & library | `LocalLibraryTest`, `MigrationTest` | Folder filters and search (wildcards matched literally). Moving files with rows. Deleting never touches referenced files. Unique folder names. Migration v1 → latest keeps data; v8 → v9 moves every row into `local_files` + `video_details` with tags, positions and peer catalogs intact; v27 → v28 binds chats without a sandbox to Default and keeps every other chat's sandbox. |
| Sources | `LocalLibrarySourceTest`, `PeerStreamingIntegrationTest` | Playback URIs. A real server on a socket, with browse, range-request stream and explicit download. **Viewing never creates a local copy.** Offline peers list nothing. |
| Peers | `PeerManagerTest`, `LibraryServerTest`, `ByteRangeTest`, `LocalServedLibraryTest` | **Only allowlisted devices become sources.** Health check rejects a different install id at the same address. 206/416 range handling. Only ready files are served: videos on the `/videos` routes (others 404 there), every kind on `/files`. |
| Playback | `ResumePolicyTest`, `PlaybackStoreTest`, `PlayerPrefsTest` | Resume rules, watched at the end, peer keys, card progress, play-next order, prefs. |
| Downloads | `DownloadGateTest`, `QueueStatusTextTest`, `LocalLibraryTest` (queue) | Concurrency limit (incl. a dip-and-rebound wake-up bug the test found), pause keeps partial data, cancel records "Cancelled", network constraints for links vs files. |
| Subtitles & subscriptions | `SubtitleFilesTest`, `SmartLinkAcquirerTest`, `SubscriptionManagerTest`, `LibraryServerTest` | Subtitle files stored per video and served to peers; subscribe without backfill, only new entries, errors recorded. |
| Library extras | `LibraryExtrasTest`, `WatchFoldersTest`, `ListOptionsTest` | Tags (cascade), favourites, duplicates by pasted or canonical URL and by name+size, storage report and "delete watched" never touching linked files, watched-folder scanning (videos and PDFs only), sort/filter (incl. a Long/Int comparator crash the test found). |
| Backup | `BackupPlanningTest`, `BackupRoundTripTest` | Naming, every restore decision, manifest compatibility, full export → fresh-library restore with real file copies, ids, tags and progress. |
| Lock & sharing | `AppLockTest`, `SharingPrefsTest`, `SharedTextTest` | Lock timing, share-intent link extraction, background-sharing default off. |
| AI | `AiDaoTest`, `AiKeyStoreTest`, `AiDataWiperTest`, `OpenAiCompatibleProviderTest`, `AiAgentTest`, `ChatSessionTest`, `AiSettingsViewModelTest`, `ChatViewModelTest`, `ChatExportTest` | Encrypted keys and recovery with fake key material, connection edits preserving chats, HTTP and SSE with MockWebServer, approvals, cancellation, partial replies, attachment metadata, audio request formats, context estimates and Markdown export. |
| On-device context | `LocalContextBudgetTest`, `LocalModelProviderTest`, `ChatSessionTest`, `ContextCutNoticeTest` | Fitting chats to the local model's context (#23) with a fake token counter and summariser: untouched when it fits, summaries of older turns in the system message, cached summaries reused, drop-with-a-note fallback, long tool results shortened with a marker (start and end kept, no split surrogate pairs), the latest turn squeezed. The provider's summary request goes through a fake engine; the notice reaches the session and the chat. Real token counts and summary quality need a device. |
| Chat-first shell | `ChatHomeUiTest`, `ToolsMenuUiTest`, `ChatFirstMigrationUiTest`, `ShellToolsTest`, `SourceButtonTest` | The chat is home with AI on and the library with it off; every former tab reachable on a phone, an unfolded foldable (medium width) and a tablet; Back ends on the home screen; folding and unfolding keep the screen and the draft; rail targets are 48dp and devices are named for TalkBack. See [Chat-first migration](chat-first-migration.md). |
| UI state | `AppViewModelTest` | Back stack; source switching; fallback when a peer is removed; invalid links; playlists and duplicates; bulk actions; shared links; grouped cross-device search (offline devices skipped). |

`app/src/test/.../testing/TestLibrary.kt` is a shared fixture: an in-memory Room database, a real
`LocalLibrary` and pipeline, and a fake acquirer and prober.

## Coverage

```sh
./gradlew :app:koverHtmlReportDebug    # app/build/reports/kover/htmlDebug/index.html
./gradlew :app:koverLogDebug           # prints "application line coverage: N%"
```

- Generated Room code and Compose singletons are excluded.
- Logic packages (ingest, storage, source, peer server and protocol) are well covered.
- Compose UI code is exercised only by the render test (below), not counted.
- `NsdPeerDiscovery` wraps Android's NSD service, which Robolectric can't simulate. Its filtering
  logic is covered through `PeerManagerTest`.

CI publishes the latest test and coverage reports with the docs: see
[Test & coverage reports](../reports/index.md).

## Screenshot renders

`ShellRenderTest` renders the real app shell, with seeded sample data, to PNGs in
`app/build/shell-renders/`. Those PNGs are the screenshots in this documentation. Robolectric's
native graphics can't share a JVM with the other tests or run under the coverage agent, so the
test is opt-in:

```sh
./scripts/render-screens.sh   # renders every screen and copies them into docs/assets/screens/
```

Robolectric's native graphics sometimes abort the test JVM during start-up
(`JniConstants: Class not found: java/nio/…Buffer`), which looks like a race inside its native
runtime. The script runs each render in its own Gradle invocation and retries up to four times.
The six `*Optimizer*` renders write every state of **Optimize my AI**, dark and light and at double text size, to
`app/build/optimizer-renders/` for review; only the user guide's three go to `docs/assets/screens/`.
The browser render uses a fake `BrowserPage` to show the tab row and Take over control.

!!! note "Screenshots waiting for a re-render"
    Most screenshots in `docs/assets/screens/` were rendered before Wave Pool was renamed and its
    music features were removed, so they still show the Stillwater name, a *Concerts* sample folder
    or (in `tablet-reader-ink.png`) the old *Concert* reader menu over a sheet of staves. The render
    test now seeds neutral data; run `./scripts/render-screens.sh` on a machine that can fetch the
    Robolectric jars and commit the new PNGs.

## Not covered by automated tests

These need real devices on a real network:

- yt-dlp itself (it runs only on Android, via the bundled Python): downloading from real sites,
  merging with ffmpeg, subtitles, and self-update;
- pages built by scripts (`WebViewPageLoader`) and downloads from real sites that check the page;
- picture-in-picture, double-tap gestures, the biometric prompt, and the background sharing
  service under real battery management;
- mDNS discovery between two phones;
- `MediaMetadataRetriever` on real files;
- `PdfRenderer`: Robolectric can't run it, so PDF probing is tested with a fake `PdfPages`; real
  rendering verified on device only (`src/test/resources/pdf/three-pages.pdf` is a small valid PDF
  for trying it);
- ExoPlayer rendering video;
- Jetpack Ink drawing feel, stylus lag, zoom alignment and palm rejection on a Galaxy Z Fold.
  Unit tests use fake ink layers and a fake PDF renderer;
- Android printing and Save as PDF, and microphone capture while reading a PDF;
- selecting and branching versions shared by two real devices, including offline ancestors;
- the AI assistant with a real local model server, including streaming, model listing, tools and
  image attachments;
- on-device chat models calling tools: run the tool-call benchmark above;
- real Android Keystore key creation, restart, recovery and deletion. Robolectric tests use the
  key-store port and an in-memory Tink AEAD;
- the compact bottom chat sheet on a phone and expanded side sheet on a tablet, including the
  keyboard and PDF attachment flow;
- the offline Python worker in Android System WebView, including timeouts and file outputs;
- assistant browsing in a real multi-profile WebView, including page rendering, element
  numbering, Readability, screenshots and the phone layout. Robolectric tests use the
  `BrowserPage` and `WebProfiles` ports with fakes;
- video frame capture from the Media3 surface during local and LAN playback;
- microphone input, playback, and hands-free call timing with the device's Android speech
  services and a real OpenAI-compatible audio server.
- whisper.cpp on a phone (`libstillwater_whisper.so`): the JVM tests can't load the native library, so
  they use a fake `SpeechToText`. On a device, check for each ABI that the library loads and the CPU check
  passes, and that the default Whisper models download and pass their pinned size and SHA-256 checks.
  Check recognition quality and language detection, how long
  a spoken question and a long recording take, memory use, cancelling mid-transcription, the transcription
  notification, a job pausing while recording and resuming, and "On this device" speech to text in a
  chat and voice mode.
- sherpa-onnx on a phone (`libsherpa-onnx-jni.so`, `libonnxruntime.so`): that both libraries load on each
  ABI, the live speech model downloads, passes its size and SHA-256 checks and extracts, and partial results
  appear while speaking. Android recognition fed through `EXTRA_AUDIO_SOURCE` (Android 13+): whether the
  phone's recognition service accepts fed audio, gives partials, and works in airplane mode. Then run the
  speech recognition benchmark below.

## Model tests (#172)

The optimizer's tests of on-device models (`ai/optimize`) run in a separate process. The JVM tests use fakes for the
engines and for the process: `ModelTestScoringTest`, `ModelTestRunnerTest`, `HeatGateTest`, `ProcessModelTesterTest`
(crash, hang, time-out, cancel, AI off) and `ModelTestProcessTest` (the app starts nothing in the test process).

| Job | Test | Measures |
|---|---|---|
| Read aloud | Three fixed sentences, five runs with the voice loaded | `waitMs` and `worstWaitMs` to the first audible sound; middle `totalMs`; `realTimeFactor` without silences of 0.2 s or more; `spokenInFull`: Whisper hears every sentence reach its last words in every run |
| Speak to the assistant | The ten shortest clips, loading the model for each as the app does | Wait for the text; word error rate |
| Transcribe recordings | All clips as one recording of two minutes, in 30 s pieces | Time, real-time factor, word error rate |
| Chat | One longer reply and five questions with known answers, then the 13 tool tasks below | Wait for the first words, tokens a second, `answersCorrect`, `tasksCorrect`. Questions carry the chat's instruction and tools, because reading those is part of the wait |
| Isolate a part | One 22 s window of generated notes, which moves a song on by 20 s | Time and real-time factor; the screens turn that into a song's time |

`peakMemoryBytes` is the test process's `VmHWM`: the most RAM it had, mapped model files included. A quick test does one
round and no word check. `testTogether` loads all models into one process and repeats each one's work until every
model has done five rounds.

The speech clips are in `assets/model-test-clips` with their source. They are one reader reading an essay, not spoken
requests, and other accents, languages and noise aren't covered. Whisper base.en got 2.7% of their words wrong on a PC.

Check on a device: that every engine runs in the test process; that a forced crash (`adb shell run-as app.wavepool
kill -SEGV <pid of app.wavepool:modeltest>` during a test of a debug build) leaves the app open, whether Android shows a crash
message, and that the next test starts; a model too big for the device; times with the screen on and off; and that times
match those in the app's own process. Record results from phones with low, middle and high memory. None are recorded yet.

## Tool-call benchmark (on-device models, #22)

How well the on-device chat models call tools can only be measured with the real models on a phone.
The JVM tests cover the parts around them with fake engines: `ToolCallValidatorTest`,
`TextToolCallsTest`, `ToolCallAttemptsTest` and the scoring in `ToolCallBenchmarkTest`.

`ToolCallBenchmark` sends a fixed task set (`TOOL_BENCHMARK_TASKS`: 11 requests that need one of nine
tools, such as searching, queueing a download, renaming, writing a sandbox file or running Python, and
2 that need none) as fresh chats through the chat's own path: the compact schemas from
`LocalToolSchemas.fit` and the validation and retries of `ToolCallAttempts`. It offers every built-in
tool a text-only model can get (no plugins, no `browser_screenshot`), as a sandbox that allows
everything would. Each task counts as correct when the final calls name the expected tool and its
arguments contain the expected text (or, for the no-tool tasks, when there's no call).

Debug builds have a `ToolBenchmarkActivity` to run it. Turn on AI, set up the chat model (or copy
the GGUFs to the app's `files/models/`), then:

```sh
adb shell am start -n app.wavepool/app.stillwater.debug.ToolBenchmarkActivity \
    --ei repeats 3                                        # optional, default 1
#   --es models /data/local/tmp/a.gguf,/data/local/tmp/b.gguf   # optional, default: Gemma 4 E2B and Qwen3.5 0.8B
adb logcat -s ToolBenchmark                               # progress and the report
```

Keep the screen open: leaving it stops the run. The Markdown report has one row per model (correct,
valid on the first try, retried, calls read from text, calls dropped after the last retry, mean
time per task) and a row per task with the problems found. It is saved to
`Android/data/app.wavepool/files/tool-benchmark-<time>.md`. No results have been recorded yet;
add them to `architecture.md` (Local chat) after a device run, with the phone and the date.

## On-device model benchmark (#95)

What running speech recognition, read aloud, the on-device chat model and a background transcription at the
same time costs (memory, CPU, battery, heat), and how much the voice-first scheduler helps speech keep up, can
only be measured on a phone. `DeviceBenchmarkTest` covers the harness (timing, stepping aside, figures from
samples, report) with fake workloads and a fake probe; `OnDeviceSchedulerTest` covers the priorities.

`DeviceBenchmark` runs each scenario for a fixed time with every workload in a loop, samples the phone once a
second through a `DeviceProbe` (`Debug.getPss`, `Process.getElapsedCpuTime`, `BatteryManager` current and
level, `PowerManager.currentThermalStatus` on Android 10+) and times every unit of work. The scenarios are
voice alone, voice + chat and voice + chat + background, the last two once without priorities (everything on
the same threads, no leases) and once voice first (voice on the raised-priority threads, background stepping
aside). The workloads: live speech recognition (sherpa-onnx, fed a clip in 100 ms chunks; Whisper when live
speech isn't set up), the chosen on-device voice synthesising a sentence, a short on-device chat reply, and Whisper transcribing
the clip as a background job.

Debug builds have a `DeviceBenchmarkActivity`. Turn on AI and set up the models (**Live speech recognition** or
**Speak to the assistant**, **Read aloud**, **Chat on this device**, **Transcribe recordings**), then:

```sh
adb shell am start -n app.wavepool/app.stillwater.debug.DeviceBenchmarkActivity \
    --ei seconds 60                                   # optional, default 60 per scenario
#   --ei cooldown 30                                  # optional, pause between scenarios (default 30 s)
#   --es workloads asr,tts,chat,background            # optional, default all that are set up
#   --es clip /sdcard/Download/a.wav                  # optional, default the live speech model's first test clip
adb logcat -s DeviceBenchmark                         # progress and the report
```

Unplug the phone (or the battery current is the charger's) and keep the screen open: leaving it stops the
run. Start cool: heat from an earlier run throttles the CPU. CPU is this app's process only, in percent of
one core. The report has one row per scenario (CPU, peak memory, mean battery current, battery drop, worst
thermal status) and one per workload (runs, median, p95 and longest time, background runs that stepped
aside, failures). It is saved to `Android/data/app.wavepool/files/device-benchmark-<time>.md`. No results
have been recorded yet; add them to `architecture.md` (On-device models) after a device run, with the phone
and the date.

## Speech recognition benchmark (#72)

Latency, accuracy and CPU use of the speech recognition backends only mean something on a phone. The JVM
tests cover the logic around them with fakes: `SherpaStreamingBackendTest`, `WhisperBackendTest`,
`AndroidSpeechBackendTest`, `AsrBenchmarkTest` (latency measurement in virtual time, word error rate, report),
`BenchmarkClipsTest` and `SherpaArchiveTest` (model extraction).

Debug builds have a `SpeechBenchmarkActivity`. Turn on AI and set up the models of the backends to compare
(**Speak to the assistant** for Whisper, **Live speech recognition** for sherpa-onnx), then:

```sh
adb shell am start -n app.wavepool/app.stillwater.debug.SpeechBenchmarkActivity \
    --ei repeats 3                                   # optional, default 1
#   --es backends android,android-on-device,whisper,sherpa   # optional, default all
#   --es clips /sdcard/Download/a.wav,/sdcard/Download/b.wav # optional, default the live speech model's test clips
#   --es language en  --ez realtime false  --es load chat   # optional
adb logcat -s SpeechBenchmark                         # progress and the report
```

Clips must be 16 kHz mono 16-bit WAV; put what was said in `<clip>.txt` beside each (or a `trans.txt`) to get
a word error rate. The default clips are LibriSpeech, which the sherpa-onnx model was trained on, so record
your own phrases too before drawing conclusions about accuracy. `--es load chat` keeps the on-device chat
model writing during every run, to see recognition under load. Run once with the network on and once in
airplane mode: the **Network** column records which, and Android's default service may fail or fall back
offline. CPU time counts only this app's process, so it misses the work Android's recognition service does
in its own process. The Markdown report is saved to
`Android/data/app.wavepool/files/speech-benchmark-<time>.md`. No results have been recorded yet; add them to
`architecture.md` (Speech recognition backends) after a device run, with the phone and the date.

Before a release, check by hand:

- Add a YouTube link at 720p, a small playlist, a direct `.mp4` link, a direct PDF link, a copied file and a linked file.
- Add a second device, stream from it, seek, and download from it.
- Switch themes, including Daylight.
- Share a YouTube link into the app; pause/resume a download; subscribe to a small playlist.
- Back up with files to a folder, uninstall, reinstall, restore.
- Turn on app lock; check picture-in-picture and background sharing with the screen off.
- Browse a real page with the assistant. Verify a cross-site navigation to a Never site is
  blocked before it is sent. Use **Take over** for a login that posts to a second site, then
  use **Hand back** and check that the assistant's site rules apply again.
- Sign in to a site in one sandbox, then open the same site from a chat in another sandbox:
  verify it isn't signed in there, that the first page closed, and that the toolbar names the
  sandbox. End the session and reopen it in the first sandbox: still signed in. Delete that
  sandbox and verify its profile is gone (Browser details in debug mode, or no sign-in when a new
  sandbox is made). Check browser data stays separate from the Python sandbox. Repeat browser and chat
  switching on a phone.
- Network and the browser (#26): with a sandbox's **Network** off, check that the **Browser** tab and
  **Open browser** refuse with the reason, and that switching Network off while its page is open
  ends the session. With **Ask each time**, check that the first visit to each site asks once per
  session, that a link to a new site stays put until approved, and that **Always allow on this
  site** stops the question in later sessions of that sandbox only.
- Session binding (#136): upgrade an install with chats from before database 28 and check they open in Default
  with their old settings. Start **New chat in another sandbox…** while a reply is running and check that reply
  carries on in its own sandbox (folder, browser sign-ins). Kill the app during a reply, reopen it and check the
  chat is still in its sandbox.

Verified on device only: the Android Keystore master key behind the AI key store (`TinkAiKeyStore`).
Robolectric has no Keystore, so tests exercise the same class through an in-memory Tink keyset.

- **Kokoro** needs an Android device. Check the public Read aloud download, the voice menu, sound from
  a chat and a Markdown note version, the time to first sound, and memory through repeated reads.
  Stop mid-sentence, leave the screen, and turn off AI to check that playback stops and the model
  is released. JVM tests use the synthesis and playback ports.

- **The sherpa-onnx voices** (#163: KittenTTS, Supertonic, Pocket TTS, Piper) need an Android device: that each
  downloads, loads and speaks, and the figures from **Compare voices**. JVM tests cover the voice list, settings,
  archive, word splitting, WAV reading and measuring with fakes. See
  [Iteration 15 status](iteration-15-status.md#fold-checklist).

- **Streaming read-aloud** (`SpeechChunker`, `speakPipelined` are tested with fakes): on a phone, check the
  time to first sound while a reply streams, gaps between sentences, and that Stop, a new message and
  **Stop speaking** in voice mode silence it at once, with Kokoro, Android speech and a server voice.
- **Voice mode** (`VoiceConversation` and `VoiceEars` are tested with fake ears, ask and speak): on a phone,
  check the round trip from the end of a question to the first sound, push to talk (**Done talking**),
  **Stop speaking** while speaking (sound stops within a moment, the task and its tools keep running, the full
  reply lands in the chat, the next reply speaks), **Stop task** (the work is cancelled), saying "stop" or "be
  quiet" during a reply (silences, isn't sent), the pause while an approval is pending, AI off, airplane mode with on-device
  speech and chat, and battery use over a few minutes of conversation. With live recognition set up, also
  check: partial words appear while speaking; talking while a tool runs queues the words and the task
  finishes; talking over the spoken reply on the loudspeaker is heard but the reply's own voice isn't sent
  back as a message (echo cancellation varies by phone; try with and without headphones); barge-in: two
  words over the reply silence it within about a second, while the reply's own voice on the loudspeaker
  never cuts it off; with Android or
  Whisper speech to text, the microphone is off while the reply plays and on again afterwards.
- **Voice waveform** (`audioLevel` and `waveformBars` are pure; `VoiceWaveformTest` checks the states on
  Robolectric): on a phone, check that the bars follow the microphone and each backend's playback (Kokoro,
  Android, server; the server needs `Visualizer`, which some devices refuse), that they return to rest, and
  that they stay still with animations off.

- **Local chat** needs a device for native loading, model RAM, cancellation during generation, and
  Gemma and Qwen tool parsing. Check text streaming while offline, low-RAM errors, repeated replies,
  the approval flow for opening a local file, and that the model is freed after closing the chat,
  leaving the app and turning AI off. JVM tests use the local chat engine port (`LocalTextEngine`).

- **App updates** need a sideloaded, release-signed app on a phone to check the APK upgrade end
  to end. Check the unknown-app permission prompt, Android's separate install confirmation,
  version and data after restarting, and a store-managed or restricted device. JVM tests use
  mocked releases, downloads and package identity checks.
