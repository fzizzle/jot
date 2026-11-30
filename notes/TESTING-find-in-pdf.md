# Find in the open PDF

1. With the tablet idle, put scratch copies of a multi-page lecture deck, a cropped text PDF and an image-only scan in `/sdcard/Documents/jot-find-scratch`. From `notes`, install the debug app and test APK with `./gradlew :app:installDebug :app:installDebugAndroidTest`.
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
8. Search the image-only file and check for “Nothing found — scanned pages have no text”. On a long deck, time the interval from tapping Find to the final count and check that writing still works during the scan.
9. Record the test results, the raw no-hit value from logcat, rotated and cropped alignment, same-page GU and cross-page REGAL behaviour, and the deck size and search time in [the findings log](../docs/superpowers/findings-log.md).
10. Restore the release app with `./gradlew :app:installRelease` and remove the scratch folder `/sdcard/Documents/jot-find-scratch`.
