# Isolate a part

**Isolate a part…** makes a new recording that contains one instrument or voice from an audio or
video recording (a clarinet, a violin, the vocals), so you can listen to just that part on its own. It is part of the optional [AI features](ai-assistant.md) and is off until you
turn AI on.

## It runs on your phone

Nothing is sent anywhere. The separation model runs on the phone's processor, so it works offline and
your recordings never leave the device. The price is speed: **it is slow**. Expect several minutes of
waiting for every minute of audio on most phones. The exact speed depends on your phone and hasn't
been measured, so treat that as a rough guide, and plan to let a long recording run while the phone is
charging.

## One-time setup

The first time, you set up the model. This downloads about **1.4 GB** (on Wi-Fi only, unless you change
that in **Settings → AI**) and then converts it on the phone into the form the app uses. The download
carries on in the background (with a notification) when you leave the app, and resumes where it
stopped if it's interrupted; **Cancel** in **Settings → AI** stops it and deletes what was downloaded.
Setup needs room for the download plus the converted model (about 730 MB). The model is kept in the
app's private storage, not in your library. You can start the setup from **Settings → AI**
or straight from the **Isolate a part…** sheet, where the button reads **Set up (1.4 GB download)** until
the model is ready.

## Isolating a part

1. Open a recording that is on this device and ready (a video or audio recording in your library).
2. Choose **Isolate a part…** in the actions below the player.
3. Type the instrument or tap a suggestion: recent choices come first, then common instruments.
   If the model has no part for what you typed, the sheet says **Not available for this instrument**
   and **Start** stays disabled.
4. Tap **Start**.

While it works, a line under the player shows the percentage (with **Cancel**), and a notification
with a progress bar (and **Cancel**) keeps the job alive in the background. Parts are isolated one at a
time: a second request waits ("Waiting to isolate …") until the first is done. If you start recording,
or on-device speech or the on-device chat model is in use (for example in
[voice mode](ai-assistant.md#voice-mode)), the job pauses and picks up where it was afterwards; it also carries on from where it was
if Android stops it. If it fails, the line under the player says why (for example, not enough free
space) until you dismiss it. A long recording needs working space while it runs: about 3.5 times the
size of the recording decoded to plain audio (a two-hour recording needs about 2 GB free). When it finishes, the part appears in your library, in the same
folder as the recording and linked to it, named after the recording and the instrument. Only the part
is added; the original is not changed. If the recording was made from a PDF ([Record audio](record-audio.md)),
the part also shows under it in that PDF's **Recordings of this document** list.

Turning AI off in Settings cancels any running isolation. Models already on the phone stay until you
delete them in **Settings → AI**, or turn AI off with **Delete all AI data**, which also deletes the
models and the remembered instruments.

## Things to know

- Results depend on the recording; a part that is quiet or buried under louder sounds comes out rougher.
- Only recordings on this device get the entry, not files you are streaming from another device.
- If your phone's processor is too old for the model, the job fails and says part isolation isn't
  supported on this device.
- A model file you pick yourself (**Customise models**) must be a converted BS-RoFormer GGUF with the
  same 53 parts. The app checks its header, its parts and its sample rate, but a damaged or unrelated
  GGUF file can still make the app close when the job loads it; go back to the default model then.
