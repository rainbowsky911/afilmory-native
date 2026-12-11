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
import kotlin.math.sin

// 圣诞皮肤彩灯串：顶栏下缘垂弧电线 + 四色灯泡（红/金/绿/蓝）慢眨辉光。
// 皮肤开时取代头部细线（手机/TV 同挂）；纯 canvas、触摸/焦点穿透。
// 灯泡垂在弧线最低点附近，眨光=各灯异相慢正弦（0.45Hz），不闪不跳不累眼。
class XmasLightsView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private class Bulb(val x: Float, val y: Float, val color: Int, val phase: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wire = Path()
    private var bulbs: List<Bulb> = emptyList()
    private var elapsedMs = 0L
    private var lastTickMs = 0L
    private var running = false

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
        if (w == 0 || h == 0) { bulbs = emptyList(); return }
        val d = resources.displayMetrics.density
        val top = 2 * d
        val sag = 5 * d
        val seg = 96 * d
        wire.reset()
        wire.moveTo(0f, top)
        var x = 0f
        while (x < w) {
            val x1 = Math.min(x + seg, w.toFloat())
            // 二次贝塞尔控制点=2*sag，弧底正好 sag；灯泡 y 用同抛物线解析式取
            wire.quadTo((x + x1) / 2, top + 2 * sag, x1, top)
            x = x1
        }
        val colors = intArrayOf(0xFFE85D5D.toInt(), 0xFFE8B84B.toInt(), 0xFF5DAE7B.toInt(), 0xFF5D9BE8.toInt())
        val step = 44 * d
        val list = mutableListOf<Bulb>()
        var bx = step / 2
        var i = 0
        while (bx < w) {
            val si = (bx / seg).toInt()
            val u = (bx - si * seg) / seg
            val wy = top + 4 * sag * u * (1 - u)
            list.add(Bulb(bx, wy + 4.5f * d, colors[i % 4], i * 1.7f))
            bx += step
            i++
        }
        bulbs = list
    }

    override fun onDraw(canvas: Canvas) {
        if (bulbs.isEmpty()) return
        val d = resources.displayMetrics.density
        val t = elapsedMs / 1000f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = Math.max(1f, d * 0.8f)
        paint.color = 0x59FFFFFF
        canvas.drawPath(wire, paint)
        paint.style = Paint.Style.FILL
        for (b in bulbs) {
            val tw = 0.5f + 0.5f * sin(t * 2.83f + b.phase) // ~0.45Hz 慢眨
            val rgb = b.color and 0xFFFFFF
            paint.color = rgb or (((90 * tw).toInt()) shl 24)
            canvas.drawCircle(b.x, b.y, 5 * d, paint)
            paint.color = rgb or (((170 + 85 * tw).toInt()) shl 24)
            canvas.drawCircle(b.x, b.y, 2.4f * d, paint)
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}