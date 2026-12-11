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
    private lateinit var splashPoem: View
    private lateinit var splashSign: View
    private lateinit var splashDots: android.widget.LinearLayout
    private val dotAnims = mutableListOf<android.animation.ObjectAnimator>()
    private lateinit var errorOverlay: View
    private lateinit var errorText: TextView
    private lateinit var countText: TextView
    private lateinit var modeBtn: TextView
    private lateinit var layoutBtn: TextView
    private lateinit var menuBtn: android.widget.ImageView
    private lateinit var expandBtn: TextView
    private lateinit var backTop: TextView
    private lateinit var panelSheet: View
    private lateinit var menuMode: TextView
    private lateinit var menuLayout: TextView
    private lateinit var menuPopup: android.widget.PopupWindow
    private lateinit var snow: SnowView
    private lateinit var lights: XmasLightsView
    private lateinit var skinBtn: TextView
    private lateinit var skinChip: TextView
    private lateinit var wordmark: TextView
    private lateinit var headerLine: View
    private var xmas = true

    private val gridAdapter = GridAdapter { pos -> openItem(pos) }
    private val justifiedAdapter = JustifiedAdapter { pos -> openItem(pos) }
    private val folderAdapter = FolderAdapter({ key -> selectFolder(key) }, { togglePanel() })
    private val panelAdapter = TagPanelAdapter { key ->
        val same = key == selectedFolder
        selectedFolder = key
        closePanel()
        render()
        if (same && !tv) scrollBarToSelected()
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
        splashPoem = findViewById(R.id.splash_poem)
        splashSign = findViewById(R.id.splash_sign)
        splashDots = findViewById(R.id.splash_dots)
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
        modeBtn = headerView.findViewById(R.id.mode_btn)
        layoutBtn = headerView.findViewById(R.id.layout_btn)
        menuBtn = headerView.findViewById(R.id.menu_btn)
        expandBtn = headerView.findViewById(R.id.expand_btn)
        // 形态分叉（同 web）：TV 保留 chip 组+末位索引 chip；手机=⋯ 菜单+右缘常驻展开钮+渐隐
        headerView.findViewById<View>(R.id.tv_actions).visibility = if (tv) View.VISIBLE else View.GONE
        menuBtn.visibility = if (tv) View.GONE else View.VISIBLE
        // 手机展开钮常驻右缘；TV 走 row 内第一屏索引 chip（浮钮与 chip 重叠焦点不可达）
        expandBtn.visibility = if (tv) View.GONE else View.VISIBLE
        headerView.findViewById<View>(R.id.folder_fade).visibility = View.VISIBLE
        // 手机末位 chip 要能滚出渐隐+圆钮区（80dp，同 web pr-20）；渐隐宽 80dp 留足淡出段，
        // 标签不会没淡完就被圆钮"咬掉"（原 56dp 只比圆钮占位宽 12dp）
        folderBar.setPaddingRelative(
            dp(this, 16), folderBar.paddingTop,
            dp(this, if (tv) 11 else 80), folderBar.paddingBottom
        )

        folderAdapter.mobile = !tv
        panelAdapter.mobile = !tv
        expandBtn.setOnClickListener { togglePanel() }
        headerView.findViewById<View>(R.id.wordmark).setOnClickListener { goHome() }
        // 圣诞皮肤（默认开启，用户指定）：雪花层 + 字标 🎄 + 头部细线节日渐变。
        // 开关位置：手机 ⋯ 左侧圆钮 / TV chip 组首位（模式开关保持最右）；显式切换持久化
        wordmark = headerView.findViewById(R.id.wordmark)
        headerLine = headerView.findViewById(R.id.header_line)
        skinBtn = headerView.findViewById(R.id.skin_btn)
        skinChip = headerView.findViewById(R.id.skin_chip)
        snow = findViewById(R.id.snow)
        lights = headerView.findViewById(R.id.xmas_lights)
        skinBtn.visibility = if (tv) View.GONE else View.VISIBLE
        xmas = getSharedPreferences("album", MODE_PRIVATE).getBoolean("xmas_skin", true)
        skinBtn.setOnClickListener { toggleXmas() }
        skinChip.setOnClickListener { toggleXmas() }
        applyXmas()
        // ⋯ 菜单（同 web AppHeader overflow）：上传/照片/视频/布局收拢，点后自动收起
        val menuView = LayoutInflater.from(this).inflate(R.layout.menu_mobile, null)
        menuMode = menuView.findViewById(R.id.menu_mode)
        menuLayout = menuView.findViewById(R.id.menu_layout)
        // 菜单底注版本号：v1.0.<commit 数> · <短 sha>（BuildConfig 由 git 自动生成，见 app/build.gradle）
        menuView.findViewById<android.widget.TextView>(R.id.menu_version).text =
            "v${BuildConfig.VERSION_NAME} · ${BuildConfig.BUILD_SHA}"
        menuPopup = android.widget.PopupWindow(
            menuView, dp(this, 240), android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true
        ).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            elevation = dp(this@MainActivity, 8).toFloat()
        }
        menuBtn.setOnClickListener {
            menuPopup.showAsDropDown(menuBtn, 0, dp(this, 6), android.view.Gravity.END)
        }
        menuView.findViewById<View>(R.id.menu_upload).setOnClickListener {
            menuPopup.dismiss()
            startActivity(Intent(this, UploadActivity::class.java))
        }
        menuMode.setOnClickListener { menuPopup.dismiss(); mode = if (mode == "photo") "video" else "photo"; selectedFolder = null; render() }
        menuLayout.setOnClickListener {
            menuPopup.dismiss()
            layout = if (layout == "masonry") "justified" else "masonry"
            getSharedPreferences("album", MODE_PRIVATE).edit().putString("layout", layout).apply()
            render()
        }
        backTop = findViewById(R.id.back_top)
        backTop.setOnClickListener { grid.smoothScrollToPosition(0) }
        // 焦点态改变重算透明度：TV 常态半透、聚焦全透（updateBackTop 内按 hasFocus 分支）
        backTop.setOnFocusChangeListener { _, _ -> updateBackTop() }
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
                updateBackTop()
                if (!tv) return
                if (atTop() && !headerAdapter.barsVisible) headerAdapter.setVisible(true)
                scheduleIdleHide() // 滚动也算活动，重置 idle 计时（同 web scroll 事件）
            }
        })
        folderBar.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        folderBar.adapter = folderAdapter
        // 选中态 notifyItemChanged 保焦点的前提：关掉 change 动画——默认 DefaultItemAnimator
        // 会把持焦旧 view 移入动画 scrap（脱离布局）→ 框架清焦点落回首焦点位（字标），
        // 表现为「选中后右键跳去瀑布流钮」（用户反馈+dumpsys 实证 50ms 内丢焦点）
        (folderBar.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false
        // clickable 的 TextView 自动变 focusable（实测）：字标在 TV 会多一个焦点位、
        // 且是焦点重置的落点；TV 去掉（手机/鼠标点击不受影响）
        if (tv) headerView.findViewById<View>(R.id.wordmark).isFocusable = false
        // chip 栏只做选中态/文案的原地刷新，无增删动画需求。DefaultItemAnimator 的 change
        // 动画会把被 notifyItemChanged 的 chip 视图整个重建，遥控器焦点随之丢失、落回首 chip
        // （用户反馈：选中标签后按左/右从下标 0 开始）。置空后原地重绑、焦点天然保留。
        folderBar.itemAnimator = null
        installSwipeNav()

        // 索引面板：header 占满整行，tag 走原生焦点；遮罩点按收起（同 web）
        panelOverlay = findViewById(R.id.tag_panel_overlay)
        panelRv = findViewById(R.id.tag_panel)
        panelSheet = findViewById(R.id.panel_sheet)
        // TV 面板保持旧观感（无抓手条、原 surface 底）；手机才用 web bottom sheet 样式
        if (tv) {
            panelSheet.findViewById<View>(R.id.panel_grabber).visibility = View.GONE
            panelSheet.setBackgroundColor(getColor(R.color.surface))
        }
        // 手机=flex-wrap 流式（同 web TagBar 展开态 flex-wrap gap-2）：胶囊宽随内容、
        // 自动换行、行距 8dp；固定列 Grid 会把长短胶囊塞进等宽格且行贴行（用户反馈「挤在一块」）。
        // TV 保持 Grid + spanSizeLookup（header 满行），D-pad 走位不变。
        panelRv.layoutManager = if (tv) {
            GridLayoutManager(this, spanCount()).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int =
                        if (panelAdapter.items[position] is TagPanelAdapter.Item.Header) spanCount else 1
                }
            }
        } else {
            com.google.android.flexbox.FlexboxLayoutManager(this).apply {
                flexWrap = com.google.android.flexbox.FlexWrap.WRAP
            }
        }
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

        modeBtn.setOnClickListener { mode = if (mode == "photo") "video" else "photo"; selectedFolder = null; render() }
        layoutBtn.setOnClickListener {
            layout = if (layout == "masonry") "justified" else "masonry"
            getSharedPreferences("album", MODE_PRIVATE).edit().putString("layout", layout).apply()
            render()
        }
        findViewById<Button>(R.id.retry_btn).setOnClickListener { load() }

        applyGrid()
        // 首张缩略图到达 → 骨架相结束（两适配器占位切回同色），慢网首屏不再整屏黑
        val firstLightCb = {
            if (!firstLight) {
                firstLight = true
                gridAdapter.skeleton = false
                justifiedAdapter.skeleton = false
                gridAdapter.notifyDataSetChanged()
                justifiedAdapter.notifyDataSetChanged()
            }
        }
        gridAdapter.onFirstLight = firstLightCb
        justifiedAdapter.onFirstLight = firstLightCb
        load()
    }

    // 列数按屏宽自适应：1080p 电视（960dp）→ 4 列，手机 → 2 列
    private fun spanCount(): Int =
        (resources.configuration.screenWidthDp / 220).coerceIn(2, 6)

    private fun atTop(): Boolean = grid.computeVerticalScrollOffset() == 0

    // 回顶浮钮（同 web BackToTop）：滚过 1.5 屏淡入、近顶淡出；面板开着时不抢层。
    // TV 同有（用户新需求推翻早前「TV 不做」）：淡淡的半透箭头、遥控器可焦点选中；
    // 隐藏时不可焦点，免 D-pad 踩隐形钮；回顶后焦点交还 header
    private fun updateBackTop() {
        val show = !panelOpen &&
            grid.computeVerticalScrollOffset() > resources.displayMetrics.heightPixels * 1.5
        backTop.isClickable = show
        backTop.isFocusable = show
        // 0.5 用户反馈太淡看不清；0.8 仍「淡淡的」但亮照片上可辨，聚焦全透+金环
        val alpha = if (!show) 0f else if (tv && !backTop.hasFocus()) 0.8f else 1f
        backTop.animate().alpha(alpha)
            .scaleX(if (backTop.hasFocus()) 1.06f else 1f)
            .scaleY(if (backTop.hasFocus()) 1.06f else 1f)
            .translationY(if (show) 0f else dp(this, 12).toFloat())
            .setDuration(200).start()
        if (!show && backTop.hasFocus()) {
            backTop.clearFocus()
            backTop.post { grid.getChildAt(0)?.requestFocus() }
        }
    }

    // ── 圣诞皮肤：开关只切氛围层（雪花/字标/细线），照片内容与焦点走位不受影响 ──
    private fun toggleXmas() {
        xmas = !xmas
        getSharedPreferences("album", MODE_PRIVATE).edit().putBoolean("xmas_skin", xmas).apply()
        applyXmas()
    }

    private fun applyXmas() {
        snow.visibility = if (xmas) View.VISIBLE else View.GONE
        if (xmas) snow.start() else snow.stop()
        lights.visibility = if (xmas) View.VISIBLE else View.GONE
        if (xmas) lights.start() else lights.stop()
        wordmark.text = if (xmas) "帧忆 🎄" else getString(R.string.app_name)
        // 皮肤开：彩灯串取代细线（TV 细线本就 GONE）；关：还原手机细线
        headerLine.visibility = if (!xmas && !tv) View.VISIBLE else View.GONE
        skinBtn.setBackgroundResource(if (xmas) R.drawable.xmas_btn_bg else R.drawable.icon_btn_bg)
        skinBtn.alpha = if (xmas) 1f else 0.4f
        skinChip.isSelected = xmas
    }

    // 字标单击 = home（同 web goHome）：回照片墙全部标签、收面板、恢复头部、平滑回顶。
    // TV 不加焦点位（遥控器走位地图不变），仅手机/鼠标可点
    private fun goHome() {
        if (panelOpen) closePanel()
        mode = "photo"
        selectedFolder = null
        headerAdapter.setVisible(true)
        render(scrollTop = false)
        grid.smoothScrollToPosition(0)
    }

    // chip 点选（TV/手机共用）：切筛选 + 渲染。独立成方法而非写在 folderAdapter 初始化
    // lambda 里——lambda 内回引 folderAdapter 自身会触发 Kotlin 递归类型推断编译错误。
    private fun selectFolder(key: String?) {
        val same = key == selectedFolder
        selectedFolder = key
        render()
        // 滚动中再点同一 chip：notifyDataSetChanged 会打断 scroller 停在半路，
        // 同 web 再点同 tag 重触发 scrollIntoView——补一次 retarget
        if (same && !tv) scrollBarToSelected()
        // TV：选中后焦点必须留在当前 chip，左/右才是「当前标签的邻位」而非从头开始。
        // 选中态刷新会重建被聚焦的 chip 视图、焦点随之丢失（用户反馈：选中后按左/右
        // 从下标 0 开始）。preDraw（布局完成后 VH 必存在，post 在慢设备可能早于布局）
        // 把焦点显式交还选中 chip——与 openPanel 自动聚焦同一套时序保障。
        if (tv) {
            val pos = folderAdapter.posOf(key)
            if (pos >= 0) {
                folderBar.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        folderBar.viewTreeObserver.removeOnPreDrawListener(this)
                        folderBar.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                        return true
                    }
                })
            }
        }
    }

    // chip 栏内容签名：内容没变就不 notifyDataSetChanged——后台数据接管的 render 会
    // 打断进行中的平滑滚动（scroller 目标 child 被 rebind 即停，实测停半路/差几十 px）；
    // 用户点选路径先 notify 再 post 滚动，不受影响
    private var lastFolderStruct: String? = null
    private var lastFolderSelected: String? = null
    private fun notifyFolderBar() {
        val struct = folderAdapter.tags.joinToString(",") { it.key } +
            "/${folderAdapter.total}/${folderAdapter.expanded}"
        val sel = folderAdapter.selected
        if (struct == lastFolderStruct) {
            // 仅选中态变：只刷新旧两个 chip。整行 notifyDataSetChanged 会重建视图、
            // 遥控器焦点落回首 chip（用户反馈：选中哈尔滨后再按右从头开始）
            if (sel != lastFolderSelected) {
                folderAdapter.posOf(lastFolderSelected).takeIf { it >= 0 }
                    ?.let { folderAdapter.notifyItemChanged(it) }
                folderAdapter.posOf(sel).takeIf { it >= 0 }
                    ?.let { folderAdapter.notifyItemChanged(it) }
            }
        } else {
            // 结构变（数据接管/面板开合）：全量刷，但焦点交还原 chip 位
            val focusedPos =
                if (folderBar.hasFocus()) folderBar.findFocus()?.tag as? Int else null
            folderAdapter.notifyDataSetChanged()
            if (focusedPos != null) folderBar.post {
                folderBar.findViewHolderForAdapterPosition(focusedPos)?.itemView?.requestFocus()
            }
        }
        lastFolderStruct = struct
        lastFolderSelected = sel
    }

    // 选中 chip 平滑滚到距左缘 16dp（同 web scrollIntoView smooth inline start）。
    // SNAP_TO_START 已对齐 padding 缘，再减 offset 会双重计 padding 滚到贴左缘（实测左偏 42px）
    private fun scrollBarToSelected() {
        folderBar.post {
            val idx = folderAdapter.posOf(selectedFolder)
            if (idx < 0) return@post
            val lm = folderBar.layoutManager as LinearLayoutManager
            val v = lm.findViewByPosition(idx)
            if (v != null) {
                // 精确差值平滑滚：选中项左缘对齐 padding 缘。不用 LinearSmoothScroller——
                // 它会被随后的 notify 打断停在半路（选中项切半截，实证）
                val dx = v.left - folderBar.paddingLeft
                if (dx != 0) folderBar.smoothScrollBy(
                    dx, 0, android.view.animation.DecelerateInterpolator(),
                    (Math.abs(dx) * 0.6f).toInt().coerceIn(180, 450)
                )
            } else {
                lm.scrollToPositionWithOffset(idx, folderBar.paddingLeft)
            }
            // 焦点契约：选中后焦点必须留在选中 chip（内部任何清焦点路径都兜底交还），
            // 否则右键从别处起跳=用户反馈「跳去瀑布流钮/跳好几格」
            folderBar.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus()
        }
    }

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
        firstLight = false
        if (Repo.photos.isEmpty()) showSplash()
        errorOverlay.visibility = View.GONE

        scope.launch {
            // 1. SWR：30 分钟内的磁盘快照立即渲染（慢网/断网也准点进，同 web）
            if (Repo.readCache()) {
                render()
                hideSplash()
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
                hideSplash()
            } catch (e: Exception) {
                if (Repo.photos.isEmpty()) {
                    hideSplash()
                    errorOverlay.visibility = View.VISIBLE
                    errorText.text = "加载失败：${e.message}"
                }
            }
        }
    }

    // 加载遮罩（同 web SplashScreen）：TV=锦瑟整阕淡入+署名 0.5s+打字点 0.7s；手机=仅打字点。
    // 打字点 1.4s bounce（translateY -10dp + alpha 0.3→1），逐点 0.2s 错峰，取代转圈
    private fun showSplash() {
        loadingOverlay.visibility = View.VISIBLE
        splashPoem.visibility = if (tv) View.VISIBLE else View.GONE
        splashSign.visibility = if (tv) View.VISIBLE else View.GONE
        if (tv) {
            splashPoem.alpha = 0f
            splashPoem.animate().alpha(1f).setDuration(250).start()
            splashSign.alpha = 0f
            splashSign.animate().alpha(1f).setStartDelay(500).setDuration(250).start()
            splashDots.alpha = 0f
            splashDots.animate().alpha(1f).setStartDelay(700).setDuration(250).start()
        } else {
            splashDots.alpha = 1f
        }
        dotAnims.forEach { it.cancel() }; dotAnims.clear()
        for (i in 0 until splashDots.childCount) {
            val d = splashDots.getChildAt(i)
            val a = android.animation.ObjectAnimator.ofPropertyValuesHolder(
                d,
                android.animation.PropertyValuesHolder.ofKeyframe(
                    "alpha",
                    android.animation.Keyframe.ofFloat(0f, 0.3f),
                    android.animation.Keyframe.ofFloat(0.4f, 1f),
                    android.animation.Keyframe.ofFloat(0.8f, 0.3f),
                    android.animation.Keyframe.ofFloat(1f, 0.3f)
                ),
                android.animation.PropertyValuesHolder.ofKeyframe(
                    "translationY",
                    android.animation.Keyframe.ofFloat(0f, 0f),
                    android.animation.Keyframe.ofFloat(0.4f, -dp(this, 10).toFloat()),
                    android.animation.Keyframe.ofFloat(0.8f, 0f),
                    android.animation.Keyframe.ofFloat(1f, 0f)
                )
            )
            a.duration = 1400
            a.repeatCount = android.animation.ValueAnimator.INFINITE
            a.startDelay = i * 200L
            a.start()
            dotAnims.add(a)
        }
    }

    private fun hideSplash() {
        loadingOverlay.visibility = View.GONE
        dotAnims.forEach { it.cancel() }; dotAnims.clear()
    }

    // 手机手势：网格上左右滑切换标签（参数逐字同 web useSwipeNav）：
    // |dx|>70dp、<600ms、明显横向；左右 10% 边缘避让；手势中纵滚 >40dp 放弃；
    // 头部/tag 栏自身不触发；只监听不拦截，竖向滚动完全不受影响
    private fun installSwipeNav() {
        if (tv) return
        var sx = 0f; var sy = 0f; var st = 0L; var sScroll = 0; var tracking = false
        grid.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        val headerBottom = headerView.top + headerView.height
                        tracking = !panelOpen && e.y >= headerBottom
                        sx = e.x; sy = e.y; st = System.currentTimeMillis()
                        sScroll = grid.computeVerticalScrollOffset()
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        if (!tracking) return false
                        tracking = false
                        val dx = e.x - sx; val dy = e.y - sy
                        val dt = System.currentTimeMillis() - st
                        if (Math.abs(grid.computeVerticalScrollOffset() - sScroll) > dp(this@MainActivity, 40)) return false
                        if (dt >= 600 || Math.abs(dx) <= dp(this@MainActivity, 70) || Math.abs(dx) <= Math.abs(dy)) return false
                        val w = resources.displayMetrics.widthPixels
                        if (sx < w * 0.1f || sx > w * 0.9f) return false
                        val keys = listOf<String?>(null) + folderAdapter.tags.map { it.key }
                        val i = keys.indexOf(selectedFolder)
                        val ni = if (dx < 0) i + 1 else i - 1 // 左滑→下一个标签；右滑→上一个
                        if (ni < 0 || ni >= keys.size) return false
                        selectedFolder = keys[ni]
                        render()
                        @Suppress("DEPRECATION")
                        (getSystemService(VIBRATOR_SERVICE) as android.os.Vibrator).vibrate(15)
                    }
                }
                return false
            }
        })
    }

    private fun renderFolderBarFromIndex() {
        val tags = Repo.sortTags(
            Repo.indexFolders.map { TagItem(it.key, "${Tags.iconFor(it.key)} ${it.key}", it.count) }
        )
        folderAdapter.tags = tags
        folderAdapter.total = Repo.indexFolders.sumOf { it.count }
        folderAdapter.selected = selectedFolder
        notifyFolderBar()
        // 索引先到：静态占位格立即铺首屏（只占位不表演），遮罩收起露出结构；
        // 全量 manifest 到达后 render() 接管真数据（用户反馈慢网打开下面整屏黑）
        buildSkeletonGrid()
        hideSplash()
    }

    // 骨架格：按索引总数铺 min(total, 列数×4) 个假卡（3:4 与 1:1 混排仿瀑布流纹理），
    // 点击无效（openItem 有 loaded 门槛）；真数据到达即被 render() 替换
    private fun buildSkeletonGrid() {
        val n = minOf(folderAdapter.total, spanCount() * 4)
        val fakes = (0 until n).map {
            Photo(
                id = "sk$it", title = "", s3Key = "", folder = "", dateTaken = "",
                lastModified = "", width = 3, height = if (it % 3 == 0) 3 else 4,
                size = 0, thumbnailKey = null, previewKey = null, hidden = false
            )
        }
        gridAdapter.skeleton = true
        gridAdapter.items = fakes
        gridAdapter.notifyDataSetChanged()
        justifiedAdapter.skeleton = true
        val targetDp = if (tv) {
            (resources.configuration.screenHeightDp * 0.32).toInt().coerceIn(180, 420)
        } else 180
        justifiedAdapter.targetHPx = dp(this, targetDp)
        justifiedAdapter.gapPx = 2
        val rvW = grid.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val innerW = rvW - 2 * dp(this, 5) - dp(this, 3)
        justifiedAdapter.photos = fakes
        justifiedAdapter.rows = JustifiedAdapter.buildRows(
            fakes, justifiedAdapter.targetHPx, innerW, justifiedAdapter.gapPx
        )
        justifiedAdapter.notifyDataSetChanged()
    }

    private var lastUserKey: String? = null
    private var firstLight = false // 首张缩略图到达：骨架相结束，占位切回同色免竖缝

    private fun render(scrollTop: Boolean = true) {
        // 全量未到：保留骨架格与索引 tag 栏，只同步选中态（点 tag/翻布局不抹骨架）
        if (!Repo.loaded) {
            folderAdapter.selected = selectedFolder
            notifyFolderBar()
            return
        }
        gridAdapter.skeleton = !firstLight
        justifiedAdapter.skeleton = !firstLight
        // 仅用户主动切换（模式/文件夹/布局）才回顶；后台数据接管不打断滚动位置
        val userKey = "$mode/$selectedFolder/$layout"
        val userChanged = userKey != lastUserKey
        lastUserKey = userKey
        // 二元开关只列「去向」：当前模式由内容自明，选中态冗余（用户定案省一个按钮）；
        // 布局钮同规则（邻钮语义统一=点了去哪），菜单同
        modeBtn.text = if (mode == "photo") "🎬 视频" else "📸 照片"
        layoutBtn.visibility = if (mode == "photo") View.VISIBLE else View.GONE
        layoutBtn.text = if (layout == "masonry") "▤ 照片墙" else "▦ 瀑布流"
        menuMode.text = if (mode == "photo") "🎬 视频" else "📸 照片"
        menuLayout.text = if (layout == "masonry") "▤ 照片墙" else "▦ 瀑布流"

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
                justifiedAdapter.gapPx = 2 // 发丝缝（物理 px 不随密度）：无缝墙直角才不穿孔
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
        notifyFolderBar()
        headerAdapter.setVisible(true) // 筛选切换算活动，头部恢复可见
        if (userChanged && scrollTop) grid.scrollToPosition(0)
        // 选中标签平滑滚到最左端（web scrollIntoView smooth inline start；
        // 用户反馈要「有一点小动画，后面的 tag 往前滚动」）；TV 同权（用户指定：
        // 选中排到第一页，配合焦点不重置，右键从选中项继续）
        if (userChanged) scrollBarToSelected()
        // 入场同 web animate-fade-up：0.7s 上浮+微缩放+逐卡 30ms 错峰，遮罩筛选切换的
        // 网格重加载跳变（用户反馈硬切「闪一下、页面打架」）；TV 同样要（用户明确要求），
        // 只动 alpha/位移/缩放不清焦点，D-pad 走位不受影响
        if (userChanged) {
            // 不用 LayoutAnimationController：动画进行中清控制器会 NPE 崩在
            // ViewGroup.dispatchDraw（FLAG_RUN_ANIMATION 还在、mLayoutAnimation 已 null，
            // 冷启动实测崩溃）。改对可见卡逐个手动错峰 ViewPropertyAnimator；
            // header 跳过（同 web 不重挂载、不参与入场）
            grid.post {
                val rise = dp(this, 24).toFloat()
                val interp = android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f)
                var delay = 0L
                for (i in 0 until grid.childCount) {
                    val v = grid.getChildAt(i)
                    if (grid.getChildAdapterPosition(v) == 0) continue
                    v.animate().cancel()
                    v.alpha = 0f; v.translationY = rise; v.scaleX = 0.94f; v.scaleY = 0.94f
                    v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                        .setStartDelay(delay).setDuration(700).setInterpolator(interp).start()
                    delay += 30
                }
            }
        }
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
        // 面板贴在头部下缘（同 web top-full）；内容自适应高、超 65vh 才限高滚动（同 web max-h）
        val lp = panelSheet.layoutParams as android.widget.FrameLayout.LayoutParams
        lp.topMargin = if (headerView.height > 0) headerView.height else dp(this, 100)
        lp.height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        panelSheet.layoutParams = lp
        panelRv.layoutParams = panelRv.layoutParams.apply {
            height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        }
        panelSheet.post {
            val max = (resources.displayMetrics.heightPixels * 0.65).toInt()
            if (panelSheet.height > max) {
                panelRv.layoutParams = panelRv.layoutParams.apply {
                    height = max - (panelSheet.height - panelRv.height)
                }
            }
        }
        panelOverlay.visibility = View.VISIBLE
        panelOpen = true
        expandBtn.text = "×"
        expandBtn.isSelected = true
        expandBtn.setTextColor(0xCC000000.toInt()) // 白底圆钮配黑字（同 web 展开态）
        updateBackTop()
        // 面板开着时屏蔽遮罩背后（网格+头部）的焦点：否则 D-pad 会走到掩罩下的缩略图，
        // 表现为「面板里选不中、滑不动」（电视真机用户反馈）。
        // grid 自身也要失焦资格：触摸模式下开面板时 tag.requestFocus 无效，
        // 首个方向键退出触摸模式后框架会把焦点给默认焦点视图（grid RV 自身）→ 方向键全死
        grid.descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        grid.isFocusable = false
        folderAdapter.expanded = true
        folderAdapter.notifyItemChanged(folderAdapter.expandPos)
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
        folderAdapter.notifyItemChanged(folderAdapter.expandPos)
        expandBtn.text = "＝"
        expandBtn.isSelected = false
        expandBtn.setTextColor(0xB3FFFFFF.toInt())
        updateBackTop()
        // 焦点交还（TV）：在顶部回索引 chip，否则回网格，避免遥控器失焦
        if (tv) {
            if (atTop()) {
                // 焦点交还第一屏索引 chip（TV 筛选入口）
                folderBar.post {
                    folderBar.findViewHolderForAdapterPosition(folderAdapter.expandPos)
                        ?.itemView?.requestFocus()
                }
            } else {
                grid.post { grid.requestFocus() }
            }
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
        if (!Repo.loaded) return // 骨架格点击无效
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
        if (xmas) snow.start()
        if (xmas) lights.start()
        scheduleIdleHide()
    }

    override fun onPause() {
        idleHandler.removeCallbacks(hideBars)
        snow.stop() // 离开首页（灯箱/视频/后台）停帧驱动，不空转耗电
        lights.stop()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
