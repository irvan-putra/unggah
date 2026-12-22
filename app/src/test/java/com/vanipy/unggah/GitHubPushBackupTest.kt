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
import org.junit.Assert.assertEquals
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
import java.io.ByteArrayInputStream
import java.io.File

/**
 * The export, import and ZIP pickers, delivered the way the framework delivers them: the button
 * launches the picker, and the result comes back to the registry afterwards.
 *
 * Launching first is not a detail. The registry drops a result for a launcher that was never
 * launched, so a test that dispatches without launching proves nothing about the callback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubPushBackupTest {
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

    private fun registryOf(activity: GitHubPushActivity): ActivityResultRegistry {
        val field = androidx.activity.ComponentActivity::class.java
            .getDeclaredField("mActivityResultRegistry")
        field.isAccessible = true
        return field.get(activity) as ActivityResultRegistry
    }

    private fun requestCode(activity: GitHubPushActivity, key: String): Int {
        val codes = ActivityResultRegistry::class.java.getDeclaredField("mKeyToRc")
        codes.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val map = codes.get(registryOf(activity)) as Map<String, Int>
        val code = map[key]
        if (code == null) {
            fail("No launcher registered as $key")
            return -1
        }
        return code
    }

    private fun deliver(activity: GitHubPushActivity, key: String, resultCode: Int, data: Intent?) {
        registryOf(activity).dispatchResult(requestCode(activity, key), resultCode, data)
        shadowOf(Looper.getMainLooper()).idle()
    }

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
    fun `an export writes the settings and the key to the chosen file`() {
        val activity = create().get()
        // Irvan's own ZIP target, so the fixture names a repository he recognises.
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("main")
        activity.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(activity, "SSH key ready")
        val target = File(context.filesDir, "sapi-backup.json")
        assertTrue(!target.exists())

        activity.findViewById<Button>(R.id.exportBackupButton).performClick()
        deliver(activity, "activity_rq#1", Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))

        awaitStatus(activity, "Backup exported.")
        // The file on disk, not the status line: this is what a user would send themselves.
        assertTrue("the export wrote no file", target.exists())
        assertTrue("the export wrote an empty file", target.length() > 0)
        val json = target.readText()
        val parsed = org.json.JSONObject(json)
        assertEquals("irvan-putra", parsed.getString("owner"))
        assertEquals("sapi", parsed.getString("repo"))
        assertEquals("main", parsed.getString("branch"))
        assertEquals("RSA", parsed.getString("key_type"))
        assertTrue(parsed.getString("public_key").startsWith("ssh-rsa"))
        assertTrue(parsed.getString("private_key").isNotBlank())
        println("EXPORTED FILE " + target.absolutePath + " size=" + target.length())
        println("EXPORTED FIRST BYTES >>>" + json.take(220).replace("\n", " ") + "<<<")
    }

    @Test
    fun `an export the resolver cannot open says so and writes nothing`() {
        // The seam answers with no stream, which is what a picker that lost its grant looks like.
        val realOpen = GitHubPushActivity.openOutputStreamFor
        GitHubPushActivity.openOutputStreamFor = { _, _ -> null }
        try {
            val activity = create().get()

            activity.findViewById<Button>(R.id.exportBackupButton).performClick()
            deliver(
                activity,
                "activity_rq#1",
                Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://export/gone.json"))
            )

            awaitStatus(activity, "Export failed: Unable to write backup file.")
        } finally {
            GitHubPushActivity.openOutputStreamFor = realOpen
        }
    }

    @Test
    fun `an export that fails without a message still names what failed`() {
        // A stream that refuses, with nothing to say about why: the screen falls back to the
        // exception's own name rather than showing "Export failed: null".
        val realOpen = GitHubPushActivity.openOutputStreamFor
        GitHubPushActivity.openOutputStreamFor = { _, _ ->
            object : java.io.OutputStream() {
                override fun write(b: Int) {
                    throw IllegalStateException()
                }
            }
        }
        try {
            val activity = create().get()

            activity.findViewById<Button>(R.id.exportBackupButton).performClick()
            deliver(
                activity,
                "activity_rq#1",
                Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://export/refuses.json"))
            )

            awaitStatus(activity, "Export failed: IllegalStateException")
        } finally {
            GitHubPushActivity.openOutputStreamFor = realOpen
        }
    }

    @Test
    fun `an import that fails without a message still names what failed`() {
        val realRead = GitHubPushActivity.openInputStreamFor
        GitHubPushActivity.openInputStreamFor = { _, _ ->
            object : java.io.InputStream() {
                override fun read(): Int {
                    throw IllegalStateException()
                }
            }
        }
        try {
            val activity = create().get()

            activity.findViewById<Button>(R.id.importBackupButton).performClick()
            deliver(
                activity,
                "activity_rq#2",
                Activity.RESULT_OK,
                Intent().setData(Uri.parse("content://backup/refuses.json"))
            )

            awaitStatus(activity, "Import failed: IllegalStateException")
        } finally {
            GitHubPushActivity.openInputStreamFor = realRead
        }
    }

    @Test
    fun `a cancelled export does nothing`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.exportBackupButton).performClick()
        deliver(activity, "activity_rq#1", Activity.RESULT_CANCELED, null)

        assertEquals("Idle", activity.status())
    }

    @Test
    fun `a picked zip is shown`() {
        val activity = create().get()
        val uri = Uri.parse("content://picked/project.zip")

        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(uri))

        assertEquals(uri.toString(), activity.findViewById<TextView>(R.id.selectedFile).text.toString())
    }

    @Test
    fun `a cancelled pick clears the chosen file`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", Activity.RESULT_CANCELED, null)

        assertEquals("(no file selected)", activity.findViewById<TextView>(R.id.selectedFile).text.toString())
    }

    @Test
    fun `an import restores the settings and the key`() {
        val backup = java.io.ByteArrayInputStream(
            """
            {
              "key_type": "RSA",
              "private_key": "PRIVATE",
              "public_key": "ssh-rsa AAAAB3 imported",
              "owner": "someone",
              "repo": "a-repo",
              "branch": "dev",
              "message": "from backup"
            }
            """.trimIndent().toByteArray()
        )
        val uri = Uri.parse("content://import/incoming.json")
        shadowOf(context.contentResolver).registerInputStream(uri, backup)
        val activity = create().get()

        activity.findViewById<Button>(R.id.importBackupButton).performClick()
        deliver(activity, "activity_rq#2", Activity.RESULT_OK, Intent().setData(uri))

        awaitStatus(activity, "Backup imported.")
        assertEquals("someone", activity.findViewById<TextInputEditText>(R.id.ownerInput).text.toString())
        assertEquals("a-repo", activity.findViewById<TextInputEditText>(R.id.repoInput).text.toString())
        assertEquals("dev", activity.findViewById<TextInputEditText>(R.id.branchInput).text.toString())
        assertEquals("ssh-rsa AAAAB3 imported", activity.findViewById<TextView>(R.id.publicKeyText).text.toString())
    }

    @Test
    fun `an import that cannot read says so`() {
        val activity = create().get()

        // The resolver answers with no stream at all, which is what a file that has gone looks like.
        val realRead = GitHubPushActivity.openInputStreamFor
        GitHubPushActivity.openInputStreamFor = { _, _ -> null }
        try {
            activity.findViewById<Button>(R.id.importBackupButton).performClick()
            deliver(activity, "activity_rq#2", Activity.RESULT_OK, Intent().setData(Uri.parse("content://backup/missing.json")))

            awaitStatus(activity, "Import failed: Unable to read backup file.")
        } finally {
            GitHubPushActivity.openInputStreamFor = realRead
        }
    }

    @Test
    fun `an export with an empty branch writes main into the backup`() {
        val activity = create().get()
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("")
        val target = File(context.filesDir, "empty-branch.json")

        activity.findViewById<Button>(R.id.exportBackupButton).performClick()
        deliver(activity, "activity_rq#1", Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))

        awaitStatus(activity, "Backup exported.")
        assertTrue(
            "the backup names main rather than an empty branch",
            target.readText().contains("\"branch\": \"main\"")
        )
    }

    @Test
    fun `an export with no branch saved writes main into the backup`() {
        // A backup written before any branch was ever typed: the preference is absent, and the
        // backup still has to name a branch.
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE)
            .edit()
            .putString("owner", "irvan-putra")
            .putString("repo", "sapi")
            .putString("branch", "")
            .commit()
        val activity = create().get()
        val target = File(context.filesDir, "no-branch.json")

        activity.findViewById<Button>(R.id.exportBackupButton).performClick()
        deliver(activity, "activity_rq#1", Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))

        awaitStatus(activity, "Backup exported.")
        assertTrue(
            "the backup names main rather than an empty branch",
            target.readText().contains("\"branch\": \"main\"")
        )
    }

    @Test
    fun `a zip the resolver cannot open says so before any push`() {
        // The picker answers a URI whose stream is gone, which is what a revoked grant looks like.
        val realRead = GitHubPushActivity.openInputStreamFor
        GitHubPushActivity.openInputStreamFor = { _, _ -> null }
        try {
            val activity = create().get()
            activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
            activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
            activity.findViewById<Button>(R.id.generateKeyButton).performClick()
            awaitStatus(activity, "SSH key ready")

            activity.findViewById<Button>(R.id.pickZipButton).performClick()
            deliver(activity, "activity_rq#0", Activity.RESULT_OK, Intent().setData(Uri.parse("content://picked/gone.zip")))
            activity.findViewById<Button>(R.id.pushButton).performClick()

            awaitStatus(activity, "Unable to read ZIP from picker.")
        } finally {
            GitHubPushActivity.openInputStreamFor = realRead
        }
    }

    @Test
    fun `a pick that hands back a file address still works`() {
        // A third-party picker can answer with a file: address, which cannot be persisted as a
        // grant. The pick must still work: the file is readable right now.
        val activity = create().get()
        val source = File(context.filesDir, "file-address.json")
        source.writeText("""{"owner":"from-file","repo":"repo","branch":"main"}""")

        activity.findViewById<Button>(R.id.importBackupButton).performClick()
        deliver(activity, "activity_rq#2", Activity.RESULT_OK, Intent().setData(Uri.fromFile(source)))

        awaitStatus(activity, "Backup imported.")
        assertEquals(
            "from-file",
            activity.findViewById<TextInputEditText>(R.id.ownerInput).text.toString()
        )
    }

    @Test
    fun `a cancelled import does nothing`() {
        val activity = create().get()

        activity.findViewById<Button>(R.id.importBackupButton).performClick()
        deliver(activity, "activity_rq#2", Activity.RESULT_CANCELED, null)

        assertEquals("Idle", activity.status())
    }
}
