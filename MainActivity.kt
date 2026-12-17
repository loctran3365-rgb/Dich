package com.example.whispersrt

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class Seg(val t0: Long, val t1: Long, val text: String)
data class ModelInfo(val file: String, val url: String)

class MainActivity : Activity() {

    private val reqPick = 1
    private val reqSave = 2

    private val base = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/"
    private val modelTurbo = ModelInfo("ggml-large-v3-turbo-q5_0.bin", base + "ggml-large-v3-turbo-q5_0.bin")
    private val modelSmall = ModelInfo("ggml-small-q5_1.bin", base + "ggml-small-q5_1.bin")

    private lateinit var modelGroup: RadioGroup
    private lateinit var langGroup: RadioGroup
    private lateinit var status: TextView
    private lateinit var output: TextView
    private lateinit var progress: ProgressBar
    private lateinit var btnPick: Button
    private lateinit var btnSave: Button
    private lateinit var btnStop: Button
    private var idTurbo = 0
    private var idJa = 0
    private var idEn = 0

    private val segments = ArrayList<Seg>()
    @Volatile private var cancelled = false
    private var pickedName = "phu_de"

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun ui(block: () -> Unit) = runOnUiThread(block)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(16))
        }
        fun label(t: String) = TextView(this).apply {
            text = t; textSize = 16f; setPadding(0, dp(10), 0, dp(4))
        }

        root.addView(label("Mô hình"))
        modelGroup = RadioGroup(this)
        val rTurbo = RadioButton(this).apply {
            id = View.generateViewId(); text = "Large-v3-turbo (chuẩn nhất, chậm hơn, tải ~574 MB)"
        }
        val rSmall = RadioButton(this).apply {
            id = View.generateViewId(); text = "Small (nhanh hơn, kém chuẩn hơn, tải ~180 MB)"
        }
        modelGroup.addView(rTurbo); modelGroup.addView(rSmall)
        modelGroup.check(rTurbo.id)
        idTurbo = rTurbo.id
        root.addView(modelGroup)

        root.addView(label("Ngôn ngữ trong video"))
        langGroup = RadioGroup(this)
        val rJa = RadioButton(this).apply { id = View.generateViewId(); text = "Tiếng Nhật" }
        val rEn = RadioButton(this).apply { id = View.generateViewId(); text = "Tiếng Anh" }
        val rAuto = RadioButton(this).apply { id = View.generateViewId(); text = "Tự đoán" }
        langGroup.addView(rJa); langGroup.addView(rEn); langGroup.addView(rAuto)
        langGroup.check(rJa.id)
        idJa = rJa.id; idEn = rEn.id
        root.addView(langGroup)

        btnPick = Button(this).apply { text = "Chọn video / âm thanh" }
        btnPick.setOnClickListener { pickFile() }
        root.addView(btnPick)

        btnStop = Button(this).apply { text = "Dừng"; isEnabled = false }
        btnStop.setOnClickListener {
            cancelled = true
            WhisperLib.abort()
            status.text = "Đang dừng..."
        }
        root.addView(btnStop)

        btnSave = Button(this).apply { text = "Lưu file .srt"; isEnabled = false }
        btnSave.setOnClickListener { saveSrt() }
        root.addView(btnSave)

        status = TextView(this).apply {
            text = "Chọn một tệp để bắt đầu. Giữ màn hình sáng và để app ở phía trước khi đang xử lý."
            setPadding(0, dp(10), 0, dp(4))
        }
        root.addView(status)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(progress)

        output = TextView(this).apply { textSize = 14f; setTextIsSelectable(true) }
        val scroll = ScrollView(this)
        scroll.addView(output)
        root.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
    }

    private fun setBusy(busy: Boolean) {
        btnPick.isEnabled = !busy
        btnStop.isEnabled = busy
        for (i in 0 until modelGroup.childCount) modelGroup.getChildAt(i).isEnabled = !busy
        for (i in 0 until langGroup.childCount) langGroup.getChildAt(i).isEnabled = !busy
        btnSave.isEnabled = !busy && synchronized(segments) { segments.isNotEmpty() }
    }

    @Suppress("DEPRECATION")
    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("video/*", "audio/*"))
        }
        startActivityForResult(i, reqPick)
    }

    @Suppress("DEPRECATION")
    private fun saveSrt() {
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/x-subrip"
            putExtra(Intent.EXTRA_TITLE, "$pickedName.srt")
        }
        startActivityForResult(i, reqSave)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == reqPick) {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) pickedName = c.getString(0).substringBeforeLast('.')
            }
            startJob(uri)
        } else if (requestCode == reqSave) {
            try {
                contentResolver.openOutputStream(uri)?.use { it.write(buildSrt().toByteArray(Charsets.UTF_8)) }
                Toast.makeText(this, "Đã lưu file SRT", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Lỗi lưu: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startJob(uri: Uri) {
        cancelled = false
        synchronized(segments) { segments.clear() }
        output.text = ""
        progress.progress = 0
        setBusy(true)
        val model = if (modelGroup.checkedRadioButtonId == idTurbo) modelTurbo else modelSmall
        val lang = when (langGroup.checkedRadioButtonId) {
            idJa -> "ja"; idEn -> "en"; else -> "auto"
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        Thread {
            try {
                val modelFile = ensureModel(model)
                if (cancelled) throw InterruptedException("Đã dừng")

                ui { status.text = "Đang giải mã âm thanh..."; progress.progress = 0 }
                val pcm = AudioDecoder.decode(this, uri, { cancelled }) { p -> ui { progress.progress = p } }
                if (cancelled) throw InterruptedException("Đã dừng")
                val totalCs = (pcm.size / 16000.0 * 100).toLong()

                ui { status.text = "Đang nạp mô hình..."; progress.progress = 0 }
                val ctx = WhisperLib.initContext(modelFile.absolutePath)
                if (ctx == 0L) throw RuntimeException("Không nạp được mô hình (thiếu RAM hoặc tệp hỏng)")
                ui { status.text = "Đang nhận dạng giọng nói... (có thể mất khá lâu)" }

                val listener = object : SegmentListener {
                    override fun onSegment(t0: Long, t1: Long, text: ByteArray) {
                        val s = String(text, Charsets.UTF_8).trim()
                        if (s.isEmpty()) return
                        synchronized(segments) { segments.add(Seg(t0, t1, s)) }
                        val pct = if (totalCs > 0) (t1 * 100 / totalCs).toInt().coerceIn(0, 100) else 0
                        ui { progress.progress = pct; output.append("[${fmt(t0)}] $s\n") }
                    }
                }
                try {
                    WhisperLib.transcribe(ctx, pcm, lang, threads, listener)
                } finally {
                    WhisperLib.freeContext(ctx)
                }
                ui { status.text = if (cancelled) "Đã dừng. Bạn vẫn có thể lưu phần đã nhận dạng." else "Xong! Bấm \"Lưu file .srt\"."; progress.progress = 100 }
            } catch (e: InterruptedException) {
                ui { status.text = "Đã dừng." }
            } catch (e: Throwable) {
                ui { status.text = "Lỗi: ${e.javaClass.simpleName}: ${e.message}" }
            } finally {
                ui { setBusy(false) }
            }
        }.start()
    }

    private fun ensureModel(m: ModelInfo): File {
        val dir = File(filesDir, "models").apply { mkdirs() }
        val f = File(dir, m.file)
        if (f.exists()) return f
        val tmp = File(dir, m.file + ".part")
        val conn = URL(m.url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = true
        val total = conn.contentLengthLong
        var done = 0L
        var lastPct = -1
        conn.inputStream.use { input ->
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    if (cancelled) throw InterruptedException("Đã dừng")
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            ui { status.text = "Đang tải mô hình lần đầu... $pct%"; progress.progress = pct }
                        }
                    }
                }
            }
        }
        if (total > 0 && tmp.length() != total) throw RuntimeException("Tải mô hình bị thiếu, thử lại")
        tmp.renameTo(f)
        return f
    }

    private fun fmt(cs: Long): String {
        val ms = cs * 10
        return String.format(Locale.US, "%02d:%02d:%02d,%03d",
            ms / 3600000, (ms / 60000) % 60, (ms / 1000) % 60, ms % 1000)
    }

    private fun buildSrt(): String {
        val list = synchronized(segments) { ArrayList(segments) }
        val sb = StringBuilder()
        var idx = 1
        var p1 = ""
        var p2 = ""
        for (s in list) {
            if (s.text == p1 && s.text == p2) continue  // bo cau lap lien tuc (ao giac)
            p2 = p1; p1 = s.text
            val end = if (s.t1 > s.t0) s.t1 else s.t0 + 100
            sb.append(idx++).append('\n')
                .append(fmt(s.t0)).append(" --> ").append(fmt(end)).append('\n')
                .append(s.text).append("\n\n")
        }
        return sb.toString()
    }
}
