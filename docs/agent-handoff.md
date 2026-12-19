# BlockPivot 智能体交接包

> 交接时间：2026-12-16（Asia/Shanghai）。上一会话按用户指示“收尾并移交”。本文件是接手者的第一入口。

## 一句话现状

阶段 1 契约已完成；阶段 2 daemon 与阶段 3 Bridge 协议是**未跑过 Java 21 构建或任何 JUnit 单元测试**的原型切片（已在 Java 17 上做过大量局部编译与真实 loopback HTTP 探针）；阶段 4 含签名/nonce、卡密/密码/审计、纯逻辑 RBAC/API boundary、短期 session token、只读 tier projection、JDBC nonce repository 及 migration 草案；JDBC/SQL 均未实连数据库，无平台 HTTP/业务 DB/RBAC middleware 集成。阶段 5–9 有部分原型/文档。**不要把任何实现描述为验收完成或可部署。**

## 环境事实与当前策略（务必先读）

- 本机只有 `Java 17.0.20.1`（Temurin），无 Gradle，项目无 `gradlew`；到 Adoptium/Gradle/Maven Central 的网络探测均超时。
- 用户已明确“**不构建**”：不要在环境配置/构建上继续阻塞，按九阶段推进代码与文档即可；不得声称构建或测试通过。详细实测见 [`verification-log.md`](verification-log.md)。
- 仍只用官方依赖与原创代码，不做任何第三方源码或 UI 复制。

## 已完成的可信检查（截至 2026-12-16）

- Java 17 局部编译（无网络/无 Jackson jar）：
  - `com.blockpivot.bridge.**` → 通过
  - `com.blockpivot.daemon.security.**` → 通过
  - `com.blockpivot.daemon.core.**` → 通过（虚拟线程/Thread.ofPlatform 已反射回退）
  - `com.blockpivot.daemon.http.**` → **仅**在临时目录写了一个编译期 Jackson 桩时才可编译与运行探针；该桩已在探针后删除，**未进入仓库**；不是真实 Jackson，默认环境仍无法编译 `http`。
- 真实 loopback HTTP 探针（临时 Jackson 桩下启动 `DaemonMain`）已验证：health、events（含 after 过滤/非法 query 400）、创建/启动/停止（审批绑定 + 事件流）、API key 401、方法 405、状态冲突 409、畸形 JSON/重复字段/额外字段 400、限流 120/分钟（第 126 次 429 + Retry-After 60）、控制台 POST/GET（输出脱敏、非法分页 400、空 console 200）、TLS（自签 PKCS12 keystore，HTTPS 200、无 key 401、明文请求被拒）。
- 已修复的真实缺陷：ConsoleRingBuffer.after 的 limit 约束与路由不一致导致空 console GET 400；InstanceRegistry/ProcessController 的 Windows 短路径 symlink 误判。

⚠️ 这些不替代 Java 21 + Gradle + JUnit 正式构建与测试，也不覆盖并发、真实 CA、外部依赖与故障注入。

## 环境事实与当前策略（务必先读）

- 本机只有 `Java 17.0.20.1`（Temurin），无 Gradle，项目无 `gradlew`；到 Adoptium/Gradle/Maven Central 的网络探测均超时。
- 用户已明确“**不构建**”：不要在环境配置/构建上继续阻塞，按九阶段推进代码与文档即可；不得声称构建或测试通过。详细实测见 [`verification-log.md`](verification-log.md)。
- 仍只用官方依赖与原创代码，不做任何第三方源码或 UI 复制。

## 已完成的可信检查

在 Java 17 上做局部编译验证（无 Jackson/JUnit classpath）：

- `com.blockpivot.bridge.**` → 编译**通过**（exit 0，`-Xlint:all` 无告警）
- `com.blockpivot.daemon.security.**` → 编译**通过**（exit 0）
- `com.blockpivot.daemon.core.**` → 仅 2 个错误，均为 Java 21 API（`newVirtualThreadPerTaskExecutor`、`Thread.ofPlatform`）
- `com.blockpivot.daemon.http.**` → 错误全部来自缺 Jackson 与 Java 21 API
- 全量 27 个主源码编译：17 条 error，**0 条为语法或本项目类型错误**

⚠️ 这只证明“能解析、符号基本自洽”，**不证明运行时行为正确**。

## 代码地图

```
build.gradle / settings.gradle          Java 21 toolchain，Jackson databind 2.18.2，JUnit 5.11.4，无 Wrapper
src/main/java/com/blockpivot/daemon/
  http/DaemonMain.java                  启动、环境变量校验、loopback/TLS 绑定、守护线程/反射回退、统一错误 JSON
  http/Router.java                      路由（health/instances/approvals/metrics/events/console/operations），严格 JSON
  http/DaemonRequestGuard.java          TLS 一致性、loopback、限流、API key
  security/ApiKeyAuthenticator.java     PBKDF2-HMAC-SHA256 210k 次，恒定时间比较
  security/AdminApprovalVerifier.java   短期单次 HMAC 审批 proof（绑定 action/subject/id/time），可选持久化 replay store
  security/ApprovalReplayStore.java     审批 id 跨重启防重放（TSV，fail-closed）
  security/AddressRateLimiter.java      有界固定窗口限流（10k 地址上限）
  security/WebSocketTickets.java        一次性 60s WS ticket（可注入时钟）
  security/OutputRedactor.java          控制台输出常见凭据模式脱敏
  core/InstanceRegistry.java            实例注册表（可选 InstancePersistence），real-path + symlink 限制
  core/InstancePersistence.java         实例元数据原子持久化（TSV，fail-closed 加载）
  core/RuntimeEvents.java / Events.java 有界运行时生命周期事件流（拉取式，无 WS/SSE 推送）
  core/ProcessController.java           显式 argv 子进程、16Ki 行上限、受控 stdin
  core/ConsoleRingBuffer.java           行数+UTF-8 字节双重有界的控制台环形缓冲（可注入时钟）
  core/InstanceOperations.java          启动/停止/状态同步 + 事件发布
  core/ResourceSampler.java             有界 JVM 采样 + TPS 注入槽
src/main/java/com/blockpivot/bridge/protocol/
  BridgeSchemas / BridgeMessage / LoaderKind / BridgeCapabilities / CapabilityPolicy
  HelloRequest / HelloResponse / HeartbeatRequest / LeaseSession / BridgeHandshakeService
  InventoryQuery / InventoryResult / PlayerItem / BridgeFrameCodec / BridgeProtocolException
src/test/java/...                       11 个测试类，全部未执行
```

## 最高优先级待办（按顺序）

1. 用户已要求“不构建”；继续按九阶段推进代码与文档，不要因缺少 JDK 21/Gradle 停下。若未来需要验收，再在有 JDK 21 + Gradle 的环境执行构建与测试。
2. 补 **真实 HTTP 集成测试**：已在 Java 17 用真实 `HttpServer` + 真实 socket 请求 + TLS 自签握手做过探针；仍缺 JUnit 化的集成测试、并发/限流并发竞态、真实 CA、TLS 1.2/1.3 协商断言。
3. 阶段 2 缺口：生产级 RBAC/管理员身份（无独立管理员登录/审批签发端/审批人身份绑定）、WS 事件服务端与握手、OS 级 CPU/内存/磁盘指标、命令策略、审计日志、API key 轮换。（实例持久化、跨重启审批防重放、事件拉取流已在原型中实现并有探针，但仍非生产级。）
4. 阶段 3 缺口：daemon 侧 bridge 凭据认证端点（**hello 不是认证**）、session 与来源绑定、至少一个 **Paper 官方 API** 适配器真实构建；其它 loader 未验证前不要写入支持列表。
5. 之后才进入阶段 4–9（平台后端/PostgreSQL、卡密与商业权威、站点连接器与加密缓存、Vue 3 静态 UI、部署安全、发布打包）。
- 新增（阶段 2）：`RuntimeEvents`/`Events`（有界事件流 + `GET /api/v1/events`）、`ApprovalReplayStore`（跨重启审批防重放）、`InstancePersistence`（实例元数据原子持久化）、`WebSocketTickets` 可注入时钟、`ConsoleRingBuffer` 可注入时钟、`OutputRedactor` 探针；新增（阶段 3）：`CapabilityGuard`。测试已写但未执行。

## 已知设计缺陷/风险（接手者需复核）

- `Router.java`、`DaemonMain.java` 存在超长单行方法，可读性极差，重构前先确认行为。
- `ProcessController.stopGracefully` 只调用 `destroy()`，无 `destroyForcibly()`；超时仅返回失败。
- 控制台输出加了常见凭据模式脱敏（`OutputRedactor`），但仍非完整 DLP，可能漏掉未匹配格式的秘密。
- 进程隔离仅为路径前缀 + symlink 检查，存在 TOCTOU 风险。
- `ResourceSampler.reportTps` 目前无调用方鉴权，接插件时必须加 session + capability 校验。
- Bridge 会话表为单进程内存，重启即失效。
- 审批 proof 用于 prototype，**不是**生产审批/RBAC（没有独立管理员登录、审批签发端、审批人身份绑定；`ApprovalReplayStore` 仅是可选持久化防重放）。
- 实例元数据 `InstancePersistence` 与审批 replay 文件都未加密，且均依赖 Windows 路径规范化；无文件权限/ACL 隔离。
- `RuntimeEvents` 是拉取式有界环，无 WebSocket/SSE 服务端握手与订阅鉴权；`Events` 为进程级可变全局原型接线。
- `ConsoleRingBuffer.after` 仅接受 `limit ∈ [1,500]`；`Router` 默认 100、上限 500。

## 配置变量

`BP_DAEMON_API_KEY`、`BP_DAEMON_API_KEY_SALT_HEX`、`BP_DAEMON_ADMIN_PROOF`（Base64URL ≥32 字节）、`BP_DAEMON_APPROVAL_SECRET_HEX`（hex ≥32 字节）、`BP_DAEMON_BIND`、`BP_DAEMON_PORT`、`BP_DAEMON_ROOT`、`BP_DAEMON_TLS_ENABLED`；启用 TLS 时另需 `BP_DAEMON_TLS_KEYSTORE`、`BP_DAEMON_TLS_KEYSTORE_PASSWORD`。

## 安全须知（不可妥协）

- 会话中曾明文粘贴 **GitHub PAT**，按已泄露处理：必须在 GitHub 撤销并轮换。严禁使用、保存、复述或上传；不要执行 GitHub 登录/建仓/推送。
- 平台是商业真相唯一权威；daemon 不承载收费/卡密裁决；Bridge 不连数据库、不发卡。
- 依赖只用官方来源并登记版本/许可证；`THIRD_PARTY_NOTICES.md` 目前是**临时登记**，尚未与实际解析产物核对。
- 原创性：不复制/改编第三方代码，不仿制第三方 UI、素材、文案或独特交互。
