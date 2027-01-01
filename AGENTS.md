# 闻知 WENZHI / Voica Android — 项目级开发规则

## 1. 接管入口与权威顺序
- GitHub `ioannes78/voica-android` 是唯一实现事实来源；先读取 [当前状态与下一任务](docs/PROJECT_STATE.md)，核验实际分支 HEAD、PR/CI 和本任务相关代码，不能使用旧聊天 SHA 代替。
- [AI 开发额度优化及高效工程执行规范 V1.0](docs/ENGINEERING_EFFICIENCY_V1.md) 为长期强制规则，适用于所有新会话、Agent 和其他 AI。无需重复批准已授权工作。
- 现行批准的需求、冻结契约、阶段依赖和安全授权优先。原 641 行规则原样保存在 [历史规则与冻结事实](docs/AGENTS_LEGACY_STAGE16A1.md)，其中未被后续明确批准修订的强制要求仍有效；按受影响模块读取相应章节，不必每次通读。历史“当前/下一阶段”与旧云路线不代表现状。
- Stage 17 主路线：[完全离线修订](docs/ROADMAP_STAGE_16_PLUS_FULLY_OFFLINE_AMENDMENT.md)、[Stage 17](docs/ROADMAP_STAGE_17_FULLY_OFFLINE_INTELLIGENCE.md)、[17.4 依赖修订](docs/STAGE_17_4_DEPENDENCY_REVISION.md)；Stage 18 仍按其独立批准门禁。

## 2. 不可降级的项目红线
- 完全离线；无云 AI fallback、无匿名上传；复用现有 ModelStorage、Room、运行时与 canonical timeline，不建立第二套存储、DB、推理 owner。用户编辑、证据坐标、原始资产与历史数据保护继续有效。
- 保留 Direct/Long 冻结契约、历史 QA/生产/M4B 隔离、历史 Poison、P6/P7B 独立门禁。CoreQA 仅授权 CPU 路径；实际权重、安装、激活、推理、APK 交付、设备执行等严格遵循已批准的具体范围和先决条件，不推定跨范围。
- 不继承、复制、迁移、cherry-pick 或机械改写 `ioannes78/voice-card-android` 的实现；独立架构、协议、测试与资源。
- Kotlin 标识使用英文；产品默认、文档、用户可见状态采用简体中文。协议/传输/音频/数据库/AI/UI 职责分离；stale callback、取消、原始文件保留和破坏性操作确认规则不削弱。
- 新 Stage 仍需核验、需求确认、开发规划确认；工作包内已批准工作无需重复规划。阶段结束仍执行规定的完整测试、真机验收和 Freeze/Handoff；CI 或 host PASS 不等于真机 PASS。不得未经授权合并、修改 main、重置数据或模型通道。

## 3. 低额度执行（默认）
1. 只读取增量任务所需源码/文档与依赖；先看 diff、状态和有效证据，禁止无意义全仓扫描。复用无相关变化的验证，明确证据适用范围。
2. 合并工作包、命令和验证，优先现有 `ci/` 脚本及受影响模块测试；关键安全、集成及正式验收保留完整门禁。使用 `python3 tools/dev_workpack.py status` 恢复本地环境；用其 `run` 包装已授权的脚本、构建、测试，默认只输出摘要，本地留日志。
3. 明确超时；同类错误最多两次尝试，记录阻塞、处理独立任务；不自动重试安装/推理/破坏性操作。失败时才定向读取必要日志。并行 Agent 仅在独立收益明显时使用，避免重复扫描。
4. 工作包结束更新 `docs/PROJECT_STATE.md`（准确 HEAD/证据/未完成/下一步/授权边界），提交可恢复检查点；沿用既有阶段文档，不重写冻结证据。临时文件和完整日志不提交；只在需要的 QA 节点生成 APK。
5. 不启用新的付费 API、CI、credits 或收费服务。纯文档/不参与运行与 CI 的辅助规则提交如确定无需门禁且用户要求避免 CI，可按详细规范使用 `[skip ci]`；禁止用其跳过代码、安全/正式验收门禁，不把跳过当 PASS。

新会话顺序：本文件 → PROJECT_STATE → 当前任务引用的冻结/门禁文档与精确变更 → 执行。工作包检查点是接管入口，不取代真实 GitHub 状态。
