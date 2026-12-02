package xyz.dawei666.album

// 与 R2 manifest.json / videos.json / photo-index.json / folders.json 实际结构对齐
// （字段口径见 afilmory-web/src/types.ts）

data class Photo(
    val id: String,
    val title: String,
    val s3Key: String,
    val folder: String,
    val dateTaken: String,
    val lastModified: String,
    val width: Int,
    val height: Int,
    val size: Long,
    val thumbnailKey: String?,
    val previewKey: String?,
    val hidden: Boolean
)

data class Video(
    val id: String,
    val title: String,
    val videoKey: String,
    val folder: String,
    val dateTaken: String,
    val lastModified: String,
    val coverKey: String?,
    val duration: Double
)

// 轻量首屏索引里的一条 folder（全量 manifest 到达前的 tag 栏占位）
data class IndexFolder(val key: String, val count: Int, val thumb: String?)

// folders.json 运行时元数据（图标/排序日期；旅行地图坐标原生 v1 不用）
data class FolderMeta(val icon: String?, val date: String?)

// tag 栏一条（带 emoji 显示名）
data class TagItem(val key: String, val name: String, val count: Int)