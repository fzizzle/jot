package com.fzizzle.epapernotes

import android.app.Application
import com.fzizzle.epapernotes.library.ThumbnailCache
import java.io.File
import org.lsposed.hiddenapibypass.HiddenApiBypass

class NotesApp : Application() {
    // A loader finishing after activity recreation must share the new loader's disk index
    // and write lock. This cache holds only file metadata and never any views or bitmaps.
    val thumbnailCache by lazy { ThumbnailCache(File(cacheDir, "thumbnails")) }

    override fun onCreate() {
        super.onCreate()
        // Onyx's pen SDK reaches Android APIs that are normally hidden from apps. Its own demo
        // apps lift the restriction like this, and fast-ink doesn't work without it.
        HiddenApiBypass.addHiddenApiExemptions("")
    }
}
