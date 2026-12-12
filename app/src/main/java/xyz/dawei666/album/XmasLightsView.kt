package xyz.dawei666.album

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

// 圣诞皮肤彩灯串 v4（v3 后用户反馈「灯不是很好看」）：复古 C9 洋葱形玻璃灯泡——
// 黄铜灯头 + 玻璃径向渐变（白热核心→饱和色→暗缘）+ 双高光点；光晕改加色混合
// （SCREEN，叠在照片上像真光）；眨到峰值偶闪四芒星芒；五色含暖白间隔。
// 灯泡当主角、电线退配角（深绿细线大垂弧）。sprite init 烘一次、逐帧零分配；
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

    // 光晕/泡体 sprite：5 色各两张小 bitmap，init 烘一次（径向渐变只算一次）
    private val glowSprites = arrayOfNulls<Bitmap>(5)
    private val bulbSprites = arrayOfNulls<Bitmap>(5)
    private var glowR = 0f
    private var bulbSide = 0f
    private val screenXfer = PorterDuffXfermode(PorterDuff.Mode.SCREEN)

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

    private fun mixWhite(rgb: Int, k: Float): Int {
        val r = (rgb shr 16 and 0xFF) + ((255 - (rgb shr 16 and 0xFF)) * k).toInt()
        val g = (rgb shr 8 and 0xFF) + ((255 - (rgb shr 8 and 0xFF)) * k).toInt()
        val b = (rgb and 0xFF) + ((255 - (rgb and 0xFF)) * k).toInt()
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    private fun buildSprites() {
        val d = resources.displayMetrics.density
        val colors = intArrayOf(
            0xFFFF5A4E.toInt(), 0xFFFFB84D.toInt(), 0xFF57D08A.toInt(),
            0xFF5AA7FF.toInt(), 0xFFFFE3B3.toInt()
        )
        glowR = 18 * d
        val gs = (glowR * 2).toInt()
        bulbSide = 20 * d
        val bs = bulbSide.toInt()
        for (i in 0 until 5) {
            val rgb = colors[i] and 0xFFFFFF
            glowSprites[i] = Bitmap.createBitmap(gs, gs, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = RadialGradient(
                    glowR, glowR, glowR,
                    intArrayOf(rgb or 0xC0000000.toInt(), rgb or 0x50000000, rgb),
                    floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP
                )
                c.drawCircle(glowR, glowR, glowR, p)
            }
            bulbSprites[i] = Bitmap.createBitmap(bs, bs, Bitmap.Config.ARGB_8888).also { bmp ->
                val c = Canvas(bmp)
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                val cx = bs / 2f
                // 黄铜灯头帽
                p.color = 0xFFC9A24B.toInt()
                c.drawRect(cx - 2.2f * d, 1f * d, cx + 2.2f * d, 5f * d, p)
                // C9 洋葱形泡体：肩部鼓、底部收尖
                val body = Path()
                body.moveTo(cx - 2.2f * d, 5f * d)
                body.cubicTo(cx - 5.2f * d, 8f * d, cx - 5.2f * d, 12f * d, cx - 3.4f * d, 15f * d)
                body.cubicTo(cx - 2f * d, 17.5f * d, cx - 1f * d, 18.5f * d, cx, 19f * d)
                body.cubicTo(cx + 1f * d, 18.5f * d, cx + 2f * d, 17.5f * d, cx + 3.4f * d, 15f * d)
                body.cubicTo(cx + 5.2f * d, 12f * d, cx + 5.2f * d, 8f * d, cx + 2.2f * d, 5f * d)
                body.close()
                // 玻璃渐变：偏心白热核心 → 饱和色 → 暗缘
                val dark = 0xFF000000.toInt() or (
                    ((rgb shr 16 and 0xFF) * 0.55f).toInt() shl 16 or
                        ((rgb shr 8 and 0xFF) * 0.55f).toInt() shl 8 or
                        ((rgb and 0xFF) * 0.55f).toInt()
                    )
                p.shader = RadialGradient(
                    cx - 1.5f * d, 9f * d, 10f * d,
                    intArrayOf(mixWhite(rgb, 0.75f), colors[i], dark),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                )
                c.drawPath(body, p)
                p.shader = null
                // 双高光点：主高光左上、次反光右下，玻璃质感关键
                p.color = 0xCCFFFFFF.toInt()
                c.drawCircle(cx - 1.8f * d, 8f * d, 1.4f * d, p)
                p.color = 0x59FFFFFF
                c.drawCircle(cx + 1.6f * d, 12f * d, 0.7f * d, p)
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
            list.add(Bulb(bx, wy + 9f * d, i % 5, i * 1.7f))
            bx += step
            i++
        }
        bulbs = list
    }

    override fun onDraw(canvas: Canvas) {
        if (bulbs.isEmpty()) return
        val d = resources.displayMetrics.density
        val t = elapsedMs / 1000f
        // 电线：深绿细线退配角
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * d
        paint.color = 0xE62F4A38.toInt()
        canvas.drawPath(wire, paint)
        paint.style = Paint.Style.FILL
        for (b in bulbs) {
            val tw = 0.5f + 0.5f * sin(t * 2.83f + b.phase) // ~0.45Hz 异相慢眨
            // 光晕加色混合：叠在照片上像真光而非贴色块
            paint.xfermode = screenXfer
            paint.alpha = (70 + 150 * tw).toInt()
            glowSprites[b.ci]?.let { canvas.drawBitmap(it, b.x - glowR, b.y - glowR, paint) }
            paint.xfermode = null
            // 玻璃泡体常亮微眨
            paint.alpha = (235 + 20 * tw).toInt()
            bulbSprites[b.ci]?.let { canvas.drawBitmap(it, b.x - bulbSide / 2, b.y - bulbSide / 2, paint) }
            // 眨到峰值偶闪四芒星芒
            if (tw > 0.85f) {
                paint.alpha = ((tw - 0.85f) / 0.15f * 200).toInt()
                paint.color = 0xFFFFFFFF.toInt()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f * d
                paint.strokeCap = Paint.Cap.ROUND
                val cy = b.y + 1f * d
                val l = 7f * d
                canvas.drawLine(b.x - l, cy, b.x + l, cy, paint)
                canvas.drawLine(b.x, cy - l, b.x, cy + l, paint)
                paint.style = Paint.Style.FILL
            }
        }
        paint.alpha = 255
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}