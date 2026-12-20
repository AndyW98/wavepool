# Iteration 14 status (handoff)

Tracker is [#162](https://github.com/AndyW98/wavepool/issues/162). Integration branch: `iteration-14`
(from `main` 0c2a8c1, Iteration 13). Still Water is the default palette; Minimal Pro supplies the patterns.

## In flight on their own branches (may be WIP; merge into `iteration-14` after checks)

| Branch | Tickets |
|---|---|
| `iteration-14-sidebar` | #149 one sidebar, #159 one bottom-anchored gear, #152 local files one tap away |
| `iteration-14-termux-terminal` | #154 Termux from Add host without an address, #153 terminal on OpenCode's PTY or hidden |
| `iteration-14-157-create-sandbox` | #157 all sandbox settings while creating, shared with the edit dialog |
| `iteration-14-still-water-default` | Still Water default palette again |

Before merging each: `./gradlew :app:testDebugUnitTest :app:lintDebug` (read the XML reports: 0 failures,
0 lint errors) and `mkdocs build --strict`. Merge the sidebar first, then re-render shared screenshots.

## Next, after the sidebar merges (same files, one at a time)

1. #158 globe button, #161 round send button, #160 context table.
2. #155 compact + beside chat search, #156 long-press and ⋮ chat menus; deleting a sandbox offers to delete its chats.
3. #151 one file browser for phone and sandbox files.
4. #150 responsive tests per width class and rotation, plus the Fold checklist (also Iterations 11–13 device checks).
