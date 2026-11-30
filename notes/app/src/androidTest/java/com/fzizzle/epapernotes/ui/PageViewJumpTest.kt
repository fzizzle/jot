package com.fzizzle.epapernotes.ui

import android.graphics.Bitmap
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.fzizzle.epapernotes.geometry.Affine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PageViewJumpTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Harness(
        val view: PageView,
        val requests: MutableList<Pair<Int, Int>>,
        val ready: MutableList<Int>,
    )

    private fun newHarness(): Harness {
        val view = PageView(instrumentation.targetContext)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1860, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2300, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1860, 2300)
        val requests = mutableListOf<Pair<Int, Int>>()
        val ready = mutableListOf<Int>()
        view.requestRender = { page, width -> requests += page to width }
        view.onPictureReady = { ready += it }
        view.setPages(
            pageSizes = List(3) { SizePt(612f, 792f) },
            pdfToDisplay = List(3) { Affine.IDENTITY },
            startPage = 0,
        )
        return Harness(view, requests, ready)
    }

    private fun tinyBitmap() = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

    @Test fun aPageWithoutAPictureIsAskedForAndAnswers() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            assertEquals(1, h.requests.size)
            assertEquals(2, h.requests.single().first)
            assertEquals(0, h.view.viewport?.page)

            val thatWidth = h.requests.single().second
            var readyInsideCallback = false
            h.view.onPictureReady = { page ->
                h.ready += page
                readyInsideCallback = h.view.readyFor(page)
            }
            h.view.pageRendered(2, thatWidth, tinyBitmap())
            assertEquals(listOf(2), h.ready)
            assertTrue(readyInsideCallback)
            h.view.release()
        }
    }

    @Test fun aGoodPictureIsNotAskedForAgain() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            val thatWidth = h.requests.single().second
            h.view.pageRendered(2, thatWidth, tinyBitmap())
            assertEquals(listOf(2), h.ready)

            assertTrue(h.view.readyFor(2))
            assertEquals(1, h.requests.size)
            assertEquals(listOf(2), h.ready)
            h.view.release()
        }
    }

    @Test fun aFailedPictureStillAnswers() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            val thatWidth = h.requests.single().second
            h.view.renderFailed(2, thatWidth)
            assertEquals(listOf(2), h.ready)
            h.view.release()
        }
    }

    @Test fun aPictureNobodyAwaitedDoesNotAnswer() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            h.view.pageRendered(1, 500, tinyBitmap())
            assertTrue(h.ready.isEmpty())
            h.view.release()
        }
    }

    @Test fun aStalePictureForAnotherPageStillAnswers() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            val thatWidth = h.requests.single().second
            h.view.pageChanged(2)
            val staleBitmap = tinyBitmap()
            h.view.pageRendered(2, thatWidth, staleBitmap)
            assertTrue(staleBitmap.isRecycled)
            assertEquals(listOf(2), h.ready)
            h.view.release()
        }
    }

    /** A page rotated (or left with new ink) while its picture is awaited: that picture is thrown away when it comes, and the jump is still told. */
    @Test fun aPictureDroppedWhileAwaitedStillAnswers() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            val thatWidth = h.requests.single().second
            h.view.pageRotated(2)
            val dropped = tinyBitmap()
            h.view.pageRendered(2, thatWidth, dropped)
            assertTrue(dropped.isRecycled)
            assertEquals(listOf(2), h.ready)
            h.view.release()

            val failed = newHarness()
            assertFalse(failed.view.readyFor(2))
            val failedWidth = failed.requests.single().second
            failed.view.pageRotated(2)
            failed.view.renderFailed(2, failedWidth)
            assertEquals(listOf(2), failed.ready)
            failed.view.release()
        }
    }

    /**
     * The contrast changes while a picture is awaited, and the jump asks again: the old picture,
     * thrown away when it comes (or fails), must not answer for the new one.
     */
    @Test fun aDroppedReplyDoesNotAnswerForAPictureAskedForAgain() {
        instrumentation.runOnMainSync {
            for (oldOneFails in listOf(false, true)) {
                val h = newHarness()
                assertFalse(h.view.readyFor(2))
                val thatWidth = h.requests.single().second
                h.view.dropAllRenderings()
                assertFalse(h.view.readyFor(2))
                assertEquals(2, h.requests.count { it == 2 to thatWidth })

                if (oldOneFails) {
                    h.view.renderFailed(2, thatWidth)
                } else {
                    val old = tinyBitmap()
                    h.view.pageRendered(2, thatWidth, old)
                    assertTrue(old.isRecycled)
                }
                assertTrue(h.ready.isEmpty())

                h.view.pageRendered(2, thatWidth, tinyBitmap())
                assertEquals(listOf(2), h.ready)
                assertTrue(h.view.readyFor(2))
                h.view.release()
            }
        }
    }

    @Test fun aStaleHeldPictureIsAskedForAgain() {
        instrumentation.runOnMainSync {
            val h = newHarness()
            assertFalse(h.view.readyFor(2))
            val thatWidth = h.requests.single().second
            h.view.pageRendered(2, thatWidth, tinyBitmap())
            assertTrue(h.view.readyFor(2))

            h.view.pageChanged(2)
            assertFalse(h.view.readyFor(2))
            assertEquals(2, h.requests.size)
            assertEquals(2 to thatWidth, h.requests.last())
            h.view.release()
        }
    }

    @Test fun awaitedPicturesAreForgottenWhenLaidOutResizedDroppedOrReleased() {
        instrumentation.runOnMainSync {
            // setPages
            val h1 = newHarness()
            assertFalse(h1.view.readyFor(2))
            val w1 = h1.requests.single().second
            h1.view.setPages(List(3) { SizePt(612f, 792f) }, List(3) { Affine.IDENTITY }, startPage = 0)
            h1.view.pageRendered(2, w1, tinyBitmap())
            assertTrue(h1.ready.isEmpty())
            h1.view.release()

            // onSizeChanged
            val h2 = newHarness()
            assertFalse(h2.view.readyFor(2))
            val w2 = h2.requests.single().second
            h2.view.layout(0, 0, 2300, 1860)
            h2.view.pageRendered(2, w2, tinyBitmap())
            assertTrue(h2.ready.isEmpty())
            h2.view.release()

            // onSizeChanged, to no size
            val h2b = newHarness()
            assertFalse(h2b.view.readyFor(2))
            val w2b = h2b.requests.single().second
            h2b.view.layout(0, 0, 0, 0)
            h2b.view.pageRendered(2, w2b, tinyBitmap())
            assertTrue(h2b.ready.isEmpty())
            h2b.view.release()

            // dropAllRenderings
            val h3 = newHarness()
            assertFalse(h3.view.readyFor(2))
            val w3 = h3.requests.single().second
            h3.view.dropAllRenderings()
            h3.view.pageRendered(2, w3, tinyBitmap())
            assertTrue(h3.ready.isEmpty())
            h3.view.release()

            // release
            val h4 = newHarness()
            assertFalse(h4.view.readyFor(2))
            val w4 = h4.requests.single().second
            h4.view.release()
            h4.view.pageRendered(2, w4, tinyBitmap())
            h4.view.renderFailed(2, w4)
            assertTrue(h4.ready.isEmpty())
        }
    }

    @Test fun readyForIsTrueWithNoViewport() {
        instrumentation.runOnMainSync {
            val view = PageView(instrumentation.targetContext)
            val requests = mutableListOf<Pair<Int, Int>>()
            view.requestRender = { page, width -> requests += page to width }
            assertTrue(view.readyFor(0))
            assertTrue(requests.isEmpty())
            view.release()
        }
    }
}
