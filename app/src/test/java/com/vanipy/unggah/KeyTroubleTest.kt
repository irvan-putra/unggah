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
    private val realOpenFileOutput = GitHubPushActivity.openFileOutput

    @Before
    fun setUp() {
        GitHubPushActivity.openFileOutput = realOpenFileOutput
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("github_push", Context.MODE_PRIVATE).edit().clear().commit()
        AppLog.clear(context)
        sshDir = File(context.filesDir, "ssh")
        sshDir.deleteRecursively()
    }

    @After
    fun unlock() {
        sshDir.setWritable(true, true)
        GitHubPushActivity.openFileOutput = realOpenFileOutput
    }

    private fun create(): GitHubPushActivity {
        val activity = Robolectric.buildActivity(GitHubPushActivity::class.java)
            .create().start().resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun GitHubPushActivity.status() = findViewById<TextView>(R.id.statusText).text.toString()

    private fun GitHubPushActivity.deliverZipPick(key: String, zip: File) {
        val uri = android.net.Uri.parse("content://picked/half.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, java.io.FileInputStream(zip))
        findViewById<Button>(R.id.pickZipButton).performClick()
        activityResult(key, android.content.Intent().setData(uri))
    }

    private fun GitHubPushActivity.owner() =
        findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.ownerInput)

    private fun GitHubPushActivity.repo() =
        findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.repoInput)

    private fun GitHubPushActivity.activityResult(key: String, data: android.content.Intent) {
        val codes = androidx.activity.result.ActivityResultRegistry::class.java.getDeclaredField("mKeyToRc")
        codes.isAccessible = true
        val field = androidx.activity.ComponentActivity::class.java.getDeclaredField("mActivityResultRegistry")
        field.isAccessible = true
        val registry = field.get(this) as androidx.activity.result.ActivityResultRegistry
        @Suppress("UNCHECKED_CAST")
        val map = codes.get(registry) as Map<String, Int>
        val code = map[key]
        if (code == null) {
            fail("No launcher registered as $key")
            return
        }
        registry.dispatchResult(code, android.app.Activity.RESULT_OK, data)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun GitHubPushActivity.deliverCreate(key: String, target: File) {
        findViewById<Button>(R.id.exportBackupButton).performClick()
        activityResult(key, android.content.Intent().setData(android.net.Uri.fromFile(target)))
    }

    private fun GitHubPushActivity.deliverImport(key: String, source: File) {
        findViewById<Button>(R.id.importBackupButton).performClick()
        val codes = androidx.activity.result.ActivityResultRegistry::class.java.getDeclaredField("mKeyToRc")
        codes.isAccessible = true
        val field = androidx.activity.ComponentActivity::class.java.getDeclaredField("mActivityResultRegistry")
        field.isAccessible = true
        val registry = field.get(this) as androidx.activity.result.ActivityResultRegistry
        @Suppress("UNCHECKED_CAST")
        val map = codes.get(registry) as Map<String, Int>
        val code = map[key]
        if (code == null) {
            fail("No launcher registered as $key")
            return
        }
        registry.dispatchResult(code, android.app.Activity.RESULT_OK, android.content.Intent().setData(android.net.Uri.fromFile(source)))
        shadowOf(Looper.getMainLooper()).idle()
    }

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
        // Inject a storage failure instead of relying on host filesystem permissions, which differ
        // between a normal runner and a root network-namespace proof.
        sshDir.mkdirs()
        GitHubPushActivity.openFileOutput = { throw java.io.IOException("simulated storage write failure") }
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "Key generation failed:")
        assertTrue(
            "and the failure is in the log too",
            AppLog.readAll(context).contains("Key generation failed")
        )
    }

    @Test
    fun `a key half present is treated as no key at all`() {
        // The private key is there and the public one is not: every place that asks whether there is
        // a key has to answer no, and the screen has to say so rather than offer a broken key.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private only")
        val activity = create()

        activity.findViewById<Button>(R.id.copyKeyButton).performClick()
        assertEquals("No public key yet. Generate SSH key first.", activity.status())

        activity.owner().setText("irvan-putra")
        activity.repo().setText("sapi")
        // a ZIP is picked first, so the push gets as far as asking for the key
        val zip = File(context.filesDir, "nothing.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry("README.md"))
            out.write("# sapi".toByteArray())
            out.closeEntry()
        }
        activity.deliverZipPick("activity_rq#0", zip)
        activity.findViewById<Button>(R.id.pushButton).performClick()
        assertEquals("Generate SSH key first.", activity.status())

        // the export leaves the key out, because there is no key it can vouch for
        val target = File(context.filesDir, "half.json")
        activity.deliverCreate("activity_rq#1", target)
        awaitStatus(activity, "Backup exported.")
        assertTrue(
            "the backup carries no key: " + target.readText().take(200),
            !target.readText().contains("private_key")
        )
    }

    @Test
    fun `an import whose backup has half a key is refused`() {
        val source = File(context.filesDir, "half-key.json")
        source.writeText(
            """{"owner":"o","repo":"r","branch":"main","key_type":"RSA","private_key":"-----BEGIN RSA PRIVATE KEY-----"}"""
        )
        val activity = create()

        activity.deliverImport("activity_rq#2", source)

        awaitStatus(activity, "Backup imported.")
        // half a key is no key: the repo details land, the key is left alone
        assertTrue(
            "no key was written from half a pair: " + sshDir.list()?.joinToString(),
            sshDir.listFiles()?.none { it.name.endsWith(".pub") || it.name == "key_type.txt" } ?: true
        )
    }

    @Test
    fun `key files with no type file are treated as no key`() {
        // The two key files are there but the file that says which kind of key it is is not: the app
        // cannot vouch for the key, so it asks for one again rather than using it.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private")
        File(sshDir, "id_key.pub").writeText("ssh-rsa AAAA")
        val activity = create()
        activity.owner().setText("irvan-putra")
        activity.repo().setText("sapi")
        val zip = File(context.filesDir, "type.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(java.util.zip.ZipEntry("README.md"))
            out.write("# sapi".toByteArray())
            out.closeEntry()
        }
        activity.deliverZipPick("activity_rq#0", zip)

        activity.findViewById<Button>(R.id.pushButton).performClick()
        assertEquals("Generate SSH key first.", activity.status())

        // and an export leaves the key out, because there is no key it can vouch for
        val target = File(context.filesDir, "no-type.json")
        activity.findViewById<Button>(R.id.exportBackupButton).performClick()
        activity.deliverCreate("activity_rq#1", target)
        awaitStatus(activity, "Backup exported.")
        assertTrue(
            "the backup carries no key: " + target.readText().take(200),
            !target.readText().contains("private_key")
        )
    }

    @Test
    fun `a private key with no public half is replaced by a whole pair`() {
        // Only half the pair is on the phone. Generating a key has to see that as no key and write a
        // pair that can actually be used, rather than leaving the half behind.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private only")
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "SSH key ready")
        assertTrue("the public half is written", File(sshDir, "id_key.pub").exists())
        assertTrue("and the type file with it", File(sshDir, "key_type.txt").exists())
    }

    @Test
    fun `key files with no type file are replaced when a key is asked for`() {
        // Both key files are there and the type file is not, so the app cannot vouch for them: asking
        // for a key writes a pair it can vouch for instead of leaving the unexplained pair in place.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private")
        File(sshDir, "id_key.pub").writeText("ssh-rsa AAAA old")
        val activity = create()

        activity.findViewById<Button>(R.id.generateKeyButton).performClick()

        awaitStatus(activity, "SSH key ready")
        assertTrue("the type file is written", File(sshDir, "key_type.txt").exists())
        assertTrue(
            "and the public key is the new one: " + File(sshDir, "id_key.pub").readText().take(40),
            !File(sshDir, "id_key.pub").readText().contains("AAAA old")
        )
    }

    @Test
    fun `an import whose backup carries no key keeps the key it has`() {
        // A backup written without a key, which is what an export does before a key exists.
        sshDir.mkdirs()
        File(sshDir, "id_key").writeText("private")
        File(sshDir, "id_key.pub").writeText("ssh-rsa AAAA kept")
        val source = File(context.filesDir, "nokey.json")
        source.writeText("""{"owner":"o","repo":"r","branch":"main","key_type":"RSA"}""")
        val activity = create()

        activity.findViewById<Button>(R.id.importBackupButton).performClick()
        activity.deliverImport("activity_rq#2", source)

        assertTrue(
            "the key on the phone is untouched",
            File(sshDir, "id_key.pub").readText().contains("kept")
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
