package xyz.dawei666.album

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.util.Calendar

// 主屏：头部（顶栏 + 文件夹 chip 栏）作为网格 header item **随内容滚动**——
// 同 web TV 口径：顶栏非 sticky，下滑滚出视口、回顶自然回来；仅在顶部时 idle 30 秒隐藏、活动唤回。
// 布局二元翻转同 web AppHeader：瀑布流（masonry，StaggeredGrid+manifest 宽高比）↔
// 照片墙（justified，贪心封行两端齐平）；默认同 web 按本地小时奇偶，显式选择持久化。
// 加载编排移植 web：磁盘缓存 SWR 秒开 → photo-index 轻量首屏 → folders.json 元数据 → 全量 manifest。
class MainActivity : Activity() {

    private lateinit var headerView: View
    private lateinit var topBar: LinearLayout
    private lateinit var folderBar: RecyclerView
    private lateinit var grid: RecyclerView
    private lateinit var loadingOverlay: View
    private lateinit var errorOverlay: View
    private lateinit var errorText: TextView
    private lateinit var countText: TextView
    private lateinit var modePhoto: TextView
    private lateinit var modeVideo: TextView
    private lateinit var layoutBtn: TextView

    private val gridAdapter = GridAdapter { pos -> openItem(pos) }
    private val justifiedAdapter = JustifiedAdapter { pos -> openItem(pos) }
    private val folderAdapter = FolderAdapter({ key ->
        selectedFolder = key
        render()
    }, { togglePanel() })
    private val panelAdapter = TagPanelAdapter { key ->
        selectedFolder = key
        closePanel()
        render()
    }
    private lateinit var headerAdapter: HeaderAdapter
    private lateinit var panelOverlay: View
    private lateinit var panelRv: RecyclerView
    private var panelOpen = false

    private var mode = "photo"
    private var layout = "masonry"
    private var selectedFolder: String? = null
    private var tv = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val idleHandler = Handler(Looper.getMainLooper())
    private val hideBars = Runnable {
        // 同 web：仅页面顶部才 idle 隐藏（滚出顶栏后它已离开视口，无需再藏）
        if (atTop()) {
            headerAdapter.setVisible(false)
            // 焦点若留在被藏的头部里，交还网格，避免遥控器失焦
            if (headerView.hasFocus()) grid.post { grid.requestFocus() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        setContentView(R.layout.activity_main)

        grid = findViewById(R.id.grid)
        loadingOverlay = findViewById(R.id.loading_overlay)
        errorOverlay = findViewById(R.id.error_overlay)
        errorText = findViewById(R.id.error_text)
        tv = isTv()

        // 布局默认同 web：偶数小时瀑布流、奇数小时照片墙；显式翻转过则记住选择
        layout = getSharedPreferences("album", MODE_PRIVATE).getString("layout", null)
            ?: if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) % 2 == 0) "masonry" else "justified"

        // 先挂 LayoutManager：inflate(header, grid, false) 会调 grid.generateLayoutParams，
        // RecyclerView 在无 LM 时该方法直接抛 IllegalStateException（真机实测崩溃）
        grid.layoutManager = GridLayoutManager(this, spanCount())

        // 头部 inflate 后交给 HeaderAdapter 作 position 0；控件引用从 headerView 取
        headerView = LayoutInflater.from(this).inflate(R.layout.item_header, grid, false)
        topBar = headerView.findViewById(R.id.top_bar)
        folderBar = headerView.findViewById(R.id.folder_bar)
        countText = headerView.findViewById(R.id.count_text)
        modePhoto = headerView.findViewById(R.id.mode_photo)
        modeVideo = headerView.findViewById(R.id.mode_video)
        layoutBtn = headerView.findViewById(R.id.layout_btn)
        // 上传仅手机形态（TV 无上传需求，同 web TV 模式无上传入口）
        headerView.findViewById<View>(R.id.upload_btn).apply {
            visibility = if (tv) View.GONE else View.VISIBLE
            setOnClickListener { startActivity(Intent(this@MainActivity, UploadActivity::class.java)) }
        }
        headerAdapter = HeaderAdapter(headerView)

        grid.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect, view: View,
                parent: RecyclerView, state: RecyclerView.State
            ) {
                val pos = parent.getChildAdapterPosition(view)
                if (pos == 0) return // header 自带 padding
                if (mode == "photo" && layout == "justified") return // 行内间隙由行自己管
                val gap = dp(this@MainActivity, 3)
                outRect.set(gap, gap, gap, gap)
            }
        })
        // 滚回顶部 = 头部自然回到视口；若此前被 idle 藏掉则恢复（同 web 活动唤回）
        grid.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 0 && panelOpen) closePanel() // 同 web：下滑顶栏隐藏即收面板
                if (!tv) return
                if (atTop() && !headerAdapter.barsVisible) headerAdapter.setVisible(true)
                scheduleIdleHide() // 滚动也算活动，重置 idle 计时（同 web scroll 事件）
            }
        })
        folderBar.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        folderBar.adapter = folderAdapter

        // 索引面板：header 占满整行，tag 走原生焦点；遮罩点按收起（同 web）
        panelOverlay = findViewById(R.id.tag_panel_overlay)
        panelRv = findViewById(R.id.tag_panel)
        val plm = GridLayoutManager(this, spanCount())
        plm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int =
                if (panelAdapter.items[position] is TagPanelAdapter.Item.Header) plm.spanCount else 1
        }
        panelRv.layoutManager = plm
        panelRv.adapter = panelAdapter
        panelOverlay.setOnClickListener { closePanel() }
        // 手机形态：遮罩上下滑手势=关闭（同 web 页面滚动收面板；触摸无法滚到遮罩下的网格）
        var downY = 0f
        panelOverlay.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> downY = ev.y
                android.view.MotionEvent.ACTION_MOVE ->
                    if (ev.y - downY > dp(this, 48)) { closePanel(); return@setOnTouchListener true }
            }
            false
        }

        modePhoto.setOnClickListener { mode = "photo"; selectedFolder = null; render() }
        modeVideo.setOnClickListener { mode = "video"; selectedFolder = null; render() }
        layoutBtn.setOnClickListener {
            layout = if (layout == "masonry") "justified" else "masonry"
            getSharedPreferences("album", MODE_PRIVATE).edit().putString("layout", layout).apply()
            render()
        }
        findViewById<Button>(R.id.retry_btn).setOnClickListener { load() }

        applyGrid()
        load()
    }

    // 列数按屏宽自适应：1080p 电视（960dp）→ 4 列，手机 → 2 列
    private fun spanCount(): Int =
        (resources.configuration.screenWidthDp / 220).coerceIn(2, 6)

    private fun atTop(): Boolean = grid.computeVerticalScrollOffset() == 0

    // 按 模式×布局 选 LayoutManager+适配器：视频恒等高网格；照片=瀑布流/照片墙。
    // 组合没变就不换 adapter——首屏加载会连续 render 多次，换 adapter 会清焦点，
    // 造成「刚进应用方向键失灵」窗口（真机用户反馈）
    private var appliedKey: String? = null
    private fun applyGrid() {
        val key = "$mode/$layout/${spanCount()}"
        if (key == appliedKey) return
        appliedKey = key
        gridAdapter.spanCount = spanCount()
        val lm: RecyclerView.LayoutManager
        val active: RecyclerView.Adapter<*>
        when {
            mode == "video" -> {
                gridAdapter.masonry = false
                val g = GridLayoutManager(this, spanCount())
                g.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int =
                        if (position == 0) g.spanCount else 1 // header 占满整行
                }
                lm = g
                active = gridAdapter
            }
            layout == "masonry" -> {
                gridAdapter.masonry = true
                lm = StaggeredGridLayoutManager(spanCount(), StaggeredGridLayoutManager.VERTICAL)
                active = gridAdapter
            }
            else -> {
                lm = LinearLayoutManager(this)
                active = justifiedAdapter
            }
        }
        grid.layoutManager = lm
        grid.adapter = ConcatAdapter(headerAdapter, active)
    }

    // 头部单 item 适配器：隐藏 = 高度 0（RecyclerView 不吃 GONE 语义，用尺寸 collapse）
    private inner class HeaderAdapter(val root: View) :
        RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var barsVisible = true

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(root) {}

        override fun getItemCount(): Int = 1

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            root.visibility = if (barsVisible) View.VISIBLE else View.GONE
            val h = if (barsVisible) RecyclerView.LayoutParams.WRAP_CONTENT else 0
            // 瀑布流下 header 必须 fullSpan，否则被塞进某一列
            root.layoutParams = if (grid.layoutManager is StaggeredGridLayoutManager) {
                StaggeredGridLayoutManager.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, h)
                    .apply { isFullSpan = true }
            } else {
                RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, h)
            }
        }

        fun setVisible(v: Boolean) {
            if (barsVisible == v) return
            barsVisible = v
            notifyItemChanged(0)
        }
    }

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

    private var lastUserKey: String? = null

    private fun render() {
        // 仅用户主动切换（模式/文件夹/布局）才回顶；后台数据接管不打断滚动位置
        val userKey = "$mode/$selectedFolder/$layout"
        val userChanged = userKey != lastUserKey
        lastUserKey = userKey
        modePhoto.isSelected = mode == "photo"
        modeVideo.isSelected = mode == "video"
        layoutBtn.visibility = if (mode == "photo") View.VISIBLE else View.GONE
        layoutBtn.text = if (layout == "masonry") "▦ 瀑布流" else "▤ 照片墙"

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
            if (layout == "justified") {
                // 目标行高同 web：手机 180；TV 按屏高自适应 clamp(180,420)
                val targetDp = if (tv) {
                    (resources.configuration.screenHeightDp * 0.32).toInt().coerceIn(180, 420)
                } else 180
                justifiedAdapter.targetHPx = dp(this, targetDp)
                justifiedAdapter.gapPx = dp(this, 3)
                val rvW = grid.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val innerW = rvW - 2 * dp(this, 5) - dp(this, 3)
                justifiedAdapter.photos = Repo.displayPhotos
                justifiedAdapter.rows = JustifiedAdapter.buildRows(
                    Repo.displayPhotos, justifiedAdapter.targetHPx, innerW, justifiedAdapter.gapPx
                )
            }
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
        if (panelOpen) {
            panelAdapter.items = TagPanelAdapter.build(folderAdapter.tags, folderAdapter.total, selectedFolder)
            panelAdapter.notifyDataSetChanged()
        }
        applyGrid()
        gridAdapter.notifyDataSetChanged()
        justifiedAdapter.notifyDataSetChanged()
        folderAdapter.notifyDataSetChanged()
        headerAdapter.setVisible(true) // 筛选切换算活动，头部恢复可见
        if (userChanged) grid.scrollToPosition(0)
        // TV 首屏：无任何焦点时主动给网格，方向键落地即可走位
        if (tv && currentFocus == null) grid.post { grid.requestFocus() }
        scheduleIdleHide()
    }

    // ── 标签索引面板（同 web TagBar 展开态：分类平铺/遮罩/Esc/下滑 收起，TV 自动聚焦首 tag）──
    private fun togglePanel() {
        if (panelOpen) closePanel() else openPanel()
    }

    private fun openPanel() {
        panelAdapter.items = TagPanelAdapter.build(folderAdapter.tags, folderAdapter.total, selectedFolder)
        panelAdapter.notifyDataSetChanged()
        val lp = panelRv.layoutParams as android.widget.FrameLayout.LayoutParams
        lp.topMargin = if (headerView.height > 0) headerView.height else dp(this, 100)
        lp.height = (resources.displayMetrics.heightPixels * 0.65).toInt() // 同 web max-h 65vh
        panelRv.layoutParams = lp
        panelOverlay.visibility = View.VISIBLE
        panelOpen = true
        // 面板开着时屏蔽遮罩背后（网格+头部）的焦点：否则 D-pad 会走到掩罩下的缩略图，
        // 表现为「面板里选不中、滑不动」（电视真机用户反馈）。
        // grid 自身也要失焦资格：触摸模式下开面板时 tag.requestFocus 无效，
        // 首个方向键退出触摸模式后框架会把焦点给默认焦点视图（grid RV 自身）→ 方向键全死
        grid.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        grid.isFocusable = false
        folderAdapter.expanded = true
        folderAdapter.notifyItemChanged(folderAdapter.itemCount - 1)
        // TV：展开后自动聚焦首个 tag（0 是 header），遥控器方向键直接接上（同 web panelRef）。
        // 用 preDraw 保证首帧布局完成后 VH 已存在（post 时机在慢设备上可能早于布局）
        panelRv.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                panelRv.viewTreeObserver.removeOnPreDrawListener(this)
                val target = panelRv.findViewHolderForAdapterPosition(1)?.itemView ?: panelRv
                target.requestFocus()
                return true
            }
        })
    }

    private fun closePanel() {
        if (!panelOpen) return
        panelOpen = false
        panelOverlay.visibility = View.GONE
        grid.descendantFocusability = android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS
        grid.isFocusable = true
        folderAdapter.expanded = false
        folderAdapter.notifyItemChanged(folderAdapter.itemCount - 1)
        // 焦点交还：在顶部回索引 chip，否则回网格，避免遥控器失焦
        if (atTop()) {
            folderBar.post {
                folderBar.findViewHolderForAdapterPosition(folderAdapter.itemCount - 1)
                    ?.itemView?.requestFocus()
            }
        } else {
            grid.post { grid.requestFocus() }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (panelOpen) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                closePanel() // 同 web Esc 收面板
                return true
            }
            // 焦点不在面板里（触摸模式开面板/焦点被框架重置）：首个方向键先snap进面板
            if (!panelRv.hasFocus()) {
                (panelRv.findViewHolderForAdapterPosition(1)?.itemView ?: panelRv).requestFocus()
                return true
            }
            // TV「下滑关闭」的遥控器对应物：面板已到底再按 ↓ = 收面板回网格
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !panelRv.canScrollVertically(1)) {
                closePanel()
                grid.post { grid.requestFocus() }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun openItem(pos: Int) {
        val cls = if (mode == "photo") LightboxActivity::class.java else VideoActivity::class.java
        startActivity(Intent(this, cls).putExtra("pos", pos))
    }

    // ── TV 头部 idle 隐藏（同 web：顶部无活动 30 秒隐藏，任意按键/滚回顶部唤回）──
    private fun scheduleIdleHide() {
        idleHandler.removeCallbacks(hideBars)
        if (tv) idleHandler.postDelayed(hideBars, 30_000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (tv && event.action == KeyEvent.ACTION_DOWN) {
            if (atTop() && !headerAdapter.barsVisible) headerAdapter.setVisible(true)
            scheduleIdleHide()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        // 上传批次成功回来：重拉 manifest，新照片立刻进网格
        if (Repo.dirty) {
            Repo.dirty = false
            load()
        }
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
