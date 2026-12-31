#!/usr/bin/env python3
"""CI: candidate spacing/emoji/ellipsis + static emoji under 12-14 + entrance stability."""
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[2]
STRIP = ROOT / "apps/android/app/src/main/kotlin/app/qingjian/inputmethod/candidates/CandidateStrip.kt"
BAR = ROOT / "apps/android/app/src/main/kotlin/app/qingjian/inputmethod/candidates/CandidateBarView.kt"
CGM = ROOT / "apps/android/app/src/main/kotlin/app/qingjian/inputmethod/candidates/CandidateGlyphMotion.kt"

def main() -> None:
    cs = STRIP.read_text(encoding="utf-8")
    bar = BAR.read_text(encoding="utf-8")

    old_bar = "                    selectionTextScale = if (selectionStyle in 4..10) selectionFx.textScale() else 1f,"
    new_bar = """                    selectionTextScale = when {
                        Settings.preferences(context)
                            .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12)
                            .let { if (it == 7) 5 else it.coerceIn(0, 14) } in 12..14 -> 1f
                        selectionStyle in 4..10 -> selectionFx.textScale()
                        else -> 1f
                    },"""
    if old_bar in bar:
        bar = bar.replace(old_bar, new_bar, 1)
        print("BarView: selectionTextScale")
    else:
        print("BarView: selectionTextScale skip")

    old1 = """            val origins = candidates.mapIndexed { index, candidate ->
                val rect = image.wordRect(index)?.let { RectF(it).apply { offset(0f, shift) } }
                val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE else CandidateTextStyleEngine.Role.CANDIDATE
                val p = textStyles.paint(role)
                rect?.let { it.centerX() - p.measureText(candidate.text) / 2f } ?: 0f
            }
            glyphMotion.setCandidates(candidates.map { it.text }, origins)
"""
    new1 = """            val texts = ArrayList<String>()
            val origins = ArrayList<Float>()
            val baselines = ArrayList<Float>()
            val clipRects = ArrayList<RectF>()
            val indexMap = ArrayList<Int>()
            candidates.forEachIndexed { index, candidate ->
                // 动态/静态 emoji 都不进 glyphMotion：动态走 Noto，静态走 drawReplacing。
                if (isEmojiCandidate(index)) return@forEachIndexed
                val raw = image.wordRect(index)?.let { RectF(it).apply { offset(0f, shift) } } ?: return@forEachIndexed
                val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                    else CandidateTextStyleEngine.Role.CANDIDATE
                val p = textStyles.paint(role)
                val textRect = if (glossesOf(candidate).isNotEmpty()) {
                    RectF(raw.left, raw.top, raw.right, raw.top + raw.height() * 0.62f)
                } else raw
                val maxW = (textRect.width() - 2f * density).coerceAtLeast(1f)
                val display = android.text.TextUtils.ellipsize(
                    candidate.text, p, maxW, android.text.TextUtils.TruncateAt.END,
                ).toString()
                texts += display
                origins += textRect.centerX() - p.measureText(display) / 2f
                val fm = p.fontMetrics
                baselines += textRect.centerY() - (fm.ascent + fm.descent) / 2f
                val pad = 3f * density
                clipRects += RectF(raw.left - pad, raw.top, raw.right + pad, raw.bottom)
                indexMap += index
            }
            val minGap = 8f * density
            val measureP = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE)
            for (i in 1 until origins.size) {
                val prevRight = origins[i - 1] + measureP.measureText(texts[i - 1])
                val need = prevRight + minGap
                if (origins[i] < need) origins[i] = need
            }
            glyphMotion.setCandidates(texts, origins, baselines, clipRects, indexMap)
"""
    if old1 in cs:
        cs = cs.replace(old1, new1, 1)
        print("Strip: origins/emoji skip")
    else:
        print("Strip: origins skip")

    old2 = "            if (index == selectedIndex && selectionTextScale != 1f) {\n"
    new2 = "            if (index == selectedIndex && selectionTextScale != 1f && entryEffect !in 12..14) {\n"
    if old2 in cs:
        cs = cs.replace(old2, new2, 1)
        print("Strip: selectionTextScale")
    else:
        print("Strip: selectionTextScale skip")

    old_pp = """                glyphMotion.draw(canvas, baseline, paintProvider = { i ->
                    val role = when {
                        i == selectedIndex -> CandidateTextStyleEngine.Role.SELECTED
                        i == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                        else -> CandidateTextStyleEngine.Role.CANDIDATE
                    }
                    textStyles.paint(role)
                })
"""
    new_pp = """                glyphMotion.draw(canvas, baseline, paintProvider = { i ->
                    val role = if (i == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                        else CandidateTextStyleEngine.Role.CANDIDATE
                    textStyles.paint(role)
                })
"""
    if old_pp in cs:
        n = cs.count(old_pp)
        cs = cs.replace(old_pp, new_pp)
        print(f"Strip: paintProvider x{n}")
    else:
        print("Strip: paintProvider skip")

    old_fb = "            glyphMotion.setCandidates(candidates.map { it.text }, fallbackCandidateIndices.mapIndexed { slot, _ -> fallbackRects[slot].left })\n"
    new_fb = """            run {
                val texts = ArrayList<String>()
                val origins = ArrayList<Float>()
                val baselines = ArrayList<Float>()
                val clipRects = ArrayList<RectF>()
                val indexMap = ArrayList<Int>()
                fallbackCandidateIndices.forEachIndexed { slot, candIndex ->
                    if (isEmojiCandidate(candIndex)) return@forEachIndexed
                    val cell = fallbackRects[slot]
                    val candidate = candidates[candIndex]
                    val role = if (candIndex == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE else CandidateTextStyleEngine.Role.CANDIDATE
                    val p = textStyles.paint(role)
                    val textRect = if (glossesOf(candidate).isNotEmpty()) {
                        RectF(cell.left, cell.top, cell.right, cell.top + cell.height() * 0.62f)
                    } else RectF(cell)
                    val maxW = (textRect.width() - 2f * density).coerceAtLeast(1f)
                    val display = android.text.TextUtils.ellipsize(
                        candidate.text, p, maxW, android.text.TextUtils.TruncateAt.END,
                    ).toString()
                    texts += display
                    origins += textRect.centerX() - p.measureText(display) / 2f
                    val fm = p.fontMetrics
                    baselines += textRect.centerY() - (fm.ascent + fm.descent) / 2f
                    val pad = 3f * density
                    clipRects += RectF(cell.left - pad, cell.top, cell.right + pad, cell.bottom)
                    indexMap += candIndex
                }
                val minGap = 8f * density
                val measureP = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE)
                for (i in 1 until origins.size) {
                    val prevRight = origins[i - 1] + measureP.measureText(texts[i - 1])
                    val need = prevRight + minGap
                    if (origins[i] < need) origins[i] = need
                }
                glyphMotion.setCandidates(texts, origins, baselines, clipRects, indexMap)
            }
"""
    if old_fb in cs:
        cs = cs.replace(old_fb, new_fb, 1)
        print("Strip: fallback")
    else:
        print("Strip: fallback skip")

    if "const val EXTRA_GAP_DP = 4f" in cs:
        cs = cs.replace("const val EXTRA_GAP_DP = 4f", "const val EXTRA_GAP_DP = 8f", 1)
        print("Strip: EXTRA_GAP")

    old_role = """            val role = when {
                image.emoji.contains(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }"""
    new_role = """            val role = when {
                image.emoji.contains(index) || isEmojiCandidate(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }"""
    if old_role in cs:
        cs = cs.replace(old_role, new_role)
        print("Strip: emoji role")
    else:
        print("Strip: emoji role skip")

    old_cond = "if (!transitioned && entryEffect !in 12..14)"
    new_cond = "if (!transitioned && (entryEffect !in 12..14 || isEmojiCandidate(index)))"
    n = cs.count(old_cond)
    if n:
        cs = cs.replace(old_cond, new_cond)
        print(f"Strip: static emoji under 12-14 x{n}")
    else:
        print("Strip: static emoji condition skip")

    old_fb_draw_a = """            val transitioned = entryEffect in 8..11 && entryAnimator.drawCandidate(
                canvas, index, candidate.text, wordRect, role, textStyles,
                Float.MAX_VALUE, selectedIndex = selectedIndex, now = frameNow,
            )
            if (!transitioned && entryEffect !in 12..14) {
                textStyles.drawReplacing(
                    canvas, candidate.text, wordRect, role,
                    eraseUnderlay = false, alphaMultiplier = alpha,
                    maxTextWidth = null,
                )
            }"""
    old_fb_draw_b = """            val transitioned = entryEffect in 8..11 && entryAnimator.drawCandidate(
                canvas, index, candidate.text, wordRect, role, textStyles,
                Float.MAX_VALUE, selectedIndex = selectedIndex, now = frameNow,
            )
            if (!transitioned && (entryEffect !in 12..14 || isEmojiCandidate(index))) {
                textStyles.drawReplacing(
                    canvas, candidate.text, wordRect, role,
                    eraseUnderlay = false, alphaMultiplier = alpha,
                    maxTextWidth = null,
                )
            }"""
    new_fb_draw = """            val animated = isEmojiCandidate(index) && emojiAnimations.draw(canvas, candidate.text, wordRect)
            val transitioned = !animated && entryEffect in 8..11 && entryAnimator.drawCandidate(
                canvas, index, candidate.text, wordRect, role, textStyles,
                Float.MAX_VALUE, selectedIndex = selectedIndex, now = frameNow,
            )
            if (!animated && !transitioned && (entryEffect !in 12..14 || isEmojiCandidate(index))) {
                textStyles.drawReplacing(
                    canvas, candidate.text, wordRect, role,
                    eraseUnderlay = false, alphaMultiplier = alpha,
                    maxTextWidth = null,
                )
            }"""
    if old_fb_draw_a in cs:
        cs = cs.replace(old_fb_draw_a, new_fb_draw, 1)
        print("Strip: fallback emoji draw")
    elif old_fb_draw_b in cs:
        cs = cs.replace(old_fb_draw_b, new_fb_draw, 1)
        print("Strip: fallback emoji draw")
    else:
        print("Strip: fallback emoji draw skip")

    old_rev = "} else applyCandidateReveal(canvas, index, candidateRect)"
    new_rev = "} else if (entryEffect !in 12..14) applyCandidateReveal(canvas, index, candidateRect)"
    if old_rev in cs:
        cs = cs.replace(old_rev, new_rev)
        print("Strip: skip reveal under 12-14")
    else:
        print("Strip: reveal skip")

    old_style = """        glyphMotion.style = when (entryEffect) { 12 -> CandidateGlyphMotion.Style.CRISP; 13 -> CandidateGlyphMotion.Style.BOUNCY; 14 -> CandidateGlyphMotion.Style.FLUID; else -> CandidateGlyphMotion.Style.CRISP }
        glyphMotion.timeScale = if (entryEffect in 12..14) 1f else glyphMotion.timeScale"""
    new_style = """        if (entryEffect in 12..14) {
            glyphMotion.style = when (entryEffect) {
                13 -> CandidateGlyphMotion.Style.BOUNCY
                14 -> CandidateGlyphMotion.Style.FLUID
                else -> CandidateGlyphMotion.Style.CRISP
            }
            glyphMotion.timeScale = 1f
        }"""
    if old_style in cs:
        cs = cs.replace(old_style, new_style, 1)
        print("Strip: style only for 12-14")
    else:
        print("Strip: style skip")

    if CGM.exists():
        g = CGM.read_text(encoding="utf-8")
        old_early = """        if (list == words.map { it.text } && origins == null) {
            baselines?.forEachIndexed { i, b -> words.getOrNull(i)?.let { it.baseline = b } }
            clipRects?.forEachIndexed { i, r -> words.getOrNull(i)?.let { it.clipRect = RectF(r) } }
            return
        }"""
        new_early = """        if (list == words.map { it.text }) {
            // 同一组词只更新几何，禁止每帧重建导致入场效果“用着用着变了”。
            val now = clock()
            words.forEachIndexed { i, w ->
                baselines?.getOrNull(i)?.let { w.baseline = it }
                clipRects?.getOrNull(i)?.let { w.clipRect = RectF(it) }
                val origin = origins?.getOrNull(i)
                if (origin != null && w.glyphs.isNotEmpty()) {
                    var x = origin
                    w.glyphs.forEach { g ->
                        if (kotlin.math.abs(g.toX - x) > 0.5f) {
                            g.fromX = g.x
                            g.toX = x
                            g.moveAt = now
                        } else {
                            g.toX = x
                        }
                        x += measurePaint.measureText(g.ch)
                    }
                }
                candidateIndices?.getOrNull(i)?.let { idx ->
                    w.glyphs.forEach { it.wordIndex = idx }
                }
            }
            return
        }"""
        if old_early in g:
            g = g.replace(old_early, new_early, 1)
            print("GlyphMotion: soft geometry update")
        else:
            print("GlyphMotion: early skip")

        old_lcs = """        list.forEachIndexed { i, s -> old.indices.firstOrNull { !used[it] && old[it].text == s }?.let { claim(i, it) } }
        list.forEachIndexed { i, s ->
            if (match[i] < 0) {
                val j = old.indices.filter { !used[it] && common(split(old[it].text), split(s)).isNotEmpty() }
                    .maxByOrNull { common(split(old[it].text), split(s)).size * 100 - abs(it - i) }
                if (j != null) claim(i, j)
            }
        }
        list.indices.forEach { i -> if (match[i] < 0 && i < old.size && !used[i]) claim(i, i) }"""
        new_lcs = """        // 只按整词完全相同复用；禁止跨词 LCS，避免用着用着变成逐字形变。
        list.forEachIndexed { i, s ->
            old.indices.firstOrNull { !used[it] && old[it].text == s }?.let { claim(i, it) }
        }"""
        if old_lcs in g:
            g = g.replace(old_lcs, new_lcs, 1)
            print("GlyphMotion: exact word match only")
        elif "只按整词完全相同复用" in g or "禁止跨词 LCS" in g:
            print("GlyphMotion: LCS already restricted")
        else:
            print("GlyphMotion: LCS skip")

        CGM.write_text(g, encoding="utf-8")

    if cs.count("{") != cs.count("}"):
        print("ERROR: brace mismatch", cs.count("{"), cs.count("}"), file=sys.stderr)
        sys.exit(1)

    STRIP.write_text(cs, encoding="utf-8")
    BAR.write_text(bar, encoding="utf-8")
    print("OK")

if __name__ == "__main__":
    main()
