package com.vanipy.unggah

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import androidx.activity.result.ActivityResultRegistry
import com.google.android.material.textfield.TextInputEditText
import org.eclipse.jgit.api.Git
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
import java.io.FileInputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The file work when a write fails halfway.
 *
 * Every write in this app goes through `use`, which closes the handle even when the write throws.
 * Nothing in the app makes a write throw on a healthy phone, so the stream is handed in from the
 * test: it refuses on the first write and records that it was closed. That is what proves the
 * handle is not leaked and that the failure reaches the screen instead of a half-written file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileTroubleTest {
    private lateinit var context: Context
    private lateinit var bare: File

    /** A stream that refuses to be written to, and says whether it was closed. */
    private class RefusingStream(private val failOnClose: Boolean = false) : OutputStream() {
        var closed = false
        var writes = true

        override fun write(b: Int) {
            if (!writes) return
            throw IllegalStateException()
        }

        override fun close() {
            closed = true
            // no message on purpose: the screen has to fall back to the exception's own name
            if (failOnClose) throw IllegalStateException()
        }
    }

    private var opened: RefusingStream? = null
    private val realOpenFileOutput = GitHubPushActivity.openFileOutput
    private val realPersistReadGrant = GitHubPushActivity.persistReadGrant

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        context.filesDir.resolve("ssh").deleteRecursively()
        bare = File(context.filesDir, "remote.git")
        Git.init().setBare(true).setDirectory(bare).call().close()
    }

    @After
    fun resetSeams() {
        GitHubPushActivity.openFileOutput = realOpenFileOutput
        GitHubPushActivity.persistReadGrant = realPersistReadGrant
    }

    private fun create(): GitHubPushActivity {
        val activity = Robolectric.buildActivity(GitHubPushActivity::class.java)
            .create().start().resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun GitHubPushActivity.status() = findViewById<TextView>(R.id.statusText).text.toString()

    private fun registryOf(activity: GitHubPushActivity): ActivityResultRegistry {
        val field = androidx.activity.ComponentActivity::class.java
            .getDeclaredField("mActivityResultRegistry")
        field.isAccessible = true
        return field.get(activity) as ActivityResultRegistry
    }

    private fun deliver(activity: GitHubPushActivity, key: String, resultCode: Int, data: Intent?) {
        val codes = ActivityResultRegistry::class.java.getDeclaredField("mKeyToRc")
        codes.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = codes.get(registryOf(activity)) as Map<String, Int>
        val code = map[key]
        if (code == null) {
            fail("No launcher registered as $key")
            return
        }
        registryOf(activity).dispatchResult(code, resultCode, data)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitStatus(activity: GitHubPushActivity, part: String) {
        val deadline = System.currentTimeMillis() + 15000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.status().contains(part)) return
            Thread.sleep(10)
        }
        fail("Status was: " + activity.status() + " | log: " + AppLog.readAll(context).takeLast(800))
    }

    private fun zipWith(files: Map<String, String>): File {
        val zip = File(context.filesDir, "project.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, body) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(body.toByteArray())
                out.closeEntry()
            }
        }
        return zip
    }

    private fun pick(activity: GitHubPushActivity, zip: File): Uri {
        val uri = Uri.parse("content://picked/trouble.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(uri))
        return uri
    }

    private fun fillIn(activity: GitHubPushActivity) {
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("main")
        activity.findViewById<TextInputEditText>(R.id.messageInput).setText("From the phone")
    }

    @Test
    fun `a key that cannot be written closes the handle and says so`() {
        opened = RefusingStream()
        GitHubPushActivity.openFileOutput = { opened!! }
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "Key generation failed:")
        assertTrue("the stream was closed even though the write failed", opened!!.closed)
    }

    @Test
    fun `a zip that cannot be written to disk closes the handle and fails the push`() {
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        opened = RefusingStream()
        GitHubPushActivity.openFileOutput = { opened!! }
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        try {
            val activity = create()
            fillIn(activity)
            activity.findViewById<Button>(R.id.generateKeyButton).performClick()
            // the key needs a working stream; only the unzip gets the refusing one
            GitHubPushActivity.openFileOutput = realOpenFileOutput
            awaitStatus(activity, "SSH key ready")
            pick(activity, zip)
            opened = RefusingStream()
            GitHubPushActivity.openFileOutput = { opened!! }

            activity.findViewById<Button>(R.id.pushButton).performClick()

            awaitStatus(activity, "Failed:")
            assertTrue("the stream was closed even though the write failed", opened!!.closed)
        } finally {
            GitHubPushActivity.remoteUrlFor = { owner, repo -> "git@github.com:$owner/$repo.git" }
        }
    }

    @Test
    fun `a copy into the repository that fails closes the handle and fails the push`() {
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        try {
            val activity = create()
            fillIn(activity)
            activity.findViewById<Button>(R.id.generateKeyButton).performClick()
            awaitStatus(activity, "SSH key ready")
            pick(activity, zip)
            // only the copy into the repository refuses; everything before it writes normally
            opened = RefusingStream()
            GitHubPushActivity.openFileOutput = { file ->
                if (file.path.contains("git_repo")) opened!! else java.io.FileOutputStream(file)
            }

            activity.findViewById<Button>(R.id.pushButton).performClick()

            awaitStatus(activity, "Failed:")
            assertTrue("the stream was closed even though the copy failed", opened!!.closed)
        } finally {
            GitHubPushActivity.remoteUrlFor = { owner, repo -> "git@github.com:$owner/$repo.git" }
        }
    }

    @Test
    fun `a stream that fails to close as well as to write still reports the write`() {
        // `use` swallows a close failure when the block already failed; the failure the user needs
        // is the one that stopped the work, not the tidy-up.
        opened = RefusingStream(failOnClose = true)
        GitHubPushActivity.openFileOutput = { opened!! }
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "Key generation failed:")
        assertTrue("the handle was closed even though the close failed", opened!!.closed)
    }

    @Test
    fun `closing hands the stream over, closes it, and lets the block's failure out`() {
        val kept = RefusingStream()
        GitHubPushActivity.closing({ kept }) { it.toString() }
        assertTrue("closed after a block that worked", kept.closed)

        val failing = RefusingStream()
        try {
            GitHubPushActivity.closing({ failing }) { throw IllegalStateException("the block said no") }
            fail("the block's failure must come out")
        } catch (e: IllegalStateException) {
            assertEquals("the block said no", e.message)
        }
        assertTrue("closed after a block that failed", failing.closed)

        val messy = RefusingStream(failOnClose = true)
        try {
            GitHubPushActivity.closing({ messy }) { throw IllegalStateException("the block said no") }
            fail("the block's failure must come out even when the close also fails")
        } catch (e: IllegalStateException) {
            assertEquals("the block said no", e.message)
        }
        assertTrue("and the close was still attempted", messy.closed)
    }

    @Test
    fun `a rocket with no parent is left alone instead of crashing`() {
        // A widget the screen has already let go of: the animation is skipped, nothing throws.
        val detached = android.widget.ImageView(context)
        GitHubPushActivity().startPushRocket(detached)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("nothing to animate from", 0f, detached.translationY, 0f)
    }

    @Test
    fun `a key whose handle fails on close reports the failure by name`() {
        // No message on the failure at all, which is the case the screen falls back from.
        opened = RefusingStream(failOnClose = true).also { it.writes = false }
        GitHubPushActivity.openFileOutput = { opened!! }
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "Key generation failed: IllegalStateException")
    }

    @Test
    fun `a grant that will not persist does not stop the pick`() {
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        GitHubPushActivity.persistReadGrant = { _, _ -> throw SecurityException("no grant for you") }
        val activity = create()

        val uri = pick(activity, zip)

        assertEquals(
            "the picked file is still the one the screen holds",
            uri.toString(),
            activity.findViewById<TextView>(R.id.selectedFile).text.toString()
        )
        assertTrue(
            "and the refusal is in the log",
            AppLog.readAll(context).contains("ZIP grant not persisted")
        )
    }

    @Test
    fun `a grant that will not persist does not stop the import`() {
        val source = File(context.filesDir, "trouble-backup.json")
        source.writeText("""{"owner":"still-here","repo":"repo","branch":"main"}""")
        GitHubPushActivity.persistReadGrant = { _, _ -> throw SecurityException("no grant for you") }
        val activity = create()

        activity.findViewById<Button>(R.id.importBackupButton).performClick()
        deliver(activity, "activity_rq#2", Activity.RESULT_OK, Intent().setData(Uri.fromFile(source)))

        awaitStatus(activity, "Backup imported.")
        assertEquals(
            "still-here",
            activity.findViewById<TextInputEditText>(R.id.ownerInput).text.toString()
        )
        assertTrue(
            "and the refusal is in the log",
            AppLog.readAll(context).contains("Import grant not persisted")
        )
    }
}
