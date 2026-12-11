package app.qingjian.inputmethod.keyboard

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.*
import kotlin.random.Random
import java.util.Calendar

internal enum class SkinMode {
    AUTO, DAY, NIGHT;
    companion object { fun of(value: String?): SkinMode = entries.firstOrNull { it.name == value } ?: AUTO }
}

internal object DayPhase {
    fun resolve(mode: SkinMode, now: Calendar = Calendar.getInstance()): FireflyKeyboard.Skin = when (mode) {
        SkinMode.DAY -> FireflyKeyboard.Skin.DAY
        SkinMode.NIGHT -> FireflyKeyboard.Skin.NIGHT
        SkinMode.AUTO -> if (now.get(Calendar.HOUR_OF_DAY) in 6 until 18)
            FireflyKeyboard.Skin.DAY else FireflyKeyboard.Skin.NIGHT
    }
}

/**
 * 独立的萤火虫键盘效果。只读取键矩形和按键按下/抬起事件；
 * 粒子、队列、光晕位图及按键亮度数组均预分配，绘制期间不创建对象。
 */
internal class FireflyKeyboard(
    private val dp: Float,
    private val capacity: Int = 30,
    private val baseCount: Int = 14,
) {
    enum class Skin { NIGHT, DAY }

    var enabled = false
    var skin = Skin.NIGHT
        private set
    private var pendingSkin: Skin? = null
    private var skinFade = 1f
    private val heading = FloatArray(capacity)
    private val flap = FloatArray(capacity)
    private val bflyColor = IntArray(capacity)
    private val dayColors = intArrayOf(
        0xFFFF8A5B.toInt(), 0xFFFFC93C.toInt(), 0xFFFF6B9A.toInt(),
        0xFF6BB8FF.toInt(), 0xFFB38CFF.toInt(), 0xFFFFFFFF.toInt(),
    )
    fun setSkin(s: Skin) { pendingSkin = if (s != skin) s else null }
    private val absorbDur get() = if (skin == Skin.DAY) 0.7f else 0.28f
    private val absorbFade get() = if (skin == Skin.DAY) 0.25f else 0.28f
    val area = RectF()
    var attractRadius = 220f * dp
    var baseSpeed = 38f * dp
    var attractSpeed = 420f * dp
    var avoidKeys = false

    private var keys: List<RectF> = emptyList()
    private var clock = 0f
    private val x = FloatArray(capacity)
    private val y = FloatArray(capacity)
    private val vx = FloatArray(capacity)
    private val vy = FloatArray(capacity)
    private val phase = FloatArray(capacity)
    private val blinkSpd = FloatArray(capacity)
    private val wander = FloatArray(capacity)
    private val size = FloatArray(capacity)
    private val jitter = FloatArray(capacity)
    private val state = IntArray(capacity)
    private val timer = FloatArray(capacity)
    private val fade = FloatArray(capacity)
    private val tx = FloatArray(capacity)
    private val ty = FloatArray(capacity)
    private val tk = IntArray(capacity) { -1 }
    private var inited = false
    private var butterflyCount = 4
    private var butterflyField: ButterflyField? = null
    private var dandelionField: DandelionField? = null
    private var fallingPetalField: FallingPetalField? = null

    /** 自然粒子按需创建；关闭后停止更新，重新开启时沿用已分配资源。 */
    fun setNatureEffects(dandelion: Boolean, petals: Boolean) {
        if (dandelion && dandelionField == null) {
            dandelionField = DandelionField(dp).also { it.area.set(area) }
        }
        if (petals && fallingPetalField == null) {
            fallingPetalField = FallingPetalField(dp).also { it.area.set(area) }
        }
        dandelionField?.enabled = dandelion
        fallingPetalField?.enabled = petals
    }

    private fun obtainButterflyField(): ButterflyField {
        return butterflyField ?: ButterflyField(dp, count = butterflyCount).also {
            it.area.set(area)
            it.setKeys(keys)
            butterflyField = it
        }
    }

    /** 数量变化时只重建白天蝴蝶层，不影响夜间萤火虫粒子。 */
    fun setButterflyCount(value: Int) {
        val next = value.coerceIn(1, 12)
        if (next == butterflyCount) return
        butterflyCount = next
        val old = butterflyField
        if (old != null) {
            old.release()
            butterflyField = ButterflyField(dp, count = next).also {
                it.area.set(area)
                it.setKeys(keys)
            }
        }
    }

    private var combo = 0
    private var lastHit = -10f
    private var heatTarget = 0f
    private var heat = 0f

    private var gv = FloatArray(0)
    private var gvel = FloatArray(0)
    private var gt = FloatArray(0)
    private var lastWave = FloatArray(0)
    private val waveRange = 130f * dp
    private val waveSpeed = 600f * dp
    private val queueSize = 128
    private val qKey = IntArray(queueSize) { -1 }
    private val qAt = FloatArray(queueSize)
    private val qPow = FloatArray(queueSize)
    private var qCur = 0

    private val glowBmp: Bitmap
    private val src = Rect()
    private val dst = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val litPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFE27A.toInt() }
    private val filters: Array<PorterDuffColorFilter>
    private val hsv = FloatArray(3)
    private val hueMin = 18f
    private val hueMax = 80f

    init {
        val radius = (14f * dp).roundToInt().coerceAtLeast(2)
        val diameter = radius * 2
        glowBmp = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
        val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                radius.toFloat(), radius.toFloat(), radius.toFloat(),
                intArrayOf(Color.WHITE, 0x66FFFFFF, 0x1AFFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.25f, 0.6f, 1f), Shader.TileMode.CLAMP,
            )
        }
        Canvas(glowBmp).drawCircle(radius.toFloat(), radius.toFloat(), radius.toFloat(), gradientPaint)
        src.set(0, 0, diameter, diameter)
        filters = Array(12) { index ->
            hsv[0] = hueMin + (hueMax - hueMin) * index / 11f
            hsv[1] = 0.6f
            hsv[2] = 1f
            PorterDuffColorFilter(Color.HSVToColor(hsv), PorterDuff.Mode.SRC_IN)
        }
    }

    /** 布局改变时传入当前 KeySlot.bounds；仅在布局阶段创建快照。 */
    fun setKeys(list: List<RectF>) {
        keys = list
        butterflyField?.let {
            it.setKeys(list)
            it.area.set(area)
        }
        dandelionField?.area?.set(area)
        fallingPetalField?.area?.set(area)
        gv = FloatArray(list.size)
        gvel = FloatArray(list.size)
        gt = FloatArray(list.size)
        lastWave = FloatArray(list.size) { -10f }
        for (index in qKey.indices) qKey[index] = -1
        inited = false
        qCur = 0
    }

    private fun insideKey(px: Float, py: Float, margin: Float): Boolean {
        for (rect in keys) {
            if (px > rect.left - margin && px < rect.right + margin &&
                py > rect.top - margin && py < rect.bottom + margin
            ) return true
        }
        return false
    }

    private fun spawn(index: Int, visible: Boolean) {
        var px = area.centerX()
        var py = area.centerY()
        for (attempt in 0 until 10) {
            px = area.left + Random.nextFloat() * area.width()
            py = area.top + Random.nextFloat() * area.height()
            if (!avoidKeys || !insideKey(px, py, 3f * dp)) break
        }
        x[index] = px
        y[index] = py
        vx[index] = 0f
        vy[index] = 0f
        phase[index] = Random.nextFloat() * 6.28f
        blinkSpd[index] = 1.2f + Random.nextFloat() * 1.8f
        wander[index] = Random.nextFloat() * 6.28f
        size[index] = (2.2f + Random.nextFloat() * 2f) * dp
        jitter[index] = (Random.nextFloat() - 0.5f) * 16f
        state[index] = 0
        timer[index] = 0f
        fade[index] = if (visible) 1f else 0f
        tk[index] = -1
        heading[index] = 0f
        flap[index] = Random.nextFloat() * 6.28f
        bflyColor[index] = dayColors[Random.nextInt(dayColors.size)]
    }

    private fun keyIndexAt(px: Float, py: Float): Int {
        for (index in keys.indices) if (keys[index].contains(px, py)) return index
        return -1
    }

    fun onDown(px: Float, py: Float) {
        if (!enabled) return
        butterflyField?.onDown(px, py)
        dandelionField?.takeIf { it.enabled }?.onDown(px, py)
        val key = keyIndexAt(px, py)
        if (key < 0) return
        val rect = keys[key]
        combo = if (clock - lastHit <= 0.7f) combo + 1 else 1
        lastHit = clock
        heatTarget = (combo / 20f).coerceAtMost(1f)
        for (index in 0 until capacity) {
            if (state[index] != 0 || fade[index] < 0.3f) continue
            if (hypot(x[index] - rect.centerX(), y[index] - rect.centerY()) > attractRadius) continue
            state[index] = 1
            timer[index] = 0f
            tk[index] = key
            tx[index] = rect.centerX() + (Random.nextFloat() - 0.5f) * rect.width() * 0.4f
            ty[index] = rect.centerY() + (Random.nextFloat() - 0.5f) * rect.height() * 0.3f
        }
        lightKey(key, 0.3f, true)
    }

    /** 最后一根手指抬起后调用；吸引中的粒子恢复游荡。 */
    fun onUp() {
        for (index in 0 until capacity) {
            if (state[index] == 1) {
                state[index] = 0
                wander[index] = Random.nextFloat() * 6.28f
            }
        }
    }

    private fun lightKey(key: Int, power: Float, propagate: Boolean) {
        if (key !in gt.indices) return
        gt[key] = (gt[key] + power).coerceAtMost(1.2f)
        gvel[key] += power * 6f
        if (!propagate || clock - lastWave[key] < 0.25f) return
        lastWave[key] = clock
        val center = keys[key]
        for (neighbor in keys.indices) {
            if (neighbor == key) continue
            val distance = hypot(keys[neighbor].centerX() - center.centerX(),
                keys[neighbor].centerY() - center.centerY())
            if (distance > waveRange) continue
            val slot = qCur
            qCur = (qCur + 1) % queueSize
            qKey[slot] = neighbor
            qAt[slot] = clock + distance / waveSpeed
            qPow[slot] = power * 0.6f * (1f - distance / waveRange)
        }
    }

    /** 返回 true 表示仍需下一帧；常驻粒子启用时持续以约 30fps 游荡。 */
    fun update(dtInput: Float): Boolean {
        if (!enabled || area.isEmpty || keys.isEmpty()) return false
        val dt = dtInput.coerceIn(0f, 0.032f)
        clock += dt
        dandelionField?.let { field ->
            field.area.set(area)
            if (field.enabled) field.update(dt)
        }
        fallingPetalField?.let { field ->
            field.area.set(area)
            if (field.enabled) field.update(dt)
        }
        if (skin == Skin.DAY || pendingSkin == Skin.DAY || butterflyField != null) {
            val butterflies = obtainButterflyField()
            butterflies.area.set(area)
            butterflies.enabled = enabled
            butterflies.active = skin == Skin.DAY && pendingSkin != Skin.NIGHT
            butterflies.alphaMul = skinFade
            butterflies.update(dt)
        }
        if (!inited) {
            for (index in 0 until capacity) spawn(index, index < baseCount)
            inited = true
        }

        val pend = pendingSkin
        if (pend != null) {
            skinFade = (skinFade - dt / 0.6f).coerceAtLeast(0f)
            if (skinFade == 0f) {
                skin = pend
                pendingSkin = null
                for (index in 0 until capacity) spawn(index, index < baseCount)
            }
        } else {
            skinFade = min(1f, skinFade + dt / 0.6f)
        }

        if (clock - lastHit > 1f) {
            heatTarget = (heatTarget - dt * 0.3f).coerceAtLeast(0f)
            if (heatTarget == 0f) combo = 0
        }
        heat += (heatTarget - heat) * min(1f, 3f * dt)
        val activeCount = baseCount + ((capacity - baseCount) * heat).toInt()
        val speed = baseSpeed * (1f + 0.5f * heat)

        for (index in 0 until capacity) {
            phase[index] += blinkSpd[index] * dt * (1f + heat)
            when (state[index]) {
                0 -> {
                    if (index >= activeCount) {
                        fade[index] = (fade[index] - dt * 1.5f).coerceAtLeast(0f)
                        if (fade[index] <= 0f) continue
                    } else if (fade[index] <= 0.001f) {
                        spawn(index, false)
                        state[index] = 3
                        continue
                    } else {
                        fade[index] = min(1f, fade[index] + dt * 1.2f)
                    }
                    steer(index, dt, speed)
                }
                1 -> {
                    timer[index] += dt
                    val dx = tx[index] - x[index]
                    val dy = ty[index] - y[index]
                    val distance = hypot(dx, dy).coerceAtLeast(0.001f)
                    if (distance < 6f * dp) {
                        state[index] = 2
                        timer[index] = 0f
                        lightKey(tk[index], 0.22f, true)
                    } else {
                        val acceleration = min(1f, timer[index] * 3f)
                        val particleSpeed = attractSpeed * acceleration
                        val px = -dy / distance
                        val py = dx / distance
                        val curve = 0.35f * (1f - acceleration * 0.7f)
                        vx[index] += ((dx / distance + px * curve) * particleSpeed - vx[index]) * min(1f, 10f * dt)
                        vy[index] += ((dy / distance + py * curve) * particleSpeed - vy[index]) * min(1f, 10f * dt)
                    }
                    fade[index] = 1f
                }
                2 -> {
                    timer[index] += dt
                    vx[index] *= (1f - 8f * dt).coerceAtLeast(0f)
                    vy[index] *= (1f - 8f * dt).coerceAtLeast(0f)
                    fade[index] = ((absorbDur - timer[index]) / absorbFade).coerceIn(0f, 1f)
                    if (timer[index] >= absorbDur) {
                        spawn(index, false)
                        state[index] = 3
                    }
                }
                3 -> {
                    timer[index] += dt
                    fade[index] = min(1f, timer[index] / 0.9f)
                    if (timer[index] >= 0.9f) state[index] = 0
                    steer(index, dt, speed)
                }
            }
            x[index] += vx[index] * dt
            y[index] += vy[index] * dt
            if (skin == Skin.DAY) {
                val sp = hypot(vx[index], vy[index])
                flap[index] += (if (state[index] == 2) 5f else 14f + 0.02f * sp / dp) * dt
                if (sp > 8f * dp) heading[index] = atan2(vy[index], vx[index]) + 1.5708f
            }
        }

        for (slot in 0 until queueSize) {
            if (qKey[slot] >= 0 && clock >= qAt[slot]) {
                lightKey(qKey[slot], qPow[slot], false)
                qKey[slot] = -1
            }
        }
        for (key in keys.indices) {
            gt[key] = (gt[key] - dt * 1.4f).coerceAtLeast(0f)
            var left = dt
            while (left > 0f) {
                val step = min(left, 1f / 120f)
                gvel[key] += (-260f * (gv[key] - gt[key]) - 16f * gvel[key]) * step
                gv[key] += gvel[key] * step
                left -= step
            }
        }
        return true
    }

    private fun steer(index: Int, dt: Float, speed: Float) {
        wander[index] += (Random.nextFloat() - 0.5f) * 3.2f * dt
        val margin = 16f * dp
        if (x[index] < area.left + margin) wander[index] = Random.nextFloat() * 1.2f - 0.6f
        if (x[index] > area.right - margin) wander[index] = 3.14f + Random.nextFloat() * 1.2f - 0.6f
        if (y[index] < area.top + margin) wander[index] = 1.57f + Random.nextFloat() * 1.2f - 0.6f
        if (y[index] > area.bottom - margin) wander[index] = -1.57f + Random.nextFloat() * 1.2f - 0.6f
        val ax = cos(wander[index]) * speed
        val ay = sin(wander[index]) * speed - 4f * dp
        vx[index] += (ax - vx[index]) * min(1f, 1.6f * dt)
        vy[index] += (ay - vy[index]) * min(1f, 1.6f * dt)
        if (!avoidKeys) return

        val keyMargin = 3f * dp
        for (rect in keys) {
            val px = x[index]
            val py = y[index]
            if (px <= rect.left - keyMargin || px >= rect.right + keyMargin ||
                py <= rect.top - keyMargin || py >= rect.bottom + keyMargin
            ) continue
            val left = px - (rect.left - keyMargin)
            val right = rect.right + keyMargin - px
            val top = py - (rect.top - keyMargin)
            val bottom = rect.bottom + keyMargin - py
            val nearest = min(min(left, right), min(top, bottom))
            var nx = 0f
            var ny = 0f
            when (nearest) {
                left -> nx = -1f
                right -> nx = 1f
                top -> ny = -1f
                else -> ny = 1f
            }
            vx[index] += (nx * speed * 2.5f - vx[index]) * min(1f, 8f * dt)
            vy[index] += (ny * speed * 2.5f - vy[index]) * min(1f, 8f * dt)
            wander[index] = atan2(ny, nx)
            break
        }
    }

    fun drawKeyLit(canvas: Canvas, key: Int, radius: Float) {
        if (key !in gv.indices) return
        val glow = gv[key]
        if (glow < 0.01f) return
        litPaint.color = if (skin == Skin.DAY) 0xFFFFB3C7.toInt() else 0xFFFFE27A.toInt()
        litPaint.alpha = (glow.coerceIn(0f, 1.3f) * (if (skin == Skin.DAY) 70f else 110f) * skinFade).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(keys[key], radius, radius, litPaint)
    }

    private val wing = android.graphics.Path().apply {
        moveTo(0f, -0.2f)
        cubicTo(0.6f, -1.6f, 1.8f, -1.5f, 1.7f, -0.5f)
        cubicTo(1.6f, 0.1f, 0.8f, 0.2f, 0f, 0.1f)
        close()
        moveTo(0f, 0.1f)
        cubicTo(0.9f, 0.2f, 1.5f, 0.7f, 1.2f, 1.2f)
        cubicTo(0.8f, 1.5f, 0.2f, 1.1f, 0f, 0.6f)
        close()
    }
    private val wingP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wingLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF5A3420.toInt()
    }
    private val bodyP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF5A3420.toInt() }

    fun drawFireflies(canvas: Canvas) {
        if (!enabled || !inited) return
        if (skin == Skin.DAY) butterflyField?.draw(canvas) else drawNight(canvas)
        dandelionField?.draw(canvas)
        fallingPetalField?.draw(canvas)
    }

    /** 旧版简化蝴蝶已停用，白天统一由 ButterflyField 绘制。 */
    private fun drawButterflies(canvas: Canvas) = Unit

    private fun drawNight(canvas: Canvas) {
        val baseHue = 62f - 40f * heat
        for (index in 0 until capacity) {
            val opacity = fade[index] * skinFade
            if (opacity <= 0.01f) continue
            val blink = if (state[index] == 1 || state[index] == 2) 1f
                else 0.35f + 0.65f * (0.5f + 0.5f * sin(phase[index]))
            val alpha = (255f * opacity * blink).toInt().coerceIn(0, 255)
            val hue = (baseHue + jitter[index]).coerceIn(hueMin, hueMax)
            val bucket = (((hue - hueMin) / (hueMax - hueMin)) * 11f).roundToInt().coerceIn(0, 11)
            val glowRadius = size[index] * if (state[index] == 2)
                (7f - timer[index] * 10f).coerceAtLeast(1f) else 5.5f + blink * 1.5f
            paint.colorFilter = filters[bucket]
            paint.alpha = alpha
            dst.set(x[index] - glowRadius, y[index] - glowRadius,
                x[index] + glowRadius, y[index] + glowRadius)
            canvas.drawBitmap(glowBmp, src, dst, paint)
            core.alpha = (alpha * 0.95f).toInt()
            canvas.drawCircle(x[index], y[index], size[index] * (0.55f + 0.25f * blink), core)
        }
        paint.colorFilter = null
    }

    fun clear() {
        inited = false
        clock = 0f
        heat = 0f
        heatTarget = 0f
        combo = 0
        lastHit = -10f
        for (index in qKey.indices) qKey[index] = -1
        gv.fill(0f); gvel.fill(0f); gt.fill(0f)
        butterflyField?.clear()
        dandelionField?.clear()
        fallingPetalField?.clear()
    }
}
