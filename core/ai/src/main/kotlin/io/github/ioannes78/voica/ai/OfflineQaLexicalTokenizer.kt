package io.github.ioannes78.voica.ai

import java.text.Normalizer
import java.util.Locale

/** Local lexical features, not an embedding or a semantic relevance guarantee. */
internal object OfflineQaLexicalTokenizer {
    private val questionNoise = Regex("请问|这次|本次|本录音|会议中|是什么|是多少|什么时候|有哪些|怎么样|有没有|能否|告诉我|什么|多少|如何|哪个|哪些|为什么|谁")
    private val latinWords = Regex("[a-z]+[a-z0-9_]*")
    private val numbers = Regex("[0-9]+(?:[.,][0-9]+)*")
    private val chineseNumbers = Regex("[零〇一二两三四五六七八九十百千万亿点负正]+")
    private val hanRuns = Regex("\\p{IsHan}+")

    // Bounded domain aliases are search hints, never evidence or answer substitutions.
    // Keep the original lexical features so exact matches retain their priority.
    private val aliases = listOf(
        listOf("采购", "购买", "买机器", "购置", "买设备"),
        listOf("费用", "花费", "开支", "成本"),
        listOf("交付", "交货", "交期", "交货期"),
        listOf("生产主管", "车间主管", "车间负责人", "管车间"),
        listOf("库存", "存货", "仓库货物"),
        listOf("积压", "滞销", "卖不出去"),
        listOf("供应商", "供货商", "供货"),
        listOf("报价", "价格", "报盘"),
        listOf("质检", "质量检验", "检测", "质量检测"),
        listOf("不合格", "未通过", "没过关"),
        listOf("岗位调整", "调岗", "换岗", "部门调整", "换到哪个部门"),
        listOf("应收账款", "应收款", "客户欠款", "未收货款"),
        listOf("逾期", "超期", "拖欠"),
        listOf("停机", "停产", "机器停止"),
        listOf("检修", "维修", "修理"),
        listOf("恢复运行", "复机", "机器恢复"),
        listOf("培训", "授课", "学习", "教学"),
        listOf("线上", "在线", "网上", "网络授课"),
        listOf("故障", "损坏", "坏了", "失灵"),
        listOf("售后", "售后服务", "保修"),
        listOf("签字", "签署", "签名"),
        listOf("审批", "批准", "审核"),
        listOf("产能不足", "生产能力不足", "做不完", "产量不足", "产量不够", "产能不够"),
        listOf("样品", "样件", "试制件", "试样"),
        listOf("租赁", "租约", "租用", "租房", "继续租"),
        listOf("续签", "续约", "续租"),
        listOf("请假", "申请休假", "告假"),
        listOf("报到", "办理入学", "新生登记"),
        listOf("补考", "补参加考试"),
        listOf("实习", "岗位实践"),
        listOf("毕业论文", "学位论文"),
        listOf("招聘面试", "求职面谈"),
        listOf("试用期", "转正前考察期"),
        listOf("离职", "辞职", "辞去工作"),
        listOf("出勤", "到岗情况", "考勤"),
        listOf("加班", "延长工时"),
        listOf("报销", "凭票领款"),
        listOf("发票", "税务票据"),
        listOf("退款", "退还款项"),
        listOf("定金", "订约保证金"),
        listOf("挂号", "预约门诊"),
        listOf("复诊", "再次就诊"),
        listOf("体检", "健康检查"),
        listOf("过敏", "变态反应"),
        listOf("接送", "往返接驳"),
        listOf("住宿", "留宿", "安排住处"),
        listOf("停电", "供电中断"),
        listOf("备份", "制作副本"),
        listOf("保密协议", "不披露协议"),
        listOf("违约金", "违约赔偿约定金额"),
    )

    private fun concepts(text: String): Set<Int> =
        aliases.mapIndexedNotNull { index, terms -> if (terms.any { it in text }) index else null }.toSet()

    // Directional topic hints: a question about resumption may need downtime evidence;
    // a question about failure handling may need service records. These are NOT synonyms
    // and cannot establish a resumption date, approval, cause, or completed repair.
    private val relatedTopics = listOf(
        listOf("恢复运行", "复机", "恢复生产", "机器恢复", "机器什么时候恢复", "机器何时恢复") to
            listOf("停机检修", "停机维护", "停产检修", "设备检修"),
        listOf("故障怎么解决", "故障如何处理", "故障处理", "故障修复") to
            listOf("售后服务", "售后维修", "更换模块", "更换部件"),
    )

    private fun topicHints(text: String, question: Boolean): Set<Int> =
        relatedTopics.mapIndexedNotNull { index, (queries, documents) ->
            if ((if (question) queries else documents).any { it in text }) index else null
        }.toSet()

    private val numericOnly = Regex("[零〇一二两三四五六七八九十百千万亿点负正]+")
    private fun isNumericHan(text: String): Boolean = numericOnly.matches(text)

    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    /**
     * Tokenize only features that can affect the supplied query. This is equivalent
     * to features(text) intersected with query terms, but never materializes the full
     * document vocabulary. Used only by scoped retrieval.
     */
    fun project(text: String, query: Features): Features {
        val normalized = normalize(text)
        var bigramMatches: MutableSet<String>? = null
        for (run in hanRuns.findAll(normalized)) {
            val points = run.value.codePoints().toArray()
            for (index in 0 until points.size - 1) {
                val term = String(points, index, 2)
                if (term in query.bigrams) {
                    val matches = bigramMatches ?: LinkedHashSet<String>().also { bigramMatches = it }
                    matches.add(term)
                }
            }
        }

        var wordMatches: MutableSet<String>? = null
        for (match in latinWords.findAll(normalized)) {
            val term = match.value
            if (term in query.words) {
                val matches = wordMatches ?: LinkedHashSet<String>().also { wordMatches = it }
                matches.add(term)
            }
        }

        var numberMatches: MutableSet<String>? = null
        for (match in numbers.findAll(normalized)) {
            val term = match.value
            if (term in query.numbers) {
                val matches = numberMatches ?: LinkedHashSet<String>().also { numberMatches = it }
                matches.add(term)
            }
        }
        for (match in chineseNumbers.findAll(normalized)) {
            val term = match.value
            if (term in query.numbers) {
                val matches = numberMatches ?: LinkedHashSet<String>().also { numberMatches = it }
                matches.add(term)
            }
        }

        val conceptMatches = matching(query.concepts) { index ->
            aliases[index].any { it in normalized }
        }
        val topicMatches = matching(query.topicHints) { index ->
            relatedTopics[index].second.any { it in normalized }
        }
        return Features(
            text = normalized,
            phrases = emptySet(),
            bigrams = bigramMatches ?: emptySet(),
            words = wordMatches ?: emptySet(),
            numbers = numberMatches ?: emptySet(),
            concepts = conceptMatches,
            topicHints = topicMatches,
        )
    }

    private fun <T> matching(query: Set<T>, predicate: (T) -> Boolean): Set<T> {
        var matches: MutableSet<T>? = null
        for (term in query) {
            if (predicate(term)) {
                val result = matches ?: LinkedHashSet<T>().also { matches = it }
                result.add(term)
            }
        }
        return matches ?: emptySet()
    }

    fun features(text: String, question: Boolean = false): Features {
        val normalized = normalize(text)
        val clean = if (question) questionNoise.replace(normalized, " ") else normalized
        val phrases = hanRuns.findAll(clean).map { it.value }.filter {
            it.codePointCount(0, it.length) >= 2 && !isNumericHan(it)
        }.toSet()
        val bigrams = phrases.flatMap { phrase ->
            val points = phrase.codePoints().toArray()
            (0 until points.size - 1).map { index -> String(points, index, 2) }
        }.filterNot(::isNumericHan).toSet()
        val words = latinWords.findAll(clean).map { it.value }.toSet()
        val numeric = (numbers.findAll(clean).map { it.value } +
            chineseNumbers.findAll(clean).map { it.value }).toSet()
        return Features(clean, phrases, bigrams, words, numeric, concepts(normalized), topicHints(normalized, question))
    }

    data class Features(
        val text: String,
        val phrases: Set<String>,
        val bigrams: Set<String>,
        val words: Set<String>,
        val numbers: Set<String>,
        val concepts: Set<Int>,
        val topicHints: Set<Int>,
    )
}
