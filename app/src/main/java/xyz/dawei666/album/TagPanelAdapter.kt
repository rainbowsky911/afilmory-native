package xyz.dawei666.album

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

// 标签索引面板（移植 web TagBar 展开面板）：分类平铺全部标签，空分类不显示；
// 分类常量与 web DESTINATION_TAGS / THEME_TAGS 逐字一致。header 占满整行，
// tag 复用文件夹 chip（可聚焦 → D-pad 原生走位）；点选即筛选并收面板。
// 手机形态：分类标题=细线+字距展开小字（同 web），tag 用圆胶囊；TV 样式不变。
class TagPanelAdapter(private val onSelect: (String?) -> Unit) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Item {
        class Header(val title: String) : Item()
        class Tag(val key: String?, val label: String, val selected: Boolean, val name: String, val count: Int) : Item()
    }

    var items: List<Item> = emptyList()
    var mobile = false

    override fun getItemViewType(position: Int): Int =
        if (items[position] is Item.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == 0) {
            val ctx = parent.context
            val density = ctx.resources.displayMetrics.density
            fun px(v: Int) = (v * density).toInt()
            if (mobile) {
                // 同 web：短细线 + 字距标题 + 长细线
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(px(16), px(14), px(16), px(8))
                    // 手机面板 LM=Flexbox：必须用其 LayoutParams（实现 FlexItem），
                    // 裸 RecyclerView.LayoutParams 会 ClassCastException 崩在开面板瞬间；
                    // MATCH_PARENT 宽=独占一整行（分类标题行）
                    layoutParams = com.google.android.flexbox.FlexboxLayoutManager.LayoutParams(
                        com.google.android.flexbox.FlexboxLayoutManager.LayoutParams.MATCH_PARENT,
                        com.google.android.flexbox.FlexboxLayoutManager.LayoutParams.WRAP_CONTENT
                    )
                }
                fun line(weight: Float) = View(ctx).apply {
                    setBackgroundColor(0x40FFFFFF)
                    layoutParams = LinearLayout.LayoutParams(0, px(1), weight)
                }
                row.addView(View(ctx).apply {
                    setBackgroundColor(0x40FFFFFF)
                    layoutParams = LinearLayout.LayoutParams(px(16), px(1))
                })
                row.addView(TextView(ctx).apply {
                    textSize = 10f
                    letterSpacing = 0.2f
                    setTextColor(0x59FFFFFF)
                    setPadding(px(8), 0, px(8), 0)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                })
                row.addView(line(1f))
                object : RecyclerView.ViewHolder(row) {}
            } else {
                val tv = TextView(ctx).apply {
                    textSize = 12f
                    setTextColor(ctx.getColor(R.color.text_dim))
                    setPadding(px(16), px(12), px(16), px(4))
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT
                    )
                }
                object : RecyclerView.ViewHolder(tv) {}
            }
        } else {
            val layout = if (mobile) R.layout.item_pill else R.layout.item_folder
            val v = LayoutInflater.from(parent.context).inflate(layout, parent, false) as TextView
            v.setOnClickListener { onSelect(it.tag as? String) }
            object : RecyclerView.ViewHolder(v) {}
        }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val it = items[position]) {
            is Item.Header ->
                if (mobile) ((holder.itemView as LinearLayout).getChildAt(1) as TextView).text = it.title
                else (holder.itemView as TextView).text = it.title
            is Item.Tag -> (holder.itemView as TextView).apply {
                text = if (mobile) pillLabel(it.name, it.count, it.selected) else it.label
                isSelected = it.selected
                tag = it.key
            }
        }
    }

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

    companion object {
        // 与 web TagBar 分类口径逐字一致
        private val DESTINATION = listOf(
            "哈尔滨", "绍兴", "植物园", "合肥", "厦门", "平潭", "周庄", "牛草山", "杭州", "老家", "旅游"
        )
        private val THEME = listOf(
            "吉卜力", "婚礼", "风景", "美食", "人物", "动物", "建筑", "夜景", "日落", "花卉",
            "街拍", "自拍", "聚会", "运动", "海滩", "山川", "城市", "乡村", "雪景", "星空", "生活"
        )

        fun build(tags: List<TagItem>, total: Int, selected: String?): List<Item> {
            val out = ArrayList<Item>()
            out.add(Item.Header("FEATURED"))
            out.add(Item.Tag(null, "🖼️ 全部 ($total)", selected == null, "全部", total))
            val dest = tags.filter { DESTINATION.contains(it.key) }
            if (dest.isNotEmpty()) {
                out.add(Item.Header("DESTINATIONS"))
                dest.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key, it.name, it.count)) }
            }
            val theme = tags.filter { THEME.contains(it.key) }
            if (theme.isNotEmpty()) {
                out.add(Item.Header("THEMES & VIBES"))
                theme.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key, it.name, it.count)) }
            }
            val others = tags.filter { !DESTINATION.contains(it.key) && !THEME.contains(it.key) }
            if (others.isNotEmpty()) {
                out.add(Item.Header("OTHERS"))
                others.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key, it.name, it.count)) }
            }
            return out
        }
    }
}