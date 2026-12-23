# AI assistant

Wave Pool's assistant talks to an AI model you connect: a cloud provider such as OpenRouter, Gemini,
ChatGPT or Claude, a model on this phone, or your own server. The assistant is off by default. Turn
it on in **Settings → AI → AI assistant**.

## Optimize my AI

The quickest way to get going without an account. **Optimize my AI**, the large card at the top of
**Settings → AI**, tries AI models on your own device, keeps the best one that runs well for each job and sets
them up: chat, listening to you, reading aloud, transcribing recordings and isolating a part. The choice comes
from tests on the device in your hands, so another device may get a different setup.

<div class="grid-2" markdown>
![Optimize my AI at the top of the AI settings](../assets/screens/phone-optimizer-start.png){ .screen }

![Progress while it runs](../assets/screens/phone-optimizer-running.png){ .screen }
</div>

1. Tap **Optimize**. One confirmation shows the most it may download, the free space it needs and how much you
   have. If there isn't enough room, it says how much to free up.
2. Plug the device in, stay on Wi-Fi and tap **Start**. It follows **Download on Wi-Fi only**, further down the page.
3. The progress shows what it's doing and roughly how long is left. You can leave the screen. It waits by itself
   when there's no Wi-Fi or the device gets warm. **Stop** ends it, and your setup stays as it was.

**Choices with their own terms.** A voice may come with a licence you have to accept. The confirmation says what
it's about in a few words, shows the full terms and has an **I accept these terms** box. Leave the box empty to
go ahead without that voice.

**Your own models.** If you added a model yourself, that job is left alone.

When it's done, there's one line for each job. A job can also be marked as slow, or as off when nothing suits the
device.

Wave Pool's voices speak English only. If none of them suits your device or its language and **Text to speech** is set
to **Android speech services**, Android's own voice keeps reading aloud. It may use the internet.

![The results](../assets/screens/phone-optimizer-finished.png){ .screen }

- **Try it** opens the chat.
- **Hear another**, under **Reading aloud**, switches to the next speaker and plays a short sample. It's the same
  voice as in the [speech settings](#read-aloud-on-this-device). It isn't shown when there's only one.
- **Undo** puts back the setup from before. If part of it was removed to make room, it asks before downloading it
  again.
- **Details** lists the models it tried, with their speed and memory use.

After that the card is small, with the date, **Run again** and **See results** (where **Undo** and **Hear
another** still are). It grows again when an update of Wave Pool brings new models to try.

## Connect a provider

Select **Add connection** in **Settings → AI** and choose one of these. Wave Pool shows each step
and opens the right page for you; there are no addresses or model names to type.

| Choice | What you do | Cost |
|---|---|---|
| **OpenRouter** | Tap **Sign in with OpenRouter**, sign in or create an account, approve Wave Pool and come back. One account reaches ChatGPT, Claude, Gemini and other models. | Pay as you go: add credit on OpenRouter. |
| **Gemini (Google)** | Tap **Get a key**, sign in with Google, tap **Create API key** and **Copy**, come back and tap **Paste key**, then **Connect**. | Free to start; some models need billing. |
| **ChatGPT (OpenAI)** | Tap **Get a key**, sign in, add credit under Billing, create a secret key and copy it, come back and tap **Paste key**, then **Connect**. | Prepaid credit, separate from a ChatGPT subscription. |
| **Claude (Anthropic)** | Tap **Get a key**, sign in to the Claude Console, add credit, create a key with **Scope** set to one workspace (Default is fine) and copy it (it's shown once), come back and tap **Paste key**, then **Connect**. | Prepaid credit, separate from a Claude subscription. |
| **On this device** | Set up the model; nothing to sign in to. | Free; runs on the phone. |
| **Your own server (advanced)** | See [Connect your own server](#connect-your-own-server). | — |

**Connect** checks the key, picks the provider's strongest model it can find and turns on image
input. Tap the connection later to choose a different model. If no model matches, the full form
opens so you can pick one. Paste recognises which provider a key belongs to and tells you if you
chose the wrong one. Requests are billed to your account with the provider, never by Wave Pool.
Messages, and the pages you attach, go to the provider you connect.

If a request fails with "needs credit", add credit on the provider's site. "Limiting requests"
means you sent many requests quickly or used up a free allowance. Other errors end with the provider's own
explanation ("The provider said: …"). A Claude key scoped to the whole organization fails until it
names a workspace, so Wave Pool asks for a key scoped to one workspace instead.

!!! note "Signing in with OpenRouter"
    While you sign in, Wave Pool listens for OpenRouter's reply on this phone only (address
    `127.0.0.1`). The listener closes when the browser returns, when you tap **Cancel**, or after
    five minutes. If sign-in times out, try again or use **Open key page** to paste a key.

## Connect your own server

1. Start an OpenAI-compatible server such as LM Studio, llama.cpp, or Ollama. For a server on your
   local network, make sure the Android device can reach it. Allow local network access if Android
   asks.
2. Select **Add connection**. Give it a name and enter the server's base URL, such as
   `http://192.168.1.20:1234/v1`. Use the address of the machine running the model and the port and
   base path configured on that server.
3. If your server requires authentication, enter its API key in the **API key** field. Wave Pool
   encrypts saved keys using Android Keystore-backed encryption.
4. Open the **Model** dropdown to load models from the server and select one. Use **Enter model ID manually** when needed.
   Set **Can see images** and **Can use tools** according to the model's capabilities.
   !!! warning "Keys over plain http"
       If the address starts with `http://` and the server isn't on your network (not a local,
       private or `.local` address), Wave Pool warns that your key would be sent unencrypted and asks
       you to confirm before saving. Use `https://` when the server supports it.
5. Select **Test connection** for a short test reply. Select **Save** to keep the connection.
   The first connection becomes the default. Use **Make default** on a different connection to
   use it for new chats.

If saved keys become unreadable after an Android Keystore change, use **Reset saved keys** from
the connection editor when prompted. This clears the saved keys across connections. Your connections
and chats stay on the device. Re-enter any keys your servers require.

## The chat is home

With the assistant on, Wave Pool opens to the chat. It reopens the conversation you had open last,
with any message you hadn't sent yet, also after Android closed the app in the background. Android
Back from the chat leaves the app.

While the assistant is replying, running an action or waiting for your approval, you can switch to another app or
lock the screen: it keeps going. A notification (**The assistant is working on a chat**) shows while it works and
says when a chat needs your approval; tap it to come back. It goes away as soon as nothing is running. Android can
still close Wave Pool in extreme cases (very low memory, or a battery saver that stops apps); the chat then shows the
reply as stopped, as described under [Voice mode](#voice-mode).

<div class="grid-2" markdown>
<div markdown>

- The **Tools** button (the grid of squares) at the top of the chat lists **Files** (your library)
  and **Browser**. Back returns to the chat.
- The app has **one sidebar** at every size and orientation. Its rail has, from the top: the
  sparkle (**Chat**, the assistant), the **phone icon** (the files on this device, one tap) and
  your other devices, your **sandboxes** and **+** (new sandbox), then **Downloads** and the one
  **Settings** gear at the foot. Long-press a sandbox (or use its TalkBack action **Sandbox
  settings**) for that sandbox's own settings; the gear is always the app's settings.
- On a phone or a folded Fold the sidebar is a drawer: **☰** on the chat (or Back) opens it beside
  the selected sandbox's chats. Back with it open leaves the app. Unfolded, in landscape and on a
  tablet the rail is always at the left edge, with the sandbox's chats beside it on the chat.
- The chat list beside the rail has the sandbox's name and settings button on top, then a search field with
  a compact **+** (**New chat**) beside it: one tap starts a chat in the selected sandbox. Pinned and recent
  chats follow. Tap a chat to open it. Each row has a **⋮** button (**Chat options for** the chat), and
  long-pressing the row opens the same menu (TalkBack: the row's **Chat options** action): **Rename chat**,
  **Pin chat** / **Unpin chat**, **Export** and **Delete chat**. Deleting asks first, and a running chat must be
  stopped before it can be deleted. A chat never moves to another sandbox.
- Going to your files and back keeps the chat as it was: the draft, and a reply that's running.
- On a phone, the sparkle button in the library also takes you back to the chat.
- In the library, **Tools** has the same list, with **Files** checked.
- Links and files shared to Wave Pool still open in the library, with the chat one Back away.
- With the app lock on, the chat isn't shown until you unlock; your draft is kept.
- The **[Terminal](terminal.md)** panel is your own shell on this phone, separate from the assistant's
  approvals and task log.

</div>

![The chat home on a phone](../assets/screens/phone-chat-home.png){ .screen }
</div>

![The chat home on a tablet](../assets/screens/tablet-chat-home.png){ .screen }

With the assistant off, Wave Pool opens to your library as before: nothing of the assistant is
shown or loaded, and no request is made. There is no **Tools** button then, because the library is
the only tool.

**Tools** lists only tools you can use. If one is there but can't open right now, it's dimmed with
the reason below it, for example when the sandbox's **Network** is off or the phone's Android System
WebView is too old for the browser.

## Chat and attach a PDF page

![The AI assistant button beside Search in the tablet library](../assets/screens/tablet-library-ai.png){ .screen }

Use the sparkle button in the video player, PDF reader or note to open the chat panel about that file.
In the library on a tablet the sparkle opens the panel beside your files; on a phone, where the panel
would cover them, it takes you back to the chat home instead. Create a
**New chat** or reopen a conversation from **Chats**, where search matches titles and messages.
Your draft and place in the conversation are kept as you switch chats within the panel, and the panel
shows the same conversation and draft as the chat home.
The chat header lets you switch connections or rename the conversation in **Chat options**.
Use the expand icon for **Full-screen chat**. Use the exit icon or Android Back to return to the
companion panel with the same draft, conversation and attachments.
Replies stream as they arrive. **Stop** saves the partial reply and cancels the request. Closing
the panel leaves the conversation and the browser running.

Use the copy icon to copy a message. Below a reply, **Message options → Branch in new chat**
starts a separate conversation with the transcript up to that reply. **Regenerate in new chat**
asks again in a new branch. Use the edit icon by a text prompt to change it and send the revision
in a new chat. The original stays in **Chats**. Edit and regenerate are available for text prompts.
Earlier page images and video frames are represented by their references in the transcript.

The assistant sees metadata for the open video or PDF, including the title and available file
details. In the PDF reader, a connection with **Can see images** also offers the current page.
The composer shows a page preview. Use its remove icon to send without the image, or **Attach page**
to restore it. A peer PDF page comes from the temporary copy already opened by the reader.

Use **Pin chat** in **Chat options** to keep a conversation at the top of **Chats**. Open **Files in
context** to choose a collection of local library files for this chat. Only the titles of those
files go with new messages. Use the existing attachment controls to send an image, or approve an
action if the assistant needs to open a file. Use **Chat instructions** for collection-specific guidance.

Code blocks in chat show the language when the message specifies one and highlight common languages.
Swipe horizontally to read long lines. **Copy code** copies the full block, including lines hidden
in the preview. Select **Show all code** to expand a long block.

Open the action count below a reply in progress or a previous turn to review what the assistant
returned from its tools. Requests for approval stay above the composer.

Set **Custom instructions** in Settings to guide every chat. Use **Chat instructions** in the chat
menu for a single conversation. When the two conflict, the chat instructions take precedence.

Open the chat menu and choose **Export** to save or share a Markdown file. It includes messages,
tool activity, attachment page numbers and the chat's instructions. Select **Include custom
instructions** to also include the global instructions.

## Sending and context

The round **up-arrow** button at the right of the message bar sends. It is dimmed until there is something
to send, and becomes a **Stop** square while a reply is running.

## Context and video

Tap the context wheel in the chat header for a small table. **Used**, **Capacity**, **Remaining** and
**Percentage** compare the estimated text in the draft and transcript with the model's window; set
**Context window in tokens** in the connection editor to fill in the capacity. Under **Breakdown**,
**Messages**, **Instructions** and **Draft** are estimates (marked **~**); **Tools** and **Images** are sent
with the request but Wave Pool can't measure their size, so they say **Unknown** with the count, and
**Server reported** appears when your server includes the exact input token count. The table updates as
you type and as replies arrive; tap outside it to close it.

For video, choose a model that **Can see images**, then open the assistant from the player.
The camera icon (**Send frame**) captures the current picture and stages it in the tray. Turn on
the video camera icon (**Watch together**) to preview frames sampled during playback. The tray holds
up to four timestamped pictures. Remove any picture before sending or before your next voice turn.
Only the frames shown in the tray when the turn starts are attached. Saved chats and exports
record timestamps.

## Speech and voice mode

In **Settings → AI → Speech**, choose a backend separately for **Speech to text** and **Text to
speech**. Android uses the device's installed speech services and their privacy settings.
OpenAI-compatible audio uses the selected connection. Set the transcription model for
`/audio/transcriptions`, and the speech model and voice for `/audio/speech`. Audio connections
can follow the current chat or use a different server.

The **Text to speech** choice is separate from the chat model: any chat connection can be read aloud by any
voice. Wave Pool never switches to another text-to-speech choice on its own; if the chosen one can't speak,
you see why. **Speaking speed** (0.75× to 2×) applies to every choice. With **Android speech services**, the
**Voice** drop-down lists the voices installed on the phone (your language first; "online" voices need the
network), or **System default** to follow Android's own text-to-speech settings. **Test** plays a short
sample. In a chat whose sandbox keeps everything on this device, only **On this device** can read aloud.

### ElevenLabs voices

Choose **ElevenLabs (cloud)** for **Text to speech** to read replies with a voice from your own
[ElevenLabs](https://elevenlabs.io) account. Paste your ElevenLabs API key and tap **Save key**: it is
encrypted on this phone, and **Remove key**, **Reset keys** or **Delete all AI data** forget it. Then pick a
**Voice** from your account (the list includes voices you saved or cloned there). **Model** starts as
`eleven_flash_v2_5`, ElevenLabs' fast, lower-cost model; you can type another model id. When the key is
allowed to read your account, Settings shows how many ElevenLabs characters you've used this billing period.
ElevenLabs speaks between 0.7× and 1.2×, so a faster **Speaking speed** uses 1.2×.

Every reply read aloud this way is sent to ElevenLabs and uses your ElevenLabs credits. Wave Pool only
uses ElevenLabs while it's the chosen **Text to speech** option, never as a fallback, and only while AI is on.
Chats in an on-device-only sandbox refuse it. If your key is rejected, your credits run out or ElevenLabs is
rate limiting, reading aloud stops with a message saying so. ElevenLabs can't be used for speech to text.

### Speech to text on this device

Choose **On this device** for **Speech to text** to transcribe what you say on the phone itself, with
[whisper.cpp](https://github.com/ggml-org/whisper.cpp): no server is needed and your voice never leaves the
phone. It needs the **Speak to the assistant** model (Whisper *base*, about 60 MB), set up once in
**Settings → AI → What do you want to use it for?**, or with **Set up speech model** right under the speech
choice. Until it is ready, the microphone in the chat says to set it up in Settings → AI. The language is
detected automatically. After you stop speaking, the chat shows **Transcribing…** for a moment (longer for a
long question, and on older phones).

### Live speech recognition (preview)

**Live speech recognition (English, preview)** in **Settings → AI → What do you want to use it for?** sets up a
small streaming model ([sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), about 130 MB to download and 45 MB
on the phone). It recognises words while you are still speaking, on the phone itself. When **Speech to text** is
**On this device** and this model is set up, voice mode uses it for a continuous conversation (see below).

### Read aloud on this device

In **Settings → AI → Speech**, choose **On this device** for **Text to speech**, then pick a **Voice model**. Each
one is a separate download that reads English on the phone:

| Voice model | Download | Voices | Licence | Good to know |
| --- | --- | --- | --- | --- |
| Kokoro | about 200 MB | the most; readable names such as "Michael · American English, male" | Apache-2.0 | The default |
| KittenTTS Nano | about 40 MB | 8 | Apache-2.0 | Small |
| KittenTTS Mini | about 70 MB | 8 | Apache-2.0 | Larger than Nano |
| Supertonic 3 | about 130 MB | 10 | OpenRAIL-M | The licence rules out some uses; the app shows it and asks you to accept it before the download |
| Pocket TTS | about 100 MB | 1 | CC BY 4.0 | The heaviest to run. **Speaking speed** doesn't change it |
| Piper Kristin | about 30 MB | 1 | public domain recordings | Small |

While a model sets up, the **Set up** button itself fills with the download progress; tap it to cancel. Then choose
a **Voice**; Wave Pool remembers the voice you chose for each model. **Test** reads a short sample (it shows
**Loading…**, then **Speaking…**; tap it to stop). Changing the voice model, or testing a voice, stops anything being
read aloud. **Delete** removes a model from the phone. Chats, notes, voice mode and PDFs all use the voice you choose
here. If that model isn't set up, Wave Pool says so; it never switches to another voice by itself.

After reading, the voice stays loaded for a minute, so the next reply starts sooner. It is freed earlier if the phone
is short of memory, the chat model needs the room, or you turn AI off.

KittenTTS and Piper look words up in a pronunciation list. A word that isn't in it, such as a product name, is
split into words they know ("Wave pool") or spelled out letter by letter.

**Compare voices** has every voice model on the phone read the same sentence. **Play** lets you hear one, and
**Measure** times it without sound: how long until the first sound, how fast it makes speech (below 1× real time
means faster than it plays), and the memory and processor it uses. **Copy results** copies the figures as a table.

In a Markdown note, the speaker reads the version you are viewing. Tap **Stop reading** to stop playback.

In a chat, the microphone (**Dictate**) adds speech to the draft and the speaker (**Read aloud**)
plays the latest answer.

### Reading replies aloud as they arrive

Spoken replies start as soon as the assistant has written its first sentence (often just the first
part of it), and each next sentence is prepared while the current one plays, so you don't wait for the
whole answer. This works with every chat connection (on this device or a server) and every **Text to
speech** choice. Tap **Read aloud** while a reply is still being written to follow it as it streams.
Formatting, code blocks and web addresses are skipped; a link is read as its text. **Stop speech**,
sending a new message, or **Stop speaking** in voice mode stops the speech at once.

### Voice mode

With both **Speech to text** and **Text to speech** turned on, choose **Voice mode** in the message composer to
talk with the assistant hands-free (allow microphone access when prompted). Wave Pool listens, sends what
you said, reads the reply aloud as it streams in, and keeps listening. It works with any connection; with
**On this device** for both speech directions and an on-device chat connection it works without a network.

You can keep talking while the assistant works. What you say while a reply is being written, while an action
runs or while the reply is read aloud doesn't stop it: it shows under **Sends when the reply is done** and is
sent as your next message as soon as the reply has finished.

**Stop speaking** and **Stop task** are different:

- **Stop speaking** (or just say "stop", "stop talking" or "be quiet") silences the reply at once. The
  assistant keeps working: actions keep running, the full reply still appears in the chat, and the bar shows
  **Speech stopped. The task keeps running**. The next reply is read aloud as usual. With live speech
  recognition you can also simply talk over the reply: it goes quiet as soon as you say a couple of words,
  and what you say is sent next. Saying "stop" never cancels anything and isn't sent as a message.
- **Stop task** cancels the work itself (the writing and any action that's running), like **Stop** in the
  chat. Anything you said meanwhile is sent next. Stopping work is a button only; no voice command does it.

- **Listening…**: speak, then pause; Wave Pool notices the pause and sends. Tap **Done talking** to send
  straight away (push to talk).
- **Transcribing…** and **Thinking…**: your words are being recognised, then the reply is being written
  (and actions run). If an action starts before the reply is written, voice mode can announce it.
  Say “Task status” while waiting to hear the current step.
- **Speaking…**: the reply is read aloud. Tap **Stop speaking** to silence it while the assistant carries on,
  or **Stop task** to cancel the work. **Pause** on the task card lets the current step finish and waits
  before the next model request or action. **Resume** continues from that point.
  While an action is running, say “Redirect task” followed by your instruction to steer the next model step.
  The active tool round finishes before the assistant receives the new instruction.
- **Waiting for your approval…**: when the assistant wants to run an action, the approval card shows as
  usual and the microphone stays off until you decide. Nothing you say can approve an action.
- **End voice mode** stops the call and its current task. Locking Wave Pool or turning AI off also ends the call.
- When Wave Pool goes to the background, it closes voice input and playback. A reply already sent keeps going
  (see [The chat is home](#the-chat-is-home)). Open the chat to see its progress or answer an approval.
  If Android closes the process during a reply, the chat shows the partial response as stopped. Wave Pool
  leaves completed actions in place. **Continue** appears for a saved text checkpoint outside an action.
  It uses the saved tool results. If Wave Pool closed during an action, check what changed before starting again.
- Tap **Keep voice on in background** during a call to keep listening and speaking with the screen off
  or another app open. Wave Pool needs notifications enabled and starts the service from its open window.
  Use **End call** in the notification to stop it. Android can still end the process to reclaim resources.

How continuous it is depends on the speech to text choice:

- **On this device** with [Live speech recognition](#live-speech-recognition-preview) set up: a continuous
  conversation. Your words appear in quotes as you say them, the microphone stays on while the assistant
  speaks, and you can talk over it to make it stop speaking. The microphone uses the phone's echo cancellation, and words that sound
  like the reply coming back through the speaker are ignored. Headphones work best. Live recognition is
  English only for now.
- Any other choice (or before the live model is set up): Wave Pool listens while the assistant thinks and runs
  actions, but turns the microphone off while the reply is read aloud, so it never hears itself. Your words
  appear once you have finished speaking.

Speech comes first on the phone. While on-device speech recognition or read aloud is working (in voice mode,
dictation or **Read aloud**), or the on-device chat model is writing, a background
[transcription](transcribe-recordings.md) or [part isolation](isolate-your-part.md) pauses and carries on
from where it was afterwards, so it can't slow down the conversation or compete for memory. On-device
recognition and read aloud also get a larger share of the processor than the chat model when they run at
the same time.

A small waveform shows who is talking. While Wave Pool listens (in voice mode or when you **Dictate**), the
bars move with your voice, in the accent colour, so you can see that the microphone hears you. While the
assistant speaks, they move with its voice. While your words are transcribed or the reply is being written,
they breathe slowly. With animations turned off in Android's settings, the waiting bars stay still. Screen
readers announce "Listening", "Speaking" or "Thinking". With a server voice, the speaking bars follow the
sound only where Android allows it; otherwise they move gently.

#### The call strip

While voice mode is on, a thin strip says so: *Voice call · Listening · 1:23*, with what the call is doing
and for how long. In the chat it sits above the conversation. The call keeps going when you open **Files**,
the browser, a file or **Settings**; the strip then shows at the top of the screen with **Open chat** (back
to the call's chat) and **End**. If you open another chat during a call, the strip there offers the same two
buttons, and **Voice mode** waits until the call has ended (one call at a time).

## Chat on this device

In **Settings → AI**, add an **On this device** connection and set up its model. The size is
shown before download. Wave Pool uses Gemma 4 E2B on phones with 8 GB RAM or more
and Qwen3.5 0.8B on smaller phones. **Customise models** also accepts a chat GGUF from the
device. Models stay in Wave Pool's private storage.

Local chat supports text and the same actions as a server model: whatever the chat's sandbox
allows (library search and changes, sandbox files and Python, the browser and plugins), with the
usual approvals. Turn off **Can use tools** on the connection to chat without them. A custom model
whose chat template has no tool support chats without actions. The phone's model has a small
context, so with many actions allowed Wave Pool sends it a shorter description of each; a sandbox
with fewer actions leaves more room for the conversation. Small models call actions less reliably
than server models: Wave Pool checks each of the model's action requests, and when one names an
action that isn't available or leaves out or garbles what the action needs, it tells the model
what was wrong and lets it try again (up to twice), which can make that reply take longer. A
request that is still wrong is not run, and the reply says so. Check the approval card before
you allow an action.
The model is loaded with the first message, which can take a while for the larger model, and
stays loaded while the chat is open; Wave Pool frees its memory shortly after you close the chat
or leave the app. Use **Stop** to cancel a reply. If the phone doesn't have enough free memory,
the chat says how much the model needs: close other apps or choose a smaller model under
**Customise models**. Replies are limited in length.

The phone's model can only read a few pages of text at once, so Wave Pool fits each message to it:

- Long file contents, action results (such as a page of a website or Python's output) and pasted
  text are shortened. The start and the end stay, with a note in the middle saying how many
  characters were cut.
- When the conversation gets long, the model writes a short summary of the older messages and
  reads that instead of them. Your latest message and the actions after it always go in full or
  shortened, never summarised. If no summary can be written, the older messages are left out and
  the model is told so.

A line above the message box says when this happened, for example *To fit the on-device model,
6 earlier messages were summarised.* Your chat history itself isn't changed: the full messages stay
in the chat, in exports, and are sent in full if you switch the chat to a server connection.
Writing a summary takes a little extra time on the reply that needs it; the next few replies reuse
it. Summaries are kept in memory only and are cleared when you turn AI off. A sandbox with fewer
actions leaves more room for the conversation. For long documents or chats, a server model with a
bigger context gives better answers.

### Custom models from Hugging Face

Under **Settings → AI → Customise models**, **Choose from Hugging Face…** lets you use a
public model instead of the default for a use case. Type or paste a repo as `owner/name` (a
huggingface.co page link works too) and tap **Look up**. Wave Pool lists that repo's files the use
case can load (`.gguf` files, or `ggml-*.bin` for speech to text) with their size and the repo's
licence. Tap **Download** next to one.

- Wave Pool contacts huggingface.co only when you tap **Look up** or **Download**, never in the
  background, and sends no account, token or personal data.
- **Gated and private repos are refused.** They need a Hugging Face account and accepting terms
  on the website, which Wave Pool doesn't support.
- The download is pinned to the repo's current version, so it is the exact file you were shown.
  It resumes if interrupted, checks free space first and follows the Wi-Fi-only setting. Progress
  shows in the button.
- Wave Pool checks the file's format, uses the hub's checksum when it gives one, and otherwise
  records the file's checksum so later checks can spot damage.
- The model stays in Wave Pool's private storage like the defaults. It never appears in your
  library, to other devices, or in backups. **Back to default** deletes it and uses the default
  model again.

Hugging Face may host a model with a licence that limits use: read it on the model's page. Wave Pool
can't tell whether a model runs well on your phone; a large one may fail to load.

## Follow what the assistant is doing

While a reply is under way, a small card above the message box shows what the assistant is doing:
**Thinking**, **Writing the reply**, **Running** an action (for example *Running search library*) or
**Needs your approval**, with the number of steps so far and the time it has taken. Tap it to see each
step: a tick when it finished, a warning sign when you denied it or the sandbox refused it, and a cross
when it failed or was stopped, with the first line of what it returned. When the reply is done the card
goes away and the steps stay under the answer as **N actions**.

How much the card shows depends on where you are:

- **Full-screen chat** (the chat home, or a chat opened full screen): the steps and their results are open
  from the start.
- **Companion chat** beside a file: one line; tap it for the steps.
- **Voice mode**: one line without results, since you are listening rather than reading. Approval cards
  always show in full.

If a reply fails, the card stays and says why, with **Retry**; the cross dismisses it.

A long task can take many steps. So that a model stuck in a loop can't run on unchecked, one reply pauses after
25 rounds of actions (a round is one turn of the model, which may run several actions at once). The card then
says **Paused at the step limit**, and **Continue** lets the assistant carry on from where it stopped: it sees
everything it has done so far, and nothing already done runs again. Each **Continue** allows another 25 rounds.
Approvals still apply to every action. The cross dismisses the card instead, and you can carry on by sending a
message.

![The call strip, the assistant strip and task cards](../assets/screens/phone-live-status.png){ .screen }

When you leave the chat while the assistant works (for **Files**, the browser, a file or **Settings**), a
strip at the top of the screen keeps you posted, for example *Assistant · Running search library · 2 steps ·
0:12*. When it needs your approval the strip turns amber and offers **Review**, which opens the chat on the
approval card. The assistant waits for you: nothing runs until you decide.

## Approvals

Connections that can use tools can offer the model a search of your library on this device.
Change the action's tier in **Settings → AI → Approvals**.

| Tier | What happens |
|---|---|
| **Ask every time** | You choose **Allow once**, **Always allow**, or **Deny** in the chat. |
| **Allow** | The action may run without a prompt. Library search starts with this tier. |
| **Never** | The action is hidden from the model and any request for it is refused. |

## Open files and add downloads

Ask the assistant to open a video, PDF, or other file from this device's library. It can find
a file by title or ID and use the same viewer that opens when you tap the file in the library.
If several files share a title, ask for the search results and pick one.

**Add to downloads.** Ask the assistant to download links, for example "download these three
videos into Trips". It adds them to the download queue exactly as if you had pasted them, so
they show up in **Downloads** and follow your download settings. It can put them in an existing
folder and pick a video quality. It skips links that are already in your library, accepts up to
20 links at a time, and starts on **Ask every time**. It never downloads files from your other
devices: those stay a choice you make yourself.

## Change your library

In a sandbox whose **Your library** is **Read and write**, the assistant can also change files in
this device's library. Each of these starts on **Ask every time**, so you see what it wants to do
before anything changes:

| Ask for | What it does |
|---|---|
| A new note | Creates a Markdown note with a title and text, added to the library like any other file. It can put the note in a folder. |
| Rename a file | Changes a file's title. |
| Move a file | Moves a file to a folder, or back to **Unsorted**. |
| Tag a file | Adds or removes [tags](organizing.md). |
| Delete a file | Moves the file to the [Trash](backup-and-storage.md#trash), where you can restore it for 30 days. The assistant can't delete anything for good. |

When you name a folder or tag that doesn't exist yet, the assistant creates it. It finds files with
library search, so it works only with files on this device: never files on your other devices, files
in the Trash or sandbox files (it can [copy a sandbox file into the library](#copy-between-a-sandbox-and-your-library) instead). In a **Read only** sandbox it can only search and open files; with
**No access** it can't use your library at all.

On wider screens, the folders pane has a collapse button (|←) at the top of the pane; once it's
collapsed, the →| button at the start of the library header brings it back. The sparkle button
opens or collapses the assistant pane, which has its own collapse button (→|) at the top.

![The folders pane, library and assistant pane side by side on a tablet](../assets/screens/tablet-assistant-workspace.png){ .screen }

## Browse the web

While the assistant is on, choose **Files and browser → Browser** in chat or **Tools → Browser**
in the library (or
**Assistant options → Open browser** in any chat) to start a session on your home page, with you in
control. The browser takes the place of the screen you were on. It opens in the open chat's sandbox
(from **Tools**, in the sandbox you chose last for a new chat, named under **Browser** in the menu), and its name
shows in the browser's toolbar: see
[Each sandbox has its own browser](#each-sandbox-has-its-own-browser). The home page is Google unless you set **Browser home page** in
**Settings → AI**; leave that field empty to go back to Google. The address bar accepts a URL or
searches DuckDuckGo when you enter search terms.

To have the assistant browse, choose a connection with **Can use tools**, open the assistant, and
ask it to visit a page.

![The browser with its address bar and Take over control, beside the assistant on a tablet](../assets/screens/tablet-browser.png){ .screen }

Use **Hide browser** (the ✕ at the left of the browser's toolbar) or Android Back to return to the
chat, library, player or PDF reader. The session keeps running: **Tools → Browser** (it reads
*Open in the … sandbox*) shows it again, and the assistant brings it to the front when it uses the
page. **Browser options → End browser session** closes it. On a phone, the chat collapses while the page is visible.
Use **Open chat** to return to the conversation or respond to an approval request.

Use **Take over** whenever you want to browse yourself. You handle sign-ins, payments, file
uploads, form POSTs, and robot checks in this mode. **Hand back** returns control to the
assistant and restores its site checks.

### Browser downloads

A file the browser downloads, whether you tapped the link after **Take over** or the assistant clicked
it, goes into the browser's sandbox folder, in a **Downloads** folder there, and not into your library.
A snackbar says *Downloading … to <sandbox> › Downloads*, then where it was saved. Tap **Show** to open
that folder in the file manager ([Browse a sandbox's files](#browse-a-sandboxs-files)), where **⋮ → Copy
to library** adds it to your library. The assistant can add it with its copy tool too, if the sandbox
allows that (see [Copy between a sandbox and your library](#copy-between-a-sandbox-and-your-library)).

- A file never replaces another: a name that's taken gets a number, such as `report (2).pdf`. Names
  the site sends are cleaned up, so a download can't land outside the folder or be hidden.
- Downloads count towards the sandbox's 256 MiB. One that doesn't fit isn't saved.
- The sandbox's **Network** applies: with it **Off** the browser doesn't open, so nothing is downloaded.
  If a download the assistant started moves to another site (a redirect), the assistant must be
  allowed to go to that site; one you start after **Take over** isn't asked about.
- Each download, saved or not, is in the sandbox's [activity log](#sandbox-activity).

In **Settings → AI → Approvals**, **Browse** starts at **Allow**, and **Interact** starts at
**Ask every time**. Browse covers opening, reading, scrolling, and taking a screenshot.
Interact covers clicking and typing. These two tiers apply in every sandbox. **Site exceptions**
belong to one sandbox: set them under each sandbox in **Settings → AI → Sandboxes** to give a site
and its subdomains a tier in that sandbox. A parent site's **Never** takes precedence over any
allowance for its subdomains. For a browser approval, **Always allow on this site** saves a rule
for the named site in the chat's sandbox only. Site exceptions you made before sandboxes had their
own are in the **Default** sandbox.

### Each sandbox has its own browser

Each sandbox's browser has its own cookies, sign-ins and other site data, separate from every
other sandbox and from the Python sandbox. If you sign in to a site in one sandbox, chats in
another sandbox aren't signed in there, and they never see a page opened for another sandbox.
Only one page is open at a time: when a chat in another sandbox opens a page, the page you had
closes first (never while you're in control after **Take over**).

**End browser session** under **Browser options** closes the page and clears its
sign-ins and site data, so the next session starts clean. The session also ends when you turn the assistant off or leave the library, player
and reader, for example to open Settings. Deleting a sandbox deletes its browser data and site
exceptions, and **Delete all AI data** deletes every sandbox's browser data. Page text returned to the model stays in the chat
history. A connection with **Can see images** can receive a screenshot, and the saved chat
records that a screenshot was attached.

### The browser and Network

The browser follows its sandbox's **Network** setting:

- **Off**: the browser doesn't open in that sandbox, for the assistant or for you. The assistant isn't
  offered its browser tools, and the **Browser** tab and **Open browser** say *Network is off in the …
  sandbox* instead of opening. Switching **Network** off while that sandbox's page is open ends the
  browser session.
- **Ask each time**: the first time in a browser session that the assistant wants to go to a site,
  an approval card says *This sandbox asks before the browser goes to a new site*. **Allow once**
  allows that site until the session ends; **Always allow on this site** saves a site exception in the
  chat's sandbox, so it doesn't ask for that site again. If a link or redirect leads to a new site, the
  page stays where it is and the assistant asks for the new site. Browsing you do yourself after
  **Take over** never asks, but the assistant asks before its first action on a site you went to.
- **On**: the browser works as described above, with only the usual approvals.

Browser use requires an Android System WebView version that keeps separate browser profiles. On an
older one the browser isn't offered in any sandbox (sandboxes would otherwise share sign-ins), and
the **Browser** setting of each sandbox says so until Android System WebView is updated.

## Phone control

The assistant can read what is on your phone's screen, so you can ask about the app in front ("what does this
settings page say?", "which of these buttons turns off backups?"), and, if you allow it, open apps and tap, type and
scroll for you, asking you first. It is off until you turn it on in two places.

**What it reads.** When a chat asks, Wave Pool reads the window in front once: the app's name, the text you can see,
labels of buttons and images, and which controls are buttons, fields, checkboxes or switches (with their position on
the screen). It reads nothing between requests, and it sends what it read to that chat's model: your AI provider, or
nothing leaves the phone if the sandbox uses [On-device model only](#on-device-model-only).

**What it never reads.**

- The text of password fields, PIN and one-time-code fields, card numbers and security codes, and anything an app
  marks as sensitive. The field is shown as `(password hidden)` or `(hidden: sensitive field)` instead.
- Wave Pool itself (its lock screen included) and the phone's lock screen.
- Banking, payment and wallet apps, password managers and authenticator apps on Wave Pool's built-in list (for example
  PayPal, Google Wallet, Bitwarden, 1Password, Google Authenticator). The list is best effort: your bank may not be on it.

Some apps can't be read: games and apps that draw their own screen, and apps or screens that protect themselves from
accessibility services (many banking apps do). The assistant is then told the screen can't be read and to ask you,
never to guess.

**Turn it on.**

![Settings → AI → Phone control while the Accessibility switch is still off](../assets/screens/phone-settings-phone-control.png){ .screen }

1. In **Settings → AI → Phone control**, read what it does, then tap **Accessibility settings** and turn on
   **Wave Pool phone control**. Android explains what an accessibility service can do and asks you to confirm.
2. On Android 13 and later, Android may say the setting is **restricted**, because Wave Pool is installed from an APK
   rather than an app store. Tap **App info** on the Phone control card, then **⋮ (More) → Allow restricted
   settings**, confirm with your PIN or fingerprint, and go back to step 1. On some phones the option appears only after
   a first blocked try, and the menu wording differs between phone makers.
3. In the sandbox's settings, set **Phone control** to **Read screen**, or **Read and act** to let it act too (see
   [Acting on your phone](#acting-on-your-phone)). Only chats in that sandbox can read the screen.

With **Advanced Protection** turned on (Android 16 and later), Android may allow only verified accessibility tools, so
it may not let you turn on Wave Pool phone control; the Phone control card says so.

**While it's on**, a notification says **Phone control is on**, and **The assistant is reading your screen** while a
read is under way; the chat's task card shows the step **Read your screen**. Android may also show its own notice
about the accessibility service after a while. Each read is listed in the sandbox's **Activity** with the app's name
only, never what was on the screen.

### Acting on your phone

With **Phone control** set to **Read and act**, the assistant can also:

- **open an app** by its name, or **open a link**: a web page, a `tel:` number (the dialer opens with it filled in;
  it never places the call), a `mailto:` or `sms:` link (a draft; nothing is sent) or an app store page;
- **tap** a button or item, **type** into a text field (it replaces the field's text), **scroll** a list, and press
  **Back**, **Home** or **Recents**.

It acts only on the real screen in front of you, one step at a time, and reads the screen again after every step. It
doesn't use a hidden or virtual screen, doesn't act while the phone is locked, and never taps by screen position: only
on buttons and fields the app exposes to accessibility services. If the app, the window or the item changed since it
last read the screen, or the app doesn't accept the action, nothing is done and it reads again or tells you. Each chat
goes by its own last read, and an action in one chat makes the others read the screen again.

**What always asks.** Every tap, every bit of typing and every app or link it opens asks you first, with **Allow once**
or **Deny**: never **Always allow**. The question shows the app, what will be tapped or typed (and the text), and, in
amber, anything sensitive Wave Pool spotted:

![The confirmation on the chat's card and over the app in front](../assets/screens/phone-control-confirmation.png){ .screen }

- sending a message or email; making a call; buying or paying; deleting something;
- changing an account, password or security setting; installing or uninstalling an app; changing a system setting;
- granting a permission; sharing something outside the phone; posting, submitting or accepting something;
- and anything Wave Pool can't tell, such as a button with no label.

Spotting these is a best guess from the app, the button's label and the words on the screen (English only), so read
each question: a button labelled "Continue" can still pay. Text on the screen can add a warning but never remove one.
The question appears on the chat's card and, while you're in another app, over that app as a Wave Pool card; answer
either. Unanswered, it expires as **Deny**. **Stop** in the notification answers **Deny** at once.

Scrolling and **Back**, **Home** and **Recents** ask too, but you can choose **Always allow** for them, unless the
screen has a password field or the app is one that sends messages, pays, installs or changes settings: then they ask
every time.

**What it never does.** Act in Wave Pool itself, in the apps it never reads (banking and payment apps, password
managers, authenticators), or in Settings, permission screens, the app installer, app stores and the notification
shade (it may read those, but only you change them; Home and Recents still work there). Type into password, PIN or
other secret fields. Grant itself anything.

While it acts, the notification says **The assistant is using your phone** and the chat's task card shows the step
(for example **Tap on your phone**). The sandbox's **Activity** lists each step with the app, the kind of step and
whether you confirmed it, never the text typed, a link's address or what was on the screen.

**Turn it off.** **Stop** in the notification, or **Stop phone control** on the Phone control card, sets **Phone
control** back to Off in every sandbox and turns Wave Pool's accessibility service off. Turning the AI assistant off
does the same. You can also set one sandbox back to Off, or turn the service off in Android's Accessibility settings.

## Sandboxes

Every chat belongs to a sandbox: a folder of the assistant's own on this phone, plus settings
for what the assistant may do in that chat. A chat stays in the sandbox it was started in for as long as it
exists (see [A chat's sandbox](#a-chats-sandbox)). Open **Sandbox settings** from the chat’s **Sandbox options**,
or manage all sandboxes in **Settings → AI → Sandboxes** (shown while
the AI assistant is on). Tap a sandbox to open its settings.

| Setting | Choices | What it does |
| --- | --- | --- |
| **Network** | Off / Ask each time / On | Whether the sandbox can use Python HTTP, the browser, or queue web downloads. **Ask each time** asks before each Python request, each download submission, and each new site the assistant's browser visits (see [The browser and Network](#the-browser-and-network)). |
| **Your library** | No access / Read only / Read and write | **Read only** lets the assistant search and open your files. **Read and write** also lets it change your library: add links to the download queue, and create notes and rename, move, tag or delete files (see [Change your library](#change-your-library)). |
| **Run code** | Off / Ask each time / On | Whether the assistant can run Python on the sandbox's files. |
| **Browser** | Off / On | Whether the assistant can open web pages in its own browser. It also needs **Network**. Each sandbox's browser has its own sign-ins for the session, and its **Site exceptions** are listed underneath. |
| **On-device model only** | Off / On | Whether chats in the sandbox use only the model on this phone, so nothing in them is sent to a cloud model. See [On-device model only](#on-device-model-only). |
| **Phone control** | Off / Read screen / Read and act | Whether chats in the sandbox can read the app on your screen. **Read and act** also lets them open apps and tap, type and scroll, asking you each time (see [Acting on your phone](#acting-on-your-phone)). Always starts Off, even in Default. See [Phone control](#phone-control). |

New sandboxes start with everything off (including **On-device model only**) unless you choose otherwise under **Options** when you create them. The **Default** sandbox, which holds your existing chats, starts
with what the assistant could already do: **Your library** set to read and write, **Browser** on,
**Run code** on only if the old **Python sandbox** switch was on, and **Network** on if the old
**Python sandbox** and **Sandbox network access** switches were both on, otherwise **Ask each time** (so
the browser keeps working and asks before each new site). A Default sandbox you already had keeps its
settings: if its **Network** is **Off**, its browser doesn't open until you change it. Those two switches are gone: each sandbox's **Run code** and
**Network** now decide on their own.
A sandbox can pick a default model connection or follow the app default. New chats inherit that
choice. Use the chat's connection menu for a thread override, or choose **Use sandbox default**
to remove it. An on-device-only sandbox skips server connections at every level. When adding or
editing a server connection, open the model list and search by the display name or model ID.

The settings apply to every action the assistant can take in that chat, including on-device models
and each step of a plugin. An action the sandbox doesn't allow isn't offered to the assistant at all,
and if it asks for one anyway it's told the sandbox doesn't allow it. Changes apply straight away, even
in the middle of a reply. **Run code** also covers the assistant's tools for the sandbox's files (list, read, write, delete,
new folder, move).
**Ask each time** shows an approval card for every such action, even one whose approval is **Allow**;
the card says why it's asking and has no **Always allow**.
[Approvals](#approvals) still apply on top: a setting that is on still asks first when the action's
approval says Ask, and an action set to **Never** stays hidden.

### On-device model only

Turn on **On-device model only** for a sandbox whose chats should never leave the phone. In such a chat:

- Replies come only from the **On this device** connection (see [Chat on this device](#chat-on-this-device)).
  If the chat was set to a cloud connection, it uses the on-device one instead, and the connection
  menu shows cloud connections as **Not in this sandbox**.
- If there is no on-device connection, the chat doesn't fall back to the cloud: it says so and can't
  send until you add one, or start a **New chat in another sandbox…**.
- Speaking to the assistant and reading replies aloud work only with **On this device** speech.
  **OpenAI-compatible audio**, **ElevenLabs (cloud)** and **Android speech services** (which may send audio to their
  provider) are refused with a message saying so.
- The top of the chat shows **On-device model only: nothing in this chat is sent to a cloud model**,
  and the sandbox's summary ends in **On-device model only**.

It's checked again right before every request, so turning it on in the middle of a reply stops the
next cloud request. It covers the models only: **Network** and **Browser** still decide whether
Python and the assistant's browser may reach the internet. It's off for every existing sandbox,
including Default.

### A chat's sandbox

The top of each chat shows its sandbox, such as **Sandbox: Default**, with a one-line summary of its
settings underneath (for example *Network ask each time · Library read and write · Code off · Browser asks per site*;
with **Network** off a sandbox whose **Browser** is on shows *Browser off (no network)*).

A chat never changes sandbox: it's started in one and stays there, so what it's allowed to do, its folder and its
browser sign-ins never change under it. To carry on somewhere else, open **Sandbox options** (**⋯** next to the
sandbox name) and choose **New chat in another sandbox…**, then pick a sandbox (each shows its summary) or
**New sandbox…**. That starts a new, empty chat there; the chat you were in stays as it is, in its own sandbox. If
you had typed a message and not sent it, **Bring the unsent message** (on unless you clear it) puts it in the new
chat's message box. Nothing else comes along: not the conversation, the chat's connection or instructions, nor
anything approved in the old chat or its sandbox. You can't start one while the assistant is replying.

**New chat** starts in the sandbox you chose last for a new chat (Default at first, or again if that sandbox has
been deleted). Chats from before this version that had no sandbox are in Default. With more than one sandbox,
**Chats** shows each chat's sandbox under its title.

A sandbox's chats are deleted with it. If a chat is still open when its sandbox goes, it shows **Sandbox removed**
and is read-only: it can't send, nothing in it runs, and nothing falls back to Default's settings. Tap
**Continue in a new chat** to start a new chat in the sandbox you chose last for a new chat (else Default), with
your unsent message if there was one.

### Parallel tasks with Git worktrees

When a sandbox folder is a Git repository and `git` is available on this device, you can run several
tasks in the same sandbox at once. **Start a parallel task** (in the workspace's **Code** mode, on the
**Tasks** tab) opens a new chat in the same sandbox — the chat you were in never moves — and gives it its own Git worktree: a hidden
folder `.worktrees/<chat id>` inside the sandbox folder and a branch named `wavepool/<chat id>`, made
from the branch the sandbox folder currently has checked out. The new chat's assistant tools and Python
then work in that worktree folder instead of the sandbox folder itself, so two tasks can edit the same
repository without overwriting each other. The original chat stays as it was, with its own worktree if
it had one.

The **Tasks** tab shows the current chat's branch, its folder and its merge status, and lists the other
parallel tasks in the same sandbox with their branch, folder and whether another chat is running or
waiting for an approval. Tap another task to open its chat; drafts are kept per chat. Merge status is:

| Status | Meaning |
| --- | --- |
| **Clean** | No conflicts found with the base branch. A fresh branch with no new commits also shows Clean; Merge then says there are no new commits. |
| **Conflict** | Merging the branch into the base branch would conflict; resolve it in the worktree first. |
| **Merged** | The branch's commits are already in the base branch, or you merged it here. |
| **Not checked** | An older `git` can't probe conflicts; **Refresh** checks again. |
| **Unavailable** | Git, the branch, the base branch or the sandbox folder couldn't be read. |

**Refresh** checks the branch against its base branch again. **Merge** asks first, then merges the branch
into the base branch in the sandbox folder (the sandbox folder must be on that base branch); it refuses
a worktree with uncommitted changes or a known conflict, and it undoes a merge that fails. **Remove**
asks first too, then deletes the worktree folder (including uncommitted work in it) and keeps the
branch. Removing a worktree never deletes the branch automatically.

Worktrees are **not a security boundary**: they are ordinary folders inside the same sandbox folder, so
the sandbox's settings, approvals, activity log and size limit still apply to every action in them. The
sandbox file manager hides `.worktrees/`. Worktrees need the sandbox folder itself to be the Git
repository root; a folder inside a larger repository is refused. On a device without `git`, worktrees
show as unavailable with a message and the rest of the chat still works. Deleting a chat or sandbox
removes its worktree row from Wave Pool but leaves the folder and branch on disk; **Remove** is no longer
available for it then, so remove the worktree first if you want its folder deleted (**Delete all AI data**
removes the whole sandbox folder). Worktrees are not in library backups.

When the chat runs in Termux or on another computer, tasks and changes use Git there, in the sandbox's folder on that
host. Git must be installed on it. The first time, tap **Set up Git** on the **Changes** or **Tasks** tab: it turns the
folder into a Git repository and saves the files there as the first version. Nothing is uploaded. OpenCode has no shell
in your chats, so it can't commit: commit a task's work yourself in the **Terminal** tab before you tap **Merge**. If
the host can't be reached, nothing is changed and the phone's folder is never used in its place.

### Run a sandbox's chats in OpenCode

Instead of the built-in tools on this phone, a sandbox or a single chat can run in
[OpenCode](https://opencode.ai) on another computer you own (a desktop or homelab server), or in Termux on this
phone. OpenCode then works in a folder for that sandbox on that machine, with its own model and sign-in.

For Termux on this phone, use [Set up Termux](#set-up-termux) below: Wave Pool installs and starts OpenCode there for
you, with no address to type. For another computer:

1. Set up OpenCode on the host. **Settings → AI → Hosts → How to set up a host** lists the steps and has the
   `opencode.json` to copy: it lets OpenCode read files and ask before every edit, and turns off its shell,
   subagents, web tools and anything outside the folder. Start the server with a password.
2. Tap **Add host**, choose **Another computer** and enter a name, the OpenCode address, the workspace folder on the
   host and the server password. Tap **Read certificate**, compare the fingerprint with the one on the host and tick
   **It matches**: Wave Pool then talks only to a server with that certificate. **Add** checks the server first: it
   must ask for its password, have everything Wave Pool uses in its API (any OpenCode version that does is fine) and
   keep to the rules above.
3. Choose where chats run under **Runs on**: for a sandbox in its settings, or for one chat at the top of the chat
   (**Sandbox default** follows the sandbox).

![Settings, AI, Hosts with one paired host and its Check and Remove buttons](../assets/screens/tablet-settings-hosts.png){ .screen }

![A chat that runs on OpenCode on a paired host, warning that its sandbox needs Run code on](../assets/screens/phone-chat-runs-on.png){ .screen }

In a chat that runs in OpenCode:

- The sandbox needs **Run code** set to **On**: OpenCode reads the sandbox's files without asking. Every edit it
  wants to make still shows an approval card first (with no **Always allow**). A tool that runs without your
  approval stops OpenCode and the reply.
- If the host can't enforce the sandbox's settings (for example **Network** is off but OpenCode may fetch web pages,
  or the sandbox is **On-device model only**), the chat says so and nothing is sent. It never falls back to the
  tools on this phone.
- Only text is sent; OpenCode keeps the conversation, and your next message goes on in the same OpenCode session.
  **Stop** stops OpenCode too, and the next message starts a new session.
- Each tool OpenCode runs is listed in the reply's steps and in the sandbox's **Activity**.

**Check** shows a host's OpenCode version and what it enforces. **Remove** forgets the host's address and
password; sandboxes and chats that ran there run on this phone again. Nothing on the host is deleted.

To update OpenCode on another computer, install the latest version there (`npm install -g opencode-ai@latest`),
restart the server and tap **Check**. Wave Pool doesn't stick to one version: it checks that the server's API still
has everything it uses, and says what's missing if it doesn't.

#### Set up Termux

[Termux](https://termux.dev) gives this phone a Linux command line. OpenCode has no Android build, so Wave Pool
installs a small Debian Linux inside Termux and runs OpenCode there. Tap **Settings → AI → Hosts → Add host**: when
Termux is installed (and isn't a host yet), **Where** is already set to **Termux on this phone**. (You can still
choose **Another computer**.) There's no address to type: OpenCode always runs on this phone at 127.0.0.1:4096.

1. **Get Termux** if it isn't installed. Use the F-Droid version: the Play Store one is out of date.
2. Two one-time steps that Android and Termux leave to you. First, Termux only takes commands from other apps when
   you allow it: open Termux, paste and run the command shown (tap **Copy command**):

    ```sh
    mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings
    ```

    Then tap **Allow** to let Wave Pool run commands in Termux. If you refused before, Android no longer asks: tap
    **App info**, then **Permissions** → **Additional permissions** → **Run commands in Termux environment**.
3. Tap **Set up Termux**. The rest runs by itself, each step ticked off as it finishes: install Linux (a Debian Linux
   of its own, called `wavepool`, so it never touches a Linux you installed), install Node.js, git and the latest
   OpenCode, make the workspace folder (`/root/wavepool` in that Linux) with the recommended `opencode.json`, start
   OpenCode with a new random password (you never type it) and check the connection. This downloads a few hundred
   megabytes and can take a while. You can close the dialog: it carries on, and Hosts shows *Setting up Termux…*.
4. If a step fails, the dialog says which one and why; tap **Retry** to carry on from that step.
5. Once it says **Connected**, sign OpenCode in to a model provider: tap **Sign in**, Termux opens and OpenCode asks
   which provider to use. Back in Wave Pool, tap **I've signed in** so OpenCode restarts with it. Then choose the
   new host under **Runs on** as above. Its [terminal](terminal.md) opens Bash in that Linux.

Wave Pool only ever runs these fixed setup steps in Termux. The assistant can't run commands there, and nothing you
type in a chat reaches Termux except as a message to OpenCode.

A Termux host has two more buttons:

- **Restart** starts OpenCode again. Android sometimes stops Termux in the background; when a chat finds OpenCode
  isn't answering, Wave Pool starts it again by itself before it gives up.
- **Update OpenCode** installs the latest OpenCode in Termux and restarts it.

To remove everything, tap **Remove**, then in Termux run `proot-distro remove wavepool` (this deletes that Linux and
the workspace folder in it).

![Add host on Termux on this phone, with the setup steps ready to start](../assets/screens/phone-settings-termux.png){ .screen }

!!! note "Not yet tried on a phone"
    Set up Termux has been checked here with a stand-in Termux and the scripts against a real OpenCode server, but
    not yet on a phone: Termux's permission, the downloads inside Termux and Android keeping OpenCode running need a
    real device. Neither has a host over a real network.

### Create, rename and delete sandboxes

- **Create**: tap **+** in the sandbox sidebar, open **Sandbox options → New chat in another sandbox… → New sandbox…**
  in a chat (a new chat starts in it; the chat you were in stays where it is), or tap **New sandbox** at the bottom of
  **Settings → AI → Sandboxes**. All three open the same **New sandbox** dialog. Type a name and tap **Create** for the
  quick path: an empty folder, everything off, running on this phone with the app's default model. To choose more
  first, tap **Options**: it shows every setting in four sections, **Where it runs** (default model, **Runs on**,
  **On-device model only**), **Files and code** (**Your library**, **Run code**), **Network and browser**
  (**Network**, **Browser**) and **Phone control**. They are the same controls as **Sandbox settings**, and
  what you choose is saved together with the sandbox. **Runs on** is greyed out, with the reason, until you have
  paired a host in **Settings → AI → Hosts**. **Site exceptions** appear in the sandbox's settings once it exists.
  On a phone the dialog fills the screen height and scrolls; **Create** stays in view.
- **Rename**: open the sandbox in **Settings → AI → Sandboxes** and tap **Rename**. Default can be
  renamed too.
- **Delete**: open the sandbox in Settings and tap **Delete sandbox**. Wave Pool asks first and says how
  many chats it has. Deleting it removes the sandbox, **every file in its folder**, its browser sign-ins and its
  site exceptions from this phone, and can't be undone. If it has chats, the box **Delete its N chats too** decides
  what happens to them. Left unticked (the default), the chats stay in the list under **Sandbox removed**, in
  Default's chat list: you can read and export them, but they can't send, and **Continue in a new chat** copies
  nothing but your draft into a new chat. Ticked, they are deleted too. A chat never moves to another sandbox.
  The Default sandbox can't be deleted.

### Browse a sandbox's files

While the AI assistant is on, the file manager lists your sandboxes under **Sandboxes**, below your
folders and tags in the sidebar (on a phone, open **☰**; on screens without the sidebar, each sandbox
is a chip at the end of the folder chips). Tap a sandbox to see its folder. It opens in the same
[file browser](tour.md#one-file-browser-everywhere) as your library, labelled **Sandbox: <name> · files**
at the top so you can tell it apart from your library:

- **Folders** come first, then files with their sizes. Tap a folder to open it; **Back** goes up one
  level, and the breadcrumb (**Sandbox files** › **trip** › …) jumps straight to any folder above. The
  header shows where you are and how much of the sandbox's 256 MiB is used. **Search** keeps the names
  that match in this folder, and the sort menu orders files by **Name A–Z**, **Largest** or **Type**
  (folders stay first). Tap
  **Refresh** to see files the assistant saved while the folder was open, or **Activity** (the history
  icon) to see the sandbox's [activity log](#sandbox-activity).
- **Text files** (such as `.md`, `.txt`, `.csv`, `.json` or `.py`) open read-only inside Wave Pool,
  up to their first 512 KiB. Other files (PDFs, images, videos and anything else) open in another app
  through Android's **Open with** chooser: Wave Pool's own reader, player and image viewer only show
  library files for now.
- **⋮** on a file offers **Open with…** and **Share…** (the other app gets read-only access to that
  one file), **Copy to library** (see [Copy between a sandbox and your library](#copy-between-a-sandbox-and-your-library))
  and **Delete**. On a folder it offers **Delete**, which removes the folder and everything
  in it.
- **Delete** always asks first and can't be undone. If the assistant is working in that sandbox at the
  time, the delete waits until its current step has finished.

Sandbox files stay separate from your library: they don't appear in **All files**, folders, search or
on your other devices, and the assistant's library tools don't see them. Names starting with `.` are
kept for Wave Pool's own use and aren't shown. Turning the AI assistant off hides the Sandboxes section
and closes any sandbox you had open; the files stay where they are.

### Copy between a sandbox and your library

A copy is the only way a file crosses between a sandbox and your library, and the original always
stays where it was.

- **Sandbox → library, by hand**: tap **⋮** on a sandbox file, then **Copy to library**. The copy is
  added to **Unsorted** like any file you add, so it shows up in your library, search and on your other
  devices. Copy folders one file at a time.
- **Library → sandbox, by hand**: select one or more files in your library (long-press), open **⋮** in
  the selection bar and tap **Copy to sandbox…**, then pick the sandbox. The copies go into the top of
  that sandbox's folder. This is offered while the AI assistant is on, and only for this device's files:
  download a file from another device first.
- **By the assistant**: in a chat, the assistant can copy a file from the chat's sandbox into your
  library (optionally into a folder, which it creates if needed), or copy a library file into the
  chat's sandbox (optionally into a folder there) so Python can work on it. Both start on **Ask every
  time**. Copying into the library needs the sandbox's **Your library** set to **Read and write**;
  copying into the sandbox needs **Read only** or **Read and write**. Both also need **Run code** on
  (with **Ask each time**, you're asked before each copy), because the sandbox's files follow
  **Run code**.

A copy never replaces a file: if the sandbox already has a file with that name, the copy is named
like `report (2).pdf`. A copy that would take the sandbox over its 256 MiB is refused. Files in the
Trash, files still being added, and files on your other devices can't be copied into a sandbox. A
linked file (one kept where it was, with **Copy into the library** off) is copied from where it is, as long as Wave Pool
can still read it there.

### Open files and browser from chat

Swipe down on the chat header or tap **Files and browser** to reveal the workspace. The **globe** beside
it opens the sandbox's browser in one tap, on the workspace's Browser tab, and your chat stays where it was.
When the sandbox's Network is off the globe is dimmed, and tapping it says why instead of opening anything.
A **Standard | Code** switch at the top of the workspace chooses its mode. **Standard** is the calm
chat-first view; **Code** adds the tabs for changes, parallel tasks and the terminal. Switching modes
or tabs never leaves your conversation: the same chat, history, unsent draft, running reply and
pending approval stay on the thread, and **Restore chat** is always at the bottom.

- **Standard** has **Files** and **Browser**. **Files** opens the chat’s sandbox folder in the same file
  browser as the library and the sandbox screen (storage label, breadcrumbs, search and sort). **File scope**
  offers the library and peers or Downloads. **Browser** opens the browser for the same sandbox.
- **Code** has **Files**, **Changes**, **Tasks** and **Terminal**. **Files** is the same sandbox folder,
  with **Activity** and, when the chat has a worktree, a line under the storage label showing its branch and folder. **Changes**
  shows the read-only Git diff (see [See changed files](#see-changed-files)). **Tasks** shows the chat's
  worktree and the other parallel tasks in the sandbox (see
  [Parallel tasks with Git worktrees](#parallel-tasks-with-git-worktrees)). **Terminal** is your own shell
  for this chat and sandbox (see [Terminal](terminal.md)).

The workspace remembers the mode and tab for each chat. **Browser** is only offered in Standard, so
switching to Code hides any page that was showing; returning to Standard's **Browser** tab brings the
same page back. Swipe up on the chat bar, tap **Restore chat**, or use Android Back to return to the
draft. Back in a sandbox subfolder goes up one folder first; the breadcrumb jumps to any folder above.

A pending permission request opens a sheet over the workspace. **Later** dismisses the sheet and
leaves the request pending. Use **Review** in the pending bar to open it again. Use
**Open chat** to see the conversation before deciding. A request always shows the sandbox it
affects and uses the same permission decision as the in-chat card.

### See changed files

In **Code** mode’s **Changes** tab, the changed-files panel shows a read-only Git diff for the chat's worktree
(if it has one) or its sandbox folder. It works for edits made by the assistant, the terminal, or another app
that changes this folder, as long as it is a Git repository on this phone and Git is installed;
nothing extra needs to be sent by the agent. If the folder isn't a Git repository or Git isn't available, the
panel says so instead of failing.

- The header names the worktree branch and base branch (or says Sandbox folder), the current branch or detached
  HEAD, and "Local host (this phone)". **Unstaged** shows working-tree changes (including untracked files); **Staged** shows changes in
  the index. Use **Ignore whitespace** to hide whitespace-only differences, and **Side by side** on a wide
  screen to compare old and new columns; on a phone the diff is a single inline column.
- Each file has a status badge (Added, Modified, Deleted, Renamed, Copied, Type changed or Conflict), with
  renames shown as `old → new`. Tap a file to see its diff with line numbers, syntax highlighting, added and
  removed lines, and **Previous hunk** / **Next hunk** buttons to jump between changes.
- **Refresh** re-reads Git, and the panel also refreshes when you return to it and every few seconds while
  open, so edits made in the terminal or another app appear without asking the assistant.
- Binary files and very large diffs show a safe notice instead of the content. Conflicted files show Git's
  combined conflict diff.
- The panel is read-only: it never stages, discards or edits files, and opening it doesn't leave your chat or
  unsent draft. Staging and discarding may come later behind explicit confirmations.
- For a chat that runs in Termux or on another computer, the panel shows the changes in the folder there and names
  the host. It refreshes less often than on the phone.

### Approve an environment change

The assistant can request one empty folder at an exact path in the active sandbox. The permission
card names the sandbox, path, and reason. **Allow once** applies only to that request. The folder
stays until removed through Files. Missing parents cause the request to fail without writing anything.
The assistant can also request access to read one existing file at an exact sandbox path. The
permission card shows the reason and how long access would last. Approving shares file text
with the selected model, including its server if the model runs remotely. The request can cover
one read, the current reply, or future reads at that path until you revoke access.

To revoke saved access, open **Settings → AI → Sandboxes**, select the sandbox, then choose
**Revoke** beside the path in **Persistent file access**. A saved grant also covers replacement files
at that path. Revocation stops future reads through that grant. Text already shared can still be
in the conversation. Environment requests only cover folder creation and file reads.

Permission prompts remain beside the composer. A prompt expires after two minutes or when its
sandbox or execution host changes. The chat shows its decision and sandbox activity records the outcome.

### Sandbox activity

Each sandbox keeps a log of what happened in it: what the assistant read, wrote, ran and fetched there,
and what you deleted or copied by hand. Open it with **Activity** in the sandbox's settings
(**Settings → AI → Sandboxes**) or the history icon at the top of the sandbox's folder in the file
manager. The newest entries are at the top, grouped by day. Each entry shows:

- the time, who did it (**Assistant** or **You**) and what: a tool, a Python run (with how long it took
  and how many files it changed), a network request from Python (its method, site and path), a
  [browser download](#browser-downloads) (its site and path, and where it was saved), or your delete or copy;
- a short summary of what it was given, such as the file's path;
- how it ended: **Done**, **Refused by sandbox** (the sandbox's settings don't allow it), **Denied by
  you** (you said no, or set it to **Never**) or **Failed**, with a short result line.

The log never keeps file contents, the text the assistant wrote, Python code, request bodies, or keys,
tokens and passwords: long or secret-looking values are hidden, web addresses keep only the site and
path, and a tool that returns content (reading a file, running Python, a web page) is shown as how many
characters it returned. Each sandbox keeps its last 1,000 entries from the last 90 days. Tap the
**Clear activity** icon to empty the log (Wave Pool asks first). Deleting a sandbox deletes its log,
and **Delete all AI data** deletes every log. Nothing is recorded while the AI assistant is off.

## Python workspace and plugins

Set a sandbox's **Run code** to **On** or **Ask each time** (see [Sandboxes](#sandboxes)) to let
the assistant work with the files in that sandbox's folder and run Python on this device in chats in
that sandbox. With **Run code** off, these tools and `run_python` aren't offered at all. Other
sandboxes' files are out of reach, and so is everything outside the sandbox's folder.

The folder holds real files of any type, in folders of their own. The assistant can:

- **List** the folder (or one subfolder), with every file's size and how much of the sandbox is used.
- **Read** a text file, 16 KiB at a time by default and at most 64 KiB per read; it reads on from
  where it stopped for longer files. Files that aren't UTF-8 text (images, PDFs, archives) can't be
  read this way; it's told the file's type and size and can open them from Python instead.
- **Write** a text file (up to 1 MiB per write), creating any folders in its path.
- **Delete** a file or an empty folder. A folder with anything in it is deleted only when the
  assistant asks for it and everything in it.
- **Make a folder** and **move or rename** a file or folder. A move never replaces an existing file.

Paths are relative to the sandbox folder, such as `reports/2026/summary.md`. Paths that start with
`/`, contain `..`, or have a name starting with `.` are refused, and links aren't followed. Names
starting with `.` are kept for Wave Pool's own use and don't show up in lists. A sandbox can hold up
to 256 MiB; a write that would go over it is refused until something is deleted.

Python runs on a copy of the sandbox folder: its files are in the current directory, in their
folders. Each run copies in files of up to 8 MiB each and 16 MiB in all (at most 1,000 files);
larger files stay in the folder but aren't copied, and the assistant is told which ones were left
out. When the run ends, files it created or changed (any type, up to 8 MiB each and 16 MiB in all)
are saved back to the folder, files it deleted are deleted, and new folders are created. Names
starting with `.` aren't saved. If anything in the result isn't allowed, or the run fails, nothing
is saved. Each run has a time limit and starts with Python's standard library.

The sandbox's **Network** setting decides whether scripts and plugins can make HTTP or HTTPS requests,
including requests that send data from the sandbox's files:

- **Off**: every request fails with *Sandbox network access is off*.
- **Ask each time**: each request shows an approval card with its method and address. **Allow once**
  sends it; **Deny** makes it fail in the script. Time spent on the card doesn't count toward the
  run's time limit.
- **On**: requests go ahead without asking.

The setting is checked for every request, so changing it applies to the next request of a run that
is already going. Denied bridge requests appear in the activity log with method, host and path.
The HTTP bridge uses a separate client without saved browser cookies or AI connection keys. It
returns redirect responses to the script. A follow-up request passes through the same network check.

The app sends chat requests directly to the configured model endpoint, even with sandbox Network
off. To keep model requests on this phone, enable **On-device model only**. Approved downloads
already handed to the library queue can be stopped in **Downloads**.

```python
from stillwater_http import request

response = await request("https://example.com")
print(response["status"], response["body"][:300])
```

`request` also takes a `method`, optional `headers`, and an optional text `body`. The response
includes `status`, `headers`, and `body`. Redirects are returned to the script as HTTP responses.
The sandbox accepts up to 64 KiB per request and 256 KiB per response body.

Ask the assistant to create a plugin for a task you repeat. A plugin can combine built-in actions
with a Python script. It first appears disabled in **Settings → AI → Plugins**. Open **Review** to see
the action permissions, arguments, and script before approving it. Enabled plugins appear as
assistant tools. Each step still follows the approval setting for the built-in action it invokes.
A plugin is offered in a chat only when the chat's sandbox allows every one of its steps, so a plugin
that runs Python is offered only where **Run code** isn't off.

## Privacy and deletion

Messages, file metadata you discuss, PDF pages you attach, and results from approved actions
go to the configured server. Browser tools can include text or screenshots from the visible page. Chats and AI settings are stored on this device and excluded from
library backups and peer sharing.

Turn off **AI assistant** to hide the chat and cancel active requests. Connections, saved keys,
approvals and chats are kept unless you select **Also delete all AI data** in the confirmation.
While the assistant is on, **Delete all AI data** in Settings removes the saved conversations,
connections, keys, approvals, custom instructions, sandboxes with their files (including worktrees) and activity logs, and plugins. Markdown files you've saved or shared
are managed by their destination apps.
