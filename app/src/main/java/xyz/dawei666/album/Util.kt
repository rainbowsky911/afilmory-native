package xyz.dawei666.album

import android.app.Activity
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager

// 全屏沉浸（与壳项目同口径：无状态栏/导航栏，电视画面最大化）
fun Activity.immersive() {
    window.setFlags(
        WindowManager.LayoutParams.FLAG_FULLSCREEN,
        WindowManager.LayoutParams.FLAG_FULLSCREEN
    )
    if (Build.VERSION.SDK_INT >= 30) {
        window.setDecorFitsSystemWindows(false)
        // 先强制创建 DecorView：insetsController 依赖它，setContentView 之前调用会 NPE（模拟器实测崩溃）
        window.decorView
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    } else {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            )
    }
}

// TV 检测（移植壳项目三重条件，兼容小米 MIUI TV 等定制系统）
fun Activity.isTv(): Boolean =
    packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION ||
        !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

fun dp(activity: Activity, value: Int): Int =
    (value * activity.resources.displayMetrics.density).toInt()

// 圆角裁切（手机网格卡同 web rounded-lg；outline 裁切不额外占位图内存）
fun View.roundedCorners(radiusPx: Float) {
    outlineProvider = object : android.view.ViewOutlineProvider() {
        override fun getOutline(view: View, outline: android.graphics.Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }
    clipToOutline = true
}

// ISO 时间串 → 毫秒（manifest lastModified 口径：UTC 带 Z 或带偏移；无后缀视本地）。
// 不用 SimpleDateFormat 的 X/Z 模式（API 24+ 才支持 Z 字面），手动拆后缀保 min21。
fun isoMillis(iso: String): Long? {
    if (iso.length < 19) return null
    val base = iso.substring(0, 19).replace('T', ' ')
    val sdf = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
    val t = try {
        sdf.parse(base)?.time ?: return null
    } catch (e: Exception) {
        return null
    }
    val suffix = iso.substring(19).replace(".", "").replace(":", "")
    return when {
        suffix.endsWith("Z") -> t // SDF 无时区=本地解析，Z 需补回偏移
            .let { it - java.util.TimeZone.getDefault().getOffset(it) }
        suffix.matches(Regex("[+-]\\d{4}")) -> {
            val sign = if (suffix[0] == '-') -1 else 1
            val off = (suffix.substring(1, 3).toInt() * 60 + suffix.substring(3, 5).toInt()) * 60000L * sign
            t - off
        }
        else -> t
    }
}

// 是否本地「今天」（同 web UploadPage isToday：年/月/日三者相等）
fun isTodayIso(iso: String): Boolean {
    val ms = isoMillis(iso) ?: return false
    val a = java.util.Calendar.getInstance().apply { timeInMillis = ms }
    val b = java.util.Calendar.getInstance()
    return a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
        a.get(java.util.Calendar.MONTH) == b.get(java.util.Calendar.MONTH) &&
        a.get(java.util.Calendar.DAY_OF_MONTH) == b.get(java.util.Calendar.DAY_OF_MONTH)
}

// 正方形容器（管理网格 3 列方卡，同 web aspect-square）：高跟随宽
class SquareFrameLayout @JvmOverloads constructor(
    ctx: android.content.Context,
    attrs: android.util.AttributeSet? = null
) : android.widget.FrameLayout(ctx, attrs) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        super.onMeasure(widthSpec, widthSpec)
    }
}

// 秒 → mm:ss / h:mm:ss（视频角标）
fun fmtDuration(seconds: Double): String {
    val s = seconds.toLong()
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}