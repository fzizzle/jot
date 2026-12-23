package com.fzizzle.epapernotes.pdf

/** Document-worker only. Evicted images can be read again from the PDF. */
internal class PngCache(private val maxBytes: Int) {
    private val entries = LinkedHashMap<Int, ByteArray>(16, 0.75f, true)
    private var bytes = 0

    operator fun get(number: Int): ByteArray? = entries[number]

    fun remove(number: Int) {
        bytes -= entries.remove(number)?.size ?: 0
    }

    operator fun set(number: Int, png: ByteArray) {
        remove(number)
        if (png.size > maxBytes) return
        val oldest = entries.values.iterator()
        while (bytes > maxBytes - png.size) {
            bytes -= oldest.next().size
            oldest.remove()
        }
        entries[number] = png
        bytes += png.size
    }
}
