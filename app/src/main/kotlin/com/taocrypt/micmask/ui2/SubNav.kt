package com.taocrypt.micmask.ui2

/**
 * uiround3: pure logic for the secondary-page back stack (V2App stores a List<String> with rememberSaveable; top = current secondary page, empty = home).
 * - [push]: push when opening a page; no change if already on top; if the page is already in the stack (e.g. About → Logs → … then back via About's entry) unwind to that level instead of creating a loop.
 * - [pop]: pop the top and return to the page that opened it; empty stack = home.
 * Both the top-left back button and system back (gesture / back key) go through pop, so the destination is consistent.
 */
object SubNav {
    /** Defensive cap: normal use reaches at most two or three levels */
    const val MAX_DEPTH = 16

    fun push(stack: List<String>, page: String): List<String> {
        if (stack.lastOrNull() == page) return stack
        val i = stack.indexOf(page)
        if (i >= 0) return stack.subList(0, i + 1).toList()
        val next = stack + page
        return if (next.size > MAX_DEPTH) next.takeLast(MAX_DEPTH) else next
    }

    fun pop(stack: List<String>): List<String> = if (stack.isEmpty()) stack else stack.dropLast(1)
}
