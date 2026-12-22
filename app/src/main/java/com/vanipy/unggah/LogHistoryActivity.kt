package com.vanipy.unggah

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class LogHistoryActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_log_history)

        val logText = findViewById<TextView>(R.id.logText)

        fun refresh() {
            offTheMainThread({ AppLog.readAll(this) }) { content ->
                logText.text = content.ifBlank { "(no logs yet)" }
            }
        }

        findViewById<Button>(R.id.copyAllButton).setOnClickListener {
            val text = logText.text.toString()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Unggah logs", text))
        }

        findViewById<Button>(R.id.clearButton).setOnClickListener {
            offTheMainThread({ AppLog.clear(this) }) { refresh() }
        }

        refresh()
    }

    /**
     * The log lives in a file, so reading it and clearing it happen off the main thread and the
     * answer comes back to it. A plain thread is enough for one file and one answer, and it keeps
     * the screen free of a coroutine whose suspended path nothing can take.
     */
    private fun <T> offTheMainThread(work: () -> T, then: (T) -> Unit) {
        Thread {
            val result = work()
            runOnUiThread { then(result) }
        }.start()
    }
}
