package com.tro.ly
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
    private lateinit var st: TextView
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
        val p = getSharedPreferences("p", 0)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 60, 40, 60) }
        fun lab(t: String) = TextView(this).apply { text = t; textSize = 15f; setPadding(0, 28, 0, 4) }.also { l.addView(it) }
        fun edit(v: String, h: String, multi: Boolean = false) = EditText(this).apply {
            setText(v); hint = h; if (multi) { minLines = 3; gravity = Gravity.TOP } }.also { l.addView(it) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }.also { l.addView(it) }
        fun seek(mn: Int, mx: Int, cur: Int, fmt: (Int) -> String): SeekBar {
            val t = lab(fmt(cur))
            val sb = SeekBar(this).apply { min = mn; max = mx; progress = cur
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { t.text = fmt(v) }
                    override fun onStartTrackingTouch(b: SeekBar?) {}
                    override fun onStopTrackingTouch(b: SeekBar?) {} }) }
            l.addView(sb); return sb
        }
        lab("CÀI ĐẶT").textSize = 20f
        st = lab("")
        lab("Tên trợ lý (từ tiếng Việt phổ thông)"); val name = edit(p.getString("name", "")!!, "ví dụ: bống")
        lab("Câu trả lời khi được gọi tên"); val greet = edit(p.getString("greet", "Dạ, mình đây")!!, "Dạ, mình đây")
        val thr = seek(30, 80, (p.getFloat("thr", 0.55f) * 100).toInt()) { "Độ khắt khe nhận giọng chủ: $it (thấp = chặt hơn, dễ từ chối)" }
        val wait = seek(4, 15, p.getInt("wait", 8)) { "Thời gian chờ lệnh sau khi gọi tên: $it giây" }
        lab("Tên gọi app để lệnh \"mở …\" (mỗi dòng: tên=gói app)"); val apps = edit(p.getString("apps", Def.APPS)!!, "zalo=com.zing.zalo", true)
        lab("App cho phép trợ lý điều khiển/điền chữ (mỗi dòng 1 gói app)"); val allow = edit(p.getString("allow", Def.ALLOW)!!, "com.zing.zalo", true)
        btn("LƯU & ÁP DỤNG") {
            p.edit().putString("name", name.text.toString().trim().lowercase()).putString("greet", greet.text.toString().trim())
                .putFloat("thr", thr.progress / 100f).putInt("wait", wait.progress)
                .putString("apps", apps.text.toString()).putString("allow", allow.text.toString()).apply()
            ControlService.inst?.applyAllowed()
            stopService(Intent(this, VoiceService::class.java))
            startForegroundService(Intent(this, VoiceService::class.java))
            Toast.makeText(this, "Đã lưu. Nếu đổi tên, hãy thu lại giọng.", Toast.LENGTH_LONG).show()
        }
        lab("CÁC BƯỚC THIẾT LẬP").textSize = 18f
        btn("1) Thu giọng chủ nhân (đọc tên 5 lần)") { startForegroundService(Intent(this, VoiceService::class.java).setAction("ENROLL")) }
        btn("2) Cấp quyền Trợ năng") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("3) Tắt tối ưu pin cho app") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        btn("4) Cấp quyền hiển thị trên ứng dụng khác") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        btn("Bật nghe") { startForegroundService(Intent(this, VoiceService::class.java)) }
        btn("Dừng nghe") { stopService(Intent(this, VoiceService::class.java)) }
        setContentView(ScrollView(this).apply { addView(l) })
    }
    override fun onResume() {
        super.onResume()
        st.text = "Trợ năng: " + (if (ControlService.inst != null) "ĐÃ BẬT" else "CHƯA BẬT") +
            "\nHiển thị trên app khác: " + (if (Settings.canDrawOverlays(this)) "ĐÃ BẬT" else "CHƯA BẬT")
    }
}
