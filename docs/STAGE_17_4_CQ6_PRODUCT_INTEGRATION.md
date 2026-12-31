# CQ6 正式产品集成 — A1/A2 首批产品入口

批准：用户于 2026-12-25 明确批准 A–E 规划及允许的并行代码开发。实际权重获取、导入/安装、确认/激活、推理、APK 交付、设备执行分别另行授权。本增量不开放任何上述行为。
基线 `b3c500f791365885866fcdbf32e56dff605c2bb3`；main `28ec9a837c5b0debac8e6d32ab99e0cf8d80be12`；PR #37 OPEN/DRAFT/UNMERGED。R20 是文档审查；R19 才是原测试 HEAD。

## A1 组件及权限矩阵（本次拟提交的源码范围）
| 组件 | 现有入口 / 依赖 | 本次决策 |
|---|---|---|
| Room17、录音库、canonical WAV | CoreQaLibraryContainer / RecordingLibraryRepository | 保持现有受限本地导入、前台播放、目录标签和默认导出；不迁移数据库 |
| 模型目录 | CoreQaPinnedModelCatalog / ModelCatalogCodec / 生产 model ID 白名单 | 统一显示固定清单内 Gemma + 9 项产品语音模型；仅元数据 |
| 隔离暂存 | CoreQaAndroidModelImport / ForegroundModelImport / Quarantine | 原 Gemma-only 文件选择、临时只读授权、现有隔离 lease 与取消行为不变；未执行真实导入 |
| 正式安装 | 现有 ModelStorage / ModelInstallJournalStore | 待 A3；不构造完整 manager，不接线 host-only 类，不删除原有 deny |
| ASR/说话人 | TranscriptionCoordinator / DiarizationCoordinator / Stage16BLocalFile provider | B 的依赖清单；当前只提供 pin-derived descriptor review，禁止构造或调用实际 owner |
| Direct/Long | AppLocalLlmRuntime / OfflineSummaryCoordinator / OfflineSummaryLongRunner | C 的依赖清单；仍禁止构造；原 structured CPU 契约和 R18 host-only 不变 |
| 版本与全文搜索 | Stage12CContentRepository / UnifiedSearchRepository | B/C 后续共用 Room17；不提前运行自动重建或后台 reconciliation |
| BLE/录音、FGS/Worker、验证 service、QA、云端 | 完整 AppContainer / main manifest | 当前不恢复；如后续需要最小组件或权限须独立审计与证据，不默认引入 |
| 历史 .qa / .m4blab / production | 原包名及历史门禁 | 不修改，不清理 Poison，不复用旧数据 |

保持现有 CoreQA manifest（无互联网、录音、BLE、后台 job 或 active service；只保留 scoped launcher），禁止任意 SAF 写入、持久 URI grant、自动更新。R19 lexical tripwire 新增 ASR/diarization owner 和既有工厂直接引用拒绝；非完整调用图或设备隔离证明。

## A2 产品模型目录与 B/C 依赖准备
沿用 CI 打包的 29,589 bytes 固定发布元数据（SHA256 `58c6399afdc9898482d040abb585f74d8437b4a5eaaaf6728d471c212318614a`），即 candidate-stage17-gemma-p1-r1 的 release asset 673771980。模型通道 main 核验 `6aa111fd973f87254ac7edbcae7260ac17d4b5d1`，候选 tag 目标 `9b36a8ae7b5be331a524286fc147536bc86fbc94`；两份 source manifest 的 10 项语音 descriptor identity 一致（发布资产本身以 CI 原始字节 pin 为准，不等同源文件）。实际产品 allowlist 是现有 `allowedModelIdsForManifest(true)` 的 9 项，排除历史 ERes2Net、debug TEN VAD，不新增/改变生产默认选择；CAM++ 继续为生产 speaker embedding。

- `readProductInventory` 通过一次 bounded raw SHA + 原有 catalog codec/strict Gemma identity 检查读取；缺失任一产品语音身份或 deprecated 条目 fail closed。UI 显示 model kind、版本/R、runtime、单项声明安装大小和文件数量；不显示 URL、路径，不假定任何模型就绪。
- `readSpeechInstallReviewSnapshot` 为下一步 scoped installer 提供原有 `ModelDescriptorSnapshot` 与原 catalog models digest；不是获取权重/写入/安装许可。明确排除非产品、历史或 debug 模型，保留 Gemma-only `readInstallReviewSnapshot` 给原安全链。
- 原 UI 暂存入口仍只针对 Gemma。语音模型只读展示；没有语音导入、安装、确认、激活、ASR、LLM、问答或自动更新的新增执行入口。
- 实际发布元数据正向测试在 CI 验证产品 9 项身份、FunASR R2 精确包/9 文件元数据、原 Gemma pin、非产品拒绝与同长度篡改拒绝；必须看到具名 test + stdout marker。R5–R19 原证据门禁保留。
- 本次不改变 version 97、Room17、runtime、模型通道、manifest、权限、P6 或 APK 发布条件。仅 normal CI 编译，不生成可交付 APK，不修改 PR 标题。

## 下一步（一直保持独立真实授权）
A3：在既有 ModelStorage/Journal 内设计严格 scope 的真实事务实现（源保留、create-new、无覆盖、持久 CAS、迁移回读、确认/指针/READY 之间的恢复、失败不自动启动）。不能直接调用 R17 synthetic-only 或原 full manager；不得改变既有 legacy 语义。A4 共用重型任务准入需结合真实 ASR/LLM 生命周期及 resource gate；R18 不支持 JSON schema 是 host-only 边界，正式结构化 CPU 路径需另审，不放宽原冻结契约。B/C 非执行型接口准备可并行，真实接线与设备操作须按审批串行。录音/BLE、扩展格式、大文件上限、后台权限未在本次恢复。Stage17.3 真机与 Freeze/Handoff、P7B holdout 两项 >=90% 仍未满足，P6 CLOSED，问答 NO-GO。

首批已实际测试 HEAD `1148afc4d53ec8ef33436a01ebdff0bbc9381f67`：Android PR CI #3335 / 51811623659 / Fast PR Gate 160177736685 SUCCESS，实际日志 `COREQA_PRODUCT_MODEL_INVENTORY pinned=true speechCount=9 funasrR2=true metadataOnly=true execution=false`，R19 chain marker、R8 compile_only/no-publish/no-device 正向证据均存在。Quality Diagnostic #523 / 51811623589 SUCCESS；Production #1936 及全部 APK handoff 跳过。Cloud #168 独立结果以 GitHub run 51811623647 为准，不当成真机或 native evidence。此文件不是产品退出签署、真实验证或 APK handoff。

## A3 产品数据路径：既有 ModelStorage 的新建暂存与受控本地包读取

本次为正式产品安装**实现代码**，不是新的 R 系列模拟阶段。正常生产 downloader/installer 调用和既有 legacy extraction writer 保持原有行为；共享原有 SINGLE_FILE / ZIP / TAR_BZ2 归档映射。新增的 local 路径仍不由 app、worker、startup 或任何实际运行入口调用，独立真实权重、安装等授权未开放。

- `ModelStorage.createFreshLocalStagingDirectory`：校验既有真实布局，不允许 redirect/symlink、activation/state.tmp、已有版本或目标 staging；仅 createDirectory、force parent；禁止覆盖、递归删除或自动重试。仅首次安装语义；其他模型 ID 保持独立，旧版本升级需另审。
- `ModelStorage.stageVerifiedLocalPackage`：复用原 storage 目录和 descriptor codec；校验空间预算（非 reservation），新建唯一 scope 暂存，在同一数据路径中调用本地包提取。snapshot CREATE_NEW、force、目录 force、受限独立原始字节读回及 codec equality；不生成 installed、confirmed 或 active pointer。
- `ModelPackageExtractor.extractVerifiedLocalPackage`：真实产品 data-only 提取方法，复用 legacy 格式分派与 packagePath mapping；源包长度/SHA 前后校验；严格文件 whitelist，重复路径拒绝，不跟随链接，目标 CREATE_NEW；有界 buffer、精确长度+EOF、每文件 SHA、周期空间检查、取消、fsync、重新读回及 staging tree shape；原包不被移动或删除；错误后保留已写字节，不自动清理。固定 archive metadata 必须由 caller 事先 pin，调用方必须持有完整性 lease 和安装事务，方法本身不是许可。
- 四项针对实际新 storage/extractor API 的自动化回归（仅小型测试文件）：ZIP 真实映射/快照/重复调用拒绝、SINGLE_FILE/TAR_BZ2、重复归档路径/坏包保留、取消时保留 partial/拒绝盲目重试。保留原 legacy 测试；Fast PR Gate 要求独立 XML 具名测试通过。无真实权重。
- R19 lexical tripwire 仅允许两个既有 core/model 实现文件引用新数据路径，app/core 其他层/engine 未接线；新 mutation 测试验证调用拒绝。此检查不是完整调用图，设备 filesystem/目录 force/取消时延及空间仍须独立测试。ModelStorage 构造器旧行为不变，未来 scoped caller 在构造前必须审核 private root、父链、lease 和 journal；不可直接实例化 full manager。
- 其他 A3 工作仍待完成：现有 journal CAS 与上述代码的真实 scoped 编排/持久恢复、严格原子迁移及 confirmation/activation 提交、已激活版本的重新验证；A4 实际业务资源准入、B/C 产品执行接入仍关闭，不得把暂存成功视为可执行。

本机仅完成选取相关源码的 7 项 Python lexical gate mutation tests、CI YAML 解析和 JDK21 NIO create-new/no-follow/file+directory force probe；无本地 Kotlin/Gradle，真实 Kotlin 回归待精确新 HEAD CI。本机 NIO 结果不是 Android filesystem 证据。当前为代码版本，未运行真实模型、未实际安装/激活，P6 CLOSED，不触发 APK handoff。


A3 暂存实现实际测试 HEAD `a3c8a22c287873d0d0d370f45e1d360bf3ffea43`：Android PR CI #3336 / 51812800826 / Fast job 160181503716 SUCCESS；已读实际日志，具名 XML 门禁输出 `COREQA_LOCAL_PACKAGE_DATA_STAGE tests=4 existingModelStorage=true activation=false actualWeights=false`、R19 及 R8 compile-only / no-publish / no-device 输出均在。Quality #524 / 51812800910 SUCCESS；Cloud #169 / 51812800873 SUCCESS；Production #1937 SKIPPED；以上不是模型/真机验收。

## A3 产品日志事务：现有 ModelInstallJournalStore 的受控持久事务

- 不新增数据库、目录、schema 或替代 store，保留 legacy API 与 R10–R18 host-only 实现；新增 strict local-product API，未来调用方必须持有跨操作的 app-private 独占 storage/intent lease 并提供从固定发布元数据重新验证的完整 inventory。任何 legacy owner、后台清理或 worker 并存均不获准。当前尚未接入业务入口，不能绕过现有 CoreQA deny。
- 每个 modelId 首次安装使用固定 `cq6-product-local-<modelId>` 事务身份；现有 journal 文件必须全部可严格读取且属于当前 inventory。未知、foreign/host-only、历史记录、链接、重复属性、非规范属性、pin 不一致、残留 temp 一律拒绝且保留。不同模型记录可以在同一既有目录共存，但没有自动批量执行。
- 同一事务通过 prior CAS 只允许 REQUESTED → EXTRACT → FILE_VERIFY，以及从已知工作阶段到 INTERRUPTED。FILE_VERIFY 由未来编排在成功暂存后写入，不表示安装、确认、激活或可执行。取消仍写 INTERRUPTED（requiresUserResume / cancelRequested），保留 transient protection；不允许 READY/自动重试。
- create-new 同目录 temp、force journal parent / data / journal directory、仅 ATOMIC_MOVE、原 schema 严格再读回；取消或不确定提交后保留 temp 与当前目标，不假定回滚。固定模型首次安装 scope，不允许盲目覆盖、删除或恢复。严格 CAS 的跨实例并发保证依赖尚待接线的外部 exclusive lease，现有 legacy writer 并未变成 strict writer；设备文件系统支持仍需独立验证。
- 四项真实 strict store API 的小型元数据测试：重开/CAS/拒绝 READY、取消保护及拒绝自动重试、duplicate/pin/foreign fail-closed、force 后取消保留原记录及 temp。CI 要求对应具名测试 XML，新增 lexical tripwire 禁止任何其他生产代码引用这三个 API。实际 Kotlin/Android CI 待本次提交，非真机证据。
- 下一个代码增量：将上述 strict journal 和已验证的 package staging 置于同一个 scoped owner/lease 内，补充 verified staging → installed 的无覆盖原子迁移和中断判定，然后再实现独立确认与 activation。此次没有实际权重、安装、激活、推理、APK handoff 或真机操作；P6 CLOSED，历史限制全部不变。


实际验证 HEAD `9af8da6160138c52f1031c6338732b69a028053c`：Android PR CI #3338 / 51912169421 / Fast job 160499741001 SUCCESS；日志实际输出 `COREQA_LOCAL_INSTALL_JOURNAL tests=4 existingSchema=true strictCAS=true activation=false actualWeights=false`、R19/R8 与暂存四项 marker。Quality #526 / 51912169418 SUCCESS、Cloud #171 / 51912169405 SUCCESS、Production #1939 SKIPPED，三条 QA APK gate SKIPPED；非真机证据。

## A3 产品安装事务编排及未确认原子迁移

- 新增唯一 data-only 编排 `CoreQaProductInstallTransaction`，复用原 quarantine 的稳定锁文件及 process/OS cooperative lease；从同一 exact raw pin 读取全产品 inventory，首次入口仅 Gemma 原有固定 quarantine leaf（无任意文件路径入口）。本增量未接产品 UI/worker/startup、未开放任何真实权限；语音包正式源接入仍独立待开发。
- 严格首次安装：安全 private root（未来 Android adapter 必须核验）、既有 model-install-journal/models；拒绝所有既有 journal 或非空/未知模型结构，先写 REQUESTED、再 EXTRACT、再启动既有 ModelStorage 验证暂存。FILE_VERIFY 只在暂存成功后提交，持有同一个 lease 到迁移及回读结束。挂起或取消时尝试 CAS 写 INTERRUPTED；若日志提交不确定则保留 temp/原记录，拒绝自动恢复。原始 quarantine 不移动、不删除。
- ModelStorage 的 `inspectLocalUnconfirmedModel` 检查精确 descriptor snapshot（原 codec、bounded、无 duplicate/unknown keys）、全文件 SHA/长度、所有目录/普通文件 exact whitelist；禁止现有 active/state temp、confirmed marker、重叠 staging/installed 或未知版本。新 `promoteLocalUnconfirmedModel` 仅在严格核验的 first-install staging + 空目标下 ATOMIC_MOVE，force 两侧目录，独立重复 readback。无 legacy promote/confirmGood 回退，无覆盖或删除；不防非合作同 UID writer 的 TOCTOU，Android filesystem 支持须独立真机验证。
- 成功迁移后 journal 仍 FILE_VERIFY、无 confirmed marker/active pointer/READY；重新打开通过 source 与 journal/实际树 shape 区分 VERIFIED_STAGING / INSTALLED_UNCONFIRMED / REVIEW_REQUIRED。仅显式只读分类，不自动重试、回滚、恢复、确认、激活或推理。当前 scope 仅一个首次安装，多个模型共存的正式编排、可信 speech source 与升级/重试授权待下一增量。
- 具名测试：完整 data-only 事务/重开/非法 marker、取消保留中断记录及源、core 原子迁移目标冲突与篡改拒绝（小型 fixture）。R19 lexical tripwire 仅放行新 owner 对上述严格接口的引用，仍拒绝全部其他生产调用；独立 CI XML 门禁。历史 R10–R18、CoreQA policy、Room17/version97、P6/M4B/P7B 限制未变。本机无 Kotlin/Gradle，待新 HEAD CI。实际安装、权重、激活、推理、APK 交付或真机执行均未发生。


A3 统一编排实际测试 HEAD `c4978e4901221f1aafd4f6883815ae474efbf41f`：Android PR CI #3339 / 51957048313 / Fast job 160641627440 SUCCESS；实际日志 `COREQA_LOCAL_INSTALL_TRANSACTION tests=3 existingLease=true unconfirmedOnly=true activation=false actualWeights=false` 与前置 journal、R19/R8 marker 均存在。Quality #527 / 51957048301 SUCCESS，Cloud #172 / 51957048260 在本次核查时仍运行；Production #1940、三个 APK gate SKIPPED。非真机证据。

## A3 确认、激活与 READY 磁盘事务基础

- 在原 ModelStorage 中新增精确首次安装 confirmation 读回、marker 单独写入、pointer 单独写入。复用 legacy .confirmed-good 和 state/<modelId>.properties 字节契约，但不调用旧 confirmGood（它将两个步骤耦合）。对每个操作重新验证 exact pinned descriptor + 全文件 SHA/size + tree shape、唯一 model version、stage absent、temp absent、marker/pointer exact contents；不能覆盖已有指针/marker。
- marker/pointer 采用同目录 CREATE_NEW temp、force、独立 bounded readback、ATOMIC_MOVE、force directory、再次 exact readback；任何不确定提交保留 temp 与数据，除合作 lease 外不能声称抗非合作同 UID TOCTOU；不做升级/rollback pointer。
- 既有 journal schema v1 与 enum 不变；严格 API 按 FILE_VERIFY → RUNTIME_VALIDATE（未确认）→ ATOMIC_ACTIVATE（已确认、未指向）→ READY（marker/pointer exact）做 CAS。新增 API 必须对应既有 journal 的 sibling models root；正常 staging API 不能直接写 READY。实际 native CPU 验证必须由未来 A4 owner 提供独立可信结果，独立确认和激活授权必须在写入前取得；现阶段没有生产调用者，磁盘 READY 不等于运行时可用。
- 读回恢复分类区分 validation pending、confirmed pending intent、activation pending、pointer pending READY、READY_DISK_MATCH 或 REVIEW_REQUIRED。任何损坏、marker/pointer 状态与日志不一致、abandoned temp 均拒绝，不自动修复、续跑、确认、激活或发布。当前 data-only owner 原 inspect 仍严格拒绝全部确认/激活状态，未接入新写入.
- 两项具名小型 fixture 回归验证顺序、独立 marker/pointer、CAS、重开证据及取消后保留 marker temp；不使用真实权重或 native session。CI 要求具名 XML；R19 tripwire 只允许 storage 写 marker/pointer、journal 读磁盘并提交阶段，明确拒绝现有 product install owner、UI、startup、worker 等引用新增接口。真实 Kotlin 验证待新 HEAD CI。
- 下一步 A4 实际专用 CPU 资源/owner 准入、隔离运行时验证 receipt、串行授权的确认/激活编排；B/C 非执行型接口可并行。多模型共存导入/安装、升级和明确恢复授权未完成。未修改 Room17/version97、Direct/Long、历史 Poison、P6、M4B 或 P7B NO-GO，无真实权重安装、激活、推理、APK handoff、真机执行。


实际验证 HEAD `0c41b3dff9ba6765c95c3da86498733f17ed4f51`：Android PR CI #3340 / 51958405582 / Fast job 160645871468 SUCCESS，日志 `COREQA_LOCAL_CONFIRMATION tests=2 fixtureOnly=true runtimeAdmission=false productCaller=false actualWeights=false`、R19/R8 marker 均有。Quality #528 / 51958405535 SUCCESS；Cloud #173 / 51958405583 本次核查时运行中；Production #1941 与三个 APK gate SKIPPED。非设备证据。

## A4 产品 CPU 资源准入与重型任务互斥（代码基础）

- 新增 `CoreQaProductCpuAdmission`，复用原 exact raw pinned inventory、ModelEnvironment/compatibilityWith、AndroidLocalLlmResourceProbe、LocalLlmResourceGate、显式 CPU backend resolver 及现有 OfflineAiTaskAdmission 租约（扩展任务种类，不更改旧 SUMMARY/QA 语义）。无新引擎、数据库、模型目录。原 R18 host-only review 与 CoreQaPolicy deny 保持；未接入业务/工作线程/启动入口。
- 产品请求仅包括 file ASR（单 ASR+VAD，依模型标点能力处理外部标点依赖）、diarization（VAD+segmentation+embedding）、结构化 Summary（固定 Gemma E2B + 0.18.0 + 冻结有效 CPU config）、单模型 validation。禁止 QA 路线和 GPU/AUTO fallback；冻结 Direct/Long 原 AUTO contract 和历史 CPU containment 保持不变，A4 仅接受经过原 containment 后的有效 CPU config，不生成/修改 schema。非 validation 需严格已验证 READY 或符合原 descriptor 的 verified builtin asset；validation 需 verified unconfirmed。当前证据来自未来 adapter 输入，不是持久日志、签名或 native receipt，必须独立构建真实证据链而不能拿普通布尔值给产品执行。
- 明确要求 arm64 process/packaged ABI、版本97、现有 descriptor compatibility、Gemma exact runtime，历史 safety CLEAR、全部其他 owner IDLE、known thermal <= MODERATE、非系统 low-memory、可用内存阈值一致且满足基于所有选定模型的保守累加预算（模型字节+margin 或现有 manifest peak estimate 取大，再加系统低内存阈值；Gemma margin max(512MiB, half size)，speech max(128MiB, half size)）。private storage reserve max(128MiB, 最大单模型 10%)。以上为 provisional screening，不是实际 native PSS/KV cache 测量、资源 reservation 或正式设备最低配置。新 read-only Android probe 复用现有内存/thermal probe 与 app-private StatFs；架构只接受已知 64-bit ARM，packaged runtime 版本/ABI/owner 仍须独立核验。
- 同一进程 exact-pin factory 共用单一逻辑 arbiter，先占现有 task lease，再刷新资源；ASR/diarization/summary/model-validation 互斥、不排队、不抢占、不自动切换。未开始 ownership attempt 才可取消释放；attempt 后仅显式确认 release 才可交还；uncertain release sticky poison 保持 owner，一律禁止后续任务，无 reset。这里的生命周期 bookkeeping/释放参数并非可靠 native evidence，未来专用 CPU adapter 必须从现有 engine-specific coordinator/实际 close 证据接入，不改变或清理历史 Poison；进程内互斥不等于跨进程设备锁。
- 三项实际 pinned metadata 具名回归（无需实际 weights）：完整产品预算、依赖/故障拒绝/冻结 effective CPU；共享 owner/取消/uncertain release；两个 product factory 共享 process admission。CI 要求具名 XML；R19 lexical gate 拒绝其他全部生产代码引用新 policy/owner/Android probe，只允许此实现读取现有 exact pin。代码 no executionAllowed，实际 native receipt 和 A3 独立确认/激活未接线，B/C 尚未接业务。未改变 Room17/version97、manifest、P6/M4B/P7B、模型 channel 或 APK 条件。


A4 实际验证 HEAD `14c949ca3506b61dadc5ac662e1da385318aa867`：Android PR CI #3341 / 51960040856 / Fast job 160650991334 SUCCESS，日志实际 `COREQA_PRODUCT_CPU_ADMISSION tests=3 pinnedMetadata=true sharedOwner=true nativeExecution=false` + R19/R8 marker。Quality #529 / 51960040858 SUCCESS、Cloud #174 / 51960040848 SUCCESS、Production #1942 与三个 APK gate SKIPPED。非设备证据。

## A4/B/C：真实存储证据与产品任务依赖接入基础

- 新增 `CoreQaProductModelEvidenceReader`：在原 quarantine cooperative metadata lease 内检查既有 private models/journal 根（不创建模型/日志目录、不修改记录），严格读取全 inventory 日志/已知目录名称，拒绝 orphan/unknown/temp/symlink/不完整状态；仅被检查模型的 full descriptor/file SHA 及控制文件与对应 journal 一致时，映射 VERIFIED_UNCONFIRMED（FILE_VERIFY 且安装未确认）或 VERIFIED_READY（READY 且 strict marker/pointer/tree 一致）。RUNTIME_VALIDATE/ATOMIC_ACTIVATE/INTERRUPTED 等状态不能派发真实任务。未建立第二套存储。其他未请求模型不宣称已逐字节验证。
- BUILTIN/BUILTIN_WITH_OVERRIDE 仅在无该模型安装记录且布局安全时，以 pin 的唯一 builtinAssetPath+文件长度+SHA-256 重新读取，禁止缺失/不确定 override 静默 fallback。开放的是编译期代码接口，实际 asset/文件读取及设备验证未执行。
- 新增 storage-backed `reserveProductCpuTaskFromStorage`：先取得 A4 既有唯一逻辑租约再核验模型，替换 caller-provided evidence 并刷新资源；失败释放未开始的 reservation；无 native 执行能力，storage cooperative lease 在此 review 回调后结束，因此真实 runtime owner 仍需在打开模型前重新核验并持有既有 model use lease/安装互斥，独立 CPU 执行、真实释放凭证和授权待接入。旧 metadata-only review 仍只作 policy 代码，不能用作真实执行权限。
- B 复用 `LocalSpeechSettings` 的既定 preferredModelIds 与 Stage8/9 IDs，抽取原生产 TranscriptionCoordinator 的 external punctuation 规则为共享 helper（FAST 外部标点；HIGH_QUALITY SenseVoice ITN off 外部标点；ITN on / FunASR 不额外要求外部标点；旧 coordinator 仍只在 HIGH_QUALITY 计算其原 externalPunctuationRequired）。新增 B 依赖 plan 生成真实 VAD+FAST/高质量 ASR+按需标点、固定 CAM++/Pyannote/VAD diarization 请求；不重写 ASR pipeline、Room、timeline 或既有 settings。实际 storage-backed ASR 必须携带该选择 plan。C 接受原 frozen runner effective config 形成 Gemma summary request，未触碰 Direct/Long schema/prompt/runner 或 P7B 问答。
- 两项 product evidence fixture 回归（unconfirmed→READY 的真实磁盘/日志接口，指针未READY拒绝、SHA 损坏、builtin exact asset/未知 override 拒绝）及两项真实 pin 元数据回归（FAST/ITN/FunASR/CAM++/effective config、伪造 readiness 拒绝且 unused lease 释放）。CI 具名 XML 证据待测；R19 只放行 evidence reader 的现有 journal read/inspect，不开放任何写入、main/app/worker/startup/actual validation/inference调用。实际 weights、安装、多模型 importer/安装、激活、CPU inference、APK handoff、真机操作均未发生，Room17/version97 与所有历史门禁保持。


A4/B/C 存储证据实际验证 HEAD `f8e6aeebe5b372b211c80d90d305c9cd7fc7b4ac`：Android PR CI #3342 / 51963425327 / Fast job 160661657115 SUCCESS，实际日志 `COREQA_PRODUCT_MODEL_EVIDENCE tests=4 existingStorage=true existingSpeechRules=true execution=false`，R8 compile-only/no publish/device，三个 APK gate SKIPPED；Quality #530 / 51963425339 SUCCESS。Cloud #175 / 51963425395 上次核查仍运行，不能视为已完成；Production #1943 SKIPPED。

## A4：跨线程存储/模型使用保护与任务生命周期

- 复用现有 CoreQA quarantine stable file lock 与 process transaction flag，新增非线程绑定的显式长租约：持有整个 protected task 生命周期，协调其他现有 quarantine/journal 操作，不在协程切换期间持有 JVM monitor。获取操作仍需非 UI 线程，拒绝并发、无等待抢占。所有实际读取仍受独立授权；无实际模型操作。
- 在长租约内重新核验 exact pinned journal/model tree 或 builtin bytes，再按精确 model ID/version/revision 取得现有 ModelUseRegistry 的 use leases；不返回模型路径或 native handle。复用 arbiter 内的 registry，未接入旧生产/QA runtime owner，不能声称覆盖不合作进程/同 UID 文件操作，也不替换历史 Poison。
- Protected task 先取得单一重型任务 ownership，再核验与观察资源；record attempt 前在保护仍持有时刷新资源。未开始的 explicit cancellation 可释放；attempt 后要求独立真实 release receipt，uncertain 则 sticky poison，保留保护对象与 ownership，无重置、强制释放或自动 fallback。当前布尔参数仅是 code-only bookkeeping，不是 native receipt；所有 production app/worker/entry 调用仍被 lexical guard 拒绝。
- 两项具名 JVM 回归覆盖真实 fixture 文件锁跨线程、精确版本 use lease、并发拒绝与确认释放，以及隔离 fixture scope 的不确定 release retention；不接触真实权重，不重置全局 poison。新的 XML marker 与 lexical boundary mutation 测试待新 HEAD CI；不属于 P6/真机证据。后续需要串行接入真实引擎释放证明、共享资源观察与授权链；B/C 开发可复用此保护接口但不得开放实际执行。Room17/version97、Direct/Long、P6、M4B、P7B NO-GO 和 APK 条件不变。

A4 protected-task 实际验证 HEAD `e4cd553a4390d4d66ee79d287298f966cca00e49`：Android PR CI #3343 / 51966526254 / Fast job 160671444812 SUCCESS，实际日志 `COREQA_PRODUCT_PROTECTED_LEASE tests=2 crossThread=true stickyUncertainty=true execution=false`、R8 compile-only/no publish/device；三个 APK gate SKIPPED。Quality #531 / 51966526313 SUCCESS；Cloud #176 / 51966526255 核验时运行中；Production #1944 SKIPPED。上轮 Cloud #175 后续已 SUCCESS。非真机证据。

## A/B：受控语音本地包导入、首装多模型共存

- 延伸既有 CoreQaProductInstallTransaction，不建立新引擎、数据库、模型存储或缓存。正式 factory 仅接受 CoreQA application context、exact raw pinned inventory 的非 LLM 可管理语音 descriptor；根路径从现有 app.noBackupFilesDir 与 app.cacheDir 派生。Gemma 仍沿既有单一 quarantine leaf，不使用新语音入口。
- 两个独立显式 API：importLocalSpeechPackage 仅读取由未来独立授权适配器提供的本地 stream，使用原 cacheDir/model-packages 和既有 modelInstallPackagePartName；先检查空间及当前稳定模型布局，CREATE_NEW 同目录 temp，长度/SHA-256、force、readback、ATOMIC_MOVE、force、再读回；失败残留不覆盖、不自动清理/续传。installUnconfirmedLocalSpeechPackage 仅接 exact 已发布 part 且无遗留 temp，重新验证长度/SHA-256，再调用既有持久化日志与原子迁移。导入不是安装授权，两者均未接入产品入口。
- 既有 noBackupFilesDir/models 与 model-install-journal 接受不同 exact model ID 的稳定 FILE_VERIFY installed-unconfirmed 或 READY strict disk match 共存；每次新首装前在同一 cooperative lease 严格检查已存在记录/完整模型 tree/控制文件，拒绝重复同 ID、未知根、abandoned stage、相关残留 temp、过渡/INTERRUPTED journal。既有记录不写、不清理，无版本升级或 rollback pointer。新安装仅到 FILE_VERIFY + installed-unconfirmed，绝不 READY。
- 同样可按模型单独检查未确认状态；已有其它模型不会再导致 single() 拒绝，有冲突则 REVIEW_REQUIRED。缓存可被系统回收，缓存缺失/错误不删除、修复或重新安装持久模型；没有自动重导入路径。该方案当前仅是合作式锁和代码级 first-install 路径，非设备文件系统原子性或存储性能证明。严格重新哈希全部已有模型可能较慢，后续需真机独立评估；无模型权重、实际安装、确认激活、推理或设备运行。
- 两项具名 tiny fixture JVM 回归涵盖导入与安装分离、缓存路径、双模型共存、已有模型/日志保护、取消/错误 SHA/temp/未知目录及缓存缺失；CI XML 检查待新 HEAD。R19 lexical gate 仅允许现有 owner 读 confirmation journal，不允许写确认/激活或新增 app/worker/startup 调用。保持 Room17/version97、Direct/Long、历史 Poison、M4B、P6、P7B NO-GO、无云 fallback 及 APK 门禁。未来真实本地 SAF 来源选择、用户逐项授权、恢复流程与 B/C 运行时 owner 尚未接通。

A/B 多模型安装实际验证 HEAD `16002d9c3caafa107d42ecb10bf9da33d9c81146`：Android PR CI #3344 / 51969180621 / Fast job 160679889908 SUCCESS，实际日志 `COREQA_LOCAL_SPEECH_INSTALL tests=2 separateImport=true existingStorage=true multiModel=true actualWeights=false`、R8 compile-only/no publish/device，三个 APK gate SKIPPED；Quality #532 / 51969180594 SUCCESS；Cloud #177 / 51969180572 SUCCESS；Production #1945 SKIPPED。非真机证据。

## A：确认/激活事务编排与显式恢复

- 新增 CoreQaProductConfirmationTransaction，复用 exact raw pinned inventory、现有 private root、同一个 cooperative metadata lease、ModelStorage marker/pointer 和既有 journal CAS。按目标模型审查当前 exact tree、状态及其它稳定模型，拒绝异常根/目录、残留 temp、未知/冲突记录与其它未解决的过渡；不创建第二套模型存储、journal 或 database。读回不生成 runtime receipt，不修改模型/日志（合作 lease 可创建原稳定零字节锁）。
- 编排顺序：FILE_VERIFY/unconfirmed → RUNTIME_VALIDATE journal → confirmation marker → CONFIRMED_PENDING_INTENT（停止）；单独 activation call 再交叉审查 exact review/CAS → ATOMIC_ACTIVATE journal → pointer → READY journal/readback。确认不隐式激活，实际运行准入仍需要 A4 严格 evidence 与真实运行时授权。每次独立变更重新核验当前完整磁盘与 journal，陈旧 review 拒绝。
- 显式恢复只处理 ACTIVATION_PENDING（写尚未发布的 pointer，再 READY）和 POINTER_PENDING_READY（验证原 pointer，只补 exact READY CAS），需最新评审对象；READ_ONLY、READY、VALIDATION_PENDING、损坏/残留 temp、INTERRUPTED 等不能执行恢复，不自动续跑、回滚、删除或重置历史 Poison。不凭验证意图或旧布尔值重建确认 marker。暂未实现实际 validation 失败恢复或多版本升级。
- 真实 pinned factory 硬性 read-only；所有确认、激活、恢复写入口在打开 storage 前拒绝，只有限定非正式 model ID / 小尺寸 / 非 Gemma SHA 的 fixture scope 可测试同一持久化编排。当前旧 AndroidIsolatedModelCandidateValidator 的 VALIDATED 状态与 unbind 不能单独证实 CoreQA CPU-only backend 和 native resource release。下一步应审查既有 Sherpa/FSMN/LiteRT-LM CPU 初始化、关闭、异常/进程终止的可信证据，将真实结果、独立授权及同一 protected runtime/storage lease 严格绑定；不可简单把 fixture guard 改为 true 或 caller boolean。
- 两项具名 JVM 回归覆盖独立确认/激活、只读拒绝、陈旧 CAS、在 durable activation intent 后取消、在 pointer 后取消、重开分类和显式 READY 恢复，不改写已发布 pointer。R19 lexical gate 仅放行该事务实现读现有 journal、调用严格 confirmation primitives；禁止 app/worker/native/其它 owner 引用，另检查 real factory 保持 false 及 fixture write guard。Kotlin CI 待新 HEAD。无真实模型、安装、激活、推理、APK handoff、真机操作；Room17/version97、Direct/Long、P6、M4B、P7B NO-GO 均未改动。

A 确认/激活编排实际验证 HEAD `4421a2dbd9e98dd19f755423806872f21a4bc84a`：Android PR CI #3345 / 51984565415 / Fast job 160728561412 SUCCESS，实际日志 `COREQA_PRODUCT_CONFIRMATION_OWNER tests=2 fixtureWritesOnly=true separateActivation=true explicitRecovery=true nativeReceipt=false`、R8 compile-only/no publish/device；三个 APK gate SKIPPED。Quality #533 / 51984565395 SUCCESS；Cloud #178 / 51984565411 SUCCESS；Production #1946 SKIPPED。

## A/B/C：现有 CPU 验证覆盖观察与说话人 bundle

- 真实源码审查：LiteRtLocalLlmRuntime.validateModel 显式 Backend.CPU、Engine.initialize、Conversation.create 后各自 use/close，不产出产品 prompt；Sherpa 候选验证用实际 CPU provider、ASR/VAD/Punctuation/embedding 冒烟推理及 finally/use close；独立 Pyannote segmentation 只检查 ONNX 结构，不能当 native success；FSMN 使用既有共享 ORT（JNI CreateSessionOptions 未附加非 CPU provider），非空 PCM 下 session.use/nativeClose，外层 engine.close 仅置 closed。历史 isolated service VALIDATED/unbind 不证明 native ownership 已释放。
- 新增共享 CpuCandidateValidationObservation（descriptor、runtime version、coverage、CPU selection、close observation），由原有 Sherpa/FSMN/LiteRT-LM validator 的显式观察接口在原验证正常返回后生成。LiteRT-LM 新观察路径必须调用真实既有 runtime，而不是可注入的历史 test callback；旧 validate 行为及 production/AUTO/Direct/Long contract 不变。结构检查明确 NOT_OPENED，CPU 初始化/有界推理覆盖不同；close return 只表示调用正常返回，绝不是隔离进程退出、所有 native allocations 已释放、运行时安全或确认凭证。不提供真实模型操作入口。
- 在原 SherpaModelCandidateValidator 新增受控 CPU diarization bundle 观察：先验证两个 exact role/ONNX 路径，再复用现有 SherpaOfflineDiarizationEngine（Pyannote + CAM++，单线程）和 10 秒内存 PCM 调用 bounded native process、时间边界检查及 finally close；没有第二个推理引擎，也不接触用户音频。空结果不证明质量、也不能单独证明 embedding 推理执行；只覆盖 bundle engine/process 调用。真实模型/质量/实际 PSS 仍需独立授权。
- A4 MODEL_VALIDATION 对独立 segmentation fail closed；新增严格顺序 segmentation-unconfirmed + embedding-unconfirmed/READY 的双模型预算/同一 protected task 范围，两套 exact use lease；不将 companion READY 重复确认。新增 observation review 比对 exact pinned descriptor、packaged runtime/version、对应覆盖与 CPU backend；拒绝 static-only/mismatch。结果仍 requiresIndependentNativeRelease=true / allowsConfirmation=false，不连接真实确认/激活、不会释放 protected owner，不清除历史 Poison。
- CI 具名 pin 测试使用已知静态 segmentation 路径的小文件（不触发 native），验证 bundle 预算、static-only 拒绝、metadata observation 不能授权释放、身份和版本不符拒绝。R19 lexical gate 只允许共享 observation 类型在对应 engine validator、core model 和 A4 review 中，明确阻止产品/UI/worker/旧 isolated service/A4 policy 调用实际新 engine 入口。下一步需要真实隔离 owner termination/close receipt 以及独立授权；B/C 业务管线、持久化结果接入仍未完成。Room17/version97、P6、M4B、P7B NO-GO、无云 fallback、APK 授权条件保持。

A/B/C CPU validation observation 实际验证 HEAD `c262cf085e445a043a5763ee95a4ba5d3cc7411a`：Android PR CI #3346 / 52073544133 / Fast job 161013596261 SUCCESS，实际日志 `COREQA_PRODUCT_CPU_VALIDATION_OBSERVATION bundle=true structureOnlyDenied=true closeReturnNotRelease=true actualWeights=false`、R8 compile-only/no publish/device；三个 APK gate SKIPPED。Quality #534 / 52073544191 SUCCESS；Cloud #179 / 52073544142 SUCCESS；Production #1947 SKIPPED。

## B：既有文件转写版本请求与 canonical 音频输入绑定

- 将现有 TranscriptionCoordinator.buildRequest、schema-2 requested/effective config JSON、pipelineVersion=2、原 manifest lineage digest、模型 revision 与 canonical sample 计数提取到同一 FileTranscriptionRequestFactory；使用 ModelDescriptorSnapshot 元数据，不携带模型目录。现有生产 coordinator 仍调用原 FAST / HIGH_QUALITY 管线与 TranscriptionRepository.create/transition/persistCompleted/cancel/fail，使用相同字段和顺序；没有新数据库/表、第二套 ASR 引擎或转写结果格式。
- Shared BoundFileTranscriptionInput 复用 RecordingLibraryRepository 的 active/canonical lineage 与 RoomAudioSourceResolver（既有路径/size/SHA/WAV 校验），准备时冻结 recording ID、canonical asset ID/SHA/profile/pipeline version、16k mono sample count；在每次 pipeline PCM open 前后及 create/结果提交前检查一致，变化/删除即失败/取消，拒绝把新音频结果记到旧版本。共享 helper 也在普通 coordinator 生效，是本轮明确的行为收紧。合作式检查不是文件/Room 原子锁，无法证明非合作同 UID 修改或最后 check→commit 间无 race；后续需独立录音删除/版本事务原子隔离评审。
- 新增 CoreQaProductFileTranscriptionPreparation，仅接受 exact pinned inventory、原本地语音 settings、现有 recording repository/Room resolver，生成 A4 精确 FAST 或 HIGH_QUALITY CPU request、同一 Room NewTranscriptionRequest、独立自动说话人后续 request（仅计划，ASR owner 结束后才能另行取得重型租约）。不创建版本、不读 PCM 内容、不创建 native engine、不产生路径/实际执行权；Room resolver 正常来源校验可能读取完整音频 SHA，非实际授权或设备性能证明。历史 Qwen / 其它非产品模型、隐式 fallback 不在此路径；VAD/标点依照原 pinned plan，真实 disk model evidence/资源准入待实际受控 owner 衔接。
- 新增 pinned preparation 测试（使用真实清单 metadata、小型 PCM metadata fixture，不读取样本），及现有 Room coordinator 回归（canonical identity 在 pipeline open 时变化 → FAILED_RECOVERABLE，不提交 segment/COMPLETED），原三项 coordinator 测试保留。新 CI XML marker 待测。R19 lexical gate 阻止 product/Main/worker/其它 owner 调用新 prep、禁止其构建 runtime/提交结果或取得真实 CPU owner；未开放 actual ASR/diarization/summary、模型、激活、APK、真机授权。Room17/version97、Direct/Long、P6、M4B、P7B NO-GO、无云 fallback 仍保持。

B1 实测 HEAD `7c6c4c74eb95fa75975450dde4e45bbcc3b1dbb4`：Android PR CI #3347 / 52080231295 / Fast PR Gate 161034980960 SUCCESS，实际日志 `COREQA_PRODUCT_FILE_PREPARATION existingVersion=true boundCanonical=true staleLineageDenied=true execution=false`；三个 APK gate SKIPPED。Quality #535 / 52080231314 SUCCESS；Cloud #180 / 52080231308 SUCCESS；Production #1948 SKIPPED。

### B2：文件转写 Room 准入与结果写入事务

- 既有 RecordingLibraryRepository 的 canonical lineage 判定提取为同一 RecordingDao 读取投影。普通文件转写 coordinator 使用 createBound，在同一 Room 写事务中核对录音 ACTIVE、canonical asset ID、SHA、VERIFIED/VALID、READY derivation profile 与 pipeline generation 后才创建 PREPARING 版本；原 create 兼容接口保留供历史调用。
- persistCompleted 继续使用原 segment/token 写入和 COMPLETED 同一事务，增加完整当前版本状态及 expectedLineage 的事务内核验。文件 coordinator 必须传入其已绑定的 lineage；历史调用仍保留原可选参数行为，不称为全库迁移。transition/terminal read-check-write 同一 Room 事务，避免取消读旧状态后覆盖已经提交的 COMPLETED。保留原失败恢复和搜索索引回调。
- 增加 Room 回归：错 generation 拒绝创建、准入后改 SHA 拒绝提交、DELETING 拒绝新建与提交、当前 lineage 成功提交、终态取消拒绝；更新原 app coordinator fixture 以真实 Room metadata 支持新 guard。CI 具名 XML marker 待运行。
- 该 guard 仅保护 Room 元数据与写事务，不锁定文件系统，也不是原生 CPU owner 的终止/释放证明。原始音频 SHA/WAV 校验仍由 B1 resolver 完成，未覆盖非合作写入或历史调用方的完整迁移；Stage12C 索引回调仍在提交之后。CoreQA 实际运行、权重、激活、APK 与设备均未授权；不修改 Room schema、Direct/Long、main 或 versionCode 97。

B2 实测 HEAD `68e92488ef2748c27b76dd3d188ef8edc6d3c61f`：Android PR CI #3348 / 52102604704 / Fast PR Gate 161106815792 SUCCESS，实际日志 `COREQA_PRODUCT_FILE_RESULT_TX currentRoomLineage=true staleCommitDenied=true cancelAfterCompleteDenied=true execution=false`、R8 compile-only/no publish/device；三个 APK gate SKIPPED。Quality #536 / 52102604661 SUCCESS；Cloud #181 / 52102604651 SUCCESS；Production #1949 SKIPPED。

### B3：复用文件 ASR 管线及异常资源生命周期

- 将现有普通 TranscriptionCoordinator 的 FAST / HIGH_QUALITY 实际管线适配原样提取为共享 FileTranscriptionPipelineRunner，保留 VAD、参数、标点、时间轴、原 fallback warning、Room 提交和普通模型租约流程；没有新增 ASR 引擎或第二套流程。CoreQA preparation 保留完整 pinned ModelDescriptorSnapshot / settings 元数据，使同一 FileTranscriptionRequestFactory 可复核 CPU 请求和版本一致性；仍无 actual CoreQA runner caller。
- 修复 FirstPassTranscriptionRunner 与 HighQualityTranscriptionPipeline 已存在的资源清理漏洞：PCM sample count 与 engine capability 检查移入 closeable ownership scope；流式进行中取消/异常时主动清理当前 session，再关闭 engine、PCM。正常完成 session 转移所有权再 close，避免异常时重复关闭；使用 nested use 保留首要异常及后续 close 异常。VAD 与 FAST punctuation 同样通过现有 Closeable 所有权释放。
- 现有 native engine close() 的返回仍不是独立终止/释放证明，不能用于 CoreQaProtectedCpuTask releaseConfirmed；不得根据假引擎的关闭测试授权实际 CPU owner。产品独占 owner 与真实执行管线的串接仍需可信 owner 终止证据、稳定受保护存储的实际 ActiveModel 绑定，以及独立授权；既有自动说话人分离的产品实际衔接尚未开放。
- 新增实际共享 transcript 模块 JVM 回归：流式取消 + engine close 抛异常时 session/engine/PCM 均尝试清理且保留 cancellation；不支持离线 ASR capability 的 engine 拒绝并关闭。新增源码门禁限定 shared runner 只允许现有 coordinator，拒绝 CoreQA preparation/app/worker 直接调用。无 Room schema、版本号、Direct/Long 或生产分支变更，所有历史限制不变。CI 具名 marker 待验证。

B3 实测 HEAD `f1b43e93f53cdf97c3d596e64c270cd2441f6489`：Android PR CI #3349 / 52120707248 / Fast PR Gate 161164673756 SUCCESS，实际日志 `COREQA_SHARED_FILE_PIPELINE cancellationCleanup=true unsupportedEngineCleanup=true nativeReleaseProof=false execution=false`、R8 compile-only/no publish/device；三个 APK gate SKIPPED。Quality #537 / 52120707230 SUCCESS；Cloud #182 / 52120707254 SUCCESS；Production #1950 SKIPPED。

### B4：文件 ASR 冻结计划与受保护 CPU 模型绑定

- 复用 B1 pinned 模型元数据构建方法，在 A4 单一 CPU owner 准入前重建 FAST/HIGH_QUALITY 请求、既有 Room NewTranscriptionRequest、模型 revision / manifest digest / settings 和可选 diarization 后续计划；拒绝复制后篡改的元数据或转写版本。准入前后验证同一 canonical 音频 identity、取消信号，并使用既有 reserveProtectedProductCpuTask 持有单一重型任务/ModelUseRegistry/OS storage lease；失败只取消未尝试 owner，不重置 Poison。
- 在原 CoreQaProductModelEvidenceReader 的严格 journal、SHA、marker/pointer 校验中构建现有 ActiveModel 数据绑定：READY 必须来自同一 ModelStorage.activeDirectory 且路径与 exact pinned version/revision 一致；BUILTIN 只在严格资产 SHA 检查成功且无冲突 journal 时绑定无 installedDirectory；UNCONFIRMED 不产生 ready binding。绑定保留在受保护 scope 私有内部，只可验证 exact snapshot 集合且 scope 尚未释放，禁止返回模型路径/可运行句柄。未增加模型存储、引擎或数据库。
- reservePreparedFileAsrTask 是代码级受保护准备入口，未接到主程序/worker/实际 pipeline，executionAllowed=false；不记录 native ownership attempt，不写 Room 转写版本、不启动 ASR。A4 真实资源观测、native 终止与可靠释放仍需独立授权及证据；原 releaseConfirmed boolean 不被用于本路径。
- JVM fixture 覆盖未确认/激活指针无 READY 拒绝、exact installed snapshot 正向绑定、版本篡改及释放后拒绝、builtin hash 与现有版 lease、pinned 计划篡改前不读 storage、缺少模型字节时即使 caller 提供 VERIFIED_READY 也拒绝并释放未使用 owner。非真实权重；不将这些测试当作设备性能或真实推理证明。源码边界新增受保护准备方法仅允许对应 A4/证据类，禁止 CoreQA UI/worker/原准备类调用；CI 实际 marker 待验证。
- 保持 Room17/version97、main、P6 关闭、P7B NO-GO、原 Direct/Long 契约及所有历史隔离和独立授权条件。本轮没有安装真实权重、实际激活、推理、APK 交付或真机执行。后续 B5 应复用既有 AutoDiarizationPostProcessor 的 durable pending/alignment 流程并保证 ASR 与 speaker 的 owner 释放/重新准入，而不是新增一套任务库。

B4 实测 HEAD `d50585a1fd93f6576126b56023af2db8915751d0`：Android PR CI #3350 / 52217700056 / Fast PR Gate 161476081379 SUCCESS，实际日志 `COREQA_PRODUCT_FILE_CPU_BINDING pinnedPlan=true protectedReadySnapshot=true unconfirmedDenied=true actualWeights=false execution=false`、R8 compile-only/no publish/device，三个 APK gate SKIPPED。Quality #538 / 52217700017 SUCCESS；Production #1951 SKIPPED。Cloud #183 / 52217700066 报告 FAILURE，唯一 job 161476081244 cancelled，job logs API 返回 BlobNotFound；原因未确认，不能称 PASS，不追加手动云或设备执行，下一提交自动 CI 复核。

### B5：共享说话人分离及历史转写时间轴身份

- 原 DiarizationCoordinator 复用 B1 BoundFileTranscriptionInput，冻结 canonical asset ID、SHA、profile、generation 和 sample count，VAD/窗口 PCM open 重查；所有单人、无语音、完整 speaker run 三条提交路径都使用原 Room DiarizationRepository 的事务内 expectedLineage 校验。createBoundRun 与 persistCompletedRun 不新增表/版本；历史接口保留。普通生产路径亦收紧。窗口 PCM、分离引擎、embedding 引擎使用 nested Closeable ownership，任何构造/执行/关闭失败不当作成功结果，native close 仍不是可靠释放证明。
- 复用 AutoDiarizationPostProcessor 原 pending intent/重转写 REUSE_ONLY/对齐流程。自动 start 带原 completed transcription 身份，并在打开模型前匹配现有音频；兼容 run 与 alignment 统一匹配 recording/asset ID/SHA/profile/sample count（历史相同 hash 但不同 asset ID 不再自动复用，需要重新生成/对齐）。完成对齐仅清理匹配版本的 pending，准备新版本时移除旧 pending ID。保留原 UI、时间轴和播放同步契约，无第二套任务库。
- 对齐创建、终态转换及结果写入仍使用原 Room 事务，增加 recording ACTIVE、匹配 completed inputs、speaker/segment snapshot recheck，防止取消/删除后写错 span。历史同源 FAST/HQ 版本继续独立对齐；不强制历史数据重新识别。Room 与文件系统的非合作并发修改不在证明范围。现有 ordinary 自动链在 ASR 完成（普通租约释放）后触发，但 CoreQA actual protected CPU owner 到 diarization 的释放/再次准入尚未开放，不能把普通 close 或 fake lifecycle 作为证据。
- 新增 Room fixture 与原 coordinator fake-engine 回归，验证旧 generation、SHA变化、不同 canonical asset ID 拒绝及无部分 speaker/turn 持久化。CI marker 待验。保持 Room17/version97、main、P6 关闭、P7B NO-GO、无云 fallback、Direct/Long 冻结及所有历史授权边界。本轮没有真实权重、推理、APK 或真机授权。

B5 实测 HEAD `d2b587549ab85731707e83b57ea3d0965e1390c9`：Android PR CI #3351 / 52273432451 / Fast PR Gate 161655775495 SUCCESS，实际日志 `COREQA_SHARED_DIARIZATION_LINEAGE staleSourceDenied=true exactAssetAlignment=true independentVersions=true nativeExecution=false`、R8 compile-only/no publish/device，三个 APK gate SKIPPED。Quality #539 / 52273432549 SUCCESS；Cloud #184 / 52273432525 SUCCESS；Production #1952 SKIPPED。B4 Cloud #183 FAILURE 保留历史记录，原因未确认。

### C1：Gemma 4 E2B / LiteRT-LM 冻结总结运行时

- 复用唯一 AppLocalLlmRuntime、原 Stage172OfflineSummaryModelContract 与 OfflineSummaryLocalLlmPreset。在真实普通 Direct/Long 共用 generateLocal 回调中，增加生成前的 frozen model identity 校验（artifact、revision、SHA、LiteRT-LM runtime）和冻结 envelope 检查，保持原 AUTO 请求经 R4 safety 转 CPU 的行为，不改任何 prompt/schema/repair/long route。既有通用/诊断 GPU 与非结构化调用保持旧策略。模型路径解析及身份校验在已有 model-use lease 内完成；这是合作式租约，不是对非合作文件写入的证明。
- 提取同一个无路径 descriptor identity 投影给 managed runtime 与 pinned CoreQA review，Gemma 4 E2B exact revision/SHA 和 LiteRT-LM 0.18.0 仍由原冻结契约校验。新增 CoreQaProductSummaryRuntimePreparation 只由 A4 pinned CPU scope 构建，复用 Direct/FINAL 和 MAP/REDUCE 两类原始 schema、4k/1024 token、原 sampling 参数与 CPU-only containment。未建立第二套推理引擎、提示词或数据格式。
- reservePreparedSummaryRuntime 复核完整计划、精确 ready snapshot，复用 reserveProtectedProductCpuTask 的独占 owner、ModelStorage journal/SHA、ModelUseRegistry 和 OS lease；计划篡改或缺少权重拒绝，未尝试 scope 只做原取消释放。没有新实际推理调用方，CoreQaPolicy.allowsLocalLlmExecution 保持关闭；不暴露路径、prompt、运行句柄，不写 Room。Source refs 仍需 C2/C3 绑定真实现有 StructuredTranscriptInput 和持久化身份，当前只是冻结运行时/schema 准备，不称为 Direct/Long 业务验收。
- 新增 pinned metadata fixture 验证两类 schema 与原 preset 一致、tamper/missing weights fail closed，原运行时 JVM 测试验证错身份和参数拒绝；不读取真实权重、不调用 native。CI marker 待实际验证。R19 lexical gate 禁止 CoreQA/UI/worker 直接调用上述准备或普通 frozen generation；Room17/version97、P6、P7B NO-GO、main、历史 Poison 和独立授权条件不变。

#### C1 修正：冻结入口保持原样（C1-R1）

C1 HEAD `02e285c05f9d103d0d9f143306ca64e99d0f42e5` 实测：Android PR CI #3352 / 52322518298（Fast PR Gate 161820603533）FAILURE；Quality #540 / 52322518153（161820603007）FAILURE；Cloud #185 / 52322518205 SUCCESS；Production #1953 SKIPPED。两项失败发生在原 `ci/verify-stage17-offline-summary-boundary.sh`，编译之前；脚本要求原 `localLlmRuntime.generate(prompt = prompt, config = config)` 调用，C1 替换为另一入口违反冻结边界。未重跑旧 HEAD 或抹去失败。

- 恢复 OfflineSummaryCoordinator.kt 为 B5 原 blob `96610ab51feff77f7b7e67e048f9943009b6d8de`，并恢复 AppLocalLlmRuntime.generate 原方法体、model-use lease 顺序与错误分类。撤销 C1 普通 Direct/Long 生成前新增身份检查；不声称普通路径获得了额外推理前准入。AppLocalLlmRuntime 仅提取共享纯 metadata identity factory，原文件检查顺序和判定不变。
- CoreQA CPU 准备继续使用原冻结 preset、identity 和 R4 containment；新增 envelope 校验移至 CoreQaProductSummaryRuntimePreparation，review/pinned preparation-only，原安全门禁保持不变。禁止新 alternate generate 入口，含普通 coordinator/runtime。现有 exact-model 检查仅在 CoreQA preparation 验证，不代表真实运行授权。C2 必须在 C1-R1 CI 通过后进入。
- 未修改原 Stage 17.2/17.3 冻结 verifier、Direct/Long prompt/schema/repair、Room、历史 Poison、模型通道、CI APK 授权或 P6/P7B 门禁。没有实际权重、安装、激活、推理、APK 交接或真机操作。
- 原 Stage 17.2/17.3 冻结源码 verifier 已在受限本地通过（已从当前 GitHub HEAD 补齐检查所需源文件），Kotlin 编译、JUnit 和完整 CI 待新 HEAD 实测。

#### C1-R2：实时音频关闭竞争回归修复

C1-R1 HEAD `49db21a3db677003959badcd9e4a77120241b9a3` 实测：Android PR CI #3353 / 52393232015（Fast PR Gate 162062823682）FAILURE；原冻结源码检查已通过，Kotlin 编译进入 app JVM unit tests，907 tests / 1 failed，唯一失败 `RealtimeAudioRuntimeTest.stopWithoutAnyAudioDoesNotRemainDraining`（IllegalStateException at RealtimeCanonicalAudioPipeline.kt:95）。Quality Diagnostic #541 / 52393231914 SUCCESS；Cloud #186 / 52393231867 FAILURE（job 162062823568 cancelled、日志 BlobNotFound，原因未知）；Production #1954 SKIPPED，三项 APK gate SKIPPED。未将历史失败视为 PASS。

- 现有 RealtimeAudioRuntime 的 worker 由 scope.launch(workerDispatcher) 异步调度；关闭 owner 先关闭 ingress/pipeline 后 join worker。若无音频且 STOP/断连/关闭抢先，已关闭 pipeline 的迟到 run() 在第95行抛 IllegalStateException 并可取消 parent。修正为生命周期锁内已关闭未运行时直接退出，无 decoder 创建；close 与 run 进入阶段使用同一锁，保持单 consumer 重入拒绝。运行中解码、时间轴、顺序 join、release 及终态路径不改。
- 在原 RealtimeAudioRuntimeTest 增加可控 dispatcher 的确定性回归：启动/停止后保持 worker 未调度，关闭到 join，再运行已排队 worker；检查 CLOSED、owner 释放一次、decoder 创建/释放均为零、没有 active canonical session 或开放音频 gate。原失败测试及其他历史测试保留。新 JVM 测试等待 CI；受限主机无 Android 构建环境。
- C1 frozen summary / CPU preparation、模型通道、Room17、version97、main、P6、P7B NO-GO、历史 Poison、M4B 隔离及全部独立授权不变；无权重、安装、激活、推理、APK 交接或真机执行。C2 暂缓至有效完整 CI 通过。

C1-R2 实测 HEAD `f883237532d24f93c1eb56fd87a9254df422a0b6`：Android PR CI #3354 / 52419858228 / Fast PR Gate 162152752247 SUCCESS，实际日志 `COREQA_PRODUCT_SUMMARY_RUNTIME frozenPreset=true exactGemma=true cpuOnly=true missingModelDenied=true actualWeights=false execution=false`，R8 compile-only/no publish/device，三项 APK gate SKIPPED；Quality #542 / 52419858240 SUCCESS；Cloud #187 / 52419858185 SUCCESS；Production #1955 SKIPPED。#3353 和 #186 历史失败保留，#186 取消原因仍未知。

### C2：Direct Summary 源谱系及证据绑定

- 复用现有 OfflineSummaryCoordinator、StructuredTranscriptInputBuilder、OfflineSummaryPersistenceRepository、OfflineSummaryEvidenceMapper 和 v3 sourceLineageSnapshot；原 Direct/Long generateLocal 入口、AUTO/R4 containment、prompt/schema/budget/repair、Long durable MAP/REDUCE/FINAL 路径不变。
- Direct 分支在首次生成和至多一次结构修复之前，以已有 summary ID 和原已解析 input 作 Room 读事务校验：行状态、recording ID、transcription ID、revision、alignment、lineage JSON、ACTIVE recording、READY/VERIFIED canonical metadata ID/SHA/profile 和重新构建的完整 input（文本 digest、全部 units/证据锚点、sample count）。不重新选择 today's effective version；历史已选原 revision 可继续，只要原谱系仍可重建。新对齐替换导致快照不一致时拒绝。取消仍沿原流程传播。
- Direct finalization 同一 Room 事务复验上述条件并比较 mapper 生成的每条证据草稿（不仅 ref，还包括 source ID/kind/起止样本/speaker/assignment），之后调用原 complete 事务；拒绝时无部分 evidence/result，原 coordinator 安全失败路径。Long FINAL 仍使用原 complete；没有新表/迁移、第二套引擎或云回退。
- 新增两个真实 Room fixture（合法原始版本、伪造 evidence 坐标/原文本、音频 SHA 变化不落库）和 coordinator fake-boundary 源变化禁止第二次生成回归；Long routing fake 对 Direct 检查 fail closed。原冻结脚本及 R19 本地检查通过，新 JVM/Robolectric 覆盖等待 CI。Room 元数据检查不是实际音频字节重哈希，也不能证明非合作文件写入；未启用 CoreQA native product adapter，C1 准备层依然只有 pinned metadata CPU 计划，后续仍需把该准备层与具体运行任务安全绑定，不称为正式推理验收。
- Room17/version97、main、P6 关闭、P7B NO-GO、历史 Poison、M4B/生产隔离及全部独立授权不变。没有实际权重、安装、激活、推理、APK 交接或真机执行。

C2 实测 HEAD `d5251c2ebabbeba85b8d6c6d54947f36a694dc5b`：Android PR CI #3355 / 52470025296 / Fast PR Gate 162319172405 SUCCESS，实际日志 `CQ6_DIRECT_SOURCE_BINDING roomSnapshot=true exactEvidence=true changedSourceDenied=true nativeExecution=false`、R8 compile-only/no publish/device，三个 APK gate SKIPPED；Quality #543 / 52470025254 SUCCESS；Cloud #188 / 52470025899 SUCCESS；Production #1956 SKIPPED。

### C3：Long Transcript Intelligence 产品来源绑定

- 提取 C2 已有 Room-only exact source 校验为 database 内部共享函数；Direct 的状态/错误/事务约束保持原样。Long 真实 Room state store 在 task 创建和显式 Resume 的同一事务中核验 ACTIVE recording、canonical ID/SHA/profile metadata 与精确原转写 revision/alignment/units。继续使用原 v3 lineage、长文任务/节点表、冻结 model/prompt/planner/pipeline/schema 版本；既有低层 persistence 方法保留用于历史契约回归，实际 Room state store 仅走 bound 入口。
- MAP/REDUCE/FINAL 串行节点各次原始生成及至多一次修复前复核 active task、running node 归属、冻结模型/谱系、完整原始输入；MAP/REDUCE checkpoint 提交同一 Room 事务内再次复验后走原 codec/validated checkpoint 持久化，不修改原分层、锚点保留、reduce recovery、prompt、repair 或推理入口。已验证节点不重跑，source drift 不重置历史 checkpoint。
- FINAL 与原 `directPersistence.complete(summaryId, result, evidence)` 共用原结果表：同一 Room transaction 校验 task/原谱系及 mapper 的全部证据坐标，再提交并确认 exact summary COMPLETED；原后置 cleanup 及 warning/reconcile 契约保留。无第二套引擎、任务库或云 fallback。
- 扩展原 Long Room compatibility 回归为真实 DB source fixture，验证 bound MAP checkpoint/最终结果与 current/candidate surface，源 SHA 变化拒绝 checkpoint/final/resume 且不修改 resume snapshot；原 runner fake 测试检验首次 MAP 输出不合法且来源变化时不得调用第二次生成。原冻结 verifier 与 R19 本地通过，新增 JVM/Robolectric 等待新 CI。每节点重建原完整快照会增加长录音 Room 读取成本，需 D 真机性能评估；合作式 Room 校验不是音频文件实际重哈希，也非 native runtime close 证明。CoreQA 准备层尚未连接真实推理。
- Room17/version97、main、P6 关闭、P7B NO-GO、历史 Poison、M4B/生产隔离及独立授权不变。无权重获取、安装、激活、推理、APK 交接或真机执行。

C3 实测 HEAD `17bda826b92a1c2113b3605c3895e54c66001096`：Android PR CI #3356 / 52497403092 / Fast PR Gate 162410386620 SUCCESS，实际日志 `CQ6_LONG_SOURCE_BINDING boundNodes=true exactFinalEvidence=true changedSourceDenied=true resumeIdentity=true nativeExecution=false`，三个 APK gate SKIPPED；Cloud #189 / 52497403153 SUCCESS；Production #1957 SKIPPED。Quality #544 / 52497403120 / 162410386176 FAILURE：临时诊断注入仍依赖旧的 Long runner 参数签名，未进入编译，保留失败记录。

### C4：总结终态与取消竞争修正

- 真实 Direct coordinator 在既有 evidence mapper 后进入最终事务前检查取消；原 complete 调用在同 dispatcher 的 NonCancellable 区间完成，并在区间内记录 durable completion，避免事务成功后取消导致 UI 错误显示 CANCELLED。Long FINAL 原 NonCancellable 完成事务前补充取消检查；不改变生成、修复、来源校验、证据格式、恢复契约及原 owner release 路径。已经进入提交边界的结果不因后续取消回滚；后处理失败保留原 COMPLETED warning。
- 增加确定性 fake persistence 回归：模拟 durable complete 已写结果且返回尚未结束时取消，验证无 CANCELLED/FAILED 覆盖、证据保留、owner 在事务返回前仍被占用、终态完成后释放。CI XML marker 待验证；不代表真实 native release 或 Room 设备运行。
- 同步两份既有临时 Stage 17.3 质量/失败诊断脚本的精确注入锚点，保留 C3 bound MAP/REDUCE/FINAL、checkpoint、final source 参数及 C4 cancellation boundary。在隔离副本顺序运行两份注入脚本成功；未提交诊断注入后的 Kotlin 文件，未生成诊断 APK、未执行推理。#544 的新 HEAD 复核待 CI。
- 保持 Room17/version97、main、P6 关闭、P7B NO-GO、历史 Poison、M4B/生产隔离及所有独立授权条件。无真实权重、安装、激活、推理、APK 交接或真机执行。C5 仍需核对实际产品入口及闭锁，不能将准备计划等同于已实现实际产品推理。

C4 实测 HEAD `1e09d90c023d906182877f455c53d4fe656428eb`：Android PR CI #3357 / 52759739790 / Fast PR Gate 163297158187 SUCCESS，实际日志 `CQ6_SUMMARY_TERMINAL_COMMIT committedResultPreserved=true ownerHeldThroughCommit=true nativeExecution=false`、`CQ6_LONG_SOURCE_BINDING boundNodes=true exactFinalEvidence=true changedSourceDenied=true resumeIdentity=true nativeExecution=false`、R19 lexical 与 R8 compile-only/no publish/device 均输出。Quality #545 / 52759739776 / 163297157530 SUCCESS（临时诊断注入和 releaseQa compile 均通过）。Production #1958 及三个 handoff gate SKIPPED。Cloud #190 / 52759739796 SUCCESS（独立旧隔离 Lab observation，非 CoreQA 设备或 native 执行证据）。

### C5：CoreQA 已有结果产品入口（受限代码准备）

- 原 CoreQA 独立录音详情仅能播放，正式生产详情依赖完整 AppContainer、运行时、后台任务以及问答，不能直接复用整页。此次不移动、解除或弱化 R19 owner/permission lexical tripwire 或 CoreQaPolicy，原导入、播放、目录和 scoped manifest 不变。
- 在原 Stage12CContentRepository 添加只读 Room 事务：ACTIVE recording、当前有效转写/当前修订及当前有效总结/当前修订、原证据关系同一事务读取；只返回属于目标录音的 COMPLETED rows，不采纳候选、不更新版本、不修改索引、不恢复任务；跨录音总结来源拒绝。沿用既有 Room17 schema, 不建第二套存储。
- CoreQA 录音详情接通显式「查看已有内容」入口；仅前台目标录音加载，切换录音/退出前台释放显示状态；阅读段落按 30 段增量显示；已知 16 kHz canonical 时间轴显示时间标签并标注不精确锚点；原结果复用原 displayText，人工修订复用 AiSummaryRevisionCodec，不读取失败修订后偷偷回退，来源转写版本不同有提示。摘要证据仅显示原关联数，尚无可靠保护 scope 证据跳转或执行入口，未接实际模型、转写、说话人分离或总结运行时。既有 CoreQA 64 MiB WAV 限制不变。
- 扩展真实 Room Stage12CContentRepositoryTest：指定旧 current 而非最新候选，验证人工修订及转写锚点、原 summary source id、inactive/missing 禁止，CI XML marker 待实测。本地已对变更的 CoreQA Kotlin 源运行原 R19 禁止符号子集检查成功；非完整源码门禁、Kotlin 编译或真机验证。
- C4 完整 CI 已通过；C5 本提交需进行精确新 HEAD 的实际分支回归。D 必须明确列出实际模型导入/安装/确认/激活、受保护 native CPU adapter 及可靠释放、实机 UI/性能/数据隔离、APK 交接与设备授权仍未完成；不能将只读结果入口称为 CQ6 产品完成。

C5 实测 HEAD `b0756636756f6d78693316023c923130e71cc0af`：Android PR CI #3358 / 52763651250 / Fast PR Gate 163310459766 SUCCESS，实际日志 `CQ6_CURRENT_CONTENT_READ selectedVersions=true exactRevision=true inactiveDenied=true nativeExecution=false`、C4 marker、R19 lexical 与 R8 compile-only/no-publish/device。Quality #546 / 52763651146 SUCCESS；Cloud #191 / 52763651176 SUCCESS；Production #1959 与三个 handoff gates SKIPPED。非真机或实际推理证据。

### C5-A：正式 Gemma 未确认安装入口的闭锁接线候选

- C5 精确 CI 已通过；此提交须重新接受新 HEAD 的完整 CI，不是实际安装审批。
- 复用唯一 CoreQaForegroundModelImport 及其既有前台 ownership/job/取消机制，新增显式 install 命令与 INSTALLING / INSTALLED_UNCONFIRMED / INSTALL_REVIEW_REQUIRED 展示。仅 staged/untrusted 候选可以发起，事务内部仍重新完整校验 SHA、持有原 storage/OS lease、保留源；安装事务若返回 durable UNCONFIRMED，即使随后取消，也不误标为未安装。未返回成功、存在 journal/model roots 时保持待复核，拒绝清除/自动重试，并保持原底层 strict check。无第二套安装管理器。
- 现有 CoreQaAndroidModelImportBackend 接上原 CoreQaProductInstallTransaction 的 Gemma-only data path，根固定现有 application.noBackupFilesDir，调用前独立 CoreQaPolicy.allowsProductModelInstallation hard-deny（exact package && false），前台 coordinator 再次检查，UI 本构建不展示实际安装入口。未来真实授权需要独立审查新的 build/操作范围，不能用 UI 点击、fixture、偏好或 debug intent 改变此锁。未接语音导入/确认/激活/CPU native；不产生实际安装。
- R19 词法 tripwire 仅允许上述一处 exact checked method body，对任意其他引用、额外调用、policy 改为 true、guard 删除保持拒绝；原 CPU、ASR、LLM、确认、激活、权限、QA/M4B/P7B 约束未改。新增原前台 owner 测试验证真实 gate 拒绝与现有 install-state 数据保留；CI marker 待实测。当前执行环境中断，未运行本地 Kotlin 或完整 Python gate，候选尚未推送开发分支。
- 不应将编译接线当作实际安装/READY。真实权重、安装、激活、推理、APK、真机仍独立授权。下一步在当前闭锁下审核完整 speech multi-model owner、实际 native validation/release 证据与统一 CPU scope。

### C5-B：正式语音模型本地包接线（独立闭锁候选）

- ASR/VAD/标点/说话人等 pinned catalog 的可导入来源（MANAGED_DOWNLOAD / BUILTIN_WITH_OVERRIDE）使用同一个前台本地文件选择器、绑定模型 ID、显式确认和取消；未授权构建不显示实际导入/复核/安装操作。
- 独立 speech import hard-deny 与既有 actual install hard-deny 分别检查；来源只允许受控 local document provider、单次 read-only regular file、精确 pinned length。既有 transaction 负责 SHA-256、空间、临时包、原子提交、journal 和 ModelStorage，保留原始包、不自动重试；本次没有新建模型库或引擎。
- 复用同一 foreground owner/active job/admission/release/cancel，语音暂存/重新校验/安装使用独立状态与目标 ID，重启后需显式复核完整包；只有本次 verified 或显式重新校验 NO_INTENT 才能提出未确认安装。UNCONFIRMED 返回不等于 READY。无激活、native validation、推理或实际权重读取。
- R19 仅精确允许三个 guarded speech adapter 方法；增加 denied-entry fixture 测试与 CI XML marker，尚未运行。此受限主机无本地 Kotlin/Python 完整门禁；本提交候选需精确 CI 验证。C5-A CI 尚未全部完成时不得更新分支。
- 后续需要独立批准真实 speech 包读取、安装范围、受保护 CPU validation/release 设计及每项实际操作；不能将任意模型 ID、文件选择器、fixture 或安装完成当作设备准入。Room17/version97、P6 关闭、P7B NO-GO、历史 Poison 与生产/M4B 隔离保留。

### C5-C：已有结果的安全证据回听（候选）

- 复用原 Room17 当前总结查询和原 foreground playback owner，显式点击时重验当前 summary ID、ACTIVE recording、COMPLETED 原 source transcription、原 TRANSCRIPT_SEGMENT ID/精确区间和 canonical profile、asset ID、SHA-256 元数据、完整性/格式状态。已加载播放器还必须匹配相同 canonical asset ID、总 sample 数及可定位状态。
- 不自动准备文件、创建播放器或开始播放；当前选择/前台变化或目标不符时拒绝 seek。展示的是原始总结证据，不冒充人工修订证据；SPEAKER_SPAN 暂不支持定位。依赖现有 RoomAudioSourceResolver 加载时文件 SHA；不是点击时重新对音频 bytes 取哈希。
- 新增现有真实 Room fixture 和 foreground controller 测试以及 XML marker；候选等待 C5-B 完整 CI 后再推进。尚未执行 Kotlin/CI/设备验证。无模型执行/权重/安装/激活、APK 交付或设备操作；不改原 Direct/Long evidence mapper 或冻结契约。

C5-A 实测 HEAD `5aee2147b43c1b161d4f48855acf77b40e64e963`：Android PR CI #3359 / 52767125157 / Fast PR Gate 163322240361 SUCCESS，实际 `CQ6_PRODUCT_INSTALL_ENTRY compiledGuardedAdapter=true realInstallDenied=true installStatePreserved=true nativeExecution=false`；Quality #547 / 52767125210 SUCCESS；Cloud #192 / 52767125130 SUCCESS；Production #1960 与三个 handoff gates SKIPPED。Quality 历史自动诊断 APK artifact 存在，Fast 不保留 artifact；未下载、交付、安装或执行诊断产物。C5-B 已推广到分支，独立 CI 待完成。详见 D 准入草案第 8 节。

C5-C 同候选延伸：当前原始转写段落的时间标签也可显式定位，当前转写 selection 必须 exact、未应用人工修订、原 segment ID/区间必须匹配；与 summary evidence 共用 canonical asset/sha/profile 检查和原 foreground playback owner。拒绝失效版本、人工修订、未加载/不匹配音频，不创建或自动播放。证据坐标显示为待复核，只有点击的读事务和实际播放器条件满足才 seek。此增量与 C5-C 一并验收而非新增重复 CI 阶段；实际编译、QA、设备结果尚无。

C5-B 精确实测 HEAD `7c1288f8490098cc7140701b3ac22f4c109ef80c`：Android PR CI #3360 / 52772051497 / Fast PR Gate 163339054756 SUCCESS；实际 stdout `CQ6_SPEECH_PRODUCT_ENTRY realSpeechReadDenied=true realInstallDenied=true nativeExecution=false`、R19 lexical、R8 compile/manifest only。Quality #548 / 52772051545 SUCCESS；Cloud #193 / 52772051583 首次 job 163339055488 CANCELLED、无 steps/log，单任务重试 163356401417 SUCCESS；Production #1961 与三个交付 gates SKIPPED。不将历史诊断产物或 Cloud 观察当作 CoreQA 真机验收。

C5-C 已于 2026-12-31 推广至 exact HEAD `0250a4658490cfdd59a933a52e299e3040f236b5`（#3361/549/194 待完整 CI）。进一步源码审查发现 evidence seek 的最终 recordingActive 检查可挂起，latestSeek 必须在该挂起之后再次比较。增量修正只调换这一检查顺序，并在已有 foreground playback 回归中覆盖两次快速定位，旧命令不得抢先 seek，不改变已有播放器、Room schema、冻结 timeline/Direct/Long 或真实运行授权。等待精确新 HEAD CI，不宣称已测试。

C5-C 隐私审查的源码增量：之前 speech 本地包读取和实际安装保持硬闭锁，但旧 Gemma 隔离暂存入口仅受未交付 APK 与 user-confirm 操作约束。为使当前产品变体在合法 QA APK 交付或未来流程审查时仍 fail closed，新增独立 Gemma 实际读取/隔离暂存和清除 hard-deny；实际 source.open 在 provider metadata 查询前检查，原 Android backend 的 stage/discard 在调用 existing quarantine 前检查；UI picker/result/confirm/discard 只在相应新 gate 为真时开放。保留原 quarantine/foreground owner/历史 fixture、既有 Gemma SHA/size、speech/安装独立 gate、Room17 与原 storage 事务，不恢复/删除真实数据。源 tripwire 检查 exact guarded adapter 及唯一 provider/writer 调用，追加 policy 和 XML marker。候选尚未测试；拟与 C5-C latest-wins 修正同一精确 CI，不新增其他工作流。


C5-C 精确实测 HEAD `0250a4658490cfdd59a933a52e299e3040f236b5`：Android PR CI #3361 / 52861817720 / Fast PR Gate 163644999424 SUCCESS；实际 stdout `CQ6_CURRENT_EVIDENCE_SEEK exactSegment=true exactTranscript=true revisionDenied=true exactLoadedAsset=true staleSelectionDenied=true autoPlay=false nativeInference=false`、`COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`、`CQ6_SPEECH_PRODUCT_ENTRY realSpeechReadDenied=true realInstallDenied=true nativeExecution=false` 与 R19 lexical。Quality #549 / 52861817712 SUCCESS；Cloud #194 / 52861817755 / 163644999102 SUCCESS；Production #1962 与三个 handoff gates SKIPPED。无真实模型/设备执行或产品 APK 交付；C5-C latest-wins 修正、Gemma 独立实际读取/清除闭锁与 D 隐私/技术审计联合候选须重新接受精确新 HEAD 完整 CI，不把旧 evidence marker 当作新修正测试。

联合候选精确 HEAD `19e81036b05c0f1d485c221ed6dbffe3f2f3153a`：Quality #550 / 52864331715 SUCCESS，Cloud #195 / 52864331695 SUCCESS；Android #3362 / 52864331707 / Fast PR Gate 163653559917 CANCELLED，日志确认主源码与测试 Kotlin 编译已完成、2026-12-30 23:52:45 UTC 进入 :app:testDebugUnitTest、2026-12-31 00:13:52 UTC 被取消（约 21 分钟），无具体失败用例或新 marker；后续编译/证据 gate SKIPPED，Production #1963 和三个 APK handoff gates SKIPPED。原因未证实，不把取消记 PASS。为避免最新 evidence seek 回归本身无界等待，测试候选增加 10s coroutine watchdog、ready asset/paused 断言、提前完成显式失败、finally 释放 rendezvous 与取消 owner scope；仍要求 only latest seek、no additional play、无 reject。产品源码和 workflow 不改，不跳过测试，不放开真实操作；等待新 HEAD 完整 CI。当前本地主机无 Android/Gradle 工具链，未声称本地测试通过。

## 集中式产品开发批次（2026-12-31，开发候选检查点）

联合修正精确实测 HEAD `0683835ef2b11076797d59f6bbe7409c31fe07d5`：Android PR CI #3363 / 52949438402 / Fast PR Gate 163935109956 SUCCESS，实际 stdout `CQ6_CURRENT_EVIDENCE_SEEK exactSegment=true exactTranscript=true revisionDenied=true exactLoadedAsset=true staleSelectionDenied=true latestSeekAfterSuspension=true autoPlay=false nativeInference=false`、`CQ6_GEMMA_QUARANTINE_GATE realReadDenied=true realDiscardDenied=true realInstallDenied=true nativeExecution=false`、`CQ6_SPEECH_PRODUCT_ENTRY realSpeechReadDenied=true realInstallDenied=true nativeExecution=false`、R19 lexical 与 `COREQA_LOCK_R8 compile_and_manifest_only=true publish=false deviceExecution=false`。Quality #551 / 52949438469 SUCCESS；Cloud #196 / 52949438369 / 163935109891 SUCCESS；Production #1964、三个 APK handoff gates SKIPPED。仅受限代码/编译/观察，不是正式模型或设备验收。

2026-12-31 用户明确批准 CQ6 集中式产品开发加速方案及 T-A 正式 CPU 模型验证技术方案的受限代码实施；仍逐项独立批准权重、读取/安装、实际验证、确认/激活、推理、APK交付和真机。四批集中（核心运行时、产品内容、综合QA、收口），同批完成代码审核后提交正式开发分支，保持 fast CI、历史安全门禁，任何 Quality/Cloud 策略调整须先审查。本候选仅为同批开发中间检查点，未推广分支、未运行该候选 CI，不可称批次完成。

当前工作候选：T-A 在原 protected storage/readback 捕获精确 journal records 及唯一 attempt identity；新增 Android remote Binder death listener，仍无 service bind/start/kill、可信 handshake、result/release 消费、确认授权或 manifest 放行。Android 官方 IBinder.linkToDeath / ServiceConnection 接口说明支持区分 Binder death 与服务断开；单个 callback 不能自证同一次任务释放。尚需既有 service 的 scoped handshake、防自动重连和重用、完整 CPU validator/bundle adapter、可信 terminal/release 的实机证据；executionAllowed/fixtureWriteScope/actual policy 仍 false。C-UI 候选复用现有 Room 查询和 setCurrent/reindex，限定同录音 ACTIVE/COMPLETED、双 effective refs CAS、分段分页、原 owner 串行化证据 seek 与显式版本切换；不自动播放或重新推理、不删除、不新建数据库。新增 Room 与 foreground regression；本地主机只确认 Python 源门禁语法及两条 SQLite 分页 SQL 行为，未编译 Kotlin/Android，待同批完整 review/CI。编辑、导出、全文搜索仍待后续同批整合。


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
