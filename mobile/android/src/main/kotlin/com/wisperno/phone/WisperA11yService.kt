package com.wisperno.phone

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Lets the floating bubble type into whatever box you are in.
 * It only remembers which app is in front (to pick chat or normal style) and only acts when a
 * bubble dictation finishes. It never reads, logs or stores screen content.
 */
class WisperA11yService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != packageName && pkg != "com.android.systemui") frontApp = pkg
    }

    /** Puts [text] at the cursor of the focused text box. Returns false if there isn't one. */
    fun insert(text: String, smartSpacing: Boolean): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable) return false
        val current = node.text?.toString() ?: ""
        val showingHint = node.isShowingHintText
        val existing = if (showingHint) "" else current
        var start = node.textSelectionStart
        var end = node.textSelectionEnd
        if (start < 0 || end < 0 || start > existing.length || end > existing.length) { start = existing.length; end = start }
        val piece = if (smartSpacing) Spacing.join(existing.substring(0, minOf(start, end)), text) else text

        val from = minOf(start, end); val to = maxOf(start, end)

        /** Writes the whole box, with ours spliced in at the cursor. */
        fun write(): Boolean {
            val merged = existing.substring(0, from) + piece + existing.substring(to)
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, merged) }
            if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from + piece.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, from + piece.length)
            }
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            return true
        }

        // An empty box has no formatting to lose, and this leaves your clipboard alone (no "copied" pop-up).
        if (existing.isEmpty() && write()) return true

        // Otherwise paste: it keeps the app's own undo, formatting and cursor handling.
        val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val saved = try { clip.primaryClip } catch (e: Exception) { null }
        val mine = ClipData.newPlainText("Wisperno", piece)
        if (Build.VERSION.SDK_INT >= 33) mine.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) // no preview of your words on screen
        }
        clip.setPrimaryClip(mine)
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            // give your old clipboard back once the app has taken the paste
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (saved != null) clip.setPrimaryClip(saved)
                    else if (Build.VERSION.SDK_INT >= 28) clip.clearPrimaryClip()
                } catch (_: Exception) {}
            }, 600)
            return true
        }
        return write() // if this fails too, the text stays on the clipboard so you can paste it yourself
    }

    companion object {
        @Volatile var instance: WisperA11yService? = null
        @Volatile var frontApp: String = ""
    }
}
