package xyz.dawei666.album

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load

// 照片墙（justified，同 web JustifiedGrid 口径）：按目标行高贪心封行，
// 封行整行缩放到恰好铺满容器宽（行内等高、两端齐平）；尾行保持目标行高不拉伸。
// 一行 = 一个 adapter item（横向 LinearLayout），行级回收控制内存。
class JustifiedAdapter(private val onClick: (Int) -> Unit) : RecyclerView.Adapter<JustifiedAdapter.VH>() {

    // 行只存下标+宽高比；像素高度 bind 时按容器宽算（换屏/旋转自然适配）
    class Row(val idx: List<Int>, val aspects: List<Float>, val aspectSum: Float, val closed: Boolean)

    var photos: List<Photo> = emptyList()
    var rows: List<Row> = emptyList()
    var targetHPx: Int = 0
    var gapPx: Int = 0
    // 同 GridAdapter：初始加载相静态浅灰占位格（无动画），首图到达切回同色占位
    var skeleton = false
    var onFirstLight: (() -> Unit)? = null

    private var rv: RecyclerView? = null

    class VH(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        rv = recyclerView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val ll = LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false // 聚焦放大不裁切
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT
            )
        }
        return VH(ll)
    }

    override fun getItemCount() = rows.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val r = rows[position]
        // 入场动画残影防护：回收复用的 view 可能还在 fade-up 半路，bind 时复位
        holder.row.animate().cancel()
        holder.row.alpha = 1f; holder.row.translationY = 0f
        holder.row.scaleX = 1f; holder.row.scaleY = 1f
        val ctx = holder.row.context
        val rvWidth = rv?.width?.takeIf { it > 0 }
            ?: ctx.resources.displayMetrics.widthPixels
        val pad = (rv?.paddingLeft ?: 0) + (rv?.paddingRight ?: 0)
        val innerW = rvWidth - pad - gapPx

        // 封行行高 = (容器宽 - 行内间隙) / 宽高比和（同 web 归一化防浮点溢出）
        val h = if (r.closed) (innerW - gapPx * (r.idx.size - 1)) / r.aspectSum else targetHPx.toFloat()

        holder.row.removeAllViews()
        // 行缝=发丝缝（同横向 gapPx）：decoration 对 justified 早退不管行距，行自己补
        (holder.row.layoutParams as RecyclerView.LayoutParams).bottomMargin = gapPx
        val inflater = LayoutInflater.from(ctx)
        for (i in r.idx.indices) {
            val ph = photos[r.idx[i]]
            val w = (h * r.aspects[i]).toInt()
            val cell = inflater.inflate(R.layout.item_grid, holder.row, false) as FrameLayout
            // 照片墙=无缝马赛克墙：直角（圆角会在发丝缝交点留穿孔缺口）+ 方角焦点描边；
            // 瀑布流仍圆角=「物件挂墙」，两模式两语言（设计定案，web 同改）
            cell.foreground = ctx.getDrawable(R.drawable.focus_border_square)
            val lp = LinearLayout.LayoutParams(w, h.toInt())
            if (i < r.idx.size - 1) lp.marginEnd = gapPx
            cell.layoutParams = lp
            cell.tag = r.idx[i]
            // 行末卡再按右=回顶浮钮（同 GridAdapter 最右列链接，TV 遥控器可达）
            cell.nextFocusRightId =
                if (i == r.idx.size - 1) R.id.back_top else View.NO_ID
            cell.setOnFocusChangeListener { view, hasFocus ->
                val s = if (hasFocus) 1.06f else 1f
                view.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
            cell.setOnClickListener { onClick(it.tag as Int) }
            val thumb = cell.findViewById<ImageView>(R.id.thumb)
            thumb.load(Config.gridPhotoSrc(ph)) {
                placeholder(if (skeleton) R.drawable.placeholder_skeleton else R.drawable.placeholder_photo)
                crossfade(true)
                listener(onSuccess = { _, _ -> onFirstLight?.invoke() })
            }
            cell.findViewById<TextView>(R.id.badge).visibility = View.GONE
            holder.row.addView(cell)
        }
    }

    override fun onViewRecycled(holder: VH) {
        // 离屏行释放位图引用（Coil 内存缓存仍持有，回滚秒出）
        for (i in 0 until holder.row.childCount) {
            (holder.row.getChildAt(i) as? FrameLayout)
                ?.findViewById<ImageView>(R.id.thumb)?.setImageDrawable(null)
        }
    }

    companion object {
        // 贪心封行（移植 web JustifiedGrid rows useMemo）：累加宽高比×目标行高超出容器宽即封行
        fun buildRows(photos: List<Photo>, targetHPx: Int, innerWPx: Int, gapPx: Int): List<Row> {
            val out = ArrayList<Row>()
            var idx = ArrayList<Int>()
            var aspects = ArrayList<Float>()
            var sum = 0f
            for (i in photos.indices) {
                val p = photos[i]
                val a = if (p.width > 0 && p.height > 0) p.width.toFloat() / p.height else 1f
                idx.add(i)
                aspects.add(a)
                sum += a
                if (sum * targetHPx >= innerWPx) {
                    out.add(Row(idx, aspects, sum, true))
                    idx = ArrayList()
                    aspects = ArrayList()
                    sum = 0f
                }
            }
            if (idx.isNotEmpty()) out.add(Row(idx, aspects, sum, false)) // 尾行不拉伸
            return out
        }
    }
}
