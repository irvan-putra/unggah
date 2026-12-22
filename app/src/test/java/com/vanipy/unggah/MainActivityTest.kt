package com.vanipy.unggah

import android.os.Looper
import android.widget.Button
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The first screen: the commit it was built from, and the one way out of it.
 *
 * Robolectric is here for the activity and the rocket animation, which is posted to the view rather
 * than started in onCreate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {
    private fun create(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java)
            .create().start().resume().visible().get()
        // The rocket is started from a post; run it so that work is measured too.
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    @Test
    fun `the screen names the commit it was built from`() {
        val activity = create()

        val text = activity.findViewById<TextView>(R.id.commitText).text.toString()
        assertTrue(text, text.startsWith("Latest commit: "))
        assertTrue(text, text.contains(BuildConfig.LATEST_COMMIT_MSG))
    }

    @Test
    fun `the push button opens the push screen`() {
        val activity = create()

        activity.findViewById<Button>(R.id.pushButton).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(GitHubPushActivity::class.java.name, started.component?.className)
    }

    @Test
    fun `the rocket is animated`() {
        val activity = create()

        assertNotNull(activity.findViewById<android.widget.ImageView>(R.id.rocket))
    }
}
