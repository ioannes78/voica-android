package io.github.ioannes78.voica.ai

import java.math.BigDecimal
import java.math.BigInteger
import java.text.Normalizer
import java.util.Locale

/**
 * Conservative numeric/unit consistency guard for cited claims.
 *
 * Supports Arabic and common Chinese numerals, percent-prefix forms, and a
 * deliberately small set of deterministic unit conversions. This is not a
 * semantic entailment, polarity, attribution or contradiction checker.
 * Ambiguous/unsupported numeric forms are not silently converted.
 */
object OfflineQaEvidenceValidator {
    private val units = listOf(
        "个百分点", "平方公里", "平方米", "平方厘米", "平方毫米", "立方米", "毫升",
        "亿元", "万元", "千元", "人民币", "美元", "公斤", "千克", "公里", "千米",
        "厘米", "毫米", "米", "小时", "分钟", "个月", "摄氏度", "秒", "吨", "克", "升",
        "元", "年", "月", "日", "天", "台", "件", "人", "个", "次", "项", "倍",
        "级", "%", "kg", "km", "mm", "cm", "m", "g", "t",
    ).distinct().sortedByDescending { it.length }
    // Consume entire contiguous Latin suffixes, including unknown units. A
    // known prefix (e.g. m in mg/ms) must never become a different quantity.
    private val unitPattern = "[A-Za-z]+|" + units.filterNot { it.all { c -> c in 'a'..'z' } }
        .joinToString("|") { Regex.escape(it) }
    private val numericSign = "[+\\-−负負正]?"
    private val arabicQuantity = Regex(
        "$numericSign[0-9]+(?:[.,:/-][0-9]+)*(?:\\s*(?:$unitPattern))?",
        RegexOption.IGNORE_CASE,
    )
    private val chineseNumber = "$numericSign[零〇一二两三四五六七八九十百千万亿兩壹贰貳叁參肆伍陆陸柒捌玖拾佰仟萬億]+(?:[点點][零〇一二三四五六七八九壹贰貳叁參肆伍陆陸柒捌玖]+)?"
    private val chineseQuantity = Regex("(?:$chineseNumber)(?:\\s*(?:$unitPattern))?", RegexOption.IGNORE_CASE)
    private val percentPrefix = Regex("百分之($chineseNumber|$numericSign[0-9]+(?:[.,:/-][0-9]+)*)")
    private val plainDecimal = Regex("[+-]?[0-9]+(?:\\.[0-9]+)?")
    private val groupedDecimal = Regex("[+-]?[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?")
    private val chineseDigits = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3,
        '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
        '兩' to 2, '壹' to 1, '贰' to 2, '貳' to 2, '叁' to 3, '參' to 3,
        '肆' to 4, '伍' to 5, '陆' to 6, '陸' to 6, '柒' to 7, '捌' to 8, '玖' to 9,
    )
    private val smallUnits = mapOf(
        '十' to BigInteger.TEN,
        '百' to BigInteger.valueOf(100),
        '千' to BigInteger.valueOf(1_000),
        '拾' to BigInteger.TEN,
        '佰' to BigInteger.valueOf(100),
        '仟' to BigInteger.valueOf(1_000),
    )
    private val largeUnits = mapOf(
        '万' to BigInteger.valueOf(10_000),
        '亿' to BigInteger.valueOf(100_000_000),
        '萬' to BigInteger.valueOf(10_000),
        '億' to BigInteger.valueOf(100_000_000),
    )

    private data class UnitScale(val canonical: String, val multiplier: BigDecimal)

    fun validate(result: OfflineQaResult) {
        val candidates = result.context.candidates.associateBy { it.anchor.ref }
        result.claims.forEach { claim ->
            val sources = claim.evidenceIds.map { ref ->
                candidates[ref] ?: throw OfflineQaOutputException(OfflineQaOutputError.INVALID_EVIDENCE)
            }
            val supported = sources.flatMap { tokens(it.excerpt) }.toSet()
            if (tokens(claim.text).any { it !in supported }) {
                throw OfflineQaOutputException(OfflineQaOutputError.NUMERIC_MISMATCH)
            }
        }
    }

    internal fun tokens(text: String): Set<String> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        val result = LinkedHashSet<String>()
        val percentRanges = percentPrefix.findAll(normalized).map { match ->
            result.add(normalizeToken(match.groupValues[1], "%") ?: match.value)
            match.range
        }.toList()

        fun overlapsPercent(range: IntRange): Boolean = percentRanges.any { percent ->
            range.first <= percent.last && percent.first <= range.last
        }

        for (match in arabicQuantity.findAll(normalized)) {
            if (overlapsPercent(match.range)) continue
            result.add(normalizeRawQuantity(match.value))
        }
        for (match in chineseQuantity.findAll(normalized)) {
            if (overlapsPercent(match.range)) continue
            val (number, unit) = splitUnit(match.value)
            if (number.isEmpty()) continue
            // "零件" is a common noun, not an explicit zero-piece quantity.
            if (number == "零" && unit == "件") continue
            // A lone Chinese digit embedded in ordinary prose is too ambiguous;
            // unit-bearing values, place-value numerals and standalone digits remain supported.
            if (unit.isEmpty() && number.length == 1 &&
                number.none { it in smallUnits || it in largeUnits } &&
                !(match.range.first == 0 && match.range.last == normalized.lastIndex)
            ) continue
            result.add(normalizeToken(number, unit) ?: match.value)
        }
        return result
    }

    private fun normalizeRawQuantity(raw: String): String {
        val (number, unit) = splitUnit(raw)
        return normalizeToken(number, unit) ?: raw.trim().lowercase(Locale.ROOT)
    }

    private fun splitUnit(raw: String): Pair<String, String> {
        val value = raw.trim()
        val unit = units.firstOrNull { value.endsWith(it, ignoreCase = true) }.orEmpty()
        return value.dropLast(unit.length).trim() to unit
    }

    private fun normalizeToken(rawNumber: String, rawUnit: String): String? {
        val number = parseNumber(rawNumber) ?: return null
        val scale = unitScale(rawUnit)
        val value = number.multiply(scale.multiplier).stripTrailingZeros()
        val canonicalNumber = if (value.compareTo(BigDecimal.ZERO) == 0) "0" else value.toPlainString()
        val canonicalUnit = scale.canonical
        return "$canonicalNumber|$canonicalUnit"
    }

    private fun parseNumber(raw: String): BigDecimal? {
        val original = raw.trim()
        if (original.isEmpty()) return null
        val value = when (original.first()) {
            '负', '負', '−' -> "-" + original.drop(1)
            '正' -> "+" + original.drop(1)
            else -> original
        }
        return if (value.any { it in chineseDigits.keys || it in "十百千万亿點点拾佰仟萬億" }) {
            parseChineseNumber(value)
        } else {
            if (!plainDecimal.matches(value) && !groupedDecimal.matches(value)) return null
            runCatching { BigDecimal(value.replace(",", "")) }.getOrNull()
        }
    }

    private fun parseChineseNumber(raw: String): BigDecimal? {
        var value = raw
        val negative = value.startsWith("-")
        if (value.startsWith("-") || value.startsWith("+")) value = value.drop(1)
        if (value.isEmpty()) return null
        val parts = Regex("[点點]").split(value)
        if (parts.size > 2) return null
        val integer = parseChineseInteger(parts[0]) ?: return null
        val result = if (parts.size == 1) {
            BigDecimal(integer)
        } else {
            val fraction = parts[1]
            if (fraction.isEmpty() || fraction.any { it !in chineseDigits }) return null
            val decimalDigits = fraction.map { chineseDigits.getValue(it) }.joinToString("")
            BigDecimal(integer.toString() + "." + decimalDigits)
        }
        return if (negative) result.negate() else result
    }

    private fun parseChineseInteger(raw: String): BigInteger? {
        if (raw.isEmpty()) return null
        if (raw.all { it in chineseDigits }) {
            val digits = raw.map { chineseDigits.getValue(it) }.joinToString("")
            return runCatching { BigInteger(digits) }.getOrNull()
        }
        // A trailing digit after a high place without an explicit zero can be
        // colloquial shorthand (一百二 may mean 120). Keep it opaque instead.
        if (raw.length >= 2 && (chineseDigits[raw.last()] ?: 0) > 0 &&
            raw[raw.lastIndex - 1] in "百千万亿佰仟萬億") return null
        var lastLarge: BigInteger? = null
        var lastSmall: BigInteger? = null
        var total = BigInteger.ZERO
        var section = BigInteger.ZERO
        var number = BigInteger.ZERO
        var hasPendingDigit = false
        for ((index, char) in raw.withIndex()) {
            val digit = chineseDigits[char]
            if (digit != null) {
                // Consecutive nonzero digits with place markers are ambiguous.
                if (hasPendingDigit && number.signum() != 0) return null
                number = BigInteger.valueOf(digit.toLong())
                hasPendingDigit = true
                continue
            }
            val small = smallUnits[char]
            if (small != null) {
                if (lastSmall?.let { small >= it } == true) return null
                // Only an initial 十/拾 can omit its leading one.
                if (!hasPendingDigit && (index != 0 || small != BigInteger.TEN)) return null
                val amount = if (hasPendingDigit) number else BigInteger.ONE
                if (amount.signum() == 0) return null
                lastSmall = small
                section += amount * small
                number = BigInteger.ZERO
                hasPendingDigit = false
                continue
            }
            val large = largeUnits[char] ?: return null
            val amount = section + if (hasPendingDigit) number else BigInteger.ZERO
            // Compound/ascending large markers (e.g. 万亿) are not handled by
            // this additive parser. Never silently map them to a smaller value.
            if (amount.signum() == 0 || lastLarge?.let { large >= it } == true) return null
            lastLarge = large
            lastSmall = null
            total += amount * large
            section = BigInteger.ZERO
            number = BigInteger.ZERO
            hasPendingDigit = false
        }
        return total + section + if (hasPendingDigit) number else BigInteger.ZERO
    }

    private fun unitScale(rawUnit: String): UnitScale {
        val unit = rawUnit.lowercase(Locale.ROOT)
        return when (unit) {
            "", "件", "台", "人", "个", "次", "项", "倍", "级", "年", "月", "个月", "日", "摄氏度", "度" ->
                UnitScale(unit, BigDecimal.ONE)
            "元", "人民币" -> UnitScale("CNY", BigDecimal.ONE)
            "千元" -> UnitScale("CNY", BigDecimal("1000"))
            "万元" -> UnitScale("CNY", BigDecimal("10000"))
            "亿元" -> UnitScale("CNY", BigDecimal("100000000"))
            "美元" -> UnitScale("USD", BigDecimal.ONE)
            "吨", "t" -> UnitScale("g", BigDecimal("1000000"))
            "公斤", "千克", "kg" -> UnitScale("g", BigDecimal("1000"))
            "克", "g" -> UnitScale("g", BigDecimal.ONE)
            "公里", "千米", "km" -> UnitScale("m", BigDecimal("1000"))
            "米", "m" -> UnitScale("m", BigDecimal.ONE)
            "厘米", "cm" -> UnitScale("m", BigDecimal("0.01"))
            "毫米", "mm" -> UnitScale("m", BigDecimal("0.001"))
            "平方公里" -> UnitScale("m2", BigDecimal("1000000"))
            "平方米" -> UnitScale("m2", BigDecimal.ONE)
            "平方厘米" -> UnitScale("m2", BigDecimal("0.0001"))
            "平方毫米" -> UnitScale("m2", BigDecimal("0.000001"))
            "立方米" -> UnitScale("m3", BigDecimal.ONE)
            "升" -> UnitScale("m3", BigDecimal("0.001"))
            "毫升" -> UnitScale("m3", BigDecimal("0.000001"))
            "小时" -> UnitScale("s", BigDecimal("3600"))
            "分钟" -> UnitScale("s", BigDecimal("60"))
            "秒" -> UnitScale("s", BigDecimal.ONE)
            "天" -> UnitScale("s", BigDecimal("86400"))
            "%" -> UnitScale("%", BigDecimal.ONE)
            "个百分点" -> UnitScale("percentage_point", BigDecimal.ONE)
            else -> UnitScale(unit, BigDecimal.ONE)
        }
    }
}
