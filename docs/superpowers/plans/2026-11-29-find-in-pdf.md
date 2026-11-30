# Find in PDF Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Find text inside the open PDF from the writing screen, jump through occurrences with a slim results bar, and highlight every hit on screen without modifying the PDF or starving renders and saves.

**Architecture:** MuPDF (`com.artifex.mupdf:fitz:1.28.5`) reads text hits page by page inside `PdfFile.searchPage`, returning each occurrence's bounding boxes in display-point space. Search state, scan order (starting from the current page) and prev/next stepping live in plain Kotlin in `doc/DocumentFind.kt` with laptop tests. `DocumentSession` runs the scan on its single worker thread in small page chunks with cancellation on query change, close, page edits/renumbering, reload or rotation. The writing screen adds "Find in document" to the `⋯` page menu, opens a plain query dialog, shows a slim `FindBar` while results are up, and draws hit highlights as overlays in `PageView.onDraw`.

**Tech Stack:** As now: Kotlin, MuPDF `com.artifex.mupdf:fitz:1.28.5` (`notes/app/build.gradle.kts:50`), Onyx SDK `EpdController` (`PanelRefresh`), JUnit 4. No new libraries.

**Background & where this was deferred:**
- `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md`: §3 ("Text recognition, search inside handwriting, shapes, templates, layers UI, or any other feature not listed here") and §6.2 (the writing screen and its `⋯` page menu).
- `TODO.md` (under Review 2026-11-16, Task 8): "Later: search the text inside PDFs, built on the same index (design §9)." That entry is for cross-library full-text search across every PDF on the card (`docs/superpowers/specs/2026-11-17-library-search-design.md` §9). This plan is **Find in PDF** inside the open document only: it reads the open PDF directly through MuPDF, needs no index, and does no OCR on scanned pages.

Paths below are under `notes/app/src/`. `main/…` means `main/java/com/fzizzle/epapernotes/…`, `test/…` and `androidTest/…` likewise.

## Verified API facts

Checked directly against the cached jars before planning (`javap` on `~/.gradle/caches`):

- **MuPDF `fitz-1.28.5-api.jar`:**
  - `com.artifex.mupdf.fitz.Page` has `public native Quad[][] search(String, int)` and `public Quad[][] search(String)`.
  - Bytecode of `Page.search(String)` calls `search(needle, 1)` where `1` is `StructuredText.SEARCH_IGNORE_CASE`.
  - **Important:** the second `int` parameter on `Page.search(String, int)` is **search flags**, not a hit cap. `StructuredText` defines `SEARCH_EXACT = 0`, `SEARCH_IGNORE_CASE = 1`, `SEARCH_IGNORE_DIACRITICS = 2`, `SEARCH_REGEXP = 4`, `SEARCH_KEEP_LINES = 8`, `SEARCH_KEEP_PARAGRAPHS = 16`, `SEARCH_KEEP_HYPHENS = 32`. `PdfFile.searchPage` therefore passes `StructuredText.SEARCH_IGNORE_CASE or StructuredText.SEARCH_IGNORE_DIACRITICS` (matching Jot's library search, which ignores capitals and accents) and caps the returned occurrences itself with `.take(maxHits)`.
  - Each inner `Quad[]` is one occurrence (more than one `Quad` when a match wraps across lines). `Quad` exposes `ul_x, ul_y, ur_x, ur_y, ll_x, ll_y, lr_x, lr_y` and `Quad.toRect(): Rect`, which computes the min/max bounding box `(x0, y0, x1, y1)`.
  - **To verify on the tablet in Task 1:** whether `Page.search` returns `null` or an empty array when a page has no hits, and that `Quad` coordinates match `Page.getBounds()` display-point space on both rotated pages and cropped pages (`CropBox` inset from `MediaBox`).
- **Onyx SDK `onyxsdk-device-1.3.7-runtime.jar`:**
  - `EpdController.invalidate(View, int, int, int, int, UpdateMode)` exists and delegates through `SDMDevice` to Boox's rect-based `View.invalidate(left, top, right, bottom, mode)` in view-local pixels.
  - **To verify on the tablet in Task 5:** whether `PanelRefresh.area(pages, dirtyRect)` with `UpdateMode.GU` updates only the hit area cleanly without flashing the whole page when fast-ink is briefly paused on a same-page step.

## Global Constraints

- **Never modify the PDF or bake highlights into bitmaps.** Hits are drawn as overlays in `PageView.onDraw` via `Viewport.pageToScreen()`, never baked into page bitmaps or sharp patches, and never saved as annotations.
- **Never starve renders, strokes or saves.** Searching runs on `DocumentSession`'s single worker thread in small chunks (`FIND_CHUNK_PAGES = 5`), posting the next chunk after each so page pictures, strokes, erases and autosaves interleave.
- **No search as you type.** Typing in the dialog runs nothing; searching starts only when the owner taps **Find** (or keyboard Search).
- **Calm e-ink refreshes.** A jump to another page uses one REGAL refresh (`showWithoutFastInk`). Stepping between hits on the same page (when already in view) redraws only the changed area and the count line with `GU`, never a full-page flash. While results stream in from background chunks, do not refresh the screen on every chunk: update on the first hit and when the search finishes.
- **Plain about scanned pages.** Scanned and image-only PDFs have no text layer and produce no hits; the bar says so plainly.
- **Dialogs pause fast-ink cleanly.** The Find dialog follows `askForPage` (`WritingActivity.kt:1376-1396`): `windowsOpen++`, `pausePenAndRedraw()`, and decrement + `resumeFastInk` after `SHOW_PAUSE_MS` on dismiss.
- **`doc/`, `ink/`, `tools/` stay free of Android classes:** all search ordering, stepping and cancellation rules run in laptop tests.
- **Looks follow the app:** white bar, black outlines, `LibraryLook.RULE` hairlines, `StripButton` glyphs drawn in code, `fontFeatureSettings = "tnum"` on counts, no animations or ripples.
- **Toolchain:** `source ~/.local/opt/android-env.sh`; `cd notes && ./gradlew :app:testDebugUnitTest -q`. Tablet tests with `installDebug` + `installDebugAndroidTest` + `adb shell am instrument -w -e class <Class> com.fzizzle.epapernotes.test/androidx.test.runner.AndroidJUnitRunner`. Never `git add -A`; wait for a quiet tablet before installing. Scratch PDFs only — never the owner's `SD card/Workbooks`. Release build back on the tablet at the end.

## Review Focus

1. **Rotated, cropped and zoomed pages.** A hit's boxes must land directly over the matched words on a 90°/270° rotated page, on a page with an inset `/CropBox`, with Trim margins on or off, and at 3× zoom (Task 1: `rotatedPageBoxesLandOnTheText`, `croppedPageBoxesLandOnTheText`; Task 4: `panToShowCentresAnOffScreenHitWhenZoomed`).
2. **A match that wraps across two lines.** `Page.search` returns two quads for that single occurrence. It must count as **one** hit in `"3 / 14"`, both rectangles must highlight together as the active hit, and stepping Next moves to the next occurrence, not the second half of the same word (Task 1: `wrappedMatchStaysOneHitWithTwoBoxes`).
3. **Background search never starves the page or jumps under the owner.** Searching starts from the current page. When earlier-page hits arrive later, they insert before the current hit in document order without changing which occurrence is active (Task 2: `earlierPageHitsInsertBeforeActiveWithoutJumping`; Task 3: `otherWorkerTasksRunBetweenFindChunks`).
4. **Cancellation on query change, close, rotation, reload, or page add/remove.** No stale hit from an old query or old page numbering can ever appear after a page is added, removed, rotated or reloaded (Task 3: `aNewFindCancelsThePreviousOne`, `addingOrRemovingAPageCancelsFind`, `rotatingAPageCancelsFind`, `closingCancelsARunningFind`).
5. **Scanned and image-only PDFs.** No crash, no hang, and a plain message saying scanned pages have no searchable text (Task 1: `imageOnlyPageReturnsNoHits`; Task 5 tablet check).

---

### Task 1: Page text search in MuPDF (`PdfFile.searchPage`)

**Files:**
- Modify: `main/doc/PdfPages.kt`, `main/pdf/PdfFile.kt`, `test/doc/Fakes.kt`, `androidTest/pdf/TestPdfs.kt`
- Create: `androidTest/pdf/PdfFileSearchTest.kt`

**Interfaces:**
- Produces, on `PdfPages`:
  - `fun searchPage(page: Int, query: String, maxHits: Int = MAX_HITS_PER_PAGE): List<List<Box>>`
  - Companion constant on `PdfPages`: `const val MAX_HITS_PER_PAGE = 100`
- Produces, in `PdfFile`:
  - `override fun searchPage(page: Int, query: String, maxHits: Int): List<List<Box>>`: returns `emptyList()` if `query.isBlank()`, `maxHits <= 0`, or `page !in 0 until pageCount`. Otherwise loads `page`, reads `val b = p.bounds`, calls `p.search(query, StructuredText.SEARCH_IGNORE_CASE or StructuredText.SEARCH_IGNORE_DIACRITICS)`, converts each inner `Quad[]` (filtering out empty or invalid quads) into a `List<Box>` where each `Quad` becomes `r = q.toRect()` shifted by `(-b.x0, -b.y0)` so coordinates match `displaySize(page)` and `Viewport`'s `0..w, 0..h` display-point space (origin top-left, y down), drops any empty occurrence, and caps with `.take(maxHits)`. Always destroys `p` in `finally`.
- Updates `FakePdfPages` (`test/doc/Fakes.kt`):
  - Adds `val searchHits = mutableMapOf<Int, MutableMap<String, List<List<Box>>>>()`, `var duringSearch: ((page: Int) -> Unit)? = null`, `var failSearchOnPages = mutableSetOf<Int>()`, and implements `searchPage` (also renumbering `searchHits` in `renumber(...)` and `removeAddedPage(...)`).
- Updates `TestPdfs` (`androidTest/pdf/TestPdfs.kt`):
  - Adds `fun withText(dir: File, pageLines: List<List<String>>, cropBox: Box? = null, rotate: Int = 0): File`: builds a valid PDF with Helvetica (`/F1` Type1 standard font) writing each line of text onto its page at known positions, with optional `/CropBox` and `/Rotate`.
  - Adds `fun imageOnly(dir: File): File`: a one-page PDF containing only a drawn PNG image and no text operators, standing in for a scanned page.

- [x] **Step 1: Failing tablet tests** in `PdfFileSearchTest`:
  - `findsTextAndBoxesLandOnRenderedPixels`: builds a PDF with `"Thermodynamics"` at a known spot; `searchPage(0, "thermo")` returns 1 hit with 1 box; renders the page at 1 px/pt and checks that dark pixels lie inside that box's pixel coordinates.
  - `ignoresCaseAndDiacritics`: page with `"Résumé"` matches `"resume"` and `"RÉSUMÉ"`.
  - `wrappedMatchStaysOneHitWithTwoBoxes`: two lines `"electro"` and `"magnetism"` (or a two-word phrase `"heat\ntransfer"` across two lines); `searchPage(0, "heat transfer")` returns 1 occurrence whose `List<Box>` has 2 boxes on distinct y bands.
  - `rotatedPageBoxesLandOnTheText`: page rotated 90° and 270°; rendered at 1 px/pt, dark pixels of the matched word lie inside the returned display-point `Box`.
  - `croppedPageBoxesLandOnTheText`: page with `MediaBox(0, 0, 612, 792)` and `CropBox(60, 80, 552, 712)` containing `"Entropy"`; rendered at 1 px/pt, dark pixels lie inside the returned `Box`, and the `Box` lies within `displaySize(0)`.
  - `maxHitsCapsOccurrences`: page with 10 copies of `"ion"`; `searchPage(0, "ion", maxHits = 3)` returns 3 hits.
  - `blankQueryAndImageOnlyPageReturnEmpty`: `searchPage(0, "   ")` and `searchPage(0, "hello")` on `TestPdfs.imageOnly(dir)` both return `emptyList()`.
- [ ] **Step 2: Run** on the tablet (`-e class com.fzizzle.epapernotes.pdf.PdfFileSearchTest`). Expected: fails to compile (`searchPage` missing).
- [x] **Step 3: Implement** `PdfPages.searchPage`, `PdfFile.searchPage`, `FakePdfPages.searchPage` and the `TestPdfs` helpers.
- [x] Laptop portion of Step 4: full unit suite passed and Android tests compiled.
- [ ] **Step 4: Run** `PdfFileSearchTest` on the tablet, then the laptop suite (`./gradlew :app:testDebugUnitTest -q`). Expected: all pass. Record in `docs/superpowers/findings-log.md` whether `Page.search` returned `null` or empty on no hits and confirm `p.bounds` behaviour on cropped and rotated pages.
- [x] **Step 5: Commit.** `git commit -m "find: page text search through MuPDF in display-point space"`

### Task 2: Search state, scan order and stepping (`DocumentFind`)

**Files:**
- Create: `main/doc/DocumentFind.kt`
- Test: `test/doc/DocumentFindTest.kt`

**Interfaces:**
- Produces, in `main/doc/DocumentFind.kt`:
  - `data class FindHit(val page: Int, val boxes: List<Box>)`
  - `data class FindStep(val hit: FindHit, val pageChanged: Boolean, val previousOnSamePage: FindHit?)`
  - `data class FindSnapshot(val query: String, val hits: List<FindHit>, val currentIndex: Int, val searching: Boolean, val capped: Boolean)`:
    - `val active: FindHit? get() = hits.getOrNull(currentIndex)`
    - `fun hitsOn(page: Int): List<FindHit>`
    - `fun activeIndexOn(page: Int): Int` (index within `hitsOn(page)`, or `-1`)
    - `fun statusText(): String`:
      - While `searching` and `hits.isEmpty()`: `"Searching…"`
      - While `searching` and `hits.isNotEmpty()`: `"${currentIndex + 1} / ${hits.size}…"`
      - Done and `hits.isEmpty()`: `"Nothing found — scanned pages have no text"`
      - Done and `capped`: `"${currentIndex + 1} / ${hits.size}+"`
      - Done: `"${currentIndex + 1} / ${hits.size}"`
  - `class DocumentFind(val query: String, val startPage: Int, val pageCount: Int, val maxTotalHits: Int = MAX_HITS_TOTAL)`:
    - `fun pageOrder(): List<Int>`: `startPage until pageCount`, followed by `0 until startPage` (empty if `pageCount <= 0`).
    - `fun addPageHits(page: Int, occurrences: List<List<Box>>): FindHit?`: inserts `page`'s hits into document order (by `page`, keeping occurrence order on that page), truncating if `hits.size` reaches `maxTotalHits` (setting `capped = true`). If no hit was active yet and hits were added, selects the first newly added hit and returns it so the screen jumps/highlights right away; if a hit was already active, shifts `currentIndex` by the count inserted before it so the active hit never jumps under the owner, and returns `null`.
    - `fun finish()`: marks `searching = false`.
    - `fun step(delta: Int): FindStep?`: moves `currentIndex` by `delta` (`+1` next, `-1` previous) with wrap-around; returns `null` when there are no hits. Reports `pageChanged = next.page != prev.page` and `previousOnSamePage = prev.takeIf { !pageChanged }`.
    - `fun snapshot(): FindSnapshot`
    - `val isCapped: Boolean`
  - Constant: `const val MAX_HITS_TOTAL = 500`

- [x] **Step 1: Failing laptop tests** in `DocumentFindTest`:
  - `pageOrderStartsAtCurrentPageAndWrapsAround`: 5 pages starting at page 3 gives `[3, 4, 0, 1, 2]`; starting at 0 gives `[0, 1, 2, 3, 4]`.
  - `firstHitOnOrAfterStartPageBecomesActive`: starting at page 2, adding 2 hits on page 3 activates the first hit on page 3 (`currentIndex == 0`, returns that hit).
  - `earlierPageHitsInsertBeforeActiveWithoutJumping`: after page 3's hit is active (`1 / 2`), adding 3 hits on page 0 keeps page 3's hit active and shifts `currentIndex` to 3 (`4 / 5`), returning `null`.
  - `fallbackToEarlierPageWhenNoHitAtOrAfterStartPage`: pages 2..4 have no hits, then page 0 has 1 hit -> activates page 0's hit and returns it.
  - `stepNextAndPreviousWrapAround`: with 3 hits across pages 0 and 2, stepping forward wraps 2 -> 0 and stepping back wraps 0 -> 2.
  - `stepOnSamePageReportsOldAndNewHits`: stepping between two hits on page 1 gives `pageChanged = false` and `previousOnSamePage` equal to the first hit; stepping to page 2 gives `pageChanged = true` and `previousOnSamePage = null`.
  - `globalCapStopsFurtherHitsAndMarksCapped`: `maxTotalHits = 3`, adding 2 + 2 hits keeps 3, sets `isCapped = true`, and `statusText()` after `finish()` reads `"1 / 3+"`.
  - `emptySearchShowsScannedPagesNote`: `finish()` with 0 hits gives `"Nothing found — scanned pages have no text"`.
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*DocumentFindTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `main/doc/DocumentFind.kt`.
- [x] **Step 4: Run** `--tests '*DocumentFindTest'`. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "find: search order, document-order hits, and prev/next stepping"`

### Task 3: Chunked, cancellable search on `DocumentSession`

**Files:**
- Modify: `main/doc/DocumentSession.kt`
- Test: `test/doc/DocumentSessionTest.kt`

**Interfaces:**
- Consumes: `PdfPages.searchPage`, `PdfPages.MAX_HITS_PER_PAGE` (Task 1), `DocumentFind.pageOrder` (Task 2).
- Produces, on `DocumentSession`:
  - `fun find(query: String, startPage: Int, maxTotalHits: Int = DocumentFind.MAX_HITS_TOTAL, onPage: (page: Int, hits: List<List<Box>>) -> Unit, onDone: (cancelled: Boolean) -> Unit)`
  - `fun cancelFind()`
  - Companion constant: `const val FIND_CHUNK_PAGES = 5`

How it runs on the worker (mirroring `redrawFaultyInkFrom`, `DocumentSession.kt:343-368`):
- `@Volatile private var findToken = 0` (incremented under a tiny helper `invalidateFind()`).
- `find(...)` increments `findToken`, captures `token`, trims `query` (if blank, calls `onDone(false)` and returns), and posts the first chunk to `scheduler`.
- Each chunk processes up to `FIND_CHUNK_PAGES` pages from the remaining page order:
  - Before each page, checks `if (token != findToken || pages == null)` -> calls `onDone(cancelled = true)` and stops.
  - Calls `p.searchPage(page, query)` inside `try/catch (e: Exception)` (a damaged page logs to `System.err` and counts as 0 hits, never stopping the search).
  - If hits are non-empty, adds to a running hit count and invokes `onPage(page, hits)`. Stops early with `onDone(cancelled = false)` once `found >= maxTotalHits`.
  - After the chunk, if pages remain and `token == findToken`, posts the next chunk via `scheduler.post { ... }` so page renders, strokes, erases, autosaves and `close()` run in between.
- `invalidateFind()` is called from: `find(...)`, `cancelFind()`, `close()`, `changePages(...)` (when `saved` is true, before `PagesRenumbered`), `reloadOnWorker(...)` (when swapped, before `Reloaded`), and `applyPending()` when `rotated` is true (`RotatePages` invalidates display-point boxes).

- [x] **Step 1: Failing laptop tests** in `DocumentSessionTest`:
  - `findSearchesFromStartPageInChunksAndDeliversAllHits`: 12-page `FakePdfPages` with hits on pages 1, 7 and 10, `startPage = 6`; verifies pages are visited starting at 6, wrapping to 0..5, all hits delivered, and `onDone(cancelled = false)` called once.
  - `otherWorkerTasksRunBetweenFindChunks`: 12-page `FakePdfPages` whose `duringSearch` posts a `runOnDocument` task on page 6; verifies that task runs before page 11 is searched (proving chunks yield to the scheduler queue).
  - `aNewFindCancelsThePreviousOne`: start find A; during page 0's `duringSearch`, start find B; verify A receives `onDone(cancelled = true)` and stops visiting pages while B completes with `onDone(cancelled = false)`.
  - `cancelFindStopsFurtherPages`: call `cancelFind()` inside `duringSearch` on page 0; remaining pages are never searched and `onDone(cancelled = true)` fires.
  - `closingCancelsARunningFind`: call `session.close()` during chunk 1; search stops with `cancelled = true`.
  - `addingOrRemovingAPageCancelsFind`: call `session.addPageAfter(0)` during chunk 1; search stops with `cancelled = true`.
  - `rotatingAPageCancelsFind`: call `session.rotate(listOf(0))` during chunk 1; search stops with `cancelled = true`.
  - `aDamagedPageDoesNotStopTheRestOfTheSearch`: page 1 throws `RuntimeException` in `searchPage`, page 2 has a hit; page 2's hit is still delivered and `onDone(cancelled = false)` fires.
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*DocumentSessionTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `find`, `cancelFind` and cancellation hooks in `DocumentSession.kt`.
- [x] **Step 4: Run** `--tests '*DocumentSessionTest'`, then the full laptop suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "find: chunked, cancellable PDF search on the document worker"`

### Task 4: Hit overlays in `PageView`, zoom panning in `Viewport`, and partial refresh in `PanelRefresh`

**Files:**
- Modify: `main/ui/Viewport.kt`, `main/ui/PageView.kt`, `main/ui/PanelRefresh.kt`
- Test: `test/ui/ViewportTest.kt`

**Interfaces:**
- Produces, on `Viewport`:
  - `fun panToShow(box: Box): Boolean`: if `zoom <= 1.05f`, returns `false`. Otherwise checks whether `box` is already inside `visiblePagePart()` (with a small margin, e.g. 8 pt). If not, pans so the centre of `box` sits in the centre of the view (using `clamp()` so the page never leaves its edges) and returns `true`.
- Produces, on `PageView`:
  - `fun setFindHits(page: Int, hits: List<List<Box>>, activeIndex: Int)`: stores `findPage`, `findHits`, `findActive` for overlay drawing only. Never touches `bitmaps`, `patch`, or `ink`.
  - `fun clearFindHits()`: clears stored hits.
  - `fun ensureHitVisible(boxes: List<Box>): Boolean`: calls `viewport?.panToShow(union(boxes))`, and if it moved, drops the old sharp patch, asks for a new sharp patch (`askForPatch()`), calls `invalidate()` and `onViewportChanged()`, and returns `true`.
  - `fun hitScreenRect(boxes: List<Box>): android.graphics.Rect?`: maps every `Box` in `boxes` through `viewport.pageToScreen()`, takes their union, pads by `FIND_BORDER_PAD_PX` (e.g. 6 px), and clamps to `(0, 0, width, height)`. Returns `null` if no viewport or `boxes.isEmpty()`.
- Produces, on `PanelRefresh`:
  - `fun area(view: View, rect: android.graphics.Rect)`: calls `EpdController.invalidate(view, rect.left, rect.top, rect.right, rect.bottom, UpdateMode.GU)`.

Drawing rules in `PageView.onDraw` (right after the page bitmap and sharp patch, before `missing` strokes and `selectionLayer`, so the owner's ink stays crisp on top):
- If `page == findPage` and `findHits.isNotEmpty()`:
  - **Other hits:** translucent yellow fill (`Color.argb(90, 255, 224, 60)`), no dark border.
  - **Active hit (`i == findActive`):** stronger translucent amber fill (`Color.argb(120, 255, 160, 0)`) PLUS a crisp solid black outline (`Color.BLACK`, `2.5f` px stroke, outset by 2 px so it never crowds the letters) around each `Box` of the occurrence (both boxes if wrapped across two lines).
  - Coordinates mapped via `toScreen.map(Pt(box.x0, box.y0))` and `toScreen.map(Pt(box.x1, box.y1))` — the same transform as the page bitmap and sharp patch, so rotation, cropping, Trim margins and zoom all line up to the pixel.

- [x] **Step 1: Failing laptop tests** in `ViewportTest`:
  - `panToShowDoesNothingAtNormalSize`: at zoom 1, returns `false` and `visiblePagePart()` is unchanged.
  - `panToShowDoesNothingWhenHitIsAlreadyVisible`: zoomed to 2×, hit inside `visiblePagePart()`, returns `false`.
  - `panToShowCentresAnOffScreenHitWhenZoomed`: zoomed to 3× at top-left, hit near bottom-right; returns `true` and the hit box is now inside `visiblePagePart()`, still clamped within page edges.
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*ViewportTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `Viewport.panToShow`, `PageView` hit overlay methods and `onDraw` drawing, and `PanelRefresh.area`.
- [x] **Step 4: Run** the laptop suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "find: draw hit overlays in PageView, pan zoomed hits into view, and add partial-rect GU refresh"`

### Task 5: "Find in document" menu item, query dialog, and slim results bar (`FindBar`)

**Files:**
- Modify: `main/ui/StripButton.kt` (`Glyph.CLOSE`)
- Create: `main/ui/FindBar.kt`
- Modify: `main/ui/WritingActivity.kt`

**Interfaces:**
- Produces, on `StripButton.Glyph`: `CLOSE` — a plain `×` (two diagonal strokes, `s * 0.07f` wide, round caps) drawn in code like the other glyphs.
- Produces, `class FindBar(context: Context, side: Int, onQueryTap: () -> Unit, onPrevious: () -> Unit, onNext: () -> Unit, onClose: () -> Unit) : LinearLayout(context)`:
  - Height `side`, white background, 1 px bottom hairline (`LibraryLook.RULE`), `View.GONE` initially.
  - Left to right: query label (`TextView`, clickable -> `onQueryTap`, `ellipsize = END`, `isSingleLine = true`, weight 1); status/count label (`TextView`, `fontFeatureSettings = "tnum"`, `LibraryLook.GRAPHITE`); Previous (`StripButton` with `Glyph.PREVIOUS`, `showsPress = false`); Next (`StripButton` with `Glyph.NEXT`, `showsPress = false`); Close (`StripButton` with `Glyph.CLOSE`, `showsPress = false`).
  - `fun show(query: String, status: String, canStep: Boolean)`: updates texts/enabled states only when changed (avoiding needless redraws) and makes the bar `VISIBLE`.
  - `fun hide()`: sets `View.GONE`.
- Consumes in `WritingActivity`: `DocumentFind`, `DocumentSession.find` / `cancelFind`, `PageView.setFindHits` / `clearFindHits` / `ensureHitVisible` / `hitScreenRect`, `PanelRefresh.area` / `PanelRefresh.line`.

Behaviour in `WritingActivity`:
- **Layout:** `FindBar` sits in the vertical `LinearLayout` right below `progressRule` and above `pages`. Showing or hiding it resizes `pages`, which fires `PageView.onSizeChanged` -> `onViewportChanged` -> `penLimit()` and `publishPenMapping()`, so the pen keeps working cleanly below the bar without writing over it.
- **Entry (`openPageMenu`, lines 1415–1454):** add `"Find in document"` at the top of `LOOK_GROUP` (it does not change the PDF). Tapping it calls `askForFind()`.
- **Dialog (`askForFind`):** refused if `pen.isWriting || pageChangeUnderWay`. Opens an `AlertDialog` like `askForPage` (`windowsOpen++`, `pausePenAndRedraw()`, decrement + `resumeFastInk` after `SHOW_PAUSE_MS` on dismiss) with a single-line `EditText` pre-filled with `lastFindQuery` (selected, `IME_ACTION_SEARCH` submits), **Find** and **Cancel** buttons. No search as you type. Blank input does nothing.
- **Running the search (`startFind(query)`):**
  - Remembers `lastFindQuery = query`, creates `DocumentFind(query, currentPage, pageCount)`, shows `findBar.show(query, "Searching…", canStep = false)` (putting it on screen with `showWithoutFastInk()` on initial bar reveal so the resized page and bar draw together once), and calls `session.find(...)`.
  - On each page chunk (`runOnUiThread`, guarded by matching search instance and `!isFinishing`): feeds `find.addPageHits(page, hits)`.
    - If that returns a first active hit: jump/highlight it immediately (page jump -> `pages.goTo(hit.page)` + `pages.setFindHits(...)` + `showWithoutFastInk()`; same page -> `pages.setFindHits(...)` + `ensureHitVisible` / partial redraw) and update `findBar`.
    - Otherwise, if hits arrived for the page currently on show, call `pages.setFindHits(...)` so they appear at the next redraw, without forcing a refresh per chunk.
  - On `onDone(cancelled)`: if cancelled, ignore. Otherwise `find.finish()`, update `findBar` (`"3 / 14"`, `"3 / 500+"`, or `"Nothing found — scanned pages have no text"`), and push the final bar/hit state cleanly (`showFindBarOnly()` or partial redraw if hits on the shown page changed).
- **Stepping (`stepFind(delta)`):**
  - Refused if `pen.isWriting || screenPenDown || pageChangeUnderWay`.
  - Calls `val step = find.step(delta) ?: return`.
  - Updates `pages.setFindHits(step.hit.page, ...)` and `findBar.show(...)`.
  - **Page jump (`step.pageChanged`):** `pages.goTo(step.hit.page)` + `showWithoutFastInk()` (one REGAL refresh).
  - **Same-page step (`!step.pageChanged`):**
    - If `pages.ensureHitVisible(step.hit.boxes)` moved a zoomed page: call `showTurnedPage()` (waits for sharp patch, one REGAL refresh).
    - Otherwise (both hits already on screen): briefly pause fast-ink (`pen.pause()`, hand pen to `screenPen` during the short pause so no stroke is lost, compute union of `pages.hitScreenRect(old.boxes)` and `pages.hitScreenRect(new.boxes)`, call `PanelRefresh.area(pages, dirty)` and `PanelRefresh.line(findBar)`, then post `resumeFastInk` after `SHOW_PAUSE_MS`).
- **Closing & lifecycle:**
  - Close button (`×`) or Back (`onBackPressed` when `findBar` is open, before leaving the document): calls `closeFind()` -> `session.cancelFind()`, `find = null`, `pages.clearFindHits()`, `findBar.hide()`, `showWithoutFastInk()` (one clean refresh restoring full page height).
  - Turning pages manually while `FindBar` is open: `pageArrived(page)` updates `pages.setFindHits(page, ...)` with any hits already found on that page so hits stay highlighted when browsing manually.
  - `pagesRenumbered(...)` (page added/removed/reloaded) and `RotatePages` (`SessionEvent.PageChanged` with `rotated = true`): call `closeFind()` so no hit box is ever drawn on the wrong page or at pre-rotation coordinates.

- [x] **Step 1: Add `Glyph.CLOSE`** in `StripButton.kt`.
- [x] **Step 2: Create `FindBar.kt`** matching Jot's strip look.
- [x] **Step 3: Wire `WritingActivity.kt`** (`"Find in document"`, `askForFind`, `startFind`, `stepFind`, `closeFind`, `onBackPressed`, `pageArrived`, rotation/renumbering cleanup, partial refresh on same-page step).
- [x] Laptop portion of Step 4: full unit suite and debug build passed.
- [ ] **Step 4: Run** laptop suite and tablet suite (`-e notPackage com.fzizzle.epapernotes.check`). Expected: all pass.
- [ ] **Step 5: Check by hand on the tablet** (debug build, scratch PDFs pushed to `/sdcard/Documents/jot-find-scratch`):
  - Multi-page textbook PDF: open `⋯` -> "Find in document", search a word appearing on multiple pages and twice on one page. Confirm `"1 / N"` starts on or after the current page, page jumps give one REGAL refresh (`adb logcat -s Notes`), same-page Next/Prev redraws without a full-page flash, and writing with the pen still works below the bar.
  - Match wrapped across two lines: both line boxes highlight as one hit.
  - Rotate a page 90° and search again; open a cropped PDF and search; zoom to 3× and step to an off-screen hit on the same page (pans to show it, sharp patch arrives).
  - Open an image-only (scanned) PDF and search: shows `"Nothing found — scanned pages have no text"` plainly.
  - Tap Close (`×`) and also test Back closing the bar instead of leaving the document.
  - Record the partial-rect `GU` refresh result and search time on a long deck in `docs/superpowers/findings-log.md`.
- [x] **Step 6: Commit.** `git commit -m "writing: find text in the open PDF with hit overlays and a slim results bar"`

### Task 6: Owner checklist and records

**Files:**
- Create: `notes/TESTING-find-in-pdf.md`
- Modify: `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md` (§6.2), `README.md`, `TODO.md`, `docs/superpowers/findings-log.md`

- [x] **Step 1:** Write `notes/TESTING-find-in-pdf.md` in the style of the other checklists: find a word in a multi-page lecture deck from `⋯` › Find in document; check the bar shows the query, `"1 / N"`, ‹, ›, ×; step between two hits on the same page (no full flash) and across pages (one clean turn); search for a phrase that wraps across two lines; rotate a page and search again; zoom in and step to a hit off screen; write a stroke while results show and close the bar (stroke stays, highlights go); try a scanned/image-only PDF (plain "no text" message); Back closes the bar before leaving the document.
- [x] **Step 2:** Update spec §6.2 (one bullet on Find in document under `⋯`), `README.md` ("What it does"), and `TODO.md` (note Find in document built, distinct from cross-library full-text search).
- [ ] **Step 3:** Install the release build back on the tablet (`./gradlew :app:installRelease`) and remove `/sdcard/Documents/jot-find-scratch`.
- [x] **Step 4: Commit.** `git commit -m "find: owner checklist and records"`
