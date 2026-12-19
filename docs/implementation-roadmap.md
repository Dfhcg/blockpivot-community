# BlockPivot 九阶段实现路线与进度

用户要求继续实现直至完成。按阶段推进并持续验证；阶段状态不得只凭代码存在而标为完成。实测证据见 [`verification-log.md`](verification-log.md)。

| 阶段 | 范围 | 状态（2026-12-15） | 验收条件 |
|---|---|---|---|
| 1 | 产品、安全、数据/API、daemon/bridge、卡密、离线、签名/缓存契约 | **契约完成** | 九项契约、原创性边界完整 |
| 2 | daemon API、安全、生命周期、指标/控制台/事件 | **原型切片；无构建/测试证据；新增 `InstancePersistence` 元数据快照（未接入 Registry）** | JDK 21 构建+全测试；auth/限流/TLS/审批集成；持久化/WS/审计 |
| 3 | Bridge 协议、Paper/Fabric/Forge/NeoForge 适配 | **协议核心原型；无构建/测试证据；无 loader 适配模块** | 协议 bounds/重放测试；daemon 凭据边界；至少一个官方 API adapter 验证 |
| 4 | 平台后端、身份、DB migrations、签名/nonce/RBAC | **原型核心+RBAC/API boundary/tier projection/session/approval tokens+响应签名+nonce 编排/JDBC reservation+卡密签发/核验接口切片+最小平台 HTTP 边界；未执行迁移/测试/端口联调；无 DB 业务集成** | PostgreSQL 集成、签名防重放/轮换、RBAC/审计测试 |
| 5 | 卡密、订阅、订单占位商业权威 | **纯逻辑：订阅状态机、订单占位；兑换事务协调器 + JDBC redemption SQL 路径原型（mock DataSource 探针）；真实 DB/幂等重放/审计/并发语义未验证** | 高熵/索引、并发兑换/幂等/事务回滚；无真实支付 |
| 6 | 站点连接器、投影、AES-GCM 缓存和离线降级 | **切片：`SubscriptionProjection`、`ProjectionSignature`、`OfflineDegradation`、`ProjectionCache`、`ProjectionCacheFile`（原子替换+篡改检测）、`SiteHeartbeatClient`（真实 HMAC 验签，无 HTTP/TLS）；连接器网络层/daemon 执行器未开始** | 密钥轮换、故障/恢复演练、后端能力约束 |
| 7 | Vue 3 + TS 原创管理 UI | **起始切片：五个原创静态页面 `web/console.html`（站点状态）、`catalog.html`（套餐目录）、`grants.html`（站点授权）、`login.html`（登录）、`cards.html`（卡密核对），字段与服务端逐条对齐；静态审计 239 项 + 行为验证 154 项；无构建、未接 API、无 XSS/CSRF 实测、无浏览器实测** | 自主设计、授权/XSS/CSRF/可访问性检查 |
| 8 | 部署、安全审计、Caddy、备份与运维 | **起始切片：`deploy/README.md` 部署/威胁模型/备份草案 + `deploy/Caddyfile.example`；新增可执行工具 `tools/SecretScan.java`（全仓库 148 文件扫描，含阳性对照）与 `tools/RestoreVerify.java`（6 项恢复后完整性检查，假驱动验证 33 项）；无真实 TLS/恢复演练/扫描器执行** | TLS、秘密扫描、恢复演练、威胁模型和集成验证 |
| 9 | 打包、发布候选、完整文档和验收 | **仅发布准备清单与阻断事实（`docs/phase-9-release.md`）；无构建/归档/SBOM/签名** | 全量 CI、SBOM/依赖许可证、安装/升级/回滚说明 |
| 10 | 面板业务功能层：档位/权限、文件/区块、模组/内存/FRP、上传/备份、QQ 生态/多用户、OneBot v11 适配层 | **仅规格契约（`docs/phase-10-*.md`，均未实现）** | 各功能点实现 + 测试、配额平台侧裁决、SafePath/realpath、审计与回滚、通道鉴权 |

## 构建策略（用户已确认）

- 用户已明确“**不构建**”：不要求安装 JDK 21/Gradle，也不阻塞于网络依赖下载，代码与文档继续按九阶段顺序推进。
- 已知事实：本机只有 Java 17.0.20.1，无 Gradle/`gradlew`，网络探测超时；因此不执行 Java 21 构建与 JUnit 测试，只做 Java 17 下可行的局部编译/静态检查并如实记录。详见验证记录。
- 未验证的代码绝不能标为阶段验收完成。

## 不变原则

- 未执行的编译/测试绝不报告通过。
- 只用官方来源依赖，维护 `THIRD_PARTY_NOTICES.md`；不得复制/改编第三方代码或仿制 UI/资产/文案/独特交互。
- 平台是商业真相唯一权威，daemon 不承载收费/卡密裁决，Bridge 不访问数据库或生成卡密。
- 会话中 GitHub PAT 曾暴露，必须撤销/轮换；严禁使用、保存、复述或上传。
