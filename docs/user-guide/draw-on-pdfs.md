# Draw on PDFs

Open a PDF in the reader. Wave Pool keeps your notes in separate ink layers and saves each
version with its date, device, and optional name. The PDF you added stays intact.

![A PDF with the ink toolbar and a selected version on a tablet](../assets/screens/tablet-reader-ink.png){ .screen }

## Draw and save a version

1. Tap **Draw**, or the small handle on the screen edge, to open the toolbar. Choose one of the three pens, the highlighter, or the eraser.
2. Use **Undo** and **Redo** for draft edits. You can erase an earlier version's ink while making
   a new version. The earlier version keeps its original markings.
3. Tap **Save version** to name this branch of the document. Leave the name blank for an unnamed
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

The toolbar is hidden when you open a PDF, so the page gets the whole screen. A small handle sits
on the edge of the screen. Tap it to show the toolbar and turn drawing on, and tap it again, or the
arrow at the end of the toolbar, to hide it and turn drawing off. The toolbar floats over the page:
opening or closing it never moves, resizes or rezooms the page, and it stays put while you draw.

Choose which edge carries the handle in **Settings > Library & playback > Annotation toolbar**:
**Left**, **Right** (the default) or **Both**.

Wave Pool doesn't open the toolbar when you pull a stylus out of its holder. Android has no standard
event for that, so use the handle.

## Pick a version

Use the version picker on the reader's top bar to open **Original** or a saved version. When a PDF
opens, Wave Pool chooses the newest version from this device or an online peer. That selection stays
fixed while you read.
Choose an earlier version and draw to start another branch from it.

Wave Pool matches identical original PDFs by SHA-256, even when the copies have different
names. Your allowlisted devices share the version tree while online. A version that needs
ink from an offline device shows **Needs** and the device's name. Peer ink is streamed into
memory. Draw on a PDF in **This device** to save a new layer, including when its parent
version lives on another device.

## Print

Pick the version you want in the reader. Open **Reader options → Print**. Android shows your
printers and **Save as PDF**. The printed pages include the chosen version's saved ink.

## Record audio

You can record audio from the reader, for example a talk or a lesson that goes with the document.
See [Record audio](record-audio.md).

Backups include the local version layers. Restoring the PDF brings its layers back.
