package xyz.dawei666.album

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

// 文件夹 chip 栏：「全部」+ 各 folder（emoji 图标 + 数量）。
// 排序/图标口径与 web buildPhotoTags 完全一致（Repo.sortTags / Tags）。
// 手机形态同 web TagBar coarse 分支：圆胶囊（选中白底黑字）+ 右缘常驻展开钮（在 MainActivity）。
// TV：「☰ 索引」chip 插在第一屏第 5 个 tag 后（expandPos）——曾放末位（要横滑到最后，
// 用户反馈）、曾改固定右缘浮钮（与 chip 右缘重叠，D-pad 几何焦点搜索不可达，用户反馈
// 选中不了）；行内第一屏位置遥控器右几下即达
class FolderAdapter(private val onClick: (String?) -> Unit, private val onExpand: () -> Unit) :
    RecyclerView.Adapter<FolderAdapter.VH>() {

    var tags: List<TagItem> = emptyList()
    var total: Int = 0
    var selected: String? = null   // null = 全部
    var expanded = false           // 索引面板开合（TV 索引 chip 文案联动）
    var mobile = false

    // TV 索引 chip 行内位置：第一屏第 5 个 tag 后；tag 不足 5 个时落末位
    val expandPos: Int get() = if (mobile) -1 else minOf(6, tags.size + 1)

    // 选中 key 的 adapter 位置（计入 TV 索引 chip 插位）；不存在 -1
    fun posOf(key: String?): Int {
        if (key == null) return 0
        val i = tags.indexOfFirst { it.key == key }
        if (i < 0) return -1
        val p = i + 1
        return if (!mobile && p >= expandPos) p + 1 else p
    }

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layout = if (mobile) R.layout.item_pill else R.layout.item_folder
        val v = LayoutInflater.from(parent.context).inflate(layout, parent, false) as TextView
        // item_pill 的 marginBottom 12dp 是面板流式行距；chip 栏单行不需要，
        // 留着会把整行撑高、同排 ≡ 圆钮中心线被推低（用户反馈不在一条线）
        if (mobile) (v.layoutParams as RecyclerView.LayoutParams).bottomMargin = 0
        v.setOnClickListener {
            val pos = it.tag as? Int ?: return@setOnClickListener
            if (pos == expandPos) onExpand()
            else onClick(if (pos == 0) null else tags[if (!mobile && pos > expandPos) pos - 2 else pos - 1].key)
        }
        return VH(v)
    }

    override fun getItemCount() = tags.size + 1 + if (mobile) 0 else 1 // 全部 + tags + (TV 索引 chip)

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.text.tag = position
        when {
            position == 0 -> {
                holder.text.text =
                    if (mobile) pillLabel("全部", total, selected == null) else "🖼️ 全部 ($total)"
                holder.text.isSelected = selected == null
            }
            position == expandPos -> {
                holder.text.text = if (expanded) "× 收起" else "☰ 索引"
                holder.text.isSelected = false
            }
            else -> {
                val t = tags[if (!mobile && position > expandPos) position - 2 else position - 1]
                holder.text.text =
                    if (mobile) pillLabel(t.name, t.count, selected == t.key) else "${t.name} (${t.count})"
                holder.text.isSelected = selected == t.key
            }
        }
    }

    // 同 web TagPill：名字正常 + 计数缩小淡化（选中时计数黑/45）
    private fun pillLabel(name: String, count: Int, active: Boolean): CharSequence {
        val s = SpannableStringBuilder(name)
        if (count > 0) {
            val start = s.length
            s.append(" ").append(count.toString())
            s.setSpan(RelativeSizeSpan(0.85f), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(
                ForegroundColorSpan(if (active) 0x73000000 else 0x4DFFFFFF),
                start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return s
    }
}