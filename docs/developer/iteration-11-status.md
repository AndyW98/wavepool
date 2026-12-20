# Iteration 11 status (handoff, 2026-12-20)

Tracker: [#144](https://github.com/AndyW98/wavepool/issues/144). Spec and the owner's nine decisions:
[iteration-11-design.md](iteration-11-design.md). Work happens on branch `iteration-11`; merge ticket branches into it.

## Done on `iteration-11`

- #146 assistant keeps replying in the background (foreground service `AssistantWorkService`). Needs a device check.
- #147 tool rounds: cap 25, then pauses with **Continue** instead of failing. Needs a device check.
- #136 chats bound to their sandbox for life (DB 27→28, `Migration27To28`).
- Design checkpoint: spec, wireframes, decisions recorded.

## In flight on their own branches (pushed, not yet merged)

- `iteration-11-142-tokens` (#142): Minimal Pro palettes as default, `borderStrong`, re-rendered screenshots.
  Code and docs commits are done; renders may be partial. Merge, then re-render the screens #136 also changed
  (`phone-chat-home`, `phone-chat-runs-on`, `tablet-chat-home`).
- `iteration-11-137-sidebar` (#137): sandbox sidebar. Started from `iteration-11` after #136; may be WIP. It used
  existing `Sw.*` tokens; after #142 merges, switch it to the `rail`/`sidebar` tokens.

Before merging either: `./gradlew :app:testDebugUnitTest :app:lintDebug` (0 failures, 0 lint errors; read the XML
reports) and `mkdocs build --strict`. `BackgroundRecordingTest` can flake under load; rerun it alone.

## Left, in order (they share AppShell/ChatPanel, so one at a time)

1. #138 files and browser beneath the chat, together with #145 (approval sheet + pending bar, 400 ms input guard).
2. #135 compact header, #141 composer voice icons, #140 popup padding.
3. Deleting a sandbox should *offer* to delete its chats (spec); today the cascade deletes them with a count warning.
4. #139/#143 after-figures, before/after screenshots, installable test build, owner sign-off on a phone
   (#145, #146, #147 need physical-device verification).
