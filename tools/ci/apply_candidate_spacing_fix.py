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
        print("Strip: origins")
    else:
        print("Strip: origins skip")

    if "selectionTextScale != 1f && entryEffect !in 12..14" not in cs:
        if "if (index == selectedIndex && selectionTextScale != 1f) {" in cs:
            cs = cs.replace(
                "            if (index == selectedIndex && selectionTextScale != 1f) {\n",
                "            if (index == selectedIndex && selectionTextScale != 1f && entryEffect !in 12..14) {\n",
                1,
            )
            print("Strip: selectionTextScale")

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
        cs = cs.replace(old_pp, new_pp)
        print("Strip: paintProvider")

    old_fb = "            glyphMotion.setCandidates(candidates.map { it.text }, fallbackCandidateIndices.mapIndexed { slot, _ -> fallbackRects[slot].left })\n"
    if old_fb in cs:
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
        cs = cs.replace(old_fb, new_fb, 1)
        print("Strip: fallback")

    if "const val EXTRA_GAP_DP = 4f" in cs:
        cs = cs.replace("const val EXTRA_GAP_DP = 4f", "const val EXTRA_GAP_DP = 8f", 1)
        print("Strip: EXTRA_GAP")

    # Static emoji: allow drawReplacing for emoji even when entryEffect in 12..14
    old_cond = "if (!transitioned && entryEffect !in 12..14)"
    new_cond = "if (!transitioned && (entryEffect !in 12..14 || isEmojiCandidate(index)))"
    n = cs.count(old_cond)
    if n:
        cs = cs.replace(old_cond, new_cond)
        print(f"Strip: static emoji allow x{n}")
    else:
        print("Strip: static emoji condition skip")

    old_rev = "} else applyCandidateReveal(canvas, index, candidateRect)"
    new_rev = "} else if (entryEffect !in 12..14) applyCandidateReveal(canvas, index, candidateRect)"
    if old_rev in cs:
        cs = cs.replace(old_rev, new_rev)
        print("Strip: skip reveal under 12-14")
    else:
        print("Strip: reveal skip already")

    if CGM.exists():
        g = CGM.read_text(encoding="utf-8")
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
            CGM.write_text(g.replace(old_lcs, new_lcs, 1), encoding="utf-8")
            print("GlyphMotion: exact word match only")
        else:
            print("GlyphMotion: LCS skip")

    if cs.count("{") != cs.count("}"):
        print("ERROR: brace mismatch", cs.count("{"), cs.count("}"), file=sys.stderr)
        sys.exit(1)

    STRIP.write_text(cs, encoding="utf-8")
    BAR.write_text(bar, encoding="utf-8")
    print("OK")

if __name__ == "__main__":
    main()
