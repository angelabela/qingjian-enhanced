package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.os.SystemClock
import app.qingjian.inputmethod.settings.ToolbarTool
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** One-shot 24-unit toolbar glyph animations. Idle and completed frames are both t=1. */
internal object ToolbarMotionIcons {
    private const val DURATION_MS = 900L
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val starts = HashMap<ToolbarTool, Long>()
    private val looping = HashSet<ToolbarTool>()

    fun supports(tool: ToolbarTool): Boolean = tool in animatedTools

    /** Start/restart the selected glyph's repeating motion. */
    fun play(tool: ToolbarTool) {
        if (supports(tool)) {
            starts[tool] = SystemClock.uptimeMillis()
            looping += tool
        }
    }

    fun stop(tool: ToolbarTool) {
        looping -= tool
        starts.remove(tool)
    }

    /** Returns true only while a frame still needs scheduling. */
    fun draw(canvas: Canvas, tool: ToolbarTool, cx: Float, cy: Float, size: Float, color: Int): Boolean {
        if (!supports(tool)) return false
        val started = starts[tool] ?: -1L
        val elapsed = if (started < 0L) DURATION_MS else SystemClock.uptimeMillis() - started
        val isLooping = tool in looping
        val running = isLooping || (started >= 0L && elapsed < DURATION_MS)
        val frameElapsed = if (isLooping) Math.floorMod(elapsed, DURATION_MS) else elapsed
        val t = if (started < 0L) 1f else (frameElapsed / DURATION_MS.toFloat()).coerceIn(0f, 1f)
        paint.color = color
        val scale = size / 24f
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(scale, scale)
        when (tool) {
            ToolbarTool.WIFI -> wifi(canvas, t)
            ToolbarTool.DOWNLOAD_PRO -> download(canvas, t)
            ToolbarTool.CLIPBOARD -> clipboard(canvas, t)
            ToolbarTool.PHRASES -> phrases(canvas, t)
            ToolbarTool.EMOJI -> emoji(canvas, t)
            ToolbarTool.KEYBOARDS -> keyboard(canvas, t)
            ToolbarTool.VOICE -> voice(canvas, t)
            ToolbarTool.AI_EXPRESSION -> aiWrite(canvas, t)
            ToolbarTool.AI_CHAT -> aiChat(canvas, t)
            ToolbarTool.TRANSLATE -> translate(canvas, t)
            else -> Unit
        }
        canvas.restore()
        return running
    }

    private val animatedTools = setOf(
        ToolbarTool.WIFI, ToolbarTool.DOWNLOAD_PRO, ToolbarTool.CLIPBOARD,
        ToolbarTool.PHRASES, ToolbarTool.EMOJI, ToolbarTool.KEYBOARDS,
        ToolbarTool.VOICE, ToolbarTool.AI_EXPRESSION, ToolbarTool.AI_CHAT,
        ToolbarTool.TRANSLATE,
    )

    private fun path(block: Path.() -> Unit) = Path().apply(block)
    private fun line(canvas: Canvas, vararg xy: Float) {
        val p = path {
            moveTo(xy[0], xy[1])
            for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1])
        }
        canvas.drawPath(p, paint)
    }
    private fun rounded(canvas: Canvas, rect: RectF, radius: Float) = canvas.drawRoundRect(rect, radius, radius, paint)
    private fun trimmed(canvas: Canvas, p: Path, fraction: Float, delay: Float = 0f) {
        val q = Path()
        val measure = PathMeasure(p, false)
        val length = measure.length
        val f = ((fraction - delay) / (1f - delay).coerceAtLeast(0.001f)).coerceIn(0f, 1f)
        if (length > 0f && f > 0f) measure.getSegment(0f, length * f, q, true)
        canvas.drawPath(q, paint)
    }
    private fun seq(t: Float, i: Int, gap: Float, span: Float) =
        ((t - i * gap) / span).coerceIn(0f, 1f)
    private fun sparkle(cx: Float, cy: Float, r: Float) = path {
        val k = r * 0.18f
        moveTo(cx, cy - r)
        quadTo(cx + k, cy - k, cx + r, cy)
        quadTo(cx + k, cy + k, cx, cy + r)
        quadTo(cx - k, cy + k, cx - r, cy)
        quadTo(cx - k, cy - k, cx, cy - r)
        close()
    }

    private fun wifi(c: Canvas, t: Float) {
        c.drawPoint(12f, 19f, paint)
        listOf(4.5f, 9f, 13.5f).forEachIndexed { i, r ->
            val p = path { addArc(RectF(12f-r, 19f-r, 12f+r, 19f+r), 225f, 90f) }
            trimmed(c, p, seq(t, i, 0.2f, 0.4f))
        }
    }
    private fun download(c: Canvas, t: Float) {
        val tray = path {
            moveTo(4f,15f); lineTo(4f,18f); quadTo(4f,20f,6f,20f)
            lineTo(18f,20f); quadTo(20f,20f,20f,18f); lineTo(20f,15f)
        }
        val arrow = path {
            moveTo(12f,4f); lineTo(12f,15f)
            moveTo(7.5f,10.5f); lineTo(12f,15f); lineTo(16.5f,10.5f)
        }
        c.drawPath(tray, paint)
        c.save(); c.translate(0f, 3.5f * sin(PI.toFloat() * t)); c.drawPath(arrow, paint); c.restore()
    }
    private fun clipboard(c: Canvas, t: Float) {
        rounded(c, RectF(5f,4.5f,19f,21f), 3f)
        c.save(); c.translate(0f,1.6f * sin(PI.toFloat()*t))
        rounded(c, RectF(9f,2.5f,15f,6.5f), 1.5f); c.restore()
        trimmed(c, path { moveTo(9f,12f); lineTo(15f,12f) }, t)
        trimmed(c, path { moveTo(9f,16f); lineTo(13f,16f) }, t, 0.15f)
    }
    private fun phrases(c: Canvas, t: Float) {
        val bubble = path {
            addRoundRect(RectF(3f,4f,21f,17f),4f,4f,Path.Direction.CW)
            moveTo(8f,17f); lineTo(7f,21f); lineTo(12.5f,17f)
        }
        c.drawPath(bubble, paint)
        for (i in 0..2) c.drawPoint(8f+i*4f, 10.5f-2.2f*sin(PI.toFloat()*seq(t,i,0.15f,0.5f)), paint)
    }
    private fun emoji(c: Canvas, t: Float) {
        val k = sin(PI.toFloat()*t)
        c.save(); c.rotate(-5f*k,12f,12f)
        c.drawCircle(12f,12f,9.5f,paint)
        // 独立时钟控制眨眼：约每 4.8 秒眨一次，不随每帧或每次选中频繁眨眼。
        val blinkPhase = (SystemClock.uptimeMillis() % 4800L) / 4800f
        val blink = if (blinkPhase in 0.18f..0.235f) {
            val p = (blinkPhase - 0.18f) / 0.055f
            1f - 0.92f * sin(PI.toFloat() * p)
        } else 1f
        for (x in floatArrayOf(8.8f,15.2f)) {
            c.save(); c.scale(1f,blink,x,9.5f); c.drawPoint(x,9.5f,paint); c.restore()
        }
        c.drawArc(RectF(7.5f,7.5f,16.5f,16.5f),90f-(132f+22f*k)/2f,132f+22f*k,false,paint)
        c.restore()
    }
    private fun keyboard(c: Canvas, t: Float) {
        rounded(c,RectF(2f,6f,22f,18f),3f)
        for (i in 0..3) c.drawPoint(6.5f+i*3.67f,9.8f+1.4f*sin(PI.toFloat()*seq(t,i,0.12f,0.4f)),paint)
        c.save(); c.translate(0f,1.2f*sin(PI.toFloat()*seq(t,4,0.12f,0.4f)))
        line(c,8f,14.5f,16f,14.5f); c.restore()
    }
    private fun voice(c: Canvas, t: Float) {
        val capsule = path { addRoundRect(RectF(9f,3f,15f,14f),3f,3f,Path.Direction.CW) }
        val holder = path { addArc(RectF(5.5f,4.5f,18.5f,17.5f),0f,180f) }
        val stem = path { moveTo(12f,17.5f); lineTo(12f,21f); moveTo(8.5f,21f); lineTo(15.5f,21f) }
        val s=1f+0.08f*sin(PI.toFloat()*t)
        // 麦克风两侧加入低幅度声波，像呼吸一样起伏，不干扰主体轮廓。
        for (i in 0..2) {
            val h = 2.2f + (2f + i * 0.8f) * (0.5f + 0.5f * sin(2f*PI.toFloat()*t + i*0.8f))
            val x1 = 4.2f + i*1.1f
            val x2 = 19.8f - i*1.1f
            line(c,x1,12f-h,x1,12f+h)
            line(c,x2,12f-h,x2,12f+h)
        }
        c.save(); c.scale(s,s,12f,8.5f); c.drawPath(capsule,paint); c.restore()
        trimmed(c,holder,t); c.drawPath(stem,paint)
    }
    private fun aiWrite(c: Canvas, t: Float) {
        val pen = path {
            moveTo(4f,20f); lineTo(5f,15.5f); lineTo(15.5f,5f)
            lineTo(19f,8.5f); lineTo(8.5f,19f); close()
            moveTo(12.5f,8f); lineTo(16f,11.5f)
        }
        c.save(); c.rotate(-10f*sin(2f*PI.toFloat()*t)*(1f-t),4f,20f); c.drawPath(pen,paint); c.restore()
        val s=if(t<0.3f) 0f else {
            val x=((t-0.3f)/0.7f).coerceIn(0f,1f)
            x*x*(2.70158f*x-1.70158f)
        }
        c.save(); c.scale(s,s,19.5f,18.5f); c.drawPath(sparkle(19.5f,18.5f,2.8f),paint); c.restore()
    }
    private fun aiChat(c: Canvas, t: Float) {
        val bubble=path {
            addRoundRect(RectF(3f,4f,21f,17f),4f,4f,Path.Direction.CW)
            moveTo(8f,17f); lineTo(7f,21f); lineTo(12.5f,17f)
        }
        c.drawPath(bubble,paint)
        val s=1f+0.35f*sin(PI.toFloat()*t)
        c.save(); c.rotate(90f*t,12f,10.5f); c.scale(s,s,12f,10.5f)
        c.drawPath(sparkle(12f,10.5f,3.6f),paint); c.restore()
    }
    private fun translate(c: Canvas, t: Float) {
        val zh=path {
            moveTo(3.5f,6f); lineTo(13f,6f); moveTo(8.2f,3.8f); lineTo(8.2f,6f)
            moveTo(5.5f,6f); cubicTo(6f,9f,8.5f,11.5f,12f,13f)
            moveTo(11.5f,6f); cubicTo(11f,9f,8f,12f,4.5f,13.5f)
        }
        val a=path {
            moveTo(13f,20.5f); lineTo(17f,10f); lineTo(21f,20.5f)
            moveTo(14.6f,16.5f); lineTo(19.4f,16.5f)
        }
        val e=1f-(1f-t)*(1f-t)
        c.save(); c.scale(cos(2f*PI.toFloat()*e),1f,12f,12f)
        c.drawPath(zh,paint); c.drawPath(a,paint); c.restore()
    }
}
