package xyz.dawei666.album

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

// 圣诞皮肤雪花层：全屏纯视觉覆盖，触摸/焦点穿透（不拦网格滚动与横滑切标签）。
// 纯 canvas 圆点（光晕+核心两层，柔边似失焦雪斑），无位图、无逐帧分配；
// 位置=时间的确定函数（暂停恢复不跳变、无累积漂移）。
// 密度随 dp 面积自适应（手机 ~40 片、TV ~70 片），慢速轻飘——照片是主角，雪不抢戏。
class SnowView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    // 深度分层：depth 大=近景=更大更快更亮、摆幅更大；小=远景=慢而淡
    private class Flake(
        val x: Float,       // 横向基准位（屏宽比例 0..1）
        val y0: Float,      // 初始纵向偏移（铺满全屏+余量，开场即满天雪而非从顶等待）
        val r: Float,       // 半径 px
        val speed: Float,   // 下落速度 px/s
        val alpha: Int,     // 核心不透明度 0..255
        val swayAmp: Float, // 横摆幅 px
        val swayHz: Float,  // 横摆频率 Hz
        val phase: Float,
        val drift: Float    // 恒定风漂 px/s（可正可负）
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var flakes: List<Flake> = emptyList()
    private var elapsedMs = 0L   // 累计活动时长（暂停不计时，恢复续飘）
    private var lastTickMs = 0L
    private var running = false

    // 帧驱动：ValueAnimator 每帧回调推进时钟并重绘（比 Choreographer 回调少一层注册管理）
    private val ticker = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = SystemClock.uptimeMillis()
            if (lastTickMs > 0) elapsedMs += now - lastTickMs
            lastTickMs = now
            postInvalidateOnAnimation()
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun start() {
        if (running) return
        running = true
        lastTickMs = SystemClock.uptimeMillis()
        ticker.start()
    }

    fun stop() {
        if (!running) return
        running = false
        lastTickMs = 0L
        ticker.cancel()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w == 0 || h == 0) { flakes = emptyList(); return }
        val d = resources.displayMetrics.density
        val count = ((w / d) * (h / d) / 6000).toInt().coerceIn(24, 80)
        val rnd = java.util.Random()
        flakes = (0 until count).map {
            val depth = rnd.nextFloat()
            val r = (1.0f + depth * 2.4f) * d
            Flake(
                x = rnd.nextFloat(),
                y0 = rnd.nextFloat() * (h + 4 * r),
                r = r,
                speed = (18 + depth * 42) * d,
                alpha = (50 + depth * 110).toInt(),
                swayAmp = (5 + depth * 14) * d,
                swayHz = 0.15f + rnd.nextFloat() * 0.35f,
                phase = rnd.nextFloat() * 6.283f,
                drift = (rnd.nextFloat() - 0.5f) * 8 * d
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (flakes.isEmpty()) return
        val w = width.toFloat()
        val h = height.toFloat()
        val t = elapsedMs / 1000f
        for (f in flakes) {
            val span = h + f.r * 4
            val y = (f.y0 + t * f.speed) % span - f.r * 2
            var x = f.x * w + sin(t * f.swayHz * 6.283f + f.phase) * f.swayAmp + t * f.drift
            // 横向回绕：风漂+横摆把雪吹出屏缘后从另一侧回来，雪量恒定
            val margin = f.swayAmp + f.r * 2
            val full = w + 2 * margin
            x = ((x + margin) % full + full) % full - margin
            paint.color = 0xFFFFFF or ((f.alpha / 4) shl 24)
            canvas.drawCircle(x, y, f.r * 2.2f, paint)
            paint.color = 0xFFFFFF or (f.alpha shl 24)
            canvas.drawCircle(x, y, f.r, paint)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}