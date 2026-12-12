package xyz.dawei666.album

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

// 圣诞皮肤雪花层：全屏纯视觉覆盖，触摸/焦点穿透（不拦网格滚动与横滑切标签）。
// 加浓版（用户反馈初版太淡不明显）：更密更大更亮 + 约 1/3 六角雪花晶体（慢旋、带枝杈）
// + 屏底两层积雪（浪形顶缘，雪花落进雪堆）。纯 canvas 无位图无逐帧分配；
// 位置=时间的确定函数（暂停恢复不跳变、无累积漂移）。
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
        val drift: Float,   // 恒定风漂 px/s（可正可负）
        val crystal: Boolean, // 六角晶体（其余为圆点雪斑）
        val rot: Float,     // 晶体初始角
        val rotSpeed: Float // 晶体自旋 rad/s
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var flakes: List<Flake> = emptyList()
    private var driftBack: Path? = null
    private var driftFront: Path? = null
    private var elapsedMs = 0L   // 累计活动时长（暂停不计时，恢复续飘）
    private var lastTickMs = 0L
    private var running = false

    // 帧驱动：ValueAnimator 每帧回调推进时钟并重绘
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
        val count = ((w / d) * (h / d) / 3000).toInt().coerceIn(40, 140)
        val rnd = java.util.Random()
        flakes = (0 until count).map {
            val depth = rnd.nextFloat()
            val r = (1.6f + depth * 3.2f) * d
            Flake(
                x = rnd.nextFloat(),
                y0 = rnd.nextFloat() * (h + 4 * r),
                r = r,
                speed = (26 + depth * 54) * d,
                alpha = (110 + depth * 120).toInt(),
                swayAmp = (5 + depth * 14) * d,
                swayHz = 0.15f + rnd.nextFloat() * 0.35f,
                phase = rnd.nextFloat() * 6.283f,
                drift = (rnd.nextFloat() - 0.5f) * 8 * d,
                crystal = rnd.nextFloat() < 0.35f,
                rot = rnd.nextFloat() * 6.283f,
                rotSpeed = (rnd.nextFloat() - 0.5f) * 1.2f
            )
        }
        // 屏底积雪：后层淡而高、前层亮而矮，浪形顶缘错相位（雪堆而非白板）
        driftBack = driftPath(w.toFloat(), h.toFloat(), 19 * d, true)
        driftFront = driftPath(w.toFloat(), h.toFloat(), 12 * d, false)
    }

    private fun driftPath(w: Float, h: Float, hd: Float, back: Boolean): Path {
        val p = Path()
        val base = h - hd * 0.6f
        p.moveTo(0f, h)
        p.lineTo(0f, base)
        val seg = w / 4
        for (i in 0 until 4) {
            val x0 = seg * i
            val peak = if ((i % 2 == 0) != back) h - hd * 1.25f else h - hd * 0.45f
            p.quadTo(x0 + seg / 2, peak, x0 + seg, base)
        }
        p.lineTo(w, h)
        p.close()
        return p
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (flakes.isEmpty() || w == 0f) return
        val t = elapsedMs / 1000f
        for (f in flakes) {
            val span = h + f.r * 4
            val y = (f.y0 + t * f.speed) % span - f.r * 2
            var x = f.x * w + sin(t * f.swayHz * 6.283f + f.phase) * f.swayAmp + t * f.drift
            // 横向回绕：风漂+横摆把雪吹出屏缘后从另一侧回来，雪量恒定
            val margin = f.swayAmp + f.r * 2
            val full = w + 2 * margin
            x = ((x + margin) % full + full) % full - margin
            if (f.crystal) {
                // 光晕垫底 + 三轴六出辐条（带枝杈），慢旋——一眼是雪花不是尘点
                paint.style = Paint.Style.FILL
                paint.color = 0xFFFFFF or ((f.alpha / 5) shl 24)
                canvas.drawCircle(x, y, f.r * 2.4f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = Math.max(1f, f.r * 0.3f)
                paint.strokeCap = Paint.Cap.ROUND
                paint.color = 0xFFFFFF or (f.alpha shl 24)
                val l = f.r * 2.1f
                val rot = f.rot + t * f.rotSpeed
                for (k in 0 until 3) {
                    val a = rot + k * Math.PI.toFloat() / 3
                    val dx = cos(a) * l
                    val dy = sin(a) * l
                    canvas.drawLine(x - dx, y - dy, x + dx, y + dy, paint)
                    // 枝杈：辐条 62% 处向外岔两笔，晶体感的关键
                    val bx = x + dx * 0.62f
                    val by = y + dy * 0.62f
                    for (s in intArrayOf(-1, 1)) {
                        val ba = a + s * 0.6f
                        canvas.drawLine(
                            bx, by,
                            bx + cos(ba) * l * 0.34f, by + sin(ba) * l * 0.34f, paint
                        )
                    }
                }
                paint.style = Paint.Style.FILL
            } else {
                // 光晕+核心两层：柔边似失焦雪斑
                paint.color = 0xFFFFFF or ((f.alpha / 3) shl 24)
                canvas.drawCircle(x, y, f.r * 2.2f, paint)
                paint.color = 0xFFFFFF or (f.alpha shl 24)
                canvas.drawCircle(x, y, f.r, paint)
            }
        }
        // 积雪盖在雪之上：飘落的雪进堆即没
        paint.color = 0x46FFFFFF
        driftBack?.let { canvas.drawPath(it, paint) }
        paint.color = 0xC8FFFFFF.toInt()
        driftFront?.let { canvas.drawPath(it, paint) }
        // 圣诞场景（web 同口径）：雪橇编队定时掠过天空 + 积雪上站树/礼物/雪人。
        // emoji 静态/确定函数绘制，无逐帧分配；雪层本身触摸/焦点穿透不变
        val d = resources.displayMetrics.density
        paint.color = 0xFFFFFFFF.toInt()
        paint.textAlign = Paint.Align.CENTER
        // 雪橇编队：34s 周期、12s 横穿（其余时间在屏外）；emoji 驯鹿/雪橇朝左 →
        // 右→左飞、驯鹿在左领路、Santa 坐橇上；高度落在照片区不压标签行，轻微起伏
        val cyc = t % 34f
        if (cyc < 12f) {
            val size = 26 * d
            val trainW = size * 3
            val xc = w + trainW / 2 - (cyc / 12f) * (w + trainW)
            val y = h * 0.22f + sin(t * 1.6f) * 3 * d
            paint.textSize = size
            canvas.drawText("🦌🦌🛷", xc, y, paint)
            paint.textSize = 20 * d
            canvas.drawText("🎅", xc + size, y - size * 0.62f, paint)
        }
        // 屏底corner场景：站在前层积雪里（基线略低于雪顶缘）
        paint.textSize = 44 * d
        canvas.drawText("🎄", w * 0.07f, h - 3 * d, paint)
        paint.textSize = 22 * d
        canvas.drawText("🎁", w * 0.07f + 38 * d, h - 3 * d, paint)
        paint.textSize = 36 * d
        canvas.drawText("⛄", w * 0.93f, h - 3 * d, paint)
        // 底部也站鹿/Santa（用户反馈「只有上面有」）：左树旁站鹿、右雪人旁站 Santa
        paint.textSize = 30 * d
        canvas.drawText("🦌", w * 0.07f + 72 * d, h - 3 * d, paint)
        paint.textSize = 34 * d
        canvas.drawText("🎅", w * 0.93f - 44 * d, h - 3 * d, paint)
        paint.textAlign = Paint.Align.LEFT
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}