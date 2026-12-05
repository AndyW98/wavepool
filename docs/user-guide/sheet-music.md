# Sheet music

Open a PDF score in the reader. Wave Pool keeps your notes in separate ink layers and saves each
version with its date, device, and optional name. The PDF you added stays intact.

![A sheet-music PDF with the ink toolbar and the selected Concert version on a tablet](../assets/screens/tablet-reader-ink.png){ .screen }

## Draw and save a version

1. Tap **Draw**, or the small handle on the screen edge, to open the toolbar. Choose one of the three pens, the highlighter, or the eraser.
2. Use **Undo** and **Redo** for draft edits. You can erase an earlier version's ink while making
   a new version. The earlier version keeps its original markings.
3. Tap **Save version** to name this branch of the score. Leave the name blank for an unnamed
   version. Wave Pool also saves unnamed drafts after two minutes without drawing, when you
   leave the reader, and when the app goes into the background.

### Erase ink

The toolbar has one eraser. Its menu (the arrow beside the eraser, which names the mode in use)
switches between two modes, and Wave Pool remembers the one you used last:

- **Stroke eraser** removes the whole stroke you touch.
- **Partial eraser** removes only the part you rub over and keeps the rest, splitting a stroke in
  two when you erase its middle. Choose **Small**, **Medium** or **Large** for how much each pass
  removes. The size is the same on the page at any zoom.

Both modes erase ink only, never the PDF or its printed markings, and the remaining ink does not
move. **Undo** and **Redo** work in both modes. Erasing earlier versions' ink works the same way in either mode:
the earlier version keeps its markings, and the new version records what you erased.

### The floating toolbar

The toolbar is hidden when you open a score, so the music gets the whole screen. A small handle sits
on the edge of the screen. Tap it to show the toolbar and turn drawing on, and tap it again, or the
arrow at the end of the toolbar, to hide it and turn drawing off. The toolbar floats over the page:
opening or closing it never moves, resizes or rezooms the score, and it stays put while you draw.

Choose which edge carries the handle in **Settings > Library & playback > Annotation toolbar**:
**Left**, **Right** (the default) or **Both**. Concert Mode hides the handle and keeps drawing off.

Wave Pool doesn't open the toolbar when you pull a stylus out of its holder. Android has no standard
event for that, so use the handle.

## Pick a version

Use the version picker on the reader's top bar to open **Original** or a saved version. When a score
opens, Wave Pool chooses the newest version from this device or an online peer. That selection stays
fixed while you play.
Choose an earlier version and draw to start another branch from it.

Wave Pool matches identical original PDFs by SHA-256, even when the copies have different
names. Your allowlisted devices share the version tree while online. A version that needs
ink from an offline device shows **Needs** and the device's name. Peer ink is streamed into
memory. Draw on a score in **This device** to save a new layer, including when its parent
version lives on another device.

## Print

Pick the version you want in the reader. Open **Reader options → Print**. Android shows your
printers and **Save as PDF**. The printed pages include the chosen version's saved ink.

## Record while you play

Recording starts from a menu, so there is no record button in the way while you read.

1. Open a score in **This device**, then **Reader options → Record this score…**.
2. Optional: tap **Sound check** and play. A level meter shows the loudest moment (the tick holds
   the peak) and a thinner bar the average. Nothing is saved. Wave Pool tells you if it is too
   quiet or too loud, so you can move the phone or lower the volume before the concert.
3. Choose the **Quality**: **High** (stereo, 48 kHz, 256 kbps AAC where the microphone allows;
   about 110 MB an hour) or **Standard** (mono, 44.1 kHz, 128 kbps; about 55 MB an hour).
4. Choose the **Input** (Android 9 or later): **Automatic**, the phone's microphone, a USB
   microphone or interface, or a wired headset. If the input you chose is not connected, or is
   unplugged during the take, Wave Pool carries on with the phone's microphone and tells you.
   Bluetooth microphones are not offered: they are too low in quality for music.
5. Tap **Start recording** and allow microphone access when Android asks. The dialog warns you
   first if storage or battery is too low for a 90-minute take. A red timer and the level meter
   show while recording. If the sound clips (peaks at full scale), a red warning stays on screen
   until you tap it, and is repeated once after the take if you never saw it.
6. Tap **Stop recording** to finish. By default a take also ends when you leave the reader, the screen
   turns off or the app goes to the background. To keep recording instead, turn on
   **Settings → Library & playback → Recording → Keep recording with the screen off** (off until you choose it;
   see below).
7. Open **Reader options → Recordings of this score** to play it. Wave Pool stores the AAC audio
   in the score's folder as `<score title> — recording <yyyy-MM-dd HH:mm>`.

### Keep recording with the screen off

With **Keep recording with the screen off** on, a take continues when the screen turns off, the phone
locks, you open another app or you leave the reader. The Record dialog says so, and Android shows an
ongoing notification with the score's name, the elapsed time and **Stop**. Tap the notification to
return to the app. **Stop** in the notification or in the reader finishes the take exactly as before:
it is added to your library and linked to the score. Nothing records until you tap **Start recording**.

- On Android 13 and later Wave Pool asks to show notifications when you start. If you refuse, or
  notifications are switched off, that take records the ordinary way and stops when the app leaves the screen.
- If a call or another app takes the microphone, the take is not stopped, but it can be silent while the
  other app uses the microphone; the notification says so.
- If Android ends the app anyway (very low memory, battery management), the take is saved as it
  goes and is recovered the next time you open Wave Pool.
- Holding the phone with the screen off is the long-take case; long takes can still be limited by your
  phone's battery settings. Allow Wave Pool to run unrestricted if a take is cut short.

In Concert Mode nothing about recording appears on screen.

### If the app closes during a take

A take is saved as it is recorded, so a crash, a force-close or a flat battery should not lose it.
The next time Wave Pool opens, it adds the unfinished take to your library, linked to its score
and titled `… (recovered)`, and shows a message. If the score link was damaged, look for the
recovered take in the library. If nothing had been saved, Wave Pool tells you that
instead. The last fraction of a second before the interruption may be missing. If a take can't be
added yet (for example the phone is out of space), it stays on the phone and Wave Pool tries
again at the next start.

Backups include the local version layers. Restoring the score brings its layers back. A recording
link is restored when both the score and the recording are in the library.
