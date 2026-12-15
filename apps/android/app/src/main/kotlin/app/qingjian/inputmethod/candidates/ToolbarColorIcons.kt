package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon

/** StickerIcons.bin 的彩色静态帧；未选中图标与选中图标共用同一套造型。 */
internal object ToolbarColorIcons {
    fun supports(icon: Icon): Boolean = StickerToolbarIcons.supports(icon)

    fun draw(target: Canvas, icon: Icon, cx: Float, cy: Float, size: Float) {
        StickerToolbarIcons.draw(target, icon, cx, cy, size, 1f)
    }
}
