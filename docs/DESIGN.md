# Wave Pool product note

Wave Pool is a private AI file manager for Android that other people may install and use; each phone
belongs to one person. It keeps a file library (videos,
PDFs, notes and other files), streams between the owner's own devices over the home network, and has
an optional AI assistant with an in-app browser, on-device models and a sandboxed Python workspace.

Wave Pool started as a fork of Stillwater v2.12.1 and is a separate app with its own application id
(`app.wavepool`), its own peer discovery name (`_wavepool._tcp`) and its own version numbers,
starting at 1.0.0. "Wave Pool" is a working name.

## Where the plan lives

- **Roadmap:** the GitHub milestones M0–M5 in the
  [wavepool repository](https://github.com/AndyW98/wavepool/milestones).
- **Open decisions:** [issue #28](https://github.com/AndyW98/wavepool/issues/28). Ask the owner
  there before building on an undecided point.

## What no longer applies

Stillwater's music-first design contract (score practice, concert programmes, the musician journey)
no longer applies to Wave Pool. Sheet music, scores, the MusicXML viewer, play-along, the metronome,
concerts and music labels have been removed; part isolation and recording stay as general audio
features. The [Roadmap](ROADMAP.md) and [UX and screens](UX_DESIGN.md) pages are Stillwater's and are
kept for reference only, under *History (Stillwater)*.

The locked decisions and scope boundary in `AGENTS.md` (peer allowlist, streaming by default, each
install serves its own library, local and remote rows kept apart, Android only) still apply until
the owner changes them.
