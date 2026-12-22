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
import org.eclipse.jgit.transport.RemoteRefUpdate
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The push itself, against a bare repository on the local disk.
 *
 * The app pushes over SSH to GitHub. That is one call, `remoteUrlFor`, and the test points it at a
 * bare repository instead, so the rest of the path is the app's own: unzip, init, fetch, checkout,
 * copy, commit, push, and what it says when the remote refuses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubPushGitTest {
    private lateinit var context: Context
    private lateinit var bare: File

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        context.filesDir.resolve("ssh").deleteRecursively()
        bare = File(context.filesDir, "remote.git")
        Git.init().setBare(true).setDirectory(bare).call().close()
    }

    private val realRemoteUrlFor = GitHubPushActivity.remoteUrlFor

    @After
    fun resetRemote() {
        GitHubPushActivity.remoteUrlFor = realRemoteUrlFor
    }

    private fun create(): org.robolectric.android.controller.ActivityController<GitHubPushActivity> {
        val controller = Robolectric.buildActivity(GitHubPushActivity::class.java)
            .create().start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return controller
    }

    private fun GitHubPushActivity.status() = findViewById<TextView>(R.id.statusText).text.toString()

    private fun registryOf(activity: GitHubPushActivity): ActivityResultRegistry {
        val field = androidx.activity.ComponentActivity::class.java.getDeclaredField("mActivityResultRegistry")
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
        val deadline = System.currentTimeMillis() + 30000
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (activity.status().contains(part)) return
            Thread.sleep(20)
        }
        fail("Status was: " + activity.status() + " | log: " + AppLog.readAll(context).takeLast(1200))
    }

    /** A ZIP with the entries the push path has to handle, including the ones it must skip. */
    private fun zipWith(files: Map<String, String>): File {
        val zip = File(context.filesDir, "project.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("__MACOSX/._junk"))
            out.write("junk".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("nested/"))
            out.closeEntry()
            for ((name, body) in files) {
                out.putNextEntry(ZipEntry(name))
                out.write(body.toByteArray())
                out.closeEntry()
            }
            out.putNextEntry(ZipEntry("nested/escape.txt"))
            out.write("nested file".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("../outside.txt"))
            out.write("must not land outside".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry(".git/config"))
            out.write("must not overwrite the repository".toByteArray())
            out.closeEntry()
        }
        return zip
    }

    private fun startPush(activity: GitHubPushActivity, zipUri: Uri) {
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("main")
        activity.findViewById<TextInputEditText>(R.id.messageInput).setText("Upload from the phone")
        activity.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(activity, "SSH key ready")
        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(zipUri))
        activity.findViewById<Button>(R.id.pushButton).performClick()
    }

    private fun pushedFiles(): Map<String, String> {
        Git.open(bare).use { git ->
            val head = git.repository.resolve("refs/heads/main")
            if (head == null) {
                fail("no main branch on the remote")
                return emptyMap()
            }
            val tree = git.repository.parseCommit(head).tree
            val walk = org.eclipse.jgit.treewalk.TreeWalk(git.repository)
            walk.addTree(tree)
            walk.isRecursive = true
            val files = mutableMapOf<String, String>()
            while (walk.next()) {
                files[walk.pathString] = String(git.repository.open(walk.getObjectId(0)).bytes)
            }
            return files
        }
    }

    @Test
    fun `a push writes the zip contents to the remote branch`() {
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        val zip = zipWith(mapOf("README.md" to "# sapi\n", "app/main.txt" to "hello from the phone"))
        val uri = Uri.parse("content://picked/project.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        val activity = create().get()

        startPush(activity, uri)

        awaitStatus(activity, "Done! Pushed to irvan-putra/sapi (main)")
        val files = pushedFiles()
        assertEquals("# sapi\n", files["README.md"])
        assertEquals("hello from the phone", files["app/main.txt"])
        assertEquals("nested file", files["nested/escape.txt"])
        assertTrue("the __MACOSX entry must not be pushed", files.keys.none { it.startsWith("__MACOSX") })
        assertTrue("an entry that climbs out must not be pushed", files.keys.none { it.contains("outside") })
        assertTrue("the repository's own .git must not be pushed", files.keys.none { it.startsWith(".git/") })
    }

    @Test
    fun `a push works on a phone that has no user home`() {
        // Android does not always carry a user.home, which JGit needs for its config. The app sets
        // one from its own files directory rather than failing the push.
        val saved = System.getProperty("user.home")
        System.clearProperty("user.home")
        try {
            GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
            val zip = zipWith(mapOf("README.md" to "# sapi\n"))
            val uri = Uri.parse("content://picked/nohome.zip")
            shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
            val activity = create().get()

            startPush(activity, uri)

            awaitStatus(activity, "Done! Pushed")
            assertTrue(
                "the app set a home for JGit",
                System.getProperty("user.home")?.isNotBlank() == true
            )
        } finally {
            System.setProperty("user.home", saved ?: System.getProperty("java.io.tmpdir"))
        }
    }

    @Test
    fun `an empty branch and message fall back to main and the default message`() {
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        val uri = Uri.parse("content://picked/defaults.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        val activity = create().get()
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("")
        activity.findViewById<TextInputEditText>(R.id.messageInput).setText("   ")
        activity.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(activity, "SSH key ready")
        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(uri))

        activity.findViewById<Button>(R.id.pushButton).performClick()

        awaitStatus(activity, "Done! Pushed to irvan-putra/sapi (main)")
        Git.open(bare).use { git ->
            val main = git.repository.resolve("refs/heads/main")
            assertEquals(
                "Upload project zip from Android",
                git.repository.parseCommit(main).fullMessage.trim()
            )
        }
    }

    @Test
    fun `a user home of spaces is replaced too`() {
        val saved = System.getProperty("user.home")
        System.setProperty("user.home", "   ")
        try {
            GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
            val zip = zipWith(mapOf("README.md" to "# sapi\n"))
            val uri = Uri.parse("content://picked/blankhome.zip")
            shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
            val activity = create().get()

            startPush(activity, uri)

            awaitStatus(activity, "Done! Pushed")
            assertTrue(
                "a blank home is replaced by the app's own",
                System.getProperty("user.home")?.isNotBlank() == true
            )
        } finally {
            System.setProperty("user.home", saved ?: System.getProperty("java.io.tmpdir"))
        }
    }

    @Test
    fun `a remote branch that is not a commit fails the reset and says so`() {
        // A ref that exists but does not point at a commit: the app cannot reset onto it, and its
        // own commit then has nothing in common with the remote branch, so the push is refused as
        // a non-fast-forward. That is the wording the screen carries for this case.
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        Git.open(bare).use { git ->
            val inserter = git.repository.newObjectInserter()
            val blob = inserter.insert(org.eclipse.jgit.lib.Constants.OBJ_BLOB, "not a commit".toByteArray())
            inserter.flush()
            val update = git.repository.updateRef("refs/heads/main")
            update.setNewObjectId(blob)
            update.update()
        }
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        val uri = Uri.parse("content://picked/blob-branch.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        val activity = create().get()

        startPush(activity, uri)

        awaitStatus(activity, "Failed:")
        assertTrue(
            "the reset that could not happen is in the log",
            AppLog.readAll(context).contains("Failed to reset local branch")
        )
        assertTrue(
            "and the failure reaches the screen rather than a half-done push: " + activity.status(),
            activity.status().startsWith("Failed: ")
        )
    }

    @Test
    fun `a push the remote refuses is reported as a refusal, not as success`() {
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        // A ref whose path makes refs/heads/main impossible to create: the remote refuses the
        // update, which is the case the screen used to call a success.
        Git.open(bare).use { git ->
            val inserter = git.repository.newObjectInserter()
            val id = inserter.insert(org.eclipse.jgit.lib.Constants.OBJ_BLOB, "taken".toByteArray())
            inserter.flush()
            val update = git.repository.updateRef("refs/heads/main/blocker")
            update.setNewObjectId(id)
            update.update()
        }
        val zip = zipWith(mapOf("README.md" to "# sapi\n"))
        val uri = Uri.parse("content://picked/refused.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        val activity = create().get()

        startPush(activity, uri)

        awaitStatus(activity, "Failed:")
        val shown = activity.status()
        assertTrue("the refusal is on screen: $shown", shown.contains("Push rejected"))
        assertTrue(
            "and the reason is the remote's: $shown",
            shown.contains("REJECTED") || shown.contains("cannot lock ref")
        )
    }

    @Test
    fun `only a status that is neither ok nor up to date is a refusal`() {
        assertTrue(
            "a rejected update is a refusal",
            GitHubPushActivity.isRejection(RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD)
        )
        assertTrue(
            "and so is any other rejection",
            GitHubPushActivity.isRejection(RemoteRefUpdate.Status.REJECTED_OTHER_REASON)
        )
        assertTrue(
            "an up-to-date ref is not a refusal",
            !GitHubPushActivity.isRejection(RemoteRefUpdate.Status.UP_TO_DATE)
        )
        assertTrue(
            "nor is a plain ok",
            !GitHubPushActivity.isRejection(RemoteRefUpdate.Status.OK)
        )
    }

    @Test
    fun `a refusal carries the remote's own reason when it gave one`() {
        assertEquals(
            "Push rejected: main REJECTED_NONFASTFORWARD (non-fast-forward). Tip: change Branch to a new " +
                "branch name and push again, or pull/merge the remote branch and retry (force-push is not " +
                "supported in this app).",
            GitHubPushActivity.rejectionText("main", "REJECTED_NONFASTFORWARD", "non-fast-forward")
        )
    }

    @Test
    fun `a refusal with no reason from the remote reads without an empty bracket`() {
        val text = GitHubPushActivity.rejectionText("main", "REJECTED_OTHER_REASON", null)

        assertTrue("no empty brackets: $text", !text.contains("()"))
        assertTrue(
            "an empty reason is left out too",
            !GitHubPushActivity.rejectionText("main", "REJECTED_OTHER_REASON", "").contains("()")
        )
        assertTrue(
            "the reason is simply left out: $text",
            text.startsWith("Push rejected: main REJECTED_OTHER_REASON. Tip: ")
        )
    }


    @Test
    fun `a second push adds a commit rather than failing`() {
        GitHubPushActivity.remoteUrlFor = { _, _ -> bare.absolutePath }
        val first = zipWith(mapOf("one.txt" to "first"))
        val firstUri = Uri.parse("content://picked/first.zip")
        shadowOf(context.contentResolver).registerInputStream(firstUri, FileInputStream(first))
        val activity = create().get()
        startPush(activity, firstUri)
        awaitStatus(activity, "Done! Pushed")

        val second = zipWith(mapOf("two.txt" to "second"))
        val secondUri = Uri.parse("content://picked/second.zip")
        shadowOf(context.contentResolver).registerInputStream(secondUri, FileInputStream(second))
        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(secondUri))
        activity.findViewById<Button>(R.id.pushButton).performClick()

        awaitStatus(activity, "Done! Pushed")
        Git.open(bare).use { git ->
            val main = git.repository.resolve("refs/heads/main")
            assertEquals(2, git.log().add(main).call().count())
        }
        assertTrue(pushedFiles().containsKey("two.txt"))
    }

}
