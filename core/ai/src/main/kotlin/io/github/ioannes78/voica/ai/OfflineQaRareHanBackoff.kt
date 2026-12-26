package io.github.ioannes78.voica.ai

/** Optional standalone lexical backoff. Original candidates and lineage are unchanged.
 * Query-character projection uses O(query terms + remaining capacity) scratch space;
 * two scans of scoped, already-normalized excerpts avoid full per-document vocabularies.
 * A match is only a retrieval hint, never proof of semantic support.
 */
internal object OfflineQaRareHanBackoff {
    private val ignoredHan = "零〇一二两三四五六七八九十百千万亿点负正的了是有在和与及为个这那吗呢么如何谁哪什么请问"
        .codePoints().toArray().toSet()
    private val numericAndCounter = Regex(
        "[0-9０-９零〇一二两兩三四五六七八九十百千万亿萬億壹贰貳叁參肆伍陆陸柒捌玖拾佰仟点點负負正年月日时時分秒个個项項件台臺次人元块塊吨噸米克度倍%％.,，。:+\\-−/\\s]+"
    )
    private data class Ranked(val index: Int, val ref: String, val score: Int)

    fun <T> append(question: String, eligible: List<T>, selected: MutableSet<String>,
        cap: Int, text: (T) -> String, ref: (T) -> String) {
        val remaining = cap - selected.size
        if (remaining <= 0 || eligible.isEmpty()) return
        val normalized = OfflineQaLexicalTokenizer.normalize(question)
        if (numericAndCounter.matches(normalized.trim())) return
        val terms = normalized.codePoints().toArray().filter {
            Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN && it !in ignoredHan
        }.distinct()
        if (terms.size < 2) return
        val indexByTerm = terms.withIndex().associate { it.value to it.index }
        val df = IntArray(terms.size)
        val seen = BooleanArray(terms.size)
        fun mark(value: String) {
            seen.fill(false)
            val points = value.codePoints().iterator()
            while (points.hasNext()) {
                indexByTerm[points.nextInt()]?.let { seen[it] = true }
            }
        }
        // Document frequency includes all eligible excerpts, including original matches.
        for (entry in eligible) {
            mark(text(entry))
            for (i in seen.indices) if (seen[i]) df[i]++
        }
        val best = ArrayList<Ranked>(remaining)
        for ((index, entry) in eligible.withIndex()) {
            val id = ref(entry)
            if (id in selected) continue
            mark(text(entry))
            var count = 0
            var rare = 0
            for (i in seen.indices) if (seen[i]) {
                count++
                if (2L * df[i] <= eligible.size || eligible.size == 1) rare++
            }
            if (count < 2 || rare == 0) continue
            val item = Ranked(index, id, count + rare)
            var pos = 0
            while (pos < best.size && (best[pos].score > item.score ||
                (best[pos].score == item.score && best[pos].index < item.index))) pos++
            if (pos >= remaining) continue
            best.add(pos, item)
            if (best.size > remaining) best.removeAt(remaining)
        }
        best.forEach { selected.add(it.ref) }
    }
}
