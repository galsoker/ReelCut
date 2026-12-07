package il.reelcut.app.asr

import il.reelcut.app.model.CaptionWord

/**
 * Word-level comparison of two transcripts (edit-distance alignment on normalised words).
 * Used to combine Ozen with Whisper Turbo, and to bring Gemini's corrected text back onto timed words.
 */
object WordMerge {
    /** Lower-case, no punctuation, no niqqud, final letters unified: "שלום," == "שלום". */
    fun norm(w: String): String {
        val sb = StringBuilder()
        for (ch in w.lowercase()) {
            if (ch in '֑'..'ׇ') continue                  // niqqud / cantillation
            val c = when (ch) { 'ך' -> 'כ'; 'ם' -> 'מ'; 'ן' -> 'נ'; 'ף' -> 'פ'; 'ץ' -> 'צ'; else -> ch }
            if (c.isLetterOrDigit()) sb.append(c)
        }
        return sb.toString()
    }

    sealed interface Op { val a: Int?; val b: Int? }
    data class Same(override val a: Int, override val b: Int) : Op
    data class Sub(override val a: Int, override val b: Int) : Op
    data class Del(override val a: Int) : Op { override val b: Int? get() = null }   // only in A
    data class Ins(override val b: Int) : Op { override val a: Int? get() = null }   // only in B

    /** Levenshtein alignment of two word lists (O(n·m), fine for a chunk or a few minutes of speech). */
    fun align(a: List<String>, b: List<String>): List<Op> {
        val na = a.map(::norm); val nb = b.map(::norm)
        val n = na.size; val m = nb.size
        val d = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) d[i][0] = i
        for (j in 0..m) d[0][j] = j
        for (i in 1..n) for (j in 1..m) {
            val cost = if (na[i - 1] == nb[j - 1]) 0 else 1
            d[i][j] = minOf(d[i - 1][j - 1] + cost, d[i - 1][j] + 1, d[i][j - 1] + 1)
        }
        val ops = ArrayList<Op>()
        var i = n; var j = m
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + (if (na[i - 1] == nb[j - 1]) 0 else 1)) {
                ops.add(if (na[i - 1] == nb[j - 1]) Same(i - 1, j - 1) else Sub(i - 1, j - 1)); i--; j--
            } else if (i > 0 && d[i][j] == d[i - 1][j] + 1) { ops.add(Del(i - 1)); i-- }
            else { ops.add(Ins(j - 1)); j-- }
        }
        return ops.reversed()
    }

    /** Word error rate of [hyp] against [ref] (normalised words). */
    fun wer(ref: List<String>, hyp: List<String>): Double {
        val r = ref.filter { norm(it).isNotEmpty() }; val h = hyp.filter { norm(it).isNotEmpty() }
        if (r.isEmpty()) return if (h.isEmpty()) 0.0 else 1.0
        return align(r, h).count { it !is Same }.toDouble() / r.size
    }

    /**
     * Combines a primary transcript (more accurate text) with a secondary one.
     * Text comes from [primary]; where they disagree the word is marked "המנועים לא הסכימו" with lower confidence;
     * words only the secondary heard are dropped (but noted on the neighbour). Times: primary's, else secondary's.
     */
    fun combine(primary: List<CaptionWord>, secondary: List<CaptionWord>): List<CaptionWord> {
        if (secondary.isEmpty()) return primary
        if (primary.isEmpty()) return secondary.map { it.copy(conf = it.conf * 0.6f, flag = "רק מנוע אחד") }
        val ops = align(primary.map { it.text }, secondary.map { it.text })
        val out = ArrayList<CaptionWord>()
        for (op in ops) when (op) {
            is Same -> out.add(primary[op.a])
            is Sub -> out.add(primary[op.a].copy(conf = primary[op.a].conf * 0.7f, flag = "המנועים לא הסכימו (${secondary[op.b].text})"))
            is Del -> out.add(primary[op.a].copy(conf = primary[op.a].conf * 0.75f, flag = "רק מנוע אחד שמע"))
            is Ins -> out.lastOrNull()?.let { last -> if (last.flag == null) out[out.lastIndex] = last.copy(conf = last.conf * 0.85f, flag = "ייתכן שחסרה מילה (${secondary[op.b].text})") }
        }
        return out
    }

    /**
     * Puts corrected text ([newText], e.g. from Gemini) onto timed words: matched words keep their times,
     * replaced words take the old word's time, inserted words get a time between their neighbours.
     * The forced aligner then finds the real times anyway.
     */
    fun retext(timed: List<CaptionWord>, newText: List<String>, uncertain: Set<Int> = emptySet()): List<CaptionWord> {
        if (timed.isEmpty() || newText.isEmpty()) return timed
        val ops = align(timed.map { it.text }, newText)
        val out = ArrayList<CaptionWord>()
        for ((k, op) in ops.withIndex()) {
            when (op) {
                is Same -> out.add(timed[op.a].copy(text = newText[op.b], flag = if (op.b in uncertain) "Gemini לא בטוח" else timed[op.a].flag))
                is Sub -> out.add(timed[op.a].copy(text = newText[op.b], conf = timed[op.a].conf * 0.9f,
                    flag = if (op.b in uncertain) "Gemini לא בטוח" else "תוקן ע״י Gemini (היה: ${timed[op.a].text})"))
                is Ins -> {
                    val prevEnd = out.lastOrNull()?.endMs ?: timed.first().startMs
                    val next = ops.drop(k + 1).firstOrNull { it.a != null }?.a?.let { timed[it].startMs } ?: (prevEnd + 400)
                    val s = prevEnd; val e = maxOf(next, s + 120)
                    out.add(CaptionWord(newText[op.b], s, e, conf = 0.6f, flag = if (op.b in uncertain) "Gemini לא בטוח" else "נוסף ע״י Gemini"))
                }
                is Del -> {} // Gemini says this word was not spoken
            }
        }
        return out
    }
}
