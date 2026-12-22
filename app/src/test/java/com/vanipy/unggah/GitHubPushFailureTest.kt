package com.vanipy.unggah

import android.content.ClipboardManager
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What the screen says when the push itself fails.
 *
 * The success path is proved elsewhere against a bare repository on the local disk. This is the
 * other half: a remote that is not there, and an SSH remote with nothing listening, so the failure
 * the app reports - the text on screen, the text the copy button holds, and the log entry - is the
 * app's own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GitHubPushFailureTest {
    private val realRemoteUrlFor = GitHubPushActivity.remoteUrlFor
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        context.filesDir.resolve("ssh").deleteRecursively()
    }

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

    private fun startPush(activity: GitHubPushActivity, zipUri: Uri) {
        activity.findViewById<TextInputEditText>(R.id.ownerInput).setText("irvan-putra")
        activity.findViewById<TextInputEditText>(R.id.repoInput).setText("sapi")
        activity.findViewById<TextInputEditText>(R.id.branchInput).setText("main")
        activity.findViewById<TextInputEditText>(R.id.messageInput).setText("Upload from the phone")
        activity.findViewById<Button>(R.id.generateKeyButton).performClick()
        awaitStatus(activity, "SSH key ready")
        activity.findViewById<Button>(R.id.pickZipButton).performClick()
        deliver(activity, "activity_rq#0", android.app.Activity.RESULT_OK, Intent().setData(zipUri))
        activity.findViewById<Button>(R.id.pushButton).performClick()
    }

    private fun pushZip(files: Map<String, String>): Uri {
        val zip = zipWith(files)
        val uri = Uri.parse("content://picked/project.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, FileInputStream(zip))
        return uri
    }

    @Test
    fun `a remote that is not there fails the push and keeps the reason for copying`() {
        val missing = File(context.filesDir, "no-such-repo.git")
        GitHubPushActivity.remoteUrlFor = { _, _ -> missing.absolutePath }
        val activity = create().get()

        startPush(activity, pushZip(mapOf("a.txt" to "a")))

        awaitStatus(activity, "Failed:")
        val shown = activity.status()
        assertTrue("the screen says what happened: $shown", shown.startsWith("Failed: "))
        assertTrue(
            "and the reason is the remote, not the zip: $shown",
            shown.contains("NoRemoteRepository", ignoreCase = true) ||
                shown.contains("not found", ignoreCase = true) ||
                shown.contains("Transport", ignoreCase = true)
        )
        assertTrue(
            "the failure is in the log too",
            AppLog.readAll(context).contains("Push failed")
        )

        activity.findViewById<Button>(R.id.copyLogButton).performClick()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "the copy button holds the failure, not the whole log",
            shown.removePrefix("Failed: "),
            clipboard.primaryClip?.getItemAt(0)?.text.toString()
        )
    }

    @Test
    fun `an ssh remote with nothing listening fails with the connection hint`() {
        // Port 1 has no sshd, so the session the app builds for itself is refused before any push.
        GitHubPushActivity.remoteUrlFor = { _, _ -> "ssh://git@127.0.0.1:1/irvan-putra/sapi.git" }
        val activity = create().get()

        startPush(activity, pushZip(mapOf("a.txt" to "a")))

        awaitStatus(activity, "Failed:")
        val shown = activity.status()
        assertTrue("the screen says what happened: $shown", shown.startsWith("Failed: "))
        assertTrue(
            "the ssh session is named in the reason: $shown",
            shown.contains("ssh", ignoreCase = true) ||
                shown.contains("connect", ignoreCase = true) ||
                shown.contains("JSch", ignoreCase = true)
        )
    }
}
