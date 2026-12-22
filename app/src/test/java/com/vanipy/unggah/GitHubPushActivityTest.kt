package com.vanipy.unggah

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import com.google.android.material.textfield.TextInputEditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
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
 * The push screen, short of the push itself: what it remembers, what it refuses, and the buttons
 * that never touch the network.
 *
 * The push, the export and the import are their own tests; this covers the screen a user meets
 * before any of them run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubPushActivityTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        context.filesDir.resolve("ssh").deleteRecursively()
    }

    private fun create(): org.robolectric.android.controller.ActivityController<GitHubPushActivity> {
        val controller = Robolectric.buildActivity(GitHubPushActivity::class.java)
            .create().start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun GitHubPushActivity.status() = findViewById<TextView>(R.id.statusText).text.toString()
    private fun GitHubPushActivity.owner() = findViewById<TextInputEditText>(R.id.ownerInput)
    private fun GitHubPushActivity.repo() = findViewById<TextInputEditText>(R.id.repoInput)
    private fun GitHubPushActivity.branch() = findViewById<TextInputEditText>(R.id.branchInput)
    private fun GitHubPushActivity.message() = findViewById<TextInputEditText>(R.id.messageInput)

    private fun awaitStatus(activity: GitHubPushActivity, part: String) {
        val deadline = System.currentTimeMillis() + 10000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.status().contains(part)) return
            Thread.sleep(10)
        }
        fail("Status was: " + activity.status())
    }

    @Test
    fun `the screen starts with the defaults when nothing was saved`() {
        val activity = create().get()

        assertEquals("", activity.owner().text.toString())
        assertEquals("", activity.repo().text.toString())
        assertEquals("main", activity.branch().text.toString())
        assertEquals("Upload project zip from Android", activity.message().text.toString())
        assertEquals("(public key will appear here)", activity.findViewById<TextView>(R.id.publicKeyText).text.toString())
        assertEquals("(no file selected)", activity.findViewById<TextView>(R.id.selectedFile).text.toString())
    }

    @Test
    fun `the screen starts with what was saved`() {
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit()
            .putString("owner", "irvan-putra").putString("repo", "unggah")
            .putString("branch", "dev").putString("message", "from prefs").commit()

        val activity = create().get()

        assertEquals("irvan-putra", activity.owner().text.toString())
        assertEquals("unggah", activity.repo().text.toString())
        assertEquals("dev", activity.branch().text.toString())
        assertEquals("from prefs", activity.message().text.toString())
    }

    @Test
    fun `what is typed is saved when the screen pauses`() {
        val controller = create()
        val activity = controller.get()
        activity.owner().setText("someone")
        activity.repo().setText("a-repo")
        activity.branch().setText("")
        activity.message().setText("")

        controller.pause()

        val prefs = context.getSharedPreferences("github_push", Context.MODE_PRIVATE)
        assertEquals("someone", prefs.getString("owner", null))
        assertEquals("a-repo", prefs.getString("repo", null))
        assertEquals("main", prefs.getString("branch", null))
        assertEquals("Upload project zip from Android", prefs.getString("message", null))
    }

    @Test
    fun `a push with no owner or repo is refused`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.pushButton).performClick()

        assertEquals("Missing owner/repo.", activity.status())
    }

    @Test
    fun `a push with no zip asks for one`() {
        val activity = create().get()
        activity.owner().setText("someone")
        activity.repo().setText("a-repo")

        activity.findViewById<Button>(R.id.pushButton).performClick()

        assertEquals("Pick a ZIP file first.", activity.status())
    }

    @Test
    fun `a push with no key asks for one`() {
        val activity = create().get()
        activity.owner().setText("someone")
        activity.repo().setText("a-repo")
        setSelectedZip(activity, "content://picked/file.zip")

        activity.findViewById<Button>(R.id.pushButton).performClick()

        assertEquals("Generate SSH key first.", activity.status())
    }

    @Test
    fun `generating a key shows it and enables copying`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "SSH key ready")
        val publicKey = activity.findViewById<TextView>(R.id.publicKeyText).text.toString()
        assertTrue(publicKey, publicKey.startsWith("ssh-rsa"))
        assertTrue(activity.findViewById<Button>(R.id.copyKeyButton).isEnabled)
        assertTrue(AppLog.readAll(context).contains("Generated SSH key"))
    }

    @Test
    fun `a generated key is still there on the next visit`() {
        val first = create().get()
        first.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(first, "SSH key ready")
        first.finish()

        val second = create().get()

        val publicKey = second.findViewById<TextView>(R.id.publicKeyText).text.toString()
        assertTrue(publicKey, publicKey.startsWith("ssh-rsa"))
        assertTrue(second.findViewById<Button>(R.id.copyKeyButton).isEnabled)
    }

    @Test
    fun `the public key can be copied once it exists`() {
        val activity = create().get()
        activity.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(activity, "SSH key ready")

        activity.findViewById<Button>(R.id.copyKeyButton).performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text.toString()
        assertTrue(copied, copied.startsWith("ssh-rsa"))
        assertEquals("Public key copied.", activity.status())
    }

    @Test
    fun `copying with no key says to generate one first`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.copyKeyButton).performClick()

        assertEquals("No public key yet. Generate SSH key first.", activity.status())
    }

    @Test
    fun `the log can be copied`() {
        AppLog.append(context, "GitHubPush", "a line")
        val activity = create().get()

        activity.findViewById<Button>(R.id.copyLogButton).performClick()

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertTrue(clipboard.primaryClip?.getItemAt(0)?.text.toString().contains("a line"))
        assertEquals("Log copied.", activity.status())
    }

    @Test
    fun `the history screen opens from here`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.viewHistoryButton).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(LogHistoryActivity::class.java.name, started.component?.className)
    }

    @Test
    fun `the shipped remote address is github over ssh`() {
        assertEquals(
            "git@github.com:irvan-putra/unggah.git",
            GitHubPushActivity.githubRemoteUrl("irvan-putra", "unggah")
        )
    }

    @Test
    fun `opening on github needs a repo as well as an owner`() {
        val activity = create().get()
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")

        activity.findViewById<Button>(R.id.openGithubButton).performClick()

        assertEquals("Missing owner/repo.", activity.status())
        assertNull("nothing was opened", shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun `a rocket whose parent is gone by the time it runs does not animate`() {
        // The rocket is posted to the window's queue, so the post can run after the screen has been
        // taken apart and the rocket has no parent any more.
        val activity = create().get()
        val rocket = activity.findViewById<android.widget.ImageView>(R.id.pushRocket)

        activity.startPushRocket(rocket)
        (rocket.parent as android.view.ViewGroup).removeView(rocket)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("nothing is animated", 0f, rocket.translationY, 0f)
    }

    @Test
    fun `a rocket in its parent starts above the top of the screen`() {
        val activity = create().get()
        val rocket = activity.findViewById<android.widget.ImageView>(R.id.pushRocket)

        activity.startPushRocket(rocket)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("it is shown", rocket.visibility == android.view.View.VISIBLE)
        assertTrue(
            "and it travels down the screen: " + rocket.translationY,
            rocket.translationY > rocket.height
        )
    }
    @Test
    fun `opening on github needs an owner and repo`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.openGithubButton).performClick()

        assertEquals("Missing owner/repo.", activity.status())
    }

    @Test
    fun `opening on github goes to the branch page`() {
        val activity = create().get()
        activity.owner().setText("irvan-putra")
        activity.repo().setText("unggah")

        activity.findViewById<Button>(R.id.openGithubButton).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals("https://github.com/irvan-putra/unggah/tree/main", started.data.toString())
    }

    @Test
    fun `opening on github with no branch opens main`() {
        val activity = create().get()
        activity.owner().setText("irvan-putra")
        activity.repo().setText("unggah")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("")

        activity.findViewById<Button>(R.id.openGithubButton).performClick()

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals("https://github.com/irvan-putra/unggah/tree/main", started.data.toString())
    }

    @Test
    fun `opening on github with a repo but no owner is refused`() {
        val activity = create().get()
        activity.repo().setText("unggah")

        activity.findViewById<Button>(R.id.openGithubButton).performClick()

        assertEquals("Missing owner/repo.", activity.status())
    }

    @Test
    fun `a push with an owner but no repo is refused`() {
        val activity = create().get()
        activity.owner().setText("irvan-putra")

        activity.findViewById<Button>(R.id.pushButton).performClick()

        assertEquals("Missing owner/repo.", activity.status())
    }

    @Test
    fun `picking a zip asks the system for one`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.pickZipButton).performClick()

        assertNotNull(shadowOf(activity).nextStartedActivityForResult)
    }

    private fun setSelectedZip(activity: GitHubPushActivity, uri: String) {
        val field = GitHubPushActivity::class.java.getDeclaredField("selectedZipUri")
        field.isAccessible = true
        field.set(activity, android.net.Uri.parse(uri))
    }
}
