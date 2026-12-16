package com.wisperno.phone

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.ScrollView
import android.widget.Toast

/**
 * "Wisperno" in the menu that appears when you select text in any app: pick a transform and the selection
 * is rewritten in place (or copied, where the text can't be changed).
 */
class RewriteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty()
        val readOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        if (text.isBlank()) return finish()

        val d = { v: Int -> Ui.dp(this, v) }
        val column = Ui.vertical(this).apply { setPadding(d(16), d(16), d(16), d(16)) }
        column.addView(Ui.text(this, "Rewrite with", 20f, Ui.PAPER).apply { typeface = Ui.serif(this@RewriteActivity) })
        val status = Ui.text(this, "“${text.trim().take(80)}”", 13f, Ui.MUTED).apply { maxLines = 2 }
        column.addView(status, Ui.lp(top = d(4), bottom = d(4)))

        var busy = false
        fun list() {
            while (column.childCount > 2) column.removeViewAt(2)
            val items = Transforms.all(this)
            if (items.isEmpty()) status.text = "No transforms yet. Open Wisperno once with your laptop on."
            items.forEach { t ->
                column.addView(Ui.pill(this, t.name) {
                    if (busy) return@pill
                    busy = true
                    status.text = "${t.name}…"
                    Transforms.rewrite(this, text, t.id) { out, error ->
                        busy = false
                        if (out == null) { status.text = error; return@rewrite }
                        if (readOnly) {
                            getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(ClipData.newPlainText("Wisperno", out))
                            Toast.makeText(this, "Copied the new text", Toast.LENGTH_SHORT).show()
                        } else {
                            RewriteUndo.remember(text, out)
                            setResult(RESULT_OK, Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, out))
                        }
                        finish()
                    }
                }, Ui.lp(top = d(8)))
            }
        }
        list()
        setContentView(ScrollView(this).apply { addView(column) })
    }
}
