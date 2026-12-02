package xyz.dawei666.album

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// 主屏：顶栏（照片/视频切换 + 计数）→ 文件夹 chip 栏 → 缩略图网格。
// 加载编排移植 web：磁盘缓存 SWR 秒开 → photo-index 轻量首屏 → folders.json 元数据 → 全量 manifest。
// TV 体验：D-pad 焦点导航（RecyclerView 原生支持）、30 秒无操作隐藏顶栏（同 web TV_IDLE_HIDE_MS）。
class MainActivity : Activity() {

    private lateinit var topBar: LinearLayout
    private lateinit var folderBar: RecyclerView
    private lateinit var grid: RecyclerView
    private lateinit var loadingOverlay: View
    private lateinit var errorOverlay: View
    private lateinit var errorText: TextView
    private lateinit var countText: TextView
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView

    private val gridAdapter = GridAdapter { pos -> openItem(pos) }
    private val folderAdapter = FolderAdapter { key ->
        selectedFolder = key
        render()
    }

    private var mode = "photo"
    private var selectedFolder: String? = null
    private var tv = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val idleHandler = Handler(Looper.getMainLooper())
    private val hideBars = Runnable { setBarsVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        setContentView(R.layout.activity_main)

        topBar = findViewById(R.id.top_bar)
        folderBar = findViewById(R.id.folder_bar)
        grid = findViewById(R.id.grid)
        loadingOverlay = findViewById(R.id.loading_overlay)
        errorOverlay = findViewById(R.id.error_overlay)
        errorText = findViewById(R.id.error_text)
        countText = findViewById(R.id.count_text)
        modePhoto = findViewById(R.id.mode_photo)
        modeVideo = findViewById(R.id.mode_video)
        tv = isTv()

        grid.layoutManager = GridLayoutManager(this, spanCount())
        grid.adapter = gridAdapter
        grid.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect, view: View,
                parent: RecyclerView, state: RecyclerView.State
            ) {
                val gap = dp(this@MainActivity, 3)
                outRect.set(gap, gap, gap, gap)
            }
        })
        folderBar.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        folderBar.adapter = folderAdapter

        modePhoto.setOnClickListener { mode = "photo"; selectedFolder = null; render() }
        modeVideo.setOnClickListener { mode = "video"; selectedFolder = null; render() }
        findViewById<Button>(R.id.retry_btn).setOnClickListener { load() }

        load()
    }

    // 列数按屏宽自适应：1080p 电视（960dp）→ 4 列，手机 → 2 列
    private fun spanCount(): Int =
        (resources.configuration.screenWidthDp / 220).coerceIn(2, 6)

    private fun load() {
        if (Repo.photos.isEmpty()) loadingOverlay.visibility = View.VISIBLE
        errorOverlay.visibility = View.GONE

        scope.launch {
            // 1. SWR：30 分钟内的磁盘快照立即渲染（慢网/断网也准点进，同 web）
            if (Repo.readCache()) {
                render()
                loadingOverlay.visibility = View.GONE
            }
            // 2. 轻量首屏索引（几百字节）：全量未到前先出 tag 栏
            launch {
                try {
                    Repo.indexFolders = Api.parseIndex(Api.getString(Config.PHOTO_INDEX_URL))
                    if (Repo.photos.isEmpty()) renderFolderBarFromIndex()
                } catch (_: Exception) {
                    // 索引拉不到不致命：回退等全量 manifest（同 web）
                }
            }
            // 3. folders.json 元数据覆盖（吞错，绝不让加载因它失败）
            launch {
                try {
                    Tags.override = Api.parseFolderMeta(Api.getString(Config.FOLDERS_META_URL))
                    if (Repo.loaded) render()
                } catch (_: Exception) {
                }
            }
            // 4. 全量 manifest 并发拉取 → 接管界面 + 写磁盘缓存
            try {
                val raw = coroutineScope {
                    val p = async { Api.getString(Config.PHOTOS_MANIFEST_URL) }
                    val v = async { Api.getString(Config.VIDEOS_MANIFEST_URL) }
                    p.await() to v.await()
                }
                Repo.photos = Api.parsePhotos(raw.first)
                Repo.videos = Api.parseVideos(raw.second)
                Repo.loaded = true
                Repo.writeCache(raw.first, raw.second)
                render()
                loadingOverlay.visibility = View.GONE
            } catch (e: Exception) {
                if (Repo.photos.isEmpty()) {
                    loadingOverlay.visibility = View.GONE
                    errorOverlay.visibility = View.VISIBLE
                    errorText.text = "加载失败：${e.message}"
                }
            }
        }
    }

    private fun renderFolderBarFromIndex() {
        val tags = Repo.sortTags(
            Repo.indexFolders.map { TagItem(it.key, "${Tags.iconFor(it.key)} ${it.key}", it.count) }
        )
        folderAdapter.tags = tags
        folderAdapter.total = Repo.indexFolders.sumOf { it.count }
        folderAdapter.selected = selectedFolder
        folderAdapter.notifyDataSetChanged()
    }

    private fun render() {
        modePhoto.isSelected = mode == "photo"
        modeVideo.isSelected = mode == "video"

        if (mode == "photo") {
            // hidden 照片不进信息流（同 web App.tsx 过滤口径）
            val visible = Repo.photos.filter { !it.hidden }
            val filtered =
                if (selectedFolder == null) visible else visible.filter { it.folder == selectedFolder }
            Repo.displayPhotos = Repo.sortPhotos(filtered)
            gridAdapter.items = Repo.displayPhotos
            folderAdapter.tags = Repo.buildTags(visible)
            folderAdapter.total = visible.size
            countText.text = "${Repo.displayPhotos.size} 张"
        } else {
            val filtered =
                if (selectedFolder == null) Repo.videos else Repo.videos.filter { it.folder == selectedFolder }
            Repo.displayVideos = Repo.sortVideos(filtered)
            gridAdapter.items = Repo.displayVideos
            folderAdapter.tags = Repo.buildVideoTags(Repo.videos)
            folderAdapter.total = Repo.videos.size
            countText.text = "${Repo.displayVideos.size} 个"
        }

        folderAdapter.selected = selectedFolder
        gridAdapter.spanCount = spanCount()
        gridAdapter.notifyDataSetChanged()
        folderAdapter.notifyDataSetChanged()
        grid.scrollToPosition(0)
        scheduleIdleHide()
    }

    private fun openItem(pos: Int) {
        val cls = if (mode == "photo") LightboxActivity::class.java else VideoActivity::class.java
        startActivity(Intent(this, cls).putExtra("pos", pos))
    }

    // ── TV 顶栏 idle 隐藏（同 web：无活动 30 秒滑出，任意按键唤回）──
    private fun scheduleIdleHide() {
        idleHandler.removeCallbacks(hideBars)
        if (tv) idleHandler.postDelayed(hideBars, 30_000)
    }

    private fun setBarsVisible(visible: Boolean) {
        if (visible) {
            topBar.visibility = View.VISIBLE
            folderBar.visibility = View.VISIBLE
            topBar.animate().alpha(1f).setDuration(150).start()
            folderBar.animate().alpha(1f).setDuration(150).start()
        } else {
            topBar.animate().alpha(0f).setDuration(200).withEndAction {
                topBar.visibility = View.GONE
            }.start()
            folderBar.animate().alpha(0f).setDuration(200).withEndAction {
                folderBar.visibility = View.GONE
            }.start()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tv && event.action == KeyEvent.ACTION_DOWN && topBar.visibility != View.VISIBLE) {
            setBarsVisible(true)
        }
        if (tv && event.action == KeyEvent.ACTION_DOWN) scheduleIdleHide()
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        scheduleIdleHide()
    }

    override fun onPause() {
        idleHandler.removeCallbacks(hideBars)
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}