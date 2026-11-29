package com.fzizzle.epapernotes.library

import java.io.File

object IncomingPdf {
    const val STORAGE_DOCUMENTS = "com.android.externalstorage.documents"
    const val BOOX_FILES = "com.onyx.onyx.fileprovider"

    fun fileFor(
        scheme: String?, authority: String?, path: String?, documentId: String?,
        dataColumn: String?, volumes: List<Volume>,
    ): File? {
        val file = when {
            scheme == "file" -> path?.let(::File)
            scheme != "content" -> null
            authority == STORAGE_DOCUMENTS -> {
                val parts = documentId?.split(':', limit = 2) ?: return null
                if (parts.size != 2 || parts[1].startsWith('/')) return null
                val volume = volumes.find {
                    if (parts[0] == "primary") it.isPrimary else !it.isPrimary && it.directory.name == parts[0]
                } ?: return null
                File(volume.directory, parts[1])
            }
            // The Boox file manager's own links (its onyx_file_paths.xml): `/external/<path>`
            // under the tablet's storage, `/root/<whole path>` for anything else, such as the
            // card. Its other roots are its private folders, which Jot can't open in place.
            authority == BOOX_FILES -> when {
                path == null -> return null
                path.startsWith("/external/") ->
                    volumes.find { it.isPrimary }?.let { File(it.directory, path.removePrefix("/external/")) }
                path.startsWith("/root/") -> File(path.removePrefix("/root"))
                else -> null
            }
            else -> dataColumn?.let(::File)
        } ?: return null
        if (!file.isAbsolute || !file.name.endsWith(".pdf", ignoreCase = true)) return null
        if (file.path.split('/').any { it == "." || it == ".." }) return null
        return file.takeIf { Volumes.holding(volumes, it) != null }
    }

    fun inboxName(displayName: String?, taken: (String) -> Boolean): String {
        val clean = displayName.orEmpty().trim().ifEmpty { "Opened" }
            .replace('/', '_').replaceFirst(Regex("^\\."), "_")
        val name = if (clean.endsWith(".pdf", ignoreCase = true)) clean else "$clean.pdf"
        var candidate = name
        var number = 2
        while (taken(candidate)) {
            candidate = "${name.dropLast(4)} (${number++})${name.takeLast(4)}"
        }
        return candidate
    }
}
