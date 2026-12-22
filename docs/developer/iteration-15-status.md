# Iteration 15 status

Tracker is [#166](https://github.com/AndyW98/wavepool/issues/166). The integration branch is `iteration-15`.

## Built

- #165 keeps the last screen read, and the plans made from it, separate for each chat.
- #163 adds a voice model choice for reading aloud on this device: Kokoro, KittenTTS Nano and Mini, Supertonic 3,
  Pocket TTS and Piper Kristin, each with its own download, voices, licence link and delete, plus **Compare voices**.
- The phone control settings said tapping and typing weren't available yet, although Iteration 13 added them. Corrected.
- The documentation screenshots are rendered again with the current layout and colours.

## On hold

- #164 (Git on the sandbox's Termux or remote host) waits for the owner's Termux test on the Fold.

## What has and hasn't been checked

The JVM tests cover the logic with fakes. The KittenTTS, Supertonic, Pocket TTS and Piper models each produced
speech on a PC with sherpa-onnx's Python package. None has run on a phone. The Pocket TTS voice clip hasn't been
downloaded or heard: the build container couldn't reach its host, so its size and checksum come from the host's page.

## Fold checklist

Voices (#163), in **Settings → AI → Speech** with **Text to speech** on **On this device**:

1. Choose each **Voice model** in turn and set it up. Note any that fails, with its message.
2. For each, tap **Test**. Listen for missing or odd words; the time (7:45) should be read as a time.
3. Open **Compare voices**. **Play** each one and note which sounds best.
4. Close other apps, let the phone cool, tap **Measure all**, then **Copy results** and paste them into #163.
5. Change **Speaking speed**. Every model except Pocket TTS should follow it.
6. With each voice you like, read a long chat reply, a note and a PDF. Listen for gaps between sentences.
7. While a reply is being read, change the voice model. Reading should stop, and the next read should use the new one.
8. Ask the assistant to say "Wavepool", "Kubernetes" and "OpenCode" with KittenTTS and Piper. No word should go missing.
9. Turn on flight mode and test again. Every model that is set up should still speak.
10. Delete a model you don't want, then check that its row shows a download size again.

Phone control (#165), with phone control allowed for the sandbox:

1. In chat A, ask the assistant to read the screen of one app. In chat B, ask it to read a different app.
2. Go back to chat A and ask it to tap something from its own reading. It should read the screen again or refuse,
   and never tap something from chat B's app.

Library:

1. Open **All files** with a video partly watched. In the rendered screenshots the **Continue watching** heading starts
   scrolled out of sight. This is older than Iteration 15; check whether it happens on the phone.
