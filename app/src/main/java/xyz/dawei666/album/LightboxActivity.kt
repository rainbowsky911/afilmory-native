package xyz.dawei666.album

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load

// 灯箱：preview 级大图（与 web TV 模式同分级，不出原图），左右导航 + 信息栏。
// 列表直接读 Repo.displayPhotos——与网格所见完全一致，无需 Intent 传大列表。
// 遥控器：左/右 = 上/下一张，确认 = 显隐信息栏，返回 = 退出；触摸滑动由 ViewPager2 原生支持。
class LightboxActivity : Activity() {

    private lateinit var pager: ViewPager2
    private lateinit var infoBar: View
    private lateinit var titleText: TextView
    private lateinit var metaText: TextView

    private val photos get() = Repo.displayPhotos

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        immersive()
        setContentView(R.layout.activity_lightbox)

        pager = findViewById(R.id.pager)
        infoBar = findViewById(R.id.info_bar)
        titleText = findViewById(R.id.lb_title)
        metaText = findViewById(R.id.lb_meta)

        if (photos.isEmpty()) {
            finish()
            return
        }

        pager.adapter = LightboxAdapter()
        // 预载相邻一张（Coil 磁盘缓存命中时秒开，同 web prefetch 思路）
        pager.offscreenPageLimit = 1
        val pos = intent.getIntExtra("pos", 0).coerceIn(0, photos.size - 1)
        pager.setCurrentItem(pos, false)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateInfo(position)
            }
        })
        updateInfo(pos)
    }

    private fun updateInfo(p: Int) {
        val ph = photos.getOrNull(p) ?: return
        titleText.text = ph.title.ifEmpty { "无题" }
        metaText.text = "${Tags.iconFor(ph.folder)} ${ph.folder} · ${ph.dateTaken.take(10)} · ${p + 1} / ${photos.size}"
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (pager.currentItem > 0) pager.currentItem -= 1
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (pager.currentItem < photos.size - 1) pager.currentItem += 1
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                infoBar.visibility = if (infoBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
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
            holder.image.load(Config.lightboxPhotoSrc(ph)) {
                crossfade(true)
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
        }
    }
}