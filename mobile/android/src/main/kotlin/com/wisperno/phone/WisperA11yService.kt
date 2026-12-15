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
 * bubble dictation finishes, or when you tap a rewrite in the bubble's panel: then it reads the box
 * you're in so the laptop can rewrite it. It never logs or stores screen content.
 */
class WisperA11yService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != packageName && pkg != "com.android.systemui") frontApp = pkg
    }

    /** What a rewrite works on: the selected part of the focused box, or all of it. */
    class Target(val node: AccessibilityNodeInfo, private val whole: String, val from: Int, val to: Int) {
        val text get() = whole.substring(from, to)
        val before get() = whole.substring(0, from)
        val after get() = whole.substring(to)
        fun unchanged() = node.refresh() && node.text?.toString() == whole
    }

    fun target(): Target? {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return null
        if (!node.isEditable || node.isPassword || node.isShowingHintText) return null
        val whole = node.text?.toString() ?: return null
        var from = minOf(node.textSelectionStart, node.textSelectionEnd)
        var to = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (from < 0 || to > whole.length || from == to) { from = 0; to = whole.length }
        return if (whole.substring(from, to).isBlank()) null else Target(node, whole, from, to)
    }

    /** Puts [text] where [target] was. False if the box has changed or won't take it. */
    fun replace(target: Target, text: String): Boolean {
        if (!target.unchanged()) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, target.before + text + target.after)
        }
        if (!target.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val at = target.from + text.length
        target.node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at)
        })
        return true
    }

    /** Undo: finds [from] in the focused box and puts [to] in its place. False if the box no longer holds it. */
    fun swap(from: String, to: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable || node.isPassword || node.isShowingHintText) return false
        val whole = node.text?.toString() ?: return false
        val at = whole.indexOf(from)
        if (at < 0) return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, whole.substring(0, at) + to + whole.substring(at + from.length))
        }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val end = at + to.length
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, end)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        })
        return true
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

        val copy = Prefs(this).copyDictation
        val clip = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        // Typed straight into the box: your clipboard is never touched (no "copied" pop-up, nothing in clipboard history).
        if (write()) {
            if (copy) clip.setPrimaryClip(ClipData.newPlainText("Wisperno", text))
            return true
        }

        // The app wouldn't take typed text: paste it instead. That does use the clipboard, so your old one is put back.
        val saved = try { clip.primaryClip } catch (e: Exception) { null }
        val mine = ClipData.newPlainText("Wisperno", piece)
        if (Build.VERSION.SDK_INT >= 33) mine.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) // no preview of your words on screen
        }
        clip.setPrimaryClip(mine)
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            // give your old clipboard back once the app has taken the paste
            if (!copy) Handler(Looper.getMainLooper()).postDelayed({
                try {
                    if (saved != null) clip.setPrimaryClip(saved)
                    else if (Build.VERSION.SDK_INT >= 28) clip.clearPrimaryClip()
                } catch (_: Exception) {}
            }, 600)
            return true
        }
        return false // the text is on the clipboard, so you can paste it yourself
    }

    companion object {
        @Volatile var instance: WisperA11yService? = null
        @Volatile var frontApp: String = ""
    }
}
