package app.qingjian.inputmethod.service.input

import app.qingjian.inputmethod.service.EnglishJoin

/** InputConnection wrapper; setComposing always replaces the complete current raw buffer. */
interface EditorSink {
    fun setComposing(text: String)
    fun commit(text: String)
    fun deleteBefore(n: Int)
}

class EnglishComposer(
    private val sink: EditorSink,
    private val remembered: (String) -> List<String> = { emptyList() },
) {
    private val buf = StringBuilder()
    val composing: String get() = buf.toString()

    fun onChar(ch: Char): Boolean {
        if (EnglishJoin.joins(ch, composing)) {
            buf.append(ch)
            sink.setComposing(composing)
        } else {
            flush()
            sink.commit(ch.toString())
        }
        return true
    }

    /** Submit only the user's raw input; never substitute a memory or engine candidate. */
    fun flush() {
        if (buf.isEmpty()) return
        sink.commit(composing)
        buf.setLength(0)
    }

    fun onSpace() { flush(); sink.commit(" ") }

    /** Commit raw input; let the editor handle the Enter action itself. */
    fun onEnter(): Boolean {
        if (buf.isEmpty()) return false
        flush()
        return false
    }

    fun onBackspace() {
        if (buf.isEmpty()) {
            sink.deleteBefore(1)
            return
        }
        buf.deleteCharAt(buf.length - 1)
        if (buf.isEmpty()) sink.commit("") else sink.setComposing(composing)
    }

    /** Original casing is always candidate #1; remembered and engine alternatives follow. */
    fun candidates(engineCandidates: List<String>): List<String> {
        if (buf.isEmpty()) return engineCandidates
        return (listOf(composing) + remembered(composing) + engineCandidates).distinct()
    }

    fun pick(text: String) {
        sink.commit(text)
        buf.setLength(0)
    }

    fun onTab(): Boolean {
        val suggestion = remembered(composing).firstOrNull() ?: return false
        pick(suggestion)
        return true
    }

    /** Drop stale IME state after focus/editor changes. */
    fun reset() { buf.setLength(0) }
}

/** InputConnection-like fake used by the self-test. */
class FakeEditor : EditorSink {
    var text = ""
        private set
    private var composingStart = -1
    private var composingEnd = -1

    private fun replace(value: String, composing: Boolean) {
        if (composingStart < 0) {
            composingStart = text.length
            composingEnd = text.length
        }
        text = text.substring(0, composingStart) + value + text.substring(composingEnd)
        if (composing) composingEnd = composingStart + value.length
        else {
            composingStart = -1
            composingEnd = -1
        }
    }

    override fun setComposing(text: String) = replace(text, true)
    override fun commit(text: String) = replace(text, false)

    override fun deleteBefore(n: Int) {
        val end = if (composingStart >= 0) composingStart else text.length
        text = text.substring(0, maxOf(0, end - n)) + text.substring(end)
    }
}

/** Returns failures only; an empty list means all EnglishComposer regression cases passed. */
fun englishComposerSelfTest(): List<String> {
    val failures = ArrayList<String>()
    val memory: (String) -> List<String> = { typed ->
        if ("aDm8H%MdA".startsWith(typed, ignoreCase = true) && typed.length >= 2)
            listOf("aDm8H%MdA") else emptyList()
    }
    fun replay(keys: String, addSpace: Boolean = false): Pair<String, EnglishComposer> {
        val editor = FakeEditor()
        val composer = EnglishComposer(editor, memory)
        keys.forEach(composer::onChar)
        if (addSpace) composer.onSpace()
        return editor.text to composer
    }

    var result = replay("aDm8")
    if (result.first != "aDm8") failures += "aDm8 expected raw composing text, got ${result.first}"
    result = replay("aDm8H%")
    if (result.first != "aDm8H%") failures += "aDm8H% expected raw text, got ${result.first}"
    if (result.second.composing != "aDm8H%") failures += "buffer mismatch after %: ${result.second.composing}"
    result = replay("aDm8H%MdA")
    if (result.first != "aDm8H%MdA") failures += "full token mismatch: ${result.first}"
    result = replay("aDm8H%MdA", true)
    if (result.first != "aDm8H%MdA ") failures += "space must commit raw input: ${result.first}"
    result = replay("CMCCAdmin")
    if (result.first != "CMCCAdmin") failures += "CMCCAdmin mismatch: ${result.first}"
    result = replay("Hello, w")
    if (result.first != "Hello, w") failures += "comma boundary mismatch: ${result.first}"
    result = replay("don't")
    if (result.first != "don't") failures += "apostrophe mismatch: ${result.first}"

    val editor = FakeEditor()
    val composer = EnglishComposer(editor, memory)
    "aDm".forEach(composer::onChar)
    val list = composer.candidates(listOf("ADM", "admin", "administration"))
    if (list.firstOrNull() != "aDm") failures += "raw input must be candidate #1: $list"
    if (list.indexOf("aDm8H%MdA") != 1) failures += "memory candidate should be #2: $list"

    val tabEditor = FakeEditor()
    val tabComposer = EnglishComposer(tabEditor, memory)
    "aDm8".forEach(tabComposer::onChar)
    if (!tabComposer.onTab() || tabEditor.text != "aDm8H%MdA")
        failures += "Tab should accept memory completion, got ${tabEditor.text}"

    val backspaceEditor = FakeEditor()
    val backspaceComposer = EnglishComposer(backspaceEditor)
    "aDm8".forEach(backspaceComposer::onChar)
    backspaceComposer.onBackspace()
    if (backspaceEditor.text != "aDm" || backspaceComposer.composing != "aDm")
        failures += "backspace expected aDm, got editor=${backspaceEditor.text}, buffer=${backspaceComposer.composing}"
    return failures
}
