# Iteration 16 status

Tracker is [#177](https://github.com/AndyW98/wavepool/issues/177). The integration branch is `iteration-16`. It isn't on `main`.

## Built

- #167 and #170: the project rules now say other people may use the app, and [Model licences](model-licences.md) records which
  models they may be given.
- #168: faster chat and Kokoro engines for phones whose processor has the instructions; others keep the plain build.
- #169: the last voice stays loaded for a minute, so the next reply starts sooner.
- #171 and #175: several models per job, now including Gemma 4 E4B, Qwen3.5 2B and Whisper large v3 turbo.
- #172: each model is tested in a separate process.
- #173: the optimizer chooses, tunes and switches over, and can undo it.
- #174: **Optimize my AI** at the top of **Settings → AI**.

## What has and hasn't been checked

The JVM tests cover the logic with fakes, and the screens were rendered on a phone, foldable and tablet size. **Nothing in this
iteration has run on a phone:** no engine build, no model test, no full run. The three models added in #175 have never
been downloaded or loaded by the app.

Left out so far:

- Chat's conversation length isn't tuned.
- Tests don't pause when the screen turns off. Step 7 below shows whether they need to (#172 asks for it above 10%).
- The app links to Supertonic 3's terms but doesn't include their full text.
- The voices' quality order is a placeholder until people have compared them by listening.

## Before it can go to `main`

- The owner approves the wording in `AGENTS.md` (#167) and the [licence list](model-licences.md) (#170).
- The checklist below passes on phones with low, middle and high memory (#176).

## Phone checklist

Use a phone that is plugged in and on Wi-Fi. For each phone note its memory, how long the run took and what **Details** shows.

1. Open **Settings → AI** and turn AI on. The large **Optimize my AI** card is the first thing on the page.
2. Tap **Optimize**. Check the download size and free space it states, then start without accepting the extra terms.
3. Lock the phone for ten minutes during the run, then open the app. The run should have carried on.
4. Use voice mode or record something during a test. The run should wait, then carry on.
5. Swipe the app away during a run and open it again. The run should carry on without repeating finished tests.
6. When it finishes, open **Details**, copy the figures into #176, and note any model that crashed. The app itself must
   have stayed open.
7. Run again twice, once with the screen on throughout and once with it off, and compare the times in **Details**.
8. Turn on flight mode. Chat, speak to the assistant, have a reply read aloud, transcribe a recording and isolate a part.
9. Tap **Undo**. The models, voice, speech settings and default chat connection should be as they were before.
10. On a phone set to another language than English, with **Text to speech** on **Android speech services**, run it. Android's
    voice should still read aloud, and the results should say so.
11. Start a run and tap **Stop**. Nothing about the setup should have changed.
12. Start a run and turn AI off. The run should end, and its unfinished downloads should be gone.
13. Turn on TalkBack and go through the card, the progress and the results.
