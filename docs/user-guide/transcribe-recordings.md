# Transcribe recordings

**Transcribe…** writes down what is said in a recording (a lesson, a meeting, a voice memo, an
interview) as a [Markdown note](notes.md) next to it, with the time of each passage, so you can search it,
read it and edit it. It is part of the optional [AI features](ai-assistant.md) and is off until you turn AI
on.

## It runs on your phone

Nothing is sent anywhere. Speech recognition ([whisper.cpp](https://github.com/ggml-org/whisper.cpp) with
OpenAI's Whisper model) runs on the phone's processor, so it works offline and your recordings never leave
the device. It takes a while, roughly as long as the recording or longer on many phones; the speed hasn't
been measured yet, so let a long recording run while the phone is charging. The language is detected
automatically.

## One-time setup

The first time, you set up the model (Whisper *small*). This downloads about **190 MB** (on Wi-Fi only,
unless you change that in **Settings → AI**). The download carries on in the background when you leave the
app and resumes if it's interrupted. You can start it from **Settings → AI → What do you want to use it
for? → Transcribe recordings** or straight from the **Transcribe…** sheet, where the button reads
**Set up (about 190 MB download)** until the model is ready. The model is kept in the app's private storage,
not in your library, and isn't shared with your other devices or included in backups.

## Transcribing a recording

1. Open a recording or video that is on this device and ready.
2. Choose **Transcribe…** in the actions below the player (next to **Isolate a part…**).
3. Tap **Start**.

While it works, a line under the player shows the percentage (with **Cancel**), and a notification keeps
the job alive in the background. On-device jobs run one at a time: a transcription waits ("Waiting to
transcribe…") while a part is being isolated or another recording is transcribed. If you start recording,
or on-device speech or the on-device chat model is in use (for example in
[voice mode](ai-assistant.md#voice-mode)), the job pauses and picks up where it was afterwards; it also carries on from where it was if
Android stops it. If it fails, the line under the player says why until you dismiss it.

When it finishes, a note named **‹recording› — transcript** appears in the same folder as the recording,
linked to it. In a PDF's **Recordings of this document** list it is shown under its recording, like isolated parts. The
note looks like this:

```markdown
# Rehearsal — transcript

[00:00] Let's start from bar twenty.

[01:12] Slower this time, and listen to the cellos.
```

Times are minutes and seconds from the start (hours too for long recordings). Passages of silence are
skipped. The note is an ordinary Markdown note: edit it, tag it or delete it like any other; the recording
itself is never changed.

Turning AI off in Settings cancels a running transcription. The model stays on the phone until you delete
it in **Settings → AI**, or turn AI off with **Delete all AI data**.

## Things to know

- Whisper makes mistakes, especially with music in the background, several people talking at once, names
  and technical words. Read the transcript before relying on it.
- Only files on this device get the entry, not files you are streaming from another device.
- If your phone's processor is too old for the engine, the job fails and says speech to text isn't
  supported on this device.
- **Customise models** in Settings → AI accepts another whisper.cpp model file (`ggml-*.bin`, for example a
  larger or English-only Whisper model). The app checks only that it is a whisper.cpp file.
