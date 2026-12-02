package xyz.dawei666.album

import android.app.Application
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache

class AlbumApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Repo.init(this)

        // 内存策略（原生省内存的核心，对照 WebView ~250MB 前台）：
        // · Coil 按 ImageView 实际尺寸解码（网格缩略图解到 ~480px 宽，不解原尺寸）
        // · 内存缓存硬上限 48MB，超出 LRU 逐出；磁盘缓存 256MB（回访秒开）
        // · 缩略图 RGB565 解码再省一半位图内存；灯箱请求单独覆盖回 ARGB_8888 保画质
        val loader = ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(48 * 1024 * 1024) // MemoryCache 上限参数是 Int（DiskCache 才是 Long）
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil"))
                    .maxSizeBytes(256L * 1024 * 1024)
                    .build()
            }
            .crossfade(200)
            .allowRgb565(true)
            .build()
        Coil.setImageLoader(loader)
    }
}