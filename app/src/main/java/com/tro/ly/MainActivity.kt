package com.tro.ly
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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
        lab("TRẠNG THÁI").textSize = 18f
        st = lab("")
        lab("CÀI ĐẶT").textSize = 18f
        lab("Tên trợ lý (từ tiếng Việt phổ thông)"); val name = edit(p.getString("name", "")!!, "ví dụ: bống")
        lab("Câu trả lời khi được gọi tên"); val greet = edit(p.getString("greet", "Dạ, mình đây")!!, "Dạ, mình đây")
        val thr = seek(30, 80, (p.getFloat("thr", 0.55f) * 100).toInt()) { "Độ khắt khe nhận giọng chủ: $it (thấp = chặt hơn, dễ từ chối)" }
        val wait = seek(4, 15, p.getInt("wait", 8)) { "Thời gian chờ lệnh sau khi gọi tên: $it giây" }
        val hint = CheckBox(this).apply { text = "Báo bằng giọng khi nghe không rõ tên/lệnh hoặc phát âm sai"; isChecked = p.getBoolean("hint", true) }
        l.addView(hint)
        lab("Tên gọi app để lệnh \"mở …\" (mỗi dòng: tên=gói app, nhiều cách gọi ngăn bằng dấu |)")
        val apps = edit(p.getString("apps", Def.APPS)!!, "zalo|da lo=com.zing.zalo", true)
        lab("App cho phép trợ lý điều khiển/điền chữ (mỗi dòng 1 gói app)"); val allow = edit(p.getString("allow", Def.ALLOW)!!, "com.zing.zalo", true)
        btn("LƯU & ÁP DỤNG") {
            p.edit().putString("name", name.text.toString().trim().lowercase()).putString("greet", greet.text.toString().trim())
                .putFloat("thr", thr.progress / 100f).putInt("wait", wait.progress).putBoolean("hint", hint.isChecked)
                .putString("apps", apps.text.toString()).putString("allow", allow.text.toString()).apply()
            ControlService.inst?.applyAllowed()
            stopService(Intent(this, VoiceService::class.java))
            startSvc(null)
            Toast.makeText(this, "Đã lưu. Nếu đổi tên, hãy thu lại giọng.", Toast.LENGTH_LONG).show()
        }
        lab("CÁC BƯỚC THIẾT LẬP").textSize = 18f
        btn("1) Thu giọng chủ nhân (đọc tên 5 lần)") { startSvc("ENROLL") }
        btn("2) Cấp quyền Trợ năng") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("3) Tắt tối ưu pin cho app") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        btn("4) Cấp quyền hiển thị trên ứng dụng khác") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        btn("Thử mở Zalo ngay") { tryOpen("com.zing.zalo") }
        btn("Thử mở YouTube ngay") { tryOpen("com.google.android.youtube") }
        btn("Bật nghe") { startSvc(null) }
        btn("Dừng nghe") { stopService(Intent(this, VoiceService::class.java)) }
        lab("Máy Vivo: ngoài các bước trên, hãy tìm trong Cài đặt các mục tương tự: Pin > cho phép app chạy nền/không hạn chế; Quyền > Tự khởi động; Quyền khác > Hiển thị cửa sổ bật lên khi chạy nền. Nên khóa app trong màn hình đa nhiệm.")
        setContentView(ScrollView(this).apply { addView(l) })
    }
    private fun startSvc(action: String?) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            Toast.makeText(this, "Hãy cho phép micro rồi bấm lại", Toast.LENGTH_LONG).show(); return
        }
        val i = Intent(this, VoiceService::class.java); if (action != null) i.action = action
        startForegroundService(i)
    }
    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { refresh(); h.postDelayed(this, 1500) } }
    private fun refresh() {
        val p = getSharedPreferences("p", 0)
        st.text = "Trợ năng: " + (if (ControlService.inst != null) "ĐÃ BẬT" else "CHƯA BẬT") +
            "\nHiển thị trên app khác: " + (if (Settings.canDrawOverlays(this)) "ĐÃ BẬT" else "CHƯA BẬT") +
            "\nĐã thu giọng chủ: " + (if (p.getString("owner", null) != null) "RỒI" else "CHƯA") +
            "\nGiọng đọc: " + p.getString("ttsinfo", "-") +
            "\nNghe được: " + p.getString("heard", "-") + "\nTrợ lý nói: " + p.getString("said", "-")
    }
    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }
    private fun tryOpen(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) Toast.makeText(this, "Máy chưa cài hoặc không thấy: $pkg", Toast.LENGTH_LONG).show() else startActivity(i)
    }
}
