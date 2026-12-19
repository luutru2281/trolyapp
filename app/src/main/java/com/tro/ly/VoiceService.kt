package com.tro.ly
import android.app.*
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.SpeakerModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class VoiceService : Service() {
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var doneLatch: CountDownLatch? = null
    @Volatile private var running = false
    @Volatile private var enrolling = false
    @Volatile private var mode = "assist"
    @Volatile private var sr: SpeechRecognizer? = null
    @Volatile private var srErr = 0
    private val main = Handler(Looper.getMainLooper())
    private val samples = ArrayList<DoubleArray>()
    private var rec: AudioRecord? = null
    private var model: Model? = null; private var spk: SpeakerModel? = null
    private var wake: Recognizer? = null; private var confirmR: Recognizer? = null
    private var thr = 0.65; private var lock = true; private var hint = true; private var lastHint = 0L
    private var apps = mapOf<String, String>(); private val labels = HashMap<String, String>()
    private val hist = ArrayList<Pair<String, String>>()
    private val VI = Locale("vi", "VN"); private val EN = Locale.US
    private val extraAlias = mapOf(
        "com.zing.zalo" to listOf("zalo", "da lo", "za lo", "gia lo"),
        "com.google.android.youtube" to listOf("youtube", "du tup", "iu tup", "you tube"),
        "com.zing.mp3" to listOf("zing mp3", "zing", "nhac"),
        "com.spotify.music" to listOf("spotify"))
    private val am: AudioManager get() = getSystemService(AUDIO_SERVICE) as AudioManager
    private fun prefs() = getSharedPreferences("p", 0)
    private fun note(k: String, v: String) { prefs().edit().putString(k, v).apply() }
    private fun pick(vararg s: String) = s[(Math.random() * s.size).toInt()]

    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("v", "Trợ lý", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("v2", "Mở ứng dụng", NotificationManager.IMPORTANCE_HIGH))
        val n = Notification.Builder(this, "v").setContentTitle("Trợ lý đang chạy")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(1, n)
        if (i?.action == "ENROLL") { enrolling = true; samples.clear() }
        if (!running) {
            running = true
            tts = TextToSpeech(this) { st ->
                if (st == TextToSpeech.SUCCESS) {
                    val r = tts?.setLanguage(VI)
                    ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    tts?.setSpeechRate(prefs().getFloat("rate", 1.0f)); tts?.setPitch(1.0f)
                    note("ttsinfo", if (ttsReady) "OK" else "máy chưa có giọng đọc tiếng Việt (hãy cài Google Text-to-speech)")
                } else note("ttsinfo", "lỗi khởi tạo giọng đọc")
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(u: String?) {}
                override fun onError(u: String?) { doneLatch?.countDown() }
                override fun onDone(u: String?) { doneLatch?.countDown() }
            })
            Thread {
                try { loop() } catch (e: Throwable) { note("said", "LỖI: ${e.javaClass.simpleName} ${e.message}") }
            }.start()
        }
        return START_STICKY
    }
    override fun onDestroy() {
        running = false; main.post { try { sr?.cancel(); sr?.destroy() } catch (e: Exception) {} }
        tts?.stop(); tts?.shutdown(); super.onDestroy()
    }

    // ---------- Nói (chặn đến khi đọc xong) ----------
    private fun say(t: String, loc: Locale = VI) {
        note("said", t)
        val e = tts ?: return
        if (!ttsReady) return
        try {
            e.setLanguage(loc)
            val l = CountDownLatch(1); doneLatch = l
            if (e.speak(t, TextToSpeech.QUEUE_FLUSH, null, "u") != TextToSpeech.SUCCESS) return
            l.await(25, TimeUnit.SECONDS)
        } catch (ex: Exception) {}
    }
    private fun clean(s: String) = s.replace(Regex("\\[\\d+\\]"), "").replace(Regex("[*#`_>]"), "").replace(Regex("\\s+"), " ").trim()
    private fun looksEnglish(s: String) =
        !Regex("[àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ]", RegexOption.IGNORE_CASE).containsMatchIn(s) &&
        Regex("\\b(the|you|is|are|and|what|how|i|to|of|a|it|this)\\b", RegexOption.IGNORE_CASE).containsMatchIn(s)
    private fun sayAuto(s: String) = say(s, if (looksEnglish(s)) EN else VI)
    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace('đ', 'd')

    // ---------- Micro cho Vosk ----------
    private fun startRec(): Boolean {
        stopRec()
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8000))
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return false }
        r.startRecording(); rec = r; return true
    }
    private fun stopRec() { rec?.let { try { it.stop() } catch (e: Exception) {}; it.release() }; rec = null }

    // ---------- Nghe lệnh bằng nhận diện giọng của Google (Việt + Anh) ----------
    private fun listenOnce(lang: String, extra: List<String> = emptyList(), maxMs: Long = 15000): String? {
        val latch = CountDownLatch(1); val out = arrayOfNulls<String>(1)
        main.post {
            try {
                val cn = ComponentName("com.google.android.googlequicksearchbox", "com.google.android.voicesearch.serviceapi.GoogleRecognitionService")
                val useG = try { packageManager.getServiceInfo(cn, 0); true } catch (e: Exception) { false }
                val s = if (useG) SpeechRecognizer.createSpeechRecognizer(this, cn) else SpeechRecognizer.createSpeechRecognizer(this)
                sr = s
                s.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(b: Bundle?) {}
                    override fun onEvent(t: Int, b: Bundle?) {}
                    override fun onError(e: Int) { srErr = e; latch.countDown() }
                    override fun onResults(b: Bundle?) {
                        out[0] = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(); srErr = 0; latch.countDown() }
                })
                val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang).putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                if (extra.isNotEmpty()) i.putExtra("android.speech.extra.ADDITIONAL_LANGUAGES", ArrayList(extra))
                s.startListening(i)
            } catch (e: Exception) { srErr = -1; latch.countDown() }
        }
        latch.await(maxMs, TimeUnit.MILLISECONDS)
        main.post { try { sr?.cancel(); sr?.destroy() } catch (e: Exception) {}; sr = null }
        Thread.sleep(200)
        note("sterr", if (srErr == 0) "OK" else "mã lỗi $srErr (6,7 = không nghe thấy tiếng; 2,1 = mạng; 9 = thiếu quyền micro; 5,-1 = chưa có dịch vụ nhận diện giọng của Google)")
        return out[0]?.takeIf { it.isNotBlank() }
    }

    // ---------- Gemini: trò chuyện + tra Google + dịch ----------
    private fun gemini(system: String, user: String, search: Boolean, history: List<Pair<String, String>> = emptyList()): String? {
        val p = prefs(); val key = p.getString("gkey", "")!!.trim(); if (key.isEmpty()) return null
        val mdl = p.getString("gmodel", "")!!.trim().ifBlank { "gemini-flash-latest" }
        fun call(useSearch: Boolean): String? {
            val body = JSONObject()
            body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            val c = JSONArray()
            for ((r, t) in history) c.put(JSONObject().put("role", r).put("parts", JSONArray().put(JSONObject().put("text", t))))
            c.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user))))
            body.put("contents", c)
            if (useSearch) body.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            val con = URL("https://generativelanguage.googleapis.com/v1beta/models/$mdl:generateContent").openConnection() as HttpURLConnection
            try {
                con.requestMethod = "POST"; con.connectTimeout = 10000; con.readTimeout = 25000; con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json"); con.setRequestProperty("x-goog-api-key", key)
                con.outputStream.use { it.write(body.toString().toByteArray()) }
                val code = con.responseCode
                val txt = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.readText() ?: ""
                if (code !in 200..299) { note("gerr", "HTTP $code ${txt.take(160)}"); return null }
                val parts = JSONObject(txt).getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
                val sb = StringBuilder(); for (i in 0 until parts.length()) sb.append(parts.getJSONObject(i).optString("text"))
                note("gerr", "OK"); return sb.toString().trim().ifBlank { null }
            } catch (e: Exception) { note("gerr", "${e.javaClass.simpleName}: ${e.message}"); return null }
            finally { con.disconnect() }
        }
        if (!search) return call(false)
        return call(true) ?: call(false)
    }
    private fun chat(q: String, name: String): String? {
        val sys = "Bạn là \"$name\", người bạn thân của chủ nhân, đang trò chuyện bằng giọng nói. Hãy nói tiếng Việt tự nhiên như bạn bè " +
            "(xưng mình, gọi bạn), ngắn gọn 1 đến 3 câu, có chút cảm xúc, dí dỏm khi hợp. Khi cần thông tin mới hoặc chính xác thì dùng Google Search. " +
            "Không dùng markdown, ký hiệu, emoji hay danh sách vì câu trả lời sẽ được đọc thành tiếng. Nếu chủ nhân nói tiếng Anh thì đáp tiếng Anh."
        val a = gemini(sys, q, true, hist)?.let { clean(it) } ?: return null
        hist.add("user" to q); hist.add("model" to a); while (hist.size > 12) hist.removeAt(0)
        return a
    }
    private fun translate(t: String, toEn: Boolean) = gemini(
        "Bạn là thông dịch viên chuyên nghiệp. " + (if (toEn) "Dịch từ tiếng Việt sang tiếng Anh" else "Dịch từ tiếng Anh sang tiếng Việt") +
        " một cách tự nhiên, chính xác, giữ nguyên sắc thái và ngữ cảnh. Chỉ trả về bản dịch, không giải thích.", t, false)?.let { clean(it) }

    // ---------- Giọng chủ ----------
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
    private fun ownerVec(): DoubleArray? = prefs().getString("owner", null)?.split(",")?.map { it.toDouble() }?.toDoubleArray()
    private fun ownerDist(j: JSONObject): Double? { val o = ownerVec() ?: return null; val v = vec(j) ?: return null; return dist(o, v) }
    private fun adapt(j: JSONObject) {
        val o = ownerVec() ?: return; val v = vec(j) ?: return; if (o.size != v.size) return
        val m = DoubleArray(o.size) { o[it] * 0.9 + v[it] * 0.1 }; note("owner", m.joinToString(","))
    }
    private fun dur(j: JSONObject): Double {
        val a = j.optJSONArray("result") ?: return 0.0
        if (a.length() == 0) return 0.0
        return a.getJSONObject(a.length() - 1).optDouble("end", 0.0) - a.getJSONObject(0).optDouble("start", 0.0)
    }
    private fun hintOnce(t: String) {
        val now = System.currentTimeMillis()
        if (hint && now - lastHint > 12000) { lastHint = now; stopRec(); say(t); startRec(); wake?.reset() }
    }

    // ---------- Danh sách app được tích chọn ----------
    private fun buildApps() {
        val m = HashMap<String, String>(); labels.clear(); val pm = packageManager
        for ((pkg, al) in Def.sel(prefs())) {
            val label = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { continue }
            labels[pkg] = label; m[norm(label)] = pkg
            al.split("|", ",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { m[norm(it)] = pkg }
            extraAlias[pkg]?.forEach { m[it] = pkg }
            // tên riêng của chủ nhân được ưu tiên hiển thị khi nói
            al.split("|", ",").firstOrNull { it.isNotBlank() }?.let { labels[pkg] = it.trim() }
        }
        apps = m
    }

    // ---------- Vòng lặp chính ----------
    private fun loop() {
        val p = prefs()
        thr = p.getFloat("thr", 0.65f).toDouble(); lock = p.getBoolean("lock", true); hint = p.getBoolean("hint", true)
        mode = p.getString("mode", "assist")!!
        val name = p.getString("name", "")!!.trim().lowercase().ifBlank { "bống" }
        buildApps()
        try {
            while (running) {
                val cur = mode
                if (cur == "interp") interpLoop() else assistLoop(name)
                if (mode == cur) break
            }
        } finally {
            stopRec(); wake?.close(); confirmR?.close(); spk?.close(); model?.close()
        }
    }

    private fun assistLoop(name: String) {
        var m = model
        if (m == null) {
            note("said", "Đang nạp mô hình giọng nói…")
            m = Model(copyAssets("model-vn")); model = m
            val s = SpeakerModel(copyAssets("model-spk")); spk = s
            wake = Recognizer(m, 16000f, "[\"$name\", \"[unk]\"]").also { it.setSpeakerModel(s); it.setWords(true) }
            confirmR = Recognizer(m, 16000f, "[\"gửi\", \"hủy\", \"không\", \"[unk]\"]").also { it.setSpeakerModel(s) }
        }
        val mm = m!!; val sp = spk!!; val w = wake!!; val cf = confirmR!!
        var full: Recognizer? = null; var lastFull = ""
        if (enrolling) say("Bắt đầu thu giọng. Bạn hãy đọc to và rõ tên “$name”, tám lần, mỗi lần cách nhau một chút.")
        else if (lock && ownerVec() == null) say("Bạn chưa thu giọng. Hãy bấm nút thu giọng trong app.")
        else say(pick("Mình sẵn sàng rồi nè", "Mình đây, bạn cần gì cứ gọi nhé", "Đã sẵn sàng"))
        if (!startRec()) { note("said", "LỖI: không mở được micro"); return }
        val buf = ShortArray(2000)
        try {
            while (running && mode == "assist") {
                val n = rec?.read(buf, 0, buf.size) ?: break
                if (n <= 0) continue
                if (enrolling) {
                    var f = full; if (f == null) { f = Recognizer(mm, 16000f); f.setSpeakerModel(sp); full = f }
                    if (f.acceptWaveForm(buf, n)) lastFull = JSONObject(f.result).optString("text")
                    if (!w.acceptWaveForm(buf, n)) continue
                    val j = JSONObject(w.result); val t = j.optString("text"); if (t.isBlank()) continue
                    val v = vec(j)
                    stopRec()
                    if (t.contains(name) && v != null) {
                        samples.add(v)
                        if (samples.size >= 8) {
                            val o = DoubleArray(samples[0].size) { i -> samples.sumOf { it[i] } / samples.size }
                            note("owner", o.joinToString(",")); enrolling = false; say("Xong rồi, mình đã nhớ giọng của bạn.")
                        } else say("Tốt, lần ${samples.size}. Đọc tiếp nhé.")
                    } else say(if (lastFull.isBlank()) "Mình chưa nghe rõ. Bạn đọc to và chậm “$name”."
                               else "Mình nghe là “$lastFull”, chưa đúng “$name”. Bạn đọc chậm và rõ hơn nhé.")
                    lastFull = ""; f.reset(); w.reset(); startRec(); continue
                }
                if (!w.acceptWaveForm(buf, n)) continue
                val j = JSONObject(w.result); val text = j.optString("text"); if (text.isBlank()) continue
                val d = ownerDist(j)
                note("heard", "[chờ tên] " + (if (text == "[unk]") "có tiếng nói nhưng không phải tên" else text) +
                    (if (d != null) " | độ lệch giọng ${"%.2f".format(d)} (ngưỡng ${"%.2f".format(thr)})" else ""))
                if (text.contains(name)) {
                    if (!lock || (d != null && d < thr)) {
                        if (d != null && d < thr * 0.8) adapt(j)
                        stopRec(); conversation(name, cf); startRec(); w.reset()
                    } else hintOnce("Mình nghe đúng tên nhưng chưa nhận ra giọng bạn. Bạn thử lại, hoặc nới độ khắt khe trong cài đặt.")
                } else if (d != null && d < thr && dur(j) in 0.4..2.0) {
                    hintOnce("Mình nghe chưa rõ tên. Bạn gọi “$name” chậm và rõ hơn nhé.")
                }
            }
        } finally { full?.close() }
    }

    private fun conversation(name: String, cf: Recognizer) {
        val g = prefs().getString("greet", "")!!.trim()
        say(if (g.isNotEmpty()) g else pick("Dạ?", "Mình nghe nè", "Dạ, mình đây", "Có mình đây, bạn cần gì nào?"))
        var turns = 0
        while (running && mode == "assist" && turns < 6) {
            turns++
            val lang = prefs().getString("lang", "vi-VN")!!
            val heard = listenOnce(lang, listOf(if (lang == "vi-VN") "en-US" else "vi-VN"))
            if (heard == null) { if (turns == 1 && hint) say("Mình không nghe thấy gì. Bạn gọi lại tên mình nhé."); return }
            note("heard", "[lệnh] $heard")
            if (!handle(heard, name, cf)) return
        }
    }

    // trả true nếu tiếp tục nghe câu kế tiếp (như đang nói chuyện)
    private fun handle(heard: String, name: String, cf: Recognizer): Boolean {
        val c = norm(heard); val acc = ControlService.inst
        if (c.contains("tam biet") || c.startsWith("thoi") || c.contains("cam on") || c.startsWith("bye")) {
            say(pick("Ừ, khi nào cần cứ gọi mình nhé", "Được rồi, hẹn gặp lại bạn", "Ok, mình đi nghỉ chút nha")); return false }
        if (c.contains("thong dich") || c.contains("interpret")) {
            note("mode", "interp"); mode = "interp"; say("Được, mình chuyển sang chế độ thông dịch."); return false }
        if (c.contains("nghe tieng anh") || c.contains("listen english")) { note("lang", "en-US"); say("Ok, mình sẽ nghe tiếng Anh."); return true }
        if (c.contains("nghe tieng viet")) { note("lang", "vi-VN"); say("Ok, mình nghe tiếng Việt nhé."); return true }
        if (c.contains("tra loi")) {
            val ix = maxOf(0, c.split(" ").indexOf("tra")); val t = heard.split(" ").drop(ix + 2).joinToString(" ")
            if (acc == null) { say("Chưa bật quyền Trợ năng cho app."); return false }
            if (t.isBlank()) { say("Bạn muốn trả lời gì?"); return true }
            if (!acc.fill(t)) { say("Mình không thấy ô soạn tin. Bạn mở sẵn khung chat nhé."); return false }
            say("Mình đã điền: $t. Bạn nói gửi để gửi, hoặc hủy.")
            val ok = confirmSend(cf)
            say(when (ok) {
                true -> if (acc.send()) "Đã gửi nhé" else "Mình không tìm thấy nút gửi"
                false -> "Ok, mình hủy, chưa gửi"
                null -> "Hết giờ rồi, mình chưa gửi" })
            return false
        }
        if (c.contains("bai ke") || c.contains("tiep theo") || c.startsWith("next")) { key(KeyEvent.KEYCODE_MEDIA_NEXT); say(pick("Ok", "Rồi nhé")); return false }
        if (c.contains("bai truoc") || c.startsWith("previous")) { key(KeyEvent.KEYCODE_MEDIA_PREVIOUS); say(pick("Ok", "Rồi nhé")); return false }
        if (c.contains("tam dung") || c.startsWith("dung") || c.startsWith("pause")) { key(KeyEvent.KEYCODE_MEDIA_PAUSE); say(pick("Ok", "Đã dừng")); return false }
        if (c.startsWith("phat") || c.startsWith("play")) { key(KeyEvent.KEYCODE_MEDIA_PLAY); say(pick("Ok", "Phát nhé")); return false }
        if (c.contains("tang am") || c.contains("volume up")) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0); return false }
        if (c.contains("giam am") || c.contains("volume down")) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0); return false }
        if (c.contains("youtube") && (c.startsWith("tim") || c.startsWith("phat") || c.startsWith("search"))) {
            val stop = setOf("tìm", "phát", "mở", "bật", "trên", "youtube", "bài", "hát", "video", "cho", "mình", "giúp", "search", "for", "on", "find", "play")
            val q = heard.split(" ").filter { it.lowercase() !in stop }.joinToString(" ").trim()
            if (q.isNotEmpty() && apps.containsValue("com.google.android.youtube")) {
                val li = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q)))
                    .setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                launch(li, "com.google.android.youtube", "YouTube"); return false }
        }
        val isOpen = Regex("^(mo|bat|open|launch|chay)\\b").containsMatchIn(c) || c.contains(" mo ") || apps.containsKey(c)
        if (isOpen) {
            val e = apps.entries.sortedByDescending { it.key.length }.firstOrNull { c.contains(it.key) }
            if (e == null) { say("Mình nghe là “$heard” nhưng chưa thấy app đó trong danh sách. Bạn tích chọn app trong mục Ứng dụng nhé."); return false }
            val li = packageManager.getLaunchIntentForPackage(e.value)
            if (li == null) { say("Máy chưa cài app này"); return false }
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); launch(li, e.value, labels[e.value] ?: heard); return false
        }
        // còn lại: trò chuyện + tra Google như hai người bạn
        if (prefs().getString("gkey", "")!!.isBlank()) {
            say("Mình chưa có khóa Gemini nên chưa trò chuyện hay tra Google được. Bạn dán khóa trong phần Cài đặt nhé. Còn lệnh như mở Zalo thì mình làm được ngay."); return false }
        val a = chat(heard, name)
        if (a == null) { say("Mình chưa tra được lúc này, bạn kiểm tra mạng hoặc khóa Gemini nhé."); return false }
        sayAuto(a); return true
    }

    private fun confirmSend(cf: Recognizer): Boolean? {
        if (!startRec()) return null
        cf.reset(); val buf = ShortArray(2000); val end = System.currentTimeMillis() + 10000
        try {
            while (running && System.currentTimeMillis() < end) {
                val n = rec?.read(buf, 0, buf.size) ?: break; if (n <= 0) continue
                if (!cf.acceptWaveForm(buf, n)) continue
                val j = JSONObject(cf.result); val t = norm(j.optString("text"))
                if (t.isBlank() || t == "[unk]") continue
                val d = ownerDist(j)
                if (lock && (d == null || d >= thr + 0.15)) continue   // không phải chính chủ: bỏ qua
                if (t.contains("gui")) return true
                if (t.contains("huy") || t.contains("khong")) return false
            }
        } finally { stopRec() }
        return null
    }

    private fun key(k: Int) { am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)) }

    private fun launch(li: Intent, pkg: String, label: String) {
        val t0 = System.currentTimeMillis()
        try { (ControlService.inst ?: this).startActivity(li) } catch (e: Exception) { note("said", "Không mở được: ${e.message}") }
        var ok = ControlService.inst == null
        if (!ok) { while (System.currentTimeMillis() < t0 + 2500) {
            if (ControlService.lastPkg == pkg && ControlService.lastTime >= t0) { ok = true; break }; Thread.sleep(150) } }
        if (ok) { say(pick("Đang mở $label nhé", "Ok, mở $label đây", "Được, mình mở $label")); return }
        val pi = PendingIntent.getActivity(this, 0, li, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val nb = Notification.Builder(this, "v2").setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("Chạm để mở $label")
            .setContentIntent(pi).setAutoCancel(true).setFullScreenIntent(pi, true)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(2, nb.build())
        say("Android đang chặn mình tự mở $label. Mình đã gửi thông báo, bạn chạm vào để mở nhé. Bạn cũng nên bật quyền hiển thị trên ứng dụng khác và cửa sổ bật lên khi chạy nền cho app này.")
    }

    // ---------- Chế độ thông dịch ----------
    private fun interpLoop() {
        val dir = prefs().getString("dir", "en-vi")!!
        var toEn = dir == "vi-en"
        say("Bắt đầu thông dịch. Nói “dừng thông dịch” để thoát.")
        var lastWarn = 0L
        while (running && mode == "interp") {
            val heard = listenOnce(if (toEn) "vi-VN" else "en-US", maxMs = 20000)
            if (heard == null) { Thread.sleep(300); continue }
            val c = norm(heard)
            if (c.contains("dung thong dich") || c.contains("ket thuc thong dich") || c.contains("stop interpret")) {
                note("mode", "assist"); mode = "assist"; say("Đã thoát chế độ thông dịch."); break }
            note("heard", "[dịch ${if (toEn) "Việt→Anh" else "Anh→Việt"}] $heard")
            val out = translate(heard, toEn)
            if (out == null) {
                val now = System.currentTimeMillis()
                if (now - lastWarn > 20000) { lastWarn = now; say("Mình chưa dịch được. Bạn kiểm tra khóa Gemini và mạng nhé.") }
                continue
            }
            say(out, if (toEn) EN else VI)
            if (dir == "auto") toEn = !toEn
        }
    }
}
