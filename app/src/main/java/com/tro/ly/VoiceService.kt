package com.tro.ly
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

class VoiceService : Service() {
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile private var speakUntil = 0L
    @Volatile private var running = false
    @Volatile private var enrolling = false
    @Volatile private var cmdMode = false
    @Volatile private var deadline = 0L
    @Volatile private var pendingSend = false
    @Volatile private var wait = 8000L
    private val samples = ArrayList<DoubleArray>()
    private var thr = 0.55; private var greet = "Dạ, mình đây"; private var hint = true; private var lastHint = 0L
    private var apps = mapOf<String, String>()
    private val builtin = mapOf("youtube|du tup|iu tup|diu tup|you tube|du tub" to "com.google.android.youtube",
        "zalo|da lo|za lo|gia lo" to "com.zing.zalo", "nhac|zing" to "com.zing.mp3", "spotify" to "com.spotify.music")
    private val speaking: Boolean get() = System.currentTimeMillis() < speakUntil
    private val am: AudioManager get() = getSystemService(AUDIO_SERVICE) as AudioManager
    private fun prefs() = getSharedPreferences("p", 0)

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel("v", "Trợ lý", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "v").setContentTitle("Trợ lý đang nghe")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(1, n)
        if (i?.action == "ENROLL") { enrolling = true; samples.clear() }
        if (!running) {
            running = true
            tts = TextToSpeech(this) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(Locale("vi", "VN"))
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    prefs().edit().putString("ttsinfo", if (ttsReady) "OK" else "máy chưa có giọng đọc tiếng Việt (hãy cài Google Text-to-speech)").apply()
                } else prefs().edit().putString("ttsinfo", "lỗi khởi tạo giọng đọc").apply()
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(u: String?) {}
                override fun onError(u: String?) { speakUntil = 0 }
                override fun onDone(u: String?) {
                    val now = System.currentTimeMillis(); speakUntil = now + 500
                    if (cmdMode) deadline = now + (if (pendingSend) 12000L else wait)
                }
            })
            Thread {
                try { loop() } catch (e: Throwable) {
                    prefs().edit().putString("said", "LỖI: ${e.javaClass.simpleName} ${e.message}").apply()
                }
            }.start()
        }
        return START_STICKY
    }
    override fun onDestroy() { running = false; tts?.stop(); tts?.shutdown(); super.onDestroy() }

    private fun say(t: String) {
        prefs().edit().putString("said", t).apply()
        val e = tts
        if (e == null || !ttsReady) { speakUntil = 0; return }
        speakUntil = System.currentTimeMillis() + 20000
        if (e.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u") != TextToSpeech.SUCCESS) speakUntil = 0
    }
    private fun hintOnce(t: String) { val now = System.currentTimeMillis(); if (hint && now - lastHint > 12000) { lastHint = now; say(t) } }
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace('đ', 'd')

    private fun copyAssets(src: String): String {
        val out = File(filesDir, src)
        if (File(out, ".ok").exists()) return out.path
        out.deleteRecursively()
        fun cp(a: String, d: File) {
            val l = assets.list(a) ?: emptyArray()
            if (l.isEmpty()) { d.parentFile?.mkdirs(); assets.open(a).use { i -> d.outputStream().use { o -> i.copyTo(o) } } }
            else { d.mkdirs(); l.forEach { cp("$a/$it", File(d, it)) } }
        }
        cp(src, out); File(out, ".ok").writeText("1"); return out.path
    }
    private fun vec(j: JSONObject): DoubleArray? = j.optJSONArray("spk")?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
    private fun dist(a: DoubleArray, b: DoubleArray): Double {
        if (a.size != b.size) return 9.0
        var d = 0.0; var x = 0.0; var y = 0.0
        for (i in a.indices) { d += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i] }
        return 1 - d / (sqrt(x) * sqrt(y))
    }
    private fun isOwner(j: JSONObject, extra: Double = 0.0): Boolean {
        val o = prefs().getString("owner", null)?.split(",")?.map { it.toDouble() }?.toDoubleArray() ?: return false
        val v = vec(j) ?: return false
        return dist(o, v) < thr + extra
    }
    private fun dur(j: JSONObject): Double {
        val a = j.optJSONArray("result") ?: return 0.0
        if (a.length() == 0) return 0.0
        return a.getJSONObject(a.length() - 1).optDouble("end", 0.0) - a.getJSONObject(0).optDouble("start", 0.0)
    }
    private fun conf(j: JSONObject): Double {
        val a = j.optJSONArray("result") ?: return 1.0
        if (a.length() == 0) return 1.0
        var s = 0.0; for (i in 0 until a.length()) s += a.getJSONObject(i).optDouble("conf", 1.0)
        return s / a.length()
    }

    private fun loop() {
        val p = prefs()
        val name = p.getString("name", "")!!.trim().lowercase().ifBlank { "bống" }
        thr = p.getFloat("thr", 0.55f).toDouble(); wait = p.getInt("wait", 8) * 1000L; hint = p.getBoolean("hint", true)
        greet = p.getString("greet", "")!!.ifBlank { "Dạ, mình đây" }
        apps = builtin + p.getString("apps", Def.APPS)!!.lines().mapNotNull { val x = it.split("=", limit = 2)
            if (x.size == 2 && x[0].isNotBlank() && x[1].isNotBlank()) x[0].trim().lowercase() to x[1].trim() else null }.toMap()
        p.edit().putString("said", "Đang nạp mô hình giọng nói…").apply()
        val model = Model(copyAssets("model-vn")); val spk = SpeakerModel(copyAssets("model-spk"))
        val wake = Recognizer(model, 16000f, "[\"$name\", \"[unk]\"]"); wake.setSpeakerModel(spk); wake.setWords(true)
        val cmd = Recognizer(model, 16000f); cmd.setSpeakerModel(spk); cmd.setWords(true)
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8000))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { p.edit().putString("said", "LỖI: không mở được micro").apply(); return }
        rec.startRecording()
        val buf = ShortArray(2000); var lastFull = ""
        if (enrolling) say("Bắt đầu thu giọng. Bạn hãy đọc to và rõ tên “$name”, năm lần.")
        else if (p.getString("owner", null) == null) say("Bạn chưa thu giọng. Hãy bấm nút thu giọng trong app.")
        else say("Mình sẵn sàng")
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size); if (n <= 0) continue
                if (speaking) continue
                val now = System.currentTimeMillis()
                if (cmdMode && now > deadline) {
                    cmdMode = false; val was = pendingSend; pendingSend = false; cmd.reset()
                    hintOnce(if (was) "Hết giờ, mình chưa gửi tin nhắn" else "Mình không nghe thấy lệnh. Bạn gọi tên lại nhé")
                    continue
                }
                if (enrolling) {
                    if (cmd.acceptWaveForm(buf, n)) lastFull = JSONObject(cmd.result).optString("text")
                    if (!wake.acceptWaveForm(buf, n)) continue
                    val j = JSONObject(wake.result); val t = j.optString("text"); if (t.isBlank()) continue
                    val v = vec(j)
                    if (t.contains(name) && v != null) {
                        samples.add(v)
                        if (samples.size >= 5) {
                            val m = DoubleArray(samples[0].size) { i -> samples.sumOf { it[i] } / samples.size }
                            p.edit().putString("owner", m.joinToString(",")).apply()
                            enrolling = false; cmd.reset(); say("Đã lưu giọng của chủ nhân.")
                        } else say("Tốt, lần ${samples.size}. Đọc tiếp.")
                    } else say(if (lastFull.isBlank()) "Mình chưa nghe rõ. Bạn đọc to và chậm “$name”."
                               else "Mình nghe là “$lastFull”, chưa đúng “$name”. Bạn đọc chậm và rõ hơn.")
                    lastFull = ""; continue
                }
                val r = if (cmdMode) cmd else wake
                if (!r.acceptWaveForm(buf, n)) continue
                val j = JSONObject(r.result); val text = j.optString("text")
                if (text.isBlank()) continue
                p.edit().putString("heard", (if (cmdMode) "[lệnh] " else "[chờ tên] ") +
                    (if (text == "[unk]") "có tiếng nói nhưng không phải tên" else text) +
                    (if (cmdMode) " (độ chắc ${"%.2f".format(conf(j))})" else "")).apply()
                if (!cmdMode) {
                    if (text.contains(name)) {
                        if (isOwner(j)) { cmdMode = true; deadline = now + wait; cmd.reset(); say(greet) }
                        else hintOnce("Mình nghe đúng tên nhưng chưa nhận ra giọng bạn. Hãy thử lại, hoặc thu lại giọng trong cài đặt.")
                    } else if (dur(j) in 0.4..2.0 && isOwner(j))
                        hintOnce("Mình nghe chưa rõ tên. Bạn gọi “$name” chậm và rõ hơn nhé.")
                    continue
                }
                if (!isOwner(j, 0.15)) { say("Mình không nhận ra giọng bạn, hãy nói lại."); continue }
                if (hint && conf(j) < 0.5) { say("Mình nghe là “$text” nhưng chưa chắc. Bạn nói lại rõ hơn nhé."); continue }
                run(text)
                if (!pendingSend) cmdMode = false else deadline = System.currentTimeMillis() + 12000
            }
        } finally {
            rec.stop(); rec.release(); wake.close(); cmd.close(); spk.close(); model.close()
        }
    }

    private fun key(k: Int) { am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)) }
    private fun needOverlay(): Boolean {
        if (ControlService.inst != null || Settings.canDrawOverlays(this)) return false
        say("Bạn cần bật quyền Trợ năng hoặc quyền Hiển thị trên ứng dụng khác cho app này"); return true
    }
    private fun open(pkg: String) {
        if (needOverlay()) return
        val li = packageManager.getLaunchIntentForPackage(pkg)
        if (li == null) { say("Máy chưa cài app này"); return }
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { (ControlService.inst ?: this).startActivity(li); say("Đang mở") } catch (e: Exception) { say("Không mở được: ${e.message}") }
    }

    private fun run(orig: String) {
        val c = norm(orig); val acc = ControlService.inst
        when {
            pendingSend && (c == "gui" || c.startsWith("gui ")) -> { pendingSend = false
                say(if (acc?.send() == true) "Đã gửi" else "Mình không tìm thấy nút gửi") }
            pendingSend && (c.startsWith("huy") || c.startsWith("khong")) -> { pendingSend = false; say("Đã hủy, chưa gửi") }
            c.contains("tra loi") -> {
                val ix = maxOf(0, c.split(" ").indexOf("tra")); val t = orig.split(" ").drop(ix + 2).joinToString(" ")
                if (acc == null) say("Chưa bật quyền Trợ năng cho app")
                else if (t.isBlank()) say("Bạn muốn trả lời gì?")
                else if (acc.fill(t)) { pendingSend = true; say("Bạn muốn gửi: $t. Nói gửi để gửi, hoặc hủy.") }
                else say("Mình không thấy ô soạn tin. Hãy mở sẵn khung chat Zalo.") }
            "bai ke" in c || "tiep theo" in c -> key(KeyEvent.KEYCODE_MEDIA_NEXT)
            "bai truoc" in c -> key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "tam dung" in c || c.startsWith("dung") -> key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            c.startsWith("phat") -> key(KeyEvent.KEYCODE_MEDIA_PLAY)
            "tang am" in c -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            "giam am" in c -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            c.startsWith("mo ") || c.contains(" mo ") -> { val k = c.substringAfter("mo ").trim()
                val pkg = apps.entries.firstOrNull { e -> e.key.split("|").any { a -> a.isNotBlank() && k.contains(norm(a.trim())) } }?.value
                if (pkg != null) open(pkg) else say("Mình nghe là “$k” nhưng chưa biết app này. Hãy thêm tên đó vào cài đặt.") }
            c.startsWith("tim ") -> { if (needOverlay()) return; val q = orig.split(" ").drop(1).joinToString(" ")
                try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
                    .setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); say("Đang tìm $q")
                } catch (e: Exception) { say("Không mở được YouTube") } }
            else -> say("Mình nghe là “$orig”, nhưng chưa hiểu lệnh. Bạn thử nói: mở Zalo, bài kế, hoặc trả lời kèm nội dung.")
        }
    }
}
