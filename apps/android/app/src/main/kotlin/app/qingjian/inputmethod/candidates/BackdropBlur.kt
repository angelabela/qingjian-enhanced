package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * API 31+ real backdrop blur for the toolbar glass capsule.
 * The recorder must draw only content behind the capsule, never the capsule itself.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class BackdropBlur(private val dp: (Float) -> Float) {
    var magnify: Float = 1.06f

    private val node = RenderNode("qingjian-glass-backdrop").apply {
        setRenderEffect(
            RenderEffect.createBlurEffect(dp(8f), dp(8f), Shader.TileMode.MIRROR)
        )
    }

    fun draw(
        canvas: Canvas,
        pill: RectF,
        viewW: Int,
        viewH: Int,
        record: (Canvas) -> Unit,
    ) {
        if (!canvas.isHardwareAccelerated || viewW <= 0 || viewH <= 0) return

        val margin = dp(26f)
        val l = maxOf(0f, pill.left - margin).toInt()
        val t = maxOf(0f, pill.top - margin).toInt()
        val r = minOf(viewW.toFloat(), pill.right + margin).toInt()
        val b = minOf(viewH.toFloat(), pill.bottom + margin).toInt()
        val w = r - l
        val h = b - t
        if (w <= 0 || h <= 0) return

        node.setPosition(l, t, r, b)
        node.setPivotX(pill.centerX() - l)
        node.setPivotY(pill.centerY() - t)
        node.setScaleX(magnify)
        node.setScaleY(magnify)

        val recording = node.beginRecording(w, h)
        try {
            recording.translate(-l.toFloat(), -t.toFloat())
            record(recording)
        } finally {
            node.endRecording()
        }
        canvas.drawRenderNode(node)
    }
}
