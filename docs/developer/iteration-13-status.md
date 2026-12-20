# Iteration 13 status

Tracker is [#102](https://github.com/AndyW98/wavepool/issues/102): Android phone control. The
[policy review](phone-control-policy.md) (#88) records what Google Play and Android allow and the
sensitive-action taxonomy. Code is in `ai/phone`; [architecture](architecture.md) describes it.

- **Grants (#88):** each sandbox has Phone control Off (default) / Read screen / Read and act (DB 30).
  `SandboxPolicy` maps `phone_read_screen` to `PHONE_READ` and the act tools to `PHONE_ACT`. "Everything on"
  leaves it Off. Turning AI off, Settings' **Stop phone control** and the notification's **Stop** set every
  grant to Off and disable the service.
- **Reading (#86):** `PhoneControlService` (never `isAccessibilityTool`) reads the active window only when the
  tool asks, as a capped text outline (`ScreenOutline`). Password, PIN, one-time-code and card fields and
  anything the app marks sensitive are hidden. Wave Pool's own windows, the lock screen and the
  `PhoneDenylist` apps (banking, payments, password managers, authenticators) are refused. Reading needs no
  per-read prompt once granted.
- **Acting (#87):** `phone_open_app`, `phone_open_link`, `phone_tap`, `phone_type`, `phone_scroll`,
  `phone_navigate` through the `PhoneHands` port (node actions only, no gestures) and intents Wave Pool builds.
  Tap, type and open always ask, never "Always allow". Scroll and Back/Home/Recents follow the tool's approval
  unless something sensitive is on screen. Each act needs a fresh read and is refused if the app, window or
  target changed. Settings, installers, app stores and system UI may be read but never acted in.
- **Confirmations (#88):** `PhoneSensitivity` classifies ten categories plus Unsure. Intents Wave Pool builds are
  classified reliably; screen signals are heuristic and can only add categories. The question shows on the chat's
  card and as an overlay over the app in front; Stop answers it "no".

## Known limits

- Keyword and package lists are English-only and best effort.
- The last read is shared across chats, so two chats acting at once could compare against each other's read.
- `support.google.com` was unreachable here: the Play policy pages and the restricted-settings and Advanced
  Protection help pages are cited from search summaries (marked in the policy review).

## Needs a real device (nothing here ran on one)

- [ ] Enabling the service on a sideloaded install: Allow restricted settings, then Accessibility (Fold 8 Ultra).
- [ ] Android's own accessibility notice appears; Wave Pool's notification and its **Stop** work; `disableSelf`.
- [ ] Reading real apps: outline quality, app names (package visibility), protected (`accessibilityDataSensitive`)
      and `FLAG_SECURE` screens give the "can't read" message.
- [ ] Denylisted apps are refused; Settings / Play Store are readable but not actionable.
- [ ] Tap (including click-through to a clickable parent), type, scroll, Back/Home/Recents in real apps.
- [ ] Opening apps and links from the service under background-activity-start rules; launcher apps listed on
      Android 11+.
- [ ] The confirmation overlay over another app: appears, answers, timing (250 ms settle, up to 3 retries).
- [ ] A changed screen between read and act is refused; Stop during a pending confirmation denies it.
- [ ] Advanced Protection note on an Android 16 device with it on.
