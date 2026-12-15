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
            Icon.EMOJI -> {
                // 柔和表情：保留轮廓与微妙面部细节，不做贴纸式底牌。
                fill(0xFFFFD36B.toInt()); circle(12f,12f,8.7f)
                stroke(0xFFE8B64F.toInt(),1.1f); arc(4.2f,4.2f,19.8f,19.8f,205f,125f)
                fill(0xFFFFE9A8.toInt()); oval(7.1f,5.2f,15.8f,8.2f)
                stroke(0xFF76533F.toInt(),1.55f); circle(9f,10f,.62f); circle(15f,10f,.62f)
                path.reset(); path.moveTo(8.2f,13.2f); path.cubicTo(10f,16.5f,14f,16.5f,15.8f,13.2f); drawPath()
                fill(0xFFFFA7A0.toInt()); circle(6.7f,13.1f,.75f); circle(17.3f,13.1f,.75f)
            }
            Icon.KEYBOARD -> { fill(0xFF579FEA.toInt()); round(2.5f,5f,21.5f,19f,3f); fill(0xFFE4F2FF.toInt()); for(y in listOf(8f,12f)) for(x in listOf(6f,10f,14f,18f)) round(x-1f,y-.8f,x+1f,y+.8f,.5f); round(8f,16f,16f,17.2f,.6f) }
            Icon.CLIPBOARD -> {
                // 纸张层叠边缘与右上折角，边缘高光代替投影。
                fill(0xFF8CCDF0.toInt()); round(4f,6f,17.5f,21f,2.2f)
                fill(0xFFECF7FF.toInt()); round(6f,4.5f,20f,20f,2.2f)
                fill(0xFFD5EBFA.toInt()); path.reset(); path.moveTo(15f,4.5f); path.lineTo(20f,9.5f); path.lineTo(15f,9.5f); path.close(); drawPath()
                stroke(0xFF6EAED9.toInt(),1.1f); line(15f,4.8f,15f,9.5f); line(15f,9.5f,19.5f,9.5f)
                fill(0xFF65B9EF.toInt()); round(9f,3f,15f,7f,1.2f)
                stroke(0xFF5C9FCB.toInt(),1.25f); line(9f,12f,16f,12f); line(9f,15.5f,14f,15.5f)
            }
            Icon.TRANSLATE -> {
                // 两张薄卡片错位叠放，顶部折角与细线表现纸张厚度。
                fill(0xFF78BCEB.toInt()); round(2.5f,4f,15f,18.5f,2.4f)
                fill(0xFFE8F4FF.toInt()); round(9f,6f,21.5f,20f,2.4f)
                fill(0xFFC9DDF7.toInt()); path.reset(); path.moveTo(16.5f,6f); path.lineTo(21.5f,11f); path.lineTo(16.5f,11f); path.close(); drawPath()
                stroke(0xFF739BC9.toInt(),1.05f); line(16.5f,6.2f,16.5f,11f); line(16.5f,11f,21f,11f)
                stroke(0xFF4C91C7.toInt(),1.35f); line(5f,8f,11.5f,8f); line(8f,7f,8f,13f)
                stroke(0xFF8C75C9.toInt(),1.35f); line(12.5f,14f,18.5f,14f); line(15.5f,12f,15.5f,18f)
            }
            Icon.SYMBOLS -> { stroke(0xFFE69A68.toInt(),2f); line(10f,4.5f,8f,19.5f); line(16f,4.5f,14f,19.5f); line(5f,9.5f,19.5f,9.5f); line(4.5f,14.5f,19f,14.5f); stroke(0xFFFFC99D.toInt(),.9f); line(10.8f,5f,8.8f,19f) }
            Icon.DOWNLOAD -> {
                // 箭头与托盘分离，托盘有薄边高光，不加背景徽章。
                stroke(0xFF269B70.toInt(),2f)
                line(12f,3.5f,12f,14.5f); line(8.2f,10.8f,12f,14.6f); line(15.8f,10.8f,12f,14.6f)
                stroke(0xFF269B70.toInt(),2f); path.reset(); path.moveTo(4f,16f); path.lineTo(4f,18.5f); path.quadTo(4f,20f,5.5f,20f); path.lineTo(18.5f,20f); path.quadTo(20f,20f,20f,18.5f); path.lineTo(20f,16f); drawPath()
                stroke(0xFF9BD9BD.toInt(),1f); line(6f,18f,18f,18f)
            }
            Icon.CLOUD, Icon.AI_CHAT -> { fill(0xFF65BFE6.toInt()); round(3f,6f,19f,18f,4f); stroke(0xFFFFFFFF.toInt(),1.5f); line(7f,10f,14f,10f); line(7f,13.5f,13f,13.5f); fill(0xFFFFD36B.toInt()); path.reset(); path.moveTo(19f,2f); path.lineTo(20.2f,5f); path.lineTo(23f,6f); path.lineTo(20.2f,7f); path.lineTo(19f,10f); path.lineTo(17.8f,7f); path.lineTo(15f,6f); path.lineTo(17.8f,5f); path.close(); drawPath() }
            Icon.RESIZE -> { stroke(0xFF9C83E9.toInt(),2f); line(12f,3.5f,12f,20.5f); line(8f,7.5f,12f,3.5f); line(16f,7.5f,12f,3.5f); line(8f,16.5f,12f,20.5f); line(16f,16.5f,12f,20.5f); stroke(0xFFC7B9F1.toInt(),.9f); line(13.2f,5f,13.2f,19f) }
            Icon.PHRASES -> { fill(0xFFF19AB7.toInt()); round(3f,4f,21f,18f,4f); path.reset(); path.moveTo(7f,17f); path.lineTo(6f,21f); path.lineTo(12f,17f); path.close(); drawPath(); stroke(0xFFFFFFFF.toInt(),1.5f); line(7f,9f,17f,9f); line(7f,13f,14f,13f) }
            Icon.GLOBE -> { fill(0xFF65BFA6.toInt()); circle(12f,12f,9f); stroke(0xFFFFFFFF.toInt(),1.4f); oval(7f,3f,17f,21f); line(3f,12f,21f,12f) }
            Icon.SETTINGS -> { fill(0xFF9CA9C8.toInt()); circle(12f,12f,8.5f); fill(0xFFFFFFFF.toInt()); circle(12f,12f,3.1f) }
            Icon.CAMERA -> { fill(0xFFA88BEF.toInt()); round(3f,7f,21f,19f,3f); round(8f,4f,16f,8f,1.5f); fill(0xFFF5F0FF.toInt()); circle(12f,13f,4f); fill(0xFF826DDA.toInt()); circle(12f,13f,2.2f) }
            Icon.WIFI -> {
                // 三层信号弧线由浅至深，中心节点轻巧独立。
                stroke(0xFF9BC8EA.toInt(),1.65f); arc(3.5f,3.5f,20.5f,20.5f,225f,90f)
                stroke(0xFF5E9FD4.toInt(),1.8f); arc(7f,7f,17f,17f,225f,90f)
                stroke(0xFF397FCB.toInt(),1.9f); arc(10f,10f,14f,14f,225f,90f)
                fill(0xFF397FCB.toInt()); circle(12f,18f,1.35f)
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
        paint.clearShadowLayer()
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
