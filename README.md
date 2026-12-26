# BlockPivot（方寸枢）

Minecraft 服务器管理与商业化平台。当前进度：阶段 1 契约完成；阶段 2 daemon 与阶段 3 Bridge 协议为**未经构建/测试验证的原型切片**；阶段 4–6 为原型切片（JDBC 均未连接真实 PostgreSQL，无真实 HTTP/TLS 连接器）；阶段 7 仅静态原创控制台壳；阶段 8–9 仅部署与发布准备文档。不可用于公网或敏感生产。

- 阶段 1 契约：[`docs/phase-1-contracts.md`](docs/phase-1-contracts.md)
- 阶段 2 daemon：[`docs/phase-2-daemon.md`](docs/phase-2-daemon.md)
- 阶段 3 Bridge：[`docs/phase-3-bridge.md`](docs/phase-3-bridge.md)
- 阶段 4 平台：[`docs/phase-4-platform.md`](docs/phase-4-platform.md)
- 阶段 5 商业：[`docs/phase-5-commercial.md`](docs/phase-5-commercial.md)
- 阶段 6 连接：[`docs/phase-6-connection.md`](docs/phase-6-connection.md)
- 阶段 7 UI：[`docs/phase-7-ui.md`](docs/phase-7-ui.md)
- 阶段 8 部署草案：[`deploy/README.md`](deploy/README.md)
- Linux 部署指南：[`deploy/linux-deploy.md`](deploy/linux-deploy.md)
- 阶段 9 发布准备：[`docs/phase-9-release.md`](docs/phase-9-release.md)
- 阶段 10 契约（规格，均未实现）：[档位与权限](docs/phase-10-tiers-permissions.md) · [文件与区块](docs/phase-10-files-chunks.md) · [模组/内存/FRP](docs/phase-10-mods-frp.md) · [上传与备份](docs/phase-10-upload-backup.md) · [QQ 生态与多用户](docs/phase-10-qq-ecosystem.md) · [OneBot v11 适配层](docs/phase-10-ob11-adapter.md)
- 站点（纯 PHP + MySQL，原创）：[`www/README.md`](www/README.md) — 介绍页、注册登录、购买、卡密兑换
- 智能体交接包：[`docs/agent-handoff.md`](docs/agent-handoff.md)
- 九阶段进度路线：[`docs/implementation-roadmap.md`](docs/implementation-roadmap.md)
- 验证记录：[`docs/verification-log.md`](docs/verification-log.md)
- 测试策略（不构建模式）：[`docs/testing-strategy.md`](docs/testing-strategy.md)
- 第三方依赖登记：[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)

**重要安全说明：** 曾在会话中粘贴 GitHub PAT 明文。请立即在 GitHub 撤销并轮换该凭据。该 token 未写入本目录；本项目不执行 GitHub 登录、建仓或上传。任何提交前请检查凭据与日志。

原创性要求：不复制或改编任何第三方代码，不复制/仿照第三方 UI、视觉资产、文案或独特交互；所有自研表达独立设计，第三方依赖/素材只按明确许可证使用并登记。
