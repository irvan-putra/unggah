package com.vanipy.unggah

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The debug log: one line per entry, capped at 200 KB by dropping the oldest bytes.
 *
 * Robolectric is here for Context and android.util.Log. The file itself is real, in the app's own
 * private storage, because the cap and the clear are about what is actually on disk.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppLogTest {
    private lateinit var context: Context

    private fun logFile() = File(context.filesDir, "irvan_trae_log.txt")

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        AppLog.clear(context)
    }

    @Test
    fun `a fresh install has no log`() {
        assertEquals("", AppLog.readAll(context))
    }

    @Test
    fun `an appended line is what is read back`() {
        AppLog.append(context, "Push", "starting")

        val log = AppLog.readAll(context)
        assertTrue(log, log.contains("Push: starting"))
        assertTrue(log, log.endsWith("\n"))
        assertTrue(log, log.startsWith("["))
    }

    @Test
    fun `entries keep their order`() {
        AppLog.append(context, "Push", "one")
        AppLog.append(context, "Push", "two")

        val log = AppLog.readAll(context)
        assertTrue(log.indexOf("one") < log.indexOf("two"))
    }

    @Test
    fun `an exception is written with its stack`() {
        AppLog.appendException(context, "Push", "failed", IllegalStateException("boom"))

        val log = AppLog.readAll(context)
        assertTrue(log, log.contains("Push: failed"))
        assertTrue(log, log.contains("IllegalStateException: boom"))
    }

    @Test
    fun `clearing removes the file`() {
        AppLog.append(context, "Push", "one")

        AppLog.clear(context)

        assertFalse(logFile().exists())
        assertEquals("", AppLog.readAll(context))
    }

    @Test
    fun `clearing a log that was never written is harmless`() {
        AppLog.clear(context)

        assertFalse(logFile().exists())
    }

    @Test
    fun `a log past the cap keeps only the newest bytes`() {
        val chunk = "x".repeat(1024)
        repeat(220) { AppLog.append(context, "Push", chunk) }

        val bytes = logFile().length()
        assertTrue("length $bytes", bytes <= 200_000)
        assertTrue("length $bytes", bytes > 150_000)
    }

    @Test
    fun `a log that cannot be written is swallowed rather than thrown`() {
        // Something in the log's place that is not a file: the append has to give up quietly.
        File(context.filesDir, "irvan_trae_log.txt").mkdirs()

        AppLog.append(context, "Push", "one")

        assertEquals("", AppLog.readAll(context))
    }
}
