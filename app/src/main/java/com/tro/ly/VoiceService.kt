package com.tro.ly
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.IBinder
import android.speech.tts.*
import android.view.KeyEvent
import org.json.JSONObject
import org.vosk.*
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

class VoiceService : Service() {
    private lateinit var tts: TextToSpeech
    @Volatile private var speaking = false
    @Volatile private var running = false
    @Volatile private var enrolling = false
    private var cmdMode = false; private var deadline = 0L; private var pendingSend = false
    private val samples = ArrayList<DoubleArray>()
    private var THR = 0.55; private var wait = 8000L; private var greet = "Dạ, mình đây"; private var apps = mapOf<String, String>()

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val ch = "v"
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(ch, "Trợ lý", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, ch).setContentTitle("Trợ lý đang nghe")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(1, n)
        if (i?.action == "ENROLL") { enrolling = true; samples.clear() }
        if (!running) { running = true; tts = TextToSpeech(this) { tts.language = Locale("vi", "VN") }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(u: String?) {}
                override fun onError(u: String?) { speaking = false }
                override fun onDone(u: String?) { Thread.sleep(400); speaking = false } })
            Thread { loop() }.start() }
        return START_STICKY
    }
    override fun onDestroy() { running = false; super.onDestroy() }

    private fun say(t: String) { speaking = true; tts.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u") }
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace('đ', 'd')

    private fun copyAssets(src: String): String {
        val out = File(filesDir, src)
        if (out.exists()) return out.path
        fun cp(a: String, d: File) {
            val l = assets.list(a) ?: emptyArray()
            if (l.isEmpty()) { d.parentFile?.mkdirs(); assets.open(a).use { i -> d.outputStream().use { i.copyTo(it) } } }
            else l.forEach { cp("$a/$it", File(d, it)) }
        }
        cp(src, out); return out.path
    }
    private fun vec(j: JSONObject): DoubleArray? = j.optJSONArray("spk")?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
    private fun dist(a: DoubleArray, b: DoubleArray): Double {
        var d = 0.0; var x = 0.0; var y = 0.0
        for (i in a.indices) { d += a[i] * b[i]; x += a[i] * a[i]; y += b[i] * b[i] }
        return 1 - d / (sqrt(x) * sqrt(y))
    }
    private fun isOwner(j: JSONObject, extra: Double = 0.0): Boolean {
        val o = getSharedPreferences("p", 0).getString("owner", null)?.split(",")?.map { it.toDouble() }?.toDoubleArray() ?: return false
        val v = vec(j) ?: return false
        return dist(o, v) < THR + extra
    }

    private fun loop() {
        val p = getSharedPreferences("p", 0)
        val name = p.getString("name", "")!!.ifBlank { "bống" }
        THR = p.getFloat("thr", 0.55f).toDouble(); wait = p.getInt("wait", 8) * 1000L
        greet = p.getString("greet", "")!!.ifBlank { "Dạ, mình đây" }
        apps = p.getString("apps", Def.APPS)!!.lines().mapNotNull { val x = it.split("=", limit = 2)
            if (x.size == 2 && x[0].isNotBlank() && x[1].isNotBlank()) x[0].trim().lowercase() to x[1].trim() else null }.toMap()
        val model = Model(copyAssets("model-vn")); val spk = SpeakerModel(copyAssets("model-spk"))
        val wake = Recognizer(model, 16000f, "[\"$name\", \"[unk]\"]").also { it.setSpeakerModel(spk) }
        val cmd = Recognizer(model, 16000f).also { it.setSpeakerModel(spk) }
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8000))
        rec.startRecording(); val buf = ShortArray(2000)
        while (running) {
            val n = rec.read(buf, 0, buf.size); if (n <= 0) continue
            if (speaking) continue
            if (cmdMode && System.currentTimeMillis() > deadline) { cmdMode = false; pendingSend = false; cmd.reset() }
            val r = if (cmdMode) cmd else wake
            if (!r.acceptWaveForm(buf, n)) continue
            val j = JSONObject(r.result); val text = j.optString("text")
            if (text.isBlank() || text == "[unk]") continue
            if (!cmdMode) {
                if (enrolling) {
                    vec(j)?.let { samples.add(it) }
                    if (samples.size >= 5) {
                        val m = DoubleArray(samples[0].size) { i -> samples.sumOf { it[i] } / samples.size }
                        p.edit().putString("owner", m.joinToString(",")).apply()
                        enrolling = false; say("Đã lưu giọng của chủ nhân.")
                    } else say("Lần ${samples.size}")
                } else if (text.contains(name) && isOwner(j)) {
                    cmdMode = true; deadline = System.currentTimeMillis() + wait; cmd.reset(); say(greet)
                }
            } else if (isOwner(j, 0.15)) { run(text); if (!pendingSend) cmdMode = false else deadline = System.currentTimeMillis() + 12000 }
            else say("Mình không nhận ra giọng bạn, hãy nói lại")
        }
        rec.stop(); rec.release()
    }

    private fun key(k: Int) { val a = getSystemService(AUDIO_SERVICE) as AudioManager
        a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); a.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)) }
    private fun needOverlay(): Boolean {
        if (android.provider.Settings.canDrawOverlays(this)) return false
        say("Bạn cần bật quyền Hiển thị trên ứng dụng khác cho app này"); return true }
    private fun open(pkg: String) { if (needOverlay()) return; packageManager.getLaunchIntentForPackage(pkg)?.let {
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(it); say("Đã mở") } ?: say("Máy chưa cài app này") }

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
            "tang am" in c -> (getSystemService(AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
            "giam am" in c -> (getSystemService(AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
            c.startsWith("mo ") || c.contains(" mo ") -> { val k = c.substringAfter("mo ").trim()
                val pkg = apps.entries.firstOrNull { k.startsWith(norm(it.key)) }?.value
                if (pkg != null) open(pkg) else say("Mình chưa biết app này") }
            c.startsWith("tim ") -> { if (needOverlay()) return; val q = orig.split(" ").drop(1).joinToString(" ")
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
                    .setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); say("Đang tìm $q") }
            else -> say("Mình nghe là $orig, nhưng chưa hiểu lệnh")
        }
    }
}
