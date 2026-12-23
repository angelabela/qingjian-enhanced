package com.example.keyboard   // 改成你的包名

import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private class CandSpring(var v: Float, var target: Float, var k: Float, var c: Float) {
    var vel = 0f
    fun step(dt: Float) {
        var left = dt
        while (left > 0f) {
            val h = min(left, 1f / 240f)
            vel += (-k * (v - target) - c * vel) * h
            v += vel * h
            left -= h
        }
    }
    fun tune(k: Float, c: Float) { this.k = k; this.c = c }
    fun snap(x: Float) { v = x; target = x; vel = 0f }
    val settled get() = abs(v - target) < 0.005f && abs(vel) < 0.05f
}

/**
 * 候选栏 v2：按"词"做差异过渡，连续联想时不再整排重播。
 *   - 新旧列表里都有的词 → 弹簧滑到新位置（不重播入场）
 *   - 只在新列表里的词   → 入场（只有新词之间错开）
 *   - 只在旧列表里的词   → 留下"残影"快速淡出；刚被点选的词放大淡出，像"送出去"
 *
 * 动画归属（避免和你已有的文字入场效果冲突）：
 *   EntranceOwner.BAR          候选栏负责透明度/缩放/上升，文字用默认画法
 *   EntranceOwner.TEXT_EFFECT  候选栏只负责位置移动、底板淡入和离场，
 *                              文字入场交给 textDrawer（你的 drawReplacing），
 *                              候选栏不再对文字做缩放/位移/透明度，避免叠加两次
 */
class CandidateBarView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    enum class EntranceOwner { BAR, TEXT_EFFECT }

    var entranceOwner = EntranceOwner.BAR
    var onPick: (String) -> Unit = {}
    var staggerMs = 24L

    /**
     * 仅 TEXT_EFFECT 模式使用：(canvas, 文字, 底板矩形, 入场进度0..1)
     * 例如：{ c, t, r, p -> styles.drawReplacing(c, t, r, role, eraseUnderlay = false,
     *         alphaMultiplier = (255 * p.coerceIn(0f, 1f)).toInt(), maxTextWidth = ...) }
     */
    var textDrawer: ((Canvas, String, RectF, Float) -> Unit)? = null

    private class Item(val text: String, var w: Float, x: Float) {
        val px = CandSpring(x, x, 420f, 30f)         // 位置：近临界阻尼，移动不抖
        val appear = CandSpring(0f, 0f, 520f, 16f)   // 入场：欠阻尼，有轻微过冲
        val press = CandSpring(1f, 1f, 700f, 30f)    // 按下缩放
        val hot = CandSpring(0f, 0f, 400f, 30f)      // 首选高亮，渐变而不是突变
        var startAt = 0L
    }

    private class Ghost(val text: String, val x: Float, val w: Float,
                        val t0: Long, val picked: Boolean, val hot: Float)

    private val dp = resources.displayMetrics.density
    private var items = ArrayList<Item>()
    private val ghosts = ArrayList<Ghost>()
    private val scroll = CandSpring(0f, 0f, 300f, 26f)   // 横向滚动，复位时平滑回到 0
    private var contentW = 0f
    private var last = 0L
    private var lastPicked: String? = null

    private val brown = 0xFF5A3420.toInt()
    private val idleFill = 0xFFFFF4E6.toInt()
    private val hotFill = 0xFFFFC857.toInt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * dp; color = brown
    }
    private val textP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = brown; textSize = 17f * dp; typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val rf = RectF()

    private var downX = 0f
    private var downScroll = 0f
    private var hit = -1
    private var dragging = false

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        setMeasuredDimension(
            resolveSize(MeasureSpec.getSize(wSpec), wSpec),
            resolveSize((46f * dp).toInt(), hSpec)
        )
    }

    // ───────── 密码模式：在候选栏里直接显示明文 ─────────
    private var pwGuard: PasswordGuard? = null
    private val pwPainter = PasswordPainter(dp).apply { useLightTheme(); textSizeDp = 18f; leftReserveDp = 52f; rightReserveDp = 46f }
    private val pwAppear = CandSpring(0f, 0f, 520f, 16f)

    /** 进入密码框时传入 guard，离开时传 null。进入后候选栏整条显示密码明文，不再显示候选，也不会触发 onPick */
    fun setPasswordMode(g: PasswordGuard?) {
        pwGuard = g
        if (g != null) {
            items.clear(); ghosts.clear(); contentW = 0f; scroll.snap(0f)       // 清掉旧候选，免得残影里留着别的文字
            pwAppear.snap(0f); pwAppear.target = 1f
        }
        last = 0L
        invalidate()
    }

    /** 每次提交字符、退格、光标变化后调用，刷新明文 */
    fun refreshPassword() { invalidate() }

    /** 明文显示方式（明文 / 只显示最后一个 / 全部隐藏），由眼睛按钮切换，也可以从设置里读写 */
    var passwordMode: RevealMode
        get() = pwPainter.mode
        set(v) { pwPainter.mode = v; invalidate() }

    private fun drawPassword(c: Canvas, g: PasswordGuard) {
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else min((now - last) / 1000f, 0.032f)
        last = now
        pwAppear.step(dt)
        val ap = pwAppear.v.coerceIn(0f, 1f)
        val chipH = height - 12f * dp
        val top = 6f * dp
        val left = 10f * dp
        val right = width - 10f * dp
        val a = (255 * ap).toInt()
        c.save()
        val s = 0.94f + 0.06f * ap
        c.scale(s, s, (left + right) / 2f, top + chipH / 2f)
        rf.set(left, top, right, top + chipH)
        fill.color = idleFill; fill.alpha = a
        c.drawRoundRect(rf, chipH / 2f, chipH / 2f, fill)
        line.alpha = a
        c.drawRoundRect(rf, chipH / 2f, chipH / 2f, line)
        val next = pwPainter.drawIn(c, left + 4f * dp, top, right - 4f * dp, top + chipH, g)
        c.restore()
        if (!pwAppear.settled) postInvalidateOnAnimation()
        else { last = 0L; if (next > 0) postInvalidateDelayed(next) }
    }

    /** 设置候选词。按文字做差异，保留共有的词，只让变化的词动 */
    fun setCandidates(list: List<String>) {
        if (pwGuard != null) return                                   // 密码模式下不接收候选，也不保存任何文字
        if (list.size == items.size && list.indices.all { list[it] == items[it].text }) return
        val now = SystemClock.uptimeMillis()

        val old = HashMap<String, Item>()
        for (it in items) old[it.text] = it

        val next = ArrayList<Item>(list.size)
        var x = 10f * dp
        var enterIdx = 0
        for ((i, s) in list.withIndex()) {
            val w = textP.measureText(s) + 28f * dp
            val reused = old.remove(s)
            val item = if (reused != null) {
                reused.w = w
                reused.px.tune(420f, 30f); reused.px.target = x      // 共有词：滑到新位置
                reused
            } else {
                Item(s, w, x).also { it.startAt = now + enterIdx++ * staggerMs }   // 新词：只在新词间错开
            }
            item.hot.target = if (i == 0) 1f else 0f
            next += item
            x += w + 8f * dp
        }

        // 旧列表里消失的词 → 残影离场
        for (g in old.values) {
            if (g.appear.v < 0.2f) continue                          // 还没出现就消失的，不画残影
            ghosts += Ghost(g.text, g.px.v, g.w, now, g.text == lastPicked, g.hot.v)
        }
        while (ghosts.size > 12) ghosts.removeAt(0)
        lastPicked = null

        items = next
        contentW = x + 2f * dp
        scroll.target = 0f                                            // 新列表平滑回到开头，不跳
        last = 0L
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        pwGuard?.let { drawPassword(c, it); return }
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else min((now - last) / 1000f, 0.032f)
        last = now

        val chipH = height - 12f * dp
        val top = 6f * dp
        var moving = false

        scroll.step(dt); if (!scroll.settled) moving = true
        val off = scroll.v

        // ① 残影先画，在新词下面
        val gi = ghosts.iterator()
        while (gi.hasNext()) {
            val g = gi.next()
            val dur = if (g.picked) 220f else 150f
            val p = ((now - g.t0) / dur).coerceIn(0f, 1f)
            if (p >= 1f) { gi.remove(); continue }
            moving = true
            val alpha = (1f - p) * (1f - p)
            val sc = if (g.picked) 1f + 0.2f * p else 1f - 0.06f * p
            val dy = if (g.picked) -8f * dp * p else 4f * dp * p
            drawChip(c, g.text, g.x - off, top + dy, g.w, chipH, alpha, sc, g.hot, 1f, false)
        }

        // ② 当前候选
        val textOwner = entranceOwner == EntranceOwner.TEXT_EFFECT && textDrawer != null
        for (it in items) {
            if (now >= it.startAt) it.appear.target = 1f else moving = true
            it.px.step(dt); it.appear.step(dt); it.press.step(dt); it.hot.step(dt)
            if (!it.px.settled || !it.appear.settled || !it.press.settled || !it.hot.settled) moving = true

            val left = it.px.v - off
            if (left > width || left + it.w < 0f) continue
            val ap = it.appear.v
            val alpha = ap.coerceIn(0f, 1f)
            if (alpha <= 0.01f) continue

            if (textOwner) {
                // 文字入场归 textDrawer；候选栏只管底板淡入和按下缩放
                drawChip(c, it.text, left, top, it.w, chipH, alpha, it.press.v, it.hot.v, ap, true)
            } else {
                val sc = (0.6f + 0.4f * ap) * it.press.v
                val dy = (1f - alpha) * 8f * dp
                drawChip(c, it.text, left, top + dy, it.w, chipH, alpha, sc, it.hot.v, ap, false)
            }
        }

        if (moving) postInvalidateOnAnimation() else last = 0L
    }

    /** 画一个候选胶囊。textByEffect=true 时文字交给 textDrawer，不再叠加透明度/缩放 */
    private fun drawChip(c: Canvas, text: String, left: Float, top: Float, w: Float, h: Float,
                         alpha: Float, scale: Float, hot: Float, progress: Float,
                         textByEffect: Boolean) {
        val cx = left + w / 2f
        val cy = top + h / 2f
        val a = (255 * alpha.coerceIn(0f, 1f)).toInt()
        c.save()
        c.scale(scale, scale, cx, cy)
        rf.set(left, top, left + w, top + h)
        fill.color = blend(idleFill, hotFill, hot.coerceIn(0f, 1f))
        fill.alpha = a
        c.drawRoundRect(rf, h / 2f, h / 2f, fill)
        line.alpha = a
        c.drawRoundRect(rf, h / 2f, h / 2f, line)
        if (textByEffect) {
            textDrawer?.invoke(c, text, rf, progress)
        } else {
            textP.alpha = a
            c.drawText(text, cx, cy - (textP.ascent() + textP.descent()) / 2f, textP)
        }
        c.restore()
    }

    private fun blend(x: Int, y: Int, t: Float): Int {
        fun ch(p: Int, q: Int) = (p + (q - p) * t).toInt()
        return Color.rgb(ch(Color.red(x), Color.red(y)), ch(Color.green(x), Color.green(y)),
            ch(Color.blue(x), Color.blue(y)))
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (pwGuard != null) {                                         // 密码模式：只响应眼睛按钮
            if (e.actionMasked == MotionEvent.ACTION_UP && pwPainter.onTap(e.x - 14f * dp, width - 28f * dp)) invalidate()
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downScroll = scroll.v; dragging = false
                hit = items.indexOfFirst { e.x + scroll.v in it.px.v..(it.px.v + it.w) }
                if (hit >= 0) { items[hit].press.tune(700f, 30f); items[hit].press.target = 0.92f }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > 8f * dp) {
                    dragging = true
                    if (hit >= 0) { items[hit].press.target = 1f; hit = -1 }
                }
                if (dragging) {
                    scroll.snap((downScroll - (e.x - downX)).coerceIn(0f, max(0f, contentW - width)))
                }
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                if (hit >= 0) {
                    val it = items[hit]
                    it.press.tune(380f, 10f); it.press.target = 1f
                    lastPicked = it.text                 // 下一次列表更新时，它会"放大淡出"离场
                    onPick(it.text)
                }
                hit = -1
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (hit >= 0) items[hit].press.target = 1f
                hit = -1
                invalidate()
            }
        }
        return true
    }
}
