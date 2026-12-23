# Jot design review • Writing without interruptions

23 December 2026 · Creative director review by Opus 5.6

**Keep the pen moving.** The most valuable change would be to save the first stroke after moving a selection. Pair it with protection against accidental toolbar taps. Try eraser feedback separately so that changes in e-ink flashing are easy to judge.

This review draws on the code at `bf3f54d`, the design notes, the owner's reports and four screenshots. The toolbar screenshot predates Find, the filename, Paste and Fit. The code supplied the current layout. The proposals have yet to be tried on a tablet.

## Protect the next stroke

**1. Write straight out of a selection.** Move a word with the lasso and start writing outside the box. [SelectionLayer](../../notes/app/src/main/java/com/fzizzle/epapernotes/ui/SelectionLayer.kt) dismisses the selection and discards that entire gesture, even a long stroke.

Keep a short tap as dismissal. Capture points from pen-down and, once movement passes the existing threshold of about 2 mm, pass the whole stroke to the chosen tool. A pen writes and a lasso starts a new loop. The fallback drawing path could show a thin grey trace until lift. Test dots and short accents carefully because they can still look like taps. Back could release the selection before leaving the document.

**2. Ignore toolbar taps during contact.** In [WritingActivity](../../notes/app/src/main/java/com/fzizzle/epapernotes/ui/WritingActivity.kt), volume keys and held arrows have safeguards during writing. Single taps on the arrows, Undo, Redo or the page number can interrupt a stroke. Ignore taps that begin while the nib is down. Accept a deliberate tap immediately after lift. Extending the page's palm rejection delay to the strip would make quick tool changes feel unreliable.

**3. Show where the eraser went.** The owner reports no trail under button 2. Waiting for the eraser to rest saves flashes, but erased words can remain visible for up to three seconds. Run two separate trials on the Boox.

- Try a thin grey trail. Check whether the pen SDK's `setEraserRawDrawingEnabled` works when the button is pressed near the panel, where touch events may be missing.
- After the eraser rests, refresh only the rectangle around the erased strokes, as Find does when switching hits on one page. Retain the current single refresh if the smaller update flashes or leaves distracting ghosts.

## Conveniences to try next

| Idea | How it helps | What to watch |
|---|---|---|
| Three recent pens | Show three strokes in the style popup, each at its actual colour and relative width. Changing from medium black to fine red takes two taps instead of four. Keep familiar combinations in stable positions. | The popup gains a row. Check [colour legibility](../../notes/TESTING-pen-styles.md) first. |
| Tap the grey margins to turn | A finger tap in the unused right or left band turns a page. Keep it off by default, retain palm rejection and do nothing beyond the last page. | Drop it if a resting palm causes even one unwanted turn. Full-width pages still need the existing controls. |
| Continue with this snip | While holding a snip, offer to add a dotted page with the question at the top and the pen ready below. Four actions replace six. | Adding a page currently clears undo history. Allow the placed snip to be undone. |

Keep the visible strip, the fixed pen buttons and the single refresh on tool selection. Hiding controls on hover would add panel updates for about 4% more page height. The library can stay as it is.

## A tablet test that measures interruptions

Use scratch copies of the same workbook for 15 minutes on each build. Tally every time Jot makes you stop, repeat a gesture or look away. Aim for **zero lost strokes and at least 50% fewer interruptions**. Record flashes separately so a quieter screen cannot hide a missed mark.

| Drill | Pass condition |
|---|---|
| Move a word and immediately write outside the box 20 times, then dismiss with 20 taps | All 20 first strokes stay and no tap leaves a dot |
| Write across the top line for two minutes with a hand against the strip | No accidental turn, undo or cut stroke. Tool taps work immediately after lift |
| Erase five separate words and write again, ten runs | Visible feedback before lift, at most one flash per run and every next stroke kept |
| Switch between black medium and red fine ten times | Two taps per change once both combinations are saved |
| Write a full page with margin taps enabled | No accidental turn |
| Carry a question to a new page five times | The question stays readable and writing can resume within four actions |
