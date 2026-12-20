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
- `ui/ai/WorktreesPanel.kt` is standalone with a pure `WorktreesModel.kt`; the Iteration 11 workspace UI
  mounts it later (#91). Unit tests cover the rules, the manager with a fake `GitRunner`, the Room
  cascades, the panel model and migration 28 → 29.
- External harnesses (OpenCode, Termux, remote hosts) don't create host-side worktrees in this slice; a
  device or host without `git` shows worktrees as unavailable.

Device checks still needed: real `git worktree add`/`remove`/`merge`/`merge-tree` on a device with git
(Termux or a repository in the sandbox folder), an older git without `merge-tree --write-tree`, and the
panel's layout, TalkBack labels and dialogs once #91 mounts it.
