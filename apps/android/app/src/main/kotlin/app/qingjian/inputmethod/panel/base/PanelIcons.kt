package app.qingjian.inputmethod.panel.base

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** 工具栏、面板与 App 页面的线条图标，画在 24×24 的格子里再按尺寸缩放；与 [app.qingjian.inputmethod.keyboard.paint.KeyIcons] 同一种画法。 */
object PanelIcons {
    enum class Icon { BACK, CHEVRON, EXPAND, COLLAPSE, HIDE, EMOJI, KEYBOARD, SYMBOLS, RESIZE, MIC, CLIPBOARD, TRANSLATE, CLEAR, PLUS, TRASH, PEN, TOP, SPLIT, COPY, SETTINGS, GLOBE, LOCK, UNLOCK, CHECK, INFO, HOME, BOOK, USER, CHART, CLOUD, PALETTE, PHRASES, TUNE, MINUS, TRADITIONAL, LEFT_HAND, GAMEPAD, WIFI, CAMERA, OBJECTS, PHONE, AI_CHAT, QR_SCAN, SCAN_RECTANGLE, SCAN_WIDE, SCAN_SQUARE, FLASHLIGHT, FLASHLIGHT_ON, DRAG, WAVEFORM, CLOSE, BACKSPACE, ENTER, NEXT_CELL, SEARCH, DOWNLOAD, IMAGE }

    private val path = Path()
    private val oval = RectF()

    fun draw(canvas: Canvas, icon: Icon, cx: Float, cy: Float, size: Float, paint: Paint) {
        path.rewind()
        when (icon) {
            Icon.BACK -> polyline(15f, 5f, 8f, 12f, 15f, 19f)
            Icon.CHEVRON -> polyline(9.5f, 6f, 15.5f, 12f, 9.5f, 18f)
            Icon.EXPAND -> polyline(6f, 9.5f, 12f, 15.5f, 18f, 9.5f)
            Icon.COLLAPSE -> polyline(6f, 14.5f, 12f, 8.5f, 18f, 14.5f)
            Icon.HIDE -> hideKeyboard()
            Icon.EMOJI -> emoji()
            Icon.KEYBOARD -> keyboard()
            Icon.SYMBOLS -> symbols()
            Icon.RESIZE -> resize()
            Icon.MIC -> microphone()
            Icon.CLIPBOARD -> clipboard()
            Icon.TRANSLATE -> translate()
            Icon.CLEAR -> { circle(12f, 12f, 9f); polyline(9f, 9f, 15f, 15f); polyline(15f, 9f, 9f, 15f) }
            Icon.PLUS -> { polyline(12f, 5f, 12f, 19f); polyline(5f, 12f, 19f, 12f) }
            Icon.TRASH -> trash()
            Icon.PEN -> polyline(5f, 19f, 5.5f, 15.5f, 15.5f, 5.5f, 18.5f, 8.5f, 8.5f, 18.5f, 5f, 19f)
            Icon.TOP -> { polyline(6f, 5f, 18f, 5f); polyline(12f, 20f, 12f, 9f); polyline(7.5f, 13f, 12f, 8.5f, 16.5f, 13f) }
            Icon.SPLIT -> split()
            Icon.COPY -> copy()
            Icon.SETTINGS -> settings()
            Icon.GLOBE -> globe()
            Icon.LOCK -> lock(open = false)
            Icon.UNLOCK -> lock(open = true)
            Icon.CHECK -> polyline(6f, 12.5f, 10.5f, 17f, 18.5f, 8f)
            Icon.INFO -> info()
            Icon.HOME -> home()
            Icon.BOOK -> book()
            Icon.USER -> user()
            Icon.CHART -> chart()
            Icon.CLOUD -> cloud()
            Icon.DOWNLOAD -> download()
            Icon.AI_CHAT -> aiChat()
            Icon.PALETTE -> palette()
            Icon.PHRASES -> phrases()
            Icon.TUNE -> tune()
            Icon.MINUS -> polyline(5f, 12f, 19f, 12f)
            Icon.TRADITIONAL -> traditional()
            Icon.LEFT_HAND -> leftHand()
            Icon.GAMEPAD -> gamepad()
            Icon.WIFI -> wifi()
            Icon.CAMERA -> camera()
            Icon.IMAGE -> imageGallery()
            Icon.OBJECTS -> objects()
            Icon.PHONE -> phone()
            Icon.QR_SCAN -> qrScan()
            Icon.SCAN_RECTANGLE -> scanRectangle(false)
            Icon.SCAN_WIDE -> scanRectangle(true)
            Icon.SCAN_SQUARE -> scanSquare()
            Icon.FLASHLIGHT -> flashlight(false)
            Icon.FLASHLIGHT_ON -> flashlight(true)
            Icon.DRAG -> drag()
            Icon.WAVEFORM -> waveform()
            Icon.CLOSE -> { polyline(6f, 6f, 18f, 18f); polyline(18f, 6f, 6f, 18f) }
            Icon.SEARCH -> {
                circle(10f, 10f, 6f)
                polyline(14.5f, 14.5f, 20f, 20f)
            }
            Icon.BACKSPACE -> {
                polyline(9f, 5f, 20f, 5f, 20f, 19f, 9f, 19f, 3.5f, 12f, 9f, 5f)
                polyline(12f, 9f, 17f, 15f)
                polyline(17f, 9f, 12f, 15f)
            }
            Icon.ENTER -> {
                polyline(5f, 5f, 5f, 14f, 19f, 14f, 15f, 10f)
                polyline(19f, 14f, 15f, 18f)
            }
            Icon.NEXT_CELL -> {
                oval.set(3.5f, 4f, 20.5f, 20f)
                path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
                polyline(12f, 7f, 12f, 16f, 8.5f, 12.5f)
                polyline(12f, 16f, 15.5f, 12.5f)
            }
        }
        val scale = size / 24f
        canvas.save()
        canvas.translate(cx - size / 2, cy - size / 2)
        canvas.scale(scale, scale)
        val style = paint.style
        val width = paint.strokeWidth
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.7f
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawPath(path, paint)
        paint.style = style
        paint.strokeWidth = width
        canvas.restore()
    }

    private fun polyline(vararg points: Float) {
        path.moveTo(points[0], points[1])
        for (i in 2 until points.size step 2) path.lineTo(points[i], points[i + 1])
    }

    private fun circle(cx: Float, cy: Float, r: Float) = path.addCircle(cx, cy, r, Path.Direction.CW)

    private fun emoji() {
        circle(12f, 12f, 9f)
        circle(9f, 10f, 0.4f)
        circle(15f, 10f, 0.4f)
        oval.set(8f, 10.5f, 16f, 16.5f)
        path.arcTo(oval, 20f, 140f, true)
    }

    private fun keyboard() {
        oval.set(3f, 6f, 21f, 18f)
        path.addRoundRect(oval, 2.5f, 2.5f, Path.Direction.CW)
        for (y in listOf(9.5f, 12.2f)) {
            for (x in listOf(7f, 10.3f, 13.7f, 17f)) {
                path.moveTo(x - 0.3f, y)
                path.lineTo(x + 0.3f, y)
            }
        }
        path.moveTo(8.5f, 15f)
        path.lineTo(15.5f, 15f)
    }

    /** 一个「#」。 */
    private fun symbols() {
        polyline(10f, 4.5f, 8f, 19.5f)
        polyline(16f, 4.5f, 14f, 19.5f)
        polyline(5f, 9.5f, 19.5f, 9.5f)
        polyline(4.5f, 14.5f, 19f, 14.5f)
    }

    private fun resize() {
        polyline(12f, 3.5f, 12f, 20.5f)
        polyline(8f, 7.5f, 12f, 3.5f, 16f, 7.5f)
        polyline(8f, 16.5f, 12f, 20.5f, 16f, 16.5f)
    }

    /** 垃圾桶：盖子、提手与桶身两道竖纹。 */
    private fun trash() {
        polyline(4.5f, 7f, 19.5f, 7f)
        polyline(9.5f, 7f, 9.5f, 4.5f, 14.5f, 4.5f, 14.5f, 7f)
        polyline(6.5f, 7f, 7.5f, 20f, 16.5f, 20f, 17.5f, 7f)
        polyline(10.5f, 10.5f, 10.5f, 16.5f)
        polyline(13.5f, 10.5f, 13.5f, 16.5f)
    }

    /** 拆词：方框里一道竖线把字分开。 */
    private fun split() {
        oval.set(4f, 5f, 20f, 19f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        polyline(12f, 7.5f, 12f, 16.5f)
        polyline(7f, 12f, 9.5f, 12f)
        polyline(14.5f, 12f, 17f, 12f)
    }

    /** 复制：两张错开的纸。 */
    private fun copy() {
        oval.set(8.5f, 8.5f, 19.5f, 19.5f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        polyline(15.5f, 8.5f, 15.5f, 4.5f, 4.5f, 4.5f, 4.5f, 15.5f, 8.5f, 15.5f)
    }

    /** 翻译：左上一个「文」，右下一个「A」。 */
    private fun translate() {
        polyline(7.5f, 3f, 7.5f, 5.5f)
        polyline(3f, 5.5f, 12f, 5.5f)
        polyline(10.5f, 5.5f, 7.5f, 10.5f, 3.5f, 13.5f)
        polyline(5f, 8f, 8f, 11f, 11.5f, 13.5f)
        polyline(12.5f, 21f, 16.5f, 11f, 20.5f, 21f)
        polyline(14f, 17.5f, 19f, 17.5f)
    }

    /** 夹板：板子加顶上的夹子，板上两行字。 */
    private fun clipboard() {
        oval.set(5f, 5f, 19f, 21f)
        path.addRoundRect(oval, 2.5f, 2.5f, Path.Direction.CW)
        oval.set(9f, 3f, 15f, 7f)
        path.addRoundRect(oval, 1.2f, 1.2f, Path.Direction.CW)
        polyline(8.5f, 11.5f, 15.5f, 11.5f)
        polyline(8.5f, 15f, 13.5f, 15f)
    }

    /** 话筒：圆角胶囊、托架与底座。 */
    private fun microphone() {
        oval.set(9f, 3f, 15f, 14.5f)
        path.addRoundRect(oval, 3f, 3f, Path.Direction.CW)
        oval.set(5.5f, 5f, 18.5f, 17.5f)
        path.arcTo(oval, 0f, 180f, true)
        polyline(12f, 17.5f, 12f, 21f)
        polyline(8.5f, 21f, 15.5f, 21f)
    }

    /** 电话听筒。 */
    private fun phone() {
        path.moveTo(7f, 3.5f)
        path.cubicTo(5.8f, 3.5f, 4.7f, 4.4f, 4.8f, 5.7f)
        path.cubicTo(5.8f, 13.5f, 10.5f, 18.2f, 18.3f, 19.2f)
        path.cubicTo(19.6f, 19.4f, 20.5f, 18.3f, 20.5f, 17.1f)
        path.lineTo(20.5f, 14.2f)
        path.cubicTo(20.5f, 13.5f, 20f, 13f, 19.3f, 12.8f)
        path.lineTo(15.9f, 12f)
        path.cubicTo(15.2f, 11.8f, 14.6f, 12.1f, 14.2f, 12.7f)
        path.lineTo(12.9f, 14.2f)
        path.cubicTo(10.8f, 13.1f, 9.1f, 11.4f, 8f, 9.3f)
        path.lineTo(9.5f, 8f)
        path.cubicTo(10.1f, 7.5f, 10.4f, 6.8f, 10.2f, 6.1f)
        path.lineTo(9.4f, 4.2f)
        path.cubicTo(9.2f, 3.8f, 8.7f, 3.5f, 8.2f, 3.5f)
        path.close()
    }

    /** 六边形螺母加中间一个圈，和系统设置的齿轮区分开。 */
    private fun settings() {
        val r = 8.5f
        for (i in 0..6) {
            val angle = Math.toRadians(30.0 + 60.0 * i)
            val x = 12f + r * kotlin.math.cos(angle).toFloat()
            val y = 12f + r * kotlin.math.sin(angle).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        circle(12f, 12f, 3f)
    }

    private fun globe() {
        circle(12f, 12f, 8.5f)
        oval.set(8.2f, 3.5f, 15.8f, 20.5f)
        path.addOval(oval, Path.Direction.CW)
        polyline(3.5f, 12f, 20.5f, 12f)
    }

    private fun home() {
        polyline(3.5f, 11f, 12f, 4f, 20.5f, 11f)
        polyline(6f, 9.5f, 6f, 19.5f, 18f, 19.5f, 18f, 9.5f)
        polyline(10f, 19.5f, 10f, 14.5f, 14f, 14.5f, 14f, 19.5f)
    }

    /** 一本打开的书。 */
    private fun book() {
        polyline(12f, 6.5f, 12f, 19.5f)
        polyline(12f, 6.5f, 8.5f, 5f, 3.5f, 5.5f, 3.5f, 18f, 8.5f, 17.5f, 12f, 19.5f)
        polyline(12f, 6.5f, 15.5f, 5f, 20.5f, 5.5f, 20.5f, 18f, 15.5f, 17.5f, 12f, 19.5f)
    }

    /** 三根高低不一的柱子立在底线上。 */
    private fun chart() {
        polyline(3.5f, 20f, 20.5f, 20f)
        polyline(7f, 20f, 7f, 13f)
        polyline(12f, 20f, 12f, 5.5f)
        polyline(17f, 20f, 17f, 10f)
    }

    // 平底云：左小鼓包、顶上大鼓包、右中鼓包，同候选条的小云朵
    private fun cloud() {
        path.moveTo(17f, 18f)
        path.lineTo(6.5f, 18f)
        oval.set(3f, 11f, 10f, 18f)
        path.arcTo(oval, 90f, 180f)
        oval.set(7f, 5f, 17f, 15f)
        path.arcTo(oval, 190f, 150f)
        oval.set(13f, 10f, 21f, 18f)
        path.arcTo(oval, 270f, 180f)
    }

    /** 下载：向下箭头落入托盘，与云朵/AI 图标明确区分。 */
    private fun download() {
        polyline(12f, 3f, 12f, 14f)
        polyline(8f, 10f, 12f, 14f, 16f, 10f)
        polyline(4f, 17f, 4f, 20f, 20f, 20f, 20f, 17f)
    }

    /** AI 对话：单一消息气泡配智能星芒，简洁清楚，不与常用语的文字气泡混淆。 */
    private fun aiChat() {
        oval.set(3f, 6f, 18.5f, 19f)
        path.addRoundRect(oval, 4f, 4f, Path.Direction.CW)
        polyline(7f, 18.5f, 5f, 21.5f, 10.5f, 19f)
        polyline(7f, 10f, 13f, 10f)
        polyline(7f, 13.5f, 14.5f, 13.5f)
        polyline(7f, 17f, 11.5f, 17f)
        // 四角星芒：表达 AI 智能，不再叠加第二个气泡。
        polyline(18.2f, 1.5f, 19.4f, 4.8f, 22.5f, 6f, 19.4f, 7.2f,
            18.2f, 10.5f, 17f, 7.2f, 13.9f, 6f, 17f, 4.8f, 18.2f, 1.5f)
    }

    private fun user() {
        circle(12f, 8.5f, 4f)
        oval.set(4.5f, 14f, 19.5f, 26f)
        path.arcTo(oval, 200f, 140f, true)
    }

    /** 调色盘：右下缺一口的圆，三个色点。 */
    private fun palette() {
        oval.set(3.5f, 3.5f, 20.5f, 20.5f)
        path.addArc(oval, 60f, 300f)
        path.quadTo(14.5f, 13.5f, 16.5f, 16.5f)
        circle(8f, 10f, 1.2f)
        circle(12f, 7f, 1.2f)
        circle(16f, 10f, 1.2f)
    }

    /** 常用语：左下带尾巴的对话框，里面两行字。 */
    private fun phrases() {
        polyline(11f, 17f, 6f, 17f, 3.5f, 14.5f, 3.5f, 6.5f, 6f, 4f, 18f, 4f, 20.5f, 6.5f, 20.5f, 14.5f, 18f, 17f, 11f, 17f, 7f, 20.5f, 7f, 17f)
        polyline(7.5f, 9f, 16.5f, 9f)
        polyline(7.5f, 12.5f, 13.5f, 12.5f)
    }

    /** 定制：三道滑杆，各带一个钮。 */
    private fun tune() {
        polyline(4f, 6.5f, 20f, 6.5f)
        polyline(4f, 12f, 20f, 12f)
        polyline(4f, 17.5f, 20f, 17.5f)
        circle(9f, 6.5f, 2f)
        circle(15.5f, 12f, 2f)
        circle(7.5f, 17.5f, 2f)
    }

    /** 繁体转换：两张文字卡片与双向转换箭头，不使用单个汉字冒充图标。 */
    private fun traditional() {
        oval.set(3.5f, 5f, 15.5f, 20f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        polyline(6.5f, 9f, 12.5f, 9f)
        polyline(6.5f, 12f, 11f, 12f)
        polyline(17f, 7f, 20.5f, 10.5f, 17f, 14f)
        polyline(20.5f, 10.5f, 14.5f, 10.5f)
        polyline(7f, 16f, 11f, 16f)
    }

    /** 左手布局：手掌与拇指轮廓。 */
    private fun leftHand() {
        path.moveTo(8f, 20f)
        path.lineTo(5.5f, 15f)
        path.quadTo(4.5f, 13f, 6.5f, 12f)
        path.lineTo(9f, 14f)
        path.lineTo(8f, 6f)
        path.quadTo(8f, 3.5f, 10f, 3.5f)
        path.quadTo(12f, 3.5f, 12f, 6f)
        path.lineTo(12.5f, 12f)
        path.lineTo(13.5f, 5.5f)
        path.quadTo(14f, 3.5f, 16f, 4f)
        path.quadTo(18f, 4.5f, 17.5f, 7f)
        path.lineTo(17f, 13f)
        path.lineTo(18.5f, 9f)
        path.quadTo(19.5f, 7.5f, 21f, 8.5f)
        path.quadTo(22f, 9.5f, 21f, 12f)
        path.lineTo(19f, 18f)
        path.quadTo(18f, 21f, 15f, 21f)
        path.close()
    }

    /** 游戏键盘：手柄外框、方向键与两个功能键。 */
    private fun gamepad() {
        path.moveTo(7f, 8f)
        path.lineTo(17f, 8f)
        path.quadTo(20f, 8f, 21f, 12f)
        path.lineTo(22f, 17f)
        path.quadTo(22f, 20f, 19f, 20f)
        path.lineTo(15.5f, 16.5f)
        path.lineTo(8.5f, 16.5f)
        path.lineTo(5f, 20f)
        path.quadTo(2f, 20f, 2f, 17f)
        path.lineTo(3f, 12f)
        path.quadTo(4f, 8f, 7f, 8f)
        path.close()
        polyline(7f, 10.5f, 7f, 15f)
        polyline(4.8f, 12.8f, 9.2f, 12.8f)
        circle(16.5f, 11.5f, 1f)
        circle(19f, 14.5f, 1f)
    }

    /** 二维码取景框图标，用于从拍照识图切回连续扫码。 */
    private fun qrScan() {
        polyline(4f, 9f, 4f, 4f, 9f, 4f)
        polyline(15f, 4f, 20f, 4f, 20f, 9f)
        polyline(4f, 15f, 4f, 20f, 9f, 20f)
        polyline(15f, 20f, 20f, 20f, 20f, 15f)
        polyline(8f, 8f, 10f, 8f, 10f, 10f, 8f, 10f, 8f, 8f)
        polyline(14f, 8f, 16f, 8f, 16f, 10f, 14f, 10f, 14f, 8f)
        polyline(8f, 14f, 10f, 14f, 10f, 16f, 8f, 16f, 8f, 14f)
        polyline(14f, 14f, 16f, 14f, 16f, 16f, 14f, 16f, 14f, 14f)
    }

    /** 长方形扫描框图标。 */
    private fun scanRectangle(wide: Boolean) {
        val bounds = if (wide) floatArrayOf(2.5f, 7f, 21.5f, 17f) else floatArrayOf(5f, 4f, 19f, 20f)
        oval.set(bounds[0], bounds[1], bounds[2], bounds[3])
        path.addRoundRect(oval, 1.5f, 1.5f, Path.Direction.CW)
        polyline(8f, 12f, 16f, 12f)
    }

    private fun scanSquare() {
        oval.set(4f, 4f, 20f, 20f)
        path.addRoundRect(oval, 1.5f, 1.5f, Path.Direction.CW)
        polyline(8f, 12f, 16f, 12f)
    }

    /** 键盘向下收起：键盘主体配合向下箭头，避免继续使用单独的 V 形符号。 */
    private fun hideKeyboard() {
        oval.set(3.5f, 3.5f, 20.5f, 13.5f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        polyline(7f, 7f, 7f, 8.5f)
        polyline(10f, 7f, 10f, 8.5f)
        polyline(13f, 7f, 13f, 8.5f)
        polyline(16f, 7f, 16f, 8.5f)
        polyline(6f, 11f, 18f, 11f)
        polyline(12f, 15f, 12f, 21f)
        polyline(9f, 18f, 12f, 21f, 15f, 18f)
    }

    private fun flashlight(on: Boolean) {
        polyline(7f, 3.5f, 17f, 3.5f, 15.5f, 8f, 14f, 9.5f, 14f, 20.5f, 10f, 20.5f, 10f, 9.5f, 8.5f, 8f, 7f, 3.5f)
        polyline(9f, 6.5f, 15f, 6.5f)
        if (on) {
            polyline(4f, 10f, 2.5f, 8.5f)
            polyline(20f, 10f, 21.5f, 8.5f)
            polyline(12f, 1.5f, 12f, 0.5f)
        }
    }

    private fun drag() {
        for (x in listOf(7f, 12f, 17f)) {
            for (y in listOf(7f, 12f, 17f)) circle(x, y, 0.85f)
        }
    }

    /** 语音动效设置：高低起伏的声波。 */
    private fun waveform() {
        polyline(3f, 12f, 6f, 12f, 8f, 6f, 10f, 18f, 12f, 9f, 14f, 16f, 16f, 8f, 18f, 12f, 21f, 12f)
    }

    /** 多个物体框：用于实时物体数量识别入口。 */
    private fun objects() {
        oval.set(3f, 4f, 12f, 13f)
        path.addRoundRect(oval, 1.6f, 1.6f, Path.Direction.CW)
        oval.set(13f, 3f, 21f, 11f)
        path.addRoundRect(oval, 1.6f, 1.6f, Path.Direction.CW)
        oval.set(8f, 14f, 18f, 22f)
        path.addRoundRect(oval, 1.6f, 1.6f, Path.Direction.CW)
    }

    private fun wifi() {
        oval.set(3.5f, 3.5f, 20.5f, 20.5f)
        path.addArc(oval, 225f, 90f)
        oval.set(7f, 7f, 17f, 17f)
        path.addArc(oval, 225f, 90f)
        circle(12f, 18.5f, 1.2f)
    }

    private fun camera() {
        oval.set(3.5f, 7f, 20.5f, 19.5f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        polyline(8f, 7f, 9.5f, 4.5f, 14.5f, 4.5f, 16f, 7f)
        circle(12f, 13.2f, 3.6f)
        circle(18f, 9.8f, 0.7f)
    }

    /** 相册图片：独立于相机快门的风景缩略图图标。 */
    private fun imageGallery() {
        oval.set(3f, 4f, 21f, 20f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        circle(16.5f, 8.5f, 1.5f)
        polyline(5.5f, 17.5f, 10f, 12.5f, 13f, 15.5f, 16f, 12.5f, 20f, 17.5f)
    }

    private fun info() {
        circle(12f, 12f, 9f)
        polyline(12f, 11f, 12f, 16.5f)
        circle(12f, 7.8f, 0.3f)
    }

    private fun lock(open: Boolean) {
        oval.set(5.5f, 11f, 18.5f, 20f)
        path.addRoundRect(oval, 2f, 2f, Path.Direction.CW)
        oval.set(8.5f, 4f, 15.5f, 12f)
        if (open) {
            path.arcTo(oval, 180f, 160f, true)
        } else {
            path.moveTo(8.5f, 11f)
            path.lineTo(8.5f, 8f)
            path.arcTo(oval, 180f, 180f, false)
            path.lineTo(15.5f, 11f)
        }
        polyline(12f, 14.5f, 12f, 16.5f)
    }
}
