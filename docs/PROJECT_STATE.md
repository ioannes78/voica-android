# 项目状态与接管检查点

更新：2027-01-01（Asia/Shanghai）。本文件为简短导航/恢复记录，不是新的验收签核；每次接管先核验 GitHub 实际 HEAD/PR/CI。本检查点提交可由 `git log -1 -- docs/PROJECT_STATE.md` 定位，避免在文件中自引用 SHA。

## 当前阶段

- 仓库 `ioannes78/voica-android`；开发 `stage17-fully-offline-intelligence`；main 核验基线 `28ec9a837c5b0debac8e6d32ab99e0cf8d80be12`；PR [#37](https://github.com/ioannes78/voica-android/pull/37) Open / Draft / Unmerged。
- 当前工作包：CQ6 正式产品集成 QA1，首个 Small Bilingual Zipformer 本地导入与未确认安装候选。Stage 17.3 正式真机/Freeze 尚未完成；17.4 受限实现可先行，P6、P7B 仍 NO-GO；M4B 延期、Poison 保留。Room17、正常 CoreQA v97、CPU-only。用户已批准 CQ6 A–E 集中开发；当前 QA1 范围已经授权继续，仍受原来逐项准入、确切身份及先决条件限制；不自动扩大到其他权重或激活/推理。
- 本次工程规则提交仅修改接管/文档及可选本地辅助脚本，不合并功能候选或触发额外 CI。该提交本身无新 Android 验收。

## 精确已验证功能基线与保留候选

| 项目 | 证据 |
|---|---|
| 已验证开发源码基点 | `bcbdf6d80d8af7bc3f280ff9d88512417dd4f4cb` |
| Android PR CI | [#3368 SUCCESS](https://github.com/ioannes78/voica-android/actions/runs/53010480303) |
| Quality Diagnostic | [#556 SUCCESS](https://github.com/ioannes78/voica-android/actions/runs/53010480280) |
| Cloud Observation | [#201 SUCCESS](https://github.com/ioannes78/voica-android/actions/runs/53010480264) |
| Production Gate | #1969 SKIPPED，不是 PASS |
| 已创建但未推进开发分支的 QA1 功能候选 | [b7b089730c9e66ea910845da3801b294697358ac](https://github.com/ioannes78/voica-android/commit/b7b089730c9e66ea910845da3801b294697358ac)，父提交是上述源码基点；14 个文件，29 项本地源码边界测试此前通过（相关源码子集，不是完整 CI）。专用 v98 尚未编译验证/交付，未执行设备测试。 |

首个真实 ZIP 已下载并独立核验：`zipformer-small-bilingual-2023-02-16-voica-r1.zip`，52,405,607 bytes，SHA256 `8e75023f9929d7a5866c8b988f6a99be22ca450580cdf41aa1b6964450cb30e9`，私有文件库保留（不进 Git，不重复下载）；未实际安装、激活、推理。来源、限制见 [QA1 build preparation](STAGE_17_4_COREQA_QA1_BUILD_PREPARATION.md)。

## 下一完整工作包（无需重复立项）
1. 核验当前 HEAD 和上表事实。前一轮 Cloud #201 已确认 SUCCESS；本次规则提交之后原 QA1 候选仍以旧源码基点为父提交。检查 intervening diff 确实仅工程规则；将候选精确 14 文件变更接续到开发分支最新 HEAD（不得覆盖规则提交；若冲突先解决或报告），验证无额外功能变更。
2. 新的功能提交正常触发完整既有 CI，核验 QA1 具名测试和具体 artifact 检查；不把规则提交跳过或旧 CI PASS 当作新功能 PASS。
3. 通过后按专用 QA1 gate 生成 v98（同 .coreqa 独立包、QA signer、arm64，首个模型未确认安装限定），精确核验 APK/签名/权限/隔离，按已授权范围交付及独立设备测试。现有 .coreqa 状态、历史 QA 数据及源保留未知即停；不清数据、自动重试或激活；后续 CPU 验证必须有可信资源/owner/release 证据。
4. Stage 17.3 核心真机/Freeze 完成前不进入正式 Stage 17.4 验收，P7B 检索仍需独立质量门槛。本阶段不重复合成主机微轮次。

按任务读取：[CQ6 R20 gate report](STAGE_17_4_COREQA_CQ6_R20_GATE_REPORT.md)、[CQ6 progress](STAGE_17_4_COREQA_CQ6_PROGRESS.md)、[Stage 17 roadmap](ROADMAP_STAGE_17_FULLY_OFFLINE_INTELLIGENCE.md)、[依赖修订](STAGE_17_4_DEPENDENCY_REVISION.md)、[P7B acceptance](STAGE_17_4_P7B2R6_COMPREHENSIVE_ACCEPTANCE.md)。候选的专用说明位于候选 SHA 的 docs/STAGE_17_4_COREQA_QA1_INSTALL_CANDIDATE.md。
