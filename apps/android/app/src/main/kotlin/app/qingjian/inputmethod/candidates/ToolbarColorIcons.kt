package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.LinearGradient
import android.graphics.Shader
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon

/** Flat pastel toolbar glyphs with restrained gradient fill and soft ambient lift. */
internal object ToolbarColorIcons {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val bounds = RectF()
    private lateinit var canvas: Canvas
    private val supported = setOf(
        Icon.MIC, Icon.EMOJI, Icon.KEYBOARD, Icon.CLIPBOARD, Icon.TRANSLATE,
        Icon.SYMBOLS, Icon.DOWNLOAD, Icon.CLOUD, Icon.AI_CHAT, Icon.RESIZE,
        Icon.PHRASES, Icon.GLOBE, Icon.SETTINGS, Icon.CAMERA, Icon.WIFI, Icon.HIDE,
    )

    fun supports(icon: Icon): Boolean = icon in supported

    fun draw(target: Canvas, icon: Icon, cx: Float, cy: Float, size: Float) {
        canvas = target
        val save = canvas.save()
        val scale = size / 24f
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(scale, scale)
        when (icon) {
            Icon.MIC -> { fill(0xFF65B7F3.toInt()); round(9f,3f,15f,15f,3f); stroke(0xFF398FE0.toInt(),2f); arc(5f,5f,19f,19f,0f,180f); line(12f,18f,12f,21f); line(8.5f,21f,15.5f,21f) }
            Icon.EMOJI -> { fill(0xFFFFD36B.toInt()); circle(12f,12f,9f); stroke(0xFF95664C.toInt(),1.7f); circle(9f,10f,.65f); circle(15f,10f,.65f); path.reset(); path.moveTo(8f,13.5f); path.quadTo(12f,18f,16f,13.5f); drawPath() }
            Icon.KEYBOARD -> { fill(0xFF579FEA.toInt()); round(2.5f,5f,21.5f,19f,3f); fill(0xFFE4F2FF.toInt()); for(y in listOf(8f,12f)) for(x in listOf(6f,10f,14f,18f)) round(x-1f,y-.8f,x+1f,y+.8f,.5f); round(8f,16f,16f,17.2f,.6f) }
            Icon.CLIPBOARD -> { fill(0xFF65B9EF.toInt()); round(5f,5f,19f,21f,2.5f); fill(0xFF398FE0.toInt()); round(9f,3f,15f,7f,1.2f); stroke(0xFFFFFFFF.toInt(),1.5f); line(8f,11f,16f,11f); line(8f,15f,15f,15f) }
            Icon.TRANSLATE -> { fill(0xFF55A9EA.toInt()); round(2f,4f,14f,18f,3f); fill(0xFF9C83E9.toInt()); round(10f,7f,22f,20f,3f); stroke(0xFFFFFFFF.toInt(),1.4f); line(5f,8f,11f,8f); line(8f,7f,8f,13f); line(14f,12f,19f,12f); line(16.5f,10f,16.5f,17f) }
            Icon.SYMBOLS -> { fill(0xFFFFA66F.toInt()); round(3f,3f,21f,21f,5f); stroke(0xFFFFFFFF.toInt(),2f); line(9f,6f,7f,18f); line(16f,6f,14f,18f); line(5f,10f,19f,10f); line(4f,14f,18f,14f) }
            Icon.DOWNLOAD -> {
                // 清爽的下载托盘：浅薄荷底板 + 独立箭头，避免旧圆形徽章显得厚重。
                fill(0xFFDDF5EA.toInt()); round(3f,3f,21f,21f,6f)
                stroke(0xFF269B70.toInt(),2.1f)
                line(12f,6f,12f,15f); line(8.5f,11.5f,12f,15f); line(15.5f,11.5f,12f,15f)
                line(7f,18f,17f,18f)
            }
            Icon.CLOUD, Icon.AI_CHAT -> { fill(0xFF65BFE6.toInt()); round(3f,6f,19f,18f,4f); stroke(0xFFFFFFFF.toInt(),1.5f); line(7f,10f,14f,10f); line(7f,13.5f,13f,13.5f); fill(0xFFFFD36B.toInt()); path.reset(); path.moveTo(19f,2f); path.lineTo(20.2f,5f); path.lineTo(23f,6f); path.lineTo(20.2f,7f); path.lineTo(19f,10f); path.lineTo(17.8f,7f); path.lineTo(15f,6f); path.lineTo(17.8f,5f); path.close(); drawPath() }
            Icon.RESIZE -> { fill(0xFF9C83E9.toInt()); round(3f,3f,21f,21f,5f); stroke(0xFFFFFFFF.toInt(),2f); line(12f,5f,12f,19f); line(8f,9f,12f,5f); line(16f,9f,12f,5f); line(8f,15f,12f,19f); line(16f,15f,12f,19f) }
            Icon.PHRASES -> { fill(0xFFF19AB7.toInt()); round(3f,4f,21f,18f,4f); path.reset(); path.moveTo(7f,17f); path.lineTo(6f,21f); path.lineTo(12f,17f); path.close(); drawPath(); stroke(0xFFFFFFFF.toInt(),1.5f); line(7f,9f,17f,9f); line(7f,13f,14f,13f) }
            Icon.GLOBE -> { fill(0xFF65BFA6.toInt()); circle(12f,12f,9f); stroke(0xFFFFFFFF.toInt(),1.4f); oval(7f,3f,17f,21f); line(3f,12f,21f,12f) }
            Icon.SETTINGS -> { fill(0xFF9CA9C8.toInt()); circle(12f,12f,8.5f); fill(0xFFFFFFFF.toInt()); circle(12f,12f,3.1f) }
            Icon.CAMERA -> { fill(0xFFA88BEF.toInt()); round(3f,7f,21f,19f,3f); round(8f,4f,16f,8f,1.5f); fill(0xFFF5F0FF.toInt()); circle(12f,13f,4f); fill(0xFF826DDA.toInt()); circle(12f,13f,2.2f) }
            Icon.WIFI -> {
                // 信号弧线放在浅蓝圆角底板上，三层弧线与中心节点更容易一眼识别。
                fill(0xFFE1EEFF.toInt()); round(3f,3f,21f,21f,6f)
                stroke(0xFF397FCB.toInt(),1.9f)
                arc(5f,5f,19f,19f,225f,90f)
                arc(8f,8f,16f,16f,225f,90f)
                fill(0xFF397FCB.toInt()); circle(12f,17.5f,1.45f)
            }
            Icon.HIDE -> { fill(0xFF9AA8C8.toInt()); path.reset(); path.moveTo(4f,9f); path.quadTo(12f,18f,20f,9f); path.lineTo(18f,9f); path.quadTo(12f,15f,6f,9f); path.close(); drawPath() }
            else -> { fill(0xFF8FA8C8.toInt()); circle(12f,12f,8f) }
        }
        canvas.restoreToCount(save)
    }

    private fun fill(color:Int) {
        paint.style = Paint.Style.FILL
        val top = lighten(color, 0.24f)
        paint.shader = LinearGradient(0f, 1f, 24f, 23f, top, color, Shader.TileMode.CLAMP)
        paint.setShadowLayer(1.25f, 0f, 0.8f, 0x26000000)
    }
    private fun lighten(color: Int, amount: Float): Int {
        fun channel(value: Int) = (value + (255 - value) * amount).toInt().coerceIn(0, 255)
        return android.graphics.Color.argb(
            android.graphics.Color.alpha(color),
            channel(android.graphics.Color.red(color)),
            channel(android.graphics.Color.green(color)),
            channel(android.graphics.Color.blue(color)),
        )
    }
    private fun stroke(color:Int,width:Float) { paint.clearShadowLayer(); paint.color=color; paint.style=Paint.Style.STROKE; paint.strokeWidth=width; paint.strokeCap=Paint.Cap.ROUND; paint.strokeJoin=Paint.Join.ROUND; paint.shader=null }
    private fun drawPath() { canvas.drawPath(path,paint) }
    private fun round(l:Float,t:Float,r:Float,b:Float,rad:Float) { canvas.drawRoundRect(l,t,r,b,rad,rad,paint) }
    private fun circle(x:Float,y:Float,r:Float) { canvas.drawCircle(x,y,r,paint) }
    private fun line(x:Float,y:Float,x2:Float,y2:Float) { canvas.drawLine(x,y,x2,y2,paint) }
    private fun arc(l:Float,t:Float,r:Float,b:Float,start:Float,sweep:Float) { bounds.set(l,t,r,b); canvas.drawArc(bounds,start,sweep,false,paint) }
    private fun oval(l:Float,t:Float,r:Float,b:Float) { bounds.set(l,t,r,b); canvas.drawOval(bounds,paint) }
}
