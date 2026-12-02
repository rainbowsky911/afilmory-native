package xyz.dawei666.album

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.exifinterface.media.ExifInterface
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.ForwardingSink
import okio.buffer
import okio.source
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

// 上传页（仅手机形态；TV 入口 GONE + onCreate 自守卫）。移植 web UploadPage 口径：
//   口令门禁 X-Upload-Token（/verify 校验，30 分钟 TTL 本地存，失效弹回门禁）；
//   衍生图 thumb 长边 800 / preview 长边 1920（k≤1 不放大），解码失败不阻断只传原图；
//   HEIC：API28+ 系统原生解码，更老解不了走原图兜底（同 web heic2any 失败兜底）；
//   活队列串行消费 pending（运行中追加/重试都进同一循环）；网络类失败退避重试 ≤2（1s→3s）；
//   单张硬超时 3 分钟；上传期间屏幕常亮（锁屏杀请求是批量失败高发场景）；
//   multipart 契约逐字同 worker/upload.js：file/folder/meta/thumb/preview；
//   批次有成功 → Repo 置脏 + 作废快照，主屏 onResume 重拉 manifest 新照片立刻可见。
class UploadActivity : Activity() {

    private class UploadException(msg: String, val retryable: Boolean = false, val fatalAuth: Boolean = false) :
        Exception(msg)

    private class Item(val uri: Uri, val name: String, val size: Long) {
        var status = "pending" // pending/processing/uploading/done/error（同 web STATUS_TEXT）
        var progress = 0
        var error: String? = null
        var attempt = 0
    }

    private class Deriv(
        val thumb: ByteArray?, val thumbMime: String,
        val preview: ByteArray?, val previewMime: String,
        val width: Int, val height: Int, val dateTaken: String
    )

    private val items = ArrayList<Item>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().callTimeout(3, TimeUnit.MINUTES).build()
    private var running = false
    private var token = ""
    private var doneThisBatch = 0

    private lateinit var gateGroup: LinearLayout
    private lateinit var mainGroup: LinearLayout
    private lateinit var tokenEdit: EditText
    private lateinit var authErr: TextView
    private lateinit var folderSpin: Spinner
    private lateinit var newFolderEdit: EditText
    private lateinit var summary: TextView
    private lateinit var startBtn: Button
    private val adapter = QueueAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isTv()) { // TV 不需要上传（双保险：入口已 GONE）
            finish()
            return
        }
        setContentView(R.layout.activity_upload)
        gateGroup = findViewById(R.id.gate_group)
        mainGroup = findViewById(R.id.main_group)
        tokenEdit = findViewById(R.id.up_token)
        authErr = findViewById(R.id.up_auth_err)
        folderSpin = findViewById(R.id.up_folder)
        newFolderEdit = findViewById(R.id.up_new_folder)
        summary = findViewById(R.id.up_summary)
        startBtn = findViewById(R.id.up_start)
        findViewById<View>(R.id.up_verify).setOnClickListener { verify() }
        findViewById<View>(R.id.up_pick).setOnClickListener { pick() }
        startBtn.setOnClickListener { start() }
        findViewById<View>(R.id.up_retry).setOnClickListener {
            synchronized(items) {
                items.filter { it.status == "error" }.forEach {
                    it.status = "pending"; it.progress = 0; it.error = null; it.attempt = 0
                }
            }
            start()
        }
        findViewById<View>(R.id.up_clear).setOnClickListener {
            if (!running) synchronized(items) { items.clear() }
            refresh()
        }
        val rv = findViewById<RecyclerView>(R.id.up_queue)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter

        val prefs = getSharedPreferences("upload_auth", MODE_PRIVATE)
        val exp = prefs.getLong("exp", 0)
        if (exp > System.currentTimeMillis()) {
            token = prefs.getString("token", "") ?: ""
            enterMain()
        }
    }

    // ── 门禁 ──
    private fun verify() {
        val t = tokenEdit.text.toString().trim()
        if (t.isEmpty()) return
        authErr.visibility = View.GONE
        scope.launch(Dispatchers.IO) {
            try {
                val client = http.newBuilder().callTimeout(15, TimeUnit.SECONDS).build()
                val resp = client.newCall(
                    Request.Builder().url(Config.VERIFY_API)
                        .header("X-Upload-Token", t)
                        .post(ByteArray(0).toRequestBody(null)).build()
                ).execute()
                val ok = resp.code in 200..299
                resp.close()
                withContext(Dispatchers.Main) {
                    if (ok) {
                        token = t
                        getSharedPreferences("upload_auth", MODE_PRIVATE).edit()
                            .putString("token", t)
                            .putLong("exp", System.currentTimeMillis() + AUTH_TTL).apply()
                        enterMain()
                    } else {
                        authErr.text = if (resp.code == 401 || resp.code == 403) "口令不正确" else "验证失败（HTTP ${resp.code}）"
                        authErr.visibility = View.VISIBLE
                    }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    authErr.text = "验证超时/网络中断，请重试"
                    authErr.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun enterMain() {
        gateGroup.visibility = View.GONE
        mainGroup.visibility = View.VISIBLE
        val folders = Repo.sortTags(Repo.indexFolders.map { TagItem(it.key, it.key, it.count) })
            .map { it.key }.ifEmpty { listOf("其他") }
        folderSpin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, folders).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        refresh()
    }

    private fun backToGate(msg: String) {
        token = ""
        getSharedPreferences("upload_auth", MODE_PRIVATE).edit().clear().apply()
        mainGroup.visibility = View.GONE
        gateGroup.visibility = View.VISIBLE
        authErr.text = msg
        authErr.visibility = View.VISIBLE
    }

    // ── 选图（SAF 多选，无需存储权限）──
    @Suppress("DEPRECATION")
    private fun pick() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQ_PICK)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
        data.data?.let { uris.add(it) }
        synchronized(items) {
            for (u in uris) {
                var name = u.lastPathSegment ?: "photo.jpg"
                var size = 0L
                try {
                    contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0) ?: name
                            size = c.getLong(1)
                        }
                    }
                } catch (_: Exception) {
                }
                items.add(Item(u, name, size))
            }
        }
        refresh()
    }

    // ── 活队列（串行，同 web start 循环）──
    private fun start() {
        if (running) return
        val prefs = getSharedPreferences("upload_auth", MODE_PRIVATE)
        if (token.isEmpty() || prefs.getLong("exp", 0) < System.currentTimeMillis()) {
            backToGate("口令已过期，请重新验证")
            return
        }
        running = true
        doneThisBatch = 0
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 批次开始快照文件夹（运行中切换选择不影响本批归属，同 web）
        val folder = newFolderEdit.text.toString().trim()
            .ifEmpty { folderSpin.selectedItem as? String ?: "其他" }
        refresh()
        scope.launch(Dispatchers.IO) {
            var fatal: String? = null
            while (true) {
                val next = synchronized(items) {
                    items.firstOrNull { it.status == "pending" }?.apply { status = "processing" }
                } ?: break
                withContext(Dispatchers.Main) { refresh() }
                try {
                    processOne(next, folder)
                    doneThisBatch++
                } catch (e: UploadException) {
                    if (e.fatalAuth) {
                        next.status = "error"; next.error = e.message
                        fatal = e.message
                        break
                    }
                    next.status = "error"; next.error = e.message
                } catch (e: Exception) {
                    next.status = "error"; next.error = e.message ?: "未知错误"
                }
                withContext(Dispatchers.Main) { refresh() }
                delay(50) // 让出窗口给上一张位图回收（同 web 50ms）
            }
            withContext(Dispatchers.Main) {
                running = false
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (fatal != null) {
                    backToGate(fatal!!)
                } else if (doneThisBatch > 0) {
                    Repo.dirty = true
                    Repo.invalidateCache()
                }
                refresh()
            }
        }
    }

    private suspend fun processOne(it: Item, folder: String) {
        val derv = makeDerivatives(it)
        it.status = "uploading"
        it.progress = 0
        withContext(Dispatchers.Main) { refresh() }
        var last: UploadException? = null
        for (attempt in 0..MAX_RETRY) {
            if (attempt > 0) {
                it.attempt = attempt
                it.progress = 0
                withContext(Dispatchers.Main) { refresh() }
                delay(if (attempt == 1) 1000L else 3000L)
            }
            try {
                post(it, folder, derv)
                it.status = "done"
                it.progress = 100
                return
            } catch (e: UploadException) {
                if (!e.retryable) throw e
                last = e
            }
        }
        throw last ?: UploadException("上传失败")
    }

    // 衍生图：thumb 800 / preview 1920，k≤1；EXIF 旋转正向；dateTaken EXIF 优先兜底当前时间。
    // 任何一步失败都不阻断上传（null 衍生图只传原图，worker 容忍缺失，同 web）
    private fun makeDerivatives(it: Item): Deriv {
        val nowIso = isoNow()
        var dateTaken = nowIso
        try {
            contentResolver.openInputStream(it.uri)?.use { s ->
                val exif = ExifInterface(s)
                val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                if (raw != null) {
                    val parsed = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)
                    if (parsed != null) dateTaken = isoUtc(parsed)
                }
            }
        } catch (_: Exception) {
        }
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(it.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return Deriv(null, "", null, "", 0, 0, dateTaken)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = Integer.highestOneBit(maxOf(1, maxOf(w, h) / 4096))
            }
            var bmp = contentResolver.openInputStream(it.uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return Deriv(null, "", null, "", w, h, dateTaken)
            // EXIF 旋转（浏览器 image-orientation 的原生对应物）
            val rot = contentResolver.openInputStream(it.uri)?.use { s ->
                ExifInterface(s).rotationDegrees
            } ?: 0
            if (rot != 0) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rotated != bmp) bmp.recycle()
                bmp = rotated
            }
            val webp = Build.VERSION.SDK_INT >= 30
            val mime = if (webp) "image/webp" else "image/png"
            fun render(longSide: Int, q: Int): ByteArray? {
                val k = minOf(1f, longSide.toFloat() / maxOf(bmp.width, bmp.height))
                val tw = maxOf(1, Math.round(bmp.width * k))
                val th = maxOf(1, Math.round(bmp.height * k))
                val scaled = if (k == 1f) bmp else Bitmap.createScaledBitmap(bmp, tw, th, true)
                val out = java.io.ByteArrayOutputStream()
                val fmt = if (webp) Bitmap.CompressFormat.WEBP else Bitmap.CompressFormat.PNG
                scaled.compress(fmt, q, out)
                if (scaled != bmp) scaled.recycle()
                return out.toByteArray()
            }
            val thumb = render(800, 75)
            val preview = render(1920, 80)
            bmp.recycle()
            return Deriv(thumb, mime, preview, mime, w, h, dateTaken)
        } catch (_: Exception) {
            return Deriv(null, "", null, "", 0, 0, dateTaken)
        }
    }

    private fun post(it: Item, folder: String, d: Deriv) {
        val total = it.size + (d.thumb?.size ?: 0) + (d.preview?.size ?: 0)
        val original = object : RequestBody() {
            override fun contentType() =
                (contentResolver.getType(it.uri) ?: "image/jpeg").toMediaType()

            override fun contentLength() = if (it.size > 0) it.size else -1L

            override fun writeTo(sink: okio.BufferedSink) {
                contentResolver.openInputStream(it.uri)?.use { src ->
                    sink.writeAll(src.source())
                } ?: throw UploadException("无法读取文件", retryable = true)
            }
        }
        // 上传进度（fetch 不支持上传进度的原生对应物：计数 Sink）
        val counting = object : RequestBody() {
            override fun contentType() = original.contentType()
            override fun contentLength() = original.contentLength()
            override fun writeTo(sink: okio.BufferedSink) {
                var sent = 0L
                val counter = object : ForwardingSink(sink) {
                    override fun write(source: Buffer, byteCount: Long) {
                        super.write(source, byteCount)
                        sent += byteCount
                        val pct = if (total > 0) (sent * 100 / total).toInt().coerceIn(0, 100) else 0
                        if (pct != it.progress) {
                            it.progress = pct
                            scope.launch(Dispatchers.Main) { refresh() }
                        }
                    }
                }
                val buffered = counter.buffer()
                original.writeTo(buffered)
                buffered.flush()
            }
        }
        val mb = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", it.name, counting)
            .addFormDataPart("folder", folder)
            .addFormDataPart(
                "meta", JSONObject()
                    .put("width", d.width).put("height", d.height)
                    .put("dateTaken", d.dateTaken).put("size", it.size)
                    .put("hidden", false).toString()
            )
        val ext = if (d.thumbMime == "image/png") ".png" else ".webp"
        d.thumb?.let { mb.addFormDataPart("thumb", "thumb$ext", it.toRequestBody(d.thumbMime.toMediaType())) }
        d.preview?.let { mb.addFormDataPart("preview", "preview$ext", it.toRequestBody(d.previewMime.toMediaType())) }
        val resp = http.newCall(
            Request.Builder().url(Config.UPLOAD_API)
                .header("X-Upload-Token", token)
                .post(mb.build()).build()
        ).execute()
        val body = resp.body?.string() ?: ""
        // 非 JSON 响应（CF 边缘错误页等）按状态码分类（同 web）
        val jo = try {
            JSONObject(body)
        } catch (_: Exception) {
            JSONObject()
        }
        val ok = jo.optBoolean("ok")
        val err = jo.optString("error")
        resp.close()
        when {
            resp.code in 200..299 && ok -> return
            resp.code == 401 || resp.code == 403 ->
                throw UploadException(err.ifEmpty { "口令失效，请重新验证" }, fatalAuth = true)
            resp.code == 429 || resp.code >= 500 ->
                throw UploadException(err.ifEmpty { "服务器繁忙（HTTP ${resp.code}）" }, retryable = true)
            else -> throw UploadException(err.ifEmpty { "HTTP ${resp.code}" })
        }
    }

    private fun refresh() {
        adapter.notifyDataSetChanged()
        val done = items.count { it.status == "done" }
        val err = items.count { it.status == "error" }
        summary.text = "${items.size} 张 · 完成 $done · 失败 $err" + if (running) " · 上传中…" else ""
        startBtn.isEnabled = !running
    }

    private fun isoNow() = isoUtc(Date())

    private fun isoUtc(d: Date): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(d)

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private inner class QueueAdapter : RecyclerView.Adapter<QueueAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.up_thumb)
            val name: TextView = v.findViewById(R.id.up_name)
            val status: TextView = v.findViewById(R.id.up_status)
            val prog: ProgressBar = v.findViewById(R.id.up_prog)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_upload, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.thumb.load(item.uri) { crossfade(false) }
            holder.name.text = "${item.name}  ·  ${formatSize(item.size)}"
            holder.status.text = when (item.status) {
                "pending" -> "等待"
                "processing" -> "处理中（生成缩略图/预览图）"
                "uploading" -> "上传中 ${item.progress}%" + if (item.attempt > 0) " · 重试 ${item.attempt}" else ""
                "done" -> "完成"
                else -> "失败：${item.error ?: ""}（点按重试）"
            }
            holder.prog.visibility = if (item.status == "uploading") View.VISIBLE else View.GONE
            holder.prog.progress = item.progress
            // 失败项点按=单张重试（同 web retryOne）；lambda 隐式 it 是 View，故用显式 item
            holder.itemView.setOnClickListener {
                if (item.status == "error") {
                    item.status = "pending"; item.progress = 0; item.error = null; item.attempt = 0
                    start()
                }
            }
        }
    }

    companion object {
        private const val AUTH_TTL = 30 * 60 * 1000L // 同 web AUTH_TTL
        private const val MAX_RETRY = 2            // 同 web MAX_RETRY
        private const val REQ_PICK = 41

        private fun formatSize(bytes: Long): String =
            if (bytes > 1024 * 1024) String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
            else "${bytes / 1024}KB"
    }
}
