# Find in document: fewer screen updates Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A search in the open PDF starts with one screen update instead of three, a jump to a hit on another page costs one instead of two, the zoom survives the find bar, and the bar says the right thing when nothing is found.

**Architecture:** The search itself stays as it is: on the tablet it reads 125 pages in about 0.13 s. The time and the flashes are in how the writing screen shows the results. `PageView` learns to say whether a page's picture is ready (`readyFor`), as it already does for a refit (`refitWhenDrawn`), and `WritingActivity` goes to a hit's page only once that picture is there, and holds a search's first show for its first answer. `Viewport.resized` keeps the zoom when the bar changes the page view's height. After a search with no hits, `DocumentSession.find` says whether the file has any text at all.

**Tech Stack:** As now: Kotlin, MuPDF `com.artifex.mupdf:fitz:1.28.5`, Onyx SDK through `PenInput` and `PanelRefresh`, JUnit 4. No new libraries.

**Spec:** There is no separate design. This plan argues from "What was measured" below, from the [Find in PDF plan](2026-11-29-find-in-pdf.md) (its Global Constraints still hold) and from spec §6.2 (`docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md`).

Paths below are under `notes/app/src/`. `main/…` means `main/java/com/fzizzle/epapernotes/…`, `test/…` and `androidTest/…` likewise. Branch `feat/find-in-pdf`, worktree `/home/phred/jot-find`.

## What was measured (tablet, 2026-11-30)

Debug build of this branch with the magnifier, on the owner's test copy (`/sdcard/Documents/E-paper Notes test/PWT test copy.pdf`: 125 slides, 45,158 letters).

| What | Result |
|---|---|
| Laptop suite | 687 tests, all pass |
| Tablet suite (`-e notPackage …check`) | 174 tests, all pass, 114 s. `PdfFileSearchTest` (7 tests: rotated, cropped, wrapped, accents, cap, image-only) among them: its first run on the tablet |
| A search of all 125 pages (`check/FindCheck`) | 126 ms the first time, 55–57 ms after. Reading the text is nearly all of it (99 ms) |
| Slowest five pages in a row (one worker turn) | 34 ms the first time, 4.5 ms after |
| Tap **Find**, first hit three pages on | three `show: pause fast-ink` in 0.4 s: the bar (+0.14 s), the jump (+0.34 s), the page's picture (+0.51 s) |
| › to a hit on another page | two shows, 0.19 s apart: the page without its picture, then with it |
| › to a hit on the same page | no show: the small update of the hit and the count only |
| × | one show |
| `Page.search` on an image-only page | an empty array (`array of size 0`), not null |
| `StructuredText.search` on text that was kept | stops the debug build: `JNI DETECTED ERROR IN APPLICATION … invalid JNI transition frame reference` |

What follows from it: the search is not the slow part, so nothing here changes how pages are searched. Keeping each page's text between searches would save about 0.06 s and its MuPDF call isn't sound. Shorter worker turns would save at most 34 ms. Both are left out.

Read in the code, not measured: showing or hiding the bar changes the page view's height, and `PageView.onSizeChanged` then builds a new `Viewport` at normal size, so a zoomed page is zoomed out each time (Task 4).

## Global Constraints

- **Never modify the PDF.** Hit marks stay overlays in `PageView.onDraw`.
- **No search as you type.** Searching starts with **Find** or the keyboard's Search.
- **Nothing moves under the pen.** No page change, no show and no change of the pen's mapping while `pen.isWriting || screenPenDown || fingerGesture || dialogOpen || pageChangeUnderWay`. Whatever waited runs once that is over.
- **Every wait ends by itself.** A picture that never comes still lets the jump go after `JUMP_WAIT_MS = 300` (as `PATCH_WAIT_MS`); a search with no answer yet still shows the bar after `FIRST_ANSWER_WAIT_MS = 200`.
- **Screen updates are counted in the log:** `adb logcat -s Notes`, lines `show: pause fast-ink`. The owner's eye decides whether what the panel does is clean.
- **`doc/`, `ink/`, `tools/` stay free of Android classes.**
- **Looks follow the app:** plain words in the bar, `LibraryLook` paddings, no animations.
- **Toolchain:** from `notes`, with `ANDROID_HOME=/home/phred/Android/Sdk JAVA_HOME=/home/phred/.local/opt/jdk-17.0.21+9`: `./gradlew :app:testDebugUnitTest -q`. Tablet tests: `./gradlew :app:installDebug :app:installDebugAndroidTest`, then `adb shell am instrument -w -e class <Class> com.fzizzle.epapernotes.test/androidx.test.runner.AndroidJUnitRunner` (adb is `~/Android/Sdk/platform-tools/adb`). Never `git add -A`.
- **The tablet:** install only when it is quiet (no `Notes` log line for some minutes, nothing unsaved). Scratch PDFs and the test copy only, never `SD card/Workbooks`. The debug build stays on it, as found.
- **Driving the app by adb:** first save `shared_prefs/library.xml` (`adb shell run-as com.fzizzle.epapernotes cat shared_prefs/library.xml`). Open the test copy with `adb shell 'am start -n com.fzizzle.epapernotes/.ui.LibraryActivity --es path "/sdcard/Documents/E-paper Notes test/PWT test copy.pdf"'`. End with `adb shell am force-stop com.fzizzle.epapernotes` from the writing screen (so no Continue picture is written), write `library.xml` back and compare it byte for byte. Only `last-opened` changes.

## Review Focus

1. **A stroke begun while a jump waits for its picture.** The stroke stays on the page it was written on; the jump goes after the pen lifts. (Task 3, by hand: no harness drives `WritingActivity` with a pen.)
2. **A page whose picture can't be made** (a damaged page). The jump still goes, at the latest after `JUMP_WAIT_MS`. (Task 2: `aFailedPictureStillAnswers`.)
3. **› tapped twice before the first jump's picture arrives.** The page shown and the count agree with the last tap; the earlier target is never shown. (Task 3, by hand with the log.)
4. **An upright A4 file, first hit on the page on show.** The bar changes that page's size; it is still shown once, at its new size. (Task 5, by hand with the log.)
5. **Nothing found in a file full of text, and in a scan.** Two different lines, each true. (Task 6: `nothingFoundInAFileWithTextSaysOnlyThat`, `nothingFoundInAFileWithoutTextSaysSo`, `aSearchWithNoHitsInAFileWithoutTextSaysSo`.)

---

### Task 1: What's in the worktree, timing lines, the first numbers

**Files:**
- Already changed, not committed: `main/ui/WritingActivity.kt` (the magnifier beside ← at line 410, the guard in `askForFind`, the menu item gone), `README.md`, `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md`, `notes/TESTING-find-in-pdf.md`
- Already created, not committed: `androidTest/check/FindCheck.kt`
- Modify: `main/ui/WritingActivity.kt` (`startFind`), `docs/superpowers/findings-log.md`, `TODO.md`

**Interfaces:**
- Produces, in the `Notes` log: `find start from page <n>`, `find first hit page=<n> ms=<t>`, `find done hits=<n> capped=<bool> ms=<t>`, with `<t>` counted from `startFind` by `SystemClock.uptimeMillis()`. The query's words are not logged.

- [x] **Step 1: Commit the magnifier.** `git add README.md docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md notes/TESTING-find-in-pdf.md notes/app/src/main/java/com/fzizzle/epapernotes/ui/WritingActivity.kt`, then `git commit -m "writing: a magnifier on the strip opens Find in document"`.
- [x] **Step 2: Add the three log lines** in `startFind`: the first where the search is asked for, the second where `addPageHits` returns the first hit, the third in `onDone` when not cancelled.
- [x] **Step 3: Record the numbers.** Replace the "Find in the open PDF, 2026-11-30" entry of the findings log with the table above in the log's own prose, including the `StructuredText.search` failure and that `Page.search` gave an empty array, not null, on the image-only page. In `TODO.md`, the Find in document line says the tablet suite passed on 2026-11-30 and the owner checklist is still open.
- [x] **Step 4: Run** `./gradlew :app:testDebugUnitTest -q` (all pass), install, then `-e class com.fzizzle.epapernotes.check.FindCheck`. Expected: `OK (1 test)` and four `FindCheck` lines in the log.
- [x] **Step 5: Commit.** `git add` the three files of Steps 2–3 and `FindCheck.kt`; `git commit -m "find: a timing check, timing lines in the log, and the first tablet numbers"`.

### Task 2: A page's picture can be asked for before the page is gone to (`PageView.readyFor`)

**Files:**
- Modify: `main/ui/PageView.kt`
- Create: `androidTest/ui/PageViewJumpTest.kt` (a tablet test: `PageView` is an Android view; build it as `PageViewReleaseTest` does)

**Interfaces:**
- Produces, on `PageView`:
  - `var onPictureReady: (page: Int) -> Unit = {}`
  - `fun readyFor(page: Int): Boolean`: true when a picture of `page` at `renderWidth(viewport, page)` is held and not stale (`ink.isStale`), or when there is no viewport. Otherwise it remembers `page to width` as awaited, asks with `ensureRendered(page, width)` and returns false. The page on show, the zoom and the patch are not touched.
  - An awaited picture that arrives in `pageRendered` (kept or not, stale or not) or fails in `renderFailed` calls `onPictureReady(page)` once, after the picture is stored if it is. What is awaited is forgotten, without a call, in `setPages`, `onSizeChanged`, `dropAllRenderings` and `release`: those widths never come.

- [x] **Step 1: Failing tablet tests** in `PageViewJumpTest`, on the main thread, on a `PageView` given a size with `measure` and `layout` (1860 × 2300; `setPages` waits for a width), three pages of 612 × 792 pt, `requestRender` recording its calls. "That width" is the one the recorded request for the page carries.
  - `aPageWithoutAPictureIsAskedForAndAnswers`: `readyFor(2)` is false and one render of page 2 was requested; `viewport.page` is still 0; after `pageRendered(2, thatWidth, bitmap)`, `onPictureReady` was called once with 2.
  - `aGoodPictureIsNotAskedForAgain`: after the same, a second `readyFor(2)` is true, requests nothing more and calls `onPictureReady` no further time.
  - `aFailedPictureStillAnswers`: `readyFor(2)`, then `renderFailed(2, thatWidth)`: `onPictureReady(2)` once.
  - `aPictureNobodyAwaitedDoesNotAnswer`: `pageRendered(1, 500, bitmap)` without `readyFor`: `onPictureReady` never called.
- [x] **Step 2: Run** `-e class com.fzizzle.epapernotes.ui.PageViewJumpTest`. Expected: fails to compile (`readyFor` missing).
- [x] **Step 3: Implement** `readyFor`, `onPictureReady` and the awaited set in `PageView.kt`.
- [x] **Step 4: Run** `PageViewJumpTest`, `PageViewReleaseTest` and `PageViewDrawStrokeTest` on the tablet, then the laptop suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "pages: a page's picture can be asked for before the page is gone to"`

### Task 3: One screen update for a hit on another page (`jumpTo`)

**Files:**
- Modify: `main/ui/WritingActivity.kt`

**Interfaces:**
- Consumes: `PageView.readyFor`, `PageView.onPictureReady` (Task 2).
- Produces, in `WritingActivity`:
  - `private var jumpWaiting = NO_PAGE`
  - `private fun jumpTo(page: Int)`: sets `jumpWaiting = page`; if `pages.readyFor(page)` runs `jumpNow`, else posts it after `JUMP_WAIT_MS`.
  - `private val jumpNow: Runnable`: nothing if `jumpWaiting == NO_PAGE`. While the pen or a finger is down, a window is open or a page change is under way (Global Constraints), it posts itself again after `SHOW_PAUSE_MS`. Otherwise it clears `jumpWaiting`, removes its own callbacks, calls `pages.goTo(page)` (nothing if already there) and `showWithoutFastInk()`.
  - `pages.onPictureReady = { if (it == jumpWaiting) jumpNow.run() }`, set beside `pages.onPageShown`.
  - `const val JUMP_WAIT_MS = 300L`
- `showFindHit`'s other-page branch (`pages.goTo(hit.page); showWithoutFastInk()`) becomes `jumpTo(hit.page)`. The same-page branches stay.
- A waiting jump is forgotten (`jumpWaiting = NO_PAGE`, callbacks removed) in `closeFind`, in `pagesRenumbered`, in `onPause`, and in `pageArrived(page)` when `page != jumpWaiting` (the owner turned the page meanwhile: their turn stands).
- "Go to page" and the held arrows keep their own two updates: see Left out.

- [x] **Step 1: Implement** the above.
- [x] **Step 2: Run** the laptop suite and build (`./gradlew :app:testDebugUnitTest :app:assembleDebug -q`). Expected: passes.
- [x] **Step 3: Count on the tablet** (recipe in Global Constraints). Open the test copy, tap the magnifier (160, 55 upright), type `the`, tap **Find**, then tap › (1734, 156) three times, two seconds apart, with `adb logcat -s Notes` running. Expected: each › that lands on another page is followed by `render requested page=…`, then `rendered page=…`, then exactly one `show: pause fast-ink` (it was two). A › within the page still logs no show.
- [ ] **Step 4: By hand, with the pen** (Review Focus 1 and 3). Tap › and write a stroke at once: the stroke is on the page it was written on after the jump, and the jump comes when the pen lifts. Tap › twice quickly: the page shown and the count agree with the second tap. Note both in the findings log. *(Open: the owner's check by hand, in `notes/TESTING-find-in-pdf.md`.)*
- [x] **Step 5: Commit.** `git commit -m "find: a hit on another page is gone to once its picture is there, in one screen update"`

### Task 4: The zoom survives the find bar (`Viewport.resized`)

**Files:**
- Modify: `main/ui/Viewport.kt`, `main/ui/PageView.kt` (`onSizeChanged`)
- Test: `test/ui/ViewportTest.kt`

**Interfaces:**
- Produces, on `Viewport`: `fun resized(viewWidthPx: Int, viewHeightPx: Int): Viewport`: a viewport for the same pages and `fit` in a view of that size, on the same page. At `zoom <= 1.05f` the page is fitted. Above it, the zoom is the same and the point of the page that was in the middle of this view is in the middle of the new one, as far as the page's edges allow (the three lines `takeWaitingFit` uses: `zoomAround`, then `panBy`).
- `PageView.onSizeChanged`: when only the height changed (`w == oldw`) it takes `old.resized(w, h)` and, if still zoomed, calls `askForPatch()`. When the width changed (the tablet turned) it fits the page as today.

- [x] **Step 1: Failing laptop tests** in `ViewportTest`, with its `viewport()` (1860 × 2300) and a bar of 83 px:
  - `resizedFitsThePageAgainAtNormalSize`: `viewport().resized(1860, 2217)` has `zoom == 1f` and `pxPerPt() == minOf(1860f / 612, 2217f / 792)`.
  - `resizedKeepsTheZoomAndTheMiddle`: after `zoomAround(3f, 930f, 1150f)` and `panBy(100f, 150f)` (well inside the page, so no edge moves it), with `middle = v.screenToPage(930f, 1150f)`: `r = v.resized(1860, 2217)` has `r.page == v.page`, `r.zoom == 3f`, and `r.screenToPage(930f, 1108.5f)` within 1 pt of `middle` in x and y.
  - `resizedStaysInsideThePage`: after `zoomAround(3f, 1860f, 2300f)` (the page's bottom-right corner), `resized(1860, 2217).visiblePagePart()` has `x1 <= 612 + 1` and `y1 <= 792 + 1`.
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*ViewportTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `Viewport.resized` and use it in `PageView.onSizeChanged`.
- [x] **Step 4: Run** `--tests '*ViewportTest'`, then the laptop suite. Expected: all pass.
- [x] **Step 5: Commit.** `git commit -m "pages: the zoom and the place are kept when the find bar changes the page's height"`

### Task 5: One screen update when a search starts

**Files:**
- Modify: `main/ui/WritingActivity.kt` (`startFind`, `showFindHit`)

**Interfaces:**
- Consumes: `jumpTo` (Task 3), `Viewport.resized` through `onSizeChanged` (Task 4).
- Produces, in `WritingActivity`: `const val FIRST_ANSWER_WAIT_MS = 200L`.

How `startFind` runs now:
- It makes the bar visible with "Searching…" as today, and no longer calls `showWithoutFastInk()` there.
- The search is asked for (`session.find`) once the page view has its new height: at once if the bar was already up, otherwise from a one-shot `OnLayoutChangeListener` on `pages`, and at `FIRST_ANSWER_WAIT_MS` at the latest if no layout came. A hit's page is then judged ready (`readyFor`) at the size it will be shown at.
- The first show of the search comes with its first answer, whichever is first:
  - **the first hit:** `jumpTo(hit.page)`, also when the hit is on the page on show, so that page is shown once at its new size, with the bar and the mark together. `showFindHit` takes a parameter for this (`firstShow: Boolean`) and skips its small same-page update then.
  - **the end, with nothing found:** the bar's line is set and `showWithoutFastInk()` runs.
  - **`FIRST_ANSWER_WAIT_MS` with neither:** `showWithoutFastInk()` with "Searching…", as today; the first hit then shows the usual way.
- A second search with the bar already up has no bar to bring on, but its first hit is shown the same way.
- All of it still goes through `whenFindIdle`, and a newer search or `closeFind` drops the wait (`find !== search`).

- [x] **Step 1: Implement** the above.
- [x] **Step 2: Run** the laptop suite and build. Expected: passes.
- [x] **Step 3: Count on the tablet.** On the test copy at page 24: magnifier, `the`, **Find**. Expected in the log between `find start` and one second later: `render requested page=26`, `rendered page=26`, one `show: pause fast-ink` (it was three), and `find first hit page=27`. Then search `zzqx`: one show, and the bar's nothing-found line.
- [ ] **Step 4: By hand** (Review Focus 4). An upright A4 text PDF pushed to `/sdcard/Documents/jot-find-scratch`: search a word that is on the page on show. Expected: one show, the page a little smaller under the bar, the hit outlined. Zoom in first and search again: the zoom is kept (Task 4) and the hit is brought into view. Note what the panel does in the findings log. *(Open: the owner's check by hand, in `notes/TESTING-find-in-pdf.md`.)*
- [x] **Step 5: Commit.** `git commit -m "find: a search's first show waits for its first answer"`

### Task 6: The bar says what is true when nothing is found; the box has margins

**Files:**
- Modify: `main/doc/PdfPages.kt`, `main/pdf/PdfFile.kt`, `main/doc/DocumentFind.kt`, `main/doc/DocumentSession.kt`, `main/ui/WritingActivity.kt` (`startFind`, `askForFind`), `test/doc/Fakes.kt`
- Test: `test/doc/DocumentFindTest.kt`, `test/doc/DocumentSessionTest.kt`, `androidTest/pdf/PdfFileSearchTest.kt`

**Interfaces:**
- Produces, on `PdfPages`: `fun hasText(page: Int): Boolean`. In `PdfFile`: the page's `toStructuredText().asText()` is not blank; page and text destroyed in `finally`; false for a page outside the file. In `FakePdfPages`: `var pagesWithText: Set<Int>? = null` (null: every page has text) and `var textLookups = 0`.
- Produces, on `DocumentSession.find`: a new parameter before `onDone`, `onNoText: () -> Unit = {}`. When a search ends, not cancelled, with no hit at all, the worker looks for text on at most `TEXT_PROBE_PAGES = 20` pages spread evenly through the file (`(0 until pageCount step maxOf(1, pageCount / 20)).take(20)`), stopping at the first that has some; if none has, it calls `onNoText()`, then `onDone(false)`. With a hit, or cancelled, `hasText` is never called.
- Produces, in `DocumentFind`: `fun finish(noText: Boolean = false)`; `FindSnapshot` gains `val noText: Boolean = false`. `statusText()` when done with no hits: `"Nothing found: this looks like a scan, with no text"` if `noText`, else `"Nothing found"`.
- `WritingActivity.startFind` keeps a local `noText`, set in `onNoText` (worker thread, before `onDone`), handed to `search.finish(noText)`.
- `askForFind`: the box sits in a padded `LinearLayout` as in `LibraryChanges.askForText` (`pad = LibraryLook.dp(this, 20)`, `setPadding(pad, pad / 2, pad, 0)`, `textSize = 22f`); today its text touches the dialog's left edge.

- [x] **Step 1: Failing laptop tests.**
  - `DocumentFindTest`, in place of `emptySearchShowsScannedPagesNote`: `nothingFoundInAFileWithTextSaysOnlyThat` (`finish()` → `"Nothing found"`) and `nothingFoundInAFileWithoutTextSaysSo` (`finish(noText = true)` → `"Nothing found: this looks like a scan, with no text"`); both start from `"Searching…"`.
  - `DocumentSessionTest`: `aSearchWithNoHitsInAFileWithoutTextSaysSo` (12 pages, `pagesWithText = emptySet()`: `onNoText` once, then `onDone(false)` once); `aSearchWithNoHitsInAFileWithTextDoesNot` (`pagesWithText = setOf(7)`: `onNoText` never, `onDone(false)` once); `aSearchWithHitsNeverLooksForText` (a hit on page 3: `textLookups == 0`); `aCancelledSearchNeverLooksForText` (`cancelFind()` in `duringSearch`: `textLookups == 0`, `onDone(true)`).
- [x] **Step 2: Run** `./gradlew :app:testDebugUnitTest -q --tests '*DocumentFindTest' --tests '*DocumentSessionTest'`. Expected: fails to compile.
- [x] **Step 3: Implement** `hasText`, `onNoText`, `finish(noText)`, the two lines of words and the padded box.
- [x] **Step 4: Tablet test** in `PdfFileSearchTest`: `hasTextTellsATextPageFromAnImageOnlyOne` (`TestPdfs.withText(dir, listOf(listOf("Entropy")))` → `hasText(0)` true; `TestPdfs.imageOnly(dir)` → false; `hasText(5)` on a one-page file → false).
- [x] **Step 5: Run** the laptop suite, then `PdfFileSearchTest` on the tablet. Expected: all pass (8 tests in `PdfFileSearchTest`).
- [x] **Step 6: Commit.** `git commit -m "find: nothing found says only that; a file without text says so; the box has margins"`

### Task 7: Records and the owner's checks

**Files:**
- Modify: `notes/TESTING-find-in-pdf.md`, `docs/superpowers/findings-log.md`, `docs/superpowers/specs/2026-11-07-epaper-pdf-notes-design.md` (§6.2), `TODO.md`

- [x] **Step 1: Run everything once more:** the laptop suite; on the tablet the suite with `-e notPackage com.fzizzle.epapernotes.check`, then `FindCheck`. Expected: all pass; the `FindCheck` totals within a few ms of the table above (the search wasn't touched).
- [x] **Step 2: Findings log:** the show counts after Tasks 3 and 5 beside the ones in the table above, and what the by-hand checks showed.
- [x] **Step 3: Owner checklist** (`notes/TESTING-find-in-pdf.md`), added steps: a search shows the bar, the page and the first hit in one clean update; › to another page is one update, with no blank page first; zoomed in, the bar opening and closing leaves the zoom and the place; a word that isn't there says "Nothing found", the scan says "Nothing found: this looks like a scan, with no text"; a stroke written just after › stays on its page.
- [x] **Step 4: Spec §6.2,** under the Find in document bullet: the first hit comes with the bar in one update, a page is gone to once its picture is ready, the zoom is kept under the bar. `TODO.md`: this plan linked from the Find in document line.
- [x] **Step 5: Commit.** `git commit -m "find: records and owner checks for the calmer find"`

## Left out, with reasons

- **Keeping each page's text between searches.** A whole search takes 0.06–0.13 s on the test copy, and `StructuredText.search` stops the debug build in fitz 1.28.5.
- **Shorter worker turns for the search.** Five pages take 34 ms at worst on the test copy. Worth another look only for a file whose `FindCheck` shows a far slower run.
- **Typing in the bar instead of a dialog.** The owner hasn't asked for it; it changes how the bar, the keyboard and fast-ink meet. Its own design first.
- **"Go to page" and the held arrows.** They show a far page twice in the same way; `jumpTo` would serve them too. Left as they are until the owner has seen it work for find.
- **A jump with Trim margins on** can still show twice on a page that has yet to be measured, as Go to page does. It shows the whole page first, then fits to its printed area. The readiness check can know the trimmed width only once the page is measured.
- **× on an upright A4 page** can still show twice when the picture at the bar-less size has gone. Holding that show would leave the pen's mapping ahead of the panel for a moment.
- **The bar laid over the page instead of above it** (no change of the page's size at all). It would hide the top 83 px of a page fitted by height: a title, with Trim margins on.

## What changed while it was built (2026-11-30)

Built task by task by GPT Sol and Gemini Neon agents, each task reviewed by the other; the counts on the tablet are in the findings log.

- **Task 2:** an awaited picture that is dropped (its page rotated, or left with new ink) still answers `onPictureReady`, unless the same picture has been asked for again, which then answers. A change of size to nothing forgets the wait too.
- **Task 3:** a waiting jump is forgotten in `pageMaybeTurned` (the page on show really changed), not in `pageArrived`, which also runs when the same page is laid out again.
- **Task 4:** `resizedStaysInsideThePage` checks the zoom and where the page's corner is; the box this plan first asked it to check is cut to the page and could not fail.
- **Task 5:** no picture of the page on show causes a show while any jump waits. × and Back close the bar once the pen and the fingers are up. A new search stops the one before it at once. A first show with no hit to show also waits for the page's picture at its new size.
- **Task 6:** the look for text reads every page of a file of 20 pages or fewer, otherwise 20 spread evenly from the first page to the last (this plan's first formula took the first 20 of a 39-page file). A page whose text can't be read is not taken for a blank one.

- **The final review** (the whole branch, by both models, each on its own) asked for one more round, all of it done:
  - the screen takes the pen at once when a search starts, as it did before Task 5, so a stroke begun as the find dialog closes is kept;
  - × or Back stops the search and a waiting jump at once, and the bar goes when the pen is up;
  - a quick step back onto the page on show redraws all of that page's marks, and that page keeps its marks while a jump to another page waits;
  - a waiting jump stays through a pause and goes on return; nothing of Find reaches the screen while the app is paused; any page turned by hand forgets a waiting jump;
  - Find's small update shows the whole page instead when strokes written in the last half second are not yet in the page's picture, and it leaves a held clean refresh alone;
  - a search that fails outright still ends, and a page that gave 100 hits marks the count with "+".
  Parked there, with the reason: the instant between a jump's last look at the pen and its page change, which every page change in the app shares (TODO.md).

## Decisions made by the planner, not the owner

- The two new lines of words: "Nothing found" and "Nothing found: this looks like a scan, with no text". Only 20 pages are looked at for text, so the second says "looks like".
- The waits: 300 ms for a page's picture, 200 ms for a search's first answer.
- The zoom is kept when only the page view's height changes; a turned tablet still fits the page.
- A page turned by hand while a jump waits cancels the jump.
