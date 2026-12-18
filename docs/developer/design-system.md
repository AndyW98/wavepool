# Design system

Wave Pool's UI uses a small, compact design system: quiet surfaces, 1dp hairline borders, tight
spacing and compact controls (in the spirit of Linear, GitHub Primer and Claude Code), on top of the
existing palettes. The teal **Still Water** palette stays the default.

## Tokens (`ui/theme`)

| Token | Where | Values |
|---|---|---|
| Colours | `Sw.*` from the current `SwPalette` (`Palettes.kt`) | surfaces `Rail < Sidebar < Content < Card < CardHigh < Elevated`, `Text`, `TextDim`, `TextMuted`, `Accent`, `AccentDeep`, status colours |
| Borders | `Sw.Border` (the palette's hairline), `Sw.BorderStrong` (open or focused controls), `SwBorder.width` = 1dp | |
| Spacing | `SwSpace` | `xxs` 2, `xs` 4, `sm` 8, `md` 12, `lg` 16, `xl` 24, `xxl` 32 dp |
| Corners | `SwRadius` | `sm` 6 (segments, menu rows), `md` 8 (controls), `lg` 10 (cards), `xl` 14 (sheets) dp; shapes `control`, `segment`, `card` |
| Sizes | `SwSize` | `minTouch` 48dp, visible `control` height 36dp, `icon` 18dp |
| Type | `MaterialTheme.typography` (`Theme.kt`) | compact scale: body 14/20sp, body large 15/22sp, captions 12/17sp, semibold titles; sizes in sp so the system font scale applies |

Never hard-code colours: use `Sw.*`. Prefer the tokens to one-off `dp` values in new UI.

### Contrast

Every palette meets WCAG AA for body text (4.5:1): `Text` and `TextDim` on every surface including
menus (`Elevated`); `TextMuted`, `Accent` and the status colours (`Danger`, `Warning`, `Online`) on the
page and card surfaces; `OnAccent` on `Accent`; `Text` on `AccentDeep` (selected segments).
`PaletteContrastTest` computes the ratios with `Contrast.ratio` and fails with the offending pair, so a
new or changed palette can't regress. If a muted colour fails, move it towards `TextDim`; if an accent
fails on the light theme, darken it.

## Controls (`ui/components/Controls.kt`)

| Control | Use for | Accessibility |
|---|---|---|
| `SwCard` | a group of settings or related rows (`SettingsCard` is a `SwCard`) | plain container |
| `SwSettingRow` | title + supporting text with a control on the right | 48dp minimum height |
| `SwToggleRow` | on/off settings (`ToggleRow` in Settings) | the whole row is the switch (`Role.Switch`), one TalkBack stop |
| `SwSegmented` | a short single choice, 2–5 options | `selectableGroup`, each segment `Role.RadioButton` with selected state, 48dp touch target around a 36dp track, optional group `contentDescription` |
| `SwSelect` / `SwSelectButton` | longer or dynamic choices instead of Material's boxy exposed drop-downs and text buttons | `Role.DropdownList`, "Expanded"/"Collapsed" state, 48dp touch target; the label and value are one text node (`"Voice · Michael"`) |
| `SwMenu` / `SwMenuItem` | drop-down and overflow menus | rows with `selected` set are choices: a check marks the current one and TalkBack reads "selected" |

Rules of thumb:

- A choice with a few fixed options → `SwSegmented`. A choice that may grow, comes from the network, or
  has long labels → `SwSelect`. Many independent options that need to wrap → keep `FilterChip`s.
- Long-running actions still use `ProgressButton`.
- Keep the visible text and semantics when swapping a control: UI tests find controls by text and role.

## Where it's used

The shell's header Tools menu (`ToolsMenuButton`, an `SwMenu`), Settings (cards, toggle rows, the playback, lock, download, approval and connection-type segmented
controls, the quality, speech, voice and model selects) and the assistant chat (connection and sandbox
selects, chat, message and context menus). Other screens still use Material controls directly and can move
over as they are redesigned (#65).

## Checking it

`ControlsTest` (Robolectric) covers roles, selection, states and touch targets. Render screens with
`scripts/render-screens.sh` and check both a dark palette and Daylight. TalkBack reading order, font
scaling at 200% and real touch feel need a device.
