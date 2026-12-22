# Settings

Open with the gear at the bottom of the rail (tablet) or in the drawer (phone).

Settings is split into pages. On a phone the pages are a row of tabs you can scroll sideways; on a
tablet or an unfolded foldable they're a list on the left with the page beside it. Settings
reopens on the page you looked at last.

![Settings on a tablet](../assets/screens/tablet-settings.png){ .screen }

![Settings on a phone](../assets/screens/phone-settings.png){ .screen }

| Page | What's there |
|---|---|
| **General** | **Appearance**: colour theme (below), applies instantly. **Privacy**: App lock and Hide in recent apps (below). |
| **Library & playback** | **Playback**: Play next automatically · Picture-in-picture · Double-tap skip (5/10/15/30 s). **Recording**: **Keep recording with the screen off** lets a reader recording continue with the screen off or the app in the background, with a notification and **Stop** (off by default), see [Record audio](record-audio.md#keep-recording-with-the-screen-off). **Page-turn pedal**: the keys that turn pages in the PDF reader, and **Swap directions**, see [Reading PDFs](reading-pdfs.md#turn-pages-with-a-pedal-or-keyboard). **Annotation toolbar**: which edge carries the handle that shows the reader's drawing tools (Left, Right or Both), see [Draw on PDFs](draw-on-pdfs.md#the-floating-toolbar). **Notes**: **Load web pictures** in Markdown notes (off by default), see [Markdown notes](notes.md#pictures-from-the-internet). **Watched folders**: folders whose new videos are added automatically (below). **Library storage**: where files are kept, counts, and **Manage storage**. |
| **Devices** | **Your devices**: devices you've added (online status, ⊖ to remove) and **Keep sharing in the background**, see [Your other devices](devices.md). **Add a device**: Wave Pool installs found on your network, with **Add**. |
| **Downloads** | **Downloads**: Simultaneous downloads · Wi-Fi only · Download subtitles · Default quality, see [Downloads](downloads.md). **Link downloader**: yt-dlp version and when it last checked for updates (it updates itself once a day on Wi-Fi); **Update yt-dlp** updates now. |
| **AI** | The **AI assistant** switch. With it off, this is the only thing on the page. With it on: the large **Optimize my AI** card, which finds and sets up the best AI for this device (see [Optimize my AI](ai-assistant.md#optimize-my-ai)), model connections (**Add connection** lists OpenRouter, Gemini, ChatGPT, Claude, on this device and your own server, with step-by-step instructions; see [Connect a provider](ai-assistant.md#connect-a-provider)), custom instructions, browser home page, approvals and data deletion (see [AI assistant](ai-assistant.md)), **Sandboxes** (create, rename and delete sandboxes, the network, library, code, browser and on-device model only settings of each, and each sandbox's **Activity**; see [Sandboxes](ai-assistant.md#sandboxes) and [Sandbox activity](ai-assistant.md#sandbox-activity)), **Hosts** (OpenCode on another computer or in Termux, and each sandbox's **Runs on**; see [Run a sandbox's chats in OpenCode](ai-assistant.md#run-a-sandboxs-chats-in-opencode)), plugins, and **What do you want to use it for?**: the on-device uses (**Isolate a part in recordings**, **Speak to the assistant**, **Transcribe recordings**, **Read aloud**, **Chat on this device**, **Live speech recognition**), each with its model's download size: set up (the button fills with the download progress), Wi-Fi-only downloads, use your own file (**Customise models**), delete (see [Isolate a part](isolate-your-part.md), [Speech to text on this device](ai-assistant.md#speech-to-text-on-this-device) and [Transcribe recordings](transcribe-recordings.md)). **Speech** chooses where speech to text and text to speech run, including **On this device** for both, plus the voice model, voice and **Speaking speed** for text to speech, and **Compare voices** (see [Read aloud on this device](ai-assistant.md#read-aloud-on-this-device)). |
| **Backup** | **Backup & restore**, see [Backup & storage](backup-and-storage.md). |
| **About** | The app version, [updates from GitHub](install.md#check-for-updates-in-wave-pool), and **Open-source licences**: the engines built into the app (BSRoformer.cpp, ggml, whisper.cpp, sherpa-onnx and ONNX Runtime) and the on-device models it can download, each with its licence and a link. Also **Debug mode** (see [Troubleshooting](#troubleshooting)). |

![The AI page](../assets/screens/tablet-settings-ai.png){ .screen }

Places that send you to Settings, such as "Add a connection in Settings → AI." in the assistant's
chat, open the right page directly.

## Colour themes

| Theme | Look |
|---|---|
| **Still Water** (default) | Slate greys with a calm teal accent |
| **Minimal Pro** | Deep blue-grey with a clear teal accent |
| **Minimal Pro Light** | The light version, with a deeper teal so text and icons stay readable |
| **Midnight Indigo** | Deep blue with periwinkle |
| **Royal Purple** | Royal purple with a lilac-purple accent |
| **Royal Blue** | Deep royal blue with a bright blue accent |
| **Plum** | Dark purple with pink |
| **Forest** | Dark green with fresh green |
| **Ember** | Warm charcoal with orange |
| **AMOLED Black** | True black (saves power on OLED screens) with soft blue |
| **Daylight** | Light theme with deep teal |

If you picked a theme before, you keep it; Still Water applies if you never chose one. Every theme keeps text readable: body and secondary text meet the WCAG AA contrast level on all
surfaces, and the outlines of fields and controls are visible against them. On/off settings switch when you tap anywhere on their row, and short choices (such as
**Double-tap to skip** or **Simultaneous downloads**) are compact segmented controls.

<div class="grid-2" markdown>
![Daylight](../assets/screens/tablet-daylight.png){ .screen }

![Plum on a phone](../assets/screens/phone-plum.png){ .screen }
</div>

## Watched folders

**Watch a folder…** → pick a folder (e.g. `DCIM/Camera`) → choose:

- the **library folder** its videos go into;
- **Copy into the library** (off = videos stay where they are and are only linked);
- **Add videos already there** (off = only videos that appear from now on).

Only videos and PDFs are picked up, not the subtitles, artwork or other files next to them.
For a folder you watched before PDFs could be added, the PDFs already in it are only added if you
chose **Add videos already there** for it; otherwise only PDFs that appear from now on join.
Wave Pool checks when the app starts and every few hours; ↻ scans now. Each file is added once:
if you delete one from the library, it isn't added again. ⊖ stops watching (videos stay).

## Privacy

- **App lock**: Wave Pool asks for your fingerprint, face or screen lock when opened, either
  **immediately**, **after 1 minute** or **after 5 minutes** away. It uses Android's own lock (no
  separate PIN), so your device needs a screen lock. You confirm once when turning it on, so you can't
  lock yourself out by accident.
- **Hide in recent apps**: the app switcher shows a blank card instead of your library. This
  also blocks screenshots in Wave Pool.

## Library storage

The library folder is the app's own storage (typically
`/storage/emulated/0/Android/data/app.wavepool/files`):

```
library/unsorted/…    library/f<number>/…   (videos, one directory per folder)
thumbnails/…          subtitles/<video>/…
```

Folders live in the app's database, so directory names are numbers. Manage videos from inside the app.

## Troubleshooting

**Debug mode** (off by default) shows extra details for troubleshooting. With it on, the assistant's
browser menu has **Browser details**: the Android System WebView version, whether separate browser
storage is supported, the browser's size and visibility, the current address and load progress, and
the last loading error. **Copy** puts the details on the clipboard so you can paste them into a bug
report.

