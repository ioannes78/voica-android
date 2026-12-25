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

状态：首批 A1/A2 产品入口代码；等待精确新 HEAD CI。此文件不是产品退出签署、真实验证或 APK handoff。
