# Iteration 11 design: Minimal Pro

This is the design checkpoint for [Iteration 11](https://github.com/AndyW98/wavepool/issues/144). It proposes the
Minimal Pro tokens ([#142](https://github.com/AndyW98/wavepool/issues/142)), the navigation and state model
([#136](https://github.com/AndyW98/wavepool/issues/136), [#137](https://github.com/AndyW98/wavepool/issues/137),
[#138](https://github.com/AndyW98/wavepool/issues/138)), the chat polish
([#135](https://github.com/AndyW98/wavepool/issues/135), [#140](https://github.com/AndyW98/wavepool/issues/140),
[#141](https://github.com/AndyW98/wavepool/issues/141)), the approval pattern for
[#145](https://github.com/AndyW98/wavepool/issues/145), and the baselines for
[#139](https://github.com/AndyW98/wavepool/issues/139) and [#143](https://github.com/AndyW98/wavepool/issues/143).
Nothing here is built yet. Andy reviews it before the broad UI work starts; the open choices are listed under
[Decisions](#decisions-andy-2026-12-20). [#127](https://github.com/AndyW98/wavepool/issues/127)
is the earlier research ([Iteration 9 proposals](iteration-9-design.md)).

[Open the annotated wireframes](../design/iteration-11-wireframes.html) (one self-contained HTML file: phone at 412 dp,
unfolded foldable at about 673 dp, dark and light). Rendered boards:
[tokens](../design/iteration-11-tokens.png) ·
[phone, dark](../design/iteration-11-phone-dark.png) ·
[workspace and approvals](../design/iteration-11-workspace-approvals.png) ·
[sheets and settings](../design/iteration-11-sheets-settings.png) ·
[phone, light](../design/iteration-11-phone-light.png) ·
[foldable](../design/iteration-11-foldable.png).
The "before" screens are the current renders in `docs/assets/screens/` (for example
[chat home on a phone](../assets/screens/phone-chat-home.png)).

![Phone, dark: chat, sidebar and chat details](../design/iteration-11-phone-dark.png){ .screen }

## Guardrails

- Security gates are unchanged: every approval still needs an explicit decision, destructive actions keep their
  confirmation, and `SandboxPolicy` stays the one check on every tool call. No tap-count target overrides this.
- Locked decisions in `AGENTS.md` still hold. In particular, peer files reached from the workspace stream; they
  are never copied automatically.
- No new screens or menu layers for looks alone. Features that work today (code views with copy, compact activity
  cards, native and harness chats, voice) stay.
- AI entry points stay behind the master switch. With AI off the app is the library, as today.

## Minimal Pro tokens

Minimal Pro maps onto the existing `SwPalette` roles, so screens keep using `Sw.*` and no call site changes colour
names. The proposal adds it as a new dark palette and a new light palette alongside the current ones. Making it the
default is a decision for Andy. Teal stays the identity.

### Palettes

| Role (`SwPalette`) | Dark | Light | Notes |
|---|---|---|---|
| `rail` | `#0C1318` | `#E5EAED` | App edge, sidebar rail |
| `sidebar` | `#0F171D` | `#EDF1F3` | Sidebar panel, chat bar |
| `content` | `#11191F` | `#F6F8F9` | Page background (ticket's background) |
| `card` | `#19242C` | `#FFFFFF` | Cards, composer (ticket's surface) |
| `cardHigh` | `#1F2B34` | `#F1F4F6` | Selected rows, raised controls |
| `elevated` | `#25333D` | `#E8EDF0` | Sheets and menus |
| `hairline` (`Sw.Border`) | `#293740` | `#D3DCE1` | Dividers and card edges (ticket's border) |
| `borderStrong` (new field) | `#6E7E88` | `#7A8790` | Outlines that identify a control |
| `text` | `#DCE4E9` | `#11191F` | Ticket's text |
| `textDim` | `#A6B4BD` | `#42515B` | Secondary text |
| `textMuted` | `#8C9BA5` | `#53636D` | Captions, placeholders |
| `accent` | `#29B3B5` | `#0A7173` | Ticket's teal; darker on light (see below) |
| `accentDeep` | `#0E3B3E` | `#CDEDEE` | Selected segments and tiles |
| `onAccent` | `#03201F` | `#FFFFFF` | Label on a filled accent button |
| `online` / `offline` | `#43C07A` / `#5B6B75` | `#237A48` / `#7C8A92` | Status |
| `danger` / `warning` | `#F2716F` / `#F0B85A` | `#BE3D3D` / `#8F5F0C` | Status |

`borderStrong` is derived in `Theme.kt` today as `lerp(hairline, textMuted, 0.55)`. For these palettes the derived
value misses 3:1 on raised surfaces (dark: 2.91 on `card`, 2.66 on `cardHigh`, 2.39 on `elevated`; light: 2.81 on
`content`, 2.54 on `elevated`), so the proposal makes it an optional palette field that defaults to the derivation.
`PaletteContrastTest` only checks that `borderStrong` beats `hairline` on `card`; it should also check 3:1 on the
surfaces controls sit on.

### Contrast (computed)

Ratios are WCAG 2.x, computed by `scripts/palette-contrast.py`
with the same maths as `Contrast.ratio` (the derived outline uses Compose's Oklab interpolation). Run `python3 scripts/palette-contrast.py` to print
every pair. Targets: 4.5:1 for text, 3:1 for large text and for non-text UI that identifies a control or state.
"Lowest" is the weakest surface the pair is used on.

| Pair | Dark | Light | Target | Result |
|---|---|---|---|---|
| `text` on `content` / `card` / `elevated` | 13.80 / 12.27 / 10.07 | 16.67 / 17.76 / 15.05 | 4.5 | pass |
| `textDim`, lowest (`elevated`) | 6.10 | 6.77 (`rail`) | 4.5 | pass |
| `textMuted`, lowest (`elevated`) | **4.54** | 5.28 | 4.5 | pass, near the limit |
| `accent` as text, lowest (`elevated`) | 5.07 | 4.91 | 4.5 | pass |
| `danger`, lowest (`elevated`) | **4.55** | **4.54** | 4.5 | pass, near the limit |
| `warning`, lowest (`elevated`) | 7.23 | 4.67 | 4.5 | pass |
| `online`, lowest (`elevated`) | 5.59 | **4.51** | 4.5 | pass, near the limit |
| `onAccent` on `accent` | 6.67 | 5.80 | 4.5 | pass |
| `text` on `accentDeep` | 9.52 | 14.33 | 4.5 | pass |
| `accent` on `accentDeep` (selected label) | 4.79 | 4.68 | 4.5 | pass |
| `borderStrong`, lowest (`elevated`) | 3.09 | 3.13 | 3.0 | pass |
| `accent` as icon or focus ring, lowest (`elevated`) | 5.07 | 4.91 | 3.0 | pass |
| `offline` dot on `content` | 3.22 | 3.34 | 3.0 | pass |
| `hairline` on `content` / `card` | 1.45 / 1.29 | 1.31 / 1.39 | 3.0 | **under 3:1**: decorative only |

Flags:

- **Ticket accent on light:** `#29B3B5` is 2.56:1 on white and 2.40:1 on `#F6F8F9`, and white text on it is 2.56:1.
  It can't carry text, icons or focus rings in the light theme, so light uses `#0A7173` (same hue, darker). In dark
  it passes everywhere (6.94 on the background, 6.67 with `#03201F` on it).
- **Hairlines are under 3:1 by design.** They separate areas whose content already identifies them. Anything
  interactive whose edge is the only cue (text fields, outlined buttons, the composer, unselected segments and
  tiles) uses `borderStrong`.
- **Near-limit pairs** (4.51–4.55): fine as specified, but a small change to `elevated` breaks them. Keep
  `PaletteContrastTest` gating every pair.
- Status colours never carry meaning alone: dots and pills always have text (Running, Needs approval) and a
  TalkBack state.

### Type, spacing, shape, outlines

- **Typography.** Keep the system sans serif (Roboto, or the device's default) and the compact scale in `Theme.kt`
  (body 14/20 sp, title 15/22 semibold, captions 12/17, labels 11/16 with 0.6 tracking). No bundled font: no APK
  growth, no font download. Code stays `FontFamily.Monospace` at 12.5–13 sp with 18 sp line height. Header title:
  `titleSmall`/15 sp semibold over a 12 sp `textDim` subline.
- **Spacing.** `SwSpace` is unchanged (2, 4, 8, 12, 16, 24, 32 dp). Screen side insets 12 dp on phones (16 in
  sheets), list rows 48–52 dp, header 48 dp.
- **Radius.** `SwRadius` stays (6 segments, 8 controls, 10 cards, 14 dialogs). New uses: 16 dp top corners for sheets
  and the chat bar, 18 dp for the composer, 12 dp for sidebar tiles.
- **Outlines and elevation.** 1 dp outlines (`SwBorder.width`), no shadows; depth comes from the surface steps. The
  approval surfaces keep a warning edge (3 dp left bar in a sheet, 2 dp border on the in-chat card).
- **Touch targets.** 48 dp minimum (`SwSize.minTouch`) around 36–40 dp visible controls, including the composer
  icons.

### Iconography

Thin outlined icons: Material `Icons.Outlined.*` (already available through `material-icons-extended`; nothing uses
it yet), drawn at 20 dp in the header and composer and 18 dp (`SwSize.icon`) inline. Filled variants mark an active
state (dictating, reading aloud, voice mode on, selected tab), always with a state description for TalkBack. Material
Symbols at a lighter weight would be closer to the concept but means adding vector assets; not proposed now.

### Motion (proposals, to tune on a device)

| Motion | Duration | Easing |
|---|---|---|
| Press and state feedback (ripple, toggle, segment) | next frame; 100 ms colour change | standard |
| Small state change (expand a task card, show a chip) | 150 ms | `FastOutSlowInEasing` |
| Sheet or sidebar enter | 250 ms | emphasized decelerate, `CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)` |
| Sheet or sidebar exit | 200 ms | emphasized accelerate, `CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)` |
| Workspace drag and release | follows the finger; settles with `spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)` | no overshoot |
| Content swap (Files ↔ Browser, chat switch) | 120 ms crossfade, no slide | linear |

All transitions are interruptible: a drag during a settle picks the sheet up where it is.

**Reduced motion.** When the system's animator duration scale is 0 (**Remove animations** in accessibility
settings; `rememberReducedMotion()` already reads it): no slides or crossfades, state changes are immediate, spinners
are replaced by a static icon and text, and the voice waveform stays still (as today). Gestures still track the
finger, since that's direct manipulation, but releasing jumps to the end state. Whether Compose's own animations
already honour the scale on the target devices needs checking on a device.

## Reusable components

| Component | Today (`ui/components`, `ui/ai`) | Iteration 11 |
|---|---|---|
| `SwCard`, `SwSettingRow`, `SwToggleRow`, `SwSegmented`, `SwSelect`/`SwSelectButton`, `SwMenu`/`SwMenuItem` | `Controls.kt` | Keep; restyle through tokens only (outlined icons, `borderStrong` on unselected segments) |
| `ProgressButton` | `ProgressButton.kt` | Keep for long-running actions |
| `SectionLabel`, `EmptyState`, `StatusDot`, `SourceAvatar` | `Common.kt` | Keep; `StatusDot` gains warning (approval) |
| `ApprovalCard`, `ApprovalReceiptCard` | `ui/ai/ApprovalCard.kt` | Split the body into `ApprovalContent`, shared by the card and the new sheet |
| `LiveTaskCard`, `VoiceCallStrip` | `ui/ai/LiveStatus.kt` | Keep; 12 dp vertical padding (#140) |
| Code block, markdown | `ui/ai/ChatMarkdown.kt`, `ChatCodeSyntax.kt` | Keep; tokens only |
| **`SwHeader`** (new) | — | 48 dp bar: leading action, title + subline, up to three trailing icon buttons |
| **`SwSheet`** (new) | — | Bottom sheet with handle, 16 dp top inset, 16 dp sides, nav-bar inset (#140) |
| **`SwIconButton`** (new) | Material `IconButton` | 48 dp target, 20 dp outlined icon, active state, tooltip, state description |
| **`Composer`** (new) | text field row in `ChatPanel.kt` and `ChatSpeechControls` row | One container: text, then Attach, Dictate, Read aloud, Voice mode, Send/Stop (#141) |
| **`SandboxRail`, `SandboxTile`** (new) | — | Channel tiles with selection pill, status dot, long-press and custom action (#137) |
| **`SessionList`, `SessionRow`** (new) | `ChatHistoryDialog` (an `AlertDialog`) | Sandbox-scoped list with search, pinned, status pills (#136) |
| **`WorkspaceHost`, `ChatBar`** (new) | `BrowserPane` + "Assistant is browsing · Open chat" strip | Workspace layer under the chat; 64 dp chat bar with live status (#138) |
| **`PendingApprovalBar`** (new) | — | Count and Review button on the chat bar (#145) |

## Layouts

### Chat and compact header (#135)

Today the phone chat stacks four rows above the messages: the "Assistant" title with **Chats**, the assistant
menu, **Tools** and **Settings**; the Chat/Project switch; the chat title with the connection select, context wheel
and chat menu; and the sandbox select with its policy summary (plus **Runs on** when hosts exist).

Proposed: one 48 dp header.

1. Leading: **Sandboxes** (opens the sidebar; Back does the same).
2. Title: the chat's title over "sandbox · model". Tapping the subline opens **Chat details**, a sheet with the
   model select, **Runs on**, the sandbox and its policy summary, and **Sandbox settings**. These used to take three
   rows.
3. Trailing: context wheel, **Files and browser** (the non-gesture way to the workspace), chat options (rename, pin,
   files in context, instructions, export, delete).

Moved out of the header: **Settings** goes to the sidebar rail; **Tools** (nine-box) and the assistant menu's
**Open browser** are replaced by the workspace; the Chat/Project switch is replaced by the workspace's Files tab
(the Iteration 9 project workspace showed the sandbox's files and activity; activity moves into Files as a row, see
decisions). The live task card, approvals, voice-call strip and "Files in context" chip stay in the conversation.

### Sandbox sidebar (#137)

Hidden by default on phones. **Back** from the chat opens it (also the header button or a swipe from the left edge
when gesture navigation leaves room; Android's back gesture owns the edges, so the button is the reliable way).

- **Rail** (68 dp): one tile per sandbox, like a channel list. Tap selects the sandbox (one tap) and shows its chats.
  The selected tile has an accent pill, fill and outline and reads "selected". Status dots: accent = a chat is
  running, warning = an approval is waiting; both are also in the tile's description.
- **Long-press** a tile opens its settings (the existing `SandboxSettingsDialog`). Accessible alternatives: the
  settings button in the panel header and a TalkBack custom action "Sandbox settings" on each tile.
- **+** creates a sandbox (name sheet, then it's selected). New sandboxes start with everything off, as today.
- **Settings** sits at the bottom of the rail.
- **Panel**: the selected sandbox's name, **New chat in ⟨sandbox⟩**, search within the sandbox, pinned and recent
  chats with Running / Needs approval pills. Tapping a chat opens it and closes the sidebar.

Back with the sidebar open leaves the app (the sidebar is the root); tapping the scrim or swiping it left closes it.
State is per chat: draft, scroll position, open sheet and workspace tab come back when you return.

### Project and session list (#136)

The sidebar panel is the project view: a sandbox's conversations, like a Claude project's. There's no separate
project screen in this iteration (the advanced project workspace is [Iteration 12](https://github.com/AndyW98/wavepool/issues/133)).
Opening a chat never retargets it; **New chat** creates the chat in the selected sandbox. The global **Chats**
dialog goes away; search lives in the panel (with an option to search all sandboxes, results grouped by sandbox).

### Files and browser beneath chat (#138)

The chat becomes a sheet over a workspace layer. Code check: today there's no drag gesture. On the chat home the
browser replaces the chat (Back returns); on the library, player, reader and notes the companion chat is a 92 %
height sheet that collapses to an "Assistant is browsing · Open chat" strip when the browser opens. The proposal
makes that collapse the global pattern and adds the gesture.

- **Reveal:** swipe down on the chat header or its handle, or tap **Files and browser**. The chat collapses to a
  64 dp **chat bar** at the bottom with the title and live status ("Writing packing.py").
- **Restore:** swipe up on the chat bar, tap it, or press **Back**.
- **Switch:** a Files | Browser segmented control at the top of the workspace, one tap, remembered per chat. Files
  opens the chat's sandbox folder, with a scope switch for the library and peers. Browser opens in the chat's
  sandbox profile, as today.
- **Code mode (#91):** Iteration 12 adds a Standard | Code switch beside the workspace tabs. Standard is this
  Files | Browser workspace; Code adds Files, Changes, Tasks and Terminal on the same chat, draft and history
  ([Workspace modes](architecture.md#workspace-modes-91)).
- **Keyboard:** starting the drag hides the keyboard and keeps the draft; the workspace never opens under an open
  keyboard. Restoring the chat doesn't reopen the keyboard.
- **Gesture conflicts:** the drag starts only on the header, handle or chat bar, never on the message list or web
  content, so scrolling and page gestures are unaffected. The chat bar sits above the system gesture area, so a
  swipe up from the screen edge is still Home. Predictive back previews the chat coming back.
- **Agent work:** the reply keeps running while the chat is collapsed; the bar shows its status. When the agent
  asks to show the browser (`visibilityRequests` today), the workspace opens on Browser unless the user is typing.
  Approvals follow [#145](#approvals-while-the-workspace-is-visible-145).
- **Foldable unfolded and tablets:** the sidebar is docked and the workspace opens beneath the chat column only.
  The expanded-width docked companion chat stays.

### Settings

Same structure and contents as today (page tabs on phones, page list beside the page on tablets), restyled: grouped
cards, 52 dp rows, outlined chevrons, `borderStrong` switches when off. The only move is the entry point (sidebar
rail instead of the chat header). Sandbox settings open the same dialog from Settings, the sidebar's long-press and
its settings button.

### Permission and thinking surfaces (#140)

From the code, the "permissions" surface is `ApprovalCard` ("Permission required", 14 dp padding inside a 6 dp
margin) and the "Thinking" surface is `LiveTaskCard`, whose headline row says "Thinking" with only 6 dp vertical
padding. Neither is a separate popup today; confirm with Andy that these are the two meant. Proposal:

- In-chat cards: 12 dp vertical padding (`SwSpace.md`), 12 dp horizontal.
- Every sheet (`SwSheet`: chat details, task details, approval sheet): drag handle, then 16 dp (`SwSpace.lg`) before
  the first line, 16 dp side insets, 20 dp plus the navigation-bar inset at the bottom. Content scrolls when text is
  scaled up; buttons wrap instead of truncating.

### Composer with voice controls (#141)

One container (18 dp radius, `borderStrong` outline): the text on top, growing to 4 lines, then one action row:
**Attach** on the left; **Dictate**, **Read aloud**, **Voice mode** and **Send** on the right. All have 48 dp targets
with 20 dp outlined icons and tooltips. This removes the separate speech row (about 48 dp back on a phone).

- Active states: dictating fills the mic in accent and the field shows "Listening…" with the live words; reading
  aloud turns the speaker into a stop control; voice mode fills its icon and the existing voice bar and call strip
  appear as today. Each has a state description.
- While replying, Send becomes **Stop** (outlined, not accent).
- Read aloud is disabled (not hidden) until there's a reply, so icons don't jump. Speech controls switched off in
  Settings are hidden, as today.
- Narrow phones (360 dp): the row still fits (five 48 dp targets = 240 dp). Icon order is open for Andy.

### Folded and unfolded

Folded (cover screen, compact width) uses the phone layout. Unfolded (about 673 dp, medium width): the rail and a
228 dp session list are docked to the left of the chat; the header drops the sidebar button; Back goes back within
the chat (sheet, then workspace) and then leaves the app. Folding or unfolding keeps the chat, draft, workspace tab
and selected sandbox (the existing fold handling keeps the chat and draft today).

![Foldable unfolded, dark and light](../design/iteration-11-foldable.png){ .screen }

## Approvals while the workspace is visible (#145)

Today the approval shows only as `ApprovalCard` inside the chat (and in the project workspace). With the browser on
screen on the chat home, the chat isn't composed at all, so the request is invisible until the user goes back. On
companion screens the strip says "Assistant is browsing" but not that it's waiting.

![Workspace and approval options](../design/iteration-11-workspace-approvals.png){ .screen }

| | A. Approval sheet over the workspace | B. Persistent pending bar | C. Auto-reveal chat |
|---|---|---|---|
| What happens | A compact sheet slides up over the browser or files with the same content and buttons as the chat's card: sandbox, chat, action, target, tool; Allow once, Deny, Always allow when offered; Open chat; Later. | The chat bar turns into a warning-outlined bar: "2 approvals waiting · Review". The sandbox tile in the sidebar gets the same dot. | The chat sheet comes back by itself with the card in place. |
| Discoverable | Immediately | Visible, but quieter; easy to miss if the user is reading a page | Immediately |
| Disruption | Covers the lower half; page, scroll and chat state kept | None | Takes the workspace away mid-task |
| Accidental approval | Low with a short input guard on the buttons | None (it opens A) | Highest: a tap aimed at the page can land on Allow |
| Context | Enough for the decision; Open chat for more | Needs a tap | Full |
| Multiple requests and sessions | "1 of 2", oldest first, each with its sandbox and chat | Count across sessions | Only shows one chat at a time |

**Recommendation: A plus B.** Show the sheet once per new request. **Later**, a swipe down or Back hides it without
deciding, and B keeps the request visible until it's decided; **Review** reopens A. C is not the default (it can be
an option in usability review).

Rules for any option:

- Never approve automatically, never widen scope, never skip `SandboxPolicy`. Always-allow stays as offered today.
- Each decision is keyed by request id (`ApprovalCard` already uses `key(approval.requestId)` and a one-shot submit),
  so a stale sheet can't resolve a newer request. Only one sheet at a time; the chat card and the sheet show the
  same pending request and resolving either clears both.
- Buttons ignore input for a short moment after the sheet appears (proposal: 400 ms) so a tap meant for the page
  can't approve.
- A request from a chat that isn't on screen says which sandbox and chat it's from. Background and resume keep it
  pending; it's announced to TalkBack as an assertive live region, as the card is today.

## Session-to-sandbox binding (#136)

Today `ai_chats.sandboxId` is nullable (null means Default) and the chat's sandbox select calls
`ChatViewModel.setSandbox`, which moves an existing chat to another sandbox from its next message and makes that
sandbox the default for new chats. The proposal removes the move.

| State | Rule |
|---|---|
| New chat | Created in the sandbox selected in the sidebar; `sandboxId` set once, never changed. |
| Existing chat with a `sandboxId` | Keeps it. No UI changes it. |
| Legacy chat with `sandboxId = null` | Stays bound to Default. Migration option: write `"default"` explicitly in a migration (database 27 → 28) so "unbound" can't happen; or keep null as Default in code. The migration is the clearer state. |
| Chat whose sandbox was deleted | Enforcement already fails closed (`Sandboxes` gives a deleted id `ALL_OFF`, never Default's settings), but the UI shows such a chat under Default (`chatSandbox` falls back). Proposal: show it as **Sandbox removed**, read-only, with **Continue in a new chat**. Deleting a sandbox that has chats says how many and offers to delete them too. |
| "Use another sandbox" | **New chat in another sandbox…** in chat details: starts a new chat there, optionally with the draft; the old chat stays. Never copies grants. |
| `lastSandboxId` | Becomes "the sandbox last selected in the sidebar". It decides which sandbox the sidebar opens on, not where an existing chat runs. |
| Harness and host (`harnessId`, `executionHostId`) | Unchanged: per chat, inside the chat's sandbox. |

Tests for implementation: cross-sandbox isolation (a chat can't act in another sandbox's folder or browser profile),
binding survives app restart and process death, navigating away and back during generation, deleted-sandbox
behaviour, and that the legacy null rows read as Default.

## Tap-count baseline (#139)

Counts are **from code** (`AppShell.kt`, `ChatPanel.kt`, `ChatControls.kt`, `ChatSandboxBar.kt`, `ShellTools.kt`) for
a phone with AI on, starting on the chat home. They count taps and gestures, not typing. Screen recordings need a
device and are still to do. Targets are design goals, not limits.

| Task | Today (from code) | Path today | Target | Path proposed |
|---|---|---|---|---|
| Open the sandbox list | n/a | No sandbox list; the chat's sandbox select lists them (1) | 1 | Back or Sandboxes |
| Select a sandbox and see its chats | n/a | Not possible: **Chats** lists every chat, with sandbox names | 2 | Back, tile |
| Switch to another chat | 2 | **Chats**, chat | 2 | Back, chat (3 if in another sandbox) |
| New chat (last used sandbox) | 2 | **Chats**, **New chat** | 2 | Back, **New chat** |
| New chat in a different sandbox | 4 | **Chats**, **New chat**, sandbox select, sandbox (moves the chat) | 3 | Back, tile, **New chat** |
| Create a sandbox | 3 | Sandbox select, **New sandbox…**, **Create** | 2 | Back, **+** (then name and Create: 3) |
| Open sandbox settings | 2 | Sandbox select, **Sandbox settings** | 2 | Back, long-press tile (or settings button) |
| Open Files | 2 | **Tools**, **Files** (library) | 1 | Swipe down or Files and browser |
| Open Browser | 2 | **Tools**, **Browser** (or ⋮, **Open browser**) | 1–2 | Swipe down (opens last tab); tap Browser if Files was last |
| Switch Files ↔ Browser | 3 | Back, **Tools**, the other | 1 | Segmented control |
| Return to chat from the workspace | 1 | Back | 1 | Swipe up, tap the bar, or Back |
| Approve while the browser is visible | 2+ | Back to the chat, scroll if needed, **Allow** (chat home); **Open chat**, **Allow** (companion screens) | 1 | **Allow once** in the sheet |
| Open Settings | 1 | Gear in the header | 2 | Back, gear on the rail (exception: Settings is infrequent) |
| Dictate / read aloud / voice mode | 1 each | Speech row | 1 each | Composer icons |
| Change the model | 2 | Connection select, model | 3 | Subline, model select, model (exception: frees two header rows) |
| Downloads | 3 | **Tools**, **Files**, Downloads | 2 | Swipe down, Downloads in Files' scope menu (to confirm) |

Exceptions recorded: Settings and the model select gain a tap to make room in the header; the model select could
stay in the header instead if Andy changes models often (see decisions). Approvals and destructive confirmations
keep their taps.

## Responsiveness baseline plan (#143)

Nothing below has been measured. The plan for a device:

1. **Build.** Measure a release-like build: debug builds are slower and not representative. Add a `benchmark` build
   type (release config, debug signing, `profileable`) and a `:macrobenchmark` module when implementing; check the
   current `androidx.benchmark` and `androidx.metrics` versions first.
2. **Scripted flows** (Macrobenchmark `FrameTimingMetric`, UI Automator): open and close the sidebar; select a sandbox
   and a chat; drag the workspace down and up; switch Files ↔ Browser; type in the composer with the keyboard open;
   scroll a long chat while a reply streams; open an approval sheet. Each on the phone and the foldable (both
   screens), dark and light. `StartupTimingMetric` for cold and warm start.
3. **In-app jank** with JankStats in debug and benchmark builds, tagging state ("sidebar-drag", "workspace-drag",
   "streaming"), so frames from real use are attributed.
4. **Quick checks** without code: `adb shell dumpsys gfxinfo app.wavepool reset`, run the flow, then
   `adb shell dumpsys gfxinfo app.wavepool framestats` (janky frames, 50th/90th/99th percentile frame time).
5. **Input latency**: a Perfetto system trace with the input and graphics categories; read the time from the touch
   event to the frame that shows the response (press state, the first character, the sheet starting to move).
6. Record device, Android version, refresh rate and battery/thermal state with every number; three runs minimum.

Proposed budgets (proposals, to confirm against the first measurements):

| Measure | Proposed budget |
|---|---|
| Janky frames in each scripted flow | under 1 % |
| 90th percentile frame time during drags and sheet motion | within one refresh interval (16.7 ms at 60 Hz, 8.3 ms at 120 Hz) |
| Touch to visible response (press state, sheet starts moving) | 1–2 frames, under 50 ms |
| Typing: key press to character on screen | under 50 ms while a reply streams |
| Switching chats: tap to the conversation drawn | under 200 ms warm |
| Opening the workspace or sidebar fully | the motion durations above, no dropped frames at start |
| Cold start to the chat drawn (TTID) | set after the first measurement; report, don't claim |

Also checked during the pass: no layout jumps when the keyboard opens, the reply streams or a task card appears;
no loading flash on chat switch (keep the last frame until the new chat's first page is ready); draft, scroll and
workspace tab survive rotation, fold and process death; optional subtle haptics on drag thresholds and Send (off
with the system's touch feedback off).

## Decisions (Andy, 2026-12-20)

Andy accepted the recommendation on every point at the checkpoint:

1. **Layout.** One 48 dp header (sidebar, title and subline, context, Files and browser, options). Settings moves
   to the sidebar rail; the model select moves into **Chat details**.
2. **Back.** Back on the chat opens the sidebar; Back on the sidebar leaves the app.
3. **Files and browser.** Swipe down on the header (or the **Files and browser** button) reveals the workspace; a
   Files | Browser control switches, remembered per chat. Files opens the chat's sandbox folder, with a scope switch
   for the library and peers. **Downloads** is in Files' scope menu. The sandbox **activity log** stays with the
   sandbox: its settings (long-press or the sidebar's settings button) and the **Activity** button in its Files view.
4. **Project and sandbox.** In this iteration a sandbox is the project: the sidebar's channels are sandboxes and
   their chats are the project view. Several sandboxes per project waits for Iteration 12.
5. **Session binding.** Chats never change sandbox; **New chat in another sandbox…** starts a new chat. Legacy rows
   with no sandbox are migrated to an explicit Default (database 27 → 28). Chats whose sandbox was deleted show as
   **Sandbox removed**, read-only, with **Continue in a new chat**.
6. **Approvals while the workspace is visible (#145).** The approval sheet over the workspace plus the persistent
   pending bar; no automatic reveal of the chat. Allow and Deny ignore taps for the first 400 ms after the sheet
   appears.
7. **Palette.** The proposed dark and light values, with the darker light accent `#0A7173`. Minimal Pro becomes the
   default palette; the other palettes stay as choices.
   *Revised 2026-12-20: Still Water is the default palette; Minimal Pro patterns stay.* (Owner decision, tracker
   [#162](https://github.com/AndyW98/wavepool/issues/162).)
8. **Composer.** Attach | Dictate, Read aloud, Voice mode, Send.
9. **#140 surfaces.** The "permissions" and "Thinking" popups are the approval card and the live task card.

Implementation order follows #144: tokens (#142) and session binding (#136) first, then the sidebar (#137), the
workspace beneath chat (#138) with #145, then the chat header, composer and sheet padding (#135, #141, #140).

## What still needs a device

Contrast in sunlight and at night, real touch feel and the 48 dp targets, the drag gestures against gesture
navigation and predictive back, the keyboard behaviour, TalkBack order and custom actions, 200 % font scale, fold
and unfold, reduced-motion behaviour, and every number in the responsiveness plan. The tap counts above come from
reading code; screen recordings of the current flows are still to be made on Andy's phone.
