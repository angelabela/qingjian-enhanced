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
    private companion object { const val N_TAIL = 4 }
    var enabled = true
    var active = true
    var centipedeEnabled = true
        set(value) {
            field = value
            if (!value && centiState != 0 && centiState != 8) {
                val ants = antSource ?: this
                if (centiState == 9 && eatenAnt in 0 until ants.antCount) {
                    ants.state[eatenAnt] = 2
                    ants.timer[eatenAnt] = 0f
                }
                eatenAnt = -1
                centiTarget = -1
                centiState = 8
                centiTimer = 0f
            }
        }
    var centipedeOnly = false
    var antSource: CritterField? = null
    val area = RectF()
    var antSizeDp = 14f
    var centipedeLenDp = 74f
    var eatChance = 0.35f
    var antRecoverSec = 12f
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
    private val meetPartner = IntArray(antCount) { -1 }
    private val targetCrumb = IntArray(antCount) { -1 }
    private val rideSegment = IntArray(antCount) { -1 }
    private val rideDuration = FloatArray(antCount)
    private val rideField = arrayOfNulls<CritterField>(antCount)
    private val crumbX = FloatArray(2)
    private val crumbY = FloatArray(2)
    private val crumbTimer = FloatArray(2) { 3f + it * 3f }
    private val crumbAlive = BooleanArray(2)
    private val crumbCarrier = IntArray(2) { -1 }
    private val holeX = FloatArray(antCount + 1)
    private val holeY = FloatArray(antCount + 1)
    private val holeActive = BooleanArray(antCount + 1)
    private val dirtX = FloatArray(18)
    private val dirtY = FloatArray(18)
    private val dirtVX = FloatArray(18)
    private val dirtVY = FloatArray(18)
    private val dirtLife = FloatArray(18)
    private val bloodX = FloatArray(24)
    private val bloodY = FloatArray(24)
    private val bloodVX = FloatArray(24)
    private val bloodVY = FloatArray(24)
    private val bloodLife = FloatArray(24)
    private val stainX = FloatArray(6)
    private val stainY = FloatArray(6)
    private val stainRadius = FloatArray(6)
    private val stainLife = FloatArray(6)
    private val emergeEmitTimer = FloatArray(antCount)
    private var particleCursor = 0
    private var stainCursor = 0
    private var eatenAnt = -1
    private var centiEatDuration = 2.4f
    private val hx = FloatArray(1)
    private val hy = FloatArray(1)
    private val sx = FloatArray(18)
    private val sy = FloatArray(18)
    private val sa = FloatArray(18)
    // 固定容量 256 点的蜈蚣头部轨迹环形缓冲；身体按弧长从轨迹取样。
    private val trailX = FloatArray(256)
    private val trailY = FloatArray(256)
    private var trailWrite = 0
    private var trailStep = 1f
    private var centiFleeAngle = 0f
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
    // C_WAIT / ENTER / CRAWL / SCARED / LEAVE / PAUSE / HUNT / STRIKE
    private var centiState = 0
    private var centiTarget = -1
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
        if (centiState == 9) {
            val victim = eatenAnt
            val ants = antSource ?: this
            if (victim in 0 until ants.antCount) {
                ants.state[victim] = 3
                ants.fleeAngle[victim] = atan2(ants.y[victim] - py, ants.x[victim] - px)
                ants.timer[victim] = 0f
            }
            eatenAnt = -1
            centiState = 3
            centiFleeAngle = atan2(hy[0] - py, hx[0] - px)
            centiTimer = 0f
        } else if (centiState != 0 && centiState != 4 && centiState != 8) {
            var near = false
            for (k in 0 until 18) if (hypot(sx[k] - px, sy[k] - py) < 80f * dp) near = true
            if (near) {
                centiState = 3
                centiTimer = 0f
                centiFleeAngle = atan2(hy[0] - py, hx[0] - px)
            }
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
            for (i in holeActive.indices) holeActive[i] = false
            for (i in dirtLife.indices) dirtLife[i] = 0f
            for (i in bloodLife.indices) bloodLife[i] = 0f
            for (i in stainLife.indices) stainLife[i] = 0f
            eatenAnt = -1
            return false
        }
        if (active && !initialized) {
            reset()
            initialized = true
        }
        for (i in 0 until antCount) updateAnt(i, dt)
        updateCentipede(dt)
        updateCrumbs(dt)
        updateV2Particles(dt)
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
        eatenAnt = -1
        for (i in holeActive.indices) holeActive[i] = false
        for (i in dirtLife.indices) dirtLife[i] = 0f
        for (i in bloodLife.indices) bloodLife[i] = 0f
        for (i in stainLife.indices) stainLife[i] = 0f
        initialized = true
    }

    private fun pickHole(i: Int) {
        if (keys.isEmpty()) {
            holeX[i] = area.left + area.width() * (0.22f + Random.nextFloat() * 0.56f)
            holeY[i] = area.bottom
        } else {
            val r = keys[Random.nextInt(keys.size)]
            holeX[i] = r.left + r.width() * (0.22f + Random.nextFloat() * 0.56f)
            holeY[i] = r.bottom
        }
        holeActive[i] = true
    }

    private fun spawnAnt(i: Int) {
        pickHole(i)
        x[i] = holeX[i]
        y[i] = holeY[i] + 10f * dp
        angle[i] = -PI.toFloat() / 2f
        speed[i] = 0f
        gait[i] = Random.nextFloat()
        timer[i] = 0f
        life[i] = 24f + Random.nextFloat() * 20f
        scale[i] = 0.88f + Random.nextFloat() * 0.24f
        holeActive[i] = true
        emergeEmitTimer[i] = 0f
        state[i] = 12
        spawnDirt(x[i], holeY[i], 8, 60f)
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
        if (state[i] == 12) {
            emergeEmitTimer[i] += dt
            if (emergeEmitTimer[i] >= 0.14f) {
                emergeEmitTimer[i] -= 0.14f
                spawnDirt(x[i], y[i], 2, 45f)
            }
            if (y[i] < holeY[i] - 20f * dp) { state[i] = 2; holeActive[i] = false }
        }
        if (state[i] == 2 && timer[i] > life[i]) {
            state[i] = 13; timer[i] = 0f
            pickHole(i)
        }
        if (state[i] == 14) {
            speed[i] = 0f
            if (timer[i] >= antRecoverSec) { state[i] = 0; timer[i] = 0.1f + Random.nextFloat() * 1.5f; eatenAnt = -1 }
            return
        }
        if (state[i] == 13) {
            val desired = atan2(holeY[i] + 10f * dp - y[i], holeX[i] - x[i])
            angle[i] += wrap(desired - angle[i]).coerceIn(-5f * dt, 5f * dt)
            if (hypot(holeX[i] - x[i], holeY[i] + 10f * dp - y[i]) < 8f * dp) {
                spawnDirt(x[i], holeY[i], 8, 60f); state[i] = 0
                timer[i] = antRecoverSec; holeActive[i] = false; return
            }
        }
        if (state[i] == 4) {
            val down = PI.toFloat() / 2f
            angle[i] += wrap(down - angle[i]).coerceIn(-2.5f * dt, 2.5f * dt)
            if (y[i] > area.bottom + 20f * dp) {
                state[i] = 0; timer[i] = 4f + Random.nextFloat() * 6f
                return
            }
        }
        if (fleeing) {
            angle[i] += wrap(fleeAngle[i] - angle[i]).coerceIn(-8f * dt, 8f * dt)
            if (timer[i] > 1.5f) state[i] = 2
        }
        if (state[i] == 2 && clock - lastTouch > 1.5f && Random.nextFloat() < dt * 0.08f) {
            state[i] = 5; timer[i] = 0f
        }
        if (state[i] == 2 && clock - lastTouch > 1.5f && Random.nextFloat() < dt * 0.022f) {
            state[i] = 9; timer[i] = 0f
        }
        if (state[i] == 2 && clock - lastTouch > 1.5f && Random.nextFloat() < dt * 0.018f) {
            state[i] = 10; timer[i] = 0f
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
        } else if (state[i] == 11) {
            val partner = meetPartner[i]
            if (partner in 0 until antCount && state[partner] == 11) {
                val desired = atan2(y[partner] - y[i], x[partner] - x[i]) - PI.toFloat() / 2f
                angle[i] += wrap(desired - angle[i]).coerceIn(-4f * dt, 4f * dt)
            }
            if (timer[i] > 1.25f) {
                state[i] = 2
                meetPartner[i] = -1
                timer[i] = 0f
            }
        } else if (state[i] == 9) {
            // 停步梳理触角：身体几乎静止，只轻微摆头。
            if (timer[i] > 1.55f) { state[i] = 2; timer[i] = 0f }
            angle[i] += sin(clock * 5f + seed[i]) * dt * 0.35f
        } else if (state[i] == 10) {
            // 原地环顾，左右交替转头后恢复行走。
            if (timer[i] > 1.45f) { state[i] = 2; timer[i] = 0f }
            angle[i] += sin(timer[i] * 4.2f + seed[i]) * dt * 1.8f
        } else {
            if (!fleeing) angle[i] += (Random.nextFloat() - 0.5f) * 1.7f * dt
            val edgeX = x[i] < area.left + 12f * dp || x[i] > area.right - 12f * dp
            val edgeY = y[i] < area.top + 12f * dp || y[i] > area.bottom - 12f * dp
            // 离场和搬运食物时必须允许主动越过底边，不能被边缘回避逻辑拉回键盘。
            if (state[i] != 4 && state[i] != 7 && state[i] != 13 && (edgeX || edgeY)) {
                val inward = atan2(area.centerY() - y[i], area.centerX() - x[i])
                angle[i] += wrap(inward - angle[i]).coerceIn(-2.8f * dt, 2.8f * dt)
            }
        }
        val target = when (state[i]) {
            1 -> 34f * dp
            12 -> 20f * dp
            3 -> 90f * dp
            4 -> 38f * dp
            6 -> 42f * dp
            7 -> 28f * dp
            13 -> 20f * dp
            5, 9, 10, 11, 14 -> 0f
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
        val ants = antSource ?: this
        if (centiState == 0) {
            centiTimer -= dt
            if (active && centipedeEnabled && centiTimer <= 0f) {
                hx[0] = area.left + area.width() * (0.2f + Random.nextFloat() * 0.6f)
                hy[0] = area.bottom + 14f * dp
                centiAngle = -PI.toFloat() / 2f
                centiSpeed = 0f
                centiAge = 0f
                centiState = 1
                trailStep = 1.6f * dp
                centiTarget = -1
                trailWrite = 0
                for (p in 0 until 256) {
                    val index = (256 - p) and 255
                    trailX[index] = hx[0]
                    trailY[index] = hy[0] + p * trailStep
                }
                for (k in 0 until 18) {
                    val distance = k * (centipedeLenDp * dp / 17f) / trailStep
                    val whole = distance.toInt()
                    val fraction = distance - whole
                    val aIndex = (trailWrite - whole + 512) and 255
                    val bIndex = (aIndex - 1 + 256) and 255
                    sx[k] = trailX[aIndex] + (trailX[bIndex] - trailX[aIndex]) * fraction
                    sy[k] = trailY[aIndex] + (trailY[bIndex] - trailY[aIndex]) * fraction
                    sa[k] = centiAngle
                }
            }
            return
        }
        centiAge += dt
        centiTimer += dt
        if (centiState == 1 && hy[0] < area.bottom - 28f * dp) {
            centiState = 2
            centiTimer = 0f
        }
        if (centiState == 2 && centiAge > 28f) {
            centiState = 8
            centiTimer = 0f
            holeX[antCount] = hx[0]
            holeY[antCount] = area.bottom - 2f * dp
            holeActive[antCount] = true
            spawnDirt(hx[0], area.bottom - 3f * dp, 10)
        }
        if (centiState == 9 && centiTimer > centiEatDuration) { centiState = 2; centiTimer = 0f; eatenAnt = -1 }
        if (centiState == 3 && centiTimer > 1.2f) {
            centiState = 2
            centiTimer = 0f
        }

        if (centiState == 2) {
            centiAngle += (Random.nextFloat() - 0.5f) * 1.1f * dt
            if (clock - lastTouch > 1.2f && Random.nextFloat() < dt * 0.035f) {
                centiState = 5 // 偶尔停下来探测
                centiTimer = 0f
            } else if (clock - lastTouch > 1.2f && Random.nextFloat() < dt * 0.16f) {
                var nearest = 135f * dp
                var found = -1
                for (i in 0 until ants.antCount) {
                    if (ants.state[i] != 2 && ants.state[i] != 5 && ants.state[i] != 9 && ants.state[i] != 10) continue
                    val d = hypot(ants.x[i] - hx[0], ants.y[i] - hy[0])
                    if (d < nearest) { nearest = d; found = i }
                }
                if (found >= 0) {
                    centiTarget = found
                    centiState = 6 // HUNT
                    centiTimer = 0f
                }
            }
        } else if (centiState == 5) {
            centiAngle += sin(clock * 2.8f) * dt * 0.25f
            if (centiTimer > 1.15f) {
                centiState = 2
                centiTimer = 0f
            }
        } else if (centiState == 6 || centiState == 7) {
            val targetAnt = centiTarget
            if (targetAnt !in 0 until ants.antCount || ants.state[targetAnt] == 0 || ants.state[targetAnt] == 4 || ants.state[targetAnt] == 14) {
                centiState = 2
                centiTarget = -1
                centiTimer = 0f
            } else {
                val dx = ants.x[targetAnt] - hx[0]
                val dy = ants.y[targetAnt] - hy[0]
                val distance = hypot(dx, dy)
                val desired = atan2(dy, dx)
                centiAngle += wrap(desired - centiAngle).coerceIn(
                    (if (centiState == 7) -9f else -5f) * dt,
                    (if (centiState == 7) 9f else 5f) * dt,
                )
                if (centiState == 6 && distance < 34f * dp) {
                    centiState = 7 // STRIKE：短促加速扑近
                    centiTimer = 0f
                } else if (centiState == 7 && distance < 19f * dp) {
                    if (Random.nextFloat() < eatChance.coerceIn(0f, 1f)) {
                        ants.state[targetAnt] = 14; ants.timer[targetAnt] = 0f; ants.speed[targetAnt] = 0f
                        eatenAnt = targetAnt; spawnBlood(ants.x[targetAnt], ants.y[targetAnt])
                        centiEatDuration = 2f + Random.nextFloat() * 0.8f
                        centiState = 9; centiTimer = 0f
                    } else {
                        ants.fleeAngle[targetAnt] = atan2(ants.y[targetAnt] - hy[0], ants.x[targetAnt] - hx[0])
                        ants.state[targetAnt] = 3; ants.timer[targetAnt] = 0f
                        centiState = 5; centiTimer = 0f; centiTarget = -1
                    }
                } else if (centiState == 7 && centiTimer > 0.62f) {
                    centiState = 5; centiTimer = 0f; centiTarget = -1
                } else if (centiTimer > 3.8f) {
                    centiState = 2
                    centiTimer = 0f
                    centiTarget = -1
                }
            }
        }

        if (centiState == 3) {
            centiAngle += wrap(centiFleeAngle - centiAngle).coerceIn(-8f * dt, 8f * dt)
        }
        if (centiState == 4 || centiState == 8) centiAngle += wrap(PI.toFloat() / 2f - centiAngle).coerceIn(-2f * dt, 2f * dt)
        val targetSpeed = when (centiState) {
            1 -> 38f * dp
            3 -> 110f * dp
            4, 8 -> 42f * dp
            5, 9 -> 0f
            6 -> 48f * dp
            7 -> 145f * dp
            else -> 30f * dp
        }
        val onKeyTop = onKey(hx[0], hy[0])
        val adjustedSpeed = targetSpeed * if (onKeyTop) 0.78f else 1f
        centiSpeed += (adjustedSpeed - centiSpeed) * min(1f, 4f * dt)
        hx[0] += cos(centiAngle) * centiSpeed * dt
        hy[0] += sin(centiAngle) * centiSpeed * dt
        updateCentipedeTrail()
        if ((centiState == 4 || centiState == 8) && sy[17] > area.bottom + 20f * dp) {
            centiState = 0
            holeActive[antCount] = false
            spawnDirt(hx[0], area.bottom - 2f * dp, 10, 60f)
            centiTimer = 8f + Random.nextFloat() * 8f
        }
    }

    /**
     * 将头部运动按固定弧长写入 256 点环形轨迹，再从轨迹等距采样 18 节身体。
     * 这样急转弯时尾部会沿真实路径跟随，而不是直线弹簧拉扯。
     */
    private fun updateCentipedeTrail() {
        val previousX = trailX[trailWrite]
        val previousY = trailY[trailWrite]
        val dx = hx[0] - previousX
        val dy = hy[0] - previousY
        val distance = hypot(dx, dy)
        if (distance >= trailStep) {
            val count = (distance / trailStep).toInt().coerceAtMost(32)
            for (step in 1..count) {
                val fraction = (step * trailStep / distance).coerceAtMost(1f)
                trailWrite = (trailWrite + 1) and 255
                trailX[trailWrite] = previousX + dx * fraction
                trailY[trailWrite] = previousY + dy * fraction
            }
        }
        for (k in 0 until 18) {
            val distance = k * (centipedeLenDp * dp / 17f) / trailStep
            val whole = distance.toInt()
            val fraction = distance - whole
            val aIndex = (trailWrite - whole + 512) and 255
            val bIndex = (aIndex - 1 + 256) and 255
            sx[k] = trailX[aIndex] + (trailX[bIndex] - trailX[aIndex]) * fraction
            sy[k] = trailY[aIndex] + (trailY[bIndex] - trailY[aIndex]) * fraction
        }
        for (k in 0 until 18) {
            val next = if (k == 0) 1 else k - 1
            sa[k] = atan2(sy[k] - sy[next], sx[k] - sx[next])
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
        if (centipedeOnly) return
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
        val ants = antSource ?: this
        val ride = ants.rideField[i] ?: this
        val k = ants.rideSegment[i].coerceIn(2, 15)
        ants.x[i] = ride.sx[k] - sin(ride.sa[k]) * 2f * dp
        ants.y[i] = ride.sy[k] + cos(ride.sa[k]) * 2f * dp
        ants.angle[i] = ride.sa[k]
        if (ants.timer[i] >= ants.rideDuration[i] || ride.centiState == 0) {
            ants.rideSegment[i] = -1
            ants.rideField[i] = null
            ants.fleeAngle[i] = ants.angle[i] + (if (Random.nextBoolean()) 1f else -1f) * PI.toFloat() / 2f
            ants.state[i] = 3
            ants.timer[i] = 0f
        }
    }

    private fun interact() {
        // 蚂蚁彼此靠近时短暂停步，像在碰触角交流。
        if (antSource == null) {
            for (i in 0 until antCount) {
                if (state[i] != 2) continue
                for (j in i + 1 until antCount) {
                    if (state[j] == 2 && hypot(x[i] - x[j], y[i] - y[j]) < 15f * dp) {
                        state[i] = 11; state[j] = 11
                        meetPartner[i] = j
                        meetPartner[j] = i
                        timer[i] = 0f; timer[j] = 0f
                        break
                    }
                }
            }
        }
        if (centiState == 0) return
        val ants = antSource ?: this
        // 蜈蚣头部或身体靠近蚂蚁时，蚂蚁总能及时闪避。
        for (i in 0 until ants.antCount) {
            if (ants.state[i] != 2 && ants.state[i] != 5 && ants.state[i] != 9 && ants.state[i] != 10) continue
            var nearX = sx[0]
            var nearY = sy[0]
            var nearest = hypot(ants.x[i] - nearX, ants.y[i] - nearY)
            for (k in 1 until 18) {
                val d = hypot(ants.x[i] - sx[k], ants.y[i] - sy[k])
                if (d < nearest) { nearest = d; nearX = sx[k]; nearY = sy[k] }
            }
            if (nearest < 18f * dp) {
                var bestSegment = 0
                var bestDistance = Float.MAX_VALUE
                for (k in 0 until 18) {
                    val d = hypot(ants.x[i] - sx[k], ants.y[i] - sy[k])
                    if (d < bestDistance) { bestDistance = d; bestSegment = k }
                }
                ants.dropCrumb(i)
                if (bestSegment >= 3 && Random.nextFloat() < 0.22f) {
                    ants.state[i] = 8
                    ants.rideSegment[i] = bestSegment
                    ants.rideDuration[i] = 3f + Random.nextFloat() * 3f
                    ants.rideField[i] = this
                    ants.timer[i] = 0f
                } else {
                    ants.fleeAngle[i] = atan2(ants.y[i] - nearY, ants.x[i] - nearX)
                    ants.state[i] = 3
                    ants.timer[i] = 0f
                }
            }
        }
    }

    fun draw(canvas: Canvas) {
        if (!enabled || fade <= 0.01f) return
        val alpha = (255f * fade).toInt().coerceIn(0, 255)
        if (!centipedeOnly) for (k in crumbAlive.indices) if (crumbAlive[k] && crumbCarrier[k] < 0) {
            fill.color = alphaColor(0xFFF3DDB0.toInt(), alpha)
            canvas.drawCircle(crumbX[k], crumbY[k], 2.6f * dp, fill)
            stroke.color = alphaColor(0xFFB8935A.toInt(), alpha)
            stroke.strokeWidth = 0.8f * dp
            canvas.drawCircle(crumbX[k], crumbY[k], 2.6f * dp, stroke)
        }
        drawBloodAndStains(canvas, alpha)
        if (centiState != 0) drawCentipede(canvas, alpha)
        for (i in 0 until antCount) if (state[i] != 0 && state[i] != 14) drawAnt(canvas, i, alpha)
        drawBurrowHoles(canvas, alpha)
        drawDirt(canvas, alpha)
    }

    private fun drawAnt(c: Canvas, i: Int, a: Int) {
        val keyBoost = if (onKey(x[i], y[i])) 1.08f else 1f
        val u = 2f * antSizeDp * dp * scale[i] * keyBoost / 100f
        c.save()
        c.translate(x[i], y[i])
        c.rotate(angle[i] * 180f / PI.toFloat() + 90f)
        c.scale(u, u)
        val body = antColors[i % antColors.size]
        val hi = antHighlights[i % antHighlights.size]

        // 柔和贴地阴影，让腹部与六足从键帽表面浮起。
        fill.color = alphaColor(0x52000000, a)
        oval.set(-13f, 34f, 13f, 47f)
        c.drawOval(oval, fill)

        // 六足三足步态：每条腿由股节和胫节组成，膝点按两段 IK 求解。
        for (p in 0..2) for (side in -1..1 step 2) {
            val phase = gait[i] * 6.2831855f + p * 2.0943951f + if (side < 0) PI.toFloat() else 0f
            val stride = sin(phase)
            val lift = stride.coerceAtLeast(0f) * 4f
            val hipY = (p - 1) * 8f
            val footX = side * (18f + stride * 4f)
            val footY = hipY + cos(phase) * 7f - lift
            drawIkLeg(c, side * 5f, hipY, footX, footY, 12f, 14f,
                if (side < 0) -1f else 1f, a, 2.2f)
        }

        // 腹部（后腹）、腹柄、胸部三段分明，保留高光和甲壳分节。
        fill.color = alphaColor(body, a)
        oval.set(-10f, 15f, 10f, 43f); c.drawOval(oval, fill)
        oval.set(-3.3f, 10f, 3.3f, 20f); c.drawRoundRect(oval, 3f, 3f, fill)
        oval.set(-8f, -8f, 8f, 15f); c.drawOval(oval, fill)
        oval.set(-5f, -6f, -1f, 10f)
        fill.color = alphaColor(hi, (a * 0.52f).toInt()); c.drawOval(oval, fill)
        fill.color = alphaColor(hi, (a * 0.32f).toInt())
        stroke.color = alphaColor(hi, (a * 0.42f).toInt())
        stroke.strokeWidth = 1f
        c.drawLine(-8f, 23f, 8f, 23f, stroke)
        c.drawLine(-9f, 32f, 9f, 32f, stroke)
        c.drawLine(-7f, 39f, 7f, 39f, stroke)

        // 头部、复眼、上颚和不断摆动的双触角。
        fill.color = alphaColor(body, a)
        oval.set(-9f, -29f, 9f, -12f); c.drawOval(oval, fill)
        for (side in -1..1 step 2) {
            fill.color = alphaColor(Color.BLACK, a)
            c.drawCircle(side * 6.5f, -22f, 2.2f, fill)
            fill.color = alphaColor(Color.WHITE, (a * 0.82f).toInt())
            c.drawCircle(side * 5.9f, -22.7f, 0.75f, fill)
            stroke.color = alphaColor(body, a)
            stroke.strokeWidth = 1.45f
            path.reset()
            path.moveTo(side * 3f, -27f)
            path.quadTo(side * 10f, -39f, side * (8f + sin(clock * 7f + seed[i]) * 2f), -45f)
            c.drawPath(path, stroke)
            if (state[i] == 11 && meetPartner[i] in 0 until antCount) {
                stroke.color = alphaColor(hi, (a * 0.8f).toInt())
                stroke.strokeWidth = 1.1f
                c.drawLine(side * 8f, -45f, side * 2f, -49f, stroke)
            }
            path.reset()
            path.moveTo(side * 3f, -13f)
            path.quadTo(side * 8f, -10f, side * 5f, -7f)
            c.drawPath(path, stroke)
        }
        if (state[i] == 7) {
            fill.color = alphaColor(0xFFF3DDB0.toInt(), a)
            c.drawCircle(0f, -49f, 3.2f, fill)
        }
        if (state[i] == 9) {
            // 梳理时抬起前足擦拭触角。
            stroke.color = alphaColor(0xFF2B211B.toInt(), a)
            stroke.strokeWidth = 2.5f
            val groom = sin(clock * 15f + seed[i]) * 5f
            c.drawLine(-5f, -3f, -12f, -20f + groom, stroke)
            c.drawLine(5f, -3f, 12f, -20f - groom, stroke)
        }
        c.restore()
    }

    private fun drawCentipede(c: Canvas, a: Int) {
        val keyBoost = if (onKey(hx[0], hy[0])) 1.06f else 1f
        val u = centipedeLenDp * dp * keyBoost / (18f * 14f)
        // 从尾到头绘制，前段压住后段连接处，逐节阴影增强立体感。
        for (k in 17 downTo 1) {
            c.save()
            c.translate(sx[k], sy[k])
            c.rotate(sa[k] * 180f / PI.toFloat() + 90f)
            c.scale(u, u)

            fill.color = alphaColor(0x52000000, a)
            oval.set(-13f, -3f, 14f, 12f)
            c.drawOval(oval, fill)

            // 每节左右一对步足，末节加长成为尾足；步态相位沿身体传播。
            for (side in -1..1 step 2) {
                val phase = clock * 11f - k * 0.72f + if (side < 0) PI.toFloat() else 0f
                val stride = sin(phase)
                val lift = stride.coerceAtLeast(0f) * 5f
                val tail = if (k == 17) 1.55f else 1f
                val footX = side * ((22f + lift) * tail)
                val footY = cos(phase) * 8f + sin(clock * 8f - k * 0.55f) * 2f
                drawIkLeg(c, side * 6f, 0f, footX, footY,
                    if (k == 17) 18f else 13f, if (k == 17) 25f else 16f,
                    if (side < 0) -1f else 1f, a, 2.5f)
            }

            fill.color = alphaColor(plates[k], a)
            oval.set(-12f, -7f, 12f, 7f)
            c.drawRoundRect(oval, 6f, 6f, fill)
            stroke.color = alphaColor(0xFF492014.toInt(), a)
            stroke.strokeWidth = 1.25f
            c.drawRoundRect(oval, 6f, 6f, stroke)
            fill.color = alphaColor(0x66FFFFFF, a)
            oval.set(-7f, -5f, 5f, -1f)
            c.drawOval(oval, fill)
            stroke.color = alphaColor(0xFF542313.toInt(), (a * 0.65f).toInt())
            stroke.strokeWidth = 0.8f
            c.drawLine(0f, -5f, 0f, 5f, stroke)
            c.restore()
        }


        // v2：额外四节逐渐收窄的尾节，末端步足形成拖尾。
        val tailDx = sx[17] - sx[16]
        val tailDy = sy[17] - sy[16]
        val tailAngle = atan2(tailDy, tailDx)
        val tailStepPx = centipedeLenDp * dp / 17f
        for (tailIndex in 1..N_TAIL) {
            val tx = sx[17] + cos(tailAngle) * tailStepPx * tailIndex
            val ty = sy[17] + sin(tailAngle) * tailStepPx * tailIndex
            val taper = (1f - tailIndex * 0.17f).coerceAtLeast(0.32f)
            c.save()
            c.translate(tx, ty)
            c.rotate(tailAngle * 180f / PI.toFloat() + 90f)
            c.scale(u * taper, u * taper)
            for (side in -1..1 step 2) {
                val phase = clock * 11f - (17 + tailIndex) * 0.72f + if (side < 0) PI.toFloat() else 0f
                val stride = sin(phase)
                drawIkLeg(c, side * 4.5f, 0f, side * (25f + stride * 4f), cos(phase) * 9f,
                    18f, 28f, if (side < 0) -1f else 1f, a, 2.4f * taper)
            }
            fill.color = alphaColor(plates[17], a)
            oval.set(-9f * taper, -5f * taper, 9f * taper, 5f * taper)
            c.drawRoundRect(oval, 4f * taper, 4f * taper, fill)
            c.restore()
        }

        // 尖尾：四节收束后以小型锥形尾尖结束。
        val tipX = sx[17] + cos(tailAngle) * tailStepPx * (N_TAIL + 0.78f)
        val tipY = sy[17] + sin(tailAngle) * tailStepPx * (N_TAIL + 0.78f)
        c.save()
        c.translate(tipX, tipY)
        c.rotate(tailAngle * 180f / PI.toFloat() + 90f)
        path.reset()
        path.moveTo(0f, -3.5f)
        path.quadTo(4f, 3f, 0f, 12f)
        path.quadTo(-4f, 3f, 0f, -3.5f)
        path.close()
        fill.color = alphaColor(0xFF6B3018.toInt(), a)
        c.drawPath(path, fill)
        c.restore()

        // 头部独立绘制：复眼、两根触角与一对毒颚。
        c.save()
        c.translate(sx[0], sy[0])
        c.rotate(centiAngle * 180f / PI.toFloat() + 90f)
        c.scale(u, u)
        fill.color = alphaColor(0x52000000, a)
        oval.set(-14f, -5f, 15f, 14f); c.drawOval(oval, fill)
        fill.color = alphaColor(0xFFA94A22.toInt(), a)
        oval.set(-13f, -12f, 13f, 10f)
        c.drawRoundRect(oval, 7f, 7f, fill)
        stroke.color = alphaColor(0xFF3A0F08.toInt(), a)
        stroke.strokeWidth = 1.5f
        c.drawRoundRect(oval, 7f, 7f, stroke)
        for (side in -1..1 step 2) {
            fill.color = alphaColor(0xFF1B0B06.toInt(), a)
            c.drawCircle(side * 8.5f, -5f, 2.3f, fill)
            fill.color = alphaColor(0xFFFFDCA0.toInt(), (a * 0.9f).toInt())
            c.drawCircle(side * 7.8f, -5.8f, 0.8f, fill)

            stroke.color = alphaColor(0xFF32100A.toInt(), a)
            stroke.strokeWidth = 1.5f
            path.reset()
            path.moveTo(side * 4f, -9f)
            path.quadTo(side * 12f, -20f, side * (10f + sin(clock * 6f + side) * 2f), -27f)
            c.drawPath(path, stroke)

            // 毒颚向前弯钩，头部受惊时张开幅度更大。
            path.reset()
            path.moveTo(side * 4f, 5f)
            path.quadTo(side * (12f + if (centiState == 3 || centiState == 7) 5f else 0f), 12f,
                side * 7f, 19f)
            path.quadTo(side * 4f, 21f, side * 3f, 16f)
            c.drawPath(path, stroke)
        }
        c.restore()
    }

    /** 两段腿骨的二维逆运动学：按目标足点解出膝/肘关节，不创建临时对象。 */
    private fun drawIkLeg(
        c: Canvas,
        hipX: Float,
        hipY: Float,
        footX: Float,
        footY: Float,
        upper: Float,
        lower: Float,
        bend: Float,
        alpha: Int,
        width: Float,
    ) {
        val dx = footX - hipX
        val dy = footY - hipY
        val rawDistance = hypot(dx, dy).coerceAtLeast(0.001f)
        val distance = rawDistance.coerceIn(
            abs(upper - lower) + 0.001f,
            upper + lower - 0.001f,
        )
        val ux = dx / rawDistance
        val uy = dy / rawDistance
        val along = (upper * upper - lower * lower + distance * distance) / (2f * distance)
        val height = sqrt((upper * upper - along * along).coerceAtLeast(0f))
        val kneeX = hipX + ux * along - uy * height * bend
        val kneeY = hipY + uy * along + ux * height * bend
        stroke.color = alphaColor(0xFF392014.toInt(), alpha)
        stroke.strokeWidth = width
        c.drawLine(hipX, hipY, kneeX, kneeY, stroke)
        c.drawLine(kneeX, kneeY, footX, footY, stroke)
        fill.color = alphaColor(0xFF21130D.toInt(), alpha)
        c.drawCircle(kneeX, kneeY, width * 0.62f, fill)
        c.drawCircle(footX, footY, width * 0.48f, fill)
    }


    private fun spawnDirt(px: Float, py: Float, count: Int, burstSpeedDp: Float = 45f) {
        repeat(count.coerceIn(1, dirtX.size)) {
            val p = particleCursor++ % dirtX.size
            dirtX[p] = px; dirtY[p] = py
            dirtVX[p] = (Random.nextFloat() - 0.5f) * burstSpeedDp * dp
            dirtVY[p] = -Random.nextFloat() * burstSpeedDp * dp - 12f * dp
            dirtLife[p] = 0.35f + Random.nextFloat() * 0.45f
        }
    }
    private fun spawnBlood(px: Float, py: Float) {
        repeat(15) {
            val p = particleCursor++ % bloodX.size
            bloodX[p] = px; bloodY[p] = py
            val a = Random.nextFloat() * 6.2831855f; val v = (22f + Random.nextFloat() * 88f) * dp
            bloodVX[p] = cos(a) * v; bloodVY[p] = sin(a) * v - 24f * dp
            bloodLife[p] = 0.42f + Random.nextFloat() * 0.55f
        }
        val p = stainCursor++ % stainX.size
        stainX[p] = px; stainY[p] = py; stainRadius[p] = (2f + Random.nextFloat() * 3f) * dp; stainLife[p] = 14f
    }
    private fun updateV2Particles(dt: Float) {
        for (i in dirtLife.indices) if (dirtLife[i] > 0f) {
            dirtLife[i] -= dt; dirtX[i] += dirtVX[i] * dt; dirtY[i] += dirtVY[i] * dt
            dirtVY[i] += 150f * dp * dt; dirtVX[i] *= 0.985f
        }
        for (i in bloodLife.indices) if (bloodLife[i] > 0f) {
            bloodLife[i] -= dt; bloodX[i] += bloodVX[i] * dt; bloodY[i] += bloodVY[i] * dt
            bloodVY[i] += 190f * dp * dt; bloodVX[i] *= 0.97f
        }
        for (i in stainLife.indices) if (stainLife[i] > 0f) stainLife[i] -= dt
    }
    private fun drawBurrowHoles(c: Canvas, a: Int) {
        for (i in holeActive.indices) if (holeActive[i]) {
            val px = holeX[i]; val py = holeY[i]
            fill.color = alphaColor(0x990D0906.toInt(), a)
            oval.set(px - 12f * dp, py - 4f * dp, px + 12f * dp, py + 5f * dp); c.drawOval(oval, fill)
            stroke.color = alphaColor(0xFFB58A58.toInt(), a); stroke.strokeWidth = 1.7f * dp
            oval.set(px - 14f * dp, py - 7f * dp, px + 14f * dp, py + 2f * dp); c.drawArc(oval, 180f, 180f, false, stroke)
        }
    }
    private fun drawDirt(c: Canvas, a: Int) {
        for (i in dirtLife.indices) if (dirtLife[i] > 0f) {
            val f = (dirtLife[i] / 0.8f).coerceIn(0f, 1f)
            fill.color = alphaColor(0xFF9A7046.toInt(), (a * f).toInt())
            c.drawCircle(dirtX[i], dirtY[i], (0.8f + f * 1.2f) * dp, fill)
        }
    }
    private fun drawBloodAndStains(c: Canvas, a: Int) {
        for (i in stainLife.indices) if (stainLife[i] > 0f) {
            val f = if (stainLife[i] > 6f) 1f else (stainLife[i] / 6f).coerceIn(0f, 1f)
            fill.color = alphaColor(0xFF8E1717.toInt(), (a * f * 0.7f).toInt())
            c.drawCircle(stainX[i], stainY[i], stainRadius[i], fill)
        }
        for (i in bloodLife.indices) if (bloodLife[i] > 0f) {
            val f = (bloodLife[i] / 0.9f).coerceIn(0f, 1f)
            fill.color = alphaColor(0xFFB51F24.toInt(), (a * f).toInt())
            c.drawCircle(bloodX[i], bloodY[i], (0.8f + f * 1.8f) * dp, fill)
        }
    }
    fun keyLiftFor(bounds: RectF): Float {
        if (!active || fade <= 0.01f) return 0f
        var lift = 0f
        for (i in holeActive.indices) if (holeActive[i]) {
            val dx = abs(bounds.centerX() - holeX[i]); val dy = abs(bounds.centerY() - holeY[i])
            if (dx < bounds.width() * 0.8f && dy < bounds.height() * 1.8f) {
                val p = (1f - dx / (bounds.width() * 0.8f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                lift = max(lift, (1.8f + sin(clock * 9f) * 0.5f) * dp * p)
            }
        }
        return lift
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
