package com.fzizzle.epapernotes.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import com.fzizzle.epapernotes.library.IncomingPdf
import com.fzizzle.epapernotes.storage.SafeSave
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

class OpenFromOutsideActivity : Activity() {
    private val prefs by lazy { LibraryPrefs(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: return finish()
        if (intent.action != Intent.ACTION_VIEW || uri.scheme !in listOf("content", "file")) return finish()
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            Log.d("Jot", "Incoming PDF scheme=${uri.scheme} authority=${uri.authority} path=${uri.path}")
        }
        val root = prefs.root
        if (!Environment.isExternalStorageManager() || root == null) {
            toast("Set Jot up first, then open the PDF again.")
            startActivity(Intent(this, LibraryActivity::class.java))
            return finish()
        }

        onDisk({
            val volumes = StorageVolumes.mounted(this)
            val id = if (uri.authority == IncomingPdf.STORAGE_DOCUMENTS && DocumentsContract.isDocumentUri(this, uri)) {
                DocumentsContract.getDocumentId(uri)
            } else null
            // Only MediaStore can speak for a file's path. Other providers supply the bytes.
            val data = if (uri.authority == MediaStore.AUTHORITY && uri.scheme == "content") {
                column(uri, MediaStore.MediaColumns.DATA)
            } else null
            val file = IncomingPdf.fileFor(uri.scheme, uri.authority, uri.path, id, data, volumes)
            file?.takeIf { it.isFile && it.canonicalFile == it }
        }) { file ->
            when {
                file != null -> open(file)
                uri.scheme == "content" -> askToCopy(uri, root)
                else -> failed()
            }
        }
    }

    private fun column(uri: Uri, name: String): String? = try {
        contentResolver.query(uri, arrayOf(name), null, null, null)?.use { cursor ->
            val index = cursor.getColumnIndex(name)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    } catch (_: RuntimeException) {
        // Some providers only support opening the stream.
        null
    }

    private fun askToCopy(uri: Uri, root: File) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Light_Dialog_Alert)
            .setMessage("Save a copy into your library and open it?")
            .setPositiveButton("Save and open") { _, _ -> onDisk({ copy(uri, root) }, ::open) }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun copy(uri: Uri, root: File): File {
        val inbox = File(root, "Inbox")
        if (!root.isDirectory || inbox.canonicalFile != inbox) throw IOException("Inbox is unavailable")
        val madeInbox = inbox.mkdir()
        if (!madeInbox && !inbox.isDirectory) throw IOException("Inbox is unavailable")
        try {
            return saveCopy(uri, inbox)
        } catch (e: Exception) {
            // Remove the folder we just made if it is still empty.
            if (madeInbox) inbox.delete()
            throw e
        }
    }

    private fun saveCopy(uri: Uri, inbox: File): File {
        val name = IncomingPdf.inboxName(column(uri, OpenableColumns.DISPLAY_NAME)) { File(inbox, it).exists() }
        val target = File(inbox, name)
        SafeSave.createNew(target) { temp ->
            // The read grant belongs to this activity. Keep it alive until the copy is on disk.
            val source = contentResolver.openInputStream(uri) ?: throw IOException("Missing attachment")
            source.buffered().use { input ->
                input.mark(1024)
                val header = ByteArray(1024)
                var count = 0
                while (count < header.size) {
                    val read = input.read(header, count, header.size - count)
                    if (read <= 0) break
                    count += read
                }
                if (!String(header, 0, count, Charsets.ISO_8859_1).contains("%PDF-")) throw IOException("Missing PDF header")
                input.reset()
                temp.outputStream().use { input.copyTo(it) }
            }
        }
        return target
    }

    private fun <T> onDisk(work: () -> T, ready: (T) -> Unit) {
        disk.execute {
            try {
                val result = work()
                runOnUiThread { if (!isFinishing && !isDestroyed) ready(result) }
            } catch (_: Exception) {
                runOnUiThread { if (!isFinishing && !isDestroyed) failed() }
            }
        }
    }

    private fun open(file: File) {
        openForWriting(prefs, file)
        finish()
    }

    private fun failed() {
        toast("Couldn't open this PDF.")
        finish()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        // Two attachments with the same name must take turns choosing a free name and saving.
        private val disk = Executors.newSingleThreadExecutor()
    }
}
