# 阶段 5：卡密、订阅与订单商业权威

## 目标

平台是唯一商业权威。站点/daemon 不创建、签发、验证或兑换权益；平台数据库在单一事务中完成卡密状态变更、兑换记录与订阅期限更新。当前实现只含代码原型，真实 PostgreSQL 集成尚未执行。

## 已实现切片

- `SubscriptionStateMachine`：active/grace/read_only/locked/cancelled 纯状态机，按服务端时间派生降级，显式事件版本递增。见验证记录。
- `OrderService`：`manual_placeholder` 纯状态转换；无真实支付；只有 PAID 订单可用于权益入账。
- `CardRedemptionService`：输入校验与 HMAC lookup digest 生命周期、事务协调和提交/回滚语义。
- `JdbcOrderStore`：订单占位 JDBC 原型——按 `(site, account, idempotency_key)` 唯一键创建并重放既有订单，同键不同参数抛 `IdempotencyConflictException`；状态转换按旧状态条件更新并事务提交。mock JDBC 探针验证创建、参数一致重放、参数不一致冲突、CREATED→PAID、已支付订单取消拒绝；真实 PostgreSQL 未执行。
- `JdbcRedemptionRepository`：PostgreSQL JDBC 原型：卡密 `SELECT ... FOR UPDATE`、兑换记录幂等键查询、卡片更新、唯一约束冲突回滚、订阅锁定/新增/延长；新订阅期限采用卡密 duration，`grace_until` 独立由 `graceSeconds` 配置；成功兑换在同一事务写 INSERT-only `card.redeem` 审计（trace ID 可显式传入 overload）。数据库 schema 来自 `db/migrations/001_platform_core.sql`（draft）。
- `JdbcCardVoidService`：卡密作废事务原型：`SELECT id,status,expires_at ... FOR UPDATE`，仅 `issued` 且未过期可作废，`UPDATE ... WHERE id=? AND status='issued'` 条件更新并同事务写入 `card.void` 审计；已兑换/已作废/不存在返回 false。mock JDBC 探针：已发行卡 LOCK→VOID→AUDIT→COMMIT 返回 true；已兑换与不存在卡 LOCK→ROLLBACK 返回 false。真实 PostgreSQL 未执行。

## 当前验证

Java 17 `javac -encoding UTF-8 -Xlint:all -proc:none` 对 platform main sources 静态编译通过；JDBC 动态代理探针返回 REDEEMED，并观察到卡密行锁、兑换 INSERT、订阅创建、COMMIT。它只验证 SQL 调用路径，不验证 SQL 在 PostgreSQL 的语法、事务锁竞争、隔离级别、约束冲突行为或账务语义。遵照“不构建”，未运行 Gradle/JUnit，未启动/安装 PostgreSQL。

**卡密签发与校验服务探针（2026-12-16，Java 17）：**

`CardIssuanceService.issue`：批量签发 5 张全部成功，卡号唯一且符合四段格式，行记录含正确站点/套餐/时长/到期/密钥版本/哈希版本，前缀与卡号前 4 位一致，盐 16 字节、secretHash 32 字节、lookupDigest 32 字节，返回的 `IssuedCard.id` 与行 id 一致。**共享密钥未被擦除**——`KeySource` 返回的数组在签发后保持不变（实现先 clone 再擦除工作副本，避免销毁长期密钥环条目）。校验拒绝：时长 0、数量 0、数量 1001（1000 恰好接受）、到期时间在过去、密钥版本 0、哈希版本 0；null 站点/套餐/到期/签发人抛 `NullPointerException`；密钥短于 32 字节或为 null 抛 `IllegalStateException`。插入始终返回 false 时**精确重试 5 次**后抛 `Card code collision retry limit exceeded`；插入抛异常时**原样传播 `SQLException`**（不吞成不可用），使上层能区分数据库故障与卡密状态。`CardRecord` 的盐/哈希/lookup 三个字节数组均做防御性拷贝。

`CardVerificationService.check`：正确卡密返回 `AVAILABLE`；跨站点查询、错误卡密、null/空白站点、null 输入、密钥版本 0、畸形卡号均 `UNAVAILABLE`；密钥短于 32 字节或 null 亦 `UNAVAILABLE`；候选为 inactive、候选站点不符、候选前缀不符、哈希版本 0、盐非 16 字节、哈希非 32 字节、**用正确盐但错误卡密算出的 secret** 全部 `UNAVAILABLE`；读取器抛异常 → `UNAVAILABLE`（fail-closed）。**共享密钥同样未被擦除**。`Candidate` 的盐与哈希在构造与 getter 两处均克隆。

**未在真实 PostgreSQL 或真实密钥环下验证；卡号碰撞概率与重试在实际随机源下的分布未做统计检验。**

**订单状态机流水号丢失缺陷修复（2026-12-16，Java 17）：** `OrderService.apply` 在目标状态不携带新流水号时（`CANCELLED`/`FAILED`/`REFUNDED`）直接把传入的 `providerRef`（此时为 `null`）写进新记录，**覆盖掉原支付流水号**。实测 `paid(providerRef="txn-1") → REFUNDED` 后 `providerRef()` 返回 `null`，与原交易彻底断链，对账不可行。持久层 `JdbcOrderStore.transition` 第 56 行本就有 `storedRef = next.providerRef()==null ? current.providerRef() : next.providerRef()` 的保留逻辑，因此**纯内存调用方与持久化调用方行为不一致**。修复：`apply` 内改为 `effectiveRef = providerRef==null ? current.providerRef() : providerRef`。复测：`REFUND_KEEPS_REF=true`、`REFUND_REF_ACTUAL=txn-1`；`PAID` 缺流水号仍被拒绝（`PAID_NO_REF_NULL`/`PAID_BLANK_REF`）、超 128 字符流水号仍拒绝，说明保留逻辑未放宽入参校验。

**订单与订阅投影探针（2026-12-16，Java 17）：** `OrderService.create` 产出 `CREATED`/`manual_placeholder`/无流水号/版本 1；拒绝负金额、小写与四位币种、空白与超 128 字符幂等键。状态迁移：`CREATED→PENDING→PAID` 与 `CREATED→PAID` 均可、版本单调递增；`PAID` 缺流水号或空白流水号拒绝；同状态迁移返回 null；`PAID→PENDING`/`PAID→CANCELLED`/`PAID→FAILED`/`CANCELLED→PENDING`/`CREATED→REFUNDED`/`PENDING→REFUNDED` 全部拒绝；`PAID→REFUNDED` 允许。`mayCredit` 仅 `PAID` 为 true。`SubscriptionProjection.project`：`validUntil` 取 `maxValiditySeconds` 与下一迁移时刻的较小值（到期在 100 秒后时投影只到 100 秒）、到期时刻恰为 `now` 时仍产出有效窗口；拒绝 0 与 3601 秒（3600 接受）。`allows` 在 `validUntil` 当刻为 true、其后 1 秒为 false，未知能力与三种 null 入参均为 false。**能力矩阵按生效状态正确收缩**：`ACTIVE=7`、`GRACE=3`、`READ_ONLY=2`、`LOCKED=1`（仅 `ADMIN_EXPORT`）、`CANCELLED=3`。投影构造拒绝 `validUntil <= computedAt`。

**未在真实 PostgreSQL 下验证订单迁移与并发；流水号保留修复只覆盖纯内存路径的返回值，JDBC 路径本已正确。**

## 未完成与风险

- Idempotency key 重放：相同 `(site, account, idempotencyKey)` 且 request hash 恒时相等 → `REPLAYED`（协调器仍提交只读事务）；hash 不同 → `IDEMPOTENCY_CONFLICT`。唯一约束并发冲突后会重新查询已有请求并比对 hash。注意：目前 Result 仅表达重放状态，不携带/重放原 outcome payload；调用层如需原 HTTP body 还需扩展。
- 订阅 schema 的 `read_only_until` 已由 `db/migrations/002_subscription_read_only_until.sql` 增列（含 `status=read_only ⇒ read_only_until NOT NULL`、`read_only_until >= expires_at` 两条幂等约束），运维读路径 `JdbcSubscriptionReader` 已接线。仍然未闭合的是**写入侧**：兑换/订单路径尚不会产生 `status=read_only` 的行，只有 `grace_until` 会被写入，因此该列当前由运维/迁移脚本手工维护；机器投影正文自 2026-12-17 起携带该列（正文 `version` 升到 2）。
- 锁顺序为幂等查询（非锁）→ 卡片行 → 订阅行；并发相同幂等键依赖唯一约束冲突检测。需真实 Postgres 并发验证、死锁/重试策略。
- 卡密 `duration_seconds` 上限 31536000、宽限期由 `graceSeconds` 独立配置；续期以 `GREATEST(now(), expires_at) + duration` 推进到期时间并重设宽限窗口（假驱动已验证算术与参数绑定，未在真实 PostgreSQL 验证 `make_interval`/`GREATEST` 行为）。
- 订单 `transition` 以旧状态 CAS 更新，`providerRef` 为 `null` 时保留既有流水号；连接 autoCommit 在 `finally` 恢复。未在真实连接池下验证。
- 退款、订单支付入账与发卡批次尚未集成到订阅变更；当前只有卡密兑换一条入账路径。
- 不应把此原型描述为生产就绪或完整商业流程。
