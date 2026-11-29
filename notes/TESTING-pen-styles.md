# Pen and highlighter styles

Use a scratch copy of a slide PDF with black text on white. Keep that copy for the laptop check.

- [ ] Install the debug app and its Android test APK. Run `com.fzizzle.epapernotes.ui.PageViewDrawStrokeTest`, `com.fzizzle.epapernotes.pdf.PdfFileStrokesTest` and `com.fzizzle.epapernotes.ui.ReadingPrefsTest`. Then run the full instrumentation suite with `-e notPackage com.fzizzle.epapernotes.check`.
- [ ] Start on Pen. Tap Highlighter once to switch and again to open its popup. Pick Green. The popup should close and the strip band should turn green. Switch back to Pen. Tap Pen again and try Blue, Red, Green and Black. Check the selected circle and the wave when Pen is unselected.
- [ ] Write with every pen colour at Fine, Medium and Bold. Use light, normal and firm pressure. Photograph the live strokes, tap Lasso to redraw, then photograph the same strokes again. Compare widths, especially Fine at light pressure. Repeat on a slide fitted at a small scale.
- [ ] Highlight black text with Yellow, Green, Blue and Pink at all three sizes. Compare the live marker colour and width with the redrawn band. Try all four pen colours and highlights at Normal, Stronger and Strongest contrast with Dark text as black both on and off. Check whether Blue and Green remain distinct from Black and whether highlighted letters stay readable.
- [ ] Lasso a coloured pen stroke and a highlight. Move and resize them. Watch the preview while dragging and compare the scaled bands and pen lines after lifting and redrawing. Copy, paste and duplicate them. Undo and redo those edits and check each copy’s colour and width.
- [ ] Leave the pen and highlighter at different sizes and colours. Close and reopen Jot. Check each tool’s popup and write a fresh stroke. Open the saved PDF in a laptop viewer and compare the original strokes and resized copies.
- [ ] In the scratch PDF, write a coloured stroke and force-stop Jot before autosave. Reopen and check the recovered stroke’s size and colour.
- [ ] Record the live and saved width measurements, live marker colours and Kaleido legibility in [the findings log](../docs/superpowers/findings-log.md). Restore the release app with `./gradlew :app:installRelease` from `notes`.
