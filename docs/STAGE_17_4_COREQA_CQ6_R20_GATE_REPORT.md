# Stage 17.4 / CQ6-R20 — 受限开发收口及 P6 准入评审

评审日期：2026-12-25（Asia/Shanghai）
结论：**R16–R19 HOST/COMPILE PASS；R20 REVIEW COMPLETE；CQ6 产品 P0–P5 尚未全部达到退出标准；P6 CLOSED / NO-GO。**

本报告仅记录已审查证据与后续条件，不是 Freeze/Handoff、不授权任何设备操作、不改变任何运行时开关。不得把用户批准 R16–R20 的开发计划解释为批准安装 APK、导入真实权重或运行推理。

## 1. 唯一事实链

- 仓库：`ioannes78/voica-android`，开发分支 `stage17-fully-offline-intelligence`。
- 实际接受测试的内容基线（R19）：`36954b15e90f76fee0e5f74572c8b0b882ad48cf`。
- 主分支核验：`28ec9a837c5b0debac8e6d32ab99e0cf8d80be12`；R19 相对 main ahead 698/behind 0；PR #37 OPEN/DRAFT/UNMERGED。
- R20 为文档评审，不改 App、Room、原生库、CI、模型通道或版本。后续文档提交 SHA 与实际编译测试 SHA 分开记录，不把 R19 成绩改称 R20 代码 CI。
- 候选 build type：`coreQaProduct`，applicationId `io.github.ioannes78.voica.coreqa`，versionCode 97，versionName `1.1.0-core-qa-lock-r8`；QA 签名构建、arm64-v8a、非 debuggable。旧 `coreQa` v92 只读预检与 v97 使用相同包名；不得默认覆盖、清除或降级已安装数据。历史 .qa、生产及 .m4blab 仍独立。
- v97 在 Fast PR Gate 内编译及验证，未经过本次独立发布/交接门禁。没有可引用的 v97 实际交付 APK SHA-256 或签名指纹；不得拿之前 v92、历史 QA APK 或临时编译产物冒充精确候选。

## 2. 精确 CI 证据

| Increment | Tested HEAD | Android PR CI / run / Fast job | Quality Diagnostic | Cloud Observation |
| --- | --- | --- | --- | --- |
| R16 | 91fc5e156b5aa19ba5e7055124806529637be299 | #3330 / 51083194854 / 157733428540 PASS | #518 / 51083194885 PASS | #163 / 51083194846 CANCELLED |
| R17 | 86c6419676775808e6a7966dbb7ee3b4793fd37c | #3331 / 51086187319 / 157743893928 PASS | #519 / 51086187382 PASS | #164 / 51086187357 PASS |
| R18 | 20c26160f3be926bf89a08080237af50355ba484 | #3332 / 51195500902 / 158125078417 PASS | #520 / 51195500967 PASS | #165 / 51195501017 PASS |
| R19 | 36954b15e90f76fee0e5f74572c8b0b882ad48cf | #3333 / 51378264359 / 158740932814 PASS | #521 / 51378264212 PASS | #166 / 51378264351 PASS |

R19 Production Gate #1934 / 51378264297 SKIPPED；CoreQA Read-only APK Gate、QA APK Gate、Isolated M4B Lab QA APK Handoff 均 SKIPPED。Cloud Observation 是既有隔离安全观察，不是 v97 真机执行、原生 CPU 推理或 M4B admission 证明。R16 Cloud CANCELLED 保留原始结论（R17–R19 新的成功不是其补签）。

R19 Fast PR Gate 实际日志（非 shell 命令回显）证实：
- `CORE_QA_PINNED_CATALOG_ASSET PASS bytes=29589 sha256=58c6399afdc9898482d040abb585f74d8437b4a5eaaaf6728d471c212318614a`
- `CORE_QA_LIBRARY_GATE PASS: one scoped launcher; no jobs or dangerous permissions`
- `COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`
- `COREQA_SOURCE_BOUNDARY_R19 hostOnlyReferences=true productOwnerDenied=true runtimeEntryDenied=true offlineQaDenied=true lexicalOnly=true`
- R5–R19 累计 16 个 Kotlin stdout 验收标记均实际输出：PINNED_MANIFEST、OFFLINE_CATALOG_READER、QUARANTINE_HOST、FOREGROUND_IMPORT_HOST、QUARANTINE_LEASE_HOST、INSTALL_RECOVERY_HOST、SCOPED_JOURNAL_HOST、STORAGE_REVIEW_HOST、QUARANTINE_HANDOFF_HOST、STAGING_TRANSFER_HOST、STAGING_RECOVERY_HOST、STAGING_ROLLBACK_HOST、STAGING_RETRY_HOST、STAGING_PROMOTION_HOST、CPU_RUNTIME_REVIEW_HOST、CHAIN_REGRESSION_HOST。
- R16/R17/R18/R19 各 7/8/9/3 项具名 Kotlin 断言均非 skipped/failure/error；另有 R19 6 项 Python 源码门禁测试。末项回归真实标记：`COREQA_CHAIN_REGRESSION_HOST syntheticOnly=true partialRollback=true retryLineage=true promotionUnconfirmed=true cpuReviewOnly=true bothCopiesRetained=true activation=false`。

主机合成测试不代表 Android 文件系统原子性、真实模型权重完整性、单一设备级 owner、实际推理质量或 Android 内存/热负载测量。源码门禁为词法回归检查，不是穷尽性调用图、安全攻击证明或真机证据。

## 3. P0–P5 阶段退出判定

| 阶段 | 当前已具备 | 退出结论 / 未满足 |
| --- | --- | --- |
| P0：基线及隔离审计 | 确定精确包名、私有存储范围、主机 lease、既有 startup/validation/manager/LLM/Q&A 审计及源码/合并 manifest 检查 | 受限审计完成；完整产品恢复时必须重新审计设备共享资源、启动、权限及诊断出口。非正式产品验收 |
| P1：CoreQA 产品组件 | 真实 Room17 本地录音库、明确本地 WAV 导入、前台播放、名称搜索、目录/标签及默认导出；固定目录隔离模型暂存 UI | **PARTIAL / BLOCKED**：未接入正式模型安装/确认/激活、ASR 转写及说话人分离、CPU Direct/Long 总结、完整内容管理和统一搜索、录音/BLE 等产品能力仍须按授权范围区分。不要把 R17/R18 fake-only 接口视作接入 |
| P2：模型固定身份 | 独立原始 manifest SHA、严格冻结 Gemma descriptor 及包；主机候选模拟及 data-only hash 流程 | **METADATA PASS / WEIGHTS UNVERIFIED**：真实权重获取、私有文件持久校验和真实模型加载均未授权/验证 |
| P3：生命周期、隐私和资源 | 当前受限 UI、默认导出、无网络权限、host 取消/rollback/retry/promotion、CPU resource review、共享 lease、deny-before-owner | **HOST/COMPILE PASS WITH RESTRICTIONS**：真实 provider/backup/private UID、设备资源与热状态、实际 ASR/LLM ownership 和崩溃/恢复路径须另审，不可将 fake close 当 native release |
| P4：自动化 | R19 全套 Fast PR Gate、具名 XML/stdout、独立进程 lease、源码变异检查与完整回归；当前代码覆盖可接受 | **PASS（当前受限源码基线）**，恢复任何正式产品组件须更新验收矩阵并重新执行；不能为完整产品签字 |
| P5：APK handoff | 已在 CI 编译并核验 v97 的 package/version/R8/security/ABI/manifest/pinned asset | **COMPILE PASS / HANDOFF NOT APPROVED**：没有精确交付文件、独立 QA 发布/签名指纹/SHA 和交接批准；正式产品配置尚未形成 |

结论：R16–R20 这一组工作停止继续拆分无实际产品增量的 host micro-rounds；本次 R20 评审完成，但不把所有 CQ6 P0–P5 标为 PASS。不得进入正式 P6、合并或 Freeze。

## 4. 后续工作建议（待选择/授权的分阶段范围）

### A. 先做产品集成规划（不执行真实模型或设备操作）
1. 定义独立的 CoreQA 产品组件矩阵及必要权限，继续复用原项目真实实现，不能直接引入全 AppContainer 或旧 .qa 的自动启动/下载路径。
2. 将 R10–R18 的安全基础转为可审计的正式接口：明确真实安装的事务提交、保留源、可恢复状态、失败后不可误判成功、确认/激活的先决条件。当前 R17 保持 REQUESTED、无 marker/pointer，R18 executionAllowed=false；这不是可执行安装。
3. ASR（独立模型、VAD/标点、说话人分离及时间轴）和 Direct/Long summary 分别制定真实组件接入方案。复用单一现有 owner；CoreQA CPU-only、无 AUTO/GPU fallback、无 Q&A 执行、无云端 fallback；不得改变 frozen Direct/Long contracts、Room17 或 M4B。
4. 仅在正式授权后修改受限入口；先 host/compile + 独立 QA 证据，明确变化影响，不得删除当前 deny guards 以便让测试变绿。

### B. 另行批准的受限候选 APK 交接（不是完整产品 P6）
在当前 v97 能力范围内，可以提出仅本地 WAV/播放/隐私/受控隔离界面的探索性验证方案，而非实际执行。先独立批准生成与交付精确 v97 APK，再核验 HEAD、QA signer 指纹、APK SHA-256、package/version、arm64、merged manifest、禁止组件、无网络及明确 retention（1 day）；不得下载历史同名产物替代，也不得通过 `[COREQA-APK]` 标题触发历史 v92 gate 来冒充 product v97。若需新 QA build gate，先审查并授权该 gate 的范围。正式安装与设备操作须另行明确批准。

### C. P6 真机门禁清单（仍 CLOSED；以下是计划，不是执行命令）
**准入记录**：审批人、审批日期、测试用例/禁止事项、候选 HEAD/APK 哈希/签名、Android 版本/设备型号/ABI/可用空间/RAM、现有 .coreqa 与旧 .qa/生产数据保护计划、合法独立的新测试素材及其 hash、日志采集范围和退出模式。先独立备份与确认同包名升级风险；不擦除应用、不覆盖旧 QA/生产、不清除历史 Poison。不把 RMX3041 先前 CQ5 操作者 6/6 报告当独立 UID/系统证据或 M4B 合格证据。

| 顺序 | 单独批准后才可开展 | 验收与停止条件 |
| --- | --- | --- |
| 1 | APK 身份/隔离、只读启动 | fingerprint、exact hash/version/ABI、package/UID/应用可见状态一致；拒绝任何额外组件或历史数据重用；不能确认即停 |
| 2 | 本地录音库与前台播放 | fresh rights-cleared PCM16 WAV <=64 MiB；导入/名称检索/播放暂停、seek、速度、退出/切换/删除与默认导出；录音文件内容不出设备；异常即停，保留源 |
| 3 | 数据隔离及受控候选文件检查 | 仅在独立许可范围内验证本地 provider、空间、hash、取消/保留；不含真实安装、激活或推理；空间、hash 或 lease 不满足即停 |
| 4 | 真正安装/确认/激活 | 仅在 A 完成、专门 APK 构建及新的真实安装授权后执行；校验 exact weights、事务状态、源保留、无历史覆盖、实际持久化与恢复；不把 checksum pass 当 runtime-ready |
| 5 | CPU 实际运行和 ASR | 单独核验资源及 single owner，先短小已授权素材；ASR、CPU Direct、Long 逐项，不并发重型模型、不运行 GPU/JNI/诊断/故障实验、不 Q&A、不联网；需要正式测试设计与单项审批 |
| 6 | 正式 Stage17.4 产品验收 | Stage17.3 核心真机 QA + Freeze/Handoff 前置依赖及 P7B 独立检索质量门槛均满足后，才可正式问答/证据回链；未满足就保持 NO-GO |

**容量观察（非实测建议）**：exact single-file Gemma payload 2,583,085,056 bytes（约 2.406 GiB）；两份私有副本的逻辑数据至少 5,166,170,112 bytes（约 4.811 GiB），如果外部来源也位于同一存储设备，还需另计源文件 2,583,085,056 bytes、文件系统/数据库/应用空间及安全余量。现有每份 staging 预检查 reserve=max(128 MiB,payload/10)+有界 metadata（实际预算依实现）；不可承诺物理可用空间或保留成功。R18 provisional host memory floor = payload + max(512 MiB,payload/2) + observed system low-memory threshold，固定部分 3,874,627,584 bytes（约 3.609 GiB）再加系统阈值；不代表真实 LiteRT CPU 峰值耗用或推荐手机 RAM，不可替代设备标定。

**异常立即停止**：签名/UID/存储路径/版本/hash 不一致、来源未知、热/内存/owner 状态不明或不足、取消后未释放、journal 无法辨认、进程异常退出、疑似旧 QA 数据变化、非预期网络、未知 marker/activation、其他运行时占用或任何非授权入口。记录最小必要证据（用例、阶段、错误码、匿名化资源记录、前后状态），不得上传录音正文/转写/真实权重/私有数据库；保持所有原始数据，未经重新审查不自动重试/删除/清理/回滚或改变 Poison。所有日志均需明确范围和批准，不假定 Android 调试或设备控制已授权。

## 5. 既有阶段依赖与独立 NO-GO

依据 `docs/STAGE_17_4_DEPENDENCY_REVISION.md` 的批准方案 B，17.4 受限实现允许先行，正式 17.4 真机验收和关闭仍须先通过 Stage17.3 核心真机 QA + Freeze/Handoff。17.3 的 Direct/Long 自动化和历史 QA APK PASS 不等同于真机 PASS，既有 APK 交接记录的保留期已过；未来应另行确认实际候选。
独立 P7B2R6 固定 holdout：micro 88.24%、macro 87.10%，低于两者均 >=90% 门槛；NO-GO，无 default promotion，不针对 holdout misses 调优，需独立授权的外部证据与前瞻评估计划。参见 `docs/STAGE_17_4_P7B2R6_COMPREHENSIVE_ACCEPTANCE.md`。P7C–P9 正式推进不允许由 CoreQA host PASS 替代。
P2-M4B1 DEFERRED/NOT CLOSED、B1-4 NO-GO，IPC_ADMISSION_ENABLED=false、FAULT_INJECTION_ENABLED=false、trustedEnrollment=false，历史 P2-M3 Poison 保持不变。禁止 native/GPU/JNI/fault 实验、M4B admission、第二 engine、cloud fallback、Freeze/merge。

## 6. 签核建议

1. 记录 R16–R19 受限 host/compile 测试通过及 R20 报告完成。
2. **不签发完整 P0–P5 产品退出，不开放 P6。**
3. 建议下一步停止继续追加合成数据小阶段：先确认后续 A/B 的目标与权限范围，形成产品组件恢复/准入方案及分阶段交付计划；A 的受限开发不自动授权 B/C，B 不自动授权设备执行。正式阶段仍依方案 B 的 Stage17.3 前置规则。
