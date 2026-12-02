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
    var mobile = false  // 手机卡圆角（同 web rounded-lg）；TV 保持方角+聚焦描边
    private var rv: RecyclerView? = null

    class VH(val root: FrameLayout, val thumb: ImageView, val badge: TextView) :
        RecyclerView.ViewHolder(root)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        rv = recyclerView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_grid, parent, false)
        val root = v as FrameLayout
        if (mobile) root.roundedCorners(8 * parent.context.resources.displayMetrics.density)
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

        when (item) {
            is Photo -> {
                holder.badge.visibility = View.GONE
                holder.thumb.load(Config.gridPhotoSrc(item)) {
                    placeholder(R.drawable.placeholder_photo)
                    crossfade(true)
                }
            }
            is Video -> {
                val cover = Config.gridVideoSrc(item)
                if (cover != null) {
                    holder.thumb.load(cover) {
                        placeholder(R.drawable.placeholder_photo)
                        crossfade(true)
                    }
                } else {
                    holder.thumb.setImageResource(R.drawable.placeholder_photo)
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