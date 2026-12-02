package xyz.dawei666.album

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.Coil
import coil.load
import coil.request.ImageRequest

// 灯箱：preview 级大图（与 web TV 模式同分级，不出原图）。
// 列表直接读 Repo.displayPhotos——与网格所见完全一致，无需 Intent 传大列表。
// 遥控器口径逐条对齐 web PhotoLightbox：
//   看图态：左/右 = 上/下一张（手动不循环）；确认/Enter = 幻灯片播放/暂停；返回 = 退出；
//   ↑ 聚焦顶栏按钮 → 顶栏态：←→ 按钮间走位、Enter 执行聚焦项、↓ 回看图态（同 web tvNavigation）。
//   顶栏右上三按钮同 web TV 版：▶/⏸ 幻灯片、⛶ 放大全屏（fit↔铺满）、× 回网格（不是退应用）。
//   幻灯片每 4 秒循环切下一张；TV 打开后 5 秒无操作自动开播（5 秒内按任意键取消自动播）。
//   播放中 TV=纯照片（顶栏+信息栏全程隐藏，暂停才恢复）；手机=无操作 2.5 秒隐藏、触摸唤回。
//   播放中套 Ken Burns 缓慢推近（1.0→1.06 / 4s，同 web）；
//   预载：offscreen ±2 bind 同参数请求 + 再 enqueue +3/+4（同尺寸同格式暖内存缓存）→ 切换 MEMORY 命中秒开。
class LightboxActivity : Activity() {

    private lateinit var pager: ViewPager2
    private lateinit var topBar: View
    private lateinit var infoBar: View
    private lateinit var titleText: TextView
    private lateinit var metaText: TextView
    private lateinit var playBtn: TextView
    private lateinit var fullBtn: TextView
    private lateinit var closeBtn: TextView

    private val photos get() = Repo.displayPhotos
    private val handler = Handler(Looper.getMainLooper())
    private var tv = false
    private var playing = false
    private var fill = false // ⛶ 放大全屏：fitCenter 黑边 ↔ centerCrop 铺满裁切
    private var autoStartCanceled = false
    private var centerHandled = false
    private var kenBurns: ObjectAnimator? = null

    // 幻灯片：每 4 秒循环切下一张（同 web setInterval 4000 + modulo）
    private val advance = Runnable {
        if (playing && photos.size > 1) {
            pager.setCurrentItem((pager.currentItem + 1) % photos.size, true)
        }
    }
    // 影院模式：播放中无操作 2.5 秒隐藏顶栏+信息栏（同 web cinematic uiVisible）；
    // 焦点在顶栏按钮上时不藏（遥控器正在走位，藏了会失焦）
    private val hideUi = Runnable {
        if (topBar.hasFocus()) return@Runnable
        topBar.visibility = View.GONE
        infoBar.visibility = View.GONE
    }
    // TV：打开 5 秒无操作自动开播（同 web TV_MODE setTimeout 5000）
    private val autoStart = Runnable { if (!autoStartCanceled) setPlaying(true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        setContentView(R.layout.activity_lightbox)

        tv = isTv()
        pager = findViewById(R.id.pager)
        topBar = findViewById(R.id.lb_top_bar)
        infoBar = findViewById(R.id.info_bar)
        titleText = findViewById(R.id.lb_title)
        metaText = findViewById(R.id.lb_meta)
        playBtn = findViewById(R.id.lb_play)
        fullBtn = findViewById(R.id.lb_full)
        closeBtn = findViewById(R.id.lb_close)
        // 触摸入口（同 web 顶栏按钮）；TV 走确认键，按钮不抢焦点
        playBtn.setOnClickListener { onUserActivity(); setPlaying(!playing) }
        fullBtn.setOnClickListener { onUserActivity(); toggleFullscreen() }
        closeBtn.setOnClickListener { onUserActivity(); finish() } // × 回网格，非退应用
        if (photos.size < 2) playBtn.visibility = View.GONE

        if (photos.isEmpty()) {
            finish()
            return
        }

        pager.adapter = LightboxAdapter()
        // 预载相邻两张（bind 即发起同参数请求，暖内存缓存）；更远的靠 preloadAhead
        pager.offscreenPageLimit = 2
        val pos = intent.getIntExtra("pos", 0).coerceIn(0, photos.size - 1)
        pager.setCurrentItem(pos, false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateInfo(position)
                preloadAhead(position)
                if (playing) {
                    scheduleAdvance() // 换图重置 4 秒计时（同 web effect deps index）
                    startKenBurns()
                }
            }
        })
        updateInfo(pos)
        preloadAhead(pos)
        // 默认焦点给 pager=看图态（同 web TV 初始态）：确认=播放/暂停，而非顶栏按钮 click
        pager.post { pager.requestFocus() }
        if (isTv() && photos.size >= 2) handler.postDelayed(autoStart, 5_000)
    }

    private fun updateInfo(p: Int) {
        val ph = photos.getOrNull(p) ?: return
        titleText.text = ph.title.ifEmpty { "无题" }
        metaText.text = "${Tags.iconFor(ph.folder)} ${ph.folder} · ${ph.dateTaken.take(10)} · ${p + 1} / ${photos.size}" +
            if (playing) " · ● 播放中" else ""
    }

    // 预载 +3/+4（±2 已由 offscreenPageLimit 覆盖）。
    // 关键：预载请求必须与 bind 请求同尺寸同色彩格式——Coil 内存缓存键含 size/config，
    // 参数不一致只暖磁盘、bind 仍现场解码（幻灯片转圈根因）；同参数则 bind 直接 MEMORY 命中秒开
    private fun preloadAhead(p: Int) {
        if (photos.size < 5) return
        val w = screenW()
        val h = screenH()
        for (d in 3..4) {
            val ph = photos[(p + d) % photos.size]
            Coil.imageLoader(this).enqueue(
                ImageRequest.Builder(this)
                    .data(Config.lightboxPhotoSrc(ph))
                    .size(w, h)
                    .allowRgb565(false)
                    .build()
            )
        }
    }

    private fun screenW() = pager.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
    private fun screenH() = pager.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

    private fun scheduleAdvance() {
        handler.removeCallbacks(advance)
        handler.postDelayed(advance, 4_000)
    }

    private fun showUiThenHide() {
        topBar.visibility = View.VISIBLE
        infoBar.visibility = View.VISIBLE
        handler.removeCallbacks(hideUi)
        handler.postDelayed(hideUi, 2_500)
    }

    private fun setPlaying(p: Boolean) {
        if (photos.size < 2) return
        playing = p
        playBtn.text = if (p) "⏸" else "▶"
        handler.removeCallbacks(advance)
        if (p) {
            scheduleAdvance()
            startKenBurns()
            // 用户口径：TV 播放中=纯照片，顶栏+信息栏全程不出现（比 web 更彻底）；
            // 手机保留触摸唤回（无确认键，否则播放中无法暂停）
            if (tv) {
                handler.removeCallbacks(hideUi)
                topBar.visibility = View.GONE
                infoBar.visibility = View.GONE
            } else {
                showUiThenHide()
            }
        } else {
            stopKenBurns()
            handler.removeCallbacks(hideUi)
            topBar.visibility = View.VISIBLE
            infoBar.visibility = View.VISIBLE
        }
        updateInfo(pager.currentItem)
    }

    // ⛶ 放大全屏：web 的 ⛶ 是浏览器全屏，原生无浏览器 chrome 可退，
    // 映射为 fit↔铺满（竖图电视两侧大黑边 ↔ 铺满屏幕裁切），两种形态都有可见效果
    private fun toggleFullscreen() {
        fill = !fill
        applyScaleType()
    }

    // 切换当前在屏页（含预载页）的 scaleType；后续 bind 读 fill 保持一致
    private fun applyScaleType() {
        val st = if (fill) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        for (i in 0 until rv.childCount) {
            (rv.getChildViewHolder(rv.getChildAt(i)) as? LightboxAdapter.VH)?.image?.scaleType = st
        }
    }

    // ViewPager2 不暴露 findViewHolder：child 0 是其内部 RecyclerView
    private fun currentHolder(): LightboxAdapter.VH? =
        (pager.getChildAt(0) as? RecyclerView)
            ?.findViewHolderForAdapterPosition(pager.currentItem) as? LightboxAdapter.VH

    // Ken Burns：播放中当前图 4 秒缓慢推近 1.0→1.06（同 web；缩放态除外这里无手势缩放）
    private fun startKenBurns() {
        stopKenBurns()
        val vh = currentHolder() ?: return
        kenBurns = ObjectAnimator.ofPropertyValuesHolder(
            vh.image,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.06f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.06f)
        ).setDuration(4_000)
        kenBurns?.start()
    }

    private fun stopKenBurns() {
        kenBurns?.cancel()
        kenBurns = null
        currentHolder()?.image?.apply { scaleX = 1f; scaleY = 1f }
    }

    // 任意按键取消「5 秒自动开播」（同 web once keydown cancel）；
    // 播放中手机触摸唤回 UI，TV 保持纯照片（暂停才恢复 UI）
    private fun onUserActivity() {
        autoStartCanceled = true
        handler.removeCallbacks(autoStart)
        if (playing && !tv) showUiThenHide()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) onUserActivity()
        return super.dispatchTouchEvent(ev)
    }

    // 遥控器口径同 web tvNavigation：看图态 ←→ 翻图、确认=播放/暂停、↑ 聚焦顶栏按钮；
    // 顶栏态 ←→ 按钮间走位、Enter 执行聚焦按钮（交给 view 点击）、↓ 回看图态。
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        onUserActivity()
        val topFocused = topBar.hasFocus()
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (!topFocused) {
                    if (playing && tv) return true // 播放中纯照片，↑ 不唤 UI（先确认暂停）
                    if (topBar.visibility != View.VISIBLE) showUiThenHide()
                    playBtn.requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (topFocused) {
                    pager.requestFocus()
                    return true
                }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (topFocused) return super.onKeyDown(keyCode, event) // 按钮间走位
                if (pager.currentItem > 0) pager.currentItem -= 1
                if (playing) scheduleAdvance()
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (topFocused) return super.onKeyDown(keyCode, event)
                if (pager.currentItem < photos.size - 1) pager.currentItem += 1
                if (playing) scheduleAdvance()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (topFocused) return super.onKeyDown(keyCode, event) // 执行聚焦按钮
                centerHandled = true
                setPlaying(!playing)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // 自己处理过的确认键要吞掉 UP：触摸模式退出后焦点可能落到顶栏按钮上，
    // CENTER 的 UP 会再触发一次按钮 click → 播放被双重切换立刻停掉（模拟器实证）
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (centerHandled &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        ) {
            centerHandled = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopKenBurns()
        super.onDestroy()
    }

    private inner class LightboxAdapter : RecyclerView.Adapter<LightboxAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val image: ImageView = v.findViewById(R.id.lb_image)
            val spin: ProgressBar = v.findViewById(R.id.lb_spin)
            val err: TextView = v.findViewById(R.id.lb_err)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_lightbox, parent, false))

        override fun getItemCount() = photos.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ph = photos[position]
            holder.spin.visibility = View.VISIBLE
            holder.err.visibility = View.GONE
            holder.image.scaleX = 1f
            holder.image.scaleY = 1f
            holder.image.scaleType =
                if (fill) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            holder.image.load(Config.lightboxPhotoSrc(ph)) {
                crossfade(true)
                // 与 preloadAhead 同尺寸同格式 → 内存缓存键一致，预载命中秒开
                size(screenW(), screenH())
                // 灯箱保画质：覆盖全局 RGB565，用 ARGB_8888（网格缩略图仍走 565 省内存）
                allowRgb565(false)
                listener(
                    onStart = { holder.spin.visibility = View.VISIBLE },
                    onSuccess = { _, _ -> holder.spin.visibility = View.GONE },
                    onError = { _, _ ->
                        holder.spin.visibility = View.GONE
                        holder.err.visibility = View.VISIBLE
                    }
                )
            }
        }

        override fun onViewRecycled(holder: VH) {
            holder.image.setImageDrawable(null)
            holder.image.scaleX = 1f
            holder.image.scaleY = 1f
        }
    }
}
