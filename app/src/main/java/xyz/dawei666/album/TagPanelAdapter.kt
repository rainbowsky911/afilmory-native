package xyz.dawei666.album

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

// 标签索引面板（移植 web TagBar 展开面板）：分类平铺全部标签，空分类不显示；
// 分类常量与 web DESTINATION_TAGS / THEME_TAGS 逐字一致。header 占满整行，
// tag 复用文件夹 chip（可聚焦 → D-pad 原生走位）；点选即筛选并收面板。
class TagPanelAdapter(private val onSelect: (String?) -> Unit) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    sealed class Item {
        class Header(val title: String) : Item()
        class Tag(val key: String?, val label: String, val selected: Boolean) : Item()
    }

    var items: List<Item> = emptyList()

    override fun getItemViewType(position: Int): Int =
        if (items[position] is Item.Header) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == 0) {
            val density = parent.context.resources.displayMetrics.density
            fun px(v: Int) = (v * density).toInt()
            val tv = TextView(parent.context).apply {
                textSize = 12f
                setTextColor(parent.context.getColor(R.color.text_dim))
                setPadding(px(16), px(12), px(16), px(4))
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT
                )
            }
            object : RecyclerView.ViewHolder(tv) {}
        } else {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_folder, parent, false) as TextView
            v.setOnClickListener { onSelect(it.tag as? String) }
            object : RecyclerView.ViewHolder(v) {}
        }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val it = items[position]) {
            is Item.Header -> (holder.itemView as TextView).text = it.title
            is Item.Tag -> (holder.itemView as TextView).apply {
                text = it.label
                isSelected = it.selected
                tag = it.key
            }
        }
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
            out.add(Item.Tag(null, "🖼️ 全部 ($total)", selected == null))
            val dest = tags.filter { DESTINATION.contains(it.key) }
            if (dest.isNotEmpty()) {
                out.add(Item.Header("DESTINATIONS"))
                dest.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key)) }
            }
            val theme = tags.filter { THEME.contains(it.key) }
            if (theme.isNotEmpty()) {
                out.add(Item.Header("THEMES & VIBES"))
                theme.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key)) }
            }
            val others = tags.filter { !DESTINATION.contains(it.key) && !THEME.contains(it.key) }
            if (others.isNotEmpty()) {
                out.add(Item.Header("OTHERS"))
                others.forEach { out.add(Item.Tag(it.key, "${it.name} (${it.count})", selected == it.key)) }
            }
            return out
        }
    }
}
