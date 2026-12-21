# Chat-first migration

Iteration 6 ([#97](https://github.com/AndyW98/wavepool/issues/97)) turns Wave Pool from a file
manager with an assistant into an assistant with a file manager. This page is the plan and the
record for [#94](https://github.com/AndyW98/wavepool/issues/94): where each old tab went, how the
shell was checked on a phone, an unfolded foldable and a tablet in dark and light, what was found,
and what still needs a device.

It describes the shell as of the iteration 6 tickets
[#92](https://github.com/AndyW98/wavepool/issues/92) (compact design system),
[#89](https://github.com/AndyW98/wavepool/issues/89) (the chat is home) and
[#90](https://github.com/AndyW98/wavepool/issues/90) (the header **Tools** menu).

## Dependencies

| Ticket | Needs | Why |
|---|---|---|
| #94 (this page) | #92, #89, #90 | It checks and migrates the shell those three build. |
| #91 standard and code modes (iteration 10) | #89, #90 | Both modes share the chat home's thread and header. |
| #93 live task status and voice-call strip (iteration 7) | #89 | The strip sits on the chat home, above the composer. |
| #64 phone control (iteration 11) | #90 | Phone control is a new entry in the **Tools** menu (`ShellTool`). |

## Where the old tabs went

The home screen is the chat with AI on and the library with AI off (the default). Android Back from
any screen below returns to the home screen, and Back from the home screen leaves the app.

| Before | Phone (compact) | Unfolded foldable (medium) | Tablet (expanded) |
|---|---|---|---|
| Library (This device) | The phone icon in the sidebar (**☰**), or **Tools › Files** | The phone icon on the rail, or **Tools › Files** | The phone icon on the rail, or **Tools › Files** |
| Another device's library | The device in the sidebar (**☰**) | The device on the rail | The device on the rail |
| Browser tab | **Tools › Browser** | **Tools › Browser** | **Tools › Browser** |
| Downloads | **Downloads** in the sidebar (**☰**), or the library's top bar | **Downloads** on the rail | **Downloads** on the rail |
| Settings | The gear at the foot of the sidebar (**☰**) | The gear at the foot of the rail | The gear at the foot of the rail |
| Sandboxes and their chats | The sidebar (**☰** or Back on the chat) | The rail, chats docked beside it | The rail, chats docked beside it |
| Companion chat over a file | Unchanged (sparkle on a video, PDF or note) | Unchanged | Unchanged, docked beside the files |
| Library's sparkle | Returns to the chat home | Returns to the chat home | Docks the companion chat beside the files |

With AI off nothing of the assistant shows: no **Tools** button, no **Chat** on the rail and no
sparkle. Files, devices, **Downloads** and **Settings** are where they were before iteration 6.

`ChatFirstMigrationUiTest` walks every row of this table with a user's taps, at each width and with
AI on and off, and checks that Back ends on the home screen. `ChatHomeUiTest` and
`ToolsMenuUiTest` cover the chat home and the **Tools** menu themselves.

## Folding and unfolding

A book-style foldable is a phone when folded (compact width) and close to a small tablet when
unfolded (medium width, about 673dp in portrait). Folding or unfolding changes the layout but not
the screen you're on:

- On the chat home the conversation and an unsent draft stay; the one sidebar (#149) moves between
  a drawer (folded) and the rail at the edge (unfolded), keeping the selected sandbox. There is
  never a second rail.
- On the library the device you were looking at stays selected.

`ChatFirstMigrationUiTest` checks both by changing the width class in place. Android may also
recreate the activity on a fold; `ChatHomeUiTest` covers recreation (the draft comes back from
saved state). Folding a real device is still on the device checklist below.

## Prototypes: phone, foldable and tablet, dark and light

`ShellRenderTest` renders the real shell. These are the iteration 6 renders, in the default teal
palette and in **Daylight**, the light palette.

<div class="grid-2" markdown>
<div markdown>

![Chat home on a phone, dark](../assets/screens/phone-chat-home.png){ .screen }

</div>
<div markdown>

![Chat home on a phone, light](../assets/screens/phone-chat-home-daylight.png){ .screen }

</div>
</div>

<div class="grid-2" markdown>
<div markdown>

![Chat home on an unfolded foldable](../assets/screens/foldable-chat-home.png){ .screen }

</div>
<div markdown>

![Library on an unfolded foldable](../assets/screens/foldable-library.png){ .screen }

</div>
</div>

![Chat home on a tablet, dark](../assets/screens/tablet-chat-home.png){ .screen }

![Chat home on a tablet, light](../assets/screens/tablet-chat-home-daylight.png){ .screen }

### Standard and code modes

Code mode ([#91](https://github.com/AndyW98/wavepool/issues/91)) is now implemented as the **Standard | Code**
switch inside the chat's workspace (see [Workspace modes](architecture.md#workspace-modes-91)): Standard keeps
Files and Browser, while Code adds Files, Changes, Tasks and Terminal over the same chat, thread, sandbox and
history. The earlier notes below describe the iteration 6 shell this was designed against:

- Both modes are views of the same chat (same thread, sandbox and history).
- The rail and the **Tools** menu don't change between modes; Back keeps returning to the chat.
- On a phone a mode switch needs a compact control (the design system's segmented control or select).

## Findings from this pass

| # | Finding | Status |
|---|---|---|
| 1 | Devices on the rail and in the phone's drawer had no accessible name: TalkBack read the initials ("LR") or nothing for This device. | Fixed: each is a button named for the device, saying **Showing** and **Online**/**Offline**. |
| 2 | Rail buttons (**Chat**, **Downloads**, **Settings**) showed which is current only by colour. | Fixed: they report selected to TalkBack. |
| 3 | On a phone **Downloads** is two taps from the chat (**Tools › Files › Downloads**). | Open: decide whether **Downloads** joins the **Tools** menu. |
| 4 | On an unfolded foldable the library has two sparkles: **Chat** on the rail and the header's sparkle, and both go to the chat home. | Open: hide the header sparkle when the rail shows **Chat** (also asked in #90). |
| 5 | The composer has no hardware-keyboard send shortcut (for example Ctrl+Enter). | Open: worth adding with the voice work in iteration 7. |

## Device checklist

These need a real Android device and can't be checked in the JVM tests. Record the device, Android
version and result for each.

| Check | Phone | Foldable | Tablet |
|---|---|---|---|
| App opens to the chat (AI on) and to the library (AI off) | | | |
| Every row of [Where the old tabs went](#where-the-old-tabs-went) reachable; Back ends on the home screen and then leaves the app | | | |
| Predictive back gesture shows the home screen behind each screen | | | |
| Fold and unfold mid-draft: draft, chat and selected device kept (also in table-top posture) | — | | — |
| Dark (default) and **Daylight**: text, borders and selected states readable in sunlight and at night | | | |
| TalkBack: rail and drawer devices read by name and state; **Tools** says expanded or collapsed; every control reachable by swiping | | | |
| Font size at the largest setting: header buttons don't overlap, composer still usable | | | |
| On-screen keyboard: the composer stays above it; the message list scrolls to the latest message | | | |
| Hardware keyboard: Tab reaches the composer, **Tools** and the rail; Enter in the menu selects | | | |
| Voice: dictate into the composer and read a reply aloud from the chat home | | | |
