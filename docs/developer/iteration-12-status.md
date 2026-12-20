# Iteration 12 status

Tracker is [#133](https://github.com/AndyW98/wavepool/issues/133). The
[Iteration 9 workspace note](iteration-9-design.md) lists the parallel worktrees, diffs and terminal
that Iteration 12 covers.

- #84 parallel tasks use Git worktrees in each sandbox folder (`ai/worktree`, schema v29
  `ai_worktrees`). A chat's own worktree supplies the folder for the built-in assistant's tools and
  Python while keeping the sandbox settings, policy and approvals unchanged. Worktrees are **not a
  security boundary**: they are hidden folders inside the sandbox folder and can't escape it.
  `Worktrees` uses a `GitRunner` port (`ProcessGitRunner` runs `git` with separate arguments, a timeout
  and no shell; missing git returns `Unavailable` instead of crashing). Refresh checks merge status with
  `merge-base --is-ancestor` and `merge-tree --write-tree` (mapping old-git failures to `Unknown`);
  merge refuses uncommitted/conflicting/wrong-branch states, aborts a failed merge and marks the record
  merged; remove deletes the worktree folder and keeps the branch. `ChatViewModel.newParallelTask`
  starts a new chat in the same sandbox (#136: never retargets) and creates its worktree.
- `ui/ai/WorktreesPanel.kt` is standalone with a pure `WorktreesModel.kt`; #91 mounts it in Code mode's
  **Tasks** tab. Unit tests cover the rules, the manager with a fake `GitRunner`, the Room
  cascades, the panel model and migration 28 → 29.
- External harnesses (OpenCode, Termux, remote hosts) don't create host-side worktrees in this slice; the
  phone's `git` is used (not the host's), and a device without `git` shows worktrees as unavailable.
- #104 adds the read-only changed-files diff viewer (`ai/diff`: `ChangedFile`/`GitStatus`, `GitStatusParser`
  for porcelain v2/v1 `-z`, `DiffParser` with unified/combined/rename/binary/large handling and side-by-side
  pairing, `Diffs` in `AppContainer.diffs`); `ui/ai/ChangedFilesPanel.kt` with the pure `ChangedFilesModel.kt`
  is mounted in Code mode's **Changes** tab (#91). It shows the chat's active worktree else the sandbox folder,
  filters `.worktrees/`, checks the folder is the repository root, validates paths with canonical containment,
  and diffs staged/unstaged/untracked/conflict files with a whitespace toggle and 200 KiB/5,000-line fallbacks.
  It is read-only, refreshes on `refreshKey`, resume and every 4 s while resumed, and doesn't cover external
  hosts. Unit tests cover the parsers, `Diffs` with a fake `GitRunner`/`WorktreeDao`, the panel model and
  side-by-side rows.
- #105 adds the user-operated terminal (`ai/terminal`: `TerminalBackend`/`LocalShellTerminalBackend`,
  `Terminals` in `AppContainer.terminals`, `TerminalAccess` policy and wording, `TerminalScreenModel` and
  `ui/ai/TerminalPanel.kt`). It runs `/system/bin/sh` on the built-in host only, keyed per (sandbox, chat id),
  and is outside the assistant's approvals and task log. #91 mounts it in Code mode's **Terminal** tab, starts
  it in the active worktree folder when there is one, and wires `container.terminals` into `ChatPanel`'s
  `ChatViewModel`. Unit and Compose tests cover the backend with fakes, the model, access policy and the panel.
- #91 adds workspace modes over the same chat: `ui/ai/WorkspaceModes.kt` (pure `WorkspaceMode` Standard/Code
  and `WorkspaceTab` model) and `ProjectWorkspace.kt` now has a Standard | Code switch with Files | Browser in
  Standard and Files | Changes | Tasks | Terminal in Code. Mode and the selected Code tab are per-chat saveable
  UI state inside the chat's `SaveableStateProvider`; switching modes or tabs never recreates a `ChatSession`
  or splits history, and the draft, running task and approval stay on the same chat. The browser is only
  presented in Standard's Browser tab; Code's Files keeps a worktree scope note and Activity link; Changes
  mounts `ChangedFilesPanel`, Tasks mounts `WorktreesPanel` (`worktreesUiState` from `vm.chats`,
  `vm.worktreesFor(sandbox)`, `vm.liveTasks` and `vm.worktreeMessage`, probing Git availability and refreshing
  the current worktree when the tab opens), and Terminal mounts `TerminalPanel` on the chat's or sandbox's
  execution host (built-in only; a remote/Termux target shows the refusal) with the active worktree folder.
  The chat header's **⋮** menu also has **Open terminal**, which reveals the workspace
  on Code mode's Terminal tab. `WorkspaceModesTest` covers the pure model; the integration tests were not run
  locally in this worktree (the build host is a Raspberry Pi), so CI and device validation are still needed.

Device checks still needed: real `git worktree add`/`remove`/`merge`/`merge-tree` on a device with git
(including ProcessGitRunner's timeout/stream-close path when a child holds the pipe),
(Termux or a repository in the sandbox folder), an older git without `merge-tree --write-tree`, real
`git status --porcelain=v2 -z`/v1 fallback, `--no-index` untracked and combined conflict diffs, large/binary
fallbacks, both panels' layout, TalkBack labels, hunk scrolling and dialogs now that #91 mounts them, the
Standard | Code and tab row on narrow phones, switching modes with the sandbox browser open, and starting the
user terminal from Code mode in a worktree folder.
