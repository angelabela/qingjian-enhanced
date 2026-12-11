package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.*
import kotlin.random.Random

/**
 * 蚂蚁与蜈蚣独立动画层。所有运动状态使用预分配数组；
 * 只在布局变化时更新按键矩形，不参与键盘触摸命中。
 */
internal class CritterField(private val dp: Float, private val antCount: Int = 5) {
    var enabled = true
    var active = true
    var centipedeEnabled = true
    val area = RectF()
    var antSizeDp = 14f
    var centipedeLenDp = 74f
    private var keys: List<RectF> = emptyList()
    private var clock = 0f
    private var fade = 0f
    private var lastTouch = -10f
    private val x = FloatArray(antCount)
    private val y = FloatArray(antCount)
    private val angle = FloatArray(antCount)
    private val speed = FloatArray(antCount)
    private val gait = FloatArray(antCount)
    private val timer = FloatArray(antCount)
    private val life = FloatArray(antCount)
    private val scale = FloatArray(antCount)
    private val state = IntArray(antCount)
    private val seed = FloatArray(antCount)
    private val fleeAngle = FloatArray(antCount)
    private val targetCrumb = IntArray(antCount) { -1 }
    private val rideSegment = IntArray(antCount) { -1 }
    private val rideDuration = FloatArray(antCount)
    private val crumbX = FloatArray(2)
    private val crumbY = FloatArray(2)
    private val crumbTimer = FloatArray(2) { 3f + it * 3f }
    private val crumbAlive = BooleanArray(2)
    private val crumbCarrier = IntArray(2) { -1 }
    private val hx = FloatArray(1)
    private val hy = FloatArray(1)
    private val sx = FloatArray(18)
    private val sy = FloatArray(18)
    private val sa = FloatArray(18)
    private val antColors = intArrayOf(0xFF211811.toInt(), 0xFF7C3219.toInt(), 0xFF49301D.toInt())
    private val antHighlights = intArrayOf(0xFF80614B.toInt(), 0xFFC66A3E.toInt(), 0xFF9A7954.toInt())
    private val plates = IntArray(18) { i ->
        val t = i / 17f
        val base = mixColor(0xFFB5532A.toInt(), 0xFF6B3018.toInt(), t)
        if (i % 2 == 0) mixColor(base, Color.BLACK, 0.12f) else base
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val oval = RectF()
    private val path = Path()
    private var centiState = 0
    private var centiTimer = 3f
    private var centiAge = 0f
    private var centiAngle = -PI.toFloat() / 2f
    private var centiSpeed = 0f
    private var initialized = false

    init { reset() }

    fun setKeys(list: List<RectF>) { keys = list }

    fun onDown(px: Float, py: Float) {
        lastTouch = clock
        for (i in 0 until antCount) {
            if (state[i] == 0 || state[i] == 4) continue
            if (hypot(x[i] - px, y[i] - py) < 70f * dp) {
                dropCrumb(i)
                fleeAngle[i] = atan2(y[i] - py, x[i] - px)
                state[i] = 3
                timer[i] = 0f
            }
        }
        if (centiState != 0 && centiState != 4) {
            var near = false
            for (k in 0 until 18) if (hypot(sx[k] - px, sy[k] - py) < 80f * dp) near = true
            if (near) { centiState = 3; centiTimer = 0f; centiAngle = atan2(hy[0] - py, hx[0] - px) }
        }
    }

    fun update(dtRaw: Float): Boolean {
        if (!enabled || area.isEmpty) return false
        val dt = dtRaw.coerceIn(0f, 0.032f)
        clock += dt
        fade = (fade + (if (active) dt else -dt) / 0.65f).coerceIn(0f, 1f)
        if (fade <= 0f && !active) {
            initialized = false
            for (i in 0 until antCount) state[i] = 0
            centiState = 0
            return false
        }
        if (active && !initialized) {
            reset()
            initialized = true
        }
        for (i in 0 until antCount) updateAnt(i, dt)
        updateCentipede(dt)
        updateCrumbs(dt)
        interact()
        return active || fade > 0f || state.any { it != 0 } || centiState != 0
    }

    private fun reset() {
        for (i in 0 until antCount) {
            state[i] = 0
            timer[i] = 0.6f + i * 1.3f
            seed[i] = Random.nextFloat() * 6.28f
            scale[i] = 0.88f + Random.nextFloat() * 0.24f
            life[i] = 24f + Random.nextFloat() * 18f
        }
        centiState = 0
        centiTimer = 3f
        initialized = true
    }

    private fun spawnAnt(i: Int) {
        x[i] = area.left + area.width() * (0.1f + Random.nextFloat() * 0.8f)
        y[i] = area.bottom + 16f * dp
        angle[i] = -PI.toFloat() / 2f
        speed[i] = 0f
        gait[i] = Random.nextFloat()
        timer[i] = 0f
        life[i] = 24f + Random.nextFloat() * 20f
        scale[i] = 0.88f + Random.nextFloat() * 0.24f
        state[i] = 1
    }

    private fun onKey(px: Float, py: Float): Boolean {
        for (r in keys) if (r.contains(px, py)) return true
        return false
    }

    private fun updateAnt(i: Int, dt: Float) {
        if (state[i] == 0) {
            timer[i] -= dt
            if (active && timer[i] <= 0f) spawnAnt(i)
            return
        }
        timer[i] += dt
        val fleeing = state[i] == 3
        if (state[i] == 1 && y[i] < area.bottom - 20f * dp) state[i] = 2
        if (state[i] == 2 && timer[i] > life[i]) state[i] = 4
        if (state[i] == 4) {
            val down = PI.toFloat() / 2f
            angle[i] += wrap(down - angle[i]).coerceIn(-2.5f * dt, 2.5f * dt)
            if (y[i] > area.bottom + 20f * dp) {
                state[i] = 0; timer[i] = 4f + Random.nextFloat() * 6f
                return
            }
        }
        if (fleeing && timer[i] > 1.5f) state[i] = 2
        if (state[i] == 2 && clock - lastTouch > 1.5f && Random.nextFloat() < dt * 0.08f) {
            state[i] = 5; timer[i] = 0f
        }
        if (state[i] == 2 && clock - lastTouch > 1.5f && Random.nextFloat() < dt * 0.035f) {
            val crumb = nearestCrumb(x[i], y[i], 130f * dp)
            if (crumb >= 0) { targetCrumb[i] = crumb; state[i] = 6; timer[i] = 0f }
        }
        if (state[i] == 8) {
            rideAnt(i)
            gait[i] += dt * 1.8f
            return
        }
        if (state[i] == 6) {
            val crumb = targetCrumb[i]
            if (crumb < 0 || !crumbAlive[crumb] || crumbCarrier[crumb] >= 0) {
                state[i] = 2; targetCrumb[i] = -1
            } else {
                val dx = crumbX[crumb] - x[i]
                val dy = crumbY[crumb] - y[i]
                val desired = atan2(dy, dx)
                angle[i] += wrap(desired - angle[i]).coerceIn(-5f * dt, 5f * dt)
                if (hypot(dx, dy) < 5f * dp) {
                    state[i] = 7; crumbCarrier[crumb] = i; timer[i] = 0f
                }
            }
        }
        if (state[i] == 7) {
            val down = PI.toFloat() / 2f
            angle[i] += wrap(down - angle[i]).coerceIn(-2.5f * dt, 2.5f * dt)
            if (y[i] > area.bottom + 14f * dp) {
                val crumb = targetCrumb[i]
                if (crumb >= 0) {
                    crumbAlive[crumb] = false
                    crumbCarrier[crumb] = -1
                    crumbTimer[crumb] = 6f + Random.nextFloat() * 6f
                }
                targetCrumb[i] = -1
                state[i] = 0; timer[i] = 5f + Random.nextFloat() * 5f
                return
            }
        }
        if (state[i] == 5) {
            if (timer[i] > 1.2f) { state[i] = 2; timer[i] = 0f }
            else angle[i] += sin(clock * 3f + seed[i]) * dt
        } else {
            if (!fleeing) angle[i] += (Random.nextFloat() - 0.5f) * 1.7f * dt
            val edgeX = x[i] < area.left + 12f * dp || x[i] > area.right - 12f * dp
            val edgeY = y[i] < area.top + 12f * dp || y[i] > area.bottom - 12f * dp
            if (edgeX || edgeY) {
                val inward = atan2(area.centerY() - y[i], area.centerX() - x[i])
                angle[i] += wrap(inward - angle[i]).coerceIn(-2.8f * dt, 2.8f * dt)
            }
        }
        val target = when (state[i]) {
            1 -> 34f * dp
            3 -> 90f * dp
            4 -> 38f * dp
            6 -> 42f * dp
            7 -> 28f * dp
            else -> 25f * dp
        }
        val elevated = onKey(x[i], y[i])
        val adjusted = target * if (elevated) 0.78f else 1f
        speed[i] += (adjusted - speed[i]) * min(1f, 6f * dt)
        x[i] += cos(angle[i]) * speed[i] * dt
        y[i] += sin(angle[i]) * speed[i] * dt
        gait[i] += speed[i] / (antSizeDp * dp).coerceAtLeast(1f) * dt * 0.7f
    }

    private fun updateCentipede(dt: Float) {
        if (centiState == 0) {
            centiTimer -= dt
            if (active && centipedeEnabled && centiTimer <= 0f) {
                hx[0] = area.left + area.width() * (0.2f + Random.nextFloat() * 0.6f)
                hy[0] = area.bottom + 14f * dp
                centiAngle = -PI.toFloat() / 2f
                centiSpeed = 0f
                centiAge = 0f
                centiState = 1
                for (k in 0 until 18) { sx[k] = hx[0]; sy[k] = hy[0] + k * 4f * dp }
            }
            return
        }
        centiAge += dt
        centiTimer += dt
        if (centiState == 1 && hy[0] < area.bottom - 28f * dp) centiState = 2
        if (centiState == 2 && centiAge > 28f) centiState = 4
        if (centiState == 3 && centiTimer > 1.2f) centiState = 2
        if (centiState == 2) {
            centiAngle += (Random.nextFloat() - 0.5f) * 1.1f * dt
            // 偶尔锁定附近蚂蚁追近；真正接近时由 interact() 触发蚂蚁闪避。
            var target = -1
            var best = 100f * dp
            for (i in 0 until antCount) if (state[i] == 2 || state[i] == 5) {
                val d = hypot(x[i] - hx[0], y[i] - hy[0])
                if (d < best) { best = d; target = i }
            }
            if (target >= 0 && clock - lastTouch > 1f && Random.nextFloat() < 0.22f * dt) {
                val desired = atan2(y[target] - hy[0], x[target] - hx[0])
                centiAngle += wrap(desired - centiAngle).coerceIn(-4f * dt, 4f * dt)
            }
        }
        if (centiState == 3) {
            val edge = atan2(area.centerY() - hy[0], area.centerX() - hx[0])
            centiAngle += wrap(edge - centiAngle).coerceIn(-8f * dt, 8f * dt)
        }
        if (centiState == 4) centiAngle += wrap(PI.toFloat() / 2f - centiAngle).coerceIn(-2f * dt, 2f * dt)
        val target = when (centiState) { 1 -> 38f * dp; 3 -> 110f * dp; 4 -> 38f * dp; else -> 30f * dp }
        centiSpeed += (target - centiSpeed) * min(1f, 4f * dt)
        hx[0] += cos(centiAngle) * centiSpeed * dt
        hy[0] += sin(centiAngle) * centiSpeed * dt
        val spacing = centipedeLenDp * dp / 18f
        sx[0] = hx[0]; sy[0] = hy[0]
        for (k in 1 until 18) {
            val dx = sx[k - 1] - sx[k]
            val dy = sy[k - 1] - sy[k]
            val d = hypot(dx, dy).coerceAtLeast(0.001f)
            val pull = (d - spacing) / d
            sx[k] += dx * pull
            sy[k] += dy * pull
        }
        for (k in 0 until 18) {
            val next = if (k == 0) 1 else k - 1
            sa[k] = atan2(sy[k] - sy[next], sx[k] - sx[next])
        }
        if (centiState == 4 && sy[17] > area.bottom + 20f * dp) {
            centiState = 0
            centiTimer = 8f + Random.nextFloat() * 8f
        }
    }

    private fun dropCrumb(i: Int) {
        val crumb = targetCrumb[i]
        if (crumb >= 0) crumbCarrier[crumb] = -1
        targetCrumb[i] = -1
    }

    private fun nearestCrumb(px: Float, py: Float, radius: Float): Int {
        var best = -1
        var distance = radius
        for (k in crumbAlive.indices) {
            if (!crumbAlive[k] || crumbCarrier[k] >= 0) continue
            val d = hypot(crumbX[k] - px, crumbY[k] - py)
            if (d < distance) { distance = d; best = k }
        }
        return best
    }

    private fun updateCrumbs(dt: Float) {
        for (k in crumbAlive.indices) {
            if (!crumbAlive[k]) {
                crumbTimer[k] -= dt
                if (active && crumbTimer[k] <= 0f) {
                    crumbX[k] = area.left + 22f * dp + Random.nextFloat() * (area.width() - 44f * dp).coerceAtLeast(1f)
                    crumbY[k] = area.top + 20f * dp + Random.nextFloat() * (area.height() - 55f * dp).coerceAtLeast(1f)
                    crumbAlive[k] = true
                }
            } else if (crumbCarrier[k] >= 0) {
                val i = crumbCarrier[k]
                crumbX[k] = x[i] + cos(angle[i]) * 7f * dp
                crumbY[k] = y[i] - 9f * dp
            }
        }
    }

    private fun rideAnt(i: Int) {
        val k = rideSegment[i].coerceIn(2, 15)
        x[i] = sx[k] - sin(sa[k]) * 2f * dp
        y[i] = sy[k] + cos(sa[k]) * 2f * dp
        angle[i] = sa[k]
        if (timer[i] >= rideDuration[i] || centiState == 0) {
            rideSegment[i] = -1
            fleeAngle[i] = angle[i] + (if (Random.nextBoolean()) 1f else -1f) * PI.toFloat() / 2f
            state[i] = 3
            timer[i] = 0f
        }
    }

    private fun interact() {
        // 蚂蚁彼此靠近时短暂停步，像在碰触角交流。
        for (i in 0 until antCount) {
            if (state[i] != 2) continue
            for (j in i + 1 until antCount) {
                if (state[j] == 2 && hypot(x[i] - x[j], y[i] - y[j]) < 15f * dp) {
                    state[i] = 5; state[j] = 5
                    timer[i] = 0f; timer[j] = 0f
                    break
                }
            }
        }
        if (centiState == 0) return
        // 蜈蚣头部或身体靠近蚂蚁时，蚂蚁总能及时闪避。
        for (i in 0 until antCount) {
            if (state[i] != 2 && state[i] != 5) continue
            var nearX = sx[0]
            var nearY = sy[0]
            var nearest = hypot(x[i] - nearX, y[i] - nearY)
            for (k in 1 until 18) {
                val d = hypot(x[i] - sx[k], y[i] - sy[k])
                if (d < nearest) { nearest = d; nearX = sx[k]; nearY = sy[k] }
            }
            if (nearest < 18f * dp) {
                var bestSegment = 0
                var bestDistance = Float.MAX_VALUE
                for (k in 0 until 18) {
                    val d = hypot(x[i] - sx[k], y[i] - sy[k])
                    if (d < bestDistance) { bestDistance = d; bestSegment = k }
                }
                dropCrumb(i)
                if (bestSegment >= 3 && Random.nextFloat() < 0.22f) {
                    state[i] = 8
                    rideSegment[i] = bestSegment
                    rideDuration[i] = 3f + Random.nextFloat() * 3f
                    timer[i] = 0f
                } else {
                    fleeAngle[i] = atan2(y[i] - nearY, x[i] - nearX)
                    state[i] = 3
                    timer[i] = 0f
                }
            }
        }
    }

    fun draw(canvas: Canvas) {
        if (!enabled || fade <= 0.01f) return
        val alpha = (255f * fade).toInt().coerceIn(0, 255)
        for (k in crumbAlive.indices) if (crumbAlive[k] && crumbCarrier[k] < 0) {
            fill.color = alphaColor(0xFFF3DDB0.toInt(), alpha)
            canvas.drawCircle(crumbX[k], crumbY[k], 2.6f * dp, fill)
            stroke.color = alphaColor(0xFFB8935A.toInt(), alpha)
            stroke.strokeWidth = 0.8f * dp
            canvas.drawCircle(crumbX[k], crumbY[k], 2.6f * dp, stroke)
        }
        if (centiState != 0) drawCentipede(canvas, alpha)
        for (i in 0 until antCount) if (state[i] != 0) drawAnt(canvas, i, alpha)
    }

    private fun drawAnt(c: Canvas, i: Int, a: Int) {
        val u = antSizeDp * dp * scale[i] / 100f
        c.save()
        c.translate(x[i], y[i])
        c.rotate(angle[i] * 180f / PI.toFloat() + 90f)
        c.scale(u, u)
        val body = antColors[i % antColors.size]
        val hi = antHighlights[i % antHighlights.size]
        // 六条腿，左右交替三足步态。
        stroke.color = alphaColor(0xFF2B211B.toInt(), a)
        for (p in 0..2) for (side in -1..1 step 2) {
            val phase = gait[i] * 6.28f + p * 2.1f + if (side < 0) PI.toFloat() else 0f
            val lift = sin(phase).coerceAtLeast(0f) * 3f
            val hipY = (p - 1) * 10f
            val footX = side * (18f + lift)
            val footY = hipY + cos(phase) * 7f
            stroke.strokeWidth = 2.4f
            c.drawLine(side * 5f, hipY, side * 12f, hipY + 5f, stroke)
            c.drawLine(side * 12f, hipY + 5f, footX, footY, stroke)
        }
        fill.color = alphaColor(body, a)
        oval.set(-8f, -15f, 8f, 15f); c.drawOval(oval, fill)
        oval.set(-10f, 15f, 10f, 42f); c.drawOval(oval, fill)
        stroke.color = alphaColor(hi, (a * 0.34f).toInt())
        stroke.strokeWidth = 0.9f
        c.drawLine(-8f, 24f, 8f, 24f, stroke)
        c.drawLine(-9f, 32f, 9f, 32f, stroke)
        c.drawLine(-7f, 39f, 7f, 39f, stroke)
        fill.color = alphaColor(hi, (a * 0.55f).toInt())
        oval.set(-5f, -11f, -1f, 6f); c.drawOval(oval, fill)
        oval.set(-5f, 20f, -1f, 35f); c.drawOval(oval, fill)
        fill.color = alphaColor(body, a)
        oval.set(-9f, -35f, 9f, -17f); c.drawOval(oval, fill)
        if (state[i] == 7) {
            fill.color = alphaColor(0xFFF3DDB0.toInt(), a)
            c.drawCircle(0f, -48f, 3.2f, fill)
        }
        for (side in -1..1 step 2) {
            fill.color = alphaColor(Color.BLACK, a)
            c.drawCircle(side * 7f, -28f, 2f, fill)
            fill.color = alphaColor(Color.WHITE, (a * 0.8f).toInt())
            c.drawCircle(side * 6.5f, -28.7f, 0.7f, fill)
            stroke.color = alphaColor(body, a)
            stroke.strokeWidth = 1.4f
            path.reset()
            path.moveTo(side * 3f, -34f)
            path.quadTo(side * 11f, -45f, side * (8f + sin(clock * 8f + seed[i]) * 2f), -49f)
            c.drawPath(path, stroke)
        }
        c.restore()
    }

    private fun drawCentipede(c: Canvas, a: Int) {
        val u = centipedeLenDp * dp / (18f * 14f)
        for (k in 17 downTo 1) {
            c.save()
            c.translate(sx[k], sy[k])
            c.rotate(sa[k] * 180f / PI.toFloat() + 90f)
            c.scale(u, u)
            stroke.color = alphaColor(0xFFD9A441.toInt(), a)
            stroke.strokeWidth = 2.1f
            for (side in -1..1 step 2) {
                val wave = sin(clock * 8f - k * 0.65f + side) * 5f
                val reach = if (k == 17) 42f else 23f
                path.reset()
                path.moveTo(side * 7f, 0f)
                path.quadTo(side * (16f + wave), reach * 0.42f, side * (20f + wave), reach)
                c.drawPath(path, stroke)
            }
            fill.color = alphaColor(plates[k], a)
            oval.set(-12f, -7f, 12f, 7f)
            c.drawRoundRect(oval, 6f, 6f, fill)
            stroke.color = alphaColor(0xFF492014.toInt(), a)
            stroke.strokeWidth = 1.2f
            c.drawRoundRect(oval, 6f, 6f, stroke)
            fill.color = alphaColor(0x55FFFFFF, a)
            oval.set(-7f, -5f, 5f, -1f)
            c.drawOval(oval, fill)
            c.restore()
        }
        c.save()
        c.translate(sx[0], sy[0])
        c.rotate(centiAngle * 180f / PI.toFloat() + 90f)
        c.scale(u, u)
        fill.color = alphaColor(0xFFA94A22.toInt(), a)
        oval.set(-13f, -11f, 13f, 10f)
        c.drawRoundRect(oval, 7f, 7f, fill)
        stroke.color = alphaColor(0xFF3A0F08.toInt(), a)
        stroke.strokeWidth = 1.5f
        for (side in -1..1 step 2) {
            c.drawCircle(side * 9f, -5f, 1.5f, stroke)
            path.reset()
            path.moveTo(side * 3f, -8f)
            path.quadTo(side * 12f, -18f, side * 8f, -24f)
            c.drawPath(path, stroke)
        }
        c.restore()
    }

    private fun wrap(v: Float): Float {
        var a = v
        while (a > PI) a -= 2f * PI.toFloat()
        while (a < -PI) a += 2f * PI.toFloat()
        return a
    }

    private fun alphaColor(color: Int, a: Int): Int =
        ((Color.alpha(color) * a / 255) shl 24) or (color and 0x00FFFFFF)

    private fun mixColor(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.argb(ch(Color.alpha(a), Color.alpha(b)), ch(Color.red(a), Color.red(b)),
            ch(Color.green(a), Color.green(b)), ch(Color.blue(a), Color.blue(b)))
    }
}
