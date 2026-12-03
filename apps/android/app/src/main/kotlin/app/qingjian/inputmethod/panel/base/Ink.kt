package app.qingjian.inputmethod.panel.base

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import app.qingjian.inputmethod.theme.Palette

/**
 * 五类特效面板共用的尺寸基准。仅统一视觉间距与控件尺寸，不承载任何业务状态。
 */
object PanelMetrics {
    const val CONTROL_ROW_DP = 52f
    const val CONTROL_HEIGHT_DP = 36f
    const val SECTION_GAP_DP = 16f
    const val CARD_RADIUS_DP = 14f
    const val GRID_CELL_HEIGHT_DP = 44f
    const val EFFECT_CARD_ROW_DP = 64f
    const val EFFECT_CARD_HEIGHT_DP = 56f
    const val EFFECT_CARD_RADIUS_DP = 11f
    const val CONTROL_GAP_DP = 8f
}

/** 面板共用的画笔：居中的字、图标、圆角块。尺寸参数都是 dp / sp，这里乘密度。 */
class Ink(val palette: Palette, val density: Float, val scaledDensity: Float = density) {
    private fun textSize(sp: Float) = sp * scaledDensity
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)

    fun dp(value: Float) = value * density

    /** Convert scalable text units to pixels; use dp() only for geometry. */
    fun sp(value: Float) = value * scaledDensity

    fun measure(value: String, sp: Float, bold: Boolean = false): Float {
        text.textSize = textSize(sp)
        text.isFakeBoldText = bold
        return text.measureText(value)
    }

    /** 以 ([cx], [cy]) 为中心画一行字；给了 [maxWidth] 就超宽截断加省略号。 */
    fun text(
        canvas: Canvas, value: String, sp: Float, color: Int, cx: Float, cy: Float,
        bold: Boolean = false, maxWidth: Float = 0f,
    ) {
        text.textSize = textSize(sp)
        text.color = color
        text.isFakeBoldText = bold
        val shown = if (maxWidth > 0f) {
            TextUtils.ellipsize(value, text, maxWidth, TextUtils.TruncateAt.END).toString()
        } else {
            value
        }
        canvas.drawText(shown, cx, cy - (text.descent() + text.ascent()) / 2, text)
    }

    /** 从 [x] 起往右画一行字（纵向以 [cy] 居中），超出 [right] 截断加省略号。 */
    fun textStart(canvas: Canvas, value: String, sp: Float, color: Int, x: Float, cy: Float, right: Float) {
        text.textSize = textSize(sp)
        text.color = color
        text.isFakeBoldText = false
        text.textAlign = Paint.Align.LEFT
        val shown = TextUtils.ellipsize(value, text, (right - x).coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        canvas.drawText(shown, x, cy - (text.descent() + text.ascent()) / 2, text)
        text.textAlign = Paint.Align.CENTER
    }

    fun icon(canvas: Canvas, icon: PanelIcons.Icon, cx: Float, cy: Float, sizeDp: Float, color: Int) {
        stroke.color = color
        PanelIcons.draw(canvas, icon, cx, cy, dp(sizeDp), stroke)
    }

    fun round(canvas: Canvas, rect: RectF, radiusDp: Float, color: Int) {
        fill.color = color
        canvas.drawRoundRect(rect, dp(radiusDp), dp(radiusDp), fill)
    }

    fun line(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, color: Int) {
        fill.color = color
        fill.strokeWidth = maxOf(1f, density * 0.6f)
        canvas.drawLine(x0, y0, x1, y1, fill)
    }
}
