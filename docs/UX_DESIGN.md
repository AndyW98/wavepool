# Stillwater — End-to-end UX and screen design

!!! warning "Historical (Stillwater)"
    This page is Stillwater's music-first plan from before Wave Pool was forked, kept for reference only.
    The features it plans (sheet music, scores, play-along, concerts, music labels) have been removed from
    Wave Pool, and the musician acceptance checklists it mentions are gone. It doesn't describe Wave Pool's
    direction: see the [product note](DESIGN.md).

**Status:** Proposed final-state UX, for owner and musician review. **Not** an implementation claim or pixel-perfect approved design. Based on the December 1 central design contract, roadmap, existing architecture/decisions, and GitHub issues. Desktop remains backlog.

![Screen inventory](design/screen-inventory.svg)

[Open the screen inventory directly](design/screen-inventory.svg)

## Product and navigation

**Musician-first, general-purpose underneath.** The default Android experience should make music workflows effortless without hiding ordinary videos, books, notes, and peer files.

**Proposed primary navigation:** **Library** (All files / Music / Videos / Documents / Shared) · **Concerts** · **Practice** · **More** (recordings, downloads, settings). AI is reached contextually or through an optional entry in More when enabled; it does not require a permanent top-level tab. Navigation labels and exact information architecture require owner sign-off.

**Adaptive layout:** phone bottom navigation and single-column content; tablet side rail, optional two-pane lists/detail, landscape two-page score layout. Concert Mode removes nonessential navigation.

## Screen inventory and interactions

| # | Screen | Entry and primary actions | Empty/error and important states | Iteration |
|---|---|---|---|---|
| 1 | Library home | Open app; browse local folders, search, recent, filters, sources | Empty library → import; offline peers identified | 1 |
| 2 | Add/import | Add; file picker, link, photo/scan, shared peer; choose content role | Import progress, cancel, duplicate, unreadable PDF | 1/4 |
| 3 | Music library | Music filter; repertoire, instrument metadata, custom groups, upcoming/past concert links | No metadata → optional edit, never block reading | 1 |
| 4 | Score reader | Tap PDF/MusicXML; resume, zoom, page, two-page, annotate, print/share | Missing peer → clear unavailable state; no silent download | 1/3 |
| 5 | Annotation tools | Stylus or edge handle; pen, highlight, selection/partial erase, undo, layers | Hide on dismissal; no shrinking page; edits remain visible | 1 |
| 6 | Concerts index | Concerts tab; upcoming/past, new, duplicate, archive | Empty → create concert | 2 |
| 7 | Program builder | Concert → edit; add from music library, drag reorder, remove from program | Removing from program does not delete original file | 2 |
| 8 | Concert Mode | Start concert; full score, manual/pedal turns, next piece, exit | Starts score at page 1; safe manual override; offline | 2 |
| 9 | Recording | Reader menu or concert tools; start, stop, markers, level check, linked recordings | Microphone denied / storage low / interrupted → recovery | 2 |
| 10 | Practice player | Score → Practice; range selection, loop, tempo, count-in, cursor | Audio unavailable → score still readable; no mandatory timer | 3 |
| 11 | Score editor | Tap a note; pitch/rhythm edit, properties, measures; undo | Conversion uncertain → user correction, preserve source | 3 |
| 12 | AI score conversion | Add → Scan to music / score action; camera/PDF → preview → conversion → review → save | Offline/AI-off → unavailable explanation; no fabricated accuracy | 4 |
| 13 | Shared devices | Library source picker / settings; allowlist, peer browsing, explicit download | Peer offline; no anonymous discovery or auto-copy | Foundation |
| 14 | Versions | File details → history; originals, immutable annotations, restore/open version | Conflicts and missing versions handled without data loss | Foundation |
| 15 | AI assistant | Optional More/contextual action; text/voice, provider, action approval | AI master switch off → entry hidden; no unauthorized actions | Foundation |
| 16 | Model manager | Settings → AI; defaults, advanced HF search/import, use, remove | Download/progress/cancel; confirm remove; no redundant Installed badge | Foundation |
| 17 | Settings | Appearance, library, sharing, AI, models, backups, security, audio | Disabled AI options not misleading; errors actionable | Foundation |

## Primary user journeys

### A. First-time musician setup
Open Library → **Add** → choose PDF from Android picker → **Sheet music** role → optional instrument/group → save → open score → annotate with stylus → close → reopen and resume with annotation intact. **Acceptance:** works offline; no AI account or forced conversion.

### B. Prepare and play a concert
Music library → **Concerts** → create upcoming concert → **Add music** → choose pieces → reorder program → pre-concert check (files local, screen, battery, pedal, recording if desired) → **Start Concert Mode** → score starts on page one → pedal/manual page turns → next piece → exit → concert becomes past after event. **Acceptance:** no accidental edits or modal interruptions during performance; local availability clear.

### C. Interactive practice
Open MusicXML → Practice → select bars → loop → tempo → optional count-in → pause → tap incorrect note → edit graphically → save a version. **Acceptance:** score and playback remain synchronized where supported; no forced practice timer.

### D. Convert a paper score
Import photo or PDF → select **Convert to MusicXML** (AI/OMR available and approved) → show progress → compare source and generated notation → tap notes to correct → save editable result alongside original. **Acceptance:** never overwrite source; no claims of perfect OMR; explicit provider/privacy choice for remote processing.

### E. Browse another device
Library → select allowlisted peer → browse source-specific files → stream/open supported media → optionally **Download to this device**. **Acceptance:** viewing is not a permanent library copy; unavailable peers have a recovery state.

### F. Ordinary document or video
Library → All files / Documents / Videos → open → read/watch/annotate where applicable → resume. **Acceptance:** music-specific actions do not intrude on ordinary content.

### G. Optional AI and voice
Settings → enable AI → choose on-device or configured connection → select default model or advanced HF download → assistant chat/voice → approve any consequential action. **Acceptance:** AI off means core app fully usable; model downloads are explicit; TTS choice can balance quality and speed.

## Interaction rules and visual design

- **Palette:** charcoal surfaces, turquoise primary accent, readable score pages, customizable theme tokens. Use existing `Sw.*` tokens; high contrast and large touch targets.
- **Contextual UI:** reader toolbar floats over content on stylus/edge reveal; concert controls hide by default; recording stays in a menu until active; avoid duplicated status indicators.
- **Content roles:** PDF format and sheet-music role are distinct. A book may be annotated but should not show practice playback or score conversion by default.
- **Provenance:** visually distinguish local from peer items; source selection must never silently merge local and remote rows.
- **Safety:** concert-critical features work offline, protect against accidental exit and data loss, and permit manual page turns.
- **Accessibility:** text labels accompany icons, large tap areas, clear focus/keyboard navigation, screen-reader descriptions; stylus-only shortcuts need touch alternatives.
- **State design:** include empty, loading, downloading, offline, error, permission-denied, and recovery states for each destination; avoid blank screens.

## Navigation and state transitions

```mermaid
flowchart TD
    L[Library] --> I[Import / classify]
    L --> M[Music library]
    L --> D[Documents and videos]
    L --> P[Allowlisted peer]
    M --> R[Score reader]
    M --> C[Concerts]
    C --> B[Program builder]
    B --> CM[Concert Mode]
    R --> A[Annotation tools]
    R --> PR[Practice player]
    PR --> E[Graphical score editor]
    I --> O[Optional AI / OMR conversion]
    O --> E
    L --> S[Settings]
    S --> AI[Optional AI and model manager]
    P --> R
```

## Engineering handoff and unresolved choices

**Source-of-truth precedence:** `docs/DESIGN.md` and confirmed owner decisions govern product intent; `AGENTS.md` governs engineering constraints. Check `docs/ROADMAP.md` for iteration labels and musician usability gates. Relevant issues: #18, #19, #23–#33, #36, #40, #48–#52, #60, #62–#68, #71–#74.

**Needs explicit review:** final navigation/tab structure; typography, icon and logo; exact phone/tablet responsive breakpoints; how AI-off interacts with on-device OMR; concert-mode notification policy under Android restrictions; exact source-to-score comparison UI; peer collaboration write permissions; which advanced tools are in the first usable release. Do not infer these are approved merely because illustrated.

**Review protocol:** have the musician walk through journeys A–C using a prototype or APK without coaching, record friction in `docs/testing/MUSICIAN_ACCEPTANCE.md`, and obtain owner sign-off before implementing disputed UI choices.
