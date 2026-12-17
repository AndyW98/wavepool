# Practise with a score

When you open a MusicXML score, a bar under the music lets you hear it played back and practise
with a metronome. It works offline and never needs AI. Playback is optional: leave the bar alone
and the score is just a score. The score always shows the system bars and a **Back** button at the top;
it never goes full screen (Concert Mode is for PDFs).

## Play it back

- **Play / Pause** plays the first part (first voice) as simple synthesized tones. Rests are
  silent and tied notes sound as one long note. The current note is highlighted as it plays.
- **Tempo** is the slider (40 to 208 quarter notes per minute). It starts at the tempo written in
  the score, or 100 if there is none. Change it before you press Play; it is locked while playing.
- **Stop** appears while playing or paused and returns to the start.
- Playback stops when you leave the score, start editing, or send Wave Pool to the background.

## Start from a bar

Tap a note, then press Play: playback starts at that note's bar ("From bar 5"). **Clear** goes back
to the start of the score.

## Metronome and count-in

- **Metronome** clicks every beat of the time signature, with an accent on beat 1.
- **Count-in** plays one bar of clicks before the music starts.
- Switch **Notes** off to hear only the clicks, with the highlight still moving across the score.

## Skip the bars you don't play

When the part has bars that are only rests (a whole-bar rest, a run of rests or a multi-measure
rest), a **Skip rests** chip appears under the music. Switch it on and playback jumps over those
bars, so a rehearsal goes straight from one entry to the next:

- Before each bar that follows skipped bars you hear **one bar of clicks** at the current tempo, so
  you can count yourself in; the highlight is already on the note you come in on.
- A bar that is still sounding a note tied from the bar before is played, not skipped.
- Tap a note in a rest run (or press Play from one) and playback starts at the next bar you play,
  with the same bar of clicks. Rests at the very end are not played.
- It is off by default and Wave Pool remembers your choice. It can only be changed while stopped.

## Transposing instruments

If the score is for a transposing instrument (set in **Score settings**), playback is at **concert
pitch**, the pitch that actually sounds. Use the **Concert pitch / Written pitch** chip to hear the
notes as written instead.

## Play along on the original page

A PDF or photo you converted with **Convert to MusicXML** stays on the **original page**: your edition,
your page breaks and your pencil marks. A **play bar** along the bottom plays the converted MusicXML, and
a cursor moves across the page in time with it.

![The play bar under a converted part, with bar 17 chosen and marked on its line](../assets/screens/phone-reader-play-along.png)

- **The measures** run along the play bar in order, numbered, with a short tick where a new line starts and
  a tall one where a new page starts. **Tap** a measure, or **drag** along the bar, to choose where to start.
  The page turns to it and marks the measure for a moment. While playing, the dot on the bar follows the
  music, and choosing a measure moves playback there.
- You can also **tap a measure on the page** to start there, where Wave Pool is sure which measure it is.
  If a tap doesn't choose anything, use the play bar.
- **Play / Pause**, **Stop**, **− / +** for the tempo and **Metronome** sit on the bar. The options button
  (sliders) has **Count-in bar**, **Play the notes** and the tracking choice.
- **Tracking:** **Cursor** (the default) draws a thin line across the staff at the note being played,
  moving smoothly with the beat. **Note highlight** draws a soft box over the note instead. **Tracking off**
  draws nothing. The choice is kept for all your scores.
- **Page / MusicXML** switches between the original page and the rendered MusicXML, even while playing:
  the music carries on from where it is. Each score remembers which view you last used. Tap a note in the
  MusicXML view to start from its bar. To correct notes, open the MusicXML file itself (see
  [Fix a score](convert-sheet-music.md#fix-a-score)).
- **Pages turn by themselves** when the music reaches a line that isn't on screen, in every layout. In
  **Half pages**, reaching the bottom half of a page brings the top of the next page in above it. Your own
  turns always win: turn early with the pedal and Wave Pool never turns you back.
- **×** hides the play bar for this score. **⋮ → Play along (MusicXML)** brings it back. It's hidden in
  Concert Mode and while you draw (the music keeps playing).

### When Wave Pool isn't sure

Wave Pool never guesses note by note. Where it couldn't match the printed notes to the MusicXML, it
marks the **whole measure** (a soft box), and where it couldn't even find the bar lines, the **whole
line**. The play bar says how much of the score is followed note by note. If you edit the MusicXML so
that a measure's notes change, that measure is followed by the bar from then on; if you add or delete
measures, tracking stops for that score and the bar says to convert the pages again.

Photos work the same way: tap the photo in your library to open it in Wave Pool (pinch to zoom,
double-tap to fit), and the play bar appears if it has a converted MusicXML.

## Limits in this version

- Repeats, tempo changes within the piece and other parts or voices are not followed.
- Play-along needs a score converted by this version of Wave Pool (convert older ones again). Piano and
  other multi-staff scores, and handwritten music, aren't followed yet.
- Looping a passage and an end point are not available yet.
- The sound is a plain tone, meant for pitch and rhythm rather than for listening pleasure.
