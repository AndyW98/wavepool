# Convert sheet music to MusicXML

Wave Pool can turn a printed part into a **MusicXML draft**. You can open the draft in MuseScore or another
notation app to play it back, transpose it or edit it. Conversion uses your own AI connection, so it needs
an AI model that can see images (see [Connect a provider](ai-assistant.md#connect-a-provider)).

!!! warning "It's a draft"
    AI models misread notes, rhythms and accidentals. Check the draft against the page before you rely on
    it, especially for a performance.

## Convert a score

1. Turn on the AI assistant and add a connection that can see images: OpenRouter, Gemini, ChatGPT or Claude.
2. Open the PDF in Wave Pool and choose **⋮ → Convert to MusicXML…**.
3. Choose **This page** or **All pages**, then **Convert**. The button fills as each line of music is
   read. **Cancel** stops it, and nothing is saved.
4. When it finishes, **"‹title› (MusicXML)"** appears in the same folder as the score, linked to it. The
   dialog lists anything that looked wrong, such as a measure whose notes don't add up to the time
   signature. **Open** shows the draft in Wave Pool's score viewer, the same as tapping it in your library (see below).
5. Back on the PDF, a play bar appears under the pages: you can now play along on the original page
   (see [Play along on the original page](practise-with-a-score.md#play-along-on-the-original-page)).

While converting, Wave Pool also notes where each line, bar and note is on the page, by looking for bar
lines and noteheads in each straightened line and matching them to the music the AI read. This needs no
extra AI requests. The map is saved inside the MusicXML file, so it is backed up with it.

## Open MusicXML files

Tap a `.musicxml` or compressed `.mxl` file in your library to view the score offline. To open the
original file in a notation app such as MuseScore, tap **Open with another app** in the viewer,
or select the file in the library and tap **Open with**.


## Fix a score

In the score viewer, tap **Edit** (✎), then tap a note or rest to select it (it turns blue). A panel
under the score has two tabs:

**Note**
- **Pitch:** tap a letter (C–B); use **Octave − / +** to move it; **Accidental** writes ♭, ♮ or ♯, or
  **From key** goes back to what the key signature says.
- **Length:** whole through 32nd, plus **Dotted** or **Double-dotted**.
- **Marks:** **Tie to next**, **Staccato**, **Accent**, **Tenuto**, **Fermata**.
- **Dynamic:** pp, p, mp, mf, f or ff, written just before the note.
- **Change:** **Make a rest** (or **Make a note**), **Insert before** or **after** (a copy), **Delete**
  (leaves a rest of the same length, so the measure still adds up).

**Measure** (the selected note's measure)
- **Insert before** or **after** an empty measure, or **Delete measure**.
- **Barline at the end:** single, double or final; **Repeat from here** and **Repeat back at the end**.
- **From this measure on:** change the key, time signature or clef.

**Score settings** (the sliders icon in the top bar) covers what's global: title, composer, instrument,
transposition (for example *B♭ (clarinet, trumpet)*), key, time signature, clef and tempo. Correcting a
misread key re-spells the notes that have no written accidental, so they follow the new key.

Undo and redo are under the panel. A red line names any measure that no longer adds up to the time
signature. **Save version** keeps your changes as a new version; the earlier ones, including the
original draft, stay, and the viewer opens the newest. Leaving with unsaved changes asks whether to save.

Editing covers one staff and one voice. Anything else in the file (other parts, lyrics, slurs) is kept
but can't be edited here.

## Convert a photo

1. Choose **+** (Add files). With the AI assistant on, **Sheet music to MusicXML** appears at the bottom.
2. Choose **Choose a photo** to pick one from your gallery, or **Take a photo** to use the camera. Hold the
   phone level over a flat, well-lit page and fill the frame with the music.
3. Choose **Convert**. Wave Pool whitens the table around the page, evens out shadows and straightens each
   line of music along its own slope or curve, then reads it like a PDF page.
4. If it works, the photo and **"‹title› (MusicXML)"** are added to the folder chosen in the sheet, linked
   together. If you cancel, or nothing could be read, the photo isn't kept.

How it works: Wave Pool finds each line of music on the page, straightens it, and sends it to your AI
connection as two overlapping halves, so the model sees the notes larger. It asks for the notes in ABC
notation, then builds and checks the MusicXML on your phone. The key, time signature and note length carry
over from line to line. If no lines of music can be found on a page that has music on it, the whole page is
sent at once instead, with a warning to check it closely: that is less accurate than line by line.

## What works best

- **Clear printed parts for one instrument**, such as a clarinet, flute or saxophone part. Piano and other
  multi-staff scores, chords, lyrics and grace notes aren't supported yet.
- **A strong vision model.** In published tests the largest models read music much better than small or
  "flash" ones.
- **Photos that fill the frame with the music.** Tilt, a slight angle and page curl are straightened out line
  by line, and shadows are evened out. A small page in a big photo, with lots of table around it, is harder:
  lines can be missed. Compare the draft with the page.

Requests are billed by your AI provider. A page usually takes one request per line of music. Keep the reader
open while it runs.
