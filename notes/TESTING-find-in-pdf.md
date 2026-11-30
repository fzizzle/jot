# Find in the open PDF

1. With the tablet idle, put scratch copies of a multi-page lecture deck, a cropped text PDF, an upright A4 text PDF and an image-only scan in `/sdcard/Documents/jot-find-scratch`. From `notes`, install the debug app and test APK with `./gradlew :app:installDebug :app:installDebugAndroidTest`.
2. Run the search tests, then the instrumentation suite. Capture `adb logcat -s Notes` during the tests and manual checks.

   ```sh
   adb shell am instrument -w -e class com.fzizzle.epapernotes.pdf.PdfFileSearchTest com.fzizzle.epapernotes.test/androidx.test.runner.AndroidJUnitRunner
   adb shell am instrument -w -e notPackage com.fzizzle.epapernotes.check com.fzizzle.epapernotes.test/androidx.test.runner.AndroidJUnitRunner
   ```

3. Start partway through the lecture deck. Check that the magnifier sits beside ← on the strip, the tools are still centred and the file name still shows its end, upright and sideways. Tap the magnifier, type a recurring word and tap **Find**. Check the first outlined hit is on or after the starting page if that part contains a match. Its position in the final count includes earlier pages. The bar should show the query, the count, ‹, › and ×.
4. Step between two hits on one page. Look for a clean change of outline and count without a full-page flash. Step across pages and check for one clean REGAL refresh. Turn a page manually, then use ‹ or › again.
5. Tap the query and use keyboard Search to find a phrase split over two lines. Both lines should share one position in the count. Check that Cancel preserves the current search.
6. Rotate a page and search again. Try the cropped file with Trim margins on and off. Check the outline against the letters. At 3× zoom, step to a hit outside the view on the same page. Check that the view moves to the hit and the text sharpens.
7. Write a stroke below the bar, tap ×, then reopen the file. The stroke should remain and the search marks should be gone. Search again and press Back once. The document should stay open with the bar closed.
8. With the bar closed, search for a hit on a later page. Check that the bar, the page and the first outline appear in one clean update. Tap › to a hit on another page and check that the page appears in one update, without a blank page first.
9. Open an upright A4 text PDF fitted by height. With the bar closed, search first for a hit on the page on show, then close the bar and search for a hit on another page. Check for one clean update on each search.
10. Zoom in and pick a spot on the page. Search for a hit already visible there, then tap ×. Check that opening and closing the bar keeps the zoom and your place. Note whether the first hit took one update or whether a second update brought in the sharp text.
11. Search for a word that is absent from the text PDF and check for “Nothing found”. Search the image-only file and check for “Nothing found: this looks like a scan, with no text”. On a long deck, time the interval from tapping Find to the final count and check that writing still works during the search.
12. Tap › to jump to a hit on another page and start a stroke while the jump is waiting for the page's picture. Check that the page changes only after you lift the pen. Go back and check that the stroke stayed on the page where you wrote it.
13. Tap › twice quickly. Check that the page and the count both match the hit reached by the second tap.
14. With the bar open, start a stroke and tap × before lifting the pen. Check that the bar stays open until the pen is up and your fingers are off the screen. Open the bar again and repeat with Back. The document should stay open.
15. Tap **Find** and start a stroke at once, as the dialog closes. Check that the stroke is kept and that the first hit shows after the pen lifts.
16. Write a stroke, then within half a second tap › to a hit on the same page. Check that the stroke stays on the screen.
17. Tap › to a hit on another page, start a stroke before the page changes, and tap × with the pen still down. Check that the bar closes after the pen lifts and that the page does not change.
18. Tap › to a hit on another page and put the tablet to sleep at once. Wake it and check that the page and the count agree.
19. Record the test results, rotated and cropped alignment, same-page GU and cross-page REGAL behaviour, and the deck size and search time in [the findings log](../docs/superpowers/findings-log.md).
20. Restore the release app with `./gradlew :app:installRelease` and remove the scratch folder `/sdcard/Documents/jot-find-scratch`.
