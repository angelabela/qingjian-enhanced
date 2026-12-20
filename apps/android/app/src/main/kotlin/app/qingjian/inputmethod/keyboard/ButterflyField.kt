package app.qingjian.inputmethod.keyboard

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import kotlin.math.*
import kotlin.random.Random

/**
 * 白天蝴蝶层：少量蝴蝶在键盘范围内游飞，偶尔落在第一排按键休息，
 * 用户触摸靠近时惊飞。翅膀按种类预渲染，逐帧只做位图变换。
 */
internal class ButterflyField(
    private val dp: Float,
    private val count: Int = 4,
) {
    var enabled = true
    var active = true
    val area = RectF()
    var sizeDp = 19f
    var restMin = 4f
    var restMax = 9f
    var restYFrac = 0.34f
    var alphaMul = 1f

    private companion object {
        const val FLY = 0
        const val APPROACH = 1
        const val LAND = 2
        const val REST = 3
        const val TAKEOFF = 4
        const val PI_F = 3.1415927f
        const val TWO_PI = 6.2831855f
        val SIDES = intArrayOf(-1, 1)
    }

    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val heading = FloatArray(count)
    private val flap = FloatArray(count)
    private val wander = FloatArray(count)
    private val seed = FloatArray(count)
    private val scale = FloatArray(count)
    private val fade = FloatArray(count)
    private val timer = FloatArray(count)
    private val restTimer = FloatArray(count)
    private val restHead = FloatArray(count)
    private val restK = FloatArray(count)
    private val restKT = FloatArray(count)
    private val retarget = FloatArray(count)
    private val flutter = FloatArray(count)
    private val flutterCd = FloatArray(count)
    private val landCd = FloatArray(count)
    private val shadowA = FloatArray(count)
    private val speed = FloatArray(count)
    private val flapBase = FloatArray(count)
    private val jitter = FloatArray(count)
    private val curK = FloatArray(count)
    private val state = IntArray(count)
    private val kind = IntArray(count)
    private val spot = IntArray(count) { -1 }
    private val fl = IntArray(count) { -1 } // 花朵停歇点

    private var keys: List<RectF> = emptyList()
    private var topRow = IntArray(0)
    private var spotOwner = IntArray(0)
    private var clock = 0f
    private var lastTouch = -10f
    private var mix = 0f
    private var inited = false
    var plants: PlantField? = null // 与花园植物共享花朵互动

    private data class Spec(
        val base0: Int, val base1: Int, val border: Int, val borderW: Float,
        val vein: Int, val veinW: Float, val spot: Int, val patch: Int,
        val tail: Boolean, val tip: Int, val outline: Int,
    )
    private data class Art(val fore: Bitmap, val hind: Bitmap)

    private val specs = listOf(
        Spec(0xFFFFB347.toInt(), 0xFFE55F18.toInt(), 0xFF1E140E.toInt(), 8f,
            0xFF1E140E.toInt(), 2.4f, 0xFFFFF5E6.toInt(), 0, false, 0, 0xFF1E140E.toInt()),
        Spec(0xFF8FDBFF.toInt(), 0xFF2457E6.toInt(), 0xFF14213D.toInt(), 6.5f,
            0x8014213D.toInt(), 1.6f, 0xFFEAF6FF.toInt(), 0, false, 0, 0xFF14213D.toInt()),
        Spec(0xFFFFF39A.toInt(), 0xFFF5C400.toInt(), 0xFF1B1410.toInt(), 8f,
            0xFF1B1410.toInt(), 3.2f, 0xFFFFE680.toInt(), 0xFF4F9BFF.toInt(), true, 0, 0xFF1B1410.toInt()),
        Spec(0xFFFFFFFF.toInt(), 0xFFFFD0E0.toInt(), 0, 0f,
            0x66A07C8C.toInt(), 1.6f, 0, 0, false, 0xFF6F5B66.toInt(), 0x66806A76.toInt()),
    )

    private val render = 0.4f * dp
    private val bmpW = (120f * render).toInt().coerceAtLeast(2) + 2
    private val bmpH = (220f * render).toInt().coerceAtLeast(2) + 2
    private var arts: List<Art>? = null
    private var artFailed = false

    private fun ensureArts(): Boolean {
        if (arts != null) return true
        if (artFailed) return false
        val created = ArrayList<Art>(specs.size)
        return try {
            for (spec in specs) created.add(Art(renderWing(spec, true), renderWing(spec, false)))
            arts = created
            true
        } catch (_: OutOfMemoryError) {
            for (art in created) {
                if (!art.fore.isRecycled) art.fore.recycle()
                if (!art.hind.isRecycled) art.hind.recycle()
            }
            artFailed = true
            false
        } catch (_: RuntimeException) {
            for (art in created) {
                if (!art.fore.isRecycled) art.fore.recycle()
                if (!art.hind.isRecycled) art.hind.recycle()
            }
            artFailed = true
            false
        }
    }
    private val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B1A12.toInt() }
    private val thoraxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A2E20.toInt() }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF080604.toInt() }
    private val glintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.3f * dp
        color = 0xFF6B4A38.toInt()
    }
    private val antennaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * dp
        strokeCap = Paint.Cap.ROUND
        color = 0xFF2B1A12.toInt()
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val dst = RectF()
    private val wingDst = RectF(0f, -110f, bmpW / render, -110f + bmpH / render)
    private val antennaPath = Path()
    private val bodyPath = Path().apply {
        moveTo(-5f, -7f)
        cubicTo(-7f, 14f, -5f, 43f, 0f, 62f)
        cubicTo(5f, 43f, 7f, 14f, 5f, -7f)
        close()
    }
    private val thoraxRect = RectF(-8f, -37f, 8f, -4f)
    private val foreVeins = floatArrayOf(102f,-82f,108f,-60f,98f,-36f,80f,-16f,52f,-8f)
    private val hindVeins = floatArrayOf(82f,10f,86f,32f,70f,56f,48f,66f,24f,60f,8f,40f)
    private val foreDots = floatArrayOf(94f,-76f,3.4f,102f,-58f,3.1f,95f,-38f,2.9f,80f,-22f,2.6f)
    private val hindDots = floatArrayOf(78f,14f,3f,79f,34f,3f,67f,53f,3f,50f,61f,2.6f)

    private fun foreWingPath() = Path().apply {
        moveTo(0f, -26f)
        cubicTo(26f, -64f, 76f, -100f, 108f, -86f)
        cubicTo(114f, -58f, 100f, -26f, 74f, -12f)
        cubicTo(48f, -2f, 16f, -4f, 0f, -10f)
        close()
    }

    private fun hindWingPath(tail: Boolean) = Path().apply {
        moveTo(0f, -12f)
        cubicTo(36f, -26f, 80f, -16f, 86f, 12f)
        cubicTo(92f, 38f, 72f, 64f, 48f, 68f)
        if (tail) {
            quadTo(54f, 88f, 46f, 106f)
            quadTo(34f, 90f, 30f, 74f)
        }
        cubicTo(14f, 70f, 2f, 46f, 0f, 22f)
        close()
    }

    private fun renderWing(spec: Spec, fore: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(render, render)
        canvas.translate(0f, 110f)
        val path = if (fore) foreWingPath() else hindWingPath(spec.tail)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val ry = if (fore) -22f else -4f
        p.shader = RadialGradient(0f, ry, 135f, spec.base0, spec.base1, Shader.TileMode.CLAMP)
        canvas.drawPath(path, p)
        p.shader = null
        canvas.save()
        canvas.clipPath(path)
        if (fore && spec.tip != 0) {
            p.shader = RadialGradient(108f, -88f, 58f, spec.tip, spec.tip and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, -110f, 120f, 110f, p)
            p.shader = null
        }
        if (!fore && spec.patch != 0) {
            p.shader = RadialGradient(60f, 44f, 30f, spec.patch, spec.patch and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawCircle(60f, 44f, 30f, p)
            p.shader = null
        }
        p.shader = RadialGradient(26f, if (fore) -40f else 14f, 62f,
            0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, -110f, 120f, 110f, p)
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = spec.vein
        p.strokeWidth = spec.veinW
        val targets = if (fore) foreVeins else hindVeins
        val veinPath = Path()
        var n = 0
        while (n < targets.size) {
            val tx = targets[n]
            val ty = targets[n + 1]
            veinPath.rewind()
            veinPath.moveTo(0f, ry)
            veinPath.quadTo(tx * 0.5f, (ry + ty) * 0.5f - 7f, tx, ty)
            canvas.drawPath(veinPath, p)
            n += 2
        }
        if (spec.borderW > 0f) {
            p.color = spec.border
            p.strokeWidth = spec.borderW * 2f
            canvas.drawPath(path, p)
        }
        if (spec.spot != 0) {
            p.style = Paint.Style.FILL
            p.color = spec.spot
            val dots = if (fore) foreDots else hindDots
            var i = 0
            while (i < dots.size) {
                canvas.drawCircle(dots[i], dots[i + 1], dots[i + 2], p)
                i += 3
            }
        }
        canvas.restore()
        p.style = Paint.Style.STROKE
        p.color = spec.outline
        p.strokeWidth = 1.8f
        canvas.drawPath(path, p)
        p.shader = null
        return bitmap
    }

    fun setKeys(list: List<RectF>) {
        keys = list
        topRow = if (list.isEmpty()) IntArray(0) else {
            val minTop = list.minOf { it.top }
            list.indices.filter { abs(list[it].top - minTop) < list[it].height() * 0.4f }.toIntArray()
        }
        spotOwner = IntArray(topRow.size) { -1 }
        for (i in 0 until count) {
            if (state[i] in APPROACH..REST) { releaseSpot(i); releaseFlower(i); state[i] = FLY }
            spot[i] = -1
        }
    }

    fun onDown(px: Float, py: Float) {
        if (!enabled) return
        lastTouch = clock
        val radius = 84f * dp
        for (i in 0 until count) {
            val distance = hypot(x[i] - px, y[i] - py)
            when (state[i]) {
                REST, LAND, APPROACH -> {
                    val keyIndex = spot[i]
                    val onOccupiedKey = keyIndex in topRow.indices && keys[topRow[keyIndex]].contains(px, py)
                    if (distance < radius || onOccupiedKey) takeoff(i, px, py, true)
                }
                FLY -> if (distance < 56f * dp) {
                    val angle = atan2(y[i] - py, x[i] - px)
                    vx[i] += cos(angle) * 70f * dp
                    vy[i] += sin(angle) * 70f * dp
                    wander[i] = angle
                }
            }
        }
    }

    private fun spawn(i: Int) {
        if (area.isEmpty) return
        x[i] = area.left + Random.nextFloat() * area.width()
        y[i] = area.top + Random.nextFloat() * area.height()
        vx[i] = 0f
        vy[i] = 0f
        heading[i] = Random.nextFloat() * TWO_PI - PI_F
        flap[i] = Random.nextFloat() * TWO_PI
        wander[i] = Random.nextFloat() * TWO_PI
        seed[i] = Random.nextFloat() * TWO_PI
        scale[i] = 0.88f + Random.nextFloat() * 0.22f
        fade[i] = 0f
        speed[i] = (30f + Random.nextFloat() * 14f) * dp
        flapBase[i] = 16f + Random.nextFloat() * 6f
        landCd[i] = 1.5f + Random.nextFloat() * 3f
        kind[i] = i % specs.size
        state[i] = FLY
        spot[i] = -1
        fl[i] = -1
    }

    private fun releaseFlower(i: Int) {
        if (fl[i] >= 0) { plants?.occupy(fl[i], false); fl[i] = -1 }
    }

    /** 有可以停的地方：一个按键，或者一朵还开着的花 */
    private fun hasSpot(i: Int): Boolean =
        spot[i] in topRow.indices || (fl[i] >= 0 && (plants?.flowerOpen(fl[i]) ?: 0f) > 0.25f)

    private fun spotX(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerX(fl[i]) ?: x[i]) + jitter[i] * 6f * dp       // 停在花心附近，花被风吹动时跟着动
        val r = keys[topRow[spot[i]]]
        return r.centerX() + jitter[i] * r.width()
    }

    private fun spotY(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerY(fl[i]) ?: y[i]) - 1.5f * dp
        val r = keys[topRow[spot[i]]]
        return r.top + r.height() * restYFrac
    }

    /** 先看有没有开着的、没人停的花：有就去花上（蝴蝶更爱花），没有再找按键 */
    private fun tryLandOnFlower(i: Int): Boolean {
        val p = plants ?: return false
        if (Random.nextFloat() > 0.7f) return false
        var best = -1
        var bd = Float.MAX_VALUE
        for (j in 0 until p.flowerCount()) {
            if (p.flowerOpen(j) < 0.6f || !p.flowerFree(j)) continue
            val d = hypot(p.flowerX(j) - x[i], p.flowerY(j) - y[i]) + Random.nextFloat() * 100f * dp
            if (d < bd) { bd = d; best = j }
        }
        if (best < 0) return false
        fl[i] = best
        p.occupy(best, true)
        spot[i] = -1
        jitter[i] = (Random.nextFloat() - 0.5f) * 0.6f
        restHead[i] = (Random.nextFloat() - 0.5f) * 0.9f
        state[i] = APPROACH
        timer[i] = 0f
        return true
    }


    private fun spotX(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerX(fl[i]) ?: x[i]) + jitter[i] * 6f * dp
        val rect = keys[topRow[spot[i]]]
        return rect.centerX() + jitter[i] * rect.width()
    }

    private fun spotY(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerY(fl[i]) ?: y[i]) - 1.5f * dp
        val rect = keys[topRow[spot[i]]]
        return rect.top + rect.height() * restYFrac
    }

    private fun tryLand(i: Int) {
        if (tryLandOnFlower(i)) return
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (j in topRow.indices) {
            if (spotOwner[j] != -1) continue
            val rect = keys[topRow[j]]
            val distance = hypot(rect.centerX() - x[i], rect.centerY() - y[i]) + Random.nextFloat() * 120f * dp
            if (distance < bestDistance) {
                bestDistance = distance
                best = j
            }
        }
        if (best < 0) {
            landCd[i] = 2f
            return
        }
        spotOwner[best] = i
        spot[i] = best
        jitter[i] = (Random.nextFloat() - 0.5f) * 0.3f
        restHead[i] = (Random.nextFloat() - 0.5f) * 0.9f
        state[i] = APPROACH
        timer[i] = 0f
    }

    private fun releaseSpot(i: Int) {
        val index = spot[i]
        if (index in spotOwner.indices && spotOwner[index] == i) spotOwner[index] = -1
        spot[i] = -1
    }

    private fun takeoff(i: Int, fromX: Float, fromY: Float, scared: Boolean) {
        releaseSpot(i)
        releaseFlower(i)
        val angle = if (scared) atan2(y[i] - fromY, x[i] - fromX) + (Random.nextFloat() - 0.5f)
        else -1.5708f + (Random.nextFloat() - 0.5f) * 1.6f
        val takeoffSpeed = 85f * dp
        vx[i] = cos(angle) * takeoffSpeed
        vy[i] = sin(angle) * takeoffSpeed - 45f * dp
        state[i] = TAKEOFF
        timer[i] = 0f
    }

    private fun wrap(angle: Float): Float {
        var value = angle
        while (value > PI_F) value -= TWO_PI
        while (value < -PI_F) value += TWO_PI
        return value
    }

    private fun turnTo(i: Int, target: Float, rate: Float, dt: Float) {
        heading[i] += wrap(target - heading[i]) * min(1f, rate * dt)
    }

    fun update(dtInput: Float): Boolean {
        if (!enabled || area.isEmpty || keys.isEmpty()) return false
        val dt = dtInput.coerceIn(0f, 0.032f)
        clock += dt
        mix = (mix + (if (active) dt else -dt) / 0.7f).coerceIn(0f, 1f)
        if (!inited) {
            for (i in 0 until count) spawn(i)
            inited = true
        }
        if (!active && mix <= 0f) {
            for (i in 0 until count) {
                if (state[i] in APPROACH..REST) {
                    releaseSpot(i)
                    state[i] = FLY
                }
            }
            return false
        }
        var moving = mix > 0f && mix < 1f
        for (i in 0 until count) {
            fade[i] = min(1f, fade[i] + dt * 1.2f)
            val currentState = state[i]
            if (currentState != LAND && currentState != REST) shadowA[i] = max(0f, shadowA[i] - 3f * dt)
            when (currentState) {
                FLY -> flyStep(i, dt)
                APPROACH -> approachStep(i, dt)
                LAND -> landStep(i, dt)
                REST -> restStep(i, dt)
                TAKEOFF -> takeoffStep(i, dt)
            }
            if (currentState == FLY || currentState == APPROACH || currentState == TAKEOFF) {
                x[i] += vx[i] * dt
                y[i] += vy[i] * dt
                if (hypot(vx[i], vy[i]) > 6f * dp) turnTo(i, atan2(vy[i], vx[i]) + 1.5708f, 6f, dt)
                moving = true
            } else {
                turnTo(i, restHead[i], 5f, dt)
                if (currentState == LAND || currentState == REST) moving = true
            }
        }
        return moving
    }

    private fun flyStep(i: Int, dt: Float) {
        wander[i] += (Random.nextFloat() - 0.5f) * 4.5f * dt
        val margin = 20f * dp
        if (x[i] < area.left + margin) wander[i] = Random.nextFloat() - 0.5f
        if (x[i] > area.right - margin) wander[i] = PI_F + Random.nextFloat() - 0.5f
        if (y[i] < area.top + margin) wander[i] = 1.5708f + Random.nextFloat() - 0.5f
        if (y[i] > area.bottom - margin) wander[i] = -1.5708f + Random.nextFloat() - 0.5f
        val targetVx = cos(wander[i]) * speed[i]
        val targetVy = sin(wander[i]) * speed[i] * 0.75f
        vx[i] += (targetVx - vx[i]) * min(1f, 1.5f * dt)
        vy[i] += (targetVy - vy[i]) * min(1f, 1.5f * dt)
        val rate = flapBase[i] * (0.45f + 0.55f * (0.5f + 0.5f * sin(clock * 1.3f + seed[i])))
        flap[i] += rate * dt
        landCd[i] -= dt
        if (active && landCd[i] <= 0f && fade[i] > 0.9f && clock - lastTouch > 1.4f &&
            Random.nextFloat() < 0.5f * dt
        ) tryLand(i)
    }

    private fun approachStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }

        val dx = spotX(i) - x[i]
        val dy = spotY(i) - y[i]
        val distance = hypot(dx, dy).coerceAtLeast(0.001f)
        if (distance < 12f * dp) {
            state[i] = LAND
            timer[i] = 0f
            return
        }
        val velocity = min(speed[i] * 1.3f, 14f * dp + distance * 2.2f)
        val nx = dx / distance
        val ny = dy / distance
        val sway = sin(clock * 4.2f + seed[i]) * 26f * dp * min(1f, distance / (90f * dp))
        vx[i] += ((nx * velocity - ny * sway) - vx[i]) * min(1f, 4f * dt)
        vy[i] += ((ny * velocity + nx * sway) - vy[i]) * min(1f, 4f * dt)
        flap[i] += flapBase[i] * 0.75f * dt
    }

    private fun landStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }

        timer[i] += dt
        val progress = min(1f, timer[i] / 0.7f)
        val k = min(1f, 7f * dt)
        x[i] += (spotX(i) - x[i]) * k
        y[i] += (spotY(i) - y[i]) * k
        vx[i] = 0f
        vy[i] = 0f
        shadowA[i] = progress
        flap[i] += (12f * (1f - progress) + 2f * progress) * dt
        if (timer[i] >= 0.7f) {
            state[i] = REST
            timer[i] = 0f
            restTimer[i] = restMin + Random.nextFloat() * (restMax - restMin)
            restK[i] = 0.9f
            restKT[i] = 0.3f
            retarget[i] = 1.2f
            flutter[i] = 0f
            flutterCd[i] = 2f + Random.nextFloat() * 3f
        }
    }

    private fun restStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }

        x[i] = spotX(i)
        y[i] = spotY(i)
        vx[i] = 0f
        vy[i] = 0f
        shadowA[i] = 1f
        timer[i] += dt
        if (fl[i] >= 0 && Random.nextFloat() < 0.35f * dt) plants?.nudge(fl[i], (if (Random.nextBoolean()) 1f else -1f) * 0.08f)
        retarget[i] -= dt
        if (retarget[i] <= 0f) {
            if (restKT[i] < 0.5f) {
                restKT[i] = 0.8f
                retarget[i] = 1f + Random.nextFloat() * 1.2f
            } else {
                restKT[i] = 0.28f + Random.nextFloat() * 0.06f
                retarget[i] = 2.2f + Random.nextFloat() * 2.5f
            }
        }
        restK[i] += (restKT[i] - restK[i]) * min(1f, 2.2f * dt)
        flutterCd[i] -= dt
        if (flutterCd[i] <= 0f) {
            flutter[i] = 0.35f
            flutterCd[i] = 2.5f + Random.nextFloat() * 3.5f
        }
        if (flutter[i] > 0f) flutter[i] -= dt
        curK[i] = if (flutter[i] > 0f) 0.55f + 0.4f * sin(clock * 38f)
        else restK[i] + 0.03f * sin(clock * 2f + seed[i])
        if (timer[i] >= restTimer[i]) takeoff(i, 0f, 0f, false)
    }

    private fun takeoffStep(i: Int, dt: Float) {
        timer[i] += dt
        vx[i] *= (1f - 1.2f * dt).coerceAtLeast(0f)
        vy[i] *= (1f - 1.2f * dt).coerceAtLeast(0f)
        flap[i] += (30f - 12f * min(1f, timer[i] / 0.6f)) * dt
        if (timer[i] >= 0.6f) {
            state[i] = FLY
            wander[i] = atan2(vy[i], vx[i])
            landCd[i] = 5f + Random.nextFloat() * 6f
        }
    }

    private fun wingOpen(i: Int, hind: Boolean): Float {
        val phase = flap[i] - if (hind) 0.55f else 0f
        val s = 0.5f + 0.5f * cos(phase)
        val flapValue = 0.14f + 0.86f * (s * s * (3f - 2f * s))
        return when (state[i]) {
            REST -> curK[i].coerceIn(0.1f, 1f)
            LAND -> {
                val e = min(1f, timer[i] / 0.7f)
                flapValue * (1f - e) + 0.9f * e
            }
            else -> flapValue
        }
    }

    fun draw(canvas: Canvas) {
        if (!enabled || !inited || mix <= 0.01f || !ensureArts()) return
        for (pass in 0..1) {
            for (i in 0 until count) {
                val resting = state[i] == LAND || state[i] == REST
                if ((pass == 0) == resting) drawOne(canvas, i)
            }
        }
    }

    private fun drawOne(canvas: Canvas, i: Int) {
        val opacity = fade[i] * mix * alphaMul
        if (opacity <= 0.01f) return
        val artSet = arts ?: return
        val alpha = (255f * opacity).toInt().coerceIn(0, 255)
        val unit = sizeDp * dp * scale[i] / 100f
        val foreOpen = wingOpen(i, false)
        val hindOpen = wingOpen(i, true)
        val flying = state[i] != LAND && state[i] != REST
        val bob = if (flying) sin(flap[i]) * 1.6f * dp else 0f

        if (shadowA[i] > 0.02f) {
            shadowPaint.alpha = (0x38 * shadowA[i] * opacity).toInt().coerceIn(0, 255)
            val shadowWidth = 95f * unit * (0.25f + 0.75f * foreOpen)
            dst.set(
                x[i] - shadowWidth + 2f * dp,
                y[i] - 12f * unit + 4f * dp,
                x[i] + shadowWidth + 2f * dp,
                y[i] + 52f * unit + 4f * dp
            )
            canvas.drawOval(dst, shadowPaint)
        }

        canvas.save()
        canvas.translate(x[i], y[i] + bob)
        canvas.rotate(Math.toDegrees(heading[i].toDouble()).toFloat())
        canvas.scale(unit, unit)

        val art = artSet[kind[i]]
        wingPaint.alpha = alpha

        // 后翅在下层，左右独立镜像开合。
        for (side in SIDES) {
            canvas.save()
            canvas.scale(side * hindOpen, 0.9f + 0.1f * hindOpen)
            canvas.drawBitmap(art.hind, null, wingDst, wingPaint)
            canvas.restore()
        }

        // 前翅在上层，后翅相位略微滞后。
        for (side in SIDES) {
            canvas.save()
            canvas.scale(side * foreOpen, 0.9f + 0.1f * foreOpen)
            canvas.drawBitmap(art.fore, null, wingDst, wingPaint)
            canvas.restore()
        }

        drawBody(canvas, i, alpha)
        canvas.restore()
    }

    /** 躯干与触角：头朝上，胸部位于原点上方。 */
    private fun drawBody(canvas: Canvas, i: Int, alpha: Int) {
        bodyPaint.alpha = alpha
        thoraxPaint.alpha = alpha
        eyePaint.alpha = alpha
        antennaPaint.alpha = alpha
        segmentPaint.alpha = (alpha * 0.6f).toInt()
        glintPaint.alpha = alpha

        val sway = sin(clock * 2.6f + seed[i]) * 2.4f +
            (if (state[i] == REST) sin(clock * 0.9f + seed[i] * 2f) * 3.5f else 0f)

        for (side in SIDES) {
            antennaPath.rewind()
            antennaPath.moveTo(side * 2.6f, -46f)
            antennaPath.quadTo(side * 9f + sway * 0.4f, -76f, side * 22f + sway, -98f)
            canvas.drawPath(antennaPath, antennaPaint)
            canvas.drawCircle(side * 22f + sway, -98f, 2.8f, bodyPaint)
        }

        canvas.drawPath(bodyPath, bodyPaint)
        var yLine = 6f
        while (yLine < 60f) {
            canvas.drawLine(-5f, yLine, 5f, yLine, segmentPaint)
            yLine += 8f
        }
        canvas.drawOval(thoraxRect, thoraxPaint)
        canvas.drawCircle(0f, -43f, 6.6f, bodyPaint)
        for (side in SIDES) {
            canvas.drawCircle(side * 3.6f, -45f, 2.2f, eyePaint)
            canvas.drawCircle(side * 3.1f, -46f, 0.8f, glintPaint)
        }
    }

    /** 仅在该键盘效果对象永久销毁时调用；可重复调用。 */
    fun release() {
        enabled = false
        arts?.forEach { art ->
            if (!art.fore.isRecycled) art.fore.recycle()
            if (!art.hind.isRecycled) art.hind.recycle()
        }
        arts = null
        artFailed = true
    }

    fun clear() {
        inited = false
        clock = 0f
        lastTouch = -10f
        mix = 0f
        for (i in 0 until count) {
            state[i] = FLY
            spot[i] = -1
            fl[i] = -1
            fade[i] = 0f
            shadowA[i] = 0f
        }
        spotOwner.fill(-1)
    }
}
