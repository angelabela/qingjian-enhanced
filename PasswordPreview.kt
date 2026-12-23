package com.example.keyboard   // 改成你的包名

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.max
import kotlin.math.min

/*
 * 密码框里，应用自己的输入框显示的是圆点，但输入法是知道你按了什么的。
 * 所以可以在输入法自己的候选栏里显示明文，让用户确认有没有打错；这个显示只存在输入法窗口里，应用那边仍然是圆点。
 *
 * 做法分三块：
 *   PasswordGuard       判断是不是密码框、保存已输入的字符、保证用完就清掉
 *   SecureBuffer        用 CharArray 存，清除时逐个写成 0（String 清不掉，所以不用 String 存）
 *   PasswordPreviewBar  候选栏位置上的一条显示栏：明文、最后一个字符、或者全部隐藏，可以点眼睛切换
 */

/** 可以清除的字符缓冲区 */
class SecureBuffer {
    private var a = CharArray(64)
    var length = 0
        private set

    operator fun get(i: Int): Char = a[i]

    fun setFrom(s: CharSequence) {
        clear()
        ensure(s.length)
        for (i in s.indices) a[i] = s[i]
        length = s.length
    }

    fun insert(at: Int, s: CharSequence) {
        val p = at.coerceIn(0, length)
        ensure(length + s.length)
        System.arraycopy(a, p, a, p + s.length, length - p)
        for (i in s.indices) a[p + i] = s[i]
        length += s.length
    }

    fun deleteRange(from: Int, to: Int) {
        val f = from.coerceIn(0, length)
        val t = to.coerceIn(f, length)
        System.arraycopy(a, t, a, f, length - t)
        java.util.Arrays.fill(a, length - (t - f), length, '\u0000')
        length -= (t - f)
    }

    fun clear() {
        java.util.Arrays.fill(a, 0, a.size, '\u0000')
        length = 0
    }

    private fun ensure(n: Int) {
        if (n <= a.size) return
        val b = CharArray(max(n, a.size * 2))
        System.arraycopy(a, 0, b, 0, length)
        java.util.Arrays.fill(a, '\u0000')
        a = b
    }
}

/** 显示方式：全部明文 / 只显示刚输入的最后一个字符 / 全部隐藏 */
enum class RevealMode { SHOW, LAST_ONLY, HIDE }

class PasswordGuard {
    companion object {
        /** 是不是密码框（含网页密码、数字密码）。VISIBLE_PASSWORD 应用自己已经显示明文，也当敏感处理 */
        fun isPassword(info: EditorInfo?): Boolean {
            val t = info?.inputType ?: return false
            val v = t and InputType.TYPE_MASK_VARIATION
            return when (t and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT ->
                    v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                        v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }
        const val IDLE_CLEAR_MS = 90_000L          // 这么久没有操作，自动清掉
    }

    val text = SecureBuffer()
    var cursor = 0
        private set
    var active = false
        private set
    var partial = false                            // 读不到输入框的内容、又在中间移动过光标时，前面的内容不完整
        private set
    var lastChange = 0L
        private set

    /** null：还没验证；true：输入框能返回真实内容；false：返回的是圆点或读不到，只能靠自己记录 */
    private var trusted: Boolean? = null
    private var expect: String? = null
    private var lastTouch = 0L

    /** 切换到新的输入框时调用 */
    fun begin(password: Boolean) {
        wipe()
        active = password
        trusted = null
        lastTouch = System.currentTimeMillis()
    }

    /** 离开输入框、锁屏、超时时调用：清掉所有字符 */
    fun end() { wipe(); active = false }

    private fun wipe() { text.clear(); cursor = 0; partial = false; expect = null }

    /** 输入法每提交一段字符之后调用（先 commitText，再调这个） */
    fun onCommit(s: CharSequence) {
        if (!active) return
        text.insert(cursor, s)
        cursor += s.length
        expect = s.toString()
        touch()
    }

    /** 退格 */
    fun onBackspace() {
        if (!active || cursor <= 0) return
        text.deleteRange(cursor - 1, cursor)
        cursor -= 1
        touch()
    }

    /** onUpdateSelection 里调用。读不到内容时，光标被点到别处，就标记前面的内容不完整 */
    fun onSelectionChanged(newSelStart: Int, newSelEnd: Int) {
        if (!active) return
        if (trusted == false && newSelStart != cursor && newSelStart == newSelEnd) partial = true
    }

    /** 从输入框读取真实内容校正（能读到的话以输入框为准）。每次提交、光标变化之后调用 */
    fun refresh(ic: InputConnection?) {
        if (!active || ic == null) return
        val before = ic.getTextBeforeCursor(128, 0)
        val after = ic.getTextAfterCursor(128, 0)
        if (trusted == null) {                                       // 第一次：验证输入框返回的是不是真实内容
            val e = expect
            if (e != null && before != null) trusted = before.endsWith(e)
        }
        expect = null
        if (trusted == true && before != null && after != null) {
            text.setFrom(StringBuilder(before).append(after))
            cursor = before.length
            partial = false
        }
        touch()
    }

    private fun touch() { lastChange = System.currentTimeMillis(); lastTouch = lastChange }

    /** 定时检查（比如每秒一次，或在界面刷新时顺便调用）：长时间没有操作就清掉 */
    fun tickIdle() {
        if (active && text.length > 0 && System.currentTimeMillis() - lastTouch > IDLE_CLEAR_MS) wipe()
    }
}

/**
 * 密码明文的绘制器：只管把明文画到一块区域里，它不是 View。
 * 你现有的 Canvas 候选栏 / 拼音栏可以直接调用它，在密码框里把"拼音行"画成明文：
 * 不用再加一个 View，字体、位置、动画都和原来的拼音行一致。
 *   · 等宽字体，每个字符一格，容易数位数
 *   · 数字蓝色、字母白色、符号橙色；容易混淆的 l I 1 O 0 o | 下面加一条细线
 *   · 左边显示位数，右边是眼睛：点一下在"明文 / 只显示最后一个 / 全部隐藏"之间切换
 */
class PasswordPainter(private val dp: Float) {
    var mode = RevealMode.SHOW
    var onModeChanged: ((RevealMode) -> Unit)? = null
    var rightReserveDp = 52f                        // 右边留给眼睛的宽度；如果你的拼音行右边还有"展开"箭头，把这个调大，免得挤在一起
    var textSizeDp = 20f                            // 字号固定，内容变长时向左滚动，不会缩小
    var leftReserveDp = 64f                         // 左边"N 位"标签占的宽度

    // 颜色：默认是深色背景用的；放在浅色的候选胶囊里时调用 useLightTheme()
    var cLetter = Color.WHITE
    var cDigit = 0xFF64B5F6.toInt()
    var cSymbol = 0xFFFFB74D.toInt()
    var cDim = Color.argb(160, 255, 255, 255)       // 标签、省略号、易混字符的下划线
    var cBullet = Color.argb(200, 255, 255, 255)
    var cEye = Color.argb(220, 255, 255, 255)
    var cCaret = 0xFF34C759.toInt()

    fun useLightTheme() {
        cLetter = 0xFF5A3420.toInt(); cDigit = 0xFF1565C0.toInt(); cSymbol = 0xFFD84315.toInt()
        cDim = 0xFF8A6A55.toInt(); cBullet = 0xFF5A3420.toInt(); cEye = 0xFF5A3420.toInt(); cCaret = 0xFF2E9E4F.toInt()
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * dp; color = Color.argb(160, 255, 255, 255) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1.5f * dp }
    private val one = CharArray(1)
    private val confusable = "lI1O0o|"

    /** 画在 (l, t)-(r, b) 这块区域里。返回"多少毫秒后还需要重画一次"，0 表示不用；调用方用 postInvalidateDelayed 安排 */
    fun drawIn(c: Canvas, l: Float, t: Float, r: Float, b: Float, g: PasswordGuard): Long {
        c.save()
        c.translate(l, t)
        c.clipRect(0f, 0f, r - l, b - t)
        val next = draw(c, r - l, b - t, g)
        c.restore()
        return next
    }

    /** 画在 (0,0)-(w,h) 里 */
    fun draw(c: Canvas, w: Float, h: Float, g: PasswordGuard): Long {
        g.tickIdle()
        paint.textSize = textSizeDp * dp
        val txt = g.text
        val cy = h / 2f
        val baseline = cy - (paint.descent() + paint.ascent()) / 2f
        val leftPad = leftReserveDp * dp
        val rightPad = rightReserveDp * dp
        val cell = paint.measureText("M") + 3f * dp

        small.textAlign = Paint.Align.LEFT
        small.color = cDim
        c.drawText(if (txt.length == 0) "密码" else "${txt.length} 位", 14f * dp, cy - (small.descent() + small.ascent()) / 2f, small)

        val area = w - leftPad - rightPad
        val start = if (g.partial) 1 else 0
        val caretX = (g.cursor + start) * cell
        val shift = max(0f, caretX - area + cell)                         // 内容太长时向左滚动，让光标始终可见
        c.save()
        c.clipRect(leftPad, 0f, w - rightPad, h)
        val recent = System.currentTimeMillis() - g.lastChange < 1200
        if (g.partial) { paint.color = cDim; c.drawText("…", leftPad + cell / 2f - shift, baseline, paint) }
        for (i in 0 until txt.length) {
            val x = leftPad + (i + start) * cell + cell / 2f - shift
            if (x < leftPad - cell || x > w) continue
            val ch = txt[i]
            val show = when (mode) {
                RevealMode.SHOW -> true
                RevealMode.LAST_ONLY -> i == g.cursor - 1 && recent
                RevealMode.HIDE -> false
            }
            if (show) {
                paint.color = when {
                    ch.isDigit() -> cDigit
                    ch.isLetter() -> cLetter
                    else -> cSymbol
                }
                one[0] = ch
                c.drawText(one, 0, 1, x, baseline, paint)
                if (ch in confusable) {
                    line.color = cDim
                    c.drawLine(x - cell * 0.35f, baseline + 4f * dp, x + cell * 0.35f, baseline + 4f * dp, line)
                }
            } else {
                paint.color = cBullet
                c.drawCircle(x, cy, 4f * dp, paint)
            }
        }
        line.color = cCaret
        val cx = leftPad + (g.cursor + start) * cell - shift
        c.drawLine(cx, cy - 12f * dp, cx, cy + 12f * dp, line)
        c.restore()

        drawEye(c, w - rightPad / 2f, cy)

        if (!g.active || txt.length == 0) return 0L
        return if (mode == RevealMode.LAST_ONLY && recent) 200L else 1000L      // 1 秒一次，用来触发超时自动清除
    }

    private fun drawEye(c: Canvas, cx: Float, cy: Float) {
        line.color = cEye
        val w = 10f * dp
        val h = if (mode == RevealMode.HIDE) 0f else 6f * dp
        c.drawLine(cx - w, cy, cx - w / 2f, cy - h, line); c.drawLine(cx - w / 2f, cy - h, cx + w / 2f, cy - h, line); c.drawLine(cx + w / 2f, cy - h, cx + w, cy, line)
        c.drawLine(cx - w, cy, cx - w / 2f, cy + h, line); c.drawLine(cx - w / 2f, cy + h, cx + w / 2f, cy + h, line); c.drawLine(cx + w / 2f, cy + h, cx + w, cy, line)
        if (mode != RevealMode.HIDE) { paint.color = cEye; c.drawCircle(cx, cy, 2.5f * dp, paint) }
        if (mode == RevealMode.LAST_ONLY) { small.textAlign = Paint.Align.CENTER; c.drawText("1", cx, cy + 20f * dp, small) }
    }

    /** 点击处理：x 是相对区域左边的坐标，w 是区域宽度。点在眼睛上就切换显示方式，返回 true 表示已处理 */
    fun onTap(x: Float, w: Float): Boolean {
        if (x < w - rightReserveDp * dp) return false
        mode = when (mode) { RevealMode.SHOW -> RevealMode.LAST_ONLY; RevealMode.LAST_ONLY -> RevealMode.HIDE; RevealMode.HIDE -> RevealMode.SHOW }
        onModeChanged?.invoke(mode)
        return true
    }
}

/** 单独一条显示栏（如果你不想改现有的拼音行，可以把这个 View 放在候选栏的位置）。里面就是上面的绘制器 */
class PasswordPreviewBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density
    val painter = PasswordPainter(dp)
    private var guard: PasswordGuard? = null

    fun bind(g: PasswordGuard) { guard = g; invalidate() }
    fun refresh() { invalidate() }

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(resolveSize(suggestedMinimumWidth, w), resolveSize((46f * dp).toInt(), h))
    }

    override fun onDraw(c: Canvas) {
        val g = guard ?: return
        val next = painter.draw(c, width.toFloat(), height.toFloat(), g)
        if (next > 0) postInvalidateDelayed(next)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_UP && painter.onTap(e.x, width.toFloat())) invalidate()
        return true
    }
}

/* ═════════════ 接入 ═════════════

★ 推荐用法：直接在候选栏里显示（CandidateBarView.setPasswordMode）。下面的 candidateBar 就是它；
  passwordBar / passwordPainter 两种旧方式只在你不想改候选栏时才需要。

private val guard = PasswordGuard()
private lateinit var passwordBar: PasswordPreviewBar          // 方式一：单独一条栏，和候选栏放在同一个位置；方式二见下面

// 方式二（推荐，拼音行的位置不变）：在你的 Canvas 候选栏 / 拼音栏里，画拼音行的地方改成：
//   if (guard.active) {
//       val next = passwordPainter.drawIn(c, pinyinRect.left, pinyinRect.top, pinyinRect.right, pinyinRect.bottom, guard)
//       if (next > 0) postInvalidateDelayed(next)
//   } else drawComposingText(c)
//   候选行：密码模式下不画候选（或者只画一个"清空"）
//   点击：if (guard.active && pinyinRect.contains(x, y) && passwordPainter.onTap(x - pinyinRect.left, pinyinRect.width())) { invalidate(); return true }

override fun onCreate() {
    super.onCreate()
    // 锁屏时清掉
    registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { guard.end(); candidateBar.refreshPassword() } },
        IntentFilter(Intent.ACTION_SCREEN_OFF))
}

override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
    super.onStartInputView(info, restarting)
    val pw = PasswordGuard.isPassword(info)
    guard.begin(pw)
    candidateBar.setPasswordMode(if (pw) guard else null)     // 候选栏整条显示密码明文（CandidateBarView 里已经有密码模式）
    pinyinRow.visibility = if (pw) View.GONE else View.VISIBLE   // 拼音行不用了：密码直接提交，没有组词
    // 键盘窗口禁止截屏和录屏，免得明文被录下来（大多数机型有效）
    window.window?.let { if (pw) it.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else it.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    sensitiveMode = pw                                        // 下面"必须关掉的功能"都看这个开关
}

// 所有按键提交文字的地方
fun commitKeyText(text: CharSequence) {
    val ic = currentInputConnection ?: return
    ic.commitText(text, 1)
    if (guard.active) { guard.onCommit(text); guard.refresh(ic); candidateBar.refreshPassword() }
}

fun onBackspaceKey() {
    val ic = currentInputConnection ?: return
    ic.deleteSurroundingText(1, 0)
    if (guard.active) { guard.onBackspace(); guard.refresh(ic); candidateBar.refreshPassword() }
}

override fun onUpdateSelection(os: Int, oe: Int, ns: Int, ne: Int, cs: Int, ce: Int) {
    super.onUpdateSelection(os, oe, ns, ne, cs, ce)
    if (guard.active) { guard.onSelectionChanged(ns, ne); guard.refresh(currentInputConnection); candidateBar.refreshPassword() }
}

override fun onFinishInputView(finishingInput: Boolean) {
    guard.end(); candidateBar.refreshPassword()                        // 离开输入框就清掉
    super.onFinishInputView(finishingInput)
}

// ★ sensitiveMode 为 true 时，必须关掉这些（否则明文会漏到别处）：
//   · 拼音组词（composing）：密码直接提交，不走候选
//   · 联想、预测、云端请求：不把密码送出去
//   · 个人词库 / n-gram / 选择次数的学习：不学
//   · 剪贴板历史：密码框里的复制不记录；ClipClassifier、ClipSource 都不要处理
//   · 日志：不打印任何输入内容
//   · 表情、符号候选、验证码提示：不显示
//   · 自动配对（PairEngine）：传 enabled = false，免得密码里输入 ( 变成 ()

══════════════════════════════════════════ */
