# Iteration 14 device review

Use the signed release on a Samsung Z Fold 8 Ultra. Record the app version, Android build,
display size, font scale and navigation mode with each result. Capture the screen at the
point of failure and note the steps to reproduce it.

| Display | Sidebar and chat | Files and dialogs |
|---|---|---|
| Cover portrait | Back opens the drawer. Settings and Downloads appear once, with Settings at the bottom. | The phone entry opens the library in one tap. The create-sandbox dialog scrolls and keeps its actions visible above the keyboard. |
| Cover landscape | The rail stays reachable in the short window. Chat search, plus, chat menus, folder, globe and composer stay usable. | Storage label, breadcrumbs, search and sort stay reachable. Menus and confirmations fit the window. |
| Inner portrait | One docked rail. A normal tap opens the selected chat. Long-press and the three-dot button open the same menu. | Local and sandbox folders share the same frame. The storage label follows the selected source. |
| Inner landscape and tablet | One docked rail, with the session list alongside it. Check targets with TalkBack and large text. | Open a sandbox subfolder and rotate. Check that the path, scroll position and storage context survive. |

## Transitions and regressions

- [ ] While typing in a sandbox chat, fold, unfold and rotate. Confirm the same chat, draft and sandbox remain selected.
- [ ] Switch between the phone library, a peer and a sandbox. Confirm that each storage label and action set is correct, and that the peer’s download requires an explicit tap.
- [ ] Create a disposable sandbox with non-default settings. Delete it once with **Delete chats** clear and once with it checked. The retained chats should be read-only under **Sandbox removed**.
- [ ] Trigger an approval while Files or Browser is open. Check Later, Review, Deny, and a second pending chat without losing the browser page. Check the short input guard.
- [ ] Background a long reply and return. Check Stop and verify that no action repeats. Run a harmless task past the tool-round limit and verify that Continue resumes from the checkpoint.
- [ ] Pair a fresh Termux install through Add host. Complete the bootstrap, confirm there is no OpenCode address prompt, run `pwd` in the environment terminal, then close and reopen it. Check that unsupported environments explain why the terminal is unavailable.
- [ ] With disposable files, review Code mode, local worktrees, diffs and terminal on the device. The [Iteration 12 checklist](iteration-12-status.md) lists the Git-version and lifecycle cases.
- [ ] Review phone control with the [Iteration 13 checklist](iteration-13-status.md). Use a harmless app and verify that system and sensitive surfaces keep their existing restrictions.
- [ ] Record tap counts, input responsiveness and screen recordings for the main flows. The [Iteration 11 design](iteration-11-design.md) contains the original baseline and measurement plan.

Physical device results and owner sign-off are pending.
