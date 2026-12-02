package xyz.dawei666.album

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

// 文件夹 chip 栏：「全部」+ 各 folder（emoji 图标 + 数量）。
// 排序/图标口径与 web buildPhotoTags 完全一致（Repo.sortTags / Tags）。
class FolderAdapter(private val onClick: (String?) -> Unit, private val onExpand: () -> Unit) :
    RecyclerView.Adapter<FolderAdapter.VH>() {

    var tags: List<TagItem> = emptyList()
    var total: Int = 0
    var selected: String? = null   // null = 全部
    var expanded = false           // 索引面板开合（末位 chip 文案联动）

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_folder, parent, false) as TextView
        v.setOnClickListener {
            val pos = it.tag as? Int ?: return@setOnClickListener
            if (pos == itemCount - 1) onExpand() else onClick(if (pos == 0) null else tags[pos - 1].key)
        }
        return VH(v)
    }

    override fun getItemCount() = tags.size + 2 // 全部 + tags + 索引展开 chip（同 web 右缘展开按钮）

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.text.tag = position
        when {
            position == 0 -> {
                holder.text.text = "🖼️ 全部 ($total)"
                holder.text.isSelected = selected == null
            }
            position == itemCount - 1 -> {
                holder.text.text = if (expanded) "× 收起" else "☰ 索引"
                holder.text.isSelected = false
            }
            else -> {
                val t = tags[position - 1]
                holder.text.text = "${t.name} (${t.count})"
                holder.text.isSelected = selected == t.key
            }
        }
    }
}