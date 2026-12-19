# 阶段 3：Bridge 协议核心与加载器适配（进行中）

## 阶段边界

Bridge 是 daemon 与 Minecraft loader API 之间的薄适配层，不连接平台数据库，不承载商业真相、不生成/兑换/作废卡密，不上送世界或无关玩家数据。loader 只影响能力映射，不改变协议 DTO 语义。禁止复制第三方插件源代码、UI、命名或配置。

## 本阶段已经开始的代码切片

纯 Java `com.blockpivot.bridge.protocol` 已加入：

- `BridgeSchemas`、`BridgeMessage`、`LoaderKind`、`BridgeCapabilities`、`CapabilityPolicy`、`CapabilityGuard`
- hello request/response 与管理员授予能力的交集协商
- 心跳 DTO 与单调 counter、capability digest、过期租约会话校验
- inventory/item/result DTO，限制字段长度、条目数，不暴露原始 NBT
- `OfflinePlayerdataQuery`（section 白名单：inventory/enderStorage/locationSummary）与 `OfflinePlayerdataResult`
- `SkillRegistration`、`SkillApproval`、`SkillInvoke`、`SkillInvokeResult`、`SkillRegistry`（能力检查、高风险审批有效期、异常映射失败）
- in-memory `BridgeHandshakeService` 与 4-byte length-prefix `BridgeFrameCodec`，默认帧上限 64 KiB
- HTTP bridge 路由 `BridgeRouter`（`/bridge/v1/hello`、`/bridge/v1/heartbeat`，`X-BP-Bridge-Key` 认证、严格字段集合、401/405/400/409 映射）
- JUnit 测试：能力白名单、握手、重放心跳、过期/future heartbeat、DTO 边界、loader 枚举、offline query、skill registry

上述协议代码已在 Java 17 下通过编译检查（`com.blockpivot.bridge.**` exit 0，`-Xlint:all` 无告警），但**未运行任何测试**，也未在 Java 21 下构建。当前无 `module-info.java`、无 Paper/Fabric/Forge/NeoForge 外部依赖；之后需按官方支持矩阵逐一建立适配模块并核验官方 license。详见 [`verification-log.md`](verification-log.md)。

本轮（阶段 3 HTTP 探针 + 修复）：`BridgeRouter` 之前对未知/额外 JSON 字段宽松接受（HELLO 带额外字段返回 200）。已在路由层新增严格字段集合校验（hello 必须恰好 7 个字段、heartbeat 必须恰好 5 个字段），多余/缺失字段 → 400。真实 loopback HTTP 探针：无 key → 401 `AUTH_DENIED`；合法 hello → 200 且返回协商能力；坏 JSON、错 schema、错误 protocolMajor、未知能力、额外字段 → 400；GET hello → 405；首次 heartbeat → 200，重放/错误 digest/过期时间 → 409；第二个配置 key → 200。限制：`X-BP-Bridge-Key` 仍是静态共享密钥，非 daemon 签发的凭据；bridge 路由未接入 `/api/v1/` 的限流/TLS 守卫。

## 本轮探针与修复（2026-12-16，Java 17）

`BridgeFrameCodec`：1 字节与恰好上限载荷往返正确；超限与空载荷抛 `BridgeProtocolException`；帧上限 255 与 65537 拒绝、256 接受；空流返回 null；半截头、零长度、负长度、超限长度、截断体均抛 `BridgeProtocolException`；正常帧解码正确；尾部多余字节被忽略（单帧语义，调用方需自行循环）。

`BridgeCapabilities`/`CapabilityPolicy`/`CapabilityGuard`：白名单 4 项、未知能力与大小写不符拒绝；**修复**：`allowed(null)` 原先因 `Set.of(...).contains(null)` 抛 `NullPointerException` 而非返回 false，任何未校验入参的调用方会崩溃而不是被拒绝——现显式判空并 fail-closed。`negotiate` 求交集、空集正常、null 入参与未知能力拒绝、超 32 项拒绝；`CapabilityGuard` 缺失能力抛 `CAPABILITY_UNAVAILABLE`、null 授予集同样拒绝、未知能力名抛 `IllegalArgumentException`。

`BridgeMessage`：合法 schema 通过；版本 0、大写前缀、缺段、缺版本、空版本、前导零版本拒绝；**修复**：`bp..test/1`（连续点）原先被接受，因为正则段字符类包含 `.` 且允许空段——现改为 `bp\.[a-z0-9-]+(\.[a-z0-9-]+)*/[1-9][0-9]*`，空段拒绝。

`SkillRegistration`：合法注册通过；非法 skill id、空白显示名、超 96 字符权限均拒绝；`permissions` 做防御性拷贝（构造后修改原列表不影响记录）。

`SkillRegistry`：注册需 `SKILL_REGISTER` 能力、技能声明的权限必须已被授予；`skillIds` 按会话隔离；调用需会话匹配（跨会话抛 `SKILL_NOT_FOUND`）、未知技能拒绝；执行器抛异常映射为 `failed` + `{"error":"execution_failed"}`；返回 null 或超 16384 字符归一为 `{"error":"result_too_large"}`；高风险技能无审批、审批已过期、审批时间在未来均抛 `APPROVAL_REQUIRED`；有效审批执行成功、同一审批重放被拒。**修复**：`usedApprovals` 原先每次调用都全表 `removeIf` 清理（与 `AdminApprovalVerifier`/`NonceStore` 同一缺陷模式），改为按 clock 秒最多清理一次；复测 2 万次高风险调用耗时 **757ms**，固定 clock 下容量上限精确在 **10000** 次触发。

**限制**：以上均为本地 Java 17 探针，未运行 Gradle/JUnit，未做真实 WSS 传输、未接任何 loader。

## 租约与握手探针（2026-12-16，Java 17）

`LeaseSession`：`accept` 校验会话 id、schema、租约未过期、`sentAt` 在 ±5 分钟时钟偏差内，并用 CAS 保证计数器**严格单调递增**——重复计数被拒、递增计数接受、`lastCounter` 正确推进；跨会话与 null 心跳拒绝；构造时拒绝已过期租约与零时钟偏差。并发 200 线程 × 8 轮提交同一计数器，每轮**恰好 1 个**被接受。

`BridgeHandshakeService`：hello 返回协商后的能力交集（管理员授予集为上限）、心跳间隔、消息上限与晚于 `serverTime` 的租约到期时间；有效心跳接受、重放拒绝、递增接受；错误能力摘要、未知会话、null 心跳、超出偏差的过去/未来 `sentAt` 均拒绝；受限管理员授予集会收窄协商结果（`[player.inventory.read]`）；`revoke` 后该会话心跳立即失败；构造参数校验拒绝心跳间隔 4/301 秒、租约短于心跳间隔、租约超 5 分钟、消息上限 255、null 授予集、未知能力授予。

**修复（`hello`/`activeSessions` 每次全表清理，O(n²)）**：这两处原先每次都在 `synchronized` 下遍历整个会话表删除过期会话——这是本项目第五次发现同一缺陷模式（前四次为 `NonceStore`、`AdminApprovalVerifier`、`PlatformRateLimiter`、`SkillRegistry`）。实测增长曲线确认平方关系：n=1000/2000/4000/8000 时单次 hello 耗时 407/118/228/442µs，总耗时 407/236/914/3538ms。改为按 clock 秒**最多清理一次**后，单次耗时 311/58/32/35µs，n=8000 总耗时从 3538ms 降至 **284ms**；满载 50 次 hello 从 40ms 降至 **1ms**。清理语义不变（过期会话仍会被移除，`activeSessions` 仍只统计活跃会话）。

**仍未做**：真实 WSS 传输、跨节点会话共享、心跳驱动的租约续期（当前租约到期后需重新 hello）。

## DTO 边界探针与商业字段清理（2026-12-16，Java 17）

`InventoryQuery`：合法查询通过；错误 schema、null requestId、null playerId 拒绝。`InventoryResult`/`Slot`：槽位 0 与 255 接受、-1 与 256 拒绝、null 物品拒绝；超 256 条与 null 列表拒绝；**槽位列表做防御性拷贝**（构造后修改原列表不影响记录）。`PlayerItem`：非法命名空间（含大写与空格）、非法物品 id（大写）、负数与超 999 堆叠数、超 256 字符显示名、含控制字符显示名与 lore 全部拒绝；**制表符被显式允许**（`containsUnsafeControl` 排除 `\t`）；lore 超 512 字符/超 128 条、附魔超 64 条、组件超 128 条、附魔 id 缺命名空间、附魔等级 -1/256、组件值含控制字符或超 2048 字符均拒绝；空显示名与 0 堆叠数（空槽）按设计允许。`OfflinePlayerdataQuery`：空 section、未知 section、null section 拒绝；**`../etc/passwd` 与 `world/playerdata/x.dat` 这类路径形态的 playerId 被拒绝**（id 只允许十六进制与连字符，从根上排除路径穿越）；三个白名单 section 可同时请求。`OfflinePlayerdataResult`：超 128 字符版本、超 512 字符位置摘要、null 背包、超 256 条背包拒绝。`LoaderKind`：5 种 loader 的 wireName 解析正确、大写与 null 与未知 loader 拒绝。

**清理（架构越界常量）**：`BridgeSchemas.CARD_CHECK = "bp.bridge.card-check/1"` 是**从未被任何代码引用的死常量**，且把“卡密校验”这一商业概念引入了 bridge 层，违反「bridge 不承载商业真相、不生成/兑换/作废卡密」的架构约束。已删除并加注释说明为何此处**不应**存在卡密类 schema。删除后整个 `com.blockpivot.bridge` 树编译 exit 0，`com.blockpivot.platform` 独立编译 exit 0（确认无反向依赖）；在 bridge 目录下检索 card/redeem/price/payment/order/subscription/entitle/license/purchase/billing 等商业词，**仅命中该段说明注释**，无任何商业字段或 DTO。

## 当前重要限制

- Hello 服务当前只验证 schema 和 capabilities；插件身份凭据认证须在 daemon 请求边界实现后接入，不可把 hello 本身当成身份认证。capability digest mismatch 会先校验再推进计数器，未授权 heartbeat 不得消耗有效 counter。
- 活跃会话表为单进程内存，有容量上限和按访问清理，重启即失效。frame codec 只限制二进制帧尺寸，不包含 JSON schema/UTF-8 解码，需要由上层严格校验。
- Lease clock skew 和请求重放等策略需综合设备时钟偏差实测；当前测试仅覆盖部分边界。
- TPS 上报要有 daemon 端 session + capability 授权校验，不接受任意客户端调用 `ResourceSampler.reportTps`。
- `SkillRegistry` 仅做 DTO/授权门控，不包含实际技能实现、回滚执行、持久化审计与管理员审批系统。高风险 approve 现为单次使用（内存有界表 + 过期清理），但仍无持久化/跨重启防重放，且批准本身由客户端携带、daemon 尚未签发或验证。
- NBT/offline query 解析、技能适配、rollback、WSS 尚未实现，不能宣称可用。

## 验收清单

1. Java 21 compile/test；协议 fuzz/property/bounds 测试。
2. daemon bridge endpoint 实现凭据认证、session 路由绑定、能力最小授权、TLS。
3. 至少一个 Paper 官方 API 适配器构建并针对目标版本验证；其他 loader 只在确认官方兼容组合后列入支持。
4. 检查消息总字节数和 DTO 大小，未知 major 拒绝；不存在商业字段/DB 依赖。
5. 更新 THIRD_PARTY_NOTICES，并保留源头与许可证证据。
