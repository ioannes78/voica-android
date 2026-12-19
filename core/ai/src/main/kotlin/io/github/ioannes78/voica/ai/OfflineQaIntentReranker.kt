package io.github.ioannes78.voica.ai

/**
 * R6D2 optional candidate reranker. Evidence-shape cues are only ranking
 * hints, not entailment, answerability, or semantic subject identity.
 * No new refs are admitted and original evidence text is never modified.
 */
internal object OfflineQaIntentReranker {
    private enum class Intent { DATE, DURATION, PERSON, CAUSE, UPPER, LOWER }
    private const val BOOST = 4
    private val numericAndCounter = Regex(
        "[0-9０-９零〇一二两兩三四五六七八九十百千万亿萬億壹贰貳叁參肆伍陆陸柒捌玖拾佰仟点點负負正年月日时時分秒个個项項件台臺次人元块塊吨噸米克度倍%％.,，。:+\\-−/\\s]+"
    )

    private val intentQueries = linkedMapOf(
        Intent.DATE to Regex("何时|什么时候|哪(?:一)?[天日]|日期|截止|几点"),
        Intent.DURATION to Regex("多久|多长时间|几天|几小时|周期|间隔|频率|几次|多少次"),
        Intent.PERSON to Regex("谁|责任人|负责人|哪位|何人"),
        Intent.CAUSE to Regex("为什么|为何|原因|怎么会"),
        Intent.UPPER to Regex("上限|最高|最大值"),
        Intent.LOWER to Regex("下限|最低|最小值"),
    )
    private val amount = "[0-9零〇一二两三四五六七八九十百千万亿]+(?:[.点][0-9零〇一二三四五六七八九]+)?"
    private val intentEvidence = mapOf(
        Intent.DATE to Regex("(?:周|星期|礼拜)[一二三四五六七日天1-7]|${amount}月(?:$amount[日号])?|$amount[日号]|$amount[点时](?:${amount}分)?"),
        Intent.DURATION to Regex("$amount(?:个)?(?:小时|分钟|秒|天|周|月|年|次)|(?:每隔|每)$amount"),
        Intent.PERSON to Regex("由[^，。；！？\\n]{1,18}(?:负责|承担|统筹|执行|管理|处理|办理|支付)|(?:负责人|责任人)(?:为|是|[:：])[^，。；！？\\n]{1,18}"),
        Intent.CAUSE to Regex("(?:原因|根因)(?:是|为|[:：])[^，。；！？\\n]{2,}|因为[^，。；！？\\n]{2,}|由于[^，。；！？\\n]{2,}|[^，。；！？\\n]{2,}(?:导致|造成)"),
        Intent.UPPER to Regex("(?:上限|最高|最大值|高液位)[^，。；！？\\n]{0,12}$amount"),
        Intent.LOWER to Regex("(?:下限|最低|最小值|低液位)[^，。；！？\\n]{0,12}$amount"),
    )
    private val unknownCue = Regex("待查|待定|待确认|待核实|尚未确定|暂未确定|另行通知|未知|不详|(?:谁|何时|什么时候)[？?]")

    private fun questionIntent(question: String): Intent? {
        val normalized = OfflineQaLexicalTokenizer.normalize(question)
        // Multi-intent queries stay unchanged rather than guessing a priority.
        return intentQueries.filterValues { it.containsMatchIn(normalized) }.keys.singleOrNull()
    }

    // Strip intent words and generic relation/administrative verbs from the
    // query only. A shared "安排" must not boost a different subject's date.
    // Keep separators so deletion cannot manufacture cross-boundary bigrams.
    private val genericCueWords = Regex("安排|计划|时间|日期|负责|责任|原因|根因|完成|进行|处理|情况|具体|有关|相关|明确|确定|预计|是否|如何|什么")

    private fun topicQuery(question: String): OfflineQaLexicalTokenizer.Features {
        var subject = OfflineQaLexicalTokenizer.normalize(question)
        for (pattern in intentQueries.values) subject = pattern.replace(subject, " ")
        subject = genericCueWords.replace(subject, " ")
        return OfflineQaLexicalTokenizer.features(subject, question = true)
    }

    private fun hasIntentCue(query: OfflineQaLexicalTokenizer.Features, intent: Intent, excerpt: String): Boolean {
        val normalized = OfflineQaLexicalTokenizer.normalize(excerpt)
        if (unknownCue.containsMatchIn(normalized) || !intentEvidence.getValue(intent).containsMatchIn(normalized)) return false
        // Do not promote a merely adjacent unrelated excerpt for its number/date/person shape.
        val match = OfflineQaLexicalTokenizer.project(excerpt, query)
        // Directional hints are not sufficient subject identity for promotion.
        return match.bigrams.isNotEmpty() || match.words.isNotEmpty() ||
            match.concepts.isNotEmpty()
    }

    fun reorder(question: String, snapshot: OfflineQaSnapshot, refs: List<String>): List<String> {
        if (refs.size < 2 || numericAndCounter.matches(OfflineQaLexicalTokenizer.normalize(question).trim())) return refs
        val intent = questionIntent(question) ?: return refs
        val query = topicQuery(question)
        if (query.bigrams.isEmpty() && query.words.isEmpty() && query.concepts.isEmpty()) return refs
        // Caller has already resolved follow-up and scoped every candidate.
        return refs.withIndex().map { (index, ref) ->
            val evidence = checkNotNull(snapshot.resolve(ref))
            val bonus = if (hasIntentCue(query, intent, evidence.excerpt)) BOOST else 0
            Triple(index, ref, index - bonus)
        }.sortedWith(compareBy<Triple<Int, String, Int>> { it.third }.thenBy { it.first })
            .map { it.second }
    }
}
