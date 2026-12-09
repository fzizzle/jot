package com.fzizzle.epapernotes.ui

import android.view.View
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode

/**
 * How a view's new look goes onto the e-ink panel. With [PenInput], the only place in the app
 * that speaks to the Onyx SDK.
 */
object PanelRefresh {
    fun area(view: View, rect: android.graphics.Rect) {
        EpdController.invalidate(view, rect.left, rect.top, rect.right, rect.bottom, UpdateMode.GU)
    }

    /**
     * REGAL: little flash, no ghost left. The owner's choice (2026-11-10, over GC and GU) for a
     * page shown anew and for the refresh after a zoom, and (2026-11-13) for the library's grid
     * when a folder or its thumbnails come on. Left to itself the panel gives a view GC, a hard
     * flash of the whole screen.
     */
    fun gentle(view: View) {
        EpdController.invalidate(view, UpdateMode.REGAL)
    }

    /**
     * A small update of [view] alone, for a line of text that changed (the search's note line):
     * no flash, and nothing else on the panel is touched.
     */
    fun line(view: View) {
        EpdController.invalidate(view, UpdateMode.GU)
    }
}
