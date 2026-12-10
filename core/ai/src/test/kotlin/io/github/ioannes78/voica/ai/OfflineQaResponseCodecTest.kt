package io.github.ioannes78.voica.ai

import org.junit.Assert.*
import org.junit.Test

class OfflineQaResponseCodecTest {
    private val snapshot = OfflineQaSnapshot.from(
        StructuredTranscriptInput(
            recordingId = "r", transcriptionId = "t", inputContentDigest = "a".repeat(64),
            transcriptionMode = "HIGH_QUALITY", canonicalAssetId = "asset", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1", totalSampleCount = 200,
            languageConfig = "zh", alignmentId = null,
            units = listOf("预算50万元，交付日期11月25日", "设备200台").mapIndexed { i, text ->
                StructuredTranscriptUnit(EvidenceSourceRef("S0000" + (i + 1),
                    TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT, "seg-$i", null, null, null,
                    false, false, i * 100L, (i + 1) * 100L), text, "zh")
            },
        ),
    )
    private val context = OfflineQaContext(OfflineQaRequest(snapshot.source, "预算？"), snapshot, listOf("S00001"))
    private fun response(text: String = "预算50万元", refs: String = "[\"S00001\"]", status: String = "ANSWERED", reason: String = when(status) { "PARTIAL" -> "LIMITED_EVIDENCE"; "INSUFFICIENT_EVIDENCE" -> "NO_SUPPORTING_EVIDENCE"; else -> "NONE" }) =
        """{"schemaVersion":2,"status":"$status","reason":"$reason","claims":[{"text":"$text","evidenceIds":$refs}]}"""
    private fun reject(raw: String, code: OfflineQaOutputError, targetContext: OfflineQaContext = context) {
        val error = runCatching { OfflineQaResponseCodec.decode(raw, targetContext) }.exceptionOrNull()
        assertTrue(error is OfflineQaOutputException)
        assertEquals(code, (error as OfflineQaOutputException).code)
    }

    @Test fun acceptsAnswerPartialAndRefusal() {
        assertEquals(OfflineQaStatus.ANSWERED, OfflineQaResponseCodec.decode(response(), context).status)
        assertEquals(OfflineQaStatus.PARTIAL, OfflineQaResponseCodec.decode(response(status = "PARTIAL"), context).status)
        assertEquals(OfflineQaStatus.INSUFFICIENT_EVIDENCE, OfflineQaResponseCodec.decode(
            """{"schemaVersion":2,"status":"INSUFFICIENT_EVIDENCE","reason":"NO_SUPPORTING_EVIDENCE","claims":[]}""", context).status)
    }
    @Test fun rejectsUnknownAndDuplicateRefsAndWrongStatus() {
        reject(response(refs = "[\"S00002\"]"), OfflineQaOutputError.INVALID_EVIDENCE)
        reject(response(refs = "[\"S00001\",\"S00001\"]"), OfflineQaOutputError.INVALID_EVIDENCE)
        reject(response(refs = "[]"), OfflineQaOutputError.INVALID_EVIDENCE)
        reject(response(status = "INSUFFICIENT_EVIDENCE"), OfflineQaOutputError.INVALID_STATUS)
    }
    @Test fun rejectsCoercionUnknownFieldsAndDuplicateKeys() {
        reject(response().replace("\"schemaVersion\":2", "\"schemaVersion\":\"2\""), OfflineQaOutputError.INVALID_SHAPE)
        reject(response().replace("\"schemaVersion\":2", "\"schemaVersion\":2,\"extra\":0"), OfflineQaOutputError.INVALID_SHAPE)
        reject(response().replace("\"schemaVersion\":2", "\"schemaVersion\":2,\"schemaVersion\":2"), OfflineQaOutputError.INVALID_SHAPE)
        reject(response().replace("\"schemaVersion\":2", "\"schemaVersion\":2,\"schemaVersi\\u006fn\":2"), OfflineQaOutputError.INVALID_SHAPE)
    }
    @Test fun rejectsWrappedTruncatedAndOversizedOutput() {
        reject("前言" + response(), OfflineQaOutputError.INVALID_JSON)
        reject(response().dropLast(1), OfflineQaOutputError.INVALID_JSON)
        reject("x".repeat(8193), OfflineQaOutputError.TOO_LARGE)
        reject(response(text = "字".repeat(81)), OfflineQaOutputError.INVALID_SHAPE)
    }
    @Test fun numericValuesAndUnitsMustComeFromCitedEvidence() {
        OfflineQaResponseCodec.decode(response("预算５０万元"), context)
        OfflineQaResponseCodec.decode(response("交付日期11月25日"), context)
        reject(response("预算500万元"), OfflineQaOutputError.NUMERIC_MISMATCH)
        reject(response("预算50元"), OfflineQaOutputError.NUMERIC_MISMATCH)
        reject(response("设备200台"), OfflineQaOutputError.NUMERIC_MISMATCH)
        reject(response("交付日期11月26日"), OfflineQaOutputError.NUMERIC_MISMATCH)
    }
    @Test fun chineseNumeralsAndDeterministicUnitEquivalencesAreValidated() {
        val money = contextFor("预算500000元")
        OfflineQaResponseCodec.decode(response("预算五十万元"), money)
        OfflineQaResponseCodec.decode(response("预算伍拾万元"), money)
        reject(response("预算五万元"), OfflineQaOutputError.NUMERIC_MISMATCH, money)

        val percent = contextFor("折扣5%")
        OfflineQaResponseCodec.decode(response("折扣百分之五"), percent)
        reject(response("折扣百分之六"), OfflineQaOutputError.NUMERIC_MISMATCH, percent)

        val duration = contextFor("工时210分钟")
        OfflineQaResponseCodec.decode(response("工时三点五小时"), duration)
        reject(response("工时四小时"), OfflineQaOutputError.NUMERIC_MISMATCH, duration)

        val date = contextFor("交付日期11月25日")
        OfflineQaResponseCodec.decode(response("交付日期十一月二十五日"), date)

        val weight = contextFor("设备2000公斤")
        OfflineQaResponseCodec.decode(response("设备二吨"), weight)
        reject(response("设备三吨"), OfflineQaOutputError.NUMERIC_MISMATCH, weight)

        val parts = contextFor("已经更换零件")
        OfflineQaResponseCodec.decode(response("已经更换零件"), parts)
    }

    @Test fun rejectsAmbiguousNumeralsAndMalformedGroupingWithoutDroppingEvidenceTokens() {
        val distance = contextFor("管道长度100厘米")
        OfflineQaResponseCodec.decode(response("管道长度一米"), distance)
        OfflineQaResponseCodec.decode(response("管道长度1m"), distance)
        reject(response("管道长度两米"), OfflineQaOutputError.NUMERIC_MISMATCH, distance)

        val grouped = contextFor("预算1,234.50元")
        OfflineQaResponseCodec.decode(response("预算1234.5元"), grouped)
        reject(response("预算12,34.50元"), OfflineQaOutputError.NUMERIC_MISMATCH, grouped)
        reject(response("数量1,2件"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("数量12件"))

        val count = contextFor("数量102件")
        OfflineQaResponseCodec.decode(response("数量一百零二件"), count)
        reject(response("数量一百二件"), OfflineQaOutputError.NUMERIC_MISMATCH, count)
        reject(response("数量一二百件"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("数量200件"))
        reject(response("数量一百百件"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("数量200件"))
        // Unsupported forms remain literal evidence, not equivalent to a guessed number.
        OfflineQaResponseCodec.decode(response("数量一百二件"), contextFor("数量一百二件"))
        reject(response("数量102件"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("数量一百二件"))
        reject(response("规模10000"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("规模一万亿"))
        OfflineQaResponseCodec.decode(response("规模一万亿"), contextFor("规模一万亿"))

        val percent = contextFor("比例102%")
        OfflineQaResponseCodec.decode(response("比例百分之一百零二"), percent)
        reject(response("比例百分之一百二"), OfflineQaOutputError.NUMERIC_MISMATCH, percent)
        reject(response("比例百分之1,2"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("比例1%"))
        OfflineQaResponseCodec.decode(response("比例百分之一百二"), contextFor("比例百分之一百二"))
    }

    @Test fun signedValuesAndUnknownLatinUnitsDoNotChangeMeaning() {
        val negative = contextFor("温度-5摄氏度")
        for (claim in listOf("温度负5摄氏度", "温度負5摄氏度", "温度−5摄氏度",
            "温度负五摄氏度", "温度−五摄氏度")) {
            OfflineQaResponseCodec.decode(response(claim), negative)
        }
        reject(response("温度5摄氏度"), OfflineQaOutputError.NUMERIC_MISMATCH, negative)
        reject(response("温度负5摄氏度"), OfflineQaOutputError.NUMERIC_MISMATCH,
            contextFor("温度5摄氏度"))
        OfflineQaResponseCodec.decode(response("温度正5摄氏度"), contextFor("温度+5摄氏度"))

        val percent = contextFor("变化率-5%")
        OfflineQaResponseCodec.decode(response("变化率百分之负5"), percent)
        OfflineQaResponseCodec.decode(response("变化率百分之負五"), percent)
        reject(response("变化率百分之五"), OfflineQaOutputError.NUMERIC_MISMATCH, percent)
        reject(response("变化率百分之负5"), OfflineQaOutputError.NUMERIC_MISMATCH,
            contextFor("变化率5%"))

        val mass = contextFor("剂量5mg")
        OfflineQaResponseCodec.decode(response("剂量5mg"), mass)
        reject(response("剂量5m"), OfflineQaOutputError.NUMERIC_MISMATCH, mass)
        reject(response("剂量5g"), OfflineQaOutputError.NUMERIC_MISMATCH, mass)
        reject(response("剂量5mg"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("长度5m"))
        reject(response("延迟5m"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("延迟5ms"))
        reject(response("长度三m"), OfflineQaOutputError.NUMERIC_MISMATCH, contextFor("长度三ms"))
        OfflineQaResponseCodec.decode(response("长度5m"), contextFor("长度500cm"))
    }

    private fun contextFor(evidenceText: String): OfflineQaContext {
        val localSnapshot = OfflineQaSnapshot.from(
            StructuredTranscriptInput(
                recordingId = "numeric-check",
                transcriptionId = "numeric-check-tx",
                inputContentDigest = "c".repeat(64),
                transcriptionMode = "HIGH_QUALITY",
                canonicalAssetId = "numeric-check-asset",
                canonicalSha256 = "d".repeat(64),
                canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
                totalSampleCount = 200,
                languageConfig = "zh",
                alignmentId = null,
                units = listOf(
                    StructuredTranscriptUnit(
                        EvidenceSourceRef(
                            "S00001", TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
                            "numeric-check-segment", null, null, null, false, false, 0, 200,
                        ),
                        evidenceText,
                        "zh",
                    ),
                ),
            ),
        )
        return OfflineQaContext(
            OfflineQaRequest(localSnapshot.source, "数值是什么？"),
            localSnapshot,
            listOf("S00001"),
        )
    }

    @Test fun repairOnlyOnceAndOnlyAfterConfirmedRelease() {
        assertTrue(OfflineQaRepairPolicy.mayRepair(OfflineQaOutputError.INVALID_JSON, 0, true))
        assertFalse(OfflineQaRepairPolicy.mayRepair(OfflineQaOutputError.INVALID_JSON, 1, true))
        assertFalse(OfflineQaRepairPolicy.mayRepair(OfflineQaOutputError.INVALID_JSON, 0, false))
        assertFalse(OfflineQaRepairPolicy.mayRepair(OfflineQaOutputError.INVALID_EVIDENCE, 0, true))
        assertFalse(OfflineQaRepairPolicy.mayRepair(OfflineQaOutputError.NUMERIC_MISMATCH, 0, true))
    }

    @Test fun reasonCodesAreMandatoryAndMatchStatus() {
        assertEquals(OfflineQaReason.NONE, OfflineQaResponseCodec.decode(response(), context).reason)
        assertEquals(OfflineQaReason.LIMITED_EVIDENCE, OfflineQaResponseCodec.decode(response(status = "PARTIAL"), context).reason)
        reject(response(reason = "LIMITED_EVIDENCE"), OfflineQaOutputError.INVALID_STATUS)
        reject(response(reason = "自由文本"), OfflineQaOutputError.INVALID_STATUS)
        reject(response().replace("\"reason\":\"NONE\",", ""), OfflineQaOutputError.INVALID_SHAPE)
        reject(response().replace("\"schemaVersion\":2", "\"schemaVersion\":1"), OfflineQaOutputError.INVALID_SHAPE)
    }
}
