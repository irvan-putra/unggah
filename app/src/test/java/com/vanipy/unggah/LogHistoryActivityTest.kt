package com.vanipy.unggah

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The log screen: what it shows, what it copies, and what clearing it does.
 *
 * The read happens on Dispatchers.IO, so each check runs the main looper until the text settles
 * rather than assuming the coroutine finished.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LogHistoryActivityTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        AppLog.clear(context)
    }

    private fun create(): LogHistoryActivity {
        val activity = Robolectric.buildActivity(LogHistoryActivity::class.java)
            .create().start().resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun awaitText(view: TextView, expected: String) {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (view.text.toString() == expected) return
            Thread.sleep(5)
        }
        fail("Text was: " + view.text)
    }

    @Test
    fun `a device with no logs says so`() {
        val activity = create()

        awaitText(activity.findViewById(R.id.logText), "(no logs yet)")
    }

    @Test
    fun `the log that was written is what the screen shows`() {
        AppLog.append(context, "Push", "hello")

        val activity = create()

        val view = activity.findViewById<TextView>(R.id.logText)
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && !view.text.contains("Push: hello")) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(view.text.toString(), view.text.contains("Push: hello"))
    }

    @Test
    fun `copy puts the log on the clipboard`() {
        AppLog.append(context, "Push", "hello")
        val activity = create()
        val view = activity.findViewById<TextView>(R.id.logText)
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && view.text.isBlank()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }

        activity.findViewById<Button>(R.id.copyAllButton).performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertTrue(clipboard.primaryClip?.getItemAt(0)?.text.toString().contains("Push: hello"))
    }

    @Test
    fun `clear empties the log and the screen`() {
        AppLog.append(context, "Push", "hello")
        val activity = create()

        activity.findViewById<Button>(R.id.clearButton).performClick()

        val view = activity.findViewById<TextView>(R.id.logText)
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline && view.text.toString() != "(no logs yet)") {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals("(no logs yet)", view.text.toString())
        assertEquals("", AppLog.readAll(context))
    }
}
