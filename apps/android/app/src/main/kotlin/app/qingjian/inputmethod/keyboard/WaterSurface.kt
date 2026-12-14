package app.qingjian.inputmethod.keyboard

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 水面：键盘底部是一整片水，按键漂浮在水面上。
 *
 * 做法：
 *   · 水面是一张低分辨率的高度场（每格约 3.2dp），用波动方程逐步传播，因此波纹是真正"扩散"出去的：
 *     一圈圈向外传开、互相叠加、碰到边缘会被吸收、越传越弱
 *   · 渲染时按每格的坡度打光（光从左上来）：迎光面变亮、背光面变暗、陡的波峰有高光和泛白的浪花，
 *     再叠一层缓慢流动的水纹，画成位图后平滑放大铺满整个键盘
 *   · 每个按键是一个浮体：有浮力和阻尼的弹簧，随它脚下的水面高度上下浮动，
 *     并按水面坡度倾斜（左右旋转、前后压扁）；上下运动又会反过来推动水，所以涟漪是双向的
 *   · 按下按键：按键往水里一沉，水面在它脚下凹下去，凹陷向外扩散成一圈圈涟漪，
 *     周围的按键依次被波纹抬起、压低、晃动；松手时按键弹回，再激起一圈小波
 *   · 按键和水的接触处有柔和的阴影和一圈水线，刚被扰动时水线会向外扩一圈
 *
 * 用法见文件末尾。
 */
class WaterSurface(private val dp: Float) {
    var enabled = true
    val area = RectF()                          // 水面范围，一般就是整个键盘
    var topColor = 0xFF58BBDA.toInt()           // 水面上方的颜色
    var bottomColor = 0xFF1E6E9C.toInt()        // 水面下方（更深）的颜色
    var cellDp = 3.2f                           // 网格大小：越小越细腻，越耗性能
    var damping = 0.992f                        // 每步衰减，越小波纹消失得越快
    var rain = true                             // 偶尔落下小雨滴，水面不会死寂
    var bobDp = 1f                              // 水面起伏带动按键上下的幅度
    var tiltK = 1f                              // 水面坡度带动按键倾斜的幅度
    var keyRadiusDp = 10f                       // 按键圆角（画接触阴影和水线用）

    private companion object {
        const val STEP_HZ = 70f                 // 波动方程的固定步频，波速约 cell * 50dp/s
        const val SHADE_K = 4f
        const val FOAM_K = 3f
    }

    // ───────── 水面网格 ─────────
    private var gw = 0
    private var gh = 0
    private var cellX = 1f
    private var cellY = 1f
    private var cur = FloatArray(0)
    private var prv = FloatArray(0)
    private var pix = IntArray(0)
    private var bmp: Bitmap? = null
    private var dampX = FloatArray(0)
    private var dampY = FloatArray(0)
    private var tx1 = FloatArray(0); private var sa = FloatArray(0); private var ca = FloatArray(0)
    private var ty1 = FloatArray(0); private var sb = FloatArray(0); private var cb = FloatArray(0)
    private var acc = 0f
    private var clock = 0f
    private var rainT = 1.5f
    private val dst = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    // ───────── 按键浮体 ─────────
    private var kRect: List<RectF> = emptyList()
    private var kN = 0
    private var ky = FloatArray(0)              // 垂直位移（px，向下为正）
    private var kv = FloatArray(0)
    private var kSx = FloatArray(0)             // 脚下水面的坡度（dp / px）
    private var kSy = FloatArray(0)
    private var kRing = FloatArray(0)           // 水线向外扩散的动画
    private var pressed = BooleanArray(0)
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rf = RectF()

    // ───────── 对外接口 ─────────

    /** 键盘布局变化时调用（传入的是按键矩形的引用，按键位置变了会自动跟着变） */
    fun setKeys(list: List<RectF>) {
        kRect = list
        kN = list.size
        ky = FloatArray(kN); kv = FloatArray(kN); kSx = FloatArray(kN); kSy = FloatArray(kN)
        kRing = FloatArray(kN); pressed = BooleanArray(kN)
    }

    /** 手指按到第 i 个按键：按键沉入水里，水面凹陷并扩散出涟漪。pressure 0..1.5 */
    fun onKeyDown(i: Int, pressure: Float = 1f) {
        if (i < 0 || i >= kN) return
        pressed[i] = true
        kv[i] += 140f * dp * pressure
        kRing[i] = 1f
        val r = kRect[i]
        addBump(r.centerX(), r.centerY(), max(r.width(), r.height()) * 0.45f, -2.2f * pressure)
    }

    /** 手指松开：按键弹回水面，再激起一圈小波 */
    fun onKeyUp(i: Int) {
        if (i < 0 || i >= kN) return
        pressed[i] = false
        kv[i] -= 70f * dp
        kRing[i] = 0.7f
        val r = kRect[i]
        addBump(r.centerX(), r.centerY(), max(r.width(), r.height()) * 0.4f, 1.1f)
    }

    /** 手指点在水面上（按键之外）：泛起一圈较小的涟漪 */
    fun onTouch(x: Float, y: Float, strength: Float = 0.5f) {
        addBump(x, y, 9f * dp, -1.0f * strength)
    }

    /** 点 (x, y) 落在第几个按键上，没有返回 -1 */
    fun keyAt(x: Float, y: Float): Int {
        for (i in 0 until kN) if (kRect[i].contains(x, y)) return i
        return -1
    }

    /** 画按键前调用：把第 i 个按键随水面的浮动、倾斜应用到画布上（记得 save / restore） */
    fun applyKeyTransform(c: Canvas, i: Int) {
        if (i < 0 || i >= kN) return
        val r = kRect[i]
        val rot = (deg(atan(kSx[i] * tiltK)) * 0.8f).coerceIn(-10f, 10f)
        val sy = (1f + kSy[i] * 0.25f * tiltK).coerceIn(0.92f, 1.08f)
        c.translate(0f, ky[i])
        c.rotate(rot, r.centerX(), r.centerY())
        c.scale(1f, sy, r.centerX(), r.centerY())
    }

    fun keyDy(i: Int): Float = if (i in 0 until kN) ky[i] else 0f

    fun release() { enabled = false; bmp?.recycle(); bmp = null }

    // ───────── 工具 ─────────
    private fun deg(r: Float) = r * 57.29578f

    private fun hAt(px: Float, py: Float): Float {
        val xi = ((px - area.left) / cellX).toInt().coerceIn(1, gw - 2)
        val yi = ((py - area.top) / cellY).toInt().coerceIn(1, gh - 2)
        return cur[yi * gw + xi]
    }

    /** 在 (px, py) 加一个高斯形的起伏，sigmaPx 是半径，amp 以 dp 计，负数是凹陷 */
    private fun addBump(px: Float, py: Float, sigmaPx: Float, amp: Float) {
        if (gw == 0 || cur.isEmpty()) return
        val sxC = sigmaPx / cellX; val syC = sigmaPx / cellY
        val cx = (px - area.left) / cellX; val cy = (py - area.top) / cellY
        val x0 = max(1, (cx - 3f * sxC).toInt()); val x1 = min(gw - 2, (cx + 3f * sxC).toInt())
        val y0 = max(1, (cy - 3f * syC).toInt()); val y1 = min(gh - 2, (cy + 3f * syC).toInt())
        for (y in y0..y1) {
            val dy = (y - cy) / syC
            for (x in x0..x1) {
                val dx = (x - cx) / sxC
                cur[y * gw + x] += amp * dp * 0.5f * exp(-(dx * dx + dy * dy) * 0.5f) / dp * 1f
            }
        }
    }

    private fun ensureGrid(): Boolean {
        if (area.isEmpty) return false
        val nw = max(8, (area.width() / (cellDp * dp)).toInt())
        val nh = max(8, (area.height() / (cellDp * dp)).toInt())
        if (nw != gw || nh != gh || bmp == null) {
            gw = nw; gh = nh
            cur = FloatArray(gw * gh); prv = FloatArray(gw * gh); pix = IntArray(gw * gh)
            bmp?.recycle()
            bmp = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
            dampX = FloatArray(gw) { x -> edgeDamp(min(x, gw - 1 - x)) }       // 边缘吸收，波纹传到边缘不会弹回来
            dampY = FloatArray(gh) { y -> edgeDamp(min(y, gh - 1 - y)) }
            tx1 = FloatArray(gw); sa = FloatArray(gw); ca = FloatArray(gw)
            ty1 = FloatArray(gh); sb = FloatArray(gh); cb = FloatArray(gh)
            acc = 0f
        }
        cellX = area.width() / gw; cellY = area.height() / gh
        return true
    }

    private fun edgeDamp(edge: Int): Float = if (edge < 10) 0.88f + 0.12f * edge / 10f else 1f

    // ───────── 每帧更新 ─────────
    fun update(dt0: Float): Boolean {
        if (!enabled) return false
        val dt = min(max(dt0, 0f), 0.05f)
        clock += dt
        if (!ensureGrid()) return false

        if (rain) {                                                    // 偶尔落下一滴雨
            rainT -= dt
            if (rainT <= 0f) {
                rainT = 1.2f + Random.nextFloat() * 2.3f
                addBump(area.left + Random.nextFloat() * area.width(), area.top + Random.nextFloat() * area.height(),
                    5f * dp, -(0.4f + Random.nextFloat() * 0.5f))
            }
        }
        acc += dt
        val step = 1f / STEP_HZ
        var n = 0
        while (acc >= step && n < 4) { stepWave(); couple(); acc -= step; n++ }
        if (n == 4) acc = 0f

        updateKeys(dt)
        render()
        return true
    }

    /** 波动方程的一步：四邻居的平均减去上一步，再衰减 */
    private fun stepWave() {
        val w = gw
        val a = cur
        val b = prv
        for (y in 1 until gh - 1) {
            val row = y * w
            val dy = dampY[y] * damping
            for (x in 1 until w - 1) {
                val i = row + x
                b[i] = ((a[i - 1] + a[i + 1] + a[i - w] + a[i + w]) * 0.5f - b[i]) * dy * dampX[x]
            }
        }
        cur = b; prv = a
    }

    /** 按键上下运动会推动水：往下沉就把脚下的水压下去，往上浮就把水带起来 */
    private fun couple() {
        for (i in 0 until kN) {
            if (abs(kv[i]) > 6f * dp) {
                val r = kRect[i]
                addBump(r.centerX(), r.centerY(), max(r.width(), r.height()) * 0.35f, -kv[i] / dp * 0.0022f)
            }
        }
    }

    private fun updateKeys(dt: Float) {
        for (i in 0 until kN) {
            val r = kRect[i]
            val cx = r.centerX(); val cy = r.centerY()
            val ox = r.width() * 0.3f; val oy = r.height() * 0.3f
            val hC = hAt(cx, cy)
            val hL = hAt(cx - ox, cy); val hR = hAt(cx + ox, cy)
            val hU = hAt(cx, cy - oy); val hD = hAt(cx, cy + oy)
            val hLoc = (hC * 2f + hL + hR + hU + hD) / 6f
            val sx = (hR - hL) / (2f * ox)                              // 水面坡度（dp / px）
            val sy = (hD - hU) / (2f * oy)
            kSx[i] += (sx - kSx[i]) * min(1f, 12f * dt)
            kSy[i] += (sy - kSy[i]) * min(1f, 12f * dt)
            val swell = 0.35f * sin(clock * 1.1f + cx * 0.008f + cy * 0.012f)     // 水面缓慢的起伏，按键轻轻晃
            val target = -(hLoc * bobDp + swell * bobDp) * dp + (if (pressed[i]) 3f * dp else 0f)
            val acc2 = -260f * (ky[i] - target) - 9f * kv[i]            // 浮力 + 阻尼的弹簧
            kv[i] += acc2 * dt
            ky[i] += kv[i] * dt
            kRing[i] = max(0f, kRing[i] - 1.6f * dt)
        }
    }

    // ───────── 绘制 ─────────

    /** 给每格上色：底色随深度渐变，按坡度打光、加高光和浪花，再叠一层缓慢流动的水纹 */
    private fun render() {
        val b = bmp ?: return
        val w = gw; val h = gh
        val t = clock
        for (x in 0 until w) {
            tx1[x] = sin(x * 0.31f + t * 0.9f)
            sa[x] = sin(x * 0.2f + t * 0.3f); ca[x] = cos(x * 0.2f + t * 0.3f)
        }
        for (y in 0 until h) {
            ty1[y] = sin(y * 0.47f - t * 1.2f)
            sb[y] = sin(y * 0.2f + t * 0.3f); cb[y] = cos(y * 0.2f + t * 0.3f)
        }
        val lx = -0.6f; val ly = -0.8f                                  // 光从左上来
        for (y in 0 until h) {
            val f = y / (h - 1f)
            val br = lerp(Color.red(topColor), Color.red(bottomColor), f)
            val bg = lerp(Color.green(topColor), Color.green(bottomColor), f)
            val bb = lerp(Color.blue(topColor), Color.blue(bottomColor), f)
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val xl = if (x > 0) cur[i - 1] else cur[i]
                val xr = if (x < w - 1) cur[i + 1] else cur[i]
                val yu = if (y > 0) cur[i - w] else cur[i]
                val yd = if (y < h - 1) cur[i + w] else cur[i]
                val sx = xl - xr; val sy = yu - yd
                val d = ((sx * lx + sy * ly) * SHADE_K).coerceIn(-1f, 1f)
                val foam = min(1f, sqrt(sx * sx + sy * sy) * FOAM_K) * 26f
                val amb = (tx1[x] + ty1[y] + sa[x] * cb[y] + ca[x] * sb[y]) * 1.4f
                var r = br + d * 46f + amb + foam
                var g = bg + d * 46f + amb * 1.1f + foam
                var bl = bb + d * 38f + amb * 1.2f + foam
                if (d > 0.45f) {                                        // 迎光的陡坡：镜面高光
                    val sp = (d - 0.45f) / 0.55f
                    val s2 = sp * sp * 150f
                    r += s2; g += s2; bl += s2
                }
                pix[i] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(bl)
            }
        }
        b.setPixels(pix, 0, w, 0, 0, w, h)
    }

    private fun lerp(a: Int, b: Int, t: Float) = a + (b - a) * t
    private fun clamp(v: Float): Int = if (v < 0f) 0 else if (v > 255f) 255 else v.toInt()

    /** 画水面。最先画，在所有东西下面 */
    fun drawWater(c: Canvas) {
        val b = bmp ?: return
        if (!enabled) return
        dst.set(area)
        c.drawBitmap(b, null, dst, bmpPaint)
    }

    /** 画按键和水面接触处的阴影、水线。画在水面之后、按键之前 */
    fun drawKeyContact(c: Canvas) {
        if (!enabled) return
        val rad = keyRadiusDp * dp
        for (i in 0 until kN) {
            val r = kRect[i]
            val lift = -ky[i]                                           // 按键被抬得越高，影子离得越远越淡
            val off = 2.5f * dp + lift * 0.3f
            for (layer in 0..2) {                                       // 三层由大到小的半透明，模拟柔和的影子
                val grow = (3 - layer) * 1.4f * dp
                rf.set(r.left - grow, r.top - grow + off, r.right + grow, r.bottom + grow + off)
                fillP.color = (0x1C + layer * 0x0C) shl 24
                c.drawRoundRect(rf, rad + grow, rad + grow, fillP)
            }
            rf.set(r.left - 1f * dp, r.top - 1f * dp + ky[i] * 0.3f, r.right + 1f * dp, r.bottom + 1f * dp + ky[i] * 0.3f)
            strokeP.color = 0x55FFFFFF; strokeP.strokeWidth = 1.1f * dp                // 水线
            c.drawRoundRect(rf, rad + dp, rad + dp, strokeP)
            val ring = kRing[i]
            if (ring > 0.02f) {                                         // 刚被扰动时，水线向外扩一圈
                val e = 2f * dp + (1f - ring) * 11f * dp
                rf.set(r.left - e, r.top - e, r.right + e, r.bottom + e)
                strokeP.color = ((ring * 0x66).toInt() shl 24) or 0xFFFFFF
                strokeP.strokeWidth = 1.3f * dp
                c.drawRoundRect(rf, rad + e, rad + e, strokeP)
            }
        }
    }
}

/* ═════════════ 使用 ═════════════

private val water = WaterSurface(dp)

// 布局变化时（onSizeChanged）：水面铺满整个键盘，按键矩形传进去
water.area.set(0f, 0f, w.toFloat(), h.toFloat())
water.setKeys(keys.map { it.rect })
// 想让水面颜色和主题一致：water.topColor / water.bottomColor

// onDraw：先水面，再接触阴影，再按键（应用浮动），最后其他特效
val wMoving = water.update(dt)                       // dt 单位秒
water.drawWater(canvas)
water.drawKeyContact(canvas)
keys.forEachIndexed { i, k ->
    canvas.save()
    water.applyKeyTransform(canvas, i)               // 按键随水面上下浮动、左右倾斜、前后压扁
    // ... 画按键 ...
    canvas.restore()
}
if (moving || wMoving) postInvalidateOnAnimation()

// 触摸
ACTION_DOWN: val i = water.keyAt(e.x, e.y); if (i >= 0) water.onKeyDown(i) else water.onTouch(e.x, e.y)
ACTION_UP / ACTION_CANCEL: water.onKeyUp(downIndex)

// 可调
water.damping = 0.995f      // 波纹持续更久
water.bobDp = 1.5f          // 按键浮动更明显
water.tiltK = 1.5f          // 按键倾斜更明显
water.cellDp = 4f           // 网格更粗，更省性能（低端机建议 4 ~ 5）
water.rain = false          // 关掉随机雨滴

══════════════════════════════════════════ */
