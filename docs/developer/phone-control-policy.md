# Phone control: Play and Android policy review

Policy and safety review for phone control (issue #88, Iteration 13, tracker #102). It
constrains #86 (read the screen through an opt-in `AccessibilityService`) and #87 (app
navigation and actions). This page is docs only; no code changed.

Wave Pool is a private app, one person per phone, shipped as signed APKs on GitHub Releases
([releasing](releasing.md)), not on Google Play. Virtual phones are out of scope (#88).

**Review date:** 2026-12-20. Platform behaviour was read from developer.android.com reference
pages on that date. Google Play Console Help and Android Help (`support.google.com`) could
not be fetched from the review environment (host not allowed), so every claim sourced there
is marked **(search summary)**: it comes from a search-result summary of the official page,
not from reading the page. Re-read those pages before relying on them. Nothing here has been
tested on a device.

## Summary

1. **Autonomous AI agent via Accessibility is prohibited on Play unless the app is an
   accessibility tool for people with disabilities.** Wave Pool is not one, so it cannot be
   published to Play with an agentic `AccessibilityService`. Sideloaded GitHub APKs are
   unaffected by Play policy.
2. **Wave Pool must not set `isAccessibilityTool="true"`.** It would be false, and Play and
   Play Protect act on misuse. The cost is below.
3. **Not being an accessibility tool has platform consequences.** Views marked
   `accessibilityDataSensitive` (and, by documented implication, views using
   `filterTouchesWhenObscured`) hide data and reject actions from Wave Pool. On Android 16+
   they also block `dispatchGesture` taps. Banking, login and payment screens will therefore
   often be unreadable and untappable. This is a feature; do not work around it.
4. **Sideloaded installs need "Allow restricted settings"** before the user can enable the
   service (Android 13+) **(search summary)**. Onboarding must say so.
5. **Advanced Protection can block the service entirely.** Android Help says it restricts
   accessibility services to verified accessibility tools **(search summary)**. Detect it and
   explain.
6. **Taxonomy:** ten sensitive categories that always need per-action confirmation. Most
   detection is heuristic and can be fooled, so the default must be to ask.

## 1. Google Play's Accessibility API policy

Sources: [Use of the AccessibilityService API](https://support.google.com/googleplay/android-developer/answer/10964491),
[Policy announcement: October 29, 2026](https://support.google.com/googleplay/android-developer/answer/18100766),
[Permissions and APIs that access sensitive information](https://support.google.com/googleplay/android-developer/answer/16558241),
[Best practices for prominent disclosure and consent](https://support.google.com/googleplay/android-developer/answer/11150561).
All **(search summary)**.

| Question | Finding |
|---|---|
| What is permitted? | Apps whose **core purpose** is assisting people with disabilities may set `isAccessibilityTool` and designate themselves accessibility tools. Other apps may use the API only with documentation on the store listing, prominent in-app disclosure and affirmative user consent. |
| Autonomous agents | The policy page prohibits using the API to bypass Android security and privacy controls, record remote call audio, or power **autonomous decision-making agents**. Any use that lets an app autonomously initiate, plan and execute actions or decisions is described as strictly prohibited. Deterministic, rule-based automation following a static human-defined script is not prohibited. |
| Exception | Apps flagged `isAccessibilityTool="true"` are exempt from the autonomy prohibition, but only for functionality that serves the core purpose of assisting people with disabilities. A voice-activated general assistant that happens to help some motor-impaired users is given as an example of something that does **not** qualify. |
| Who qualifies as a tool? | Only apps whose primary purpose is disability support. Android's own reference says the criterion "might be defined by the installer" ([`AccessibilityServiceInfo`](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo), `android:isAccessibilityTool`). |
| Misuse of the flag | "If an app is not an accessibility tool but requests accessibility permissions and sets `isAccessibilityTool=true`, Play will reject it and Google Play Protect will block it on user devices." ([Android Developers Blog, 11 Dec 2025](https://developer.android.com/blog/posts/enhancing-android-security-stop-malware-from-snooping-on-your-app-data), fetched.) |
| Prominent disclosure | In-app, shown during normal use (not only in a privacy policy), describing the data accessed and how it is used or shared, and requiring affirmative consent. **(search summary)** |
| Permissions Declaration Form | Required in Play Console for non-tool apps, with a link to a short video showing the in-app disclosure. **(search summary)** |
| Recent change | The October 29, 2026 announcement has one line clarifying the `isAccessibilityTool` summary and disclosure requirements by app designation. Its detail is **unverified**. |
| A separate Play policy on AI agents acting on the device | None found beyond the autonomy clause above. Unverified whether another page exists. |

**Would Wave Pool qualify?** No. Its phone control is a general-purpose owner-directed AI
agent. By the policy as summarised it is both (a) not an accessibility tool and (b) the
autonomous-agent pattern the policy prohibits for non-tools. If it ever went to Play, the
safest reading is that the Accessibility-based phone control would have to ship in a separate
build that is not distributed through Play (see Recommendation 12). An owner-confirmed,
step-by-step flow might be argued as non-autonomous, but that is an interpretation, not
something the policy states. Ask Google (Play policy support) before relying on it.

## 2. Sideloading on Android 13+

Sources: [Learn about restricted settings](https://support.google.com/android/answer/12623953)
**(search summary)**, [Improve device security with Advanced Protection for Android](https://support.google.com/android/answer/16339980)
**(search summary)**, [Android 17 features](https://developer.android.com/about/versions/17/features) (fetched),
[Advanced Protection Mode](https://developer.android.com/privacy-and-security/advanced-protection-mode) (fetched),
[`AdvancedProtectionManager`](https://developer.android.com/reference/android/security/advancedprotection/AdvancedProtectionManager) (fetched).

**Restricted settings.** Android Help says some settings are restricted when an app is
installed outside an app store, and they cannot be changed until the user allows restricted
settings; some steps apply only to Android 13 and up. The steps given: Settings → Apps → the
app → ⋮ **More** → **Allow restricted settings**, following the prompts (the user may be
asked to confirm with PIN, pattern or biometrics). The page warns that with accessibility
access an app can read the screen and act on the user's behalf, and advises enabling it only
for apps the user trusts. **(search summary)**

What to tell the user, in order:

1. Install the APK from the GitHub Release.
2. Open Settings → Apps → Wave Pool → ⋮ → **Allow restricted settings** (Android 13+; the
   menu appears only after the first blocked attempt on some builds, which is **unverified**).
3. Open Settings → Accessibility → Wave Pool → turn on, and read the system consent dialog.

Unverified: exact menu names on each OEM skin; whether Android 14, 15 and 16 changed the
steps (no documentation found on the three official developer sites). Samsung One UI
specifics: nothing officially documented was found, so none are claimed.

**Android 14–17 changes relevant to us**

- Android 14 (API 34): `accessibilityDataSensitive` introduced (section 3).
- Android 16 (API 36): that flag also blocks `dispatchGesture` taps from non-tools
  ([Tapjacking guide](https://developer.android.com/privacy-and-security/risks/tapjacking), fetched).
- Android 17: Advanced Protection Mode (AAPM) is an opt-in security configuration that
  includes blocking app installation from unknown sources, restricting USB data signalling and
  mandating Play Protect scanning; apps can read the state with
  `AdvancedProtectionManager.isAdvancedProtectionEnabled()` (API 36)
  ([Android 17 features](https://developer.android.com/about/versions/17/features)).
- Advanced Protection and accessibility: Android Help says it "restricts accessibility
  services to verified accessibility tools" **(search summary)**. A user community thread
  reports that general automation apps are excluded; that is user-generated and not
  authoritative. Practical result: with Advanced Protection on, expect that Wave Pool's
  service cannot be enabled. Surface this instead of looping the user through settings.
- "Enhanced confirmation mode" (believed, not confirmed, to be the platform mechanism behind restricted settings): the
  API reference page could not be located on developer.android.com, so its details,
  including any app-visible API, are **unverified**.
- Android 17 delays SMS containing WebOTP codes by three hours for apps that are not the
  intended recipient ([behaviour changes](https://developer.android.com/about/versions/17/behavior-changes-all),
  fetched). That concerns SMS provider reads, not the screen, so it should not affect
  accessibility reading of an SMS app's window; **unverified on a device**.

## 3. Platform limits

All from developer.android.com reference pages (fetched 2026-12-20) unless marked.

**Service capabilities and what is exposed**

- `canRetrieveWindowContent` must be `true` in the service's XML config to inspect the UI
  tree; it cannot be changed at runtime, and it is required for
  `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`
  ([`AccessibilityServiceInfo`](https://developer.android.com/reference/android/accessibilityservice/AccessibilityServiceInfo)).
- The tree is `AccessibilityWindowInfo` / `AccessibilityNodeInfo`. The docs warn that the
  service may be unaware when the hierarchy changed and a node may be outdated
  ([`AccessibilityService`](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)).
  The design must re-read before acting.
- Text, content descriptions, state and actions come from what each app chooses to expose.
  Custom-drawn UIs, games, WebViews with poor semantics and Canvas content may expose little
  or nothing. Handle "no usable outline" as a normal result (#86 "unsupported-app handling").
- `AccessibilityNodeInfo.isPassword()` (API 14) reports "whether this node is a password."
  It relies on the app marking the field; non-standard fields may not be flagged.
  Redact flagged fields and treat any unflagged field on a sign-in screen as sensitive.

**Actions**

- `performGlobalAction(int)` (API 16): back, home, recents, etc. at any moment. The ids give
  no information about availability; use `getSystemActions()`.
- `dispatchGesture(...)` (API 24): needs `canPerformGestures="true"`. It dispatches "as if
  performed directly on the screen by a user", cancels any gestures in progress (including
  the user's), and may be affected by magnification and explore-by-touch. The docs suggest a
  tap fallback when `ACTION_CLICK` fails on a clickable element.
- Prefer `AccessibilityNodeInfo.performAction(ACTION_CLICK)` before coordinates, as the
  [service guide](https://developer.android.com/guide/topics/ui/accessibility/service) shows.

**Secure surfaces**

- `FLAG_SECURE` windows are excluded from screenshots and non-secure displays
  ([`WindowManager.LayoutParams`](https://developer.android.com/reference/android/view/WindowManager.LayoutParams)).
  `takeScreenshot` fails with `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW` when "the window contains
  secure content." Whether the *node tree* of a `FLAG_SECURE` window is still readable is not
  stated in the reference pages read; **unverified**, so test on a device and treat as
  unreadable if the tree is empty. Do not use `takeScreenshot`/`canTakeScreenshot`; #86 only
  needs a text outline.

**`accessibilityDataSensitive` (API 34)**

- `View.setAccessibilityDataSensitive(int)` "specifies whether this view should only allow
  interactions from `AccessibilityService`s with the `isAccessibilityTool()` property set to
  true". Values: `YES` (only tools), `NO` (all services), `AUTO` (system decides)
  ([`View`](https://developer.android.com/reference/android/view/View)). The node-side getter
  is `AccessibilityNodeInfo.isAccessibilityDataSensitive()` (API 34).
- Meaning for Wave Pool (non-tool): on views marked sensitive, "only services that declare
  `isAccessibilityTool="true"` can read the view's data or perform accessibility actions on
  it", and on Android 16+ it "also blocks simulated touch gestures injected with
  `dispatchGesture`" ([Tapjacking guide](https://developer.android.com/privacy-and-security/risks/tapjacking)).
  Apps using `filterTouchesWhenObscured="true"` get this implicitly, and Google recommends
  it for login, payment and personal-data screens
  ([blog](https://developer.android.com/blog/posts/enhancing-android-security-stop-malware-from-snooping-on-your-app-data)).
  How blocked data appears to a service (empty node, missing node, failed action) is **not
  documented in the pages read**; the implementation must treat missing or empty nodes and
  `false` action results as "blocked" and stop, not retry with another route.
- `isAccessibilityTool` also has a user-facing effect: "If this flag is false, system will
  show a notification after a duration to inform the user about the privacy implications of
  the service." Expect this system notification; don't try to suppress it.

**Apps that block accessibility.** Beyond the above, apps may detect accessibility services
and refuse to run (a common anti-malware stance among banking apps). That is app behaviour,
not documented platform behaviour; **unverified** here. Wave Pool should not try to hide the
service or evade detection. Report "app does not allow screen reading" and fall back to
asking the owner.

## 4. Sensitive-action taxonomy

Every category below needs the owner's **per-action confirmation, every time**. There is no
"always allow" for any of them, not even in a "Read and act" grant. The confirmation must show
what will happen in plain words (app, target, content) and the owner confirms in Wave Pool's
own UI, not by anything the agent or the target app can render.

| # | Category | Examples | Detection signals | Reliability |
|---|---|---|---|---|
| 1 | Sending messages or email | send in Messages, WhatsApp, Gmail; share-sheet send | Intents `ACTION_SEND`, `ACTION_SENDTO`, `ACTION_SEND_MULTIPLE`; target packages in messaging/email categories; button text/content description "Send", "Post", "Reply", send icon descriptions | Intents: reliable. Packages: needs a maintained list. Button text: heuristic, localisable, icon-only buttons often unlabeled. |
| 2 | Calls | dial, answer, video call | `ACTION_CALL` (needs `CALL_PHONE`; Wave Pool should not request it), `ACTION_DIAL`; dialer/InCallUI packages; "Call", "Dial" labels | Intents: reliable. UI: heuristic. |
| 3 | Purchases and payments | checkout, Pay, in-app purchase, transfer, tip | Payment/wallet/shopping/banking packages (denylist); Play Store purchase sheet; labels "Buy", "Pay", "Place order", "Subscribe", currency symbols near a button | Heuristic. Merchant apps look like any app. Treat any screen with currency amounts plus a primary button as suspect. |
| 4 | Deleting data | delete file, empty trash, clear data, uninstall, factory reset, delete account | `ACTION_DELETE`; labels "Delete", "Remove", "Clear", "Erase", "Reset", "Empty"; Settings storage screens; destructive-styled dialogs ("This can't be undone") | Heuristic. Wording varies by language and app. |
| 5 | Account and security changes | change/reset password, 2FA, sign-in, sign-out, recovery, linked accounts | Any node with `isPassword`; screens from account/Google-account packages; labels "Password", "Verification", "Sign in", "Security", "Recovery"; Settings → Passwords/Accounts | Password fields: reliable only when the app marks them. Rest: heuristic. |
| 6 | Installing or uninstalling apps | Play Store Install, APK installer, uninstall | `ACTION_INSTALL_PACKAGE`, `ACTION_VIEW` of `.apk`/market URLs, `ACTION_DELETE`/`ACTION_UNINSTALL_PACKAGE`; packages: Play Store, package installer | Intents and installer packages: reliable. Store listings in other stores: heuristic. |
| 7 | Changing system settings | Wi-Fi, Bluetooth, airplane mode, developer options, default apps, location | `android.settings.*` intents; Settings package (`com.android.settings` and OEM variants); quick-settings panel | Package match is fairly reliable; OEM variants and "Settings-like" screens in other apps are heuristic. |
| 8 | Granting permissions | runtime permission dialogs, accessibility/notification-listener/device-admin enable, "display over other apps" | Permission-controller package; system dialogs; Settings → special access screens; Allow/While using the app buttons | Dialog package is reliable; custom in-app "Allow" prompts are heuristic. Never let the agent grant itself or any app anything. |
| 9 | Sharing files externally | share sheet, upload, "Anyone with the link", send attachment, export | `ACTION_SEND*` with a `content://` URI; chooser (`ACTION_CHOOSER`); labels "Share", "Upload", "Attach", "Copy link" | Intents: reliable. UI: heuristic. |
| 10 | Anything else irreversible or outward-facing | posting publicly, accepting terms, joining/leaving groups, RSVP, submitting a form | Primary buttons "Submit", "Post", "Confirm", "Accept", "Agree" | Heuristic. |

**What can be detected reliably.** Only actions Wave Pool itself initiates through
**intents** are reliably classifiable: it chooses the action, data and target package, so a
fixed intent-action allow/deny table applies before launch. Prefer intents (#87 already
does) because they also make the user's confirmation specific ("Send this text to X in
Messages").

**What is heuristic and can be fooled.** Anything inferred from the screen:

- Button text and content descriptions can be missing, icon-only, translated, abbreviated or
  misleading. An app (or a web page in a WebView) can label a payment button "Continue" or
  "OK".
- A hostile page or message can try to steer the agent ("press the blue button") and can
  present text that looks like a safe label while the action is destructive (prompt injection
  through screen content).
- Layout shifts between the read and the tap: the node tree may be stale (see section 3), so
  the tap hits a different control than the one classified.
- Package categories need maintenance and are wrong for new, rebranded or regional apps.

So the design must **default to asking when unsure**:

1. Classify at two points: before launching an intent, and again immediately before each tap
   or type on a freshly re-read tree.
2. Unknown package, unreadable node, empty tree, currency symbol, password field, or any
   keyword match anywhere on the screen → **ask**, not act.
3. Only a short, known-safe set (scroll, back, home, open an app, tapping inside Wave Pool's
   own allow list of low-risk apps) may run without a prompt, and only when the grant is
   "Read and act". Anything outside that set asks.
4. Screen text is untrusted data. It must never change the grant, the confirmation or the
   classification, and the confirmation text is generated by Wave Pool from the pending
   action, not copied from the screen.
5. Confirmation never auto-expires into approval, and an action approved once is not reused
   for a different target or later step.

## 5. Recommendations for Wave Pool

Implementation should follow these, in the order #86, #87, #88.

1. **Three grants per sandbox, default Off:** Off, Read screen, Read and act. Read and act
   includes Read. The grant lives with the sandbox policy, is checked in `SandboxPolicy` on
   every phone tool call (fail closed for unknown tools), and requires the AI master switch.
   Turning the master switch off, or deleting the sandbox, also revokes it.
2. **Ask the owner for Accessibility only when needed.** Do not request it at install or at
   first run. Show the enable flow from the sandbox grant screen.
3. **Disclosure before the system dialog**, in Wave Pool's own UI, with affirmative consent
   (a button, not a pre-ticked box), even though Play does not govern sideloads. Suggested
   wording:
   > "Wave Pool can read the text on your screen and, if you allow it, tap and type for you.
   > What it reads is sent to the AI provider you have set up (or stays on this device if you
   > use an on-device model). It will ask before sending messages, spending money, deleting
   > things or changing accounts, security or settings. Password fields are never read. You
   > can stop it at any time."
   Say who receives screen text for the *current* provider; do not word it generically.
4. **Onboarding for sideloaded installs:** explain Allow restricted settings, then the
   Accessibility toggle (section 2). Detect Advanced Protection with
   `AdvancedProtectionManager` (API 36) and explain that the service may be blocked there.
5. **Manifest flags:** `canRetrieveWindowContent=true`; `canPerformGestures` only once #87
   needs it; **never** `isAccessibilityTool=true`; no `canTakeScreenshot`; no
   key-event filtering; narrow `accessibilityEventTypes` and
   `notificationTimeout`. Do not set `packageNames` to hide behaviour.
6. **Visible indicator:** while the service is reading or acting, show a persistent
   notification with **Stop** (the #86 observation notification), plus an in-app banner.
   Stop ends the session and revokes the temporary read state immediately.
7. **Kill switch:** one control in Settings and in the notification that sets every sandbox
   grant to Off and calls `disableSelf()`. The master switch must have the same effect.
   Provide an in-app way to open the system Accessibility settings to remove the service.
8. **Read only on demand.** Build the outline when a tool call asks for it, not from a
   running event stream stored anywhere. Cap depth and size. Redact `isPassword` nodes and
   nodes where `accessibilityDataSensitive` blocks content; treat empty/blocked as "this app
   doesn't allow it" and tell the owner, never retry through another path
   (screenshot, gesture coordinates, OCR).
9. **Logging without screen contents.** The sandbox activity log records tool, package name,
   action category, outcome and whether the owner confirmed, never node text, typed text
   or outlines. Log redacted descriptions of confirmed actions only (e.g. "Sent message in
   Messages"), subject to the same redaction as other tool logs. Screen text sent to a cloud
   model is what the model needs and no more; apply the same sandbox policy.
10. **Confirmations:** the taxonomy in section 4, enforced in code at the tool layer, not by
    prompting the model. No "always allow" for categories 1–10. Confirmation UI is Wave Pool's
    own, with the app name and a plain-language summary; fall back to ask when classification
    is uncertain. Add tests with fakes (Robolectric cannot run a real
    `AccessibilityService`; device validation needed).
11. **Denylist (default, owner can extend, never shrink for the first three):** banking and
    payment apps and wallets; password managers; authenticator/OTP apps; the system
    Settings, permission controller and package installer (read-only is fine, acting is
    not); the Play Store (install/uninstall); Wave Pool itself (no self-modification of
    grants); device-admin and security apps. Match by package name from a shipped list;
    unknown packages in a financial or security category follow the same rule. The list is
    best effort and cannot be complete.
12. **If ever published to Play:** the Accessibility phone-control feature must not ship in
    the Play build unless Google confirms an allowed path. Options: a separate flavour for
    GitHub APKs only, with the service and its declaration omitted from the Play build; do not
    set `isAccessibilityTool`; complete the Permissions Declaration Form and in-app
    disclosure if any Accessibility use remains; intent-based launching (#87's first choice)
    needs none of this. Do not claim disability purpose to qualify.
13. **No virtual phone** (#88): act only on the real, visible screen. No hidden virtual
    display, no background screen scraping, no acting while the screen is off or locked, and
    no screen sharing to another device.
14. **Prefer intents and official APIs** (#87) and keep Accessibility tap/scroll/type as the
    labelled fallback, since gestures cancel the user's own touches and may be blocked
    (Android 16+).
15. **Stop on interference.** If the user touches the screen, the app changes unexpectedly,
    a permission or system dialog appears, or the re-read tree no longer matches the plan,
    pause and ask. Rate-limit actions and cap steps per run.
16. **Document for users** in `docs/user-guide/`: what it reads, what it never does, the
    grants, restricted-settings steps, how to stop it, and that banking and similar apps may
    be unreadable by design.

## What could not be verified

- Full text of the Play Accessibility policy, the Play sensitive-permissions page, the
  prominent-disclosure page, the October 29, 2026 announcement and the Android Help pages on
  restricted settings and Advanced Protection: `support.google.com` was not reachable from
  the review environment, so these rest on search summaries.
- Whether Play has any other policy aimed at AI agents operating a device.
- Android 14, 15, 16 changes to the restricted-settings steps; "enhanced confirmation mode"
  API details; OEM (including Samsung One UI) specifics.
- How a blocked `accessibilityDataSensitive` view appears to a non-tool service; whether the
  node tree of a `FLAG_SECURE` window is readable.
- Behaviour of real apps that detect or block accessibility services.
- Everything in this review is untested on a device.
