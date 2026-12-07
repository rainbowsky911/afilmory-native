package xyz.dawei666.album

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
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
//   队列项可改名（✎，默认原名、扩展名锁定；worker 以 file 名做存储名/标题，重名自动 _2/_3）；
//   批次有成功 → Repo 置脏 + 作废快照，主屏 onResume 重拉 manifest 新照片立刻可见。
class UploadActivity : Activity() {

    private class UploadException(msg: String, val retryable: Boolean = false, val fatalAuth: Boolean = false) :
        Exception(msg)

    private class Item(val uri: Uri, var name: String, val size: Long) {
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
    private lateinit var foldersRv: RecyclerView
    private lateinit var newFolderEdit: EditText
    private lateinit var barView: View
    private lateinit var overallRow: View
    private lateinit var overallText: TextView
    private lateinit var overallPct: TextView
    private lateinit var overallProg: ProgressBar
    private lateinit var againBtn: TextView
    private lateinit var startBtn: TextView
    private lateinit var manageToggle: TextView
    private lateinit var manageGrid: RecyclerView
    private val adapter = QueueAdapter()
    private val pickAdapter = FolderPickAdapter()
    private val manageAdapter = ManageAdapter()
    private var managePhotos: List<Photo> = emptyList()
    private var manageOpen = false
    private var pickFolder: String? = null
    private var pickNew = false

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
        foldersRv = findViewById(R.id.up_folders)
        newFolderEdit = findViewById(R.id.up_new_folder)
        barView = findViewById(R.id.up_bar)
        overallRow = findViewById(R.id.up_overall_row)
        overallText = findViewById(R.id.up_overall)
        overallPct = findViewById(R.id.up_overall_pct)
        overallProg = findViewById(R.id.up_overall_prog)
        againBtn = findViewById(R.id.up_again)
        startBtn = findViewById(R.id.up_start)
        findViewById<View>(R.id.up_back).setOnClickListener { finish() }
        findViewById<View>(R.id.up_verify).setOnClickListener { verify() }
        findViewById<View>(R.id.up_drop).setOnClickListener { pick() }
        findViewById<View>(R.id.up_lock).setOnClickListener { backToGate("") }
        findViewById<View>(R.id.up_clear).setOnClickListener {
            if (!running) synchronized(items) { items.clear() }
            refresh()
        }
        againBtn.setOnClickListener {
            synchronized(items) { items.clear() }
            refresh()
        }
        // 底条单一主行动钮（同 web）：开始/继续/重试失败/回首页 随队列态切换
        startBtn.setOnClickListener {
            val done = items.count { it.status == "done" }
            if (!running && items.isNotEmpty() && done == items.size) finish()
            else if (items.any { it.status == "pending" }) start()
            else retryFailed()
        }
        foldersRv.layoutManager = com.google.android.flexbox.FlexboxLayoutManager(this)
        foldersRv.adapter = pickAdapter
        val rv = findViewById<RecyclerView>(R.id.up_queue)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        manageToggle = findViewById(R.id.manage_toggle)
        manageGrid = findViewById(R.id.manage_grid)
        manageGrid.layoutManager = androidx.recyclerview.widget.GridLayoutManager(this, 3)
        manageGrid.adapter = manageAdapter
        manageToggle.setOnClickListener {
            if (managePhotos.isNotEmpty()) {
                manageOpen = !manageOpen
                updateManage()
            }
        }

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
        pickFolder = folders.firstOrNull()
        pickNew = false
        pickAdapter.folders = folders
        pickAdapter.notifyDataSetChanged()
        refresh()
        loadManage()
    }

    // 管理列表（同 web）：manifest 里 lastModified 落在本地今天的才进列表，倒序；
    // 展示过滤只是第一道，真正强制在 Worker 侧（对象上传时间判定 + 频率兜底）
    private fun loadManage() {
        scope.launch {
            val src = if (Repo.loaded) Repo.photos
            else try {
                Api.parsePhotos(Api.getString(Config.PHOTOS_MANIFEST_URL))
            } catch (e: Exception) {
                emptyList()
            }
            managePhotos = src.filter { isTodayIso(it.lastModified) }
                .sortedByDescending { it.lastModified }
            updateManage()
        }
    }

    private fun updateManage() {
        manageToggle.text = when {
            managePhotos.isEmpty() -> "管理今天上传的照片（今天还没有上传）"
            manageOpen -> "▾ 管理今天上传的照片（${managePhotos.size}）"
            else -> "▸ 管理今天上传的照片（${managePhotos.size}）"
        }
        manageGrid.visibility =
            if (manageOpen && managePhotos.isNotEmpty()) View.VISIBLE else View.GONE
        manageAdapter.notifyDataSetChanged()
    }

    // 删除确认弹窗（同 web：输入 delete 才点亮确认钮；失败信息留在弹窗内）
    private fun openConfirm(p: Photo) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_delete, null)
        val dlg = android.app.Dialog(this)
        dlg.setContentView(view)
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        dlg.window?.setDimAmount(0.4f) // 同 web stone-900/40 scrim
        dlg.setCanceledOnTouchOutside(true)
        val input = view.findViewById<EditText>(R.id.del_input)
        val err = view.findViewById<TextView>(R.id.del_err)
        val ok = view.findViewById<TextView>(R.id.del_ok)
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                ok.isEnabled = s?.toString() == "delete"
            }
        })
        view.findViewById<View>(R.id.del_cancel).setOnClickListener { dlg.dismiss() }
        ok.setOnClickListener {
            ok.isEnabled = false
            scope.launch {
                try {
                    // tzOffset：本地时区偏移分钟（东为正），Worker 据此按「本地当天」判定可删范围
                    val body = JSONObject()
                        .put("s3Key", p.s3Key)
                        .put("tzOffset", TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000)
                    val (code, txt) = withContext(Dispatchers.IO) {
                        http.newCall(
                            Request.Builder().url(Config.DELETE_API)
                                .header("X-Upload-Token", token)
                                .post(body.toString().toRequestBody("application/json".toMediaType()))
                                .build()
                        ).execute().use { r -> r.code to (r.body?.string() ?: "") }
                    }
                    if (code == 401) {
                        dlg.dismiss()
                        backToGate("口令已失效，请重新输入")
                        return@launch
                    }
                    val data = JSONObject(txt)
                    if (code !in 200..299 || !data.optBoolean("ok")) {
                        throw IllegalStateException(data.optString("error").ifEmpty { "HTTP $code" })
                    }
                    managePhotos = managePhotos.filter { it.s3Key != p.s3Key }
                    Repo.dirty = true
                    Repo.invalidateCache()
                    dlg.dismiss()
                    updateManage()
                } catch (e: Exception) {
                    err.text = "删除失败：${e.message}"
                    err.visibility = View.VISIBLE
                    ok.isEnabled = true
                }
            }
        }
        dlg.show()
    }

    // 改名弹窗：预填原名主干、扩展名锁定（拆分规则同 worker/upload.js：最后一个 . 且不在首位）。
    // 仅队列空闲时可改（入口可见性同 × 移除），避免与上传中的读名竞争；
    // 重名无需客户端查重，worker 自动加 _2/_3 后缀。
    private fun openRename(item: Item) {
        val dot = item.name.lastIndexOf('.')
        val base = if (dot > 0) item.name.substring(0, dot) else item.name
        val ext = if (dot > 0) item.name.substring(dot) else ""
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_rename, null)
        val dlg = android.app.Dialog(this)
        dlg.setContentView(view)
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
        dlg.window?.setDimAmount(0.4f) // 同删除弹窗 scrim
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.setCanceledOnTouchOutside(true)
        val input = view.findViewById<EditText>(R.id.rename_input)
        val extView = view.findViewById<TextView>(R.id.rename_ext)
        val err = view.findViewById<TextView>(R.id.rename_err)
        input.setText(base)
        input.selectAll() // 全选便于整体替换，也保留光标编辑原名
        extView.text = ext
        extView.visibility = if (ext.isEmpty()) View.GONE else View.VISIBLE
        view.findViewById<View>(R.id.rename_cancel).setOnClickListener { dlg.dismiss() }
        view.findViewById<View>(R.id.rename_ok).setOnClickListener {
            val name = input.text.toString().trim()
            when {
                name.isEmpty() -> {
                    err.text = "名字不能为空"
                    err.visibility = View.VISIBLE
                }
                // 存储名会拼进 R2 key（life/文件夹/名字.扩展名），路径分隔符与控制字符必须拦下
                name.any { it in "/\\:*?\"<>|" || it.code < 0x20 } -> {
                    err.text = "名字不能包含 / \\ : * ? \" < > | 字符"
                    err.visibility = View.VISIBLE
                }
                else -> {
                    item.name = name + ext
                    dlg.dismiss()
                    refresh()
                }
            }
        }
        dlg.show()
    }

    // 批次归属文件夹（同 web：新建优先，否则选中胶囊）
    private fun targetFolder(): String =
        if (pickNew) newFolderEdit.text.toString().trim().ifEmpty { "其他" }
        else pickFolder ?: "其他"

    private fun retryFailed() {
        synchronized(items) {
            items.filter { it.status == "error" }.forEach {
                it.status = "pending"; it.progress = 0; it.error = null; it.attempt = 0
            }
        }
        start()
    }

    private fun backToGate(msg: String) {
        token = ""
        getSharedPreferences("upload_auth", MODE_PRIVATE).edit().clear().apply()
        mainGroup.visibility = View.GONE
        gateGroup.visibility = View.VISIBLE
        authErr.text = msg
        authErr.visibility = if (msg.isEmpty()) View.GONE else View.VISIBLE
    }

    // ── 选图（系统照片选择器优先：直接进相册大图网格多选；老系统兜底 SAF，均无需存储权限）──
    @Suppress("DEPRECATION")
    private fun pick() {
        // Photo Picker：Android 13+ 原生、11/12 经 R 扩展 2 回移（官方可用性口径）。
        // 此前 ACTION_OPEN_DOCUMENT 落文件管理器文件夹视图、缩略图小到看不清（用户反馈）。
        val pickerOk = Build.VERSION.SDK_INT >= 33 ||
            (Build.VERSION.SDK_INT >= 30 &&
                android.os.ext.SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2)
        val i = if (pickerOk) {
            Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
                putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
            }
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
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
        val folder = targetFolder()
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
                    loadManage() // 本批上传进「今天」列表（同 web 上传后管理列表可见）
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
        val pending = items.count { it.status == "pending" }
        val allDone = items.isNotEmpty() && done == items.size && !running
        barView.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        againBtn.visibility = if (allDone) View.VISIBLE else View.GONE
        when {
            allDone -> {
                startBtn.text = "回首页看看 →"
                startBtn.isEnabled = true
                overallRow.visibility = View.GONE
                overallProg.visibility = View.GONE
            }
            running -> {
                startBtn.text = "上传中 $done/${items.size}…"
                startBtn.isEnabled = false
                // 总进度（同 web：已完成字节 + 当前张进度）/ 总字节
                val total = items.sumOf { it.size }
                val sent = items.sumOf {
                    if (it.status == "done") it.size
                    else if (it.status == "uploading") it.size * it.progress / 100 else 0L
                }
                val pct = if (total > 0) (sent * 100 / total).toInt().coerceIn(0, 100) else 0
                overallRow.visibility = View.VISIBLE
                overallProg.visibility = View.VISIBLE
                overallText.text = "总进度 $done/${items.size} 张 · ${formatSize(sent)}/${formatSize(total)}"
                overallPct.text = "$pct%"
                overallProg.progress = pct
            }
            else -> {
                overallRow.visibility = View.GONE
                overallProg.visibility = View.GONE
                startBtn.isEnabled = true
                startBtn.text = when {
                    pending > 0 ->
                        "${if (err > 0) "继续" else "开始"}上传（$pending 张 → ${targetFolder()}）"
                    err > 0 -> "重试失败项（$err 张）"
                    else -> "开始上传"
                }
            }
        }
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
            val state: TextView = v.findViewById(R.id.up_state)
            val size: TextView = v.findViewById(R.id.up_size)
            val err: TextView = v.findViewById(R.id.up_err)
            val prog: ProgressBar = v.findViewById(R.id.up_prog)
            val rename: TextView = v.findViewById(R.id.up_rename)
            val remove: TextView = v.findViewById(R.id.up_remove)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_upload, parent, false)
            // 缩略图圆角（同 web rounded-md）
            v.findViewById<ImageView>(R.id.up_thumb)
                .roundedCorners(6 * parent.context.resources.displayMetrics.density)
            return VH(v)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.thumb.load(item.uri) { crossfade(false) }
            holder.name.text = item.name
            holder.size.text = formatSize(item.size)
            // 状态右对齐小字（同 web）：等待/处理中/百分比/✓ 完成/↻ 重试
            holder.state.text = when (item.status) {
                "pending" -> "等待"
                "processing" -> "处理中"
                "uploading" ->
                    (if (item.attempt > 0) "重试${item.attempt}/$MAX_RETRY · " else "") + "${item.progress}%"
                "done" -> "✓ 完成"
                else -> "↻ 重试"
            }
            holder.state.setTextColor(
                when (item.status) {
                    "done" -> getColor(R.color.ok_green)
                    "error" -> getColor(R.color.err_red)
                    "uploading" -> getColor(R.color.ink_mid)
                    else -> getColor(R.color.ink_faint)
                }
            )
            holder.err.visibility = if (item.status == "error" && item.error != null) View.VISIBLE else View.GONE
            holder.err.text = item.error ?: ""
            holder.prog.visibility = if (item.status == "uploading") View.VISIBLE else View.GONE
            holder.prog.progress = item.progress
            holder.remove.visibility =
                if (!running && item.status != "done") View.VISIBLE else View.GONE
            holder.remove.setOnClickListener {
                synchronized(items) { items.remove(item) }
                refresh()
            }
            // 改名入口与 × 移除同条件：队列空闲且未完成（上传中/已完成不可改）
            holder.rename.visibility = holder.remove.visibility
            holder.rename.setOnClickListener { openRename(item) }
            // 失败项点按=单张重试（同 web retryOne）；lambda 隐式 it 是 View，故用显式 item
            holder.itemView.setOnClickListener {
                if (item.status == "error" && !running) {
                    item.status = "pending"; item.progress = 0; item.error = null; item.attempt = 0
                    start()
                }
            }
        }
    }

    // 文件夹胶囊流（同 web flex-wrap pills + ＋新建；选中深色底 cream 字）
    private inner class FolderPickAdapter : RecyclerView.Adapter<FolderPickAdapter.VH>() {
        var folders: List<String> = emptyList()

        inner class VH(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_pill, parent, false) as TextView
            // 浅色页胶囊：换上传页色板（深色页的 pill_bg 不适用）
            v.setBackgroundResource(R.drawable.up_pill_bg)
            val fm = com.google.android.flexbox.FlexboxLayoutManager.LayoutParams(
                com.google.android.flexbox.FlexboxLayoutManager.LayoutParams.WRAP_CONTENT,
                dp(this@UploadActivity, 32)
            )
            fm.marginEnd = dp(this@UploadActivity, 8)
            fm.bottomMargin = dp(this@UploadActivity, 8)
            v.layoutParams = fm
            v.setOnClickListener {
                val pos = it.tag as? Int ?: return@setOnClickListener
                if (pos == folders.size) {
                    pickNew = true
                    newFolderEdit.visibility = View.VISIBLE
                    newFolderEdit.requestFocus()
                } else {
                    pickNew = false
                    pickFolder = folders[pos]
                    newFolderEdit.visibility = View.GONE
                }
                notifyDataSetChanged()
                refresh()
            }
            return VH(v)
        }

        override fun getItemCount() = folders.size + 1 // + ＋新建

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.text.tag = position
            if (position == folders.size) {
                holder.text.text = "＋ 新建"
                holder.text.isSelected = pickNew
            } else {
                holder.text.text = folders[position]
                holder.text.isSelected = !pickNew && pickFolder == folders[position]
            }
            holder.text.setTextColor(
                if (holder.text.isSelected) getColor(R.color.cream) else getColor(R.color.ink_mid)
            )
        }
    }

    // 管理网格（同 web 3 列方卡）：缩略图 + 底部渐变标题/大小 + 右上 × 开删除确认
    private inner class ManageAdapter : RecyclerView.Adapter<ManageAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.manage_thumb)
            val title: TextView = v.findViewById(R.id.manage_title)
            val size: TextView = v.findViewById(R.id.manage_size)
            val del: TextView = v.findViewById(R.id.manage_del)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_manage, parent, false)
            v.roundedCorners(8 * parent.context.resources.displayMetrics.density)
            return VH(v)
        }

        override fun getItemCount() = managePhotos.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val p = managePhotos[position]
            holder.thumb.load(Config.photoUrl(p.thumbnailKey ?: p.previewKey ?: p.s3Key)) { crossfade(false) }
            holder.title.text = p.title.ifEmpty { p.s3Key }
            holder.size.text = formatSize(p.size)
            holder.del.setOnClickListener { openConfirm(p) }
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
