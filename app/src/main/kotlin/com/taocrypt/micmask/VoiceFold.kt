package com.taocrypt.micmask

/**
 * Collapse when there are too many local voices (pure logic, easy to unit test).
 *
 * Threshold: fold only when there are more than [FOLD_ABOVE] = 8, showing the first [SHOW] = 6 plus "expand all".
 * - One voice card is about 72 dp (including spacing); one phone screen holds about 6 after the top status card and the "Local voices" heading;
 *   more would push "Import model" and "Model repository" below the first screen, so folding keeps 6.
 * - At 7-8 voices there are only 1-2 extra cards, and folding would just cost an extra tap, so fold from 9 and hide at least 3.
 * - If the selected voice ranks after the first 6, swap it into position 6 and show it together (actual order unchanged), so the current voice is always visible.
 * - Pinned voices are already at the front, so they are naturally in the visible range.
 */
object VoiceFold {
    const val FOLD_ABOVE = 8
    const val SHOW = 6

    fun folds(total: Int): Boolean = total > FOLD_ABOVE

    /** Voices to show when folded (same order as [all]); returns [all] when not folded / expanded */
    fun <T> visible(all: List<T>, selected: T?, expanded: Boolean): List<T> {
        if (expanded || !folds(all.size)) return all
        val head = all.take(SHOW)
        if (selected == null || selected in head || selected !in all) return head
        return all.take(SHOW - 1) + selected
    }

    /**
     * Drag reorder: (old position, new position) in the displayed list -> (old position, new position) in the full list; the displayed list is a subsequence of the full list.
     * Dragging down onto the cell of the "injected selected voice" lands at the position of the visible voice just before it (won't jump to a much later actual position).
     */
    fun <T> fullMove(all: List<T>, shown: List<T>, from: Int, to: Int): Pair<Int, Int> {
        val f = shown.getOrNull(from)?.let { all.indexOf(it) } ?: return -1 to -1
        var t = shown.getOrNull(to)?.let { all.indexOf(it) } ?: return -1 to -1
        val injected = shown.size >= 2 && to == shown.lastIndex && all.indexOf(shown.last()) != shown.lastIndex
        if (injected && to > from) t = all.indexOf(shown[to - 1])
        return f to t
    }
}
