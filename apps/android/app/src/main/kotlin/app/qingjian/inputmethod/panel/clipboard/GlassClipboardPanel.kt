package com.example.ime // 改成自己的包名

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.text.TextUtils
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

@SuppressLint("ViewConstructor")
class GlassClipboardPanel(
    context: Context,
    private val onPaste: (String) -> Unit,
    private val onDelete: (String) -> Unit = {}
) : ScrollView(context) {

    private val d = resources.displayMetrics.density
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
    }
    private var frosted: Bitmap? = null

    init {
        addView(list)
        isVerticalScrollBarEnabled = false
    }

    fun setItems(items: List<String>) {
        list.removeAllViews()
        items.forEachIndexed { i, s ->
            val item = GlassItem(s)
            list.addView(item, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = (10 * d).toInt()
            })
            // 依次浮入
            item.alpha = 0f
            item.translationY = 24 * d
            item.animate().alpha(1f).translationY(0f)
                .setStartDelay(minOf(i, 6) * 40L).setDuration(320)
                .setInterpolator(DecelerateInterpolator(2f))
                .setUpdateListener { item.invalidate() }.start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w == 0 || h == 0) return
        background = BitmapDrawable(resources, wallpaper(w / 2, h / 2, soft = false))
        // 小图放大 = 便宜又顺滑的模糊
        frosted = wallpaper(maxOf(1, w / 24), maxOf(1, h / 24), soft = true)
    }

    private fun wallpaper(w: Int, h: Int, soft: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF161A33.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun blob(x: Float, y: Float, r: Float, color: Int) {
            val edge = if (soft) 0.15f else 0.75f // 清晰版边缘硬，对比出磨砂感
            p.shader = RadialGradient(x * w, y * h, r * w,
                intArrayOf(color, color, color and 0x00FFFFFF),
                floatArrayOf(0f, edge, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(x * w, y * h, r * w, p)
        }
        blob(0.12f, 0.20f, 0.38f, 0xFFFF5C8A.toInt())
        blob(0.90f, 0.35f, 0.42f, 0xFF3FC8FF.toInt())
        blob(0.35f, 0.95f, 0.45f, 0xFF8C5CFF.toInt())
        return bmp
    }

    override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) {
        super.onScrollChanged(l, t, ol, ot)
        for (i in 0 until list.childCount) list.getChildAt(i).invalidate()
    }

    private inner class GlassItem(content: String) : TextView(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.2f * d
        }
        private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
        private val backdrop = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private var shader: BitmapShader? = null
        private val sample = Matrix()
        private val box = RectF()
        private var touchX = 0f
        private var touchY = 0f

        init {
            text = content
            setTextColor(Color.WHITE)
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
            setShadowLayer(3 * d, 0f, d, 0x66000000)
            setOnClickListener { onPaste(content) }
            setOnLongClickListener {
                animate().translationX(this@GlassClipboardPanel.width.toFloat()).alpha(0f)
                    .setStartDelay(0).setDuration(220).setUpdateListener(null)
                    .withEndAction { list.removeView(this); onDelete(content) }.start()
                true
            }
        }

        override fun onDraw(canvas: Canvas) {
            val r = 18 * d
            box.set(d, d, width - d, height - 3 * d)

            // 柔和投影
            shade.color = 0x22000000
            for (i in 1..3) {
                canvas.drawRoundRect(box.left, box.top + i * d, box.right, box.bottom + i * d, r, r, shade)
            }

            // 磨砂背景：按条目在面板中的位置取样
            val bmp = frosted
            if (bmp != null) {
                val s = shader ?: BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    .also { shader = it }
                sample.setScale(this@GlassClipboardPanel.width.toFloat() / bmp.width,
                    this@GlassClipboardPanel.height.toFloat() / bmp.height)
                sample.postTranslate(-(list.left + left + translationX),
                    -(list.top + top + translationY - this@GlassClipboardPanel.scrollY))
                s.setLocalMatrix(sample)
                backdrop.shader = s
                canvas.drawRoundRect(box, r, r, backdrop)
            }

            // 玻璃白膜
            fill.shader = LinearGradient(0f, 0f, width * 0.6f, height.toFloat(),
                0x48FFFFFF, 0x14FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(box, r, r, fill)

            // 按下时手指处的光斑
            if (isPressed) {
                fill.shader = RadialGradient(touchX, touchY, 110 * d,
                    0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(box, r, r, fill)
            }

            // 边缘折射高光：左上亮、中间暗、右下微亮
            rim.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0xCCFFFFFF.toInt(), 0x18FFFFFF, 0x66FFFFFF),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            canvas.drawRoundRect(box, r, r, rim)

            super.onDraw(canvas)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            touchX = e.x
            touchY = e.y
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> press(0.96f)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> press(1f)
            }
            invalidate()
            return super.onTouchEvent(e)
        }

        private fun press(to: Float) {
            animate().scaleX(to).scaleY(to).setStartDelay(0).setDuration(220)
                .setInterpolator(OvershootInterpolator(2.5f)).setUpdateListener(null).start()
        }
    }
}
