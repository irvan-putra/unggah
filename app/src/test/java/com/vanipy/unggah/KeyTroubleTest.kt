package com.vanipy.unggah

import android.content.Context
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import org.junit.After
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
import java.io.File

/**
 * The key on the phone when the files under it are not what the app expects.
 *
 * The app keeps its key in three files in `files/ssh`. Two things can go wrong on a real phone that
 * the happy path never shows: the directory cannot be written (no space, a locked profile), and the
 * public key is there but cannot be read. Both are reported rather than thrown at the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyTroubleTest {
    private lateinit var context: Context
    private lateinit var sshDir: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        sshDir = File(context.filesDir, "ssh")
        sshDir.deleteRecursively()
    }

    @After
    fun unlock() {
        sshDir.setWritable(true, true)
    }

    private fun create(): GitHubPushActivity {
        val activity = Robolectric.buildActivity(GitHubPushActivity::class.java)
            .create().start().resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun GitHubPushActivity.status() = findViewById<TextView>(R.id.statusText).text.toString()

    private fun awaitStatus(activity: GitHubPushActivity, part: String) {
        val deadline = System.currentTimeMillis() + 10000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.status().contains(part)) return
            Thread.sleep(10)
        }
        fail("Status was: " + activity.status() + " | log: " + AppLog.readAll(context).takeLast(800))
    }

    @Test
    fun `a key that cannot be written says so instead of showing nothing`() {
        // The directory is there and cannot be written, which is what a full or locked profile
        // looks like to the app.
        sshDir.mkdirs()
        assertTrue("the test can take the directory away", sshDir.setWritable(false, true))
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "Key generation failed:")
        assertTrue(
            "and the failure is in the log too",
            AppLog.readAll(context).contains("Key generation failed")
        )
    }

    @Test
    fun `a public key that cannot be read leaves nothing to copy`() {
        // Both key files exist, but the public one is a directory: it exists and cannot be read.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private")
        File(sshDir, "id_key.pub").mkdirs()
        val activity = create()

        activity.findViewById<Button>(R.id.copyKeyButton).performClick()

        assertEquals(
            "the screen says there is no key rather than crashing",
            "No public key yet. Generate SSH key first.",
            activity.status()
        )
    }
}
