# Iteration 14 status (handoff)

Tracker is [#162](https://github.com/AndyW98/wavepool/issues/162). Integration branch: `iteration-14`.
Still Water is the default palette; Minimal Pro supplies the patterns.

## Merged into `iteration-14` (each after a full unit + lint run)

- Still Water default palette again (stored choices still win).
- #154 Termux from Add host with no address; automated steps with Retry. #153 terminal on OpenCode's PTY for
  Termux/remote hosts; the phone's own `sh` is labelled "Phone shell (sh)", never Bash.
- #149 one rail at every width, #159 Settings anchored at the bottom, #152 phone files one tap away.
- #157 the one New sandbox dialog with every setting under Options (also from the rail's +).
- #158 globe beside the folder (follows the sandbox's Network rule, like Open browser), #161 round up-arrow send /
  stop button, #160 context-usage table (estimates marked ~, unmeasured parts "Unknown").

## In flight on their own branches (may be WIP; merge after checks)

| Branch | Tickets |
|---|---|
| `iteration-14-chat-list` | #155 + beside chat search, #156 long-press and ⋮ chat menus, keep-or-delete chats when deleting a sandbox (may add DB 30→31) |
| `iteration-14-151-file-browser` | #151 one file browser for phone and sandbox files |

Before merging each: `./gradlew :app:testDebugUnitTest :app:lintDebug` (delete a stale
`app/build/test-results/testDebugUnitTest` if a run dies with EOFException; read the XML reports) and
`mkdocs build --strict`.

## Left

1. #150 responsive tests per width class, rotation and fold (`ShellWidths.kt` helpers exist) plus a Fold checklist,
   also covering the open device checks from Iterations 11–13.
2. Re-render all docs screenshots in Still Water (`scripts/render-screens.sh`); several still show Minimal Pro and
   `foldable-library` may miss the sandbox tiles.
3. Merge `iteration-14` into `main` (owner approved) once green.
