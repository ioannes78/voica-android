package io.github.ioannes78.voica.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineQaRetrievalTest {
    internal fun snapshot(vararg texts: String): OfflineQaSnapshot = OfflineQaSnapshot.from(
        StructuredTranscriptInput(
            recordingId = "recording", transcriptionId = "transcript",
            inputContentDigest = "a".repeat(64), transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "asset", canonicalSha256 = "b".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = texts.size * 100L, languageConfig = "zh", alignmentId = null,
            units = texts.mapIndexed { i, text ->
                StructuredTranscriptUnit(
                    EvidenceSourceRef(
                        "S" + (i + 1).toString().padStart(5, '0'),
                        TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT, "segment-$i",
                        if (i % 2 == 0) "a" else "b", null, null, false, false,
                        i * 100L, (i + 1) * 100L,
                    ), text, "zh",
                )
            },
        ),
    )

    @Test
    fun chineseQuestionFindsRelevantPhraseAndNeighbor() {
        val source = snapshot("天气很好", "项目预算五十万元", "财务负责审批", "设备运行正常")
        val result = OfflineQaRetrieval().retrieve(OfflineQaRequest(source.source, "项目预算是多少？"), source)
        assertEquals(listOf("S00002", "S00001", "S00003"), result.candidates.map { it.anchor.ref })
    }

    @Test
    fun normalizedMixedTextAndNumericMatchRankFirst() {
        val source = snapshot("ERP预算100万元", "erp预算200万元", "设备200台")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
            .retrieve(OfflineQaRequest(source.source, "ＥＲＰ预算２００万元"), source)
        assertEquals("S00002", result.candidates.first().anchor.ref)
        assertTrue("S00003" !in result.allowedRefs)
    }

    @Test
    fun noMatchAndNumberOnlyReturnEmpty() {
        val source = snapshot("预算50万元", "设备正常")
        val retrieval = OfflineQaRetrieval()
        assertTrue(retrieval.retrieve(OfflineQaRequest(source.source, "火星殖民"), source).candidates.isEmpty())
        assertTrue(retrieval.retrieve(OfflineQaRequest(source.source, "50"), source).candidates.isEmpty())
    }

    @Test
    fun scopeAppliesToSeedsAndNeighbors() {
        val source = snapshot("预算方案", "预算方案", "预算方案", "其他内容")
        val request = OfflineQaRequest(source.source, "预算", speakerId = "a", sampleRange = OfflineQaSampleRange(100, 300))
        assertEquals(listOf("S00003"), OfflineQaRetrieval().retrieve(request, source).candidates.map { it.anchor.ref })
    }

    @Test
    fun tiesAreStableAndDirectMatchesPrecedeNeighbors() {
        val source = snapshot("预算方案", "其他内容", "预算方案", "其他内容")
        val request = OfflineQaRequest(source.source, "预算")
        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 2))
        repeat(5) {
            assertEquals(listOf("S00001", "S00003"), retrieval.retrieve(request, source).candidates.map { it.anchor.ref })
        }
    }

    @Test
    fun rejectsDifferentSnapshotEvenWithSamePositionalIds() {
        val source = snapshot("预算方案")
        val changed = snapshot("预算取消")
        assertTrue(runCatching {
            OfflineQaRetrieval().retrieve(OfflineQaRequest(source.source, "预算"), changed)
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun defaultCapAndDedupPreserveWholeExcerpts() {
        val source = snapshot(*Array(20) { "预算方案完整内容 $it" })
        val result = OfflineQaRetrieval().retrieve(OfflineQaRequest(source.source, "预算方案"), source)
        assertEquals(12, result.candidates.size)
        assertEquals(12, result.allowedRefs.size)
        result.candidates.forEach { assertEquals(source.resolve(it.anchor.ref)?.excerpt, it.excerpt) }
    }

    internal fun history(s: OfflineQaSnapshot, vararg claims: OfflineQaClaim): List<OfflineQaHistoryTurn> {
        val context = OfflineQaContext(OfflineQaRequest(s.source, "会议任务"), s, s.evidence.map { it.anchor.ref })
        return listOf(OfflineQaHistoryTurn(OfflineQaResult(context, OfflineQaStatus.ANSWERED, claims.toList())))
    }

    @Test fun ordinalFollowUpRetrievesCurrentSourceAndNotOtherTask() {
        val s = snapshot("设备采购由李明负责", "提交项目预算由张华负责", "生产线验收由王工负责", "项目预算审批由财务负责")
        val h = history(s, OfflineQaClaim("设备采购", listOf("S00001")), OfflineQaClaim("提交项目预算", listOf("S00002")))
        val request = OfflineQaRequest(s.source, "第二项由谁负责？")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0)).retrieve(request, s, h)
        assertEquals("S00002", result.candidates.first().anchor.ref)
        assertTrue("S00004" in result.allowedRefs)
        assertTrue("S00001" !in result.allowedRefs)
        assertTrue("S00003" !in result.allowedRefs)
        assertEquals(request.question, result.request.question)
    }

    @Test fun demonstrativeOnlyResolvesSingleLatestClaim() {
        val s = snapshot("项目预算50万元", "设备采购")
        val h = history(s, OfflineQaClaim("项目预算", listOf("S00001")))
        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        assertEquals(setOf("S00001"), retrieval.retrieve(OfflineQaRequest(s.source, "多少钱？"), s, h).allowedRefs)
        val ambiguous = history(s, OfflineQaClaim("项目预算", listOf("S00001")), OfflineQaClaim("设备采购", listOf("S00002")))
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "多少钱？"), s, ambiguous).candidates.isEmpty())
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "第五项呢？"), s, h).candidates.isEmpty())
    }

    @Test fun standaloneQuestionDoesNotInheritHistoryAndScopeStillApplies() {
        val s = snapshot("项目预算50万元", "设备采购由李明负责")
        val h = history(s, OfflineQaClaim("项目预算", listOf("S00001")))
        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        assertEquals(setOf("S00002"), retrieval.retrieve(OfflineQaRequest(s.source, "设备采购"), s, h).allowedRefs)
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "多少钱？", speakerId = "b"), s, h).candidates.isEmpty())
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "多少钱？", sampleRange = OfflineQaSampleRange(100, 200)), s, h).candidates.isEmpty())
    }

    @Test fun staleHistoryRejectedEvenIfIdsMatch() {
        val s = snapshot("项目预算50万元")
        val old = snapshot("项目预算60万元")
        val h = history(old, OfflineQaClaim("项目预算", listOf("S00001")))
        assertTrue(runCatching { OfflineQaRetrieval().retrieve(OfflineQaRequest(s.source, "多少钱？"), s, h) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun latestRefusalDoesNotReviveOlderHistory() {
        val s = snapshot("项目预算50万元")
        val h = history(s, OfflineQaClaim("项目预算", listOf("S00001")))
        val empty = OfflineQaContext(OfflineQaRequest(s.source, "火星殖民"), s, emptyList())
        val refusal = OfflineQaHistoryTurn(OfflineQaResult(empty, OfflineQaStatus.INSUFFICIENT_EVIDENCE, emptyList()))
        assertTrue(OfflineQaRetrieval().retrieve(OfflineQaRequest(s.source, "多少钱？"), s, h + refusal).candidates.isEmpty())
    }

    @Test fun chineseNumberAloneCannotSeedUnrelatedEvidence() {
        val s = snapshot("设备数量五十台", "采购预算三千元")
        for (question in listOf("五十", "三千", "请问五十？", "５０")) {
            assertTrue(OfflineQaRetrieval().retrieve(OfflineQaRequest(s.source, question), s).candidates.isEmpty())
        }
    }

    @Test fun boundedDomainAliasesRetrieveWithoutReplacingOriginalText() {
        val s = snapshot("供货商报盘已下调", "设备运行正常", "仓库正在清洁")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
            .retrieve(OfflineQaRequest(s.source, "供应商报价"), s)
        assertEquals(setOf("S00001"), result.allowedRefs)
        assertEquals("供货商报盘已下调", result.candidates.single().excerpt)
    }

    @Test fun directionalMaintenanceHintPreservesExactHitPriorityAndSource() {
        val s = snapshot("停机检修两天", "机器恢复运行时间为周一", "食堂供应午餐")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
            .retrieve(OfflineQaRequest(s.source, "机器什么时候恢复"), s)
        assertEquals(listOf("S00002", "S00001"), result.candidates.map { it.anchor.ref })
        assertEquals("停机检修两天", result.candidates.last().excerpt)
        assertTrue(result.candidates.all { it.source == s.source })
    }

    @Test fun directionalTopicDoesNotReverseExpandDocument() {
        val s = snapshot("机器什么时候恢复", "设备停机检修两天")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
            .retrieve(OfflineQaRequest(s.source, "停机检修"), s)
        assertEquals(setOf("S00002"), result.allowedRefs)
    }

    @Test fun capacityVariantMatchesWithoutRewritingEvidence() {
        val s = snapshot("产量不够需要加班", "食堂供应午餐")
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
            .retrieve(OfflineQaRequest(s.source, "生产能力不足怎么解决"), s)
        assertEquals(setOf("S00001"), result.allowedRefs)
        assertEquals("产量不够需要加班", result.candidates.single().excerpt)
    }

    @Test fun rareQueryFeatureWinsAgainstFrequentTopicBeyondDefaultCap() {
        val s = snapshot(*(Array(16) { "设备正常" } + arrayOf("校准完成")))
        val request = OfflineQaRequest(s.source, "设备校准")
        val topOne = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 1, neighborRadius = 0))
        assertEquals(listOf("S00017"), topOne.retrieve(request, s).candidates.map { it.anchor.ref })
        val result = OfflineQaRetrieval().retrieve(request, s)
        assertEquals("S00017", result.candidates.first().anchor.ref)
        assertEquals(12, result.candidates.size)
        assertEquals(result.candidates.map { it.anchor.ref },
            OfflineQaRetrieval().retrieve(request, s).candidates.map { it.anchor.ref })
        result.candidates.forEach { assertEquals(s.resolve(it.anchor.ref), it) }
    }

    @Test fun rarityStatisticsDoNotIncludeOutOfScopeUnits() {
        // Two in-scope units have equal base scores and equal document frequency.
        // Excluded units would break the tie if included in frequency statistics.
        val s = snapshot("设备正常", "设备正常", "校准完成", "设备正常", "闲聊", "设备正常")
        val request = OfflineQaRequest(s.source, "设备校准", speakerId = "a",
            sampleRange = OfflineQaSampleRange(0, 300))
        val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(topK = 2, neighborRadius = 0))
            .retrieve(request, s)
        assertEquals(listOf("S00001", "S00003"), result.candidates.map { it.anchor.ref })
    }

    @Test fun rarityCannotSeedNumbersOrOutOfScopeTopicHints() {
        val s = snapshot("设备数量200台", "停机检修两天", "物料已经入库")
        val retrieval = OfflineQaRetrieval()
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "200"), s).candidates.isEmpty())
        assertTrue(retrieval.retrieve(OfflineQaRequest(s.source, "机器什么时候恢复", speakerId = "a"), s)
            .candidates.isEmpty())
    }

    @Test fun generalDomainAliasesRecoverZeroBigramOverlap() {
        // These examples exercise the new dictionary, not blind validation.
        val cases = listOf(
            "告假" to "申请休假",
            "考勤" to "到岗情况",
            "加班" to "延长工时",
            "发票" to "税务票据",
            "挂号" to "预约门诊",
            "体检" to "健康检查",
            "停电" to "供电中断",
            "备份" to "制作副本",
            "招聘面试" to "求职面谈",
            "住宿" to "安排住处",
        )
        for ((question, excerpt) in cases) {
            val q = OfflineQaLexicalTokenizer.features(question, question = true)
            val e = OfflineQaLexicalTokenizer.features(excerpt)
            assertTrue(question, q.bigrams.intersect(e.bigrams).isEmpty())
            assertTrue(question, q.concepts.intersect(e.concepts).isNotEmpty())
            val s = snapshot("桌椅已经摆放", excerpt, "天气晴朗")
            val result = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
                .retrieve(OfflineQaRequest(s.source, question), s)
            assertEquals(question, setOf("S00002"), result.allowedRefs)
            assertEquals(question, s.resolve("S00002"), result.candidates.single())
        }
    }

    @Test fun generalDomainConceptsDoNotMergeDistinctTransactions() {
        val pairs = listOf(
            "定金" to "税务票据",
            "复诊" to "预约门诊",
            "考勤" to "申请休假",
            "辞职" to "求职面谈",
        )
        for ((question, excerpt) in pairs) {
            val s = snapshot(excerpt)
            assertTrue(question, OfflineQaRetrieval().retrieve(OfflineQaRequest(s.source, question), s)
                .candidates.isEmpty())
        }
    }

    @Test fun expandedConceptsRemainScopedAndKeepExactMatchFirst() {
        val s = snapshot("健康检查安排周一", "体检安排周五", "天气晴朗")
        val r = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        assertEquals(listOf("S00002", "S00001"),
            r.retrieve(OfflineQaRequest(s.source, "体检"), s).candidates.map { it.anchor.ref })
        assertEquals(setOf("S00001"),
            r.retrieve(OfflineQaRequest(s.source, "体检", speakerId = "a"), s).allowedRefs)
    }

    @Test fun explicitDocumentClauseIsStandaloneEvenWithUnrelatedHistory() {
        val s = snapshot("供货合同第三条约定验收后付款", "设备采购由李明负责",
            "培训手册第五款要求签到", "会议预算由张华负责")
        val h = history(s, OfflineQaClaim("设备采购", listOf("S00002")),
            OfflineQaClaim("会议预算", listOf("S00004")),
            OfflineQaClaim("培训签到", listOf("S00003")))
        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        for ((question, expected) in listOf(
            "供货合同第三条" to "S00001",
            "请问供货合同的第三条怎么约定" to "S00001",
            "培训手册第五款" to "S00003",
        )) {
            val q = OfflineQaRequest(s.source, question)
            assertEquals(question, OfflineQaFollowUp.Standalone, OfflineQaFollowUp.resolve(question, h))
            val without = retrieval.retrieve(q, s)
            val with = retrieval.retrieve(q, s, h)
            assertTrue(question, expected in without.allowedRefs)
            assertEquals(question, without.candidates, with.candidates)
        }
        val scoped = OfflineQaRequest(s.source, "供货合同第三条", speakerId = "b")
        val result = retrieval.retrieve(scoped, s, h)
        assertTrue("S00001" !in result.allowedRefs)
        assertTrue(result.candidates.all { it.speakerId == "b" })
    }

    @Test fun explicitClauseExclusionDoesNotResolveAmbiguousHistoricalOrdinals() {
        val s = snapshot("供货合同第三条约定验收后付款", "设备采购由李明负责",
            "会议预算由张华负责", "培训签到由王工负责")
        val h = history(s, OfflineQaClaim("设备采购", listOf("S00002")),
            OfflineQaClaim("会议预算", listOf("S00003")),
            OfflineQaClaim("培训签到", listOf("S00004")))
        assertTrue(OfflineQaFollowUp.resolve("第一项由谁负责", h) is OfflineQaFollowUp.Resolved)
        assertEquals(OfflineQaFollowUp.Unresolved, OfflineQaFollowUp.resolve("第一项由谁负责", emptyList()))
        for (question in listOf("供货合同第三条和第五条", "刚才供货合同第三条",
            "请问刚才供货合同第三条", "供货合同第三条和第一项", "供货合同第三条和第五款")) {
            assertEquals(question, OfflineQaFollowUp.Unresolved, OfflineQaFollowUp.resolve(question, h))
        }
        val empty = OfflineQaContext(OfflineQaRequest(s.source, "其他问题"), s, emptyList())
        val refusal = OfflineQaHistoryTurn(OfflineQaResult(empty, OfflineQaStatus.INSUFFICIENT_EVIDENCE, emptyList()))
        assertEquals(OfflineQaFollowUp.Unresolved,
            OfflineQaFollowUp.resolve("第一项由谁负责", h + refusal))
    }
}
