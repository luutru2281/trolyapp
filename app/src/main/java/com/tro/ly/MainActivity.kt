package com.tro.ly
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {
    private lateinit var p: SharedPreferences
    private lateinit var st: TextView
    private lateinit var appBox: LinearLayout
    private val panes = ArrayList<View>()
    private val rows = ArrayList<Triple<String, CheckBox, EditText>>()
    private val rowViews = ArrayList<Pair<String, View>>()
    private var loaded = false
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable { override fun run() { refresh(); h.postDelayed(this, 1500) } }

    private fun col() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 24, 32, 64) }
    private fun LinearLayout.lab(t: String) = TextView(context).apply { text = t; textSize = 15f; setPadding(0, 24, 0, 4) }.also { addView(it) }
    private fun LinearLayout.btn(t: String, f: () -> Unit) = Button(context).apply { text = t; setOnClickListener { f() } }.also { addView(it) }
    private fun LinearLayout.edit(v: String, hnt: String, multi: Boolean = false) = EditText(context).apply {
        setText(v); hint = hnt; if (multi) { minLines = 3; gravity = Gravity.TOP } }.also { addView(it) }
    private fun LinearLayout.seek(mn: Int, mx: Int, cur: Int, fmt: (Int) -> String): SeekBar {
        val t = lab(fmt(cur))
        val sb = SeekBar(context).apply { min = mn; max = mx; progress = cur
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar?, v: Int, u: Boolean) { t.text = fmt(v) }
                override fun onStartTrackingTouch(b: SeekBar?) {}
                override fun onStopTrackingTouch(b: SeekBar?) {} }) }
        addView(sb); return sb
    }
    private fun scroll(c: LinearLayout): View = ScrollView(this).apply { addView(c) }
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
        p = getSharedPreferences("p", 0)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(8, 40, 8, 8) }
        val frame = FrameLayout(this)
        val names = listOf("Chính", "Ứng dụng", "Cài đặt", "Trạng thái")
        listOf(mainPane(), appsPane(), settingsPane(), statusPane()).forEachIndexed { i, v ->
            panes.add(v); frame.addView(v); v.visibility = if (i == 0) View.VISIBLE else View.GONE }
        names.forEachIndexed { i, n ->
            bar.addView(Button(this).apply { text = n; textSize = 12f; setOnClickListener {
                panes.forEachIndexed { j, v -> v.visibility = if (j == i) View.VISIBLE else View.GONE }
                if (i == 1) ensureApps(); if (i == 3) refresh() } },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(bar); root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    // ---------- Dịch vụ ----------
    private fun startSvc(action: String?) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1); toast("Hãy cho phép micro rồi bấm lại"); return }
        p.edit().putBoolean("on", true).apply()
        val i = Intent(this, VoiceService::class.java); if (action != null) i.action = action
        startForegroundService(i)
    }
    private fun stopSvc() { p.edit().putBoolean("on", false).apply(); stopService(Intent(this, VoiceService::class.java)) }
    private fun restartIfOn() { if (p.getBoolean("on", false)) { stopService(Intent(this, VoiceService::class.java)); startSvc(null) } }
    private fun setMode(m: String) { p.edit().putString("mode", m).apply(); stopService(Intent(this, VoiceService::class.java)); startSvc(null)
        toast(if (m == "interp") "Đã bật chế độ thông dịch" else "Đã bật chế độ gọi app và trò chuyện") }

    // ---------- Tab Chính ----------
    private fun mainPane(): View = scroll(col().apply {
        lab("CHẾ ĐỘ").textSize = 18f
        btn("🎙 Gọi app & trò chuyện (gọi tên rồi ra lệnh)") { setMode("assist") }
        btn("🌐 Thông dịch Anh ⇄ Việt") { setMode("interp") }
        lab("Hướng dịch (khi ở chế độ thông dịch)")
        btn("Nghe tiếng Anh → đọc tiếng Việt") { p.edit().putString("dir", "en-vi").apply(); restartIfOn(); toast("Anh → Việt") }
        btn("Nghe tiếng Việt → đọc tiếng Anh") { p.edit().putString("dir", "vi-en").apply(); restartIfOn(); toast("Việt → Anh") }
        btn("Tự đổi qua lại mỗi lượt nói (hai người trò chuyện)") { p.edit().putString("dir", "auto").apply(); restartIfOn(); toast("Tự đổi hướng") }
        lab("ĐIỀU KHIỂN").textSize = 18f
        btn("Bật nghe") { startSvc(null) }
        btn("Dừng nghe") { stopSvc() }
        lab("THIẾT LẬP LẦN ĐẦU").textSize = 18f
        btn("1) Thu giọng chủ nhân (đọc tên 8 lần)") { startSvc("ENROLL") }
        btn("2) Cấp quyền Trợ năng") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        btn("3) Tắt tối ưu pin cho app") { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }
        btn("4) Cấp quyền hiển thị trên ứng dụng khác") { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        lab("Máy Vivo: tìm thêm trong Cài đặt các mục: Pin > cho phép chạy nền/không hạn chế; Quyền > Tự khởi động; Quyền khác > Hiển thị cửa sổ bật lên khi chạy nền. Nên khóa app trong màn hình đa nhiệm.")
    })

    // ---------- Tab Ứng dụng ----------
    private fun appsPane(): View {
        val c = col()
        c.lab("Tích chọn ứng dụng mà trợ lý được phép mở và điều khiển. Ô bên dưới tên app là tên gọi riêng do bạn đặt (nhiều tên ngăn bằng dấu |). Ví dụ: Zalo → \"da lo|chat\".")
        val search = EditText(this).apply { hint = "Tìm ứng dụng…"; setSingleLine() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(e: Editable?) {
                val q = (e?.toString() ?: "").lowercase().trim()
                rowViews.forEach { it.second.visibility = if (q.isEmpty() || it.first.contains(q)) View.VISIBLE else View.GONE } }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c2: Int) {}
        })
        c.addView(search)
        c.btn("LƯU DANH SÁCH ỨNG DỤNG") { saveApps() }
        appBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        c.addView(appBox)
        return scroll(c)
    }
    private fun ensureApps() {
        if (loaded) return; loaded = true; toast("Đang tải danh sách ứng dụng…")
        Thread {
            val pm = packageManager; val sel = Def.sel(p)
            val li = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            val items = li.map { it.activityInfo.packageName to it }.distinctBy { it.first }.filter { it.first != packageName }
                .map { Triple(it.first, it.second.loadLabel(pm).toString(), it.second.loadIcon(pm)) }
                .sortedWith(compareBy<Triple<String, String, Drawable>>({ !sel.containsKey(it.first) }, { it.second.lowercase() }))
            runOnUiThread { items.forEach { addRow(it.first, it.second, it.third, sel) } }
        }.start()
    }
    private fun addRow(pkg: String, label: String, icon: Drawable, sel: Map<String, String>) {
        val d = resources.displayMetrics.density
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        val cb = CheckBox(this).apply { isChecked = sel.containsKey(pkg) }
        val img = ImageView(this).apply { setImageDrawable(icon) }
        val vb = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        vb.addView(TextView(this).apply { text = label; textSize = 15f })
        val al = EditText(this).apply { setText(sel[pkg] ?: ""); hint = "Tên gọi của bạn (tuỳ chọn)"; textSize = 13f; setSingleLine() }
        vb.addView(al)
        row.addView(cb); row.addView(img, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()))
        row.addView(vb, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        appBox.addView(row); rows.add(Triple(pkg, cb, al)); rowViews.add(label.lowercase() to row)
    }
    private fun saveApps() {
        if (!loaded || rows.isEmpty()) { toast("Danh sách chưa tải xong, đợi một chút rồi lưu lại"); return }
        val s = rows.filter { it.second.isChecked }.joinToString("\n") { it.first + "=" + it.third.text.toString().trim().replace("\n", " ") }
        p.edit().putString("sel", s).apply(); ControlService.inst?.applyAllowed(); restartIfOn()
        toast("Đã lưu ${rows.count { it.second.isChecked }} ứng dụng")
    }

    // ---------- Tab Cài đặt ----------
    private fun settingsPane(): View {
        val c = col()
        c.lab("Tên trợ lý (từ tiếng Việt phổ thông)"); val name = c.edit(p.getString("name", "")!!, "ví dụ: bống")
        c.lab("Câu đáp khi được gọi tên (để trống = tự nói đa dạng, giống người thật)"); val greet = c.edit(p.getString("greet", "")!!, "để trống cho tự nhiên")
        val lock = CheckBox(this).apply { text = "Chỉ nghe giọng chính chủ khi gọi tên"; isChecked = p.getBoolean("lock", true) }; c.addView(lock)
        val thr = c.seek(30, 95, (p.getFloat("thr", 0.65f) * 100).toInt()) { "Độ khắt khe nhận giọng chủ: $it (cao = dễ nhận hơn, thấp = chặt hơn)" }
        val hint = CheckBox(this).apply { text = "Báo bằng giọng khi nghe không rõ tên/lệnh"; isChecked = p.getBoolean("hint", true) }; c.addView(hint)
        c.lab("Ngôn ngữ nghe lệnh")
        val sp = Spinner(this); sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, arrayOf("Tiếng Việt (nghe cả từ tiếng Anh)", "English"))
        sp.setSelection(if (p.getString("lang", "vi-VN") == "vi-VN") 0 else 1); c.addView(sp)
        val rate = c.seek(60, 140, (p.getFloat("rate", 1.0f) * 100).toInt()) { "Tốc độ nói của trợ lý: $it%" }
        c.lab("Khóa Gemini (miễn phí) để trò chuyện, tra Google và thông dịch. Lấy tại aistudio.google.com/apikey")
        val key = c.edit(p.getString("gkey", "")!!, "dán khóa vào đây")
        key.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        c.lab("Tên mô hình Gemini (để trống = gemini-flash-latest)"); val model = c.edit(p.getString("gmodel", "")!!, "gemini-flash-latest")
        c.btn("LƯU & ÁP DỤNG") {
            p.edit().putString("name", name.text.toString().trim().lowercase()).putString("greet", greet.text.toString().trim())
                .putBoolean("lock", lock.isChecked).putFloat("thr", thr.progress / 100f).putBoolean("hint", hint.isChecked)
                .putString("lang", if (sp.selectedItemPosition == 0) "vi-VN" else "en-US").putFloat("rate", rate.progress / 100f)
                .putString("gkey", key.text.toString().trim()).putString("gmodel", model.text.toString().trim()).apply()
            restartIfOn(); toast("Đã lưu. Nếu đổi tên, hãy thu lại giọng.")
        }
        return scroll(c)
    }

    // ---------- Tab Trạng thái ----------
    private fun statusPane(): View {
        val c = col()
        st = c.lab("")
        c.btn("Thử mở Zalo ngay") { tryOpen("com.zing.zalo") }
        c.btn("Thử mở YouTube ngay") { tryOpen("com.google.android.youtube") }
        return scroll(c)
    }
    private fun refresh() {
        st.text = "Chế độ: " + (if (p.getString("mode", "assist") == "interp") "THÔNG DỊCH" else "GỌI APP & TRÒ CHUYỆN") +
            "\nTrợ năng: " + (if (ControlService.inst != null) "ĐÃ BẬT" else "CHƯA BẬT") +
            "\nHiển thị trên app khác: " + (if (Settings.canDrawOverlays(this)) "ĐÃ BẬT" else "CHƯA BẬT") +
            "\nĐã thu giọng chủ: " + (if (p.getString("owner", null) != null) "RỒI" else "CHƯA") +
            "\nKhóa Gemini: " + (if (p.getString("gkey", "")!!.isNotBlank()) "đã nhập" else "chưa nhập") +
            "\nGiọng đọc: " + p.getString("ttsinfo", "-") +
            "\nNhận diện lệnh (Google): " + p.getString("sterr", "-") +
            "\nGemini: " + p.getString("gerr", "-") +
            "\nNghe được: " + p.getString("heard", "-") + "\nTrợ lý nói: " + p.getString("said", "-")
    }
    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }
    private fun tryOpen(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        if (i == null) toast("Máy chưa cài hoặc không thấy: $pkg") else startActivity(i)
    }
}
