# CQ6 正式产品集成 — D 综合 QA 准入审计草案（未签核）

日期：2026-12-30（Asia/Shanghai）。本文件是产品缺口与串行验收计划，不是新代码测试报告、真实操作许可、Freeze/Handoff 或 P6 许可。A–E 开发授权不能替代真实权重获取、安装、激活、推理、APK 交付及设备执行的独立许可。

## 1. 精确基线和证据边界

- 已核验 main `28ec9a837c5b0debac8e6d32ab99e0cf8d80be12`，开发分支 `1e09d90c023d906182877f455c53d4fe656428eb` 相对 main ahead 722/behind 0；PR #37 OPEN/DRAFT/UNMERGED；模型通道 main `6aa111fd973f87254ac7edbcae7260ac17d4b5d1` 未变化。
- C4 实测 HEAD `1e09d90c023d906182877f455c53d4fe656428eb`：Android PR CI #3357 / 52759739790 / Fast PR Gate 163297158187 SUCCESS，实际日志 `CQ6_SUMMARY_TERMINAL_COMMIT committedResultPreserved=true ownerHeldThroughCommit=true nativeExecution=false`、`CQ6_LONG_SOURCE_BINDING boundNodes=true exactFinalEvidence=true changedSourceDenied=true resumeIdentity=true nativeExecution=false`、R19 lexical 与 R8 compile-only/no publish/device 均输出。Quality #545 / 52759739776 / 163297157530 SUCCESS（临时诊断注入和 releaseQa compile 均通过）。Production #1958 及三个 handoff gate SKIPPED。Cloud #190 / 52759739796 SUCCESS（独立旧隔离 Lab observation，非 CoreQA 设备或 native 执行证据）。
- C5 独立候选 `d4932676d04ce504c6157587056dec494f9ac9fb`，只读结果界面与现有 Room 事务，尚未推送开发分支及运行 CI。审阅候选不能替代精确最终 HEAD 的 Fast Gate。
- 独立复核 R20、CQ6_PROGRESS、Stage17 ROADMAP、17.4 dependency revision、17.3 automated gate 和 P7B2R6 acceptance。R20 文档评审用 R19 的测试基线；不能当作新代码测试。历史设备记录、P2-M4B1、Poison、P7B holdout 未发生变化。

## 2. 产品功能与未闭环点（源码事实）

| 项目 | 已有实际代码 | P1 产品闭环缺口/判定 |
|---|---|---|
| 固定模型身份/目录 | readProductInventory、精确 raw manifest SHA 与 descriptor 校验，9 项语音模型元数据 + Gemma | 真实权重未获取、未装载、未验证。目录只读元数据不代表 READY。 |
| 安装/源保留 | CoreQaProductInstallTransaction、现有 ModelStorage/Journal、Gemma quarantine、speech cache 的 strict import/stage/atomic promote | 数据事务代码存在；CoreQA UI 仅 Gemma 隔离暂存，正式本地 speech import 与 install caller 仍被 R19 gate 拒绝。安装数据路径不是 native-ready。 |
| 确认/激活 | CoreQaProductConfirmationTransaction 复用 marker/pointer、journal CAS、明确 recovery | pinned real factory 的 fixtureWriteScope 为 false；mutateFixture guard 在打开 storage 前拒绝。不得用 caller boolean 替换、直接写 marker 或跳过真实 CPU validation/release receipt。 |
| CPU owner/resource | CoreQaProductCpuAdmission、CoreQaProtectedCpuTask、model-use registry、OS storage lease、exact ready/builtin binding、fresh resource 预算 | executionAllowed 恒 false；无 native handle/caller。completeProtectedCpuTask 的 releaseConfirmed boolean 仅为准备契约，不是真实 release 证据。实际 native release/uncertainty 需同一 owner 证明，不能清 Poison。 |
| 文件 ASR / VAD / 标点 | 既有 TranscriptionCoordinator、FileTranscriptionPipelineRunner、bound canonical lineage、现有 TranscriptionRepository | 既有 provider 使用普通 active model 路径；CoreQA preparation 未直接复用 native pipeline。需受保护 scope-to-provider 适配、业务 cancellation/close，不能创建第二套 pipeline/数据库。 |
| 说话人分离 | DiarizationCoordinator、AutoDiarizationPostProcessor、既有 alignment 与 Room lineage 事务 | CoreQA 没有运行入口；须 ASR 确认释放后独立重新准入，对应 speaker/alignment exact inputs，不能同时占用两个重型任务。 |
| CPU Direct/Long | AppLocalLlmRuntime、OfflineSummaryCoordinator、OfflineSummaryLongRunner、既有 frozen AUTO→CPU safety、Room exact source/evidence binding | AppLocalLlmRuntime 的构造/registry 和生成仍被 CoreQaPolicy 拒绝；普通 ModelManager 不可引入隔离包。当前 protected preparation 无实际 generate adapter；普通 runtime 的 lease.close 不能直接当作 native release receipt。 |
| 内容和证据 | C5 当前有效转写/修订/总结读取，原 Room selection 和 AiSummaryRevisionCodec | C5 只读，未完整提供 edit/adopt/history/search/export、证据 playback jump/word-level sync；未做 UI 真机验证。完整产品页面不得直接构造全 AppContainer。 |
| QA/隐私 | 独立包名、现有 noBackup 私有数据、manifest/source tripwire、Fast PR Gate | 设备签名/UID/存储/权限/网络、热、内存、真实 native lifetime、异常恢复均需后续独立验证。源码 gate 不是穷尽调用图。 |

**判定：不能签发 CQ6 P1 completion 或 P0–P5 总体 PASS。** C5 是产品只读增量，不是正式安装或推理闭环。当前仍没有适合以「可执行完整核心产品」名义交付的 QA APK。

## 3. 后续需实现的正式入口及串行依赖（不是执行许可）

1. A 实际入口：在既有隔离容器内审核最小 app-private root、固定 catalog、用户明确单项请求、防进程/后台自动执行，复用已有 strict install owner。确认与激活拆独立调用，前者必须由同一已验证 model identity/journal/lease 的真实验证与可靠释放证据驱动；后者复核 marker/pointer、权限和 CAS。对未确认/取消/不确定 journal 保留源和历史，不盲目恢复。任何授权信号不得由 package、preference、debug intent、fixture、caller boolean 推导。
2. Native adapter 实现前审核现有 runtime/provider 实际 close、failure、cancellation、process lifetime、resource probe 和 frozen contracts。仅复用原 engine/coordinator；验证和业务推理严格 CPU；严禁 structured GPU、M4B/IPC/fault/Poison reset。scope 绑定真实模型句柄须不暴露路径给 UI。需明确一个真正的 typed terminal/lifetime receipt，不能转换 fake evidence 或只看 Closeable 调用成功；无法证明释放则保留保护并拒绝新 owner。
3. B：ready/builtin snapshot、BoundFileTranscriptionInput、原 shared pipeline 与 Room persistence 在同一受保护任务串接；先完成/释放 ASR，再独立准入 diarization；用 canonical lineage 验证时间轴和音频同步。保留版本选择和原现有数据。
4. C：在同一既有 application-scoped summary coordinator 与 runtime 路径复用 bound Direct/Long source 和 exact model/CPU request，全程持有重型任务保护；MAP/REDUCE/FINAL 严格串行，原 prompt/schema/repair/route 不变，显式 Resume，取消不覆盖已提交结果。不可接入 Q&A。
5. C UI：已有结果的可验证证据回链、历史/修订、文本导出与搜索必须复用现有原始内容和索引体系，逐个检查实际依赖，不导入完整生产容器、联网或后台服务。
6. D：以上真实代码接入完成后，进行精确 HEAD 的完整自动化、manifest/调用与隔离复审；只有完成且无未解释红灯才提出独立 QA 候选生成/交付审批。

## 4. 最小 QA 节点和独立授权（规划）

| 节点 | 前置 | 验收与证据 |
|---|---|---|
| D0 编译/源码及实际 Room 回归 | C4/C5 CI 串行通过；真实入口审查后的新 HEAD | 具名 XML/stdout、Fast、Quality、Cloud 独立结果；冻结 verifier、R19 tripwire、manifest、Room17、版本与 main/PR 保持；不产生可交付 APK。 |
| D1 独立 QA 候选 | D0 通过且单独批准 APK 构建/交付；若仍不具备实际入口，只能明确名为「受限只读候选」 | 精确 HEAD、APK SHA-256、签名指纹、package/version/ABI、merged manifest、禁止组件、retention 1 day；不得利用历史 [COREQA-APK] gate 交付 v92 替代 v97 或使用过期 QA 产物。 |
| D2 真机只读与隔离 | 设备操作单独许可；确认现有同包名安装升级风险、备份和新素材 | 包/UID/签名核实、<=64 MiB fresh rights-cleared WAV、本地导入与播放、取消/退出、默认导出及隔离；不获取/安装权重、不启动模型。 |
| D3 真正模型安装 | 权重来源/版本/许可证与完整 SHA 获取独立许可；真实 import/install 独立许可；设备 scope 通过 | 每个模型单独 verify/package/stage/promote，真实目录 force/atomic move、journal、保留源、取消/恢复；只得 UNCONFIRMED。确认需要单独 CPU validation 执行许可与可靠 release 证明。 |
| D4 确认、激活 | 真实验证证据与单独激活许可 | 回读 exact marker/pointer/CAS/READY，未知中断停，不能把状态写入当实际推理通过。 |
| D5 CPU ASR/Direct/Long | 推理与设备执行独立许可；D4 对应模型 READY | 先短音频 ASR/时间轴，后说话人重新准入；Direct→Long→显式 Resume→取消/终态→证据→历史/修订/导出→离线；性能/稳定性/内存/温度记录。所有重型任务串行。 |
| E Stage17.3 | D5 完整验收、正式精确 QA APK 与 17.3 真机回归全部 PASS | Freeze/Handoff 精确证据，禁止把 CI/Cloud 等同真机；在 dependency revision 与 P7B 独立质量条件未满足时不能正式 17.4/P6/Q&A。 |

止损：任一 hash/身份/权限/签名/UID/空间/热/内存/owner 证据不符、native close 不明、历史数据异常、未知 marker/journal、异常退出或网络访问，立即停止并保留源/现状，不自动删除、回滚或重试。只收最小脱敏诊断，不上传录音、转写、权重或数据库。历史 P7B holdout 88.24% micro / 87.10% macro 低于双 90% 门槛仍 NO-GO，不得调优 fixed holdout。P2-M4B1 DEFERRED/NOT CLOSED、历史 Poison 保持。

本草案不变更任何 APK gate、运行许可、Room、模型通道或 main。执行环境中断期间仅基于 GitHub exact source 完成只读审计；未做新的编译或测试。

## 5. 具体原生边界追加核查（只读）

- LiteRtLmModelCandidateValidator.observeCpuCandidateValidation 仅报告 conversation initialization / EXPLICIT_CPU / CLOSE_CALLS_RETURNED；SherpaModelCandidateValidator 同类 observation。现有 CpuCandidateValidationObservation.confirmsNativeRelease及 authorizesConfirmation 恒 false；A4 review 按 exact identity、runtime、coverage/backend 检查，但不授予释放。不得修改 observation 使其自证授权。
- LiteRtLocalLlmRuntime.generate 既有 phase callback 包含 NATIVE_CANCEL_TERMINAL_RECEIVED、CONVERSATION_CLOSED、ENGINE_CLOSED、RELEASE_UNCONFIRMED；LocalLlmRuntimeCoordinator 已有 process-local sticky Poison，AppLocalLlmRuntime.generate 仍有 CoreQA deny。将来若审查可信 release receipt，须同时考虑同一次 attempt 的阶段、CPU identity、取消 terminal、资源生命周期及异常接管；绝不能使用全局 IDLE、普通 close 或旧历史观察替代。当前未修改这些 frozen/native 边界，也未打开 M4B/IPC。

## 6. 后续受限安装入口候选

C5-A 候选将原 CoreQaForegroundModelImport 接到既有 Gemma 未确认安装事务，但双层硬闭锁恒 false，源码门禁仅允许一个精确 conditional adapter body。已存在安装 roots 时只显示待复核，不清除、写入、重试或启用。这个改动改善代码 wiring，不是正式安装授权或 native release 证明；上文 A/CPU/ASR/LLM 真正执行缺口仍未闭合，不能据此发放 P1/P6、APK 或设备许可。候选精确 CI 尚未执行。

## 7. CPU 正式验证与释放的技术决策门禁（独立评审前不接线）

精确源码审查（C5 HEAD）：

- `IsolatedModelValidation.kt` 的 AndroidIsolatedModelCandidateValidator 首先被 CoreQaPolicy 拒绝；生产原路径的 resultFile VALIDATED 可在 service 仍活跃时返回，finally unbindService 并删除消息文件。因此结果文件、onServiceDisconnected、unbindService、普通 validator.close 不等价于该次 native 进程终止和可靠释放。
- `app/src/main/AndroidManifest.xml` 原有非导出 `:model_validator` 服务；`app/src/coreQaProduct/AndroidManifest.xml` 明确 tools:node="remove"。绝不能通过取消现有 deny、直接恢复该服务、继承完整生产 manifest、启动新 native 进程或借 M4B IPC 来绕过审批。
- CoreQaProtectedModelUse 严格区分 VERIFIED_UNCONFIRMED 与 VERIFIED_READY，只在 READY / VERIFIED_BUILTIN 形成私有 ActiveModel 绑定；没有向 UI 提供模型路径。A4 的保护 scope 持有 storage / model-use lease；其 complete(releaseConfirmed) 现有 boolean 本身不是证据。CPU validation 的 observation.confirmsNativeRelease恒 false。

**待单独技术评审的候选方案**（只给出设计，未实现/运行、无新增授权）：

1. 首选评审原有独立 validator 进程的受限复用方案：专用 exact-package/explicit single operation；同次任务、model ID/version/revision/digest/journal CAS/CPU 资源及实际 validation result 的绑定；父进程在整个尝试至可信终止证据之前持有原 protected lease；只有与同次 attempt 绑定的可靠进程终止证据才能允许 release，未知情况保留保护并拒绝新 owner。禁止仅凭 result file、服务断开或 close 返回；具体 Android 机制须技术复核和独立授权真机验证。需明确审核现有 manifest 的最小服务修改及是否触及历史 IPC 禁令；不得复用 M4B admission/IPC/Poison 清理。
2. 若不允许恢复该 scoped service，必须先获得既有 native runtime 的可验证生命周期契约（同次 attempt 的初始化、取消、terminal、关闭及可靠释放证据），不可自定义 boolean 或推断 IDLE；如需更改冻结 native 合约，先取得独立技术批准。无可靠证据时维持 deny 和 sticky uncertainty，不把未确认模型标成 READY。
3. 业务 ASR/Direct/Long 的实际 protected scope-to-existing-provider 还需独立评审 release contract，不能把 validator 终止证据推广为业务 native release。维持单一运行时、现有 pipeline/Room、frozen Direct/Long。任何真实验证/推理、activation、APK 和设备操作必须分别批准。

语音正式产品入口后续应复用同一 foreground owner：选择 fixed catalog 语音 modelId → 本地提供者 regular file/精确 package 长度 → 原 speech cache part 的 SHA/完整读取 → 单独安装事务（保留 cache 源）→ UNCONFIRMED。Gemma 原 quarantine 机制不变。多模型稳定状态需依原 journal 逐项核验、禁止覆盖/清除历史。真实 speech import/安装仍独立闭锁，不能因本地文件选择或已有 package 直接激活。

本节不是正式 P1/P6 通过或新的原生 contract 授权。

C5 实测 HEAD `b0756636756f6d78693316023c923130e71cc0af`：Android PR CI #3358 / 52763651250 / Fast PR Gate 163310459766 SUCCESS，实际日志 `CQ6_CURRENT_CONTENT_READ selectedVersions=true exactRevision=true inactiveDenied=true nativeExecution=false`、C4 marker、R19 lexical 与 R8 compile-only/no-publish/device。Quality #546 / 52763651146 SUCCESS；Cloud #191 / 52763651176 SUCCESS；Production #1959 与三个 handoff gates SKIPPED。非真机或实际推理证据。

## 8. C5-A 精确实测、C5-B/C5-C 候选与 APK 门禁差异

以下是对第 1、2、6 节旧状态的增量更正，保留历史记录，不将旧测试移植到新 HEAD。

- C5-A 精确实测 HEAD `5aee2147b43c1b161d4f48855acf77b40e64e963`：Android PR CI #3359 / 52767125157 / Fast PR Gate 163322240361 SUCCESS；实际 stdout `CQ6_PRODUCT_INSTALL_ENTRY compiledGuardedAdapter=true realInstallDenied=true installStatePreserved=true nativeExecution=false`；Quality #547 / 52767125210 SUCCESS；Cloud #192 / 52767125130 / 163322238942 SUCCESS；Production #1960 和三个 handoff gates SKIPPED。
- 实际 Actions artifacts 核查：Fast PR Gate run 未保留 artifact；历史 Quality #547 自动保留 `WENZHI-Stage17.3-Quality-Diagnostic-APK` 诊断产物，Cloud 保留非授权 observation report。未下载、交付、安装或执行上述诊断产物，不能将其视作本次产品 APK 或真机结论。后续是否将历史自动诊断产物上传改为仅批准节点，要单独审查，当前不改变历史门禁。
- 开发分支已在 C5-A 三项完整 CI 成功后以 expected_sha fast-forward 到 C5-B `7c1288f8490098cc7140701b3ac22f4c109ef80c`：#3360 / 52772051497、Quality #548 / 52772051545、Cloud #193 / 52772051583 尚待实际结论。C5-C `8c0a7669a2cef9cbd803b587d0aab4579b7f5e13` 是依赖 C5-B 的未推广证据回听候选；只定位 exact 原始 transcript segment，SPEAKER_SPAN 与人工修订证据不冒充已经验证。C5-B/C5-C 不改变既有推理闭锁。
- main 与交接 baseline exact identical；PR #37 OPEN/DRAFT，标题仍为历史 `[COREQA-APK]`。禁止通过编辑标题触发旧 CoreQA preflight gate，亦不得利用现有 PR 标题授权新产品发布。

### D1 的 APK 身份、发布边界与版本

源码 `app/build.gradle.kts` 证实默认 versionCode=92；`coreQa` 是旧预检 variant（versionName 1.1.0-core-qa），`coreQaProduct` 单独覆盖 versionCode=97 / versionName 1.1.0-core-qa-lock-r8；二者同 applicationId io.github.ioannes78.voica.coreqa、QA 签名，不是 .qa/.m4blab/main。现有 Android PR CI Fast 对 product 97 仅 assemble/manifest/security/mapping 校验，实际 marker `COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`；旧的标题编辑门禁只 assembleCoreQa 且上传预检 APK，不是 D1 产品交付。

未来 D1 最小单独 gate 设计（仅规划，未执行）：独立显式授权绑定 exact git SHA、PR、variant、version、预定设备范围；新批准后才增加/运行产品交付入口。固定 metadata asset 原 SHA/长度、复用 `assembleCoreQaProduct` 和现有 release-artifact/security/CoreQA APK library verifier、签名和 mapping 证明；不附带权重，不复用诊断 APK，唯一 APK + SHA256SUMS + 必要脱敏验证记录，retention 1 day。不发版、不合并 main、不触发 P6。旧 92 与现有 97 同 package 的升级/数据风险需核准，不能自动清除历史数据或覆盖设备既有版本。

### 尚需用户分别批准的边界

| 批准项 | 可批准的最小范围 | 仍禁止 |
|---|---|---|
| T：受保护 CPU 验证架构技术评审 | 审查是否允许复用既有 nonexported 私有 :model_validator 的最小 scoped 生命周期机制，或选择不恢复服务并要求既有 runtime 的可验证释放契约；先完成代码审查及 exact source gate，不实际启动 | 恢复 M4B/历史 IPC admission、改冻结 Direct/Long 契约、以 close/boolean 伪造 release、清 Poison |
| W：真实权重获取 | 指定 pinned model ID/revision、可信渠道、license、package SHA/size、设备/隔离目录 | 下载其他模型、自动更新或云 fallback |
| I：真实本地读取/安装 | exact W 对应包，先隔离完整校验再独立安装，保留源与 journal；不得自动确认 | 启用、运行、重试或删除异常数据 |
| V：真实 CPU 验证运行 | T 已审查实现、I 未确认模型、CPU 资源与独立执行许可，可靠同次释放证据 | 业务推理、GPU、错误/不明释放后强行 READY |
| A：确认/激活 | V 可信证据；单独批准 exact model marker/journal/pointer | 未确认模型直接启用、改其他模型、跨包 |
| APK/D：产品 QA 构建交付与设备操作 | 分别核准 D0 exact pass、产品 variant/签名/设备/数据备份，禁止隐式安装 | 提供诊断 APK 替代产品、安装/设备运行自动批准 |
| R：业务推理 | 已激活 exact model 及已独立验收设备，显式短 ASR、说话人重新准入、Direct、Long 串行 | P7B/Q&A、P6、云 fallback、没有可信释放的下一任务 |

T 不是 V、W、I、A 或设备运行许可。当前 `CoreQaProductCpuAdmission.executionAllowed`、`CoreQaPolicy.allowsNativeModelValidation`（CoreQA）、实际 pinned confirmation `fixtureWriteScope=false` 保持闭锁。不能把 CI 成功视为完整产品闭环；未获 T 技术决策且无可靠原生释放契约，不能安全完成 A–C 的真实运行入口或 E 真机签核。

## 9. 实际 CPU 验证技术门禁 T：现有实现差距与验收边界（2026-12-31，待独立技术审批）

精确检查 C5-C 开发 HEAD `0250a4658490cfdd59a933a52e299e3040f236b5`。C5-B #193 单任务重试已 SUCCESS；C5-C #3361/549/194 尚未完成时，不将本节或后续源码候选认定为新实测结论。

### 9.1 原有接口不能直接形成真实验证闭环

- 原 `IsolatedModelValidationService.onBind` 受 `CoreQaPolicy.allowsNativeModelValidation` 拒绝；CoreQA manifest 也移除该组件。生产服务的 `ValidationRequest` 绑定单个 modelId/version/revision，调用既有 `modelCandidateValidatorFor(snapshot.descriptor).validate`，写 result file。普通 Binder、result file、unbind/onDestroy、close 返回均没有同次原生释放证明。
- `CoreQaProductCpuAdmission.reviewProductCpuBudget` 要求 MODEL_VALIDATION 为一个未确认模型，或按既有契约验证 segmentation + embedding 两模型配对（embedding 可已 READY）；单个 segmentation 不允许。不能简单恢复 production 单描述符入口替代 CoreQA bundle 路径，更不能借验证某个 companion 模型确认另一个未验证模型。
- `reserveProtectedProductCpuTask` 已获取同一单重型 task owner、protected model evidence/OS lease 与现有 model-use registry；`CoreQaProtectedCpuTask` 此时仍无实际执行权，只有 RESERVED/ATTEMPTED/RELEASED/POISONED。旧 `complete(releaseConfirmed: Boolean)` 只是受限生命周期记账，不能成为真实 release 的授权来源。
- `confirmProductModelAfterValidation(expected, ...)` 现仅 fixture write；真实 pinned factory 的 `fixtureWriteScope=false`。它使用原 journal CAS、runtime-validate intent、marker，activate 则单独进行。未来实际入口不能把 expected review、调用者 Boolean 或观察结果直接当验证证明，也不能借写入 marker 绕开单独激活授权。

### 9.2 推荐技术设计（未授权实现真实执行入口）

选择 T-A 时才审查最小受限复用已有 nonexported `:model_validator` 的方案，不能改既有生产调用方语义、加入 M4B/历史 IPC admission、建第二引擎或自动恢复。必须明确独立的 CoreQA operation identity；从 pinned inventory/实际私有 storage 绑定精确 taskId、manifest digest、modelId/version/revision/各包与文件完整性、journal record 及请求范围，按既有 CPU backend/coverage 选择单模型或既有二模型验证方法。父进程持有原 protected task/lease，使用已有 CPU validator/engine。必须另行审核可审计的同次进程退出/原生资源释放机制，证明与此次唯一 validator attempt 身份匹配；仅 result file、普通 disconnect、PID 查找、回调或 close 成功均不足。在 Android 真机的 lifecycle、取消、中途死亡、服务重连/重用、资源压力等条件下独立测试后才可认可信证据。T 技术方案不能预先承诺该机制已实现或可靠。

可信 release 之后，确认入口还需消费仅一次绑定此次验证的真实收据（不得从 UI/fixture/Boolean 构造）。在原 storage lease/journal CAS 下重新验盘，将 receipt 的 exact record/manifest/model digest 与当前 review 比较；来源或 journal 改变、证明缺失、重复使用或进程丢失时 fail closed，不发布 marker。激活仍须另一独立许可和既有事务复核。未知 release 保留既有保护/Poison，不强行放开新任务，不重置历史 Poison。作为 T-A 替代，T-B 不恢复任何服务，等待现有 native runtime 提供独立可验证释放契约；在此期间实际确认、激活与业务推理均保持拒绝。

### 9.3 真实验证之前的串行准入证据

1. T 技术审查：用户明确选择 T-A 或 T-B；审核源/manifest scope 和既有隔离边界，确定可信 release 方案，实际权限仍 false。禁止用本节作为执行许可。
2. 单独 APK/设备许可之后，先做现有 CoreQA 只读身份、私有目录、签名/升级风险及权限验证；实际权重读取、安装和验证仍逐项许可。
3. 每次真实验证前记录 exact model/revision/hash/journal、CPU/ABI、内存/温度/存储/全局 owner/既有 Poison；单模型与 segmentation + embedding 必须按真实契约，任何不明值拒绝。
4. 独立验证 result 与 release：正向及已取消、异常退出、服务身份不明、结果迟到、重连/重用、同一 attempt 收据重放、同次模型或 journal 改变。无可信 terminal/release 时不得继续下一重型任务。
5. 后续确认/激活/业务 ASR/Direct/Long 分别重新审核。validation 生命周期证明不能直接推广到业务推理 engine 的 release。P6、P7B、M4B 与 production 隔离不因 T-A/B 决策自动变化。

当前结论：T-A/B 尚未取得明确选择，不提交任何真实 CPU admission、服务 manifest、native 执行或确认写入改动。本节补充原有 D 草案的精确技术决策条件，不新增合成数据测试阶段或伪造实机证据。

## 10. D 隐私与数据隔离源码核查（2026-12-31，非设备测试）

精确 C5-C 源码：CoreQA product manifest 明确移除 INTERNET / ACCESS_NETWORK_STATE / Bluetooth / microphone / notification / foreground-service / job / boot / wake-lock 权限；移除 validator、后台任务、诊断 probe，关闭 MainActivity 与 FileProvider，保留唯一 CoreQA Library launcher。继承 main 的 allowBackup=false、cleartext=false 与 backup/extraction rules；独立 .coreqa package/QA 签名，不推断实际设备 UID 或签名升级。APK verifier 检查 merged permissions 唯一允许 scoped dynamic receiver permission、launcher、组件和固定 catalog metadata；实际新 HEAD CI 仍待验证。不得把源码 absence 或 verifier 当作真实网络观测。

CoreQaLibraryContainer 仅复用 RecordingLibraryRepository、Room、现有 canonical/foreground player、内容 read-only repository，录音根为 application.noBackupFilesDir/recordings；model quarantine/installed roots 为现有私有 noBackupFilesDir，与 QA/M4B/production package 分离。录音导入限制 user-selected 本地 content provider、WAV、64 MiB；模型 provider 范围更窄，local-only picker、只读临时 URI grant，不持久化 URI；provider identity 不证明文件实际 provenance，必须以既有 length/SHA/正规文件校验为准。默认导出目录仅 WENZHI-CoreQA，不允许任意 SAF 导出。RoomAudioSourceResolver 检查原 canonical file SHA；C5-C seek 进一步验证当前记录/原转写/segment/evidence/asset ID 和 loaded duration，不访问模型。

审查发现之前 Gemma 旧隔离入口可在 compile-only product build 被用户确认后读取文件，而 speech 已有明确硬闭锁。为防止未来误交付或操作扩大，本候选将 Gemma 实际读取/暂存和清除分别硬闭锁，仍保留 original transaction、metadata-only review/fixture 和历史隔离。禁用当前 picker/stage/discard 实际入口；真实读取、清除、安装需独立批准后重新审查授权构建。UI 不得用提示文本或按钮状态替代 backend/source hard gate。未在此轮读取、安装、清除任何模型文件。

未来经独立许可的 D2/D5：在确认 exact APK package/signature/version、备份及设备状态后，测试 release-like merged 权限、uid/data path 与旧 .qa/.m4blab/main 数据隔离、禁止外部 intent/自启/job/网络、合规本地文档选择与拒绝来源、导出目录、跨录音与 stale playback binding、异常安全终态；实际网络观察和设备隐私检查不得由源审计或 Cloud Lab observation 替代。仅采集最小脱敏证据，不上传原音频、转写、数据库或权重。


## 11. C5-C 前置门禁精确结论（2026-12-31）

C5-C 精确实测 HEAD `0250a4658490cfdd59a933a52e299e3040f236b5`：Android PR CI #3361 / 52861817720 / Fast PR Gate 163644999424 SUCCESS；实际 stdout `CQ6_CURRENT_EVIDENCE_SEEK exactSegment=true exactTranscript=true revisionDenied=true exactLoadedAsset=true staleSelectionDenied=true autoPlay=false nativeInference=false`、`COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`、`CQ6_SPEECH_PRODUCT_ENTRY realSpeechReadDenied=true realInstallDenied=true nativeExecution=false` 与 R19 lexical。Quality #549 / 52861817712 SUCCESS；Cloud #194 / 52861817755 / 163644999102 SUCCESS；Production #1962 与三个 handoff gates SKIPPED。无真实模型/设备执行或产品 APK 交付；C5-C latest-wins 修正、Gemma 独立实际读取/清除闭锁与 D 隐私/技术审计联合候选须重新接受精确新 HEAD 完整 CI，不把旧 evidence marker 当作新修正测试。

## 12. 联合修正 CI 取消与受限诊断（2026-12-31）

联合候选精确 HEAD `19e81036b05c0f1d485c221ed6dbffe3f2f3153a`：Quality #550 / 52864331715 SUCCESS，Cloud #195 / 52864331695 SUCCESS；Android #3362 / 52864331707 / Fast PR Gate 163653559917 CANCELLED，日志确认主源码与测试 Kotlin 编译已完成、2026-12-30 23:52:45 UTC 进入 :app:testDebugUnitTest、2026-12-31 00:13:52 UTC 被取消（约 21 分钟），无具体失败用例或新 marker；后续编译/证据 gate SKIPPED，Production #1963 和三个 APK handoff gates SKIPPED。原因未证实，不把取消记 PASS。为避免最新 evidence seek 回归本身无界等待，测试候选增加 10s coroutine watchdog、ready asset/paused 断言、提前完成显式失败、finally 释放 rendezvous 与取消 owner scope；仍要求 only latest seek、no additional play、无 reject。产品源码和 workflow 不改，不跳过测试，不放开真实操作；等待新 HEAD 完整 CI。当前本地主机无 Android/Gradle 工具链，未声称本地测试通过。

T 技术决定及全部实际操作授权仍未取得。本次为测试收口，不等同产品验收。

## 集中式产品开发批次（2026-12-31，开发候选检查点）

联合修正精确实测 HEAD `0683835ef2b11076797d59f6bbe7409c31fe07d5`：Android PR CI #3363 / 52949438402 / Fast PR Gate 163935109956 SUCCESS，实际 stdout `CQ6_CURRENT_EVIDENCE_SEEK exactSegment=true exactTranscript=true revisionDenied=true exactLoadedAsset=true staleSelectionDenied=true latestSeekAfterSuspension=true autoPlay=false nativeInference=false`、`CQ6_GEMMA_QUARANTINE_GATE realReadDenied=true realDiscardDenied=true realInstallDenied=true nativeExecution=false`、`CQ6_SPEECH_PRODUCT_ENTRY realSpeechReadDenied=true realInstallDenied=true nativeExecution=false`、R19 lexical 与 `COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`。Quality #551 / 52949438469 SUCCESS；Cloud #196 / 52949438369 / 163935109891 SUCCESS；Production #1964、三个 APK handoff gates SKIPPED。仅受限代码/编译/观察，不是正式模型或设备验收。

2026-12-31 用户明确批准 CQ6 集中式产品开发加速方案及 T-A 正式 CPU 模型验证技术方案的受限代码实施；仍逐项独立批准权重、读取/安装、实际验证、确认/激活、推理、APK交付和真机。四批集中（核心运行时、产品内容、综合QA、收口），同批完成代码审核后提交正式开发分支，保持 fast CI、历史安全门禁，任何 Quality/Cloud 策略调整须先审查。本候选仅为同批开发中间检查点，未推广分支、未运行该候选 CI，不可称批次完成。

当前工作候选：T-A 在原 protected storage/readback 捕获精确 journal records 及唯一 attempt identity；新增 Android remote Binder death listener，仍无 service bind/start/kill、可信 handshake、result/release 消费、确认授权或 manifest 放行。Android 官方 IBinder.linkToDeath / ServiceConnection 接口说明支持区分 Binder death 与服务断开；单个 callback 不能自证同一次任务释放。尚需既有 service 的 scoped handshake、防自动重连和重用、完整 CPU validator/bundle adapter、可信 terminal/release 的实机证据；executionAllowed/fixtureWriteScope/actual policy 仍 false。C-UI 候选复用现有 Room 查询和 setCurrent/reindex，限定同录音 ACTIVE/COMPLETED、双 effective refs CAS、分段分页、原 owner 串行化证据 seek 与显式版本切换；不自动播放或重新推理、不删除、不新建数据库。新增 Room 与 foreground regression；本地主机只确认 Python 源门禁语法及两条 SQLite 分页 SQL 行为，未编译 Kotlin/Android，待同批完整 review/CI。编辑、导出、全文搜索仍待后续同批整合。

T-A 同一集中开发批次检查点（未推广、未实测）：现有 :model_validator service 内增加独立 hard-deny 的 product 路径，CoreQA manifest 仍移除 service。路径无自动启动：由限长 attempt/task/ordered model IDs/exact journal SHA envelope → 同 UID 不同 PID 的一次绑定进程 claim → 同 nonce/parent PID handshake → 显式 START → 同 Binder terminal observation 顺序构成；握手先返回唯一 attempt/task/transport digest/remote PID，未启动时不读取权重。worker 反查 pinned catalog、原 journal codec digest、strict install tree，并在父进程 protected lease 仍持有的设计前提下复用原 LiteRT-LM/Sherpa/FSMN CPU validator；双模型复用原 Sherpa diarization bundle。父端尚未接线（必须绑定同一保护 scope、认证 Binder、禁止 reconnect 工作、接收并校验实际 observation、观察可信同次进程终止/退出、在未知条件保留 owner）；目前没有任何实际绑定、process exit、模型验证运行、release/confirmation/activation 授权。R19 的有限 service/worker 引用及 policy false 新检查和 mutation 候选、四包名 policy test 已加入，Python 两脚本语法通过，未执行完整 Kotlin/Android CI。Android IBinder / ServiceConnection 与 ApplicationExitInfo API 30+ 文档说明是后续审查依据（历史退出记录有限且不能单独自证同次 attempt）。


### 集中批次：T-A 父进程观察与 B/C 既有管线适配（2026-12-31）

此前检查点 `986ad2f347c05d23e81b0b2647e61a155ddd394f` 增加现有 validator service 的父端受保护调度候选：独立 false policy + manifest 仍移除，先记录 ownership attempt，再 bind；同一 remote Binder、attempt/task/transport digest/PID handshake、death listener、显式 START、bounded STATUS、terminal FINISH、同进程退出记录关联。FINISH 后的延时或服务断开不是释放证据；Binder death 与 ApplicationExitInfo 的匹配仍需实机独立审核；观察对象 confirmsNativeRelease=false/authorizesConfirmation=false，保持 uncertain owner/Poison，不确认、激活模型。同步 Binder transaction 的阻塞及自动重连/exit record 可用性尚待真实受控设备验证，不能以 coroutine timeout 自证 bounded native execution。未执行任何实际 bind/验证/exit。

本批 B/C 代码候选复用既有 TranscriptionCoordinator/FileTranscriptionPipelineRunner/FileTranscriptionRequestFactory/TranscriptionRepository 和原 AppLocalLlmRuntime 的同一 executionController。B 在原 coordinator 内接受 exact prepared request，先检查独立 false gate，再在原 protected task 取得持久化/就绪证据与精确 active model binding（不走旧 active model fallback），匹配 canonical input 和 version request，共用原 PCM/pipeline/progress/cancel/fail 逻辑。C 从现有 frozen config 重新验证 CPU 及 pinned Gemma identity，同一 protected storage/CPU task 与 existing generation controller，不另造 runtime、数据库或修改 frozen Direct/Long。两个入口均未接入 CoreQA host/启动/工作者；CoreQA 原 full manager/LLM registry/native/OfflineQa gates 及 manifest 未开放。未取得可信 native release 时，B 不执行 persistCompleted、C 不返回生成结果，两者均保留已尝试的 owner，不以运行结果/IDLE 或布尔值释放。普通生产/历史 QA 路径按原契约继续。产品 ASR/diarization/Direct/Long 完整可用性、真实资源 observer、可信 release authority、UI task wiring、内容编辑/安全导出/全文搜索、D/E 验收仍未完成；本批不构成产品执行授权。

受限本地验证：主机恢复后，T-A 前一候选相关 30 余个已获取的源码文件的 R19 lexical gate 与全部 22 mutation tests PASS；B 单独的 lexical gate + 23 tests PASS；B/C 联合候选相同受限 source fixture 的 lexical gate + 24 tests PASS。当前没有本地完整 Android SDK/Gradle/Kotlin 编译工具链；未运行全仓库扫描、Kotlin 测试或新候选 GitHub CI。新增精确模型绑定回归、独立两 gate false assertions 及 B/C lexical 禁止旁路/成功释放回归，待同批完整 CI。Room17/v97、CI cadence、生产 main、PR draft、P6/P7B、历史 Poison、安全授权全部不变。


### 集中批次：内容管理（2026-12-31）

原 Stage12CContentRepository 增加当前快照 CAS 的明确修订：逐段编辑转写，保留原段落引用/时间锚、已编辑内容不再声称精确时序；总结标题、概述、条目复用 AiSummaryRevisionCodec/Editor，保持原稿与 provenance，腐坏的已选修订禁止回退原始内容。现有 revision writes / reindex 在同一 outer Room transaction，拒绝 stale snapshot、非 ACTIVE recording、空或超限文本。原 foreground content selection mutex 同样串行化 UI edit/export 与证据定位；现有 Room17 schema 不变。

明确确认后导出当前 TXT 至 Downloads/WENZHI-CoreQA，提示共享存储非私有；使用既有 ContentTextExportCoordinator，CoreQA 忽略旧 custom tree 偏好，禁止分享/复制到系统剪贴板/任意 SAF 目标，不访问模型。导出前重新匹配完整当前 snapshot；无法解析的人工修订不导出原始结果。使用现有 UnifiedSearchRepository/SearchIndexRebuilder 的本地 lexical FTS（显式请求时刷新必要索引），返回最多 50 个当前录音/转写/总结命中，排除非 ACTIVE、版本/修订不匹配或腐坏的 summary revision；仅打开所属录音、无自动播放/证据跳转、无 embedding/问答，P7B 仍 NO-GO。搜索/导出/编辑为代码候选，未执行真实手机/真实资料操作。

受限本地 source gate、25 项源码变异测试、workflow YAML parse PASS；新增真实 Room regression 和 Kotlin 文本导出投影 test 加入现有 fast XML marker，未进行本地 Kotlin/Android 编译。集中代码批次准备在唯一开发分支作 fast-forward，以一次完整 Android PR CI、Quality、Cloud 核验 exact HEAD（不作标题 edit、不会授权 handoff）；完整 CI 结果单独记录。真实可信 native release、实际业务 inference admission、说话人分离 protected bridge/自动串行、完整 Direct/Long task lifecycle、内容高级编辑/删除等仍未关闭；继续保留全部独立实际操作授权及 Stage17.3 物理门禁，E 不得提前宣布 Freeze/正式验收。


### 集中 CI 首次编译诊断与 B speaker bridge（2026-12-31）

集中批次已 fast-forward 至开发分支，exact HEAD `6d6bb003429cd48554f03a94351c475c3fcce42e`，PR37 open/draft/unmerged、main `28ec9a837c5b0debac8e6d32ab99e0cf8d80be12`，Room17 / v97 不变。Android #3364 run 52959006769 / Fast job 163966955769 在记录时仍运行 Cheap repository contracts；三个 handoff jobs SKIPPED，Production #1965 SKIPPED。Quality #552 run 52959006787 / job 163966955539 明确 FAILURE：:app:compileReleaseQaKotlin 和 :app:compileDebugKotlin 都报告 AppLocalLlmRuntime.kt:124 Unresolved reference bindProtectedSummaryModel on CoreQaProtectedCpuTask，以及 CoreQaProductCpuAdmission.kt:496/497 unresolved requirePreparedSummaryModelBinding/protection。根因是上一候选在同文件的 CoreQaProductHeavyArbiter 而不是 CoreQaProtectedCpuTask 插入 summary binding。现移回真实 task scope 并新增 placement mutation tripwire，保持原 false gate 与 native release 失败闭锁。Cloud #197 run 52959009285 记录时仍进行，不记 PASS。不能将该 HEAD 视为已通过新代码 CI。

同一修正集中加入 B speaker candidate：既有 DiarizationCoordinator.start/OperationTarget、canonical lineage、旧 Stage9 provider/VAD/segmentation/embedding、run persist/cancel/fail 继续共用；独立 allowsProductDiarizationInference 恒 false，拒绝 real storage/resources before access。使用既有 buildProductDiarizationRequest 与同一 protected model/CPU arbiter 按固定 pinned ordered VAD + segmentation + selected embedding 绑定 ready/builtin；在 validateBundle/native 入口前记录 ownership attempt，单一重型路径，三个 persistCompletedRun 分支均拒绝发布未取得可信 native release 的成功结果，已尝试 owner/Poison 保持，不自动连接 ASR 后续运行、不创建第二引擎。保留旧 package 路径、用户选择及原 speaker alignment 契约。现阶段仍无 product host call、实际模型或 inference 授权；存在可信 release、auto-ASR→speaker 串行与结果持久化的未解决产品/物理门禁。

CI 加速审查：R19 mutation test 原先每个变异重复扫描同一个全源码树。所有原逐文件断言只依赖 path/full immutable text 与本进程固定正则、常量，无跨文件数据；提取为 lru_cache(maxsize=4096) 的确定性函数，仅缓存在同进程完全相同 path+完整文本的成功验证；不同文本重新执行原完整逐文件断言，异常不缓存，global/跨文件检查仍每次执行，后继独立 CLI 启动仍完整扫描整个 tree。不减少 mutation cases、不改变 workflow cadence、timeout、APK gate 或必要检查。受限本地 source gate 及 27 项 mutation tests 全部通过（1.704 秒/实际 wall 1.795 秒）；此前 25 项相关局部源测试 84.036 秒。该对比仅局部主机实测，不代表完整仓库 CI 耗时。新增 source placement/guard/denial tests 与现有 fast XML evidence marker，Kotlin/Android compile 与 full-tree gate 仍须新确切 HEAD CI。


### 集中批次：数据库回归修正与 T-A 控制调用边界（2027-01-01）

上一确切 HEAD `148f5de286b7d2ed471fba04525bf52075fcbd8a`：Android PR CI #3365 (52960059933) FAILURE，Fast job 163970444665 已进入单元测试/Debug 编译，:core:database:testDebugUnitTest 共 115 项、1 项失败，`recordingHistorySelectionUsesExistingIndexAndRejectsStaleOrInactiveRequests` AssertionError。Quality #553 (52960059990) PASS，Cloud #198 (52960059981) PASS，Production #1966 SKIPPED，不能将该 HEAD 视为整体 PASS。源码检查确认原测试通过 `findRecordingDocuments` 读取总结 ID，但该 DAO 的固定过滤条件为 documentType='RECORDING'，不返回任何总结索引；修正为直接核验现有 summary 索引 ID 及现有 FTS 按 summary 类型检索结果，保持原期望、不改变生产查询契约、不降低测试要求。具体断言仍由下一次完整 CI 证实。

T-A 在现有隔离验证客户端增加一次性控制调用 lane：专用单线程、有限等待（接口描述符、HANDSHAKE/START/STATUS/FINISH、进程退出记录六处）、超时/取消/异常后永久废弃本 lane，拒绝迟到结果及复用；不打断未知 native owner，不杀进程，不把超时当作释放。finally 先记录未确认释放/保留 Poison，后关闭 lane 及执行连接/死亡观察清理；OS bind/unbind/linkToDeath 清理本身仍可能阻塞，物理平台行为、可信 native release 仍未获验收。无真实调用、无授权开关变化、无 manifest/存储/冻结 Direct/Long 契约变化，P6/P7B 继续关闭。

本次工作区维护后重新由 GitHub exact HEAD 恢复 38 个依赖源码文件并分别比对 Git blob SHA；候选受限 source gate PASS，28 项 mutation tests PASS (1.090s)，两个 Python 文件语法和 workflow YAML PASS。此测试是局部 fixture 而非全仓库或 Android/Kotlin 编译；真实 Kotlin 回归、完整全树扫描和 exact HEAD CI 仍待确认。保持既有 CI cadence 和检查，仅增加本 lane named XML evidence marker；无 APK handoff、无实际模型读取/安装/激活/推理、无真机操作、main 不变。


### 用户批准的三轮集中收口策略（2027-01-01）

用户同意停止新增重复性受限主机合成/模拟测试小阶段；后续以 R1 A/B/C 真实产品代码集中收口与全量 CI、R2 D 综合 QA 与独立审批后的 APK/设备验证、R3 真机问题修复及 E 完整验收为目标（轮数不是验收承诺）。保留现有源码边界、自动化回归、Fast/Quality/Cloud 检查、历史隔离/Poison、P6/P7B、冻结 Direct/Long、Room17/v97、main/PR draft。模型权重获取/读取、安装、实际验证、确认/激活、业务推理、APK 交付及设备操作均仍须分别批准。不得把 host/mock 成功改称设备通过。必要真实代码回归仍在正常 CI 运行；不另设重复性主机阶段。

本轮新增既有历史版本产品管理缺口的代码候选：仅用户确认的非当前完成版本可删除；前台既有串行 content selection mutex，Room outer transaction 重新读取完整同页历史并精确匹配，检查传入 target 属于当前录音/完成状态；现有 deleteTranscriptionVersion/deleteAiSummaryVersion 执行原删除/依赖和 index 逻辑；任何当前版本、被总结引用的转写、stale page、非 ACTIVE 录音均拒绝，当前选择发生意外改变则整笔事务回滚。UI 明示永久删除与不可恢复，不删除录音或启动模型。不新增 schema/store/engine；不得据此认为支持删除唯一当前版本或高级修订恢复。新增一个实际 Room 集成回归及既有 fast XML marker，不扩展 synthetic host 测试。本地仅 workflow YAML 解析与精确改动审核；Android/Kotlin 及实机尚未执行。父 HEAD `e3d6b282f29b5da66f17ec789323848e4b14c3e8` 的 Android #3366、Quality #554、Cloud #199 在候选制作时进行中，不提前将其记为 PASS；Production #1967 和全部 handoff jobs SKIPPED。为避免重复取消 CI，暂存单一候选，待父运行结论后集中 promotion。


删除候选补充安全审查：历史页同时读取原 Room 版本的当前修订 ID、最高修订序号与 metadata 更新时间（无 schema 变化），在同一 Room snapshot 比较；即使当前选择不变，非当前目标新增人工修订也会使旧删除确认失效。扩展原同一实际 Room regression 验证该场景及刷新后用户重新确认；不新增 host 测试阶段。父 #3366 跑完之前不另触发 CI。


### 集中 CI 异常耗时诊断（2027-01-01）
#3366 Fast job 164111652772 在 GitHub live step 12 中，前置 repository gate 成功（8s），实际日志已越过 :core:database:testDebugUnitTest（没有在该处再次失败）和 app Debug Kotlin/test compile，尾部停在 :app:testDebugUnitTest，浏览器观察时该 step 已 19m33s，Fast job 约 20min；原成功 #3358 的同一 Gradle 段仅 3m31s。当前 run 尚未终态，不能推断具体 test 或将数据库完整门禁记 PASS；Quality #554 SUCCESS，Cloud #199 仍运行。CI 当前 job 30 分钟 timeout 不变；不主动取消、跳过、重试或改变 cadence。为下一批集中诊断，在原 app Test 配置仅开启 started/failed/skipped 事件日志，以定位最后启动测试（不输出额外测试数据，不改 test selection、缓存/任务、原门禁与判定）；对新增 ValidatorCallLane 回归添加 JUnit 外层 20s 硬超时，使任何意外挂起变为失败而非无限等待，原断言保持。候选未运行新 CI，等待当前 run 终态后一次晋升，不产生 APK handoff 或任何真机/模型动作。
