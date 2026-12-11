package app.qingjian.inputmethod.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.*
import kotlin.random.Random

/**
 * 蒲公英种子：冠毛预渲染，瘦果悬垂，随基础风和周期阵风飘移。
 * 状态数组与绘制 Paint/Path 均预分配，更新和绘制阶段不创建对象。
 */
internal class DandelionField(
    private val dp: Float,
    private val count: Int = 7,
    private val filament: Int = 0xFFF2F4F7.toInt(),
    private val edge: Int = 0x88607080.toInt(),
) {
    var enabled = true
    val area = RectF()
    var sizeDp = 13f
    var windDp = 20f
    var alphaMul = 1f

    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val roll = FloatArray(count)
    private val rollV = FloatArray(count)
    private val spin = FloatArray(count)
    private val spinV = FloatArray(count)
    private val view = FloatArray(count)
    private val viewV = FloatArray(count)
    private val seed = FloatArray(count)
    private val scale = FloatArray(count)
    private val fade = FloatArray(count)
    private val sink = FloatArray(count)
    private var clock = 0f
    private var gust = 0f
    private var gustT = 3f
    private var inited = false

    private val render = 0.25f * dp
    private val bmpSize = (200f * render).toInt().coerceAtLeast(2) + 2
    private val half = bmpSize / (2f * render)
    private val dst = RectF(-half, -half, half, half)
    private val pappus = renderPappus()
    private val achene = Path().apply {
        moveTo(0f, 114f)
        cubicTo(7.5f, 123f, 6.5f, 142f, 0f, 154f)
        cubicTo(-6.5f, 142f, -7.5f, 123f, 0f, 114f)
        close()
    }
    private val seedP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF8A6A48.toInt() }
    private val ridgeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.9f; color = 0xFF5E4630.toInt()
    }
    private val glintP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f; strokeCap = Paint.Cap.ROUND
        color = 0xFFC9A87E.toInt()
    }
    private val stalkEdgeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.4f; strokeCap = Paint.Cap.ROUND; color = edge
    }
    private val stalkP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND
        color = 0xFFE8DFCF.toInt()
    }
    private val barbTipP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.9f; color = 0xFF6B4E32.toInt()
    }
    private val pappusPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun renderPappus(): Bitmap {
        val bmp = Bitmap.createBitmap(bmpSize, bmpSize, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(render, render)
        c.translate(half, half)
        val rnd = Random(7)
        val haze = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(0f, 0f, 100f,
                (filament and 0x00FFFFFF) or 0x26000000,
                filament and 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        c.drawCircle(0f, 0f, 100f, haze)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        }
        val barb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
            strokeWidth = 0.8f; color = (filament and 0x00FFFFFF) or 0xB0000000.toInt()
        }
        val path = Path()
        for (k in 0 until 38) {
            val ang = (k + (rnd.nextFloat() - 0.5f) * 0.5f) * TWO_PI / 38f
            val len = 86f + rnd.nextFloat() * 14f
            val bend = (rnd.nextFloat() - 0.5f) * 10f
            val ca = cos(ang); val sa = sin(ang)
            val p0x = ca * 6f; val p0y = sa * 6f
            val qx = ca * len * 0.5f - sa * bend
            val qy = sa * len * 0.5f + ca * bend
            val ex = ca * len; val ey = sa * len
            path.rewind(); path.moveTo(p0x, p0y); path.quadTo(qx, qy, ex, ey)
            p.strokeWidth = 2.3f; p.color = edge; c.drawPath(path, p)
            p.strokeWidth = 1.4f; p.color = filament; c.drawPath(path, p)
            for (b in 0 until 9) {
                val t = 0.4f + 0.6f * b / 8f
                val u = 1f - t
                val bx = u * u * p0x + 2f * u * t * qx + t * t * ex
                val by = u * u * p0y + 2f * u * t * qy + t * t * ey
                val bl = 8f * (1.15f - t)
                for (side in -1..1 step 2) {
                    val da = ang + side * 0.62f
                    c.drawLine(bx, by, bx + cos(da) * bl, by + sin(da) * bl, barb)
                }
            }
        }
        p.style = Paint.Style.FILL
        p.color = 0xCC9A8A74.toInt(); c.drawCircle(0f, 0f, 6.5f, p)
        p.color = 0xFFD8CBB4.toInt(); c.drawCircle(-1f, -1f, 3f, p)
        return bmp
    }

    fun onDown(px: Float, py: Float) {
        val radius = 120f * dp
        for (i in 0 until count) {
            val dx = x[i] - px; val dy = y[i] - py
            val distance = hypot(dx, dy)
            if (distance >= radius || distance < 0.01f) continue
            val k = 1f - distance / radius
            vx[i] += dx / distance * 90f * dp * k
            vy[i] += (dy / distance * 70f - 25f) * dp * k
            rollV[i] += (Random.nextFloat() - 0.5f) * 8f * k
            spinV[i] += (Random.nextFloat() - 0.5f) * 3f * k
        }
    }

    private fun spawn(i: Int, initial: Boolean) {
        val margin = 30f * dp
        x[i] = if (initial) area.left + Random.nextFloat() * area.width() else area.left - margin
        y[i] = area.top + Random.nextFloat() * area.height() * if (initial) 0.7f else 0.55f
        vx[i] = windDp * dp * 0.5f; vy[i] = 0f
        roll[i] = (Random.nextFloat() - 0.5f) * 0.4f; rollV[i] = 0f
        spin[i] = Random.nextFloat() * TWO_PI
        spinV[i] = (Random.nextFloat() - 0.5f) * 1.4f
        view[i] = Random.nextFloat() * TWO_PI
        viewV[i] = 0.5f + Random.nextFloat() * 0.6f
        seed[i] = Random.nextFloat() * TWO_PI
        scale[i] = 0.8f + Random.nextFloat() * 0.4f
        sink[i] = (6f + Random.nextFloat() * 8f) * dp
        fade[i] = 0f
    }

    fun update(dtInput: Float): Boolean {
        if (!enabled || area.isEmpty) return false
        val dt = dtInput.coerceIn(0f, 0.032f)
        clock += dt
        if (!inited) {
            for (i in 0 until count) spawn(i, true)
            inited = true
        }
        gustT -= dt
        if (gustT <= 0f) { gust = 1f; gustT = 6f + Random.nextFloat() * 7f }
        gust = max(0f, gust - dt / 2.2f)
        val wx = windDp * dp * (0.75f + 0.25f * sin(clock * 0.37f)) * (1f + 1.8f * gust)
        val margin = 40f * dp
        for (i in 0 until count) {
            fade[i] = min(1f, fade[i] + dt * 0.8f)
            val lift = (0.5f + 0.5f * sin(clock * 0.53f + x[i] * 0.004f + seed[i])) *
                12f * dp * (0.6f + gust)
            val tvx = wx * (0.85f + 0.3f * sin(seed[i]))
            val tvy = sink[i] - lift
            val ax = tvx - vx[i]
            vx[i] += ax * min(1f, 1.3f * dt)
            vy[i] += (tvy - vy[i]) * min(1f, 1.6f * dt)
            val target = (ax / (40f * dp)).coerceIn(-0.7f, 0.7f) * 0.6f +
                0.14f * sin(clock * 1.7f + seed[i] * 2f)
            rollV[i] += (-18f * (roll[i] - target) - 2.4f * rollV[i]) * dt
            roll[i] += rollV[i] * dt
            spin[i] += spinV[i] * dt
            view[i] += viewV[i] * dt
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            if (x[i] > area.right + margin || x[i] < area.left - margin * 2f ||
                y[i] > area.bottom + margin || y[i] < area.top - margin * 2f) spawn(i, false)
        }
        return true
    }

    fun draw(canvas: Canvas) {
        if (!enabled || !inited) return
        for (i in 0 until count) {
            val alpha = (255f * fade[i] * alphaMul).toInt().coerceIn(0, 255)
            if (alpha <= 2) continue
            val unit = sizeDp * dp * scale[i] / 100f
            canvas.save()
            canvas.translate(x[i], y[i])
            canvas.rotate(Math.toDegrees(roll[i].toDouble()).toFloat())
            canvas.scale(unit, unit)
            stalkEdgeP.alpha = (alpha * 0.4f).toInt(); stalkP.alpha = alpha
            canvas.drawLine(0f, 6f, 0f, 116f, stalkEdgeP)
            canvas.drawLine(0f, 6f, 0f, 116f, stalkP)
            seedP.alpha = alpha; ridgeP.alpha = alpha; glintP.alpha = alpha; barbTipP.alpha = alpha
            canvas.drawPath(achene, seedP)
            canvas.drawLine(0f, 118f, 0f, 150f, ridgeP)
            canvas.drawLine(-2.6f, 124f, -2f, 140f, glintP)
            canvas.drawLine(-4.5f, 117f, -7f, 112f, barbTipP)
            canvas.drawLine(4.5f, 117f, 7f, 112f, barbTipP)
            val ratio = 0.3f + 0.62f * (0.5f + 0.5f * sin(view[i]))
            pappusPaint.alpha = alpha
            canvas.save()
            canvas.scale(1f, ratio)
            canvas.rotate(Math.toDegrees(spin[i].toDouble()).toFloat())
            canvas.drawBitmap(pappus, null, dst, pappusPaint)
            canvas.restore()
            canvas.restore()
        }
    }

    fun clear() { inited = false; clock = 0f; gust = 0f; gustT = 3f }
    private companion object { const val TWO_PI = 6.2831855f }
}

/** 轻薄花瓣：少量花瓣缓慢旋转、横向飘移并自然下落。 */
internal class FallingPetalField(
    private val dp: Float,
    private val count: Int = 9,
) {
    var enabled = true
    val area = RectF()
    var alphaMul = 1f
    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val phase = FloatArray(count)
    private val rotation = FloatArray(count)
    private val spin = FloatArray(count)
    private val size = FloatArray(count)
    private val opacity = FloatArray(count)
    private val paths = Array(3) { makePetal(it) }
    private val paints = Array(3) { index ->
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = intArrayOf(0xFFFFB7C8.toInt(), 0xFFFFD5DF.toInt(), 0xFFF6A9BE.toInt())[index]
            style = Paint.Style.FILL
        }
    }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeWidth = 0.8f * dp
    }
    private val matrix = android.graphics.Matrix()
    private val bounds = RectF()
    private var clock = 0f
    private var inited = false

    private fun makePetal(type: Int) = Path().apply {
        when (type) {
            0 -> { moveTo(0f, 0f); cubicTo(-8f, -5f, -12f, -18f, 0f, -25f); cubicTo(12f, -18f, 8f, -5f, 0f, 0f) }
            1 -> { moveTo(0f, 0f); cubicTo(-5f, -7f, -7f, -19f, 0f, -27f); cubicTo(7f, -19f, 5f, -7f, 0f, 0f) }
            else -> { moveTo(0f, 0f); cubicTo(-10f, -6f, -9f, -17f, 0f, -23f); cubicTo(9f, -17f, 10f, -6f, 0f, 0f) }
        }
        close()
    }

    private fun spawn(i: Int, initial: Boolean) {
        x[i] = area.left + Random.nextFloat() * area.width()
        y[i] = if (initial) area.top + Random.nextFloat() * area.height() else area.top - 24f * dp
        vx[i] = (Random.nextFloat() - 0.5f) * 18f * dp
        vy[i] = (12f + Random.nextFloat() * 22f) * dp
        phase[i] = Random.nextFloat() * 6.28318f
        rotation[i] = Random.nextFloat() * 360f
        spin[i] = (Random.nextFloat() - 0.5f) * 55f
        size[i] = (0.48f + Random.nextFloat() * 0.55f) * dp
        opacity[i] = 0f
    }

    fun update(dtInput: Float): Boolean {
        if (!enabled || area.isEmpty) return false
        val dt = dtInput.coerceIn(0f, 0.032f)
        clock += dt
        if (!inited) { for (i in 0 until count) spawn(i, true); inited = true }
        for (i in 0 until count) {
            phase[i] += dt * (0.55f + i * 0.017f)
            vx[i] += (sin(phase[i]) * 12f * dp - vx[i]) * min(1f, dt * 0.7f)
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            rotation[i] += spin[i] * dt
            opacity[i] = min(1f, opacity[i] + dt * 0.9f)
            if (x[i] < area.left - 32f * dp || x[i] > area.right + 32f * dp ||
                y[i] > area.bottom + 30f * dp) spawn(i, false)
        }
        return true
    }

    fun draw(canvas: Canvas) {
        if (!enabled || !inited) return
        for (i in 0 until count) {
            val alpha = (opacity[i] * alphaMul * 225f).toInt().coerceIn(0, 225)
            if (alpha <= 2) continue
            val path = paths[i % paths.size]
            val paint = paints[i % paints.size]
            paint.alpha = alpha
            matrix.reset()
            matrix.setScale(size[i], size[i])
            matrix.postRotate(rotation[i])
            matrix.postTranslate(x[i], y[i])
            path.transform(matrix, path)
            path.computeBounds(bounds, true)
            canvas.drawPath(path, paint)
            edge.alpha = (alpha * 0.35f).toInt()
            canvas.drawPath(path, edge)
            // Restore the shared template after its temporary transform.
            matrix.reset()
            matrix.setScale(1f / size[i], 1f / size[i])
            matrix.postRotate(-rotation[i])
            matrix.postTranslate(-x[i], -y[i])
            path.transform(matrix, path)
        }
    }

    fun clear() { inited = false; clock = 0f }
}
