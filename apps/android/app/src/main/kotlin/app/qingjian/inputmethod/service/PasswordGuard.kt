package app.qingjian.inputmethod.service

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.util.Arrays
import kotlin.math.max

/** Password text held only in a zeroable char buffer; never persisted or logged. */
internal class SecurePasswordBuffer {
    private var chars = CharArray(64)
    var length: Int = 0
        private set

    fun setFrom(value: CharSequence): Boolean {
        if (length == value.length && value.indices.all { chars[it] == value[it] }) return false
        clear()
        ensure(value.length)
        for (i in value.indices) chars[i] = value[i]
        length = value.length
        return true
    }

    fun charAt(index: Int): Char = chars[index]

    fun clear() {
        Arrays.fill(chars, '\u0000')
        length = 0
    }


    private fun ensure(required: Int) {
        if (required <= chars.size) return
        val next = CharArray(max(required, chars.size * 2))
        System.arraycopy(chars, 0, next, 0, length)
        Arrays.fill(chars, '\u0000')
        chars = next
    }
}

/** Password field lifecycle and short-lived secure echo state. */
internal class PasswordGuard {
    companion object {
        const val IDLE_CLEAR_MS = 90_000L

        fun isPassword(info: EditorInfo?): Boolean {
            val inputType = info?.inputType ?: return false
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }
    }

    val buffer = SecurePasswordBuffer()
    var cursor: Int = 0
        private set
    var active = false
        private set
    var lastChangeAt = System.currentTimeMillis()
        private set

    fun begin(password: Boolean) {
        end()
        active = password
        touch()
    }

    fun end() {
        buffer.clear()
        cursor = 0
        active = false
        touch()
    }

    fun refresh(connection: InputConnection?) {
        if (!active || connection == null) {
            buffer.clear()
            cursor = 0
            return
        }
        val extracted = runCatching {
            connection.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        }.getOrNull()
        val snapshot = extracted?.text ?: runCatching {
            val before = connection.getTextBeforeCursor(32768, 0)
            val selected = connection.getSelectedText(0)
            val after = connection.getTextAfterCursor(32768, 0)
            if (before == null && selected == null && after == null) null
            else StringBuilder().append(before ?: "").append(selected ?: "").append(after ?: "")
        }.getOrNull()

        // 密码框常返回空串；空串不代表字段被清空，避免冲掉本地明文 buffer。
        if (snapshot != null && snapshot.isNotEmpty()) {
            if (buffer.setFrom(snapshot)) touch()
        }
        val extractedCursor = extracted?.selectionStart?.takeIf {
            (snapshot?.isNotEmpty() == true || buffer.length == 0) && it >= 0 && it <= buffer.length
        }
        val fallbackCursor = runCatching {
            connection.getTextBeforeCursor(32768, 0)?.length?.coerceIn(0, buffer.length)
        }.getOrNull()
        // 只用 InputConnection 返回的有效选区更新光标；空/无效 selection 不覆盖本地跟踪位置。
        if (extractedCursor != null) cursor = extractedCursor
        else if (fallbackCursor != null) cursor = fallbackCursor
        tickIdle()
    }

    /** 用本地已跟踪的密码明文更新 buffer（IC 读不到时的可靠来源）。 */
    fun mirrorFrom(text: CharSequence, keepCursor: Boolean = true) {
        if (!active) return
        val oldCursor = cursor
        if (buffer.setFrom(text)) touch()
        cursor = if (keepCursor) oldCursor.coerceIn(0, buffer.length) else buffer.length
    }

    fun setCursor(index: Int) {
        cursor = index.coerceIn(0, buffer.length)
    }

    fun tickIdle() {
        if (active && buffer.length > 0 && System.currentTimeMillis() - lastChangeAt > IDLE_CLEAR_MS) {
            buffer.clear()
        }
    }

    private fun touch() {
        lastChangeAt = System.currentTimeMillis()
    }
}
