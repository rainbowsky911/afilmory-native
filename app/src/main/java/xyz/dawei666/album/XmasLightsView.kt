package xyz.dawei666.album

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

// 圣诞皮肤彩灯串 v3（v2 后用户反馈「灯泡看着很小」）：泡体/光晕/灯距/垂弧同比放大一号——
// 灯泡当主角、电线退配角——
// 深绿粗线大垂弧（垂坠感可见），玻璃灯泡（椭圆泡体+高光点+灯头帽）垂挂线下，
// 径向渐变光晕烘进 sprite（逐帧零分配），光晕异相呼吸、泡体常亮微眨。
// 纯 canvas、触摸/焦点穿透；皮肤开时取代头部细线（手机/TV 同挂）。
class XmasLightsView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    private class Bulb(val x: Float, val y: Float, val ci: Int, val phase: Float)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wire = Path()
    private var bulbs: List<Bulb> = emptyList()
    private var elapsedMs = 0L
    private var lastTickMs = 0L
    private var running = false

    // 光晕/泡体 sprite：4 色各两张小 bitmap，init 烘一次（径向渐变只算一次）
    private val glowSprites = arrayOfNulls<Bitmap>(4)
    private val bulbSprites = arrayOfNulls<Bitmap>(4)
    private var glowR = 0f
    private var bulbSide = 0f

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
        buildSprites()
    }

    private fun buildSprites() {
        val d = resources.displayMetrics.density
        val colors = intArrayOf(0xFFE85D5D.toInt(), 0xFFE8B84B.toInt(), 0xFF5DAE7B.toInt(), 0xFF5D9BE8.toInt())
        glowR = 15 * d
        val gs = (glowR * 2).toInt()
        bulbSide = 14 * d
        val bs = bulbSide.toInt()
        for (i in 0 until 4) {
            val rgb = colors[i] and 0xFFFFFF
            glowSprites[i] = Bitmap.createBitmap(gs, gs, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = RadialGradient(
                    glowR, glowR, glowR,
                    intArrayOf(rgb or 0xB0000000.toInt(), rgb or 0x50000000, rgb),
                    floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
                )
                c.drawCircle(glowR, glowR, glowR, p)
            }
            bulbSprites[i] = Bitmap.createBitmap(bs, bs, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                val cx = bs / 2f
                val cy = bs / 2f
                p.color = colors[i]
                c.drawOval(cx - 5.2f * d, cy - 6.6f * d, cx + 5.2f * d, cy + 6.6f * d, p)
                // 玻璃高光点：泡体左上一点白，"玻璃泡"质感的关键
                p.color = 0x8CFFFFFF.toInt()
                c.drawCircle(cx - 1.7f * d, cy - 2.4f * d, 1.6f * d, p)
            }
        }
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
        val sag = 12 * d
        val seg = 80 * d
        wire.reset()
        wire.moveTo(0f, top)
        var x = 0f
        while (x < w) {
            val x1 = Math.min(x + seg, w.toFloat())
            wire.quadTo((x + x1) / 2, top + 2 * sag, x1, top)
            x = x1
        }
        val step = 50 * d
        val list = mutableListOf<Bulb>()
        var bx = step / 2
        var i = 0
        while (bx < w) {
            val si = (bx / seg).toInt()
            val u = (bx - si * seg) / seg
            val wy = top + 4 * sag * u * (1 - u)
            list.add(Bulb(bx, wy + 9f * d, i % 4, i * 1.7f))
            bx += step
            i++
        }
        bulbs = list
    }

    override fun onDraw(canvas: Canvas) {
        if (bulbs.isEmpty()) return
        val d = resources.displayMetrics.density
        val t = elapsedMs / 1000f
        // 电线：深绿粗线退配角（v1 淡白细线是"看着像一条线"的主因）
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = 0xB3486B4F.toInt()
        canvas.drawPath(wire, paint)
        paint.style = Paint.Style.FILL
        for (b in bulbs) {
            val tw = 0.5f + 0.5f * sin(t * 2.83f + b.phase) // ~0.45Hz 异相慢眨
            val wy = b.y - 9f * d
            // 灯头帽：电线到泡体之间一小截深绿插座，"垂挂"而非"贴线上"
            paint.alpha = 255
            paint.color = 0xFF39463C.toInt()
            canvas.drawRect(b.x - 2f * d, wy - 0.5f * d, b.x + 2f * d, wy + 4f * d, paint)
            // 光晕呼吸（sprite 整体 alpha 调制）+ 泡体常亮微眨
            paint.alpha = (90 + 140 * tw).toInt()
            glowSprites[b.ci]?.let { canvas.drawBitmap(it, b.x - glowR, b.y - glowR, paint) }
            paint.alpha = (215 + 40 * tw).toInt()
            bulbSprites[b.ci]?.let { canvas.drawBitmap(it, b.x - bulbSide / 2, b.y - bulbSide / 2, paint) }
        }
        paint.alpha = 255
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}