package io.github.ioannes78.voica.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** De-overlapped synthetic P7B2R2 development corpus; not external validation or part of the frozen holdout. */
class OfflineQaRetrievalGeneralizationTest {
    internal data class Case(
        val id: String,
        val category: String,
        val excerpt: String,
        val question: String,
        val answerable: Boolean,
        val rationale: String,
    )

    internal val cases = listOf(
        Case("r2-pos-001", "paraphrase", "设备更新采购经费由财务部列支", "买设备的费用由哪个部门承担", true, "新增去重开发样本；采购经费承担部门由证据直接陈述。"),
        Case("r2-pos-002", "paraphrase", "供货商承诺四个工作日内送达", "供应商几天能把货送来", true, "新增去重开发样本；供货方和交付周期均有明确表述。"),
        Case("r2-pos-003", "paraphrase", "车间负责人由周主管统筹", "生产主管是谁", true, "新增去重开发样本；车间负责人与生产主管指向同一岗位。"),
        Case("r2-pos-004", "paraphrase", "成品库存因包装更新而滞销", "仓库里的产品是不是卖不出去", true, "新增去重开发样本；库存滞销由证据直接陈述。"),
        Case("r2-pos-005", "paraphrase", "供货企业已将本季度报价下调", "供应商价格是否降低", true, "新增去重开发样本；供货方报价下调由证据直接陈述。"),
        Case("r2-pos-006", "paraphrase", "来料质检结论为不合格", "检测结果有没有没过关", true, "新增去重开发样本；检测结果及否定状态均有明确表述。"),
        Case("r2-pos-007", "paraphrase", "员工调岗至技术部门", "岗位调整后被安排到哪个部门", true, "新增去重开发样本；调岗事实及目标部门均有明确表述。"),
        Case("r2-pos-008", "paraphrase", "客户应收款已超过合同账期", "客户欠款是否已经拖欠", true, "新增去重开发样本；应收款逾期状态由证据直接陈述。"),
        Case("r2-pos-009", "paraphrase", "设备停机后安排检修两天", "机器停机维修需要几天", true, "新增去重开发样本；停机检修时长由证据直接陈述。"),
        Case("r2-pos-010", "paraphrase", "新员工培训改用网络授课", "入职学习是不是在线上进行", true, "新增去重开发样本；培训方式由证据直接陈述。"),
        Case("r2-pos-011", "paraphrase", "售后维修更换了损坏的控制模块", "设备损坏后由谁进行售后维修", true, "新增去重开发样本；损坏部件及售后维修措施均有明确表述。"),
        Case("r2-pos-012", "paraphrase", "部门经理审批了员工请假申请", "请假手续是否经过批准", true, "新增去重开发样本；请假审批状态由证据直接陈述。"),
        Case("r2-pos-013", "paraphrase", "产量不足时决定增加夜班", "产能不够准备采取什么措施", true, "新增去重开发样本；产能不足及增加班次的措施均有明确表述。"),
        Case("r2-pos-014", "paraphrase", "试制样件已寄交客户评估", "样品最终交给哪一方确认", true, "新增去重开发样本；试制样件接收方及确认目的均有明确表述。"),
        Case("r2-pos-015", "paraphrase", "厂区租赁协议将在年底终止", "租约什么时候到期", true, "新增去重开发样本；租约与租赁协议为明确同义表述。"),
        Case("r2-pos-016", "paraphrase", "设备故障由轴承磨损造成", "机器为什么坏了", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-017", "paraphrase", "设备维修由维修组负责", "机器检修谁处理", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-018", "paraphrase", "供应商供货周期为三天", "供货商交货要几天", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-019", "paraphrase", "采购计划已批准", "购买安排批下来了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-020", "paraphrase", "库存商品已全部售出", "仓库货物还剩多少", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-021", "paraphrase", "维修申请已提交", "修理申请有没有交", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-022", "paraphrase", "员工调岗到研发部", "换岗后去哪个部门", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-023", "paraphrase", "客户欠款已经结清", "应收款还拖欠吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-024", "paraphrase", "合同续签已完成", "协议续约了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-025", "paraphrase", "生产设备检修由机修组排期", "机器维修计划由哪个小组负责", true, "新增去重开发样本；设备检修责任小组由证据直接陈述。"),
        Case("r2-pos-026", "paraphrase", "生产线停产两天", "机器停止生产多久", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-027", "paraphrase", "在线培训安排周五", "网上授课是什么时候", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-028", "paraphrase", "保修期内免费更换", "售后坏件怎么处理", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-029", "paraphrase", "审批由部门经理签署", "谁批准文件", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-030", "paraphrase", "试制样件寄出", "样品发给谁", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-031", "paraphrase", "租用厂房明年到期", "房屋租赁什么时候结束", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-032", "paraphrase", "设备采购由王工负责", "谁负责买设备", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-033", "paraphrase", "客户报价单已发送", "供应商价格单发了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-034", "paraphrase", "仓库货物滞销", "库存卖不出去了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-035", "paraphrase", "产量不够需要加班", "生产能力不足怎么解决", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-036", "paraphrase", "生产主管李工负责排班安排", "谁来管车间排班", true, "新增去重开发样本；生产主管与车间管理职责均有明确表述。"),
        Case("r2-pos-037", "paraphrase", "设备复机时间为周一", "机器何时恢复运行", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-038", "paraphrase", "设备检修安排周末", "机器什么时候维修", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-039", "paraphrase", "售后服务已更换模块", "产品故障怎么解决", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-040", "paraphrase", "质量检验结果不合格", "检测是否过关", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-041", "paraphrase", "岗位变动通知已发布", "员工调岗通知发了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-042", "paraphrase", "应收款逾期30天", "客户欠款超期多久", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-043", "paraphrase", "员工实习安排在技术部门", "岗位实践被安排到哪里", true, "新增去重开发样本；实习安排及所在部门由证据直接陈述。"),
        Case("r2-pos-044", "paraphrase", "样品由客户确认", "试样谁验收", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-045", "paraphrase", "线上教学面向新员工", "培训是不是在网上", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-046", "paraphrase", "审批文件需要签名", "材料谁签字", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-047", "paraphrase", "交货期限为月底", "最晚什么时候交付", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-048", "paraphrase", "供应商报盘已下调", "供货价格下降了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-049", "paraphrase", "机器修理需要两天", "设备检修多久", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-pos-050", "paraphrase", "采购成本降低10%", "买设备花费减少了吗", true, "独立撰写的中文改述样本；证据句直接陈述所问事实。"),
        Case("r2-neg-001", "alias_collision", "供应商通讯录已更新", "供应商报价是多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-002", "alias_collision", "设备维修预算已经审批", "设备维修是否完成", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-003", "alias_collision", "合同签署流程已更新", "合同续签了吗", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-004", "alias_collision", "客户投诉已经受理", "客户欠款还了吗", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-005", "alias_collision", "机器停机原因待查", "机器何时复机", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-006", "alias_collision", "培训教材已经印刷", "网上培训安排在哪天", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-007", "alias_collision", "产品外观设计已定稿", "产品售后如何处理", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-008", "alias_collision", "主管已经安排排班", "主管签字了吗", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-009", "alias_collision", "生产线地面已经清洁", "生产能力不足怎么办", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-010", "alias_collision", "试制流程已经结束", "试制件谁确认", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-011", "alias_collision", "厂房租金已经支付", "租赁合同还续约吗", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-012", "alias_collision", "供应商银行账户已变更", "供应商报价下调了吗", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-013", "alias_collision", "检测设备已经校准", "产品质检是否合格", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-014", "alias_collision", "质量报告已经上传", "产品缺陷原因是什么", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-015", "alias_collision", "维修检查表已经填写", "机器停机维修多久", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-016", "alias_collision", "员工考勤记录已归档", "员工调岗到哪里", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-017", "alias_collision", "账目核对工作已完成", "客户欠款逾期多少天", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-018", "alias_collision", "供应商资质已经审核", "供货商交货周期多长", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-019", "alias_collision", "采购会议安排在周五", "采购预算是多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-020", "alias_collision", "仓库消防检查已经完成", "库存商品还剩多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-021", "alias_collision", "维修人员培训已经完成", "设备维修费用是多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-022", "alias_collision", "签名模板已经更新", "这份文件谁签字", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-023", "alias_collision", "在线会议软件已安装", "培训是不是网上授课", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-024", "alias_collision", "样品颜色已经确认", "样件由谁验收", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-025", "alias_collision", "租赁押金已经收到", "租赁协议何时到期", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-026", "context_mismatch", "物流承运商已经联系", "货物最晚何时交付", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-027", "context_mismatch", "机器操作手册已经修订", "机器故障原因是什么", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-028", "context_mismatch", "客户满意度调查已经启动", "客户投诉集中在哪里", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-029", "context_mismatch", "工资系统已经升级", "工资上调了百分之几", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-030", "context_mismatch", "项目进度会议已经召开", "项目预算金额是多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-031", "context_mismatch", "安全标识已经安装", "安全培训有哪些人员参加", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-032", "context_mismatch", "测试设备已经入库", "产品测试结果是否通过", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-033", "context_mismatch", "包装件已经送达", "包装材料使用什么材质", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-034", "context_mismatch", "库存软件已经采购", "仓库实际库存数量多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-035", "context_mismatch", "设备采购说明书已完成归档", "采购设备的具体型号是多少", false, "新增去重硬负例；证据仅说明说明书归档，未提供采购设备型号。"),
        Case("r2-neg-036", "context_mismatch", "生产线已经重新刷漆", "生产计划何时开始", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-037", "context_mismatch", "物流团队培训已经完成", "货物采用什么运输方式", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-038", "context_mismatch", "成本中心编码已经修改", "产品成本降低了多少", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-039", "context_mismatch", "审批表模板已经创建", "本次申请由谁批准", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-040", "context_mismatch", "设备保养手册已经修订", "设备下次维护时间", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-041", "context_mismatch", "配送车辆已经清洗", "订单是否延迟交付", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-042", "context_mismatch", "保修政策页面已经发布", "产品保修期限是几年", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-043", "context_mismatch", "供应商发票格式已经更新", "供应商报价有效期多久", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-044", "context_mismatch", "维修备件已经入库", "机器维修目前是否完成", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-045", "context_mismatch", "仓库通风已经检查", "库存是否出现短缺", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-046", "context_mismatch", "样品室已经清洁", "样品何时寄给客户", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-047", "context_mismatch", "部门会议室已经翻新", "员工调岗去了哪个部门", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-048", "context_mismatch", "质量体系认证已经取得", "产品质量抽检结果如何", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-049", "context_mismatch", "合同文件已经归档", "合同付款条件是什么", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。"),
        Case("r2-neg-050", "context_mismatch", "退款流程文件已经起草", "客户退款是否到账", false, "问题与转写存在主题词或概念关联，但该句未陈述问题所需事实。")
    )

    internal fun snapshot(c: Case): OfflineQaSnapshot = OfflineQaSnapshot.from(
        StructuredTranscriptInput(
            recordingId = c.id,
            transcriptionId = "transcript-" + c.id,
            inputContentDigest = "c".repeat(64),
            transcriptionMode = "HIGH_QUALITY",
            canonicalAssetId = "asset-" + c.id,
            canonicalSha256 = "d".repeat(64),
            canonicalProfileId = "CANONICAL_PCM16_16000_MONO_WAV_V1",
            totalSampleCount = 16000L,
            languageConfig = "zh",
            alignmentId = null,
            units = listOf(
                StructuredTranscriptUnit(
                    EvidenceSourceRef(
                        "S00001",
                        TranscriptEvidenceSourceKind.TRANSCRIPT_SEGMENT,
                        "segment-0",
                        "speaker-a",
                        null,
                        null,
                        false,
                        false,
                        0L,
                        16000L,
                    ),
                    c.excerpt,
                    "zh",
                ),
            ),
        ),
    )

    @Test
    fun independentDevelopmentCorpusReportsRecallAndHardNegativePrecision() {
        assertEquals(100, cases.size)
        assertEquals(100, cases.map { it.id }.distinct().size)
        assertTrue(cases.all { it.rationale.isNotBlank() && it.question.isNotBlank() && it.excerpt.isNotBlank() })
        assertEquals(50, cases.count { it.answerable })
        assertEquals(50, cases.count { !it.answerable })

        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        val packer = OfflineQaContextPacker()
        var positiveHits = 0
        var negativeEmpty = 0
        var falsePositives = 0
        var totalCandidates = 0
        var packedEvidence = 0
        var budgetFailures = 0

        for (c in cases) {
            val source = snapshot(c)
            val request = OfflineQaRequest(source.source, c.question)
            val result = retrieval.retrieve(request, source)
            val repeated = retrieval.retrieve(request, source)
            assertEquals(c.id, result.allowedRefs, repeated.allowedRefs)
            assertEquals(c.id, result.allowedRefs.size, result.candidates.size)
            result.candidates.forEach { evidence ->
                assertEquals(c.id, source.resolve(evidence.anchor.ref), evidence)
                assertEquals(c.id, source.source, evidence.source)
                assertEquals(c.id, c.excerpt, evidence.excerpt)
            }
            totalCandidates += result.candidates.size
            if (c.answerable) {
                if ("S00001" in result.allowedRefs) positiveHits++
                else println("QA_R2_MISS id=${c.id} category=${c.category}")
            } else if (result.candidates.isEmpty()) {
                negativeEmpty++
            } else {
                falsePositives++
                println("QA_R2_FALSE_POSITIVE id=${c.id} category=${c.category} refs=${result.allowedRefs}")
            }

            when (val packed = packer.pack(source, result)) {
                is OfflineQaPackingResult.Ready -> {
                    assertTrue(c.id, result.allowedRefs.containsAll(packed.context.allowedRefs))
                    assertTrue(c.id, packed.estimatedInputTokens <= OfflineQaPromptContract.MAX_ESTIMATED_INPUT)
                    packedEvidence += packed.context.allowedRefs.size
                }
                OfflineQaPackingResult.NoCandidates -> Unit
                OfflineQaPackingResult.BudgetExceeded -> budgetFailures++
            }
        }

        fun ratio(n: Int, d: Int): String =
            if (d == 0) "NA" else "%.4f".format(java.util.Locale.ROOT, n.toDouble() / d)

        println(
            "QA_R2 all cases=${cases.size} positives=50 hits=$positiveHits " +
                "positiveRecall=${ratio(positiveHits, 50)} negatives=50 empty=$negativeEmpty " +
                "hardNegativeEmpty=${ratio(negativeEmpty, 50)} falsePositives=$falsePositives " +
                "candidatePrecision=${ratio(positiveHits, totalCandidates)} " +
                "totalCandidates=$totalCandidates packedEvidence=$packedEvidence budgetFailures=$budgetFailures",
        )
        cases.groupBy { it.category }.forEach { (category, group) ->
            val positivesInGroup = group.filter { it.answerable }
            val negativesInGroup = group.filterNot { it.answerable }
            val hits = positivesInGroup.count { c ->
                val source = snapshot(c)
                retrieval.retrieve(OfflineQaRequest(source.source, c.question), source).allowedRefs.contains("S00001")
            }
            val empty = negativesInGroup.count { c ->
                val source = snapshot(c)
                retrieval.retrieve(OfflineQaRequest(source.source, c.question), source).candidates.isEmpty()
            }
            println(
                "QA_R2_CATEGORY $category positives=${positivesInGroup.size} hits=$hits " +
                    "recall=${ratio(hits, positivesInGroup.size)} negatives=${negativesInGroup.size} " +
                    "empty=$empty hardNegativeEmpty=${ratio(empty, negativesInGroup.size)}",
            )
        }
        assertEquals(0, budgetFailures)
    }

    @Test
    fun r2DevelopmentCorpusHasNoExactTextOrQuestionOverlapWithFixedDevelopment() {
        val fixedDevelopment = OfflineQaRetrievalBenchmarkTest().fixtures
            .filter { it.split == "development" && it.invalid.isEmpty() }
        val fixedQuestions = fixedDevelopment.map { it.question }.toSet()
        val fixedExcerpts = fixedDevelopment.flatMap { it.excerpts }.toSet()

        assertEquals(cases.size, cases.map { it.question }.distinct().size)
        assertEquals(cases.size, cases.map { it.excerpt }.distinct().size)
        assertTrue(cases.none { it.question in fixedQuestions })
        assertTrue(cases.none { it.excerpt in fixedExcerpts })
    }

    @Test
    fun explicitLeaseAliasMatchesLeaseEvidenceButNotGenericContractRenewal() {
        val retrieval = OfflineQaRetrieval(OfflineQaRetrievalConfig(neighborRadius = 0))
        val positive = Case(
            "lease-alias-positive", "paraphrase", "厂区租赁协议将在年底终止",
            "租约什么时候到期", true, "租约与租赁协议的明确同义表达。",
        )
        val positiveSnapshot = snapshot(positive)
        assertEquals(
            setOf("S00001"),
            retrieval.retrieve(OfflineQaRequest(positiveSnapshot.source, positive.question), positiveSnapshot).allowedRefs,
        )

        val negative = Case(
            "lease-alias-negative", "context_mismatch", "商业合同续约一年",
            "租约什么时候到期", false, "通用合同续约不证明该合同属于租约。",
        )
        val negativeSnapshot = snapshot(negative)
        assertTrue(
            retrieval.retrieve(OfflineQaRequest(negativeSnapshot.source, negative.question), negativeSnapshot)
                .candidates.isEmpty(),
        )
    }
}
