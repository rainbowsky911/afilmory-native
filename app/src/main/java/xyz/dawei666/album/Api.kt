package xyz.dawei666.album

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// 只读数据接口：全部是公开 CDN JSON，无鉴权（与 web 浏览器直连同口径）。
// 解析用 Android 内置 org.json，零额外依赖。
object Api {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    suspend fun getString(url: String): String = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}: $url")
            resp.body!!.string()
        }
    }

    private fun optStr(o: JSONObject, key: String): String? =
        o.optString(key).ifEmpty { null }

    fun parsePhotos(raw: String): List<Photo> {
        val arr = JSONObject(raw).getJSONArray("photos")
        val out = ArrayList<Photo>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                Photo(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    s3Key = o.optString("s3Key"),
                    folder = o.optString("folder").ifEmpty { "其他" },
                    dateTaken = o.optString("dateTaken"),
                    lastModified = o.optString("lastModified"),
                    width = o.optInt("width"),
                    height = o.optInt("height"),
                    size = o.optLong("size"),
                    thumbnailKey = optStr(o, "thumbnailKey"),
                    previewKey = optStr(o, "previewKey"),
                    hidden = o.optBoolean("hidden", false)
                )
            )
        }
        return out
    }

    fun parseVideos(raw: String): List<Video> {
        val arr = JSONObject(raw).getJSONArray("videos")
        val out = ArrayList<Video>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(
                Video(
                    id = o.optString("id"),
                    title = o.optString("title"),
                    videoKey = o.optString("videoKey"),
                    folder = o.optString("folder").ifEmpty { "其他" },
                    dateTaken = o.optString("dateTaken"),
                    lastModified = o.optString("lastModified"),
                    coverKey = optStr(o, "coverKey"),
                    duration = o.optDouble("duration", 0.0)
                )
            )
        }
        return out
    }

    fun parseIndex(raw: String): List<IndexFolder> {
        val arr = JSONObject(raw).getJSONArray("folders")
        val out = ArrayList<IndexFolder>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(IndexFolder(o.optString("key"), o.optInt("count"), optStr(o, "thumb")))
        }
        return out
    }

    // folders.json：{folders:{名称:{icon?,date?,geo?}}}；geo 原生 v1 不用
    fun parseFolderMeta(raw: String): Map<String, FolderMeta> {
        val folders = JSONObject(raw).optJSONObject("folders") ?: return emptyMap()
        val out = HashMap<String, FolderMeta>()
        for (key in folders.keys()) {
            val o = folders.optJSONObject(key) ?: continue
            out[key] = FolderMeta(optStr(o, "icon"), optStr(o, "date"))
        }
        return out
    }
}