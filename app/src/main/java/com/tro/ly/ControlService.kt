package com.tro.ly
import android.accessibilityservice.AccessibilityService
import android.content.SharedPreferences
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as N

class ControlService : AccessibilityService() {
    companion object {
        var inst: ControlService? = null
        @Volatile var lastPkg: String? = null
        @Volatile var lastTime = 0L
    }
    override fun onServiceConnected() { inst = this; applyAllowed() }
    override fun onUnbind(intent: android.content.Intent?): Boolean { inst = null; return super.onUnbind(intent) }
    override fun onDestroy() { inst = null; super.onDestroy() }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e != null && e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            lastPkg = e.packageName?.toString(); lastTime = System.currentTimeMillis()
        }
    }
    override fun onInterrupt() {}

    fun applyAllowed() {
        val info = serviceInfo ?: return
        val l = Def.sel(getSharedPreferences("p", 0)).keys.toList()
        info.packageNames = (if (l.isEmpty()) listOf("none.none") else l).toTypedArray()
        serviceInfo = info
    }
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
        val root = rootInActiveWindow ?: return false
        val exact = Regex("(?i)^(gửi|send)$")
        val bad = Regex("(?i)image|photo|file|sticker|voice|gif|media|attach")
        var btn = find(root) { n -> n.isClickable && exact.matches((n.contentDescription ?: n.text ?: "").toString().trim()) }
        if (btn == null) btn = find(root) { n ->
            val id = n.viewIdResourceName ?: ""
            n.isClickable && id.contains("send", true) && !bad.containsMatchIn(id) }
        return btn?.performAction(N.ACTION_CLICK) == true
    }
}

object Def {
    const val DEFSEL = "com.zing.zalo=\ncom.google.android.youtube=\ncom.zing.mp3=\ncom.spotify.music="
    // Danh sách app được tích chọn: gói app -> tên gọi riêng của chủ nhân
    fun sel(p: SharedPreferences): Map<String, String> = p.getString("sel", DEFSEL)!!.lines().mapNotNull {
        val i = it.indexOf('='); if (i > 0) it.substring(0, i).trim() to it.substring(i + 1).trim() else null }.toMap()
}
