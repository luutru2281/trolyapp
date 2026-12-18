package com.tro.ly
import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as N

class ControlService : AccessibilityService() {
    companion object { var inst: ControlService? = null }
    override fun onServiceConnected() { inst = this; applyAllowed() }
    fun applyAllowed() {
        val l = getSharedPreferences("p", 0).getString("allow", Def.ALLOW)!!.lines().map { it.trim() }.filter { it.isNotEmpty() }
        serviceInfo = serviceInfo.apply { packageNames = (if (l.isEmpty()) listOf("none.none") else l).toTypedArray() }
    }
    override fun onDestroy() { inst = null; super.onDestroy() }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun find(n: N?, ok: (N) -> Boolean): N? {
        if (n == null) return null
        if (ok(n)) return n
        for (i in 0 until n.childCount) find(n.getChild(i), ok)?.let { return it }
        return null
    }
    // Điền văn bản vào ô soạn tin (không tự gửi)
    fun fill(text: String): Boolean {
        val box = find(rootInActiveWindow) { it.isEditable || it.actionList.any { a -> a.id == N.ACTION_SET_TEXT } } ?: return false
        val b = Bundle(); b.putCharSequence(N.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return box.performAction(N.ACTION_SET_TEXT, b)
    }
    // Chỉ gọi khi chủ nhân đã nói "gửi"
    fun send(): Boolean {
        val re = Regex("(?i)^(gửi|send)$")
        val btn = find(rootInActiveWindow) { n ->
            n.isClickable && re.matches((n.contentDescription ?: n.text ?: "").toString().trim())
        } ?: return false
        return btn.performAction(N.ACTION_CLICK)
    }
}

object Def {
    const val APPS = "youtube=com.google.android.youtube\nzalo=com.zing.zalo\nnhac=com.zing.mp3"
    const val ALLOW = "com.zing.zalo\ncom.google.android.youtube\ncom.zing.mp3\ncom.spotify.music"
}
