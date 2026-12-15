package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.os.SystemClock
import app.qingjian.inputmethod.settings.ToolbarTool

/** StickerIcons.bin 的动作移植：选中时播放一段轻量动效，静止状态与彩色图标保持同一造型。 */
internal object ToolbarMotionIcons {
    private const val DURATION_MS = 900L
    private val starts = HashMap<ToolbarTool, Long>()
    private val looping = HashSet<ToolbarTool>()

    fun supports(tool: ToolbarTool): Boolean = tool in animatedTools

    fun play(tool: ToolbarTool) {
        if (supports(tool)) {
            starts[tool] = SystemClock.uptimeMillis()
            looping += tool
        }
    }

    fun stop(tool: ToolbarTool) {
        looping -= tool
        starts.remove(tool)
    }

    /** Returns true only while a frame still needs scheduling. */
    fun draw(canvas: Canvas, tool: ToolbarTool, cx: Float, cy: Float, size: Float, color: Int): Boolean {
        if (!supports(tool)) return false
        val started = starts[tool] ?: -1L
        val elapsed = if (started < 0L) DURATION_MS else SystemClock.uptimeMillis() - started
        val isLooping = tool in looping
        val running = isLooping || (started >= 0L && elapsed < DURATION_MS)
        val frameElapsed = if (isLooping) Math.floorMod(elapsed, DURATION_MS) else elapsed
        val progress = if (started < 0L) 1f else (frameElapsed / DURATION_MS.toFloat()).coerceIn(0f, 1f)
        StickerToolbarIcons.draw(canvas, tool.icon, cx, cy, size, progress)
        return running
    }

    private val animatedTools = setOf(
        ToolbarTool.WIFI, ToolbarTool.DOWNLOAD_PRO, ToolbarTool.CLIPBOARD,
        ToolbarTool.PHRASES, ToolbarTool.EMOJI, ToolbarTool.KEYBOARDS,
        ToolbarTool.VOICE, ToolbarTool.AI_EXPRESSION, ToolbarTool.AI_CHAT,
        ToolbarTool.TRANSLATE,
    )
}
