package com.vanipy.unggah

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.eclipse.jgit.errors.TransportException

/**
 * What the screen says when a push fails, built from the exception rather than from a live push.
 *
 * The message walks the cause chain and adds the hint that fits: an authentication refusal from
 * GitHub over SSH gets the "add the key" line, any other transport failure gets the checklist, and
 * anything else gets nothing. A chain longer than six links is cut rather than followed.
 */
class FormatErrorTest {

    private fun format(e: Throwable): String = GitHubPushActivity.formatError(e)

    @Test
    fun `a failure with no message is named by its class`() {
        assertEquals("IllegalStateException", format(IllegalStateException()))
    }

    @Test
    fun `the cause chain is joined in order`() {
        val inner = IllegalArgumentException("the inner reason")
        val outer = RuntimeException("the outer reason", inner)

        assertEquals("RuntimeException: the outer reason → IllegalArgumentException: the inner reason", format(outer))
    }

    @Test
    fun `the same line twice is said once`() {
        val inner = RuntimeException("same")
        val outer = RuntimeException("same", inner)

        assertEquals("RuntimeException: same", format(outer))
    }

    @Test
    fun `a chain longer than six links is cut`() {
        var e: Throwable = IllegalStateException("sixth")
        repeat(6) { i -> e = RuntimeException("link $i", e) }

        val text = format(e)

        assertTrue("the walk stops: $text", !text.contains("sixth"))
        assertTrue("and the first links are there: $text", text.contains("link 5"))
    }

    @Test
    fun `an authentication refusal says how to fix it`() {
        val text = format(TransportException("Auth fail for methods 'publickey'"))

        assertTrue("the fix is named: $text", text.contains("Settings → SSH keys"))
    }

    @Test
    fun `any other transport failure gets the checklist`() {
        val text = format(TransportException("connection reset"))

        assertTrue("the checklist is named: $text", text.contains("check: SSH key added to GitHub"))
    }

    @Test
    fun `a failure that is not the transport's gets no hint`() {
        assertEquals("IllegalStateException: nope", format(IllegalStateException("nope")))
    }
}
