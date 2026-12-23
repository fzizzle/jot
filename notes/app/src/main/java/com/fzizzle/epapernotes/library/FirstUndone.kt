package com.fzizzle.epapernotes.library

/**
 * The first item of a list that isn't [done], asked again after each one is dealt with. It
 * carries on from where it got to, so a whole folder costs one look through it, not one for
 * every item. An item passed over is not looked at again until [again], so call that whenever
 * something stops being done. Not thread-safe: its owner locks.
 */
internal class FirstUndone<T>(private val done: (T) -> Boolean) {
    private var items: List<T> = emptyList()
    private var next = 0

    /** From the top of [items], unless it's the very list already in hand. */
    fun show(items: List<T>) {
        if (items === this.items) return
        this.items = items
        next = 0
    }

    /** Looks from the top again: some items may no longer be done. */
    fun again() {
        next = 0
    }

    fun first(): T? {
        while (next < items.size) {
            val item = items[next]
            if (!done(item)) return item
            next++
        }
        return null
    }
}
