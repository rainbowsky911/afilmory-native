package xyz.dawei666.album

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

// 统一网格适配器：照片（thumbnail 级）与视频（coverKey 封面 + 时长角标）共用。
// 内存要点：Coil 按单元格实际尺寸解码（不解原尺寸），RecyclerView 回收离屏位图，
// 配合 AlbumApp 的 48MB 内存缓存上限 → 万张图库也只占几十 MB 位图内存。
class GridAdapter(private val onClick: (Int) -> Unit) : RecyclerView.Adapter<GridAdapter.VH>() {

    var items: List<Any> = emptyList()
    var spanCount: Int = 4
    var masonry = false // 瀑布流：按 manifest 宽高比定高（StaggeredGridLayoutManager）；否则 4:3 等高
    // 初始加载相：占位用静态浅灰格（首张缩略图到达前，慢网不再整屏黑；
    // 无动画——用户反馈扫光表演太多看着累，框子占住位即可）；
    // 首图到达后切回与背景同色占位（免竖缝裂纹，早前用户反馈）
    var skeleton = false
    var onFirstLight: (() -> Unit)? = null

    private fun ph() = if (skeleton) R.drawable.placeholder_skeleton else R.drawable.placeholder_photo

    private var rv: RecyclerView? = null

    class VH(val root: FrameLayout, val thumb: ImageView, val badge: TextView) :
        RecyclerView.ViewHolder(root)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        rv = recyclerView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_grid, parent, false)
        val root = v as FrameLayout
        // 手机+TV 同 web rounded-lg（web TV 版同组件同圆角；原生 TV 曾方角，对照 web 收齐）
        root.roundedCorners(8 * parent.context.resources.displayMetrics.density)
        val thumb = v.findViewById<ImageView>(R.id.thumb)
        val badge = v.findViewById<TextView>(R.id.badge)
        // TV 焦点惯例：聚焦放大 + 描边（描边在 foreground selector 里）
        root.setOnFocusChangeListener { view, hasFocus ->
            val s = if (hasFocus) 1.06f else 1f
            view.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
        root.setOnClickListener {
            val pos = it.tag as? Int ?: return@setOnClickListener
            onClick(pos)
        }
        return VH(root, thumb, badge)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.root.tag = position
        // 入场动画残影防护：回收复用的 view 可能还在 fade-up 半路，bind 时复位
        holder.root.animate().cancel()
        holder.root.alpha = 1f; holder.root.translationY = 0f
        holder.root.scaleX = 1f; holder.root.scaleY = 1f

        // 宽度由 LayoutManager 分配，高度按宽算：照片墙/视频 4:3 等高（电视画廊惯例），
        // 瀑布流按 manifest 宽高比（缺尺寸兜底 1:1，同 web；视频封面 16:9）
        val rvWidth = rv?.width?.takeIf { it > 0 }
            ?: holder.root.context.resources.displayMetrics.widthPixels
        val cellW = rvWidth / spanCount
        val cellH = when {
            !masonry -> cellW * 3 / 4
            item is Photo && item.width > 0 && item.height > 0 -> cellW * item.height / item.width
            item is Video -> cellW * 9 / 16
            else -> cellW
        }
        holder.root.layoutParams = RecyclerView.LayoutParams(
            RecyclerView.LayoutParams.MATCH_PARENT, cellH
        )
        // TV 遥控器可达回顶浮钮：最右列再按右=浮钮（右缘本无导航，链接不抢走位；
        // 浮钮隐藏时不可焦点，链接自然落空）。几何焦点搜索到不了悬浮层（实证）
        holder.root.nextFocusRightId =
            if (position % spanCount == spanCount - 1) R.id.back_top else View.NO_ID

        when (item) {
            is Photo -> {
                holder.badge.visibility = View.GONE
                holder.thumb.load(Config.gridPhotoSrc(item)) {
                    placeholder(ph())
                    crossfade(true)
                    listener(onSuccess = { _, _ -> onFirstLight?.invoke() })
                }
            }
            is Video -> {
                val cover = Config.gridVideoSrc(item)
                if (cover != null) {
                    holder.thumb.load(cover) {
                        placeholder(ph())
                        crossfade(true)
                        listener(onSuccess = { _, _ -> onFirstLight?.invoke() })
                    }
                } else {
                    holder.thumb.setImageResource(ph())
                }
                holder.badge.visibility = View.VISIBLE
                holder.badge.text = if (item.duration > 0) fmtDuration(item.duration) else "视频"
            }
        }
    }

    override fun onViewRecycled(holder: VH) {
        // 离屏即释放位图引用（Coil 内存缓存仍持有，回滚时秒出）
        holder.thumb.setImageDrawable(null)
    }
}