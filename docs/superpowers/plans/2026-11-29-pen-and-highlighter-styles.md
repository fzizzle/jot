# Pen and Highlighter Size and Colour Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

> **Prerequisite — do not start before merging `fix/ink-width-small-pages`:** This plan must start **after** branch `fix/ink-width-small-pages` (which adds `pn3`, `Stroke.minWidth`, and `Stroke.widthAt(pressure)`) is merged into `main`, because it touches the same files (`ink/Stroke.kt`, `ink/StrokeStyle.kt`, `ink/StrokeCodec.kt`, `ink/StrokeOutline.kt`, `ui/PageView.kt`, `ui/PenPoints.kt`, `ui/PenInput.kt`, `pdf/ItemAnnotations.kt`).

**Goal:** Let the owner pick from three sizes and four Kaleido-distinct colours for both the pen and the highlighter, from a small popup on a second tap of the already-selected tool button, with every choice saved cleanly in the PDF and persisted across sessions.

**Architecture:** `Stroke` gains an optional 24-bit RGB colour (`colour: Int? = null`, where `null` means the kind's default: black for pen, yellow for highlighter) and reuses `widthScale` for three size presets (`Fine`, `Medium`, `Bold`). `StrokeCodec` adds a `pn4` line format emitted only when `colour != null`; older `pn1`/`pn2`/`pn3` strokes still decode unchanged. Colour and size flow from `ToolState` (persisted in `ReadingPrefs`) through `PenPoints`, `PenInput` (Onyx live ink), `PageView.drawStroke`, `StrokeOutline`, and `ItemAnnotations`, and survive journal recovery, copy/paste, duplicate, and lasso resize. The strip button shows the active colour, and tapping an already-selected Pen or Highlighter button opens a compact `StylePopup` like `offerPaste`.

**Tech Stack:** As now: Kotlin, MuPDF `com.artifex.mupdf:fitz:1.28.5`, Onyx SDK `onyxsdk-pen:1.5.9` (`TouchHelper`), JUnit 4. No new libraries.

**Background & where this was deferred:**
- `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md`: §3 Non-goals ("More than one pen colour or style, and more than one highlighter colour"), §6.3 Tools ("Pen. Black, pressure-sensitive line weight, a single style." / "Highlighter… One colour only."), §8 Room for later ("Partial eraser, more colours, cross-document paste: don't paint the code into a corner"), and §11 ("Highlighter colour is yellow").
- `TODO.md` (under "Later (not in the first version)"): "More pen colours".

Paths below are under `notes/app/src/`. `main/…` means `main/java/com/fzizzle/epapernotes/…`, `test/…` and `androidTest/…` likewise.

## Verified API facts

Checked directly against the cached jars and codebase before planning:

- **Onyx SDK `onyxsdk-pen-1.5.9-runtime.jar` (`TouchHelper`):**
  - `setStrokeColor(int)` accepts an Android ARGB `Color` int (already used with `Color.BLACK`, `Color.GRAY`, and `StripButton.HIGHLIGHTER_YELLOW` in `ui/PenInput.kt:164-177`).
  - `setStrokeWidth(float)` and `setStrokeStyle(int)` (`STROKE_STYLE_FOUNTAIN = 1`, `STROKE_STYLE_MARKER = 2`).
  - **To verify on the tablet in Task 5:** whether `STROKE_STYLE_MARKER` draws coloured live strokes cleanly for green, blue and pink as it does for yellow, and how closely Fine and Bold live fountain lines match saved ink given Onyx's 2 px floor (see Risks below).
- **MuPDF `fitz-1.28.5-api.jar` (`PDFAnnotation`) & `PdfFile.drawSolid`:**
  - `PDFAnnotation.setColor(float[])` sets `/C` (already called in `ItemAnnotations.kt:127`).
  - `PdfFile.drawSolid` (`pdf/PdfFile.kt:230-236`) already un-premultiplies and keeps each stroke's own RGB colour from MuPDF's `Pixmap`, so coloured solid pen ink needs no change to `drawSolid`.
- **Palette & `PageLook` math (`ui/PageLook.kt:66-85`, `library/CourseColours.kt:16-19`):**
  - `PageLook` treats a pixel as grey when `max(r, g, b) - min(r, g, b) <= 40` (`NEARLY_GREY`).
  - Proposed pen colours from `CourseColours.PALETTE`: Black `#000000` (default, stored as `null`), Blue `#1F618D` (spread 110), Red `#C0392B` (spread 149), Green `#1E8449` (spread 102). All three non-black swatches clear `NEARLY_GREY = 40` by a wide margin.
  - Proposed highlighter colours (at 40% opacity over white): Yellow `#FFEB3B` (existing default, stored as `null`; over white RGB `255, 247, 177`, spread 78, darkest channel at `Contrast.STRONGEST` = 114), Green `#4CE062` (over white `183, 243, 192`, spread 60, darkest at `STRONGEST` = 123), Blue `#4DB8FF` (over white `184, 227, 255`, spread 71, darkest at `STRONGEST` = 124), Pink `#FF6B9D` (over white `255, 196, 216`, spread 59, darkest at `STRONGEST` = 143). Every swatch clears `NEARLY_GREY = 40` and stays lighter than text (`>= 100`) even at `Contrast.STRONGEST`.

## Risks to test and watch for

1. **`PageLook.darkTextAsBlack` and `Contrast.STRONGEST` can darken pen colours toward black.** Although `#1F618D`, `#C0392B` and `#1E8449` all have channel spread well above `NEARLY_GREY = 40` (so `darkTextAsBlack` does not desaturate them), `Contrast.STRONGEST` (gamma 2.2) drops `#1F618D` to `(2, 30, 69)` and `#1E8449` to `(2, 59, 16)`. Test all four pen colours on the Kaleido tablet with `Dark text as black` on and off, and at Normal, Stronger and Strongest contrast (Task 3 laptop tests + Task 5 tablet check). If blue or green looks indistinguishable from black under `Strongest`, report to the owner before shipping (either lighten the swatch slightly or note the trade-off).
2. **Onyx's live-ink 2 px pixel floor does not scale with size.** Onyx's fountain pen draws a point `2 + (W + 1) × pressure²` px wide (`TODO.md` 2026-11-10; `StrokeStyle.kt:34-38`). The constant `2` px floor does not shrink when `widthScale < 1f`, and `W = (liveSpan * widthScale * pxPerPt - 1f).coerceAtLeast(1f)` clamps at `1f`. For `Fine` (`widthScale = 0.65f`), very light strokes may thin slightly when saved ink replaces live ink, while normal and firm strokes match. Measure live vs saved width for all three sizes on the tablet in Task 5 and record in `findings-log.md`.
3. **Highlighter legibility on Kaleido.** Kaleido 3 renders colour at 150 ppi over 300 ppi monochrome text. Over-dark highlighters muddy printed text; over-pale ones vanish. Every highlighter swatch is checked in `PageLookTest` (darkest channel `>= 100` at `Contrast.STRONGEST`) and on the tablet over real black lecture slides (Task 5).

## Global Constraints

- **Backward compatible storage.** `pn1`, `pn2` and `pn3` strokes continue to decode with `colour = null`. Default-colour strokes (black pen, yellow highlighter) keep `colour = null` and emit `pn2`/`pn3` (never `pn4`), so existing workflows keep producing files readable by older builds.
- **No extra taps to switch tools.** Tapping Pen while Highlighter (or Eraser/Lasso/Snip) is selected just switches to Pen — no popup, no extra refresh. Only tapping the **already-selected** Pen or Highlighter button opens `StylePopup`.
- **Popup follows `offerPaste` and e-ink rules.** White background, 2 dp black border, rounded corners, no ripples or animations; `windowsOpen++` and `pausePenAndRedraw()` on open, decrement and `resumeFastInk` after `SHOW_PAUSE_MS` on dismiss. Picking a size or colour applies it and closes the popup at once, so switching colour is two taps and straight back to writing.
- **Eraser and Lasso are unaffected.** `LiveLine.THIN_GREY` stays 2 px grey regardless of pen or highlighter style.
- **`ink/` and `tools/` stay free of Android classes:** all preset, codec, outline, transform and tool-state rules run in laptop tests.
- **Toolchain:** `source ~/.local/opt/android-env.sh`; `cd notes && ./gradlew :app:testDebugUnitTest -q`. Tablet tests with `installDebug` + `installDebugAndroidTest` + `adb shell am instrument -w -e class <Class> com.fzizzle.epapernotes.test/androidx.test.runner.AndroidJUnitRunner`. Never `git add -A`; wait for a quiet tablet before installing. Scratch PDFs only — never the owner's `SD card/Workbooks`. Release build back on the tablet at the end.

## Review Focus

1. **Resized highlighter overlay width bug (Task 1).** Today `PageView.drawStroke` (`ui/PageView.kt:857`) sets `inkPaint.strokeWidth = style.maxWidth * pxPerPt`, ignoring `stroke.widthScale`, so a resized (or Fine/Bold) highlighter draws at 12 pt until the page re-renders. Fixed first with `stroke.widthAt(1f) * pxPerPt` and pinned by a test.
2. **All four codec versions (`pn1`–`pn4`) decode without allocations per point.** Default-colour strokes never emit `pn4`; invalid hex tokens return `null`; journal recovery (`ChangeJournal`) preserves `colour` and `widthScale` (Task 2).
3. **Colour and width survive every item operation.** Lasso move, lasso resize (`Item.transformed`), copy/paste (`Clipboard.placedOn`), duplicate (`duplicateOf`), undo/redo, and save/reopen (`PdfFile`) all preserve `colour` (Task 2 + Task 3).
4. **Every swatch survives `PageLook` (`darkTextAsBlack` + `Contrast.STRONGEST`).** No pen swatch turns grey/black from `darkTextAsBlack`, and no highlighter swatch obscures black text under `Contrast.STRONGEST` (Task 3: `PageLookTest`; Task 5 tablet check).
5. **Live ink matches saved ink across sizes and colours.** Checking Fine, Medium, Bold and all colours before and after a tool tap on the tablet, watching for Onyx's 2 px floor on Fine (Task 5).

---

### Task 1: Fix the highlighter overlay width bug (`PageView.drawStroke`)

**Files:**
- Modify: `main/ui/PageView.kt` (`drawStroke`, around line 857)
- Create: `test/ui/OverlayStrokeWidthTest.kt`, `androidTest/ui/PageViewDrawStrokeTest.kt`

**Interfaces:**
- Produces, internal in `PageView.kt` (plain arithmetic, testable on the laptop):
  - `internal fun overlayStrokeWidthPx(stroke: Stroke, pressure: Float, pxPerPt: Float): Float = stroke.widthAt(pressure) * pxPerPt`
- Changes `PageView.drawStroke`:
  - In the see-through (highlighter) branch: replaces `inkPaint.strokeWidth = style.maxWidth * pxPerPt` with `inkPaint.strokeWidth = overlayStrokeWidthPx(stroke, 1f, pxPerPt)` (which equals `stroke.widthAt(1f) * pxPerPt`).
  - In the opaque (pen) branch: uses `overlayStrokeWidthPx(stroke, p.pressure, pxPerPt)` so both branches go through the same rule.

- [x] **Step 1: Failing tests.**
  - Laptop test `OverlayStrokeWidthTest`: `aResizedHighlighterScalesItsOverlayWidth` (`Stroke(HIGHLIGHTER, ..., widthScale = 2f)` gives twice the width of `widthScale = 1f`, and `0.5f` gives half); `aPenStrokeUsesPressureAndWidthScale`.
  - Tablet test `PageViewDrawStrokeTest`: renders two horizontal highlighter strokes (`widthScale = 1f` and `widthScale = 2f`) through `PageView` onto a `Bitmap`/`Canvas` (without a PDF bitmap underneath, so only the overlay draws) and asserts the `widthScale = 2f` band's coloured pixel height is ~2× the `widthScale = 1f` band's height (today it is 1×, so this test fails before the fix).
- [ ] **Step 2: Run** laptop test and `PageViewDrawStrokeTest` on the tablet. Expected: fails (`overlayStrokeWidthPx` missing, and `PageViewDrawStrokeTest` sees equal heights). Laptop portion complete. Tablet run pending.
- [x] **Step 3: Fix** `PageView.drawStroke` to use `overlayStrokeWidthPx(stroke, 1f, pxPerPt)` (i.e. `stroke.widthAt(1f) * pxPerPt`).
- [ ] **Step 4: Run** both tests. Expected: both pass. Laptop portion complete. Tablet run pending.
- [x] **Step 5: Commit.** `git commit -m "writing: highlighter overlay respects widthScale instead of drawing at default width"`

### Task 2: Per-stroke colour, size presets, `pn4` codec, and outline colour

**Files:**
- Create: `main/ink/StrokePresets.kt`
- Modify: `main/ink/Stroke.kt`, `main/ink/StrokeStyle.kt`, `main/ink/StrokeCodec.kt`, `main/ink/StrokeOutline.kt`
- Test: `test/ink/StrokeCodecTest.kt`, `test/ink/StrokeOutlineTest.kt`, `test/ink/ItemCodecTest.kt`, `test/doc/ChangeJournalTest.kt`, `test/tools/ClipboardTest.kt`

**Interfaces:**
- Produces, on `Stroke` (`main/ink/Stroke.kt`, building on `fix/ink-width-small-pages`'s `minWidth` and `widthAt`):
  - `val colour: Int? = null` — 24-bit `0xRRGGBB` (`0..0xFFFFFF`), `null` for the kind's default. Validated in `init`: `require(colour == null || colour in 0..0xFFFFFF)`.
  - `fun rgb(): FloatArray`: returns `StrokeStyle.of(kind).rgb` when `colour == null`, else `floatArrayOf(((colour shr 16) and 0xFF) / 255f, ((colour shr 8) and 0xFF) / 255f, (colour and 0xFF) / 255f)`.
  - `fun argb(): Int`: opaque ARGB (`0xFF000000.toInt() or (colour ?: StrokePresets.defaultColour(kind))`).
- Produces, in `main/ink/StrokePresets.kt`:
  - `enum class StrokeSize(val label: String, val penScale: Float, val highlighterScale: Float)`:
    - `FINE("Fine", penScale = 0.65f, highlighterScale = 0.65f)`
    - `MEDIUM("Medium", penScale = 1.0f, highlighterScale = 1.0f)`
    - `BOLD("Bold", penScale = 1.5f, highlighterScale = 1.5f)`
    - `fun scaleFor(kind: StrokeKind): Float`
  - `data class ColourSwatch(val name: String, val rgb: Int, val stored: Int?)` (`stored = null` for the kind's default, so default strokes never emit `pn4`).
  - `object StrokePresets`:
    - `val PEN_COLOURS: List<ColourSwatch>` — Black (`0x000000`, `null`), Blue (`0x1F618D`, `0x1F618D`), Red (`0xC0392B`, `0xC0392B`), Green (`0x1E8449`, `0x1E8449`).
    - `val HIGHLIGHTER_COLOURS: List<ColourSwatch>` — Yellow (`0xFFEB3B`, `null`), Green (`0x4CE062`, `0x4CE062`), Blue (`0x4DB8FF`, `0x4DB8FF`), Pink (`0xFF6B9D`, `0xFF6B9D`).
    - `fun coloursFor(kind: StrokeKind): List<ColourSwatch>`
    - `fun defaultColour(kind: StrokeKind): Int`
    - `fun swatchName(kind: StrokeKind, stored: Int?): String`
- Produces, in `StrokeCodec` (`main/ink/StrokeCodec.kt`):
  - Emits `pn4 <kind> <widthScale> <minWidth> <rrggbb> <x>,<y>,<p> …` **only when `stroke.colour != null`** (`<rrggbb>` is 6 lowercase hex digits, `Locale.ROOT`; `<minWidth>` uses the same format `pn3` uses on `fix/ink-width-small-pages`).
  - When `stroke.colour == null`, emits `pn2` or `pn3` exactly as before `pn4` existed.
  - `decode` reads `pn1`, `pn2`, `pn3` (all with `colour = null`) and `pn4` in a single pass with no per-point `split`; rejects any `<rrggbb>` token that is not exactly 6 hex digits (`0-9`, `a-f`, `A-F`) by returning `null`.
- Updates `StrokeOutline.contentStream(stroke)`:
  - Emits `stroke.rgb()` in `"r g b rg\n"` instead of `StrokeStyle.of(stroke.kind).rgb`.

- [x] **Step 1: Failing laptop tests:**
  - `StrokeCodecTest`:
    - `defaultColourStillEmitsPn2OrPn3` (never `pn4` when `colour == null`).
    - `colouredStrokeEmitsPn4AndRoundTrips` (pen `#1F618D` with `widthScale = 1.5f`, highlighter `#4CE062` with `widthScale = 0.65f`).
    - `pn1Pn2AndPn3StillDecodeWithNullColour`.
    - `badHexColourInPn4IsNull` (`"12345"`, `"1234567"`, `"12345g"`, `"-12345"`, `"#1f618d"`).
    - `decodesRandomPn4StrokesExactlyAsReference` (extends the existing reference-decoder check).
  - `StrokeOutlineTest`:
    - `colouredStrokeWritesItsRgbIntoTheContentStream` (red pen `#C0392B` starts with `"0.75 0.22 0.17 rg"`; default pen still starts with `"0.00 0.00 0.00 rg"`).
  - `ItemCodecTest` & `ChangeJournalTest`:
    - `colouredStrokeSurvivesJournalRecovery` (write an `AddItems` with a `pn4` stroke to `ChangeJournal`, read back, assert `colour` and `widthScale` match).
  - `ClipboardTest`:
    - `moveResizeCopyPasteAndDuplicateKeepStrokeColour` (`Item.transformed` with `uniformScale = 1.8f`, `Clipboard.placedOn`, and `duplicateOf` all preserve `stroke.colour`).
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*StrokeCodecTest' --tests '*StrokeOutlineTest' --tests '*ItemCodecTest' --tests '*ChangeJournalTest' --tests '*ClipboardTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `StrokePresets.kt`, `Stroke.colour` / `rgb()` / `argb()`, `StrokeCodec` `pn4`, and `StrokeOutline.contentStream`.
- [x] **Step 4: Run** the full laptop test suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "ink: per-stroke colour, size presets, pn4 codec, and coloured stroke outlines"`

### Task 3: PDF annotations and `PageLook` verification

**Files:**
- Modify: `main/pdf/ItemAnnotations.kt`
- Test: `test/ui/PageLookTest.kt`, `androidTest/pdf/PdfFileStrokesTest.kt`

**Interfaces:**
- Consumes: `Stroke.rgb()`, `StrokePresets.PEN_COLOURS`, `StrokePresets.HIGHLIGHTER_COLOURS` (Task 2).
- Changes `ItemAnnotations.addInk`:
  - `annot.setColor(stroke.rgb())` (was `style.rgb`) so external PDF viewers that ignore `/AP` still show the stroke's own colour.
  - `drawInk` already delegates to `StrokeOutline.contentStream(stroke)`, which now writes `stroke.rgb()`.
  - `DRAWING_VERSION` stays unchanged (old strokes keep their own default colour and do not need redrawing).

- [x] **Step 1: Failing tests.**
  - Laptop tests in `PageLookTest`:
    - `allColouredPenSwatchesKeepTheirColourUnderDarkTextAsBlack`: for Blue `#1F618D`, Red `#C0392B`, Green `#1E8449`, `darkText(argb)` is unchanged (channel spread stays above `NEARLY_GREY = 40`).
    - `allHighlighterSwatchesKeepColourAndStayLegibleAtStrongestContrast`: for every swatch in `StrokePresets.HIGHLIGHTER_COLOURS`, blend 40% over white (`0.4 * c + 0.6 * 255`); assert `darkText` at `Contrast.NORMAL` keeps the colour unchanged (not turned grey) and at `Contrast.STRONGEST` the darkest channel stays `>= 100`.
  - Tablet tests in `PdfFileStrokesTest`:
    - `colouredPenAndHighlighterRoundTripThroughSave`: saves a blue Fine pen stroke and a green Bold highlighter stroke, reopens, checks `colour` and `widthScale`, and inspects the raw PDF annotation's `/C` array matches `stroke.rgb()`.
    - `colouredPenRendersSolidInItsOwnColour`: adds a red (`#C0392B`) pen stroke, renders with `pdf.render(0, 1000)` (`drawSolid`), asserts stroke pixels are strongly red (`R > 160`, `G < 80`, `B < 70`) with no grey anti-aliased rim.
    - `colouredHighlighterRendersTranslucentInItsOwnColour`: adds a blue (`#4DB8FF`) and a pink (`#FF6B9D`) highlighter stroke over a white page with a black bar, renders, asserts pixels over white carry the expected tint and the black bar underneath stays dark.
- [ ] **Step 2: Run** `PageLookTest` on the laptop and `PdfFileStrokesTest` on the tablet. Expected: `PdfFileStrokesTest` fails because `ItemAnnotations.addInk` still writes `style.rgb` into the annotation's `/C` colour array instead of `stroke.rgb()`. Laptop portion complete. Tablet run pending.
- [x] **Step 3: Update** `ItemAnnotations.addInk` to use `stroke.rgb()`.
- [ ] **Step 4: Run** `PageLookTest` on the laptop and `PdfFileStrokesTest` on the tablet. Expected: all pass. Laptop portion complete. Tablet run pending.
- [x] **Step 5: Commit.** `git commit -m "pdf: write per-stroke colour to ink annotations and verify swatches against PageLook"`

### Task 4: Tool state, `PenPoints`, `PenInput` live ink, and `PageView` overlay colour

**Files:**
- Modify: `main/tools/ToolState.kt`, `main/ink/StrokeStyle.kt`, `main/ui/PenPoints.kt`, `main/ui/PenInput.kt`, `main/ui/PageView.kt`
- Test: `test/tools/ToolStateTest.kt`, `test/ui/PenPointsTest.kt`

**Interfaces:**
- Produces, on `StrokeStyle` (`main/ink/StrokeStyle.kt`):
  - `fun liveFountainWidth(pxPerPt: Float, widthScale: Float = 1f): Float = (liveSpan * widthScale * pxPerPt - 1f).coerceAtLeast(1f)` (note in a comment: Onyx's 2 px floor does not scale with `widthScale`).
- Produces, in `main/tools/ToolState.kt`:
  - `data class LiveStroke(val line: LiveLine, val argb: Int, val widthScale: Float)`
  - Properties on `ToolState`:
    - `var penSize: StrokeSize = StrokeSize.MEDIUM`
    - `var penColour: Int? = null`
    - `var highlighterSize: StrokeSize = StrokeSize.MEDIUM`
    - `var highlighterColour: Int? = null`
    - `fun widthScaleFor(kind: StrokeKind): Float`
    - `fun colourFor(kind: StrokeKind): Int?`
    - `fun liveStroke(tool: Tool): LiveStroke`: returns `LiveLine.PEN` with pen's ARGB (`0xFF000000 or (penColour ?: 0x000000)`) and `penSize.penScale`; `LiveLine.HIGHLIGHTER` with highlighter's ARGB (`0xFF000000 or (highlighterColour ?: 0xFFEB3B)`) and `highlighterSize.highlighterScale`; `LiveLine.THIN_GREY` with `0xFF888888` and `1f` for `ERASER`/`LASSO`.
- Updates `PenPoints.toStroke` (`main/ui/PenPoints.kt`):
  - Adds optional parameters `widthScale: Float = 1f, colour: Int? = null` (alongside `fix/ink-width-small-pages`'s `minWidth`) and constructs `Stroke(kind, points, widthScale = widthScale, ..., colour = colour)`.
- Updates `PenInput` (`main/ui/PenInput.kt`):
  - `fun setLiveLine(live: LiveStroke, pxPerPt: Float)`: caches `live` and `pxPerPt`; only calls `applyLine()` when either changed.
  - `applyLine()`:
    - `LiveLine.PEN`: `STROKE_STYLE_FOUNTAIN`, `h.setStrokeColor(live.argb)`, `h.setStrokeWidth(StrokeStyle.of(StrokeKind.PEN).liveFountainWidth(pxPerPt, live.widthScale))`.
    - `LiveLine.HIGHLIGHTER`: `STROKE_STYLE_MARKER`, `h.setStrokeColor(live.argb)`, `h.setStrokeWidth(StrokeStyle.of(StrokeKind.HIGHLIGHTER).maxWidth * live.widthScale * pxPerPt)`.
    - `LiveLine.THIN_GREY`: unchanged (`STROKE_STYLE_FOUNTAIN`, `Color.GRAY`, `THIN_GREY_PX`).
- Updates `PageView.drawStroke` (`main/ui/PageView.kt`):
  - Computes `val rgb = stroke.rgb()` and sets `inkPaint.color = Color.rgb((rgb[0] * 255).toInt(), (rgb[1] * 255).toInt(), (rgb[2] * 255).toInt())` (instead of `style.rgb`).

- [x] **Step 1: Failing laptop tests:**
  - `ToolStateTest`:
    - `penAndHighlighterKeepSeparateSizeAndColour`: setting pen to Bold Red and highlighter to Fine Green keeps both independent.
    - `liveStrokeCarriesActiveColourAndScaleForPenAndHighlighter`.
    - `eraserAndLassoIgnorePenAndHighlighterStyle`: `liveStroke(ERASER)` and `liveStroke(LASSO)` always give `LiveLine.THIN_GREY` with `widthScale = 1f`.
  - `PenPointsTest`:
    - `sizeAndColourArePassedThroughToTheStroke`: `PenPoints.toStroke(PEN, pts, widthScale = 1.5f, colour = 0x1F618D, ...)` produces a `Stroke` with `widthScale == 1.5f` and `colour == 0x1F618D`.
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*ToolStateTest' --tests '*PenPointsTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** the changes in `StrokeStyle.kt`, `ToolState.kt`, `PenPoints.kt`, `PenInput.kt`, `PageView.kt` (and update `WritingActivity.updatePenWidth` so the project compiles cleanly).
- [x] **Step 4: Run** the full laptop test suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "tools: flow per-tool size and colour through ToolState, PenPoints, PenInput and PageView"`

### Task 5: Strip colour indicator, persistence (`ReadingPrefs`), and style popup (`StylePopup`)

**Files:**
- Modify: `main/ui/StripButton.kt`, `main/ui/ReadingPrefs.kt`, `main/ui/WritingActivity.kt`
- Create: `main/ui/StylePopup.kt`, `androidTest/ui/ReadingPrefsTest.kt`

**Interfaces:**
- Produces, on `StripButton`:
  - `var accentColour: Int? = null`: invalidates only when changed (no needless e-ink refresh).
    - For `Glyph.HIGHLIGHTER`: fills the chisel band with `accentColour ?: HIGHLIGHTER_YELLOW`, keeping its black/white outline.
    - For `Glyph.PEN`: when selected on the island (`inverted && onIsland`), draws the selection circle in `accentColour ?: Color.BLACK` with a white `penMark`; when unselected (and enabled), draws `penMark` in `accentColour ?: Color.BLACK`.
- Produces, on `ReadingPrefs`:
  - `var penSize: StrokeSize` (default `MEDIUM`, stored by enum name)
  - `var penColour: Int?` (default `null`, stored as `Int` with `-1` meaning `null`; values outside `0..0xFFFFFF` read back as `null`)
  - `var highlighterSize: StrokeSize` (default `MEDIUM`)
  - `var highlighterColour: Int?` (default `null`)
- Produces, `class StylePopup`:
  - `fun showStylePopup(activity: Activity, anchor: View, kind: StrokeKind, currentSize: StrokeSize, currentColour: Int?, onDismiss: () -> Unit, onPicked: (size: StrokeSize, colour: Int?) -> Unit)`
  - Built with `PopupWindow` styled like `offerPaste` (`WritingActivity.kt:1131-1161`): white background, 2 dp black border, rounded corners (`LibraryLook.dp(activity, 12)`), no ripples/animations, anchored directly below `anchor` (centred horizontally on the button, clamped to the screen edges).
  - Two rows:
    1. **Sizes (`Fine`, `Medium`, `Bold`):** three 48 dp square buttons, each drawing a horizontal sample line (thin / medium / thick) in the active colour, framed with a black ring when chosen, with clear `contentDescription` (`"Fine"`, `"Medium"`, `"Bold"`).
    2. **Colours (4 swatches):** four 48 dp buttons from `StrokePresets.coloursFor(kind)`, each drawing a filled circle in the swatch colour, with a crisp white gap + black outer ring around the chosen one, with `contentDescription` set to the swatch's name (`"Black"`, `"Blue"`, `"Red"`, `"Green"`, etc.).
  - Tapping any size or swatch calls `onPicked(...)` and dismisses the popup at once (two taps to switch colour and straight back to writing).
- Changes in `WritingActivity.kt`:
  - On `onCreate`: loads `penSize`, `penColour`, `highlighterSize`, `highlighterColour` from `readingPrefs` into `toolState` before `choose(Tool.PEN)`.
  - Tool button click for `Tool.PEN` and `Tool.HIGHLIGHTER`: if `toolState.chosen == tool && !toolState.hasSelection && !toolState.pasteArmed`, calls `openStylePopup(tool, toolButtons[tool]!!)` instead of `choose(tool)`. Otherwise calls `choose(tool)` as today.
  - `openStylePopup`: refuses if `pen.isWriting || dialogOpen || pageChangeUnderWay`; increments `windowsOpen++` and calls `pausePenAndRedraw()`; on dismiss decrements `windowsOpen` and posts `resumeFastInk` after `SHOW_PAUSE_MS`; on pick updates `toolState`, writes to `readingPrefs`, calls `toolChosen()` (updating live ink and the strip button colour).
  - `updateStrip()`: also updates `accentColour` on the Pen and Highlighter buttons (comparing before setting so `changed` stays accurate) and sets `contentDescription` to include the active style (e.g. `"Pen, blue, medium"`).
  - `write(...)`: reads `widthScale` and `colour` from a snapshot captured at pen-down (`strokeStyle` latched beside `strokeChoice`, so changing style mid-stroke never mixes styles) and passes them to `PenPoints.toStroke(...)`.

- [x] **Step 1: Failing tablet test** in `ReadingPrefsTest`:
  - `penAndHighlighterStylesPersistAndDefaultCleanly`: fresh prefs read `MEDIUM` and `null` for both; setting Bold Blue pen and Fine Pink highlighter persists across a new `ReadingPrefs` instance; resetting colour to `null` clears it back to default; garbage values in prefs fall back to `MEDIUM` and `null`.
- [ ] **Step 2: Run** `ReadingPrefsTest` on the tablet. Expected: fails to compile.
- [x] **Step 3: Implement** `ReadingPrefs` properties, `StripButton.accentColour`, `StylePopup.kt`, and the `WritingActivity.kt` wiring.
- [ ] **Step 4: Run** `ReadingPrefsTest`, the whole laptop suite, and the whole tablet suite (`-e notPackage com.fzizzle.epapernotes.check`). Expected: all pass. Laptop portion complete. Tablet run pending.
- [ ] **Step 5: Check by hand on the tablet** (debug build, scratch PDF):
  - **Popup & strip:** tap Highlighter from Pen -> switches with no popup; tap Highlighter again -> popup opens below it; pick Green -> popup closes, Highlighter band turns green. Tap Pen -> switches to Pen; tap Pen again -> pick Blue, then Red, then Green, then Black -> selected circle takes the active colour (and wave shows it when Highlighter is selected).
  - **Live ink & Onyx 2 px floor:** write Fine, Medium and Bold pen strokes in Black, Blue, Red and Green at light, normal and firm pressure; tap another tool so saved ink replaces live ink; check whether Fine light strokes thin noticeably and confirm Medium and Bold match. Check `STROKE_STYLE_MARKER` live colour for Yellow, Green, Blue and Pink highlighters.
  - **`PageLook` & Kaleido legibility:** view all four pen colours and all four highlighters over real black slide text with `Dark text as black` ON and OFF, and at `Contrast: Normal`, `Stronger`, and `Strongest`. Confirm blue and green pen strokes remain clearly distinct from black and all four highlighters leave text legible.
  - **End-to-end survival:** lasso-move, lasso-resize, copy/paste, duplicate, undo/redo, close and reopen the PDF (and open it on a laptop PDF viewer to verify `/AP` and `/C`), and force-stop mid-session before autosave to verify journal recovery keeps colour and size.
  - Record all Kaleido swatch findings, Onyx 2 px floor observations, and `STROKE_STYLE_MARKER` live-colour behaviour in `docs/superpowers/findings-log.md`.
- [x] **Step 6: Commit.** `git commit -m "writing: pen and highlighter size and colour popup, strip indicator, and saved prefs"`

### Task 6: Owner checklist and records

**Files:**
- Create: `notes/TESTING-pen-styles.md`
- Modify: `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md` (§3, §6.3, §8, §11), `README.md`, `TODO.md`, `docs/superpowers/findings-log.md`

- [x] **Step 1:** Write `notes/TESTING-pen-styles.md` in the style of the other checklists: second tap on Pen opens the popup, single tap from another tool does not; try Fine, Medium, Bold and Black, Blue, Red, Green; check live vs saved width on Fine and Bold; try all four highlighters (Yellow, Green, Blue, Pink) over black text at Normal and Strongest contrast with Dark text as black on; check the strip shows the active colour; resize a highlighter and a coloured pen stroke with the lasso (stays right while dragging and after redraw); copy/paste and duplicate keep colour; close and reopen Jot (last size and colour remembered, strokes kept in the PDF); open the saved PDF on a laptop viewer (colours and thicknesses match).
- [x] **Step 2:** Update spec §3, §6.3, §8, §11 (replacing the single-colour notes with the 3 sizes and 4 colours per tool), `README.md` ("What it does"), and `TODO.md` (tick "More pen colours" with a link to this plan).
- [ ] **Step 3:** Install the release build back on the tablet (`./gradlew :app:installRelease`).
- [x] **Step 4: Commit.** `git commit -m "writing: pen and highlighter styles owner checklist and records"`
