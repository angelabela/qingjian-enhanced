package app.qingjian.inputmethod.keyboard

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/** 迸出的粒子形状。MIX 表示每一颗随机选一种 */
enum class BurstShape { STAR, HEART, PETAL, SNOWFLAKE, NOTE, MIX }

/**
 * 独立的"迸出粒子"特效：从某个点向外迸出一撮小图案，可以单独调用，不依赖按键或其他特效。
 *
 * 五种图案，每种的运动方式都不一样：
 *   STAR       星星      快速弹出、受重力下落，带粗描边的卡通感
 *   HEART      爱心      弹出后轻轻左右摇摆，慢一点落下，有高光
 *   PETAL      花瓣      樱花瓣形状，边飘边翻转（像真的花瓣在空中打转），下落很慢
 *   SNOWFLAKE  雪花      六角冰晶，缓慢旋转着飘落，左右轻晃
 *   NOTE       音符      ♪ 和 ♫ 两种，向上飘起，一边飘一边摆动
 *
 * 实现要点：
 *   · 粒子池预分配，环形复用，连续触发时旧粒子被自然覆盖，update / draw 里不产生任何对象
 *   · 所有图案的路径只在初始化时建一次，每颗粒子只做平移、旋转、缩放
 *   · 出生时先弹大再缩小，临近消失时平滑缩没，没有突然消失
 *   · 拖尾（trail）：每颗粒子身后补三个 alpha 递减的小圆点，位置按速度推算，不需要保存历史
 */
class BurstFx(private val dp: Float, capacity: Int = 64) {
    var enabled = true
    var shape = BurstShape.STAR              // 默认图案
    var trail = false                        // 是否带拖尾
    var outline = true                       // 星星、爱心、音符是否带描边（花瓣、雪花不描边）
    var outlineColor = 0xFF5A3420.toInt()    // 描边颜色，卡通风用深棕
    var sizeScale = 1f                       // 整体大小
    var gravityScale = 1f                    // 整体重力（音符向上飘的力度也按它缩放）
    /** 音符专用配色：0 默认、1 暖色、2 粉彩、3 霓虹。 */
    var notePalette = 0

    private companion object {
        const val STAR = 0; const val HEART = 1; const val PETAL = 2; const val SNOW = 3; const val NOTE = 4
    }

    private val cap = capacity
    private val x = FloatArray(cap); private val y = FloatArray(cap)
    private val vx = FloatArray(cap); private val vy = FloatArray(cap)
    private val rot = FloatArray(cap); private val spin = FloatArray(cap)
    private val life = FloatArray(cap); private val decay = FloatArray(cap)
    private val size = FloatArray(cap)
    private val ph = FloatArray(cap); private val phSpd = FloatArray(cap)       // 摆动 / 翻转的相位
    private val color = IntArray(cap)
    private val shp = IntArray(cap)
    private val variant = IntArray(cap)
    private var cursor = 0

    private val starCols = intArrayOf(0xFFFFC93C.toInt(), 0xFFFF8A5B.toInt(), 0xFFFF6B9A.toInt(), 0xFFFFFFFF.toInt())
    private val heartCols = intArrayOf(0xFFFF4D6D.toInt(), 0xFFFF7A93.toInt(), 0xFFFF9EB5.toInt(), 0xFFE63960.toInt())
    private val petalCols = intArrayOf(0xFFFFC2D4.toInt(), 0xFFFFA3BF.toInt(), 0xFFFFD6E3.toInt(), 0xFFFFB7CE.toInt())
    private val snowCols = intArrayOf(0xFFFFFFFF.toInt(), 0xFFD6EEFF.toInt(), 0xFFBFE3FF.toInt())
    private val notePalettes = arrayOf(
        intArrayOf(0xFF8E6CFF.toInt(), 0xFF4DA3FF.toInt(), 0xFF3DDBB0.toInt(), 0xFFFF7AA8.toInt()),
        intArrayOf(0xFFFF7043.toInt(), 0xFFFFB300.toInt(), 0xFFE91E63.toInt(), 0xFF8E24AA.toInt()),
        intArrayOf(0xFFFFB7C5.toInt(), 0xFFB8D8FF.toInt(), 0xFFC8E6C9.toInt(), 0xFFFFE0B2.toInt()),
        intArrayOf(0xFF00E5FF.toInt(), 0xFF76FF03.toInt(), 0xFFFF00E5.toInt(), 0xFFFFEA00.toInt())
    )

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val rf = RectF()

    // 所有图案都画在半径约为 1 的单位坐标里，只建一次
    private val starPath = Path().apply {
        for (k in 0 until 10) {
            val r = if (k % 2 == 0) 1f else 0.45f
            val a = (-90 + k * 36) * (PI / 180.0)
            val px = (cos(a) * r).toFloat(); val py = (sin(a) * r).toFloat()
            if (k == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }
    private val heartPath = Path().apply {
        moveTo(0f, 0.9f)
        cubicTo(-1.1f, 0.2f, -1.0f, -0.8f, -0.4f, -0.8f)
        cubicTo(-0.15f, -0.8f, 0f, -0.6f, 0f, -0.4f)
        cubicTo(0f, -0.6f, 0.15f, -0.8f, 0.4f, -0.8f)
        cubicTo(1.0f, -0.8f, 1.1f, 0.2f, 0f, 0.9f)
        close()
    }
    private val petalPath = Path().apply {                 // 樱花瓣：顶端有一道小缺口
        moveTo(0f, 0.95f)
        cubicTo(-0.55f, 0.75f, -0.95f, 0.1f, -0.78f, -0.5f)
        cubicTo(-0.68f, -0.85f, -0.3f, -1.0f, -0.12f, -0.78f)
        lineTo(0f, -0.62f)
        lineTo(0.12f, -0.78f)
        cubicTo(0.3f, -1.0f, 0.68f, -0.85f, 0.78f, -0.5f)
        cubicTo(0.95f, 0.1f, 0.55f, 0.75f, 0f, 0.95f)
        close()
    }
    private val snowPath = Path().apply {                  // 六角雪花：六条主枝，每条两层分叉
        for (k in 0 until 6) {
            val a = (k * 60) * (PI / 180.0)
            val ca = cos(a).toFloat(); val sa = sin(a).toFloat()
            moveTo(0f, 0f); lineTo(ca, sa)
            for (t in floatArrayOf(0.62f, 0.34f)) {
                val bx = ca * t; val by = sa * t
                val len = 0.34f * (1.1f - t)
                for (s in intArrayOf(-1, 1)) {
                    val ba = a + s * 0.85
                    moveTo(bx, by); lineTo(bx + cos(ba).toFloat() * len, by + sin(ba).toFloat() * len)
                }
            }
        }
    }
    private val note1Path = Path().apply {                 // ♪
        addOval(RectF(-0.68f, 0.32f, 0.08f, 0.88f), Path.Direction.CW)
        addRect(0.0f, -0.95f, 0.14f, 0.62f, Path.Direction.CW)
        moveTo(0.14f, -0.95f)
        cubicTo(0.6f, -0.7f, 0.75f, -0.35f, 0.5f, 0.0f)
        cubicTo(0.62f, -0.4f, 0.4f, -0.6f, 0.14f, -0.62f)
        close()
    }
    private val note2Path = Path().apply {                 // ♫
        addOval(RectF(-0.98f, 0.38f, -0.26f, 0.9f), Path.Direction.CW)
        addOval(RectF(0.0f, 0.22f, 0.72f, 0.74f), Path.Direction.CW)
        addRect(-0.3f, -0.8f, -0.16f, 0.66f, Path.Direction.CW)
        addRect(0.68f, -0.95f, 0.82f, 0.5f, Path.Direction.CW)
        moveTo(-0.3f, -0.8f); lineTo(0.82f, -0.95f); lineTo(0.82f, -0.62f); lineTo(-0.3f, -0.47f); close()
    }

    // ───────── 对外接口 ─────────

    /**
     * 在 (cx, cy) 迸出 count 颗粒子。
     * shapeOverride：这一次用哪种图案（默认用 shape）
     * centerDeg：迸出方向的中心角度（-90 = 正上方，0 = 向右，90 = 向下）
     * spreadDeg：扇形张开的角度，360 就是向四周
     * power：力度倍数
     */
    fun emit(cx: Float, cy: Float, count: Int = 7, shapeOverride: BurstShape = shape,
             centerDeg: Float = -90f, spreadDeg: Float = 120f, power: Float = 1f) {
        if (!enabled) return
        repeat(count) {
            val i = cursor
            cursor = (cursor + 1) % cap
            val sh = pick(shapeOverride)
            val a = Math.toRadians((centerDeg + (Random.nextDouble() - 0.5) * spreadDeg))
            val rnd = Random.nextFloat()
            val sp: Float
            when (sh) {
                STAR -> { sp = (180f + rnd * 260f) * dp * power; decay[i] = 1f / (0.45f + Random.nextFloat() * 0.35f); size[i] = (4f + Random.nextFloat() * 4f) * dp }
                HEART -> { sp = (150f + rnd * 220f) * dp * power; decay[i] = 1f / (0.65f + Random.nextFloat() * 0.4f); size[i] = (5f + Random.nextFloat() * 4f) * dp }
                PETAL -> { sp = (120f + rnd * 200f) * dp * power; decay[i] = 1f / (1.0f + Random.nextFloat() * 0.6f); size[i] = (5f + Random.nextFloat() * 3f) * dp }
                SNOW -> { sp = (90f + rnd * 160f) * dp * power; decay[i] = 1f / (1.2f + Random.nextFloat() * 0.8f); size[i] = (4.5f + Random.nextFloat() * 3.5f) * dp }
                else -> { sp = (110f + rnd * 170f) * dp * power; decay[i] = 1f / (0.9f + Random.nextFloat() * 0.5f); size[i] = (6f + Random.nextFloat() * 4f) * dp }
            }
            size[i] *= sizeScale
            x[i] = cx + (Random.nextFloat() - 0.5f) * 20f * dp
            y[i] = cy
            vx[i] = (cos(a) * sp).toFloat(); vy[i] = (sin(a) * sp).toFloat()
            rot[i] = Random.nextFloat() * 360f
            spin[i] = if (sh == SNOW) (Random.nextFloat() - 0.5f) * 120f else (Random.nextFloat() - 0.5f) * 540f
            ph[i] = Random.nextFloat() * 6.28f
            phSpd[i] = if (sh == PETAL) 3f + Random.nextFloat() * 3f else 2f + Random.nextFloat() * 2f
            shp[i] = sh
            variant[i] = Random.nextInt(2)
            color[i] = when (sh) {
                STAR -> starCols[Random.nextInt(starCols.size)]
                HEART -> heartCols[Random.nextInt(heartCols.size)]
                PETAL -> petalCols[Random.nextInt(petalCols.size)]
                SNOW -> snowCols[Random.nextInt(snowCols.size)]
                else -> notePalettes[notePalette.coerceIn(0, notePalettes.lastIndex)][Random.nextInt(4)]
            }
            life[i] = 1f
        }
    }

    /** 每帧调用，返回是否还有粒子在动（决定要不要继续刷新） */
    fun update(dt0: Float): Boolean {
        val dt = min(max(dt0, 0f), 0.05f)
        var alive = false
        for (i in 0 until cap) {
            if (life[i] <= 0f) continue
            ph[i] += phSpd[i] * dt
            when (shp[i]) {
                STAR -> {
                    vy[i] += 900f * dp * gravityScale * dt
                    vx[i] *= (1f - 1.5f * dt); vy[i] *= (1f - 0.9f * dt)
                }
                HEART -> {
                    vy[i] += 700f * dp * gravityScale * dt
                    vx[i] *= (1f - 1.6f * dt); vy[i] *= (1f - 1.0f * dt)
                    vx[i] += sin(ph[i]) * 40f * dp * dt
                }
                PETAL -> {                                             // 空气阻力大，慢慢飘，边飘边左右摆
                    vy[i] += 260f * dp * gravityScale * dt
                    vx[i] *= (1f - 2.4f * dt); vy[i] *= (1f - 1.6f * dt)
                    vx[i] += sin(ph[i]) * 90f * dp * dt
                }
                SNOW -> {
                    vy[i] += 150f * dp * gravityScale * dt
                    vx[i] *= (1f - 1.8f * dt); vy[i] *= (1f - 1.2f * dt)
                    vx[i] += sin(ph[i]) * 60f * dp * dt
                }
                else -> {                                              // 音符向上飘
                    vy[i] -= 120f * dp * gravityScale * dt
                    vx[i] *= (1f - 1.6f * dt); vy[i] *= (1f - 1.2f * dt)
                    vx[i] += sin(ph[i]) * 80f * dp * dt
                }
            }
            x[i] += vx[i] * dt; y[i] += vy[i] * dt
            rot[i] += spin[i] * dt
            life[i] -= decay[i] * dt
            if (life[i] > 0f) alive = true
        }
        return alive
    }

    /** 画所有粒子。画在你想要的任意层 */
    fun draw(c: Canvas) {
        if (!enabled) return
        for (i in 0 until cap) {
            val l = life[i]
            if (l <= 0f) continue
            val pop = if (l > 0.85f) 1f - (l - 0.85f) / 0.15f else 1f         // 出生时从小弹大
            val s = size[i] * pop * min(1f, l * 3f)                              // 临近消失时平滑缩没
            if (s < 0.5f) continue
            val a = (255 * min(1f, l * 2.5f)).toInt()
            val sh = shp[i]

            if (trail) {                                                         // 拖尾：身后三个 alpha 递减的小圆点
                for (k in 1..3) {
                    fillP.color = withAlpha(color[i], (a * (0.34f - 0.09f * k)).toInt())
                    c.drawCircle(x[i] - vx[i] * 0.018f * k, y[i] - vy[i] * 0.018f * k, s * (0.36f - 0.07f * k), fillP)
                }
            }

            var angle = rot[i]
            var sx = 1f
            when (sh) {
                HEART -> angle = 14f * sin(ph[i] * 0.8f)
                PETAL -> sx = max(0.18f, abs(cos(ph[i] * 1.3f)))                 // 花瓣翻转
                NOTE -> angle = 18f * sin(ph[i])
            }
            c.save()
            c.translate(x[i], y[i]); c.rotate(angle); c.scale(s * sx, s)
            val doOutline = outline && (sh == STAR || sh == HEART || sh == NOTE)
            when (sh) {
                STAR -> shapeFill(c, starPath, color[i], a, doOutline)
                HEART -> {
                    shapeFill(c, heartPath, color[i], a, doOutline)
                    rf.set(-0.62f, -0.62f, -0.18f, -0.32f)                       // 高光
                    fillP.color = withAlpha(0xFFFFFFFF.toInt(), (a * 0.6f).toInt()); c.drawOval(rf, fillP)
                }
                PETAL -> {
                    shapeFill(c, petalPath, color[i], a, false)
                    strokeP.color = withAlpha(0xFFE58AA6.toInt(), (a * 0.45f).toInt()); strokeP.strokeWidth = 0.07f
                    c.drawLine(0f, 0.8f, 0f, -0.35f, strokeP)                    // 中脉
                }
                SNOW -> {
                    strokeP.color = withAlpha(color[i], a); strokeP.strokeWidth = 0.14f
                    c.drawPath(snowPath, strokeP)
                }
                else -> shapeFill(c, if (variant[i] == 0) note1Path else note2Path, color[i], a, doOutline)
            }
            c.restore()
        }
    }

    fun clear() { for (i in 0 until cap) life[i] = 0f }

    // ───────── 内部 ─────────
    private fun pick(s: BurstShape): Int = when (s) {
        BurstShape.STAR -> STAR
        BurstShape.HEART -> HEART
        BurstShape.PETAL -> PETAL
        BurstShape.SNOWFLAKE -> SNOW
        BurstShape.NOTE -> NOTE
        BurstShape.MIX -> Random.nextInt(5)
    }

    private fun withAlpha(col: Int, a: Int): Int {
        val al = ((col ushr 24) * a) / 255
        return (al shl 24) or (col and 0x00FFFFFF)
    }

    private fun shapeFill(c: Canvas, p: Path, col: Int, a: Int, withOutline: Boolean) {
        fillP.color = withAlpha(col, a)
        c.drawPath(p, fillP)
        if (withOutline) {
            strokeP.color = withAlpha(outlineColor, a); strokeP.strokeWidth = 0.16f
            c.drawPath(p, strokeP)
        }
    }
}

/* ═════════════ 使用 ═════════════

private val burst = BurstFx(dp, capacity = 64)

// 触发：任何时候想迸出一撮就调用，比如松手、点击、中奖、点赞
burst.emit(x, y)                                         // 默认星星，向上扇形迸出 7 颗
burst.emit(x, y, count = 6, shapeOverride = BurstShape.HEART)
burst.emit(x, y, count = 10, shapeOverride = BurstShape.SNOWFLAKE, centerDeg = -90f, spreadDeg = 360f)
burst.emit(x, y, count = 8, shapeOverride = BurstShape.MIX)          // 五种混着来

// 每帧：onDraw 里
val alive = burst.update(dt)          // dt 单位秒
burst.draw(canvas)                    // 画在想要的层，通常在最上面
if (alive) postInvalidateOnAnimation()

// 可调
burst.trail = true                    // 带拖尾
burst.outline = false                 // 星星、爱心、音符不描边（更柔和）
burst.sizeScale = 1.3f                // 整体放大
burst.gravityScale = 0.6f             // 更轻，飘得更久
burst.shape = BurstShape.PETAL        // 之后 emit 不带 shapeOverride 时的默认图案

// 搭配建议
//   STAR   按键松手、成功提示          HEART  点赞、收藏、情侣主题
//   PETAL  春天、樱花主题             SNOWFLAKE  冬天、圣诞主题
//   NOTE   输入法里的语音、音乐相关功能
// 连打时建议 count 取 3 ~ 5，或只在空格、回车上触发，避免满屏粒子影响输入。

══════════════════════════════════════════ */
