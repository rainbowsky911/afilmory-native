package xyz.dawei666.album

import android.net.Uri

// CDN 域名与 manifest 地址（移植 afilmory-web/src/config.ts，改桶/换域名只动这一个文件）
// 图片走 R2：img.dawei666.asia；视频走 B2：b2.dawei666.asia（Worker 服务端签名，直链即可播放）
object Config {
    const val PHOTO_CDN = "https://img.dawei666.asia"
    const val VIDEO_CDN = "https://b2.dawei666.asia"
    const val PREFIX = "life"

    // 上传 Worker（同 web config.ts；口令运行时输入，不进包不进仓库）
    const val UPLOAD_API = "https://upload.dawei666.asia/upload"
    const val VERIFY_API = "https://upload.dawei666.asia/verify"
    // 删除端点（同 web config.ts）：仅当天可删 + 频率兜底在 Worker 侧；body {s3Key, tzOffset}
    const val DELETE_API = "https://upload.dawei666.asia/delete"

    val PHOTOS_MANIFEST_URL = "$PHOTO_CDN/$PREFIX/manifest.json"
    val PHOTO_INDEX_URL = "$PHOTO_CDN/$PREFIX/photo-index.json"
    val VIDEOS_MANIFEST_URL = "$VIDEO_CDN/$PREFIX/videos.json"
    val FOLDERS_META_URL = "$PHOTO_CDN/$PREFIX/folders.json"

    // 与 web 同口径：manifest 磁盘缓存 30 分钟 SWR（期内先用快照渲染，后台拉新覆盖）
    const val MANIFEST_TTL_MS = 30 * 60 * 1000L

    // 对 key 做逐段 URL 编码（中文路径分段编码），与 web encodeS3Key 一致
    fun encodeKey(key: String): String =
        key.split("/").joinToString("/") { Uri.encode(it) }

    fun photoUrl(key: String) = "$PHOTO_CDN/${encodeKey(key)}"
    fun videoUrl(key: String) = "$VIDEO_CDN/${encodeKey(key)}"

    // 图片分级与 web TV 模式完全一致：网格 thumbnail、灯箱 preview，
    // 原图 5-20MB 不进展示链路（电视内存友好的关键，见 web config.ts 注释）
    fun gridPhotoSrc(p: Photo) = photoUrl(p.thumbnailKey ?: p.s3Key)
    fun lightboxPhotoSrc(p: Photo) = photoUrl(p.previewKey ?: p.s3Key)
    fun gridVideoSrc(v: Video): String? = v.coverKey?.let { videoUrl(it) }
}