# Practise with a score

When you open a MusicXML score, a bar under the music lets you hear it played back and practise
with a count-in. It works offline and never needs AI. Playback is optional: leave the bar alone
and the score is just a score. The score always shows the system bars and a **Back** button at the top;
it never goes full screen.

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

## Count-in

- **Count-in** plays one bar of clicks before the music starts, with an accent on beat 1.
- Switch **Notes** off to play silently (only the count-in and lead-in clicks sound), with the highlight
  still moving across the score.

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

## Limits in this version

- Repeats, tempo changes within the piece and other parts or voices are not followed.
- Looping a passage and an end point are not available yet.
- The sound is a plain tone, meant for pitch and rhythm rather than for listening pleasure.
