package xyz.dawei666.album

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

// 文件夹 chip 栏：「全部」+ 各 folder（emoji 图标 + 数量）。
// 排序/图标口径与 web buildPhotoTags 完全一致（Repo.sortTags / Tags）。
class FolderAdapter(private val onClick: (String?) -> Unit) :
    RecyclerView.Adapter<FolderAdapter.VH>() {

    var tags: List<TagItem> = emptyList()
    var total: Int = 0
    var selected: String? = null   // null = 全部

    class VH(val text: TextView) : RecyclerView.ViewHolder(text)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_folder, parent, false) as TextView
        v.setOnClickListener {
            val pos = it.tag as? Int ?: return@setOnClickListener
            onClick(if (pos == 0) null else tags[pos - 1].key)
        }
        return VH(v)
    }

    override fun getItemCount() = tags.size + 1

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.text.tag = position
        if (position == 0) {
            holder.text.text = "🖼️ 全部 ($total)"
            holder.text.isSelected = selected == null
        } else {
            val t = tags[position - 1]
            holder.text.text = "${t.name} (${t.count})"
            holder.text.isSelected = selected == t.key
        }
    }
}