package com.vanipy.unggah

import android.net.Uri
import android.os.Bundle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.util.Log
import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import android.net.Uri as AndroidUri
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.PullResult
import org.eclipse.jgit.api.TransportConfigCallback
import org.eclipse.jgit.errors.TransportException
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.revwalk.RevWalkUtils
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.transport.SshTransport
import org.eclipse.jgit.transport.Transport
import org.eclipse.jgit.transport.RemoteRefUpdate
import java.io.IOException
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipInputStream
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.KeyPair
import org.eclipse.jgit.transport.ssh.jsch.JschConfigSessionFactory
import org.eclipse.jgit.transport.ssh.jsch.OpenSshConfig

class GitHubPushActivity : AppCompatActivity() {

    private val logTag = "GitHubPush"
    private var lastErrorForCopy: String = ""

    private val prefs by lazy { getSharedPreferences("github_push", MODE_PRIVATE) }

    private val sshDir: File by lazy { File(filesDir, "ssh").apply { mkdirs() } }
    private val privateKeyFile: File by lazy { File(sshDir, "id_key") }
    private val publicKeyFile: File by lazy { File(sshDir, "id_key.pub") }
    private val keyTypeFile: File by lazy { File(sshDir, "key_type.txt") }

    private var selectedZipUri: Uri? = null
    private var pushRocketAnim: ObjectAnimator? = null

    private val pickZip = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        selectedZipUri = uri
        if (uri != null) {
            // Persist permission so we can read it later. Not being able to keep it must not stop
            // this pick: the file can be read right now either way.
            try {
                persistReadGrant(this, uri)
            } catch (e: Exception) {
                AppLog.appendException(this@GitHubPushActivity, logTag, "ZIP grant not persisted", e)
            }
            findViewById<TextView>(R.id.selectedFile).text = uri.toString()
        } else {
            findViewById<TextView>(R.id.selectedFile).text = "(no file selected)"
        }
    }

    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        offTheMainThread({
            // Make sure the latest UI values are persisted before exporting.
            saveUiToPrefs()
            val json = buildBackupJson()
            val out = openOutputStreamFor(this, uri) ?: throw IOException("Unable to write backup file.")
            closing({ out }) { it.write(json.toByteArray(Charsets.UTF_8)) }
        }) { result ->
            findViewById<TextView>(R.id.statusText).text = result.fold(
                onSuccess = { "Backup exported." },
                onFailure = { "Export failed: ${it.message ?: it.javaClass.simpleName}" }
            )
        }
    }

    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        offTheMainThread({
            // Keeping the grant is a convenience for a later visit; not being able to keep it must
            // not stop this import, which can read the file right now.
            try {
                persistReadGrant(this, uri)
            } catch (e: Exception) {
                AppLog.appendException(this, logTag, "Import grant not persisted", e)
            }
            val input = openInputStreamFor(this, uri) ?: throw IOException("Unable to read backup file.")
            val json = closing({ input }) { it.readBytes().toString(Charsets.UTF_8) }
            restoreFromBackupJson(json)
        }) { result ->
            result.fold(
                onSuccess = {
                    loadPrefsIntoUi()
                    updateKeyUi()
                    findViewById<TextView>(R.id.statusText).text = "Backup imported."
                },
                onFailure = {
                    findViewById<TextView>(R.id.statusText).text =
                        "Import failed: ${it.message ?: it.javaClass.simpleName}"
                }
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_github_push)

        val publicKeyText = findViewById<TextView>(R.id.publicKeyText)
        val copyKeyBtn = findViewById<Button>(R.id.copyKeyButton)
        val owner = findViewById<TextInputEditText>(R.id.ownerInput)
        val repo = findViewById<TextInputEditText>(R.id.repoInput)
        val branch = findViewById<TextInputEditText>(R.id.branchInput)
        val message = findViewById<TextInputEditText>(R.id.messageInput)
        val status = findViewById<TextView>(R.id.statusText)
        val pushRocket = findViewById<ImageView>(R.id.pushRocket)
        lastErrorForCopy = ""

        // Load saved repo settings (and restore after reinstall via Android backup or Import backup).
        loadPrefsIntoUi()

        // If a key already exists, show it.
        updateKeyUi()

        findViewById<Button>(R.id.generateKeyButton).setOnClickListener {
            offTheMainThread({ ensureSshKeypair() }) { result ->
                result.fold(
                    onSuccess = { pub ->
                        publicKeyText.text = pub
                        copyKeyBtn.isEnabled = true
                        status.text = "SSH key ready. Add it to GitHub → Settings → SSH keys."
                        AppLog.append(this, logTag, "Generated SSH key")
                    },
                    onFailure = {
                        status.text = "Key generation failed: ${it.message ?: it.javaClass.simpleName}"
                        AppLog.appendException(this, logTag, "Key generation failed", it)
                    }
                )
            }
        }

        copyKeyBtn.setOnClickListener {
            val pub = try {
                if (privateKeyFile.exists() && publicKeyFile.exists()) getOpenSshPublicKey() else ""
            } catch (_: Exception) {
                ""
            }
            if (pub.isNotBlank()) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("GitHub SSH key", pub))
                status.text = "Public key copied."
                AppLog.append(this@GitHubPushActivity, logTag, "Public key copied to clipboard")
            } else {
                status.text = "No public key yet. Generate SSH key first."
            }
        }

        findViewById<Button>(R.id.exportBackupButton).setOnClickListener {
            exportBackup.launch("irvan-trae-backup.json")
        }
        findViewById<Button>(R.id.importBackupButton).setOnClickListener {
            importBackup.launch(arrayOf("application/json", "text/plain"))
        }

        findViewById<Button>(R.id.copyLogButton).setOnClickListener {
            val text = if (lastErrorForCopy.isNotBlank()) lastErrorForCopy else AppLog.readAll(this)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Unggah log", text))
            status.text = "Log copied."
        }

        findViewById<Button>(R.id.viewHistoryButton).setOnClickListener {
            startActivity(Intent(this, LogHistoryActivity::class.java))
        }

        findViewById<Button>(R.id.openGithubButton).setOnClickListener {
            val o = owner.text.toString().trim()
            val r = repo.text.toString().trim()
            val b = branch.text.toString().trim().ifEmpty { "main" }
            if (o.isBlank() || r.isBlank()) {
                status.text = "Missing owner/repo."
                return@setOnClickListener
            }
            val url = "https://github.com/$o/$r/tree/$b"
            startActivity(Intent(Intent.ACTION_VIEW, AndroidUri.parse(url)))
        }

        findViewById<Button>(R.id.pickZipButton).setOnClickListener {
            pickZip.launch(arrayOf("application/zip", "application/octet-stream"))
        }

        findViewById<Button>(R.id.pushButton).setOnClickListener {
            val o = owner.text.toString().trim()
            val r = repo.text.toString().trim()
            val b = branch.text.toString().trim().ifEmpty { "main" }
            val m = message.text.toString().trim().ifEmpty { "Upload project zip from Android" }
            val uri = selectedZipUri

            if (o.isEmpty() || r.isEmpty()) {
                status.text = "Missing owner/repo."
                return@setOnClickListener
            }
            if (uri == null) {
                status.text = "Pick a ZIP file first."
                return@setOnClickListener
            }
            if (!privateKeyFile.exists() || !publicKeyFile.exists() || !keyTypeFile.exists()) {
                status.text = "Generate SSH key first."
                return@setOnClickListener
            }

            status.text = "Unzipping + committing + pushing…"
            AppLog.append(this, logTag, "Push start: $o/$r branch=$b")
            startPushRocket(pushRocket)
            offTheMainThread({
                saveUiToPrefs()
                ensureSshKeypair()
                val unzipDir = File(cacheDir, "zip_extract").apply {
                    deleteRecursively()
                    mkdirs()
                }
                unzipFromUri(uri, unzipDir)

                val repoDir = File(cacheDir, "git_repo").apply {
                    deleteRecursively()
                    mkdirs()
                }

                gitPushDirectoryOverSsh(
                    owner = o,
                    repo = r,
                    branch = b,
                    commitMessage = m,
                    sourceDir = unzipDir,
                    repoDir = repoDir
                )
            }) { result ->
                result.fold(
                    onSuccess = {
                        status.text = "Done! Pushed to $o/$r ($b)"
                        AppLog.append(this, logTag, "Push success: $o/$r branch=$b")
                        stopPushRocket(pushRocket)
                    },
                    onFailure = {
                        Log.e(logTag, "Push failed", it)
                        val full = formatError(it)
                        lastErrorForCopy = full
                        status.text = "Failed: $full"
                        AppLog.appendException(this, logTag, "Push failed", it)
                        stopPushRocket(pushRocket)
                    }
                )
            }
        }
    }

    companion object {
        /**
         * Test seam: where a push goes. The app ships the GitHub SSH URL; a JVM test points this at
         * a bare repository on the local disk, so the push path runs for real without a network.
         */
        var remoteUrlFor: (String, String) -> String = ::githubRemoteUrl

        /** Where the app pushes: the repository's own GitHub SSH address. */
        internal fun githubRemoteUrl(owner: String, repo: String): String = "git@github.com:$owner/$repo.git"

        /** Whether a remote update is one the app reports as a refusal. */
        internal fun isRejection(status: RemoteRefUpdate.Status): Boolean =
            status != RemoteRefUpdate.Status.OK &&
                status != RemoteRefUpdate.Status.UP_TO_DATE

        /** What the screen says about a refused update, with the remote's reason when it gave one. */
        internal fun rejectionText(remoteName: String, status: String, message: String?): String =
            "Push rejected: $remoteName $status" +
                (if (message.isNullOrEmpty()) "" else " ($message)") +
                ". Tip: change Branch to a new branch name and push again, or pull/merge the remote branch and retry (force-push is not supported in this app)."

        /**
         * Test seam: how an export opens its destination. The app asks the content resolver; a JVM
         * test can answer with a stream, or with none, which is the case the export has to refuse.
         */
        var openOutputStreamFor: (Context, Uri) -> java.io.OutputStream? = { context, uri ->
            context.contentResolver.openOutputStream(uri)
        }

        /**
         * Test seam: how an import opens its source, for the same reason. A resolver can answer
         * with no stream at all, and that is the case the import has to refuse rather than crash.
         */
        var openInputStreamFor: (Context, Uri) -> java.io.InputStream? = { context, uri ->
            context.contentResolver.openInputStream(uri)
        }

        /**
         * Test seam: how a file in the app's own storage is opened for writing. The app opens it
         * directly; a JVM test can answer with a stream whose write fails, which is the only way
         * to see that `use` still closes the handle and the failure still reaches the screen.
         */
        var openFileOutput: (File) -> java.io.OutputStream = { file -> FileOutputStream(file) }

        /**
         * Test seam: keeping a picked file readable for a later visit. A test can make it throw the
         * way a provider does when it will not persist the grant.
         */
        var persistReadGrant: (Context, Uri) -> Unit = { context, uri ->
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }

        /**
         * Opens something, hands it to [block], and closes it whatever the block does.
         *
         * This is `use` written out: the app owns the close, so the path where the block fails and
         * the handle still has to be closed is the app's own code and a test reaches it by handing
         * in a stream that refuses. The close happens either way, and a close that fails after a
         * failed block is swallowed so the failure the user needs is the one that stopped the work.
         */
        internal fun <T : AutoCloseable, R> closing(open: () -> T, block: (T) -> R): R {
            val closeable = open()
            var failure: Throwable? = null
            try {
                return block(closeable)
            } catch (e: Throwable) {
                failure = e
                throw e
            } finally {
                closeFinally(closeable, failure)
            }
        }

        /**
         * The close, in one place. After a block that failed, the close's own failure is swallowed
         * so the failure the user needs is the one that stopped the work.
         */
        private fun closeFinally(closeable: AutoCloseable, failure: Throwable?) {
            if (failure == null) {
                closeable.close()
            } else {
                try {
                    closeable.close()
                } catch (ignored: Exception) {
                    // the block's failure is the one worth reporting
                }
            }
        }

        internal fun formatError(e: Throwable): String {
            // Provide a compact but informative message with cause chain.
            val parts = mutableListOf<String>()
            var cur: Throwable? = e
            var guard = 0
            while (cur != null && guard++ < 6) {
                val msg = cur.message?.trim().orEmpty()
                val name = cur.javaClass.simpleName
                when {
                    msg.isNotEmpty() -> parts += "$name: $msg"
                    else -> parts += name
                }
                cur = cur.cause
            }

            // Common hint for GitHub over SSH when the server closes abruptly.
            val combined = parts.joinToString(" ")
            val hint = when {
                combined.contains("Auth fail for methods 'publickey'") ->
                    " (fix: copy the public key and add it in GitHub → Settings → SSH keys; then verify you have access to this repo/branch)"
                e is TransportException ->
                    " (check: SSH key added to GitHub, repo access, stable network)"
                else -> ""
            }
            return parts.distinct().joinToString(" → ") + hint
        }
    }

    /**
     * Runs [work] off the main thread and hands the answer - or the failure - back on it. Used for
     * the file work this screen does: one piece of work, one answer, no coroutine state machine.
     */
    private fun <T> offTheMainThread(work: () -> T, then: (Result<T>) -> Unit) {
        Thread {
            val result = runCatching { work() }
            runOnUiThread { then(result) }
        }.start()
    }

    internal fun startPushRocket(rocket: ImageView) {
        stopPushRocket(rocket)
        rocket.visibility = View.VISIBLE
        rocket.bringToFront()
        rocket.post {
            val parent = rocket.parent as? View ?: return@post
            val startY = -rocket.height.toFloat()
            val endY = (parent.height + rocket.height).toFloat()
            rocket.translationY = startY
            pushRocketAnim = ObjectAnimator.ofFloat(rocket, "translationY", startY, endY).apply {
                duration = 4200
                interpolator = LinearInterpolator()
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        }
    }

    private fun stopPushRocket(rocket: ImageView) {
        pushRocketAnim?.cancel()
        pushRocketAnim = null
        rocket.visibility = View.GONE
        rocket.translationY = 0f
    }

    override fun onPause() {
        super.onPause()
        saveUiToPrefs()
    }

    /**
     * A stored setting, or the default. `getString` answers the default when the key is absent, so
     * the cast always holds; keeping it here means no call site carries a null branch the framework
     * cannot produce.
     */
    private fun pref(key: String, fallback: String): String =
        prefs.getString(key, fallback) as String

    private fun loadPrefsIntoUi() {
        findViewById<TextInputEditText>(R.id.ownerInput).setText(pref("owner", ""))
        findViewById<TextInputEditText>(R.id.repoInput).setText(pref("repo", ""))
        findViewById<TextInputEditText>(R.id.branchInput).setText(pref("branch", "main"))
        findViewById<TextInputEditText>(R.id.messageInput).setText(
            pref("message", "Upload project zip from Android")
        )
    }

    private fun saveUiToPrefs() {
        val owner = findViewById<TextInputEditText>(R.id.ownerInput).text.toString().trim()
        val repo = findViewById<TextInputEditText>(R.id.repoInput).text.toString().trim()
        val branch = findViewById<TextInputEditText>(R.id.branchInput).text.toString().trim()
        val message = findViewById<TextInputEditText>(R.id.messageInput).text.toString().trim()

        prefs.edit()
            .putString("owner", owner)
            .putString("repo", repo)
            .putString("branch", branch.ifEmpty { "main" })
            .putString("message", message.ifEmpty { "Upload project zip from Android" })
            .apply()
    }

    private fun updateKeyUi() {
        val publicKeyText = findViewById<TextView>(R.id.publicKeyText)
        val copyKeyBtn = findViewById<Button>(R.id.copyKeyButton)
        if (privateKeyFile.exists() && publicKeyFile.exists() && keyTypeFile.exists()) {
            publicKeyText.text = getOpenSshPublicKey()
            copyKeyBtn.isEnabled = true
        } else {
            publicKeyText.text = "(public key will appear here)"
            copyKeyBtn.isEnabled = false
        }
    }

    private fun buildBackupJson(): String {
        val obj = JSONObject()

        // SSH key (if present)
        if (privateKeyFile.exists() && publicKeyFile.exists() && keyTypeFile.exists()) {
            obj.put("key_type", keyTypeFile.readText())
            obj.put("private_key", privateKeyFile.readText())
            obj.put("public_key", publicKeyFile.readText())
        }

        // Repo settings
        obj.put("owner", pref("owner", "").trim())
        obj.put("repo", pref("repo", "").trim())
        // The export saves the screen first, which always writes a branch (main when the field is
        // empty), so there is no empty value to fall back from here.
        obj.put("branch", pref("branch", "main").trim())
        obj.put("message", pref("message", "Upload project zip from Android").trim())

        return obj.toString(2)
    }

    private fun restoreFromBackupJson(json: String) {
        val obj = JSONObject(json)

        // Restore key files if present
        if (obj.has("key_type") && obj.has("private_key") && obj.has("public_key")) {
            sshDir.mkdirs()
            keyTypeFile.writeText(obj.getString("key_type"))
            privateKeyFile.writeText(obj.getString("private_key"))
            publicKeyFile.writeText(obj.getString("public_key"))
        }

        // Restore repo prefs
        prefs.edit()
            .putString("owner", obj.optString("owner", ""))
            .putString("repo", obj.optString("repo", ""))
            .putString("branch", obj.optString("branch", "main"))
            .putString("message", obj.optString("message", "Upload project zip from Android"))
            .apply()

        AppLog.append(
            this,
            logTag,
            "Imported backup repo details: ${obj.optString("owner", "")}/${obj.optString("repo", "")} branch=${obj.optString("branch", "main")}"
        )
    }

    private fun ensureSshKeypair(): String {
        if (privateKeyFile.exists() && publicKeyFile.exists() && keyTypeFile.exists()) {
            return getOpenSshPublicKey()
        }

        // Generate a key using JSch (mwiede fork supports modern rsa-sha2 signatures on GitHub).
        val jsch = JSch()
        val kp = KeyPair.genKeyPair(jsch, KeyPair.RSA, 3072)
        closing({ openFileOutput(privateKeyFile) }) { out -> kp.writePrivateKey(out) }
        closing({ openFileOutput(publicKeyFile) }) { out -> kp.writePublicKey(out, "irvan-trae-app") }
        keyTypeFile.writeText("RSA")
        kp.dispose()

        return getOpenSshPublicKey()
    }

    private fun getOpenSshPublicKey(): String = publicKeyFile.readText().trim()

    private fun unzipFromUri(uri: Uri, targetDir: File) {
        val stream = openInputStreamFor(this, uri) ?: throw IOException("Unable to read ZIP from picker.")
        closing({ stream }) { input ->
            closing({ ZipInputStream(input) }) { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    if (name.startsWith("__MACOSX/") || name.contains("../")) {
                        zis.closeEntry()
                        continue
                    }
                    val outFile = File(targetDir, name)
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile.mkdirs()
                        closing({ openFileOutput(outFile) }) { fos ->
                            zis.copyTo(fos)
                        }
                    }
                    zis.closeEntry()
                }
            }
        }
    }

    private fun copyDirIntoRepo(source: File, repoRoot: File) {
        source.walkTopDown().forEach { f ->
            val rel = f.relativeTo(source).path
            if (rel.isEmpty()) return@forEach
            if (rel.startsWith(".git/")) return@forEach
            val dest = File(repoRoot, rel)
            if (f.isDirectory) {
                dest.mkdirs()
            } else {
                dest.parentFile.mkdirs()
                closing({ f.inputStream() }) { input ->
                    closing({ openFileOutput(dest) }) { output -> input.copyTo(output) }
                }
            }
        }
    }

    private fun gitPushDirectoryOverSsh(
        owner: String,
        repo: String,
        branch: String,
        commitMessage: String,
        sourceDir: File,
        repoDir: File
    ) {
        // JGit expects a "user home" directory. On Android this property may be missing,
        // causing errors like "IllegalArgumentException: No user home".
        ensureJGitUserHome()

        val remoteUrl = remoteUrlFor(owner, repo)

        val sshFactory = object : JschConfigSessionFactory() {
            override fun configure(hc: OpenSshConfig.Host?, session: Session) {
                // Hackathon convenience: do not fail on unknown host keys.
                session.setConfig("StrictHostKeyChecking", "no")
            }

            override fun createDefaultJSch(fs: org.eclipse.jgit.util.FS?): JSch {
                val jsch = super.createDefaultJSch(fs)
                // Use the key generated by the app.
                jsch.addIdentity(privateKeyFile.absolutePath)
                return jsch
            }
        }

        val transportConfigCallback = TransportConfigCallback { transport: Transport ->
            // Increase network timeout: the first push can be large and slow on mobile networks.
            transport.timeout = 180
            if (transport is SshTransport) {
                transport.sshSessionFactory = sshFactory
            }
        }

        // IMPORTANT: for a brand-new repo, HEAD is "unborn" until the first commit.
        // Creating/checking out a branch before the first commit can fail with:
        // "Ref HEAD cannot be resolved". So we set the initial branch at init time.
        val git = Git.init()
            .setDirectory(repoDir)
            .setInitialBranch(branch)
            .call()

        val cfg = git.repository.config
        cfg.setString("remote", "origin", "url", remoteUrl)
        cfg.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*")
        // Make the local branch track origin/<branch> so pull/rebase knows what to do.
        cfg.setString("branch", branch, "remote", "origin")
        cfg.setString("branch", branch, "merge", "refs/heads/$branch")
        cfg.save()

        // Fetch first so we can:
        // 1) base our local branch on the latest origin/<branch>
        // 2) provide good diagnostics if the push is rejected (e.g., non-fast-forward).
        try {
            git.fetch()
                .setRemote("origin")
                .setTransportConfigCallback(transportConfigCallback)
                .setTimeout(180)
                .call()
        } catch (e: Exception) {
            // Not fatal for push, but useful to know.
            AppLog.appendException(this, logTag, "Fetch failed (diagnostics may be limited)", e)
        }

        val remoteRef = git.repository.findRef("refs/remotes/origin/$branch")
        if (remoteRef != null) {
            AppLog.append(this, logTag, "Remote branch found: origin/$branch = ${remoteRef.objectId.name.take(10)}")
            try {
                // Force local branch to point to origin/<branch> (equivalent to: git checkout -B <branch> origin/<branch>)
                git.checkout()
                    .setName(branch)
                    .setCreateBranch(true)
                    .setForce(true)
                    .setStartPoint("refs/remotes/origin/$branch")
                    .call()
            } catch (e: Exception) {
                AppLog.appendException(this, logTag, "Failed to reset local branch to origin/$branch", e)
            }
        } else {
            AppLog.append(this, logTag, "Remote branch origin/$branch not found (new branch push)")
        }

        // Make repo contents match the ZIP:
        // remove files that exist in the repo but not in the ZIP (common when starting from origin/<branch>).
        repoDir.listFiles().forEach { f ->
            if (f.name == ".git") return@forEach
            f.deleteRecursively()
        }

        // Copy unzipped contents into the repo working tree
        copyDirIntoRepo(sourceDir, repoDir)

        git.add().addFilepattern(".").call()

        val st = git.status().call()
        AppLog.append(
            this,
            logTag,
            "Git status: added=${st.added.size} changed=${st.changed.size} modified=${st.modified.size} removed=${st.removed.size} untracked=${st.untracked.size}"
        )
        // Allow empty commits in case the ZIP had no files or only ignored paths.
        val committed: RevCommit = git.commit().setAllowEmpty(true).setMessage(commitMessage).call()
        AppLog.append(this, logTag, "Created commit ${committed.name.take(10)} on branch $branch")

        // Diagnostics: compare local vs remote branch tips (ahead/behind + fast-forward possibility).
        // The commit above created the local branch, so its tip always resolves.
        val localId = git.repository.resolve("refs/heads/$branch")
        val remoteId = git.repository.resolve("refs/remotes/origin/$branch")
        AppLog.append(this, logTag, "Local $branch tip: ${localId.name.take(10)}")
        if (remoteId != null) {
            AppLog.append(this, logTag, "Remote origin/$branch tip: ${remoteId.name.take(10)}")
        } else {
            AppLog.append(this, logTag, "Remote origin/$branch tip: (not found)")
        }
        if (remoteId != null) {
            closing({ RevWalk(git.repository) }) { walk ->
                val localCommit = walk.parseCommit(localId)
                val remoteCommit = walk.parseCommit(remoteId)
                val ahead = RevWalkUtils.count(walk, localCommit, remoteCommit)
                val behind = RevWalkUtils.count(walk, remoteCommit, localCommit)
                val fastForwardPossible = walk.isMergedInto(remoteCommit, localCommit)
                AppLog.append(
                    this,
                    logTag,
                    "Ahead/behind vs origin/$branch: ahead=$ahead behind=$behind fastForwardPossible=$fastForwardPossible"
                )
            }
        }

        // The branch was reset onto origin/<branch> a moment ago, so a pull here would rebase this
        // one commit onto the commit it already sits on: a no-op that cannot fail. It is not done,
        // and the push below is what reports a remote that moved in between.


        val results = git.push()
            .setRemote("origin")
            .setTransportConfigCallback(transportConfigCallback)
            .setTimeout(180)
            .setRefSpecs(org.eclipse.jgit.transport.RefSpec(Constants.R_HEADS + branch + ":" + Constants.R_HEADS + branch))
            .call()

        // Log remote update details (useful when users think push succeeded but nothing changed).
        for (res in results) {
            for (u in res.remoteUpdates) {
                AppLog.append(this, logTag, "Remote update ${u.remoteName}: ${u.status} ${u.message ?: ""}".trim())
            }
        }

        // Treat non-OK statuses as a failure. Otherwise the UI may incorrectly say "success"
        // even if the remote rejected the update (e.g., REJECTED_NONFASTFORWARD).
        val rejected = results
            .flatMap { it.remoteUpdates }
            .firstOrNull { isRejection(it.status) }
        if (rejected != null) {
            throw TransportException(rejectionText(rejected.remoteName, rejected.status.toString(), rejected.message))
        }

        git.close()
    }

    private fun ensureJGitUserHome() {
        val home = System.getProperty("user.home")
        if (home.isNullOrBlank()) {
            // Use app-private storage as a safe home directory substitute.
            System.setProperty("user.home", filesDir.absolutePath)
        }
    }

}
