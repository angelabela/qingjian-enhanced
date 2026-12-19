package com.example.keyboard   // 改成你的包名

import android.content.Context
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 可以无限循环滚动的图标栏，滚动时图标带效果。
 * 所有效果都由"图标离中心的位置"和"当前滚动速度"算出来，位置和速度一变效果就跟着变，不需要额外的动画对象。
 *
 * 效果（用 effects 按位组合，随时可以改）：
 *   FISHEYE   中间的图标放大，两边缩小
 *   FADE_EDGE 靠近两端的图标渐渐变淡
 *   TILT_3D   两边的图标像转盘一样向内侧倾斜（3D 翻转）
 *   WAVE      图标随滚动上下浮动，滚得越快浮动越大
 *   STRETCH   快速滚动时图标沿滚动方向拉长、倾斜
 *   TRAIL     快速滚动时留下淡淡的残影
 *   SWAY      图标随速度向后倾，停下时带弹簧晃动
 * 另外：点击图标有弹跳反馈；可以自动循环滚动（跑马灯）；可以松手后吸附到中心。
 *
 * 绘制过程不分配对象，适合放在键盘里长期显示。
 */
class LoopIconBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    companion object {
        const val FISHEYE = 1
        const val FADE_EDGE = 2
        const val TILT_3D = 4
        const val WAVE = 8
        const val STRETCH = 16
        const val TRAIL = 32
        const val SWAY = 64
        const val ALL = 127
        private const val MAX_ITEMS = 32
        private const val MAX_VIS = 64
    }

    var effects = FISHEYE or FADE_EDGE or TILT_3D or STRETCH or TRAIL or SWAY
        set(v) { field = v; invalidate() }
    var itemSizeDp = 36f
        set(v) { field = v; layoutIcons(); requestLayout(); invalidate() }
    var gapDp = 14f
        set(v) { field = v; invalidate() }
    var autoScrollDpPerSec = 0f              // 不为 0 时自动循环滚动（正数向左），手指按下时暂停
    var snapToCenter = false                 // 松手后吸附到最近的图标居中
    var friction = 2.2f                      // 松手后的惯性衰减，越大停得越快
    var onItemClick: ((Int) -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var icons: List<Drawable> = emptyList()
    private var offset = 0f                  // 滚动位置（px），无限循环
    private var vel = 0f                     // 滚动速度（px/s），正数 = 图标向左移动
    private var dragging = false
    private var moved = false
    private var downX = 0f
    private var lastX = 0f
    private var lastT = 0L
    private var tracker: VelocityTracker? = null
    private var lastNanos = 0L

    private val swayA = FloatArray(MAX_ITEMS); private val swayV = FloatArray(MAX_ITEMS)   // 倾斜弹簧
    private val pop = FloatArray(MAX_ITEMS); private val popV = FloatArray(MAX_ITEMS)     // 点击弹跳
    private val visK = IntArray(MAX_VIS); private val visX = FloatArray(MAX_VIS); private var visN = 0
    private val cam = Camera()
    private val mat = Matrix()

    private val count: Int get() = icons.size
    private fun pitch() = (itemSizeDp + gapDp) * dp

    /** 设置图标。传入的 Drawable 会各复制一份，不会影响别处在用的同一个资源 */
    fun setIcons(list: List<Drawable>) {
        icons = list.take(MAX_ITEMS).map { it.constantState?.newDrawable(resources)?.mutate() ?: it }
        layoutIcons()
        offset = 0f; vel = 0f
        swayA.fill(0f); swayV.fill(0f); pop.fill(0f); popV.fill(0f)
        invalidate()
    }

    private fun layoutIcons() {
        val h = (itemSizeDp * dp / 2f).toInt()
        for (d in icons) d.setBounds(-h, -h, h, h)
    }

    override fun onMeasure(w: Int, h: Int) {
        val want = (itemSizeDp * dp * 1.7f).toInt() + paddingTop + paddingBottom
        setMeasuredDimension(resolveSize(suggestedMinimumWidth, w), resolveSize(want, h))
    }

    // ───────── 物理 ─────────
    private fun wrapOffset() {
        val total = count * pitch()
        if (total <= 0f) return
        offset %= total
        if (offset < 0f) offset += total
    }

    /** 推进一帧；返回是否还需要继续动画 */
    private fun step(dt: Float): Boolean {
        val p = pitch()
        if (dragging) {
            vel *= exp(-12f * dt)                                    // 手指停住不动时速度很快归零
        } else {
            val auto = autoScrollDpPerSec * dp
            if (auto != 0f) vel += (auto - vel) * min(1f, 1.5f * dt)  // 平滑过渡到自动滚动速度
            else vel *= exp(-friction * dt)                          // 惯性衰减
            if (snapToCenter && auto == 0f && abs(vel) < 260f * dp) {
                val base = p / 2f - width / 2f
                val target = base + round((offset - base) / p) * p
                vel += ((target - offset) * 70f - vel * 11f) * dt        // 弹簧吸附到居中
            }
            if (abs(vel) < 2f && auto == 0f && !snapToCenter) vel = 0f
        }
        offset += vel * dt
        wrapOffset()

        val lean = (vel / (1800f * dp)).coerceIn(-1f, 1f) * 16f       // 速度越快倾斜越多（度）
        var spring = false
        for (k in 0 until count) {
            val s = 1f + 0.12f * (k % 3)                              // 每个图标弹簧稍有差异，晃动不整齐更自然
            swayV[k] += ((lean - swayA[k]) * 120f * s - swayV[k] * 8f) * dt
            swayA[k] += swayV[k] * dt
            popV[k] += (-pop[k] * 200f - popV[k] * 14f) * dt
            pop[k] += popV[k] * dt
            if (abs(swayA[k]) > 0.05f || abs(swayV[k]) > 0.5f || abs(pop[k]) > 0.002f || abs(popV[k]) > 0.01f) spring = true
        }
        var snapping = false
        if (snapToCenter && !dragging) {
            val base = p / 2f - width / 2f
            snapping = abs(base + round((offset - base) / p) * p - offset) > 0.3f
        }
        return dragging || abs(vel) > 0f || autoScrollDpPerSec != 0f || spring || snapping
    }

    // ───────── 绘制 ─────────
    override fun onDraw(c: Canvas) {
        if (count == 0 || width == 0) return
        val now = System.nanoTime()
        val dt = if (lastNanos == 0L) 0.016f else min(0.033f, (now - lastNanos) / 1e9f)
        lastNanos = now
        val animating = step(dt)

        collectVisible()
        val cy = height / 2f
        for (i in 0 until visN) drawItem(c, visK[i], visX[i], cy)

        if (animating) postInvalidateOnAnimation() else lastNanos = 0L
    }

    /** 找出屏幕上能看到的所有图标（循环滚动时同一个图标可能出现多次），按离中心从远到近排序，中心的画在最上面 */
    private fun collectVisible() {
        visN = 0
        val p = pitch()
        val total = count * p
        for (k in 0 until count) {
            val x0 = ((k * p + p / 2f - offset) % total + total) % total
            var x = x0 - total * floor((x0 + p) / total)
            while (x < width + p && visN < MAX_VIS) { visK[visN] = k; visX[visN] = x; visN++; x += total }
        }
        val half = width / 2f
        for (i in 1 until visN) {
            val k = visK[i]; val x = visX[i]
            val key = abs(x - half)
            var j = i - 1
            while (j >= 0 && abs(visX[j] - half) < key) { visK[j + 1] = visK[j]; visX[j + 1] = visX[j]; j-- }
            visK[j + 1] = k; visX[j + 1] = x
        }
    }

    private fun drawItem(c: Canvas, k: Int, cx: Float, cy: Float) {
        val half = width / 2f
        val t = ((cx - half) / half).coerceIn(-1.5f, 1.5f)          // -1 最左，0 中心，1 最右
        val at = abs(t)
        val speed = abs(vel) / dp                                   // dp/s
        var scale = 1f
        var alpha = 1f
        var rotY = 0f
        var dy = 0f
        var sx = 1f
        var sy = 1f
        var skew = 0f

        if (effects and FISHEYE != 0) { val f = 1f - min(1f, at * 1.5f); scale *= 1f + 0.5f * f * f }
        if (effects and FADE_EDGE != 0) alpha = (1f - (at - 0.6f) / 0.4f).coerceIn(0f, 1f)
        if (effects and TILT_3D != 0) rotY = -t * 50f
        if (effects and WAVE != 0) dy = sin(offset * 0.015f + k * 0.9f) * 5f * dp * min(1f, 0.15f + speed / 900f)
        if (effects and STRETCH != 0) {
            val s = min(0.45f, speed / 2400f)
            sx = 1f + s
            sy = 1f / sqrt(sx)                                      // 横向拉长，纵向略收，体积感不变
            skew = (-vel / dp / 12000f).coerceIn(-0.25f, 0.25f)
        }
        scale *= 1f + pop[k]
        val rot = if (effects and SWAY != 0) swayA[k] else 0f

        if (effects and TRAIL != 0 && speed > 250f) {               // 残影：沿滚动的反方向，越快越长越清晰
            val gm = min(1f, speed / 1200f)
            val dir = sign(vel)
            for (g in 3 downTo 1) {
                paintIcon(c, k, cx - dir * g * (5f + 9f * gm) * dp, cy + dy, scale * (1f - 0.06f * g), sx, sy, rot, skew, rotY, alpha * 0.30f * gm / g)
            }
        }
        paintIcon(c, k, cx, cy + dy, scale, sx, sy, rot, skew, rotY, alpha)
    }

    private fun paintIcon(c: Canvas, k: Int, x: Float, y: Float, scale: Float, sx: Float, sy: Float,
                          rot: Float, skew: Float, rotY: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        val d = icons[k]
        c.save()
        c.translate(x, y)
        if (rotY != 0f) {                                            // 绕竖轴翻转，Camera 提供透视
            cam.save()
            cam.setLocation(0f, 0f, -dp * 8f)
            cam.rotateY(rotY)
            cam.getMatrix(mat)
            cam.restore()
            c.concat(mat)
        }
        c.rotate(rot)
        c.skew(skew, 0f)
        c.scale(scale * sx, scale * sy)
        d.alpha = (255f * alpha).toInt().coerceIn(0, 255)
        d.draw(c)
        c.restore()
    }

    // ───────── 触摸 ─────────
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (count == 0) return false
        val tr = tracker ?: VelocityTracker.obtain().also { tracker = it }
        tr.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; lastX = e.x; lastT = e.eventTime
                moved = false; dragging = true; vel = 0f
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved && abs(e.x - downX) > slop) { moved = true; parent?.requestDisallowInterceptTouchEvent(true) }
                if (moved) {
                    val dx = e.x - lastX
                    offset -= dx
                    wrapOffset()
                    val ddt = (e.eventTime - lastT) / 1000f
                    if (ddt > 0f) vel += (-dx / ddt - vel) * 0.35f       // 拖动时也有速度，效果才会跟手
                }
                lastX = e.x; lastT = e.eventTime
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    if (!moved) hit(e.x)
                    else {
                        tr.computeCurrentVelocity(1000, 7000f * dp)
                        vel = -tr.xVelocity                                // 松手后带着惯性继续滚
                    }
                }
                tr.recycle(); tracker = null
                invalidate()
            }
        }
        return true
    }

    private fun hit(x: Float) {
        var best = -1
        var bd = pitch() / 2f
        for (i in 0 until visN) { val d = abs(visX[i] - x); if (d < bd) { bd = d; best = visK[i] } }
        if (best >= 0) {
            popV[best] = 4.5f                                            // 弹一下
            onItemClick?.invoke(best)
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        tracker?.recycle(); tracker = null
        super.onDetachedFromWindow()
    }
}

/* ═════════════ 使用 ═════════════

val bar = LoopIconBar(context)
bar.setIcons(listOf(
    ContextCompat.getDrawable(context, R.drawable.ic_emoji)!!,
    ContextCompat.getDrawable(context, R.drawable.ic_clipboard)!!,
    // ……
))
bar.onItemClick = { index -> /* 点击了第 index 个图标 */ }

// 选效果（按位组合，运行中随时可以改）
bar.effects = LoopIconBar.FISHEYE or LoopIconBar.TILT_3D or LoopIconBar.TRAIL
bar.effects = LoopIconBar.ALL                        // 全开

bar.autoScrollDpPerSec = 40f                         // 自动循环滚动（跑马灯）
bar.snapToCenter = true                              // 松手后吸附居中
bar.itemSizeDp = 34f; bar.gapDp = 16f

// 图标需要变色：先给 Drawable 设好 tint 再传进来
// 图标数量不超过 32 个；图标比较少时（总宽度不到屏幕宽）也能循环，同一个图标会在屏幕上重复出现

══════════════════════════════════════════ */
