# Record audio

You can record audio while a PDF is open in the reader, for example a lesson, a talk or your own
spoken notes on a document. The recording goes into your library as an ordinary audio file, linked to
the PDF it was made with, so you can find it again from that PDF.

Recording starts from a menu, so there is no record button in the way while you read.

## Make a recording

1. Open a PDF in **This device**, then **Reader options → Record audio…**.
2. Optional: tap **Sound check**. A level meter shows the loudest moment (the tick holds the peak)
   and a thinner bar the average. Nothing is saved. Wave Pool tells you if it is too quiet or too
   loud, so you can move the phone or lower the volume before you start.
3. Choose the **Quality**: **High** (stereo, 48 kHz, 256 kbps AAC where the microphone allows;
   about 110 MB an hour) or **Standard** (mono, 44.1 kHz, 128 kbps; about 55 MB an hour).
4. Choose the **Input** (Android 9 or later): **Automatic**, the phone's microphone, a USB
   microphone or interface, or a wired headset. If the input you chose is not connected, or is
   unplugged during the take, Wave Pool carries on with the phone's microphone and tells you.
   Bluetooth microphones are not offered: their sound quality is too low.
5. Tap **Start recording** and allow microphone access when Android asks. The dialog warns you
   first if storage or battery is too low for a 90-minute take. A red timer and the level meter
   show while recording. If the sound clips (peaks at full scale), a red warning stays on screen
   until you tap it, and is repeated once after the take if you never saw it.
6. Tap **Stop recording** to finish. By default a take also ends when you leave the reader, the screen
   turns off or the app goes to the background. To keep recording instead, turn on
   **Settings → Library & playback → Recording → Keep recording with the screen off** (off until you choose it;
   see below).
7. Open **Reader options → Recordings of this document** to play it. Wave Pool stores the AAC audio
   in the PDF's folder as `<PDF title> — recording <yyyy-MM-dd HH:mm>`.

The recordings list also shows each recording's [isolated parts](isolate-your-part.md) and
[transcripts](transcribe-recordings.md), indented under it.

Recording is only offered for PDFs on this device, not for one you are viewing from another device.

## Keep recording with the screen off

With **Keep recording with the screen off** on, a take continues when the screen turns off, the phone
locks, you open another app or you leave the reader. The Record dialog says so, and Android shows an
ongoing notification with the PDF's name, the elapsed time and **Stop**. Tap the notification to
return to the app. **Stop** in the notification or in the reader finishes the take exactly as before:
it is added to your library and linked to the PDF. Nothing records until you tap **Start recording**.

- On Android 13 and later Wave Pool asks to show notifications when you start. If you refuse, or
  notifications are switched off, that take records the ordinary way and stops when the app leaves the screen.
- If a call or another app takes the microphone, the take is not stopped, but it can be silent while the
  other app uses the microphone; the notification says so.
- If Android ends the app anyway (very low memory, battery management), the take is saved as it
  goes and is recovered the next time you open Wave Pool.
- Holding the phone with the screen off is the long-take case; long takes can still be limited by your
  phone's battery settings. Allow Wave Pool to run unrestricted if a take is cut short.

## If the app closes during a take

A take is saved as it is recorded, so a crash, a force-close or a flat battery should not lose it.
The next time Wave Pool opens, it adds the unfinished take to your library, linked to its PDF
and titled `… (recovered)`, and shows a message. If the link was damaged, or the PDF has been
deleted since, look for the recovered take in the library. If nothing had been saved, Wave Pool
tells you that instead. The last fraction of a second before the interruption may be missing. If a
take can't be added yet (for example the phone is out of space), it stays on the phone and Wave Pool
tries again at the next start.

## Sharing and backups

When you share a file that has recordings, Wave Pool asks whether to send them too
(see [Share files](organizing.md)). A recording link is restored from a backup when both the PDF
and the recording are in the library.
