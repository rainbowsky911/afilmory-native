package xyz.dawei666.album

import android.content.Context
import org.json.JSONObject
import java.io.File

// 内存数据枢纽 + SWR 磁盘缓存（移植 web localStorage manifestCache 语义：
// 30 分钟内先用快照立即渲染，后台拉新静默覆盖；过期视同无缓存）。
// 单例跨 Activity 共享：灯箱左右导航直接读 displayPhotos，与网格所见完全一致。
object Repo {
    var photos: List<Photo> = emptyList()      // 全量（含 hidden，展示层过滤）
    var videos: List<Video> = emptyList()
    var indexFolders: List<IndexFolder> = emptyList()
    var loaded = false
    // 上传成功后置脏：主屏 onResume 见脏即重拉 manifest（新照片立刻进网格）
    var dirty = false

    // 当前网格展示的过滤后列表（灯箱/视频页按 position 读取）
    var displayPhotos: List<Photo> = emptyList()
    var displayVideos: List<Video> = emptyList()

    private var cacheFile: File? = null

    fun init(ctx: Context) {
        cacheFile = File(ctx.filesDir, "manifest_cache.json")
    }

    // 排序口径同 web sortPhotos：lastModified（上传时间）倒序，最新在前。
    // manifest 时间格式统一（ISO 风格），字符串比较即时间比较，免解析开销。
    private fun sortKey(lastModified: String, dateTaken: String) =
        (lastModified.ifEmpty { dateTaken }).replace('T', ' ')

    fun sortPhotos(list: List<Photo>): List<Photo> =
        list.sortedByDescending { sortKey(it.lastModified, it.dateTaken) }

    fun sortVideos(list: List<Video>): List<Video> =
        list.sortedByDescending { sortKey(it.lastModified, it.dateTaken) }

    // tag 栏排序同 web sortTagItems：有虚拟日期的按日期倒序在前，无日期的按数量降序在后
    fun sortTags(tags: List<TagItem>): List<TagItem> = tags.sortedWith(Comparator { a, b ->
        val da = Tags.folderDate(a.key)
        val db = Tags.folderDate(b.key)
        when {
            da != null && db != null -> db.compareTo(da)
            da != null -> -1
            db != null -> 1
            else -> b.count - a.count
        }
    })

    fun buildTags(photos: List<Photo>): List<TagItem> {
        val counts = LinkedHashMap<String, Int>()
        for (p in photos) counts[p.folder] = (counts[p.folder] ?: 0) + 1
        return sortTags(counts.map { (f, c) -> TagItem(f, "${Tags.iconFor(f)} $f", c) })
    }

    fun buildVideoTags(videos: List<Video>): List<TagItem> {
        val counts = LinkedHashMap<String, Int>()
        for (v in videos) counts[v.folder] = (counts[v.folder] ?: 0) + 1
        return sortTags(counts.map { (f, c) -> TagItem(f, "${Tags.iconFor(f)} $f", c) })
    }

    // ── SWR 磁盘缓存：存原始 JSON + 时间戳，读时校验 TTL ──
    fun readCache(): Boolean {
        val f = cacheFile ?: return false
        return try {
            val o = JSONObject(f.readText())
            if (System.currentTimeMillis() - o.optLong("cachedAt") > Config.MANIFEST_TTL_MS) return false
            photos = Api.parsePhotos(o.getString("photos"))
            videos = Api.parseVideos(o.getString("videos"))
            loaded = true
            true
        } catch (e: Exception) {
            false
        }
    }

    // 上传后作废快照：避免 30 分钟 TTL 内旧快照先渲染造成「传了看不到」
    fun invalidateCache() {
        try {
            cacheFile?.delete()
        } catch (_: Exception) {
        }
    }

    fun writeCache(rawPhotos: String, rawVideos: String) {
        val f = cacheFile ?: return
        try {
            f.writeText(
                JSONObject()
                    .put("cachedAt", System.currentTimeMillis())
                    .put("photos", rawPhotos)
                    .put("videos", rawVideos)
                    .toString()
            )
        } catch (e: Exception) {
            // 写不进就跳过：下次仍走网络，功能无损（同 web localStorage 配额兜底）
        }
    }
}