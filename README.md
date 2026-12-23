# Wave Pool

A private AI file manager for Android, one person per phone: a library of videos, PDFs, notes and other
files, with an optional AI assistant that has its own in-app browser, on-device models and a
sandboxed Python workspace. Add videos by
pasting a link, or pick files of any kind,
organize them into folders, and browse/search them from a local index. Other installs of the app
on the same home network (an allowlist you configure) show up as sources you can stream from.

Android only. No accounts, no cloud, no server component yet (see [Design decisions](docs/developer/decisions.md)).

The optional [AI assistant](docs/user-guide/ai-assistant.md) talks to a cloud provider or an OpenAI-compatible server
you connect, or to a model on the phone. It stays off until you turn it on.

## Documentation

Full documentation, including a user guide with screenshots and the developer guide, lives in
[`docs/`](docs/) and is published to **GitLab Pages** by the CI pipeline (see
[CI and GitLab Pages](docs/developer/ci-and-pages.md)). The latest test and coverage reports are
published alongside it.

- **Using the app:** [Install](docs/user-guide/install.md) · [Tour](docs/user-guide/tour.md) ·
  [Adding files](docs/user-guide/adding-videos.md) · [Reading PDFs](docs/user-guide/reading-pdfs.md) · [Your other devices](docs/user-guide/devices.md) ·
  [Troubleshooting](docs/user-guide/troubleshooting.md)
- **Working on it:** [Architecture](docs/developer/architecture.md) · [Building](docs/developer/building.md) ·
  [Testing](docs/developer/testing.md) · [Peer protocol](docs/developer/peer-protocol.md) ·
  [Design decisions](docs/developer/decisions.md)

## Quick start

1. Install the APK on each device: `app-arm64-v8a-debug.apk` for almost all phones. Get it from
   the `assemble-apk` CI job's artifacts, or build it with `./gradlew :app:assembleDebug`.
2. Tap **Add files**, then paste a link (YouTube, Vimeo, most sites, playlists: a preview and
   quality picker appear, like MeTube) or choose files.
3. To stream between your devices: open Wave Pool on both (same Wi-Fi), go to
   **Settings → Add a device**, and tap **Add**. The device appears in the left rail; tap it to browse
   and stream (videos) or read (PDFs). Use **Download to this device** to keep a copy.

4. Or skip the copy-paste: **Share → Add to Wave Pool** from YouTube or your browser.

Also: an in-app PDF reader that remembers your page, other files that open in the app of your
choice, resume and *Continue watching*, a Downloads queue (pause/resume, Wi-Fi only), playlist
subscriptions, subtitles, favourites and tags, sort/filter/list view and multi-select, watched
folders, cross-device search, picture-in-picture, background sharing, seven colour themes, app lock,
and backup & restore.

> Uninstalling the app deletes files stored in its library. Back up first
> ([Backup & storage](docs/user-guide/backup-and-storage.md)).

## Releases

Every push to `main` with `feat:`/`fix:` commits publishes a versioned **GitHub Release** with
signed APKs and a changelog ([Releasing](docs/developer/releasing.md)). Contributors and AI agents:
see [AGENTS.md](AGENTS.md).

## Build and test

Requirements: JDK 17+, Android SDK with `platforms;android-37.2` and `build-tools;37.0.0`.

```sh
./gradlew :app:assembleDebug          # APKs (one per ABI) → app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # unit + Robolectric tests (no device needed)
./gradlew :app:koverHtmlReportDebug   # coverage report
./gradlew :app:lintDebug
pip install -r docs/requirements.txt && mkdocs serve   # docs preview
```
