# 阶段 4：平台后端实现（进行中）

## 当前实现切片

- `HmacSignature` + `HmacRequestVerifier`：规范化 HMAC-SHA256 请求签名、时间窗/nonce 语法验证，并按 key resolution → 验签 → nonce 原子 reservation 编排；未知 key/错误签名不泄露差异，重放拒绝。尚未接入 HTTP middleware。
- `NonceStore`：单进程内存 replay 原型；`JdbcNonceRepository`：PostgreSQL `ON CONFLICT DO NOTHING` 原子 reservation JDBC 实现，调用者须先验签；数据库错误传播以便 fail-closed。未真实连接 PostgreSQL 验证。
- `PlatformRbac`：纯逻辑 fail-closed global/site 角色策略；`PlatformApiBoundary`：账号 ID 绑定和权限检查顺序边界。二者没有真实会话认证或 HTTP 集成。
- `SessionTokens`：短期 HMAC token 原型，TTL 限制 15 分钟、绑定账号 auth_version；新增 `JdbcAuthVersionStore`：`accounts` 表 auth_version 查询（非 active/未知账号返回 0，fail-closed）与 `revokeAll`（`UPDATE ... RETURNING auth_version` 全局撤销，撤销后旧 token 立即失效）。未做 rotation/CSRF 集成。
- `AdminApprovalTokens`：HMAC 一次性高危确认原型，绑定不同 approver/actor、action、subject、payload hash、最多 5 分钟有效期。
- `JdbcApprovalReservation`：对 `approval_uses` 以主键原子插入；与 token consume callback 可组合。仅编译检查，未运行 JDBC 测试或 PostgreSQL 集成。
- `TierCatalog`：只读 active tiers 投影、服务端排序与 ETag，验证 tier capability 白名单形状。新增 `JdbcTierCatalogReader`：`tiers` 表（`active=TRUE`，按 code 排序）的 JDBC Reader；jsonb capabilities 以文本解析并拒绝对象/转义等非白名单形状，畸形行走 fail-closed 异常路径；`parseCapabilities` 公开静态辅助。仅 mock JDBC 探针验证，未连真实 PostgreSQL。
- `PlatformHttpApi`：JDK `HttpServer` 最小平台边界（`GET /v1/site/catalog/tiers`），限流→验签→nonce→绑定→RBAC 顺序，默认绑定 loopback，错误统一 envelope（作用域拒绝 403），`no-store`；回环探针覆盖 401/200/409/404/405/403/429 与过期时间戳路径。TLS/反向代理属阶段 8。可选 `ResponseSigner` 集成：提供时所有 2xx/4xx/5xx 响应带 `X-BP-Server-Time` 与 `X-BP-Response-Signature`（绑定 status/body hash/请求 nonce/server time）；key rotation 与客户端信任体系仍属阶段 5+/8。新增可选 `AuditRecorder`：成功读取（`catalog.read`）、验签失败、重放、未知绑定、授权拒绝（含 RBAC Decision）均同步记录；**记录失败被吞掉以保请求路径韧性，这是已记录的局限**（审计可靠性 vs 可用性取舍，需运维监控补偿）。
- `JdbcBindingResolver`：keyId → `site_bindings`（必须 `active`）+ `account_role_grants`（未过期）→ `BoundSite` 的 JDBC 解析；HMAC secret 由外部 `SecretSource` 提供（schema 不存密钥材料）；未知/非 active/无 grants/任何查询失败一律 fail-closed 返回 null。`PlatformRbac.Role.fromCode` 对未知 code 返回 null 以支持该策略。仅用动态代理 mock 的 JDBC 探针验证（happy path、grants 数、secret 传递、null secret fail-closed），未连真实 PostgreSQL。
- `PlatformRateLimiter`：有界地址固定窗口限流（10 万地址上限，无淘汰）。回环实测发现并修复了"达到限额后仍放行"的缺陷（见验证记录）。
- `JdbcAccountPrincipalResolver`：accountId → `accounts`（active）+ `account_role_grants`（未过期）→ RBAC Principal 的 JDBC 解析；fail-closed 返回 null。仅 mock JDBC 探针验证。
- `PlatformHttpApi` Bearer 会话认证路径：`Authorization: Bearer <token>` + `X-BP-Site-Id` 头 → `SessionTokens.verify`（auth-version 一致）→ `AccountPrincipalResolver` → RBAC `TIER_READ`。有效 token 200；无站点头 403（missing_site）；篡改/过期/无 token 401；事件全审计。**未做 CSRF（GET 只读，无副作用端点尚可），站点头尚需与用户站点绑定关系校验的前端约束（RBAC scope 已兜底）。**
- `ResponseSigner`：对 HTTP status、body SHA-256、请求 nonce 和 server time 做 HMAC-SHA256 响应签名，校验 server time ±300 秒且 nonce 为规范 16-byte Base64URL；key provisioning/rotation 和 client trust integration 未实现。
- `CardCode`：24 字符 base32 字符表（120 bit），拒绝采样生成；严格分组/无连字符规范化；16-byte salt SHA-256 verifier 和 256-bit HMAC lookup digest。
- `CardIssuanceService` / `CardVerificationService`：有界批量、有限冲突重试、一次性 plaintext 返回模型、按站点/摘要泛化核验接口。插入是调用方接口，尚无数据库适配器/批次事务，属于后续阶段5前置切片，未完成商业发卡流程。
- `CardRedemptionService`（阶段 5 切片激活）：兑换事务协调器——事务外做输入校验与 lookup digest 计算（不持久化原文），事务内由 Repository 负责资格校验/行锁/幂等裁决；REDEEMED 提交、UNAVAILABLE/CONFLICT 回滚、异常回滚且 suppress 保留、commit 失败原样传播；请求哈希克隆防调用方篡改，digest/密钥缓冲清零。仅 mock 事务探针验证，真实 PostgreSQL 事务语义未实测。
- `PasswordHasher`：PBKDF2-HMAC-SHA256 原型。**阶段 1 契约规定 bcrypt cost=12；本原型生产前必须替换或经安全评审批准。**
- `LoginService`：账号凭据验证（`accounts` 表，email 大小写不敏感查找 + `PasswordHasher` 校验 + `status='active'` + auth-version 一致性）；未知账号/锁定/密码错误统一返回 null，并对未知账号执行同等 PBKDF2 计算以缓解时序探测。**仍依赖 PBKDF2 原型（契约要求 bcrypt cost=12）**；无登录速率限制/锁定计数（仅 HTTP 层限流）。仅 mock JDBC 探针验证。
- `LoginJson` + `POST /v1/auth/login`：严格扁平 JSON 解析器（仅 email/password 两键，4KB 上限，拒绝嵌套/数组/控制字符/多余键），登录成功签发 `SessionTokens` Bearer token（15 分钟 TTL），失败统一 401，malformed 400，非 POST 405；事件全部写审计。新增 `LoginFailureTracker`：按地址滑动窗口失败计数（默认 3 次失败/15 分钟窗口内 → 429 拒绝，成功登录清除，容量 10 万地址），独立于通用限流。**登录路径不带 HMAC 请求签名（浏览器登录形态），依赖 TLS（阶段 8）；CSRF/刷新轮换未做。**回环探针覆盖 200/401/400/405/429 锁定与审计事件。
- `GrantPolicy` + `POST /v1/site/grants` / `:revoke` + `JdbcGrantStore`：站点角色授权管理 API（Bearer 会话认证）。`GrantPolicy` 纯决策层：站点管理员只能管理本站点的非平台角色；`JdbcGrantStore` INSERT-only 授予、revoke 以 `expires_at=now()` 过期（不删行）；`:revoke` 必须携带 `siteId` 且由站点/平台管理员作用域校验，SQL 以 `id AND site_id` 过滤，跨站不可见。**仅 mock GrantOperations 验证，未连真实 PostgreSQL；grant 仍只允许 SITE_ADMIN 同站，`PLATFORM_ADMIN` 全局授权管理端点未实现。**
- `AuditLog`：内存有界原型；metadata key allowlist 和长度限制。新增 `JdbcAuditSink`：`audit_events` 只写（INSERT-only，无 UPDATE/DELETE 路径），actor/site 解析为 UUID 或 NULL，metadata 以手工 JSON 序列化（拒绝控制字符，含引号/反斜杠转义）；DB 错误向上传播（fail-closed），不静默丢审计事件。仅 mock JDBC 探针验证，未连真实 PostgreSQL。
- `db/migrations/001_platform_core.sql`：顺序整理草案，含主要业务表、FK、role grants 和 nonce；没有执行，未使用 migration runner/schema version，不能认为幂等或 production-ready。

## 验证

Java 17 `javac -Xlint:all -proc:none` 编译阶段 4 主源码，exit 0、无告警；此轮补充了响应 server-time 窗口/规范 nonce 校验，并限制 session expiry 必须等于配置 TTL。新增 HMAC request/response、nonce、session、审批 token、RBAC、API boundary、tier、card/password/audit/JDBC nonce/approval 测试源码均未运行（遵守用户“不构建”）。Migration 未在 PostgreSQL 执行，所有 JDBC 行为未集成验证。

**本轮 Java 17 真实回环探针（2026-12-16）：** `PlatformHttpApi`（临时 loopback 端口）：带 HMAC 签名的 `GET /v1/site/catalog/tiers` → 200 且返回 tier JSON；响应含 `X-BP-Response-Signature`/`X-BP-Server-Time` 且 `ResponseSigner.verify` 通过；重放同一 nonce → 409；坏签名 → 401；缺签名头 → 401；未配置登录端点时 `POST /v1/auth/login` → 404；未知路由 → 404；审计回调记录 3 次。`PlatformRbac` 决策探针：PLATFORM_ADMIN 全局允许；SITE_ADMIN 本站允许、跨站/全局 `DENY_SCOPE`；SITE_OPERATOR 不可发卡但可读；SITE_VIEWER 可读不可写；SITE_SERVICE 可心跳不可发卡；inactive `DENY_INACTIVE`、过期 `DENY_EXPIRED`；`mayManageGrant`：平台管理员可授 PLATFORM_ADMIN，站点管理员可授本站 SITE_ADMIN、不可授 PLATFORM_ADMIN 或跨站，运营不可授权。**仍无真实 PostgreSQL/连接的 JDBC、无会话登录探针本轮、无 TLS/密钥轮换。**
**后续探针（2026-12-16）：** `LoginJson`：合法登录体、字段反序、多余空白接受；缺字段/未知键/嵌套/数组/重复键/尾部垃圾/空体/空密码/UTF-8 BOM 拒绝；修复后 `\u0001` 等转义控制字符被拒绝（修复前可被接受）；超长体拒绝。`SessionTokens`：issue/verify 成功且账号/版本一致；过期、错误 auth_version、not-yet-valid、篡改 token、null token 均返回 null；auth_version lookup 抛异常时 fail-closed 返回 null。`platform` 包 Java 17 编译 exit 0。
**再后续探针（2026-12-16）：** `LoginFailureTracker(5,900)`：初始允许；4 次失败仍允许；第 5 次失败后被拒；窗口边界在最早失败 +900s 时重新允许；`clear` 后允许。`GrantJson`：合法（含可选 expires）接受；`PLATFORM_ADMIN` 角色、未知角色、负 expires、额外键、缺 siteId、转义控制字符、坏 UUID 均拒绝；revoke 仅接受 grantId+siteId；**修复**：expires 数字溢出的 `ArithmeticException` 现捕获取而返回 null（此前解析器抛运行时异常）；`\u0053ITE_VIEWER` 转义后等价角色可被接受（非缺陷，按 JSON 解码语义）；重复 siteId 拒绝。`CardCode`：生成 27 字符分组码（4×6+3 连字符）、规范化 24 字符且分组/无分组/小写等价；坏分组/字符/长度拒绝；salt 哈希 32 字节且分组等价；lookup HMAC 64 hex 分组等价；200 次生成全唯一。`platform` 包编译 exit 0。
**商业授权探针（2026-12-16）：** `CardIssuanceService`：注入 Insert/KeySource，批量 5 张均成功，记录站点/等级/时长/版本、前缀匹配、hash 与 `CardCode.secretHash(code,salt)` 一致、salt 各异、记录数组防御性拷贝生效；insert 始终 false 时达到重试上限抛 `IllegalStateException`；时长 0、过去过期、批量超 1000、短密钥拒绝。`AdminApprovalTokens`：issue/consume APPROVED，同 token 重放 REPLAY，错误动作/主题/载荷/批准人 INVALID，不同 token 有效，过期 INVALID，自批准拒绝，畸形/null token INVALID，非法动作绑定拒绝。`PasswordHasher`：PBKDF2 格式、正确密码 verify、错误/null/空密码 false、篡改迭代数/盐 false、两次 salt 不同且均 verify、空密码 hash 拒绝（但注意：**验证一次约 210k 次 PBKDF2，尚未与本契约要求 bcrypt cost=12 对齐**）。
**审计与订单探针（2026-12-16）：** `AuditLog`：容量 2 时写入 3 条仅保留 2 条且首条为第 2 条；大写元数据键（如 `VERSION`）规范化后接受——**修复**前校验用小写 key 而存储用原大小写导致 `Map.copyOf` 失败，现已统一小写存储；含 `password=` 值、未知键、卡码模式、空值、空 actor 均拒绝；`\n` 文本字符控制检查通过（仅真实控制字符被拒）。`OrderService`：创建 `CREATED` v1、`PENDING` v2、`PAID` 需 providerRef v3、`mayCredit` 仅 PAID；PAID 不可取消、可退款；`PENDING→PAID` 允许；非法转换返 null；**修复**：同状态转换（如 `PENDING→PENDING`、`REFUNDED→REFUNDED`、`FAILED→FAILED`）此前可自增 version，现同状态返回 null；负金额/非法币种/空幂等键拒绝。`platform` 包编译 exit 0。**仍无真实 PostgreSQL、事务、并发与 TLS/CSRF 验证。**
**订阅状态机探针（2026-12-16）：** `SubscriptionStateMachine`：ACTIVE→GRACE→READ_ONLY→LOCKED 的时间推导正确；`EXPIRE`/`GRACE_EXPIRE`/`RENEW` 版本递增且状态正确；CANCELLED 终态不可 RENEW、LOCKED 不可 RENEW；GRACE 不含 `REDEEM_CARD`、ACTIVE 含；CANCELLED 仍可 `VIEW_DATA`。边界探针发现并修复三处缺陷：(1) `SUSPEND` 未提供 `readOnlyUntil` 时会构造违反 record 不变量的对象并抛 `IllegalArgumentException`，现回退到当前记录的 `readOnlyUntil`，仍缺失则 fail-closed 返回 null；(2) `LOCK` 对已 LOCKED 记录会自增版本，现返回 null；(3) `CANCEL` 对已 CANCELLED 记录会自增版本，现返回 null；`SUSPEND` 对已 READ_ONLY 且窗口不变时返回 null。`platform` 包编译 exit 0。
**授权边界与目录探针（2026-12-16）：** `CsrfTokens`：43 字符 URL-safe token、同值验签 true、不同 token false、null/空/坏 base64/16 字节短 token 均 false、带 padding 变体仍可验签（解码后等值，非缺陷）。`GrantPolicy`：null actor/inactive → `DENY_INACTIVE`；null role → `DENY_PERMISSION`；授予 `PLATFORM_ADMIN` 或 targetSite 为 null → `DENY_SCOPE`；平台管理员可授任意站点角色；站点管理员本站 `ALLOW`、跨站 `DENY_SCOPE`、可授本站 `SITE_ADMIN`；`SITE_VIEWER` 无权授权 → `DENY_SCOPE`；授权过期与空 grant 集合 → `DENY_SCOPE`。`Grant` 不变量：平台角色带 siteId、站点角色无 siteId 均抛 `IllegalArgumentException`；`Role.fromCode` 仅接受精确大写码。`PlatformApiBoundary`（真实 HMAC + 内存 nonce）：正确签名 `ALLOW`；同 nonce 重放 `REPLAY`；篡改 body/换 keyId/超 ±300s 时间戳/账号不匹配/null principal 均 `AUTHENTICATION`；权限不足与跨站均 `AUTHORIZATION`；body 防御性拷贝生效且拷贝后仍验签通过；null body 归一为空数组。`TierCatalog`：按 code 升序、过滤 inactive、ETag 稳定；**修复**：ETag 原先只覆盖 `id:code:revision`，改能力/价格/币种而不 bump revision 时 ETag 不变，缓存会返回陈旧权益——现覆盖 `priceMinor`/`currency`/排序后的能力集合；复测能力/价格/币种变更均改变 ETag、能力顺序无关、同输入稳定；`SITE_SERVICE` 可读目录、跨站 `SecurityException`；非法 code（大写/短横线开头/空/空格/超 65 字符）、价格缺币种、币种缺价格、负价格、小写币种、revision 0、501 条目录均拒绝。`ProjectionCacheFile`：缺失文件 load null；写入后往返一致；版本回退被拒且文件字节不变；错误密钥/篡改密文/篡改元数据/坏 magic/截断均返回 null；损坏缓存阻止后续 store；删除后可重建；目录占位时 load null 且 store false；无 `.tmp` 残留。`platform` 包编译 exit 0。**仍无真实 PostgreSQL、TLS 与浏览器端 CSRF 流程验证。**
**共享密钥被清零缺陷修复（2026-12-16）：** 探针发现 `CardVerificationService.check`、`CardRedemptionService.redeem`、`CardIssuanceService.issue`、`HmacRequestVerifier.verifyAndConsume` 都会把密钥解析器（`KeySource`/`SecretResolver`）返回的数组**就地清零**。当解析器返回的是长期驻留的 keyring 条目（而非每次新建的副本）时，第一次调用后密钥变成全 0，后续所有验签/兑换/发卡都会静默失败——探针 `SHARED_KEY_AFTER_1=false` 复现。现四处均先 `clone()` 再使用与清零。复测：`SHARED_INTACT_AFTER_VERIFY=true`、连续两次验签均 `ACCEPTED`、发卡/校验/兑换/`ProjectionCache.seal`+`unseal` 后共享密钥均保持不变。`CardVerificationService` 其余路径确认：分组码与纯小写等价、错误站点/错误码/null/空白站点/null 输入/版本 0/未知密钥/短密钥/未激活候选/坏 salt 长度/坏 hash 长度/reader 抛异常/前缀不匹配全部 `UNAVAILABLE`。`platform` 包编译 exit 0。
**JDBC 持久化代理探针（2026-12-16，`java.lang.reflect.Proxy` 假驱动，非真实 PostgreSQL）：** `JdbcNonceRepository.consume`：生成正确 `INSERT ... ON CONFLICT DO NOTHING`、绑定 3 个参数、`autoCommit=false → commit → 恢复 true → close`；调用方传入的 digest 数组未被清零；非法 keyId/短 digest/已过期窗口均 `IllegalArgumentException`；插入 0 行（重放）返回 false 且仍提交；SQL 异常时 `rollback` 后原样抛出并恢复 autoCommit。`JdbcGrantStore`：`grant` 写 6 参数且 `PLATFORM_ADMIN`/null site 被拒；`revoke(grantId)` 直接抛 `SQLException` 要求改用 `revokeInSite`；`revokeInSite` 的 SQL 含 `site_id = ?` 作用域且未命中返回 false；`siteMatches` 正常与 null 入参均正确。`JdbcAuthVersionStore`：`currentVersion` 带 `status = 'active'` 过滤、未知账号与 null 返回 0；`revokeAll` 返回新版本、非活跃账号抛 `SQLException`、null 账号抛 `IllegalArgumentException`。`JdbcAuditSink`：9 参数插入、元数据序列化为 `{"version":"3"}`、引号与反斜杠正确转义、null actor 绑定 null、空 action/outcome/traceId、坏 UUID、控制字符元数据均拒绝、DB 异常向外抛（不吞）。`JdbcApprovalReservation.consume`：事务 `autoCommit=false → commit → 恢复 → close`、重放（0 行）返回 false、null/过期拒绝、SQL 异常 `rollback` 后抛出。`JdbcAccountPrincipalResolver.resolve`：活跃账号+1 条站点授权解析成功且角色正确、两条 SQL 且第二条带 `expires_at IS NULL OR expires_at > ?` 与 `Timestamp` 绑定；未知/非活跃/无授权/未知角色/站点角色缺 site/DB 异常均返回 null（fail-closed）；未知角色与已知角色混排时只保留已知；`PLATFORM_ADMIN`（site 为 null）不抛异常。`JdbcTierCatalogReader.parseCapabilities`：**修复** `split(",")` 会丢弃尾部空串，导致 `["a",]`、`[,]`、`[""]` 被静默接受成更短的或空的能力集合；现改用 `split(",",-1)` 并对空元素显式拒绝。复测：`[]`/`["a"]`/带空白的数组/点号能力名仍接受，`[a]`/对象/未闭合/`[1]`/嵌套/尾部逗号/双逗号/空字符串元素/多数组拼接均拒绝，重复能力合并，Unicode 原样保留。**以上全部为假驱动行为验证，未连接真实 PostgreSQL，未验证迁移 DDL、约束、锁与并发。**
**兑换仓储探针与两处修复（2026-12-16，假驱动）：** `JdbcRedemptionRepository` 正常路径 SQL 顺序为 `IDEM → CARD(FOR UPDATE) → SUB(FOR UPDATE) → REDEEM_CARD → INSERT_REDEMPTION → EXTEND → AUDIT`，事务 `autoCommit=false → commit → 恢复 → close`。**修复一**：`EXTEND_SQL` 原先写 `grace_until = NULL` 且只绑定 1 个时长参数，续期后宽限期被清空，与 `CREATE_SUBSCRIPTION_SQL` 建立「到期+宽限」窗口的策略不一致；现改为 `grace_until = GREATEST(now(), expires_at) + make_interval(secs => ?)`，并绑定 `cardDuration` 与 `cardDuration+graceSeconds`（探针实测 `EXTEND_PARAMS=[3600, 4200, <id>]`）。**修复二**：`CREATE_SUBSCRIPTION_SQL` 的 `grace_until` 表达式为 `now() + make_interval(secs => ? + ?)`，此前绑定的是 `graceSeconds, graceSeconds`（即 `grace*2`），现改为 `cardDuration, graceSeconds`，与到期时间一致。**修复三**：卡行 `duration_seconds` 为 0/NULL 或超过 31536000 时此前只判 `<1`，NULL 会被 JDBC 读成 0 已拒绝，但超大值可写出越界订阅；现新增 `MAX_DURATION_SECONDS` 上限并 fail-closed。其余路径确认：幂等重放 `REPLAYED`、请求哈希不符 `IDEMPOTENCY_CONFLICT`、卡不存在/已兑换/已过期/订阅 locked/卡行并发更新 0 行均 `UNAVAILABLE`、插入兑换冲突后回查重放 `REPLAYED`、无订阅时创建成功、创建冲突后回查并续期、审计插入 0 行抛 `SQLException`、非法 digest/请求哈希 `UNAVAILABLE`、外来事务对象 `IllegalArgumentException`、时长 0 与负宽限构造拒绝、重复 commit 抛 `SQLException`、`begin()` 失败关闭连接。**未连接真实 PostgreSQL，未验证 `FOR UPDATE` 行锁、`ON CONFLICT` 语义与并发兑换。**
**订单仓储探针与两处修复（2026-12-16，假驱动）：** `JdbcOrderStore.create` 正常插入 10 参数且返回 `CREATED` v1 `manual_placeholder`；唯一键冲突后回查既有行，参数（tier/金额/币种）一致返回既有订单，金额或 tier 不一致抛 `IdempotencyConflictException`，回查无行抛 `SQLException`。**修复一**：`transition` 原先把调用方传入的 `providerRef` 直接写入，退款等后续转换若传 `null` 会把最初的支付流水号**擦除**；现改为 `null` 时保留库中既有值（显式传新值仍覆盖），实测 `REFUND_PARAMS=[refunded, ref-original, <id>, paid]`。**修复二**：`transition` 设置了 `autoCommit=false` 却**从不恢复**，连接归还连接池时仍处于手动提交模式，后续复用该连接的写入可能永不提交；现用 `finally` 恢复原值（无论提交、回滚、非法转换还是异常路径），实测四条路径均为 `[auto=false, rollback/commit, auto=true, close]`。其余路径确认：缺 providerRef 的 `PAID` 转换返回 false 并回滚；订单不存在返回 false；CAS 更新 0 行返回 false 并回滚；非法转换与自转换返回 false；库中非法 status 抛 `IllegalArgumentException` 并回滚；更新期 SQL 异常回滚后重抛；`char(3)` 币种尾部空格被 `trim`；null 订单 id/target 抛 `NullPointerException`；`create` 为单语句不切换 autoCommit。**未连接真实 PostgreSQL，未验证唯一约束、CAS 竞态与并发。**
**绑定解析与限流探针（2026-12-16）：** `JdbcBindingResolver.resolve`：活跃绑定 + 1 条授权解析成功，两条 SQL 且第二条带 `expires_at IS NULL OR expires_at > ?` 与 `Timestamp` 绑定；**修复**：`site_bindings.site_id` 在 schema 中为 `NOT NULL`，但解析器只判 `account_id` 非空，当数据被手工改为 NULL（或从旧库迁移）时会返回 `siteId=null` 的 `BoundSite`，调用方随后以 null 站点做作用域判断——现同时要求 `siteId` 非空。其余 fail-closed 路径确认：`account_id` NULL、绑定非 active、未知 key、非法 key 格式（且不产生 SQL）、无授权、DB 异常均返回 null。`secretFor`：活跃绑定返回 32 字节密钥；非 active、DB 异常、非法 key 返回 null；返回的是解析器给的副本，修改不会影响调用方持有的密钥。
**限流器并发缺陷修复（2026-12-16）：** `PlatformRateLimiter.allow` 原先用**对象同一性**判断是否被拒（`compute` 返回的引用是否等于 `get` 到的旧引用）。并发下若另一个线程先替换了 map 值，被拒的调用会看到 `result != before` 而被**误判为放行**——实测 400 线程 / limit 100 时出现 `ALLOWED=101`，即限流被击穿。现把放行/拒绝的决定记录在 `compute` 的原子重映射函数内部，不再依赖引用比较。复测：5 轮 × 400 线程、再 25 轮 × 400 线程，每轮均为 `ALLOWED=100`，`WRONG_ROUNDS=0`。其余行为确认：顺序调用 `true,true,true,false`、跨窗口重置、不同地址互不影响、limit 0/10001 与窗口 0/3601 拒绝、null 地址与负时间戳拒绝。
**卡作废/令牌/登录/签名探针（2026-12-16）：** `JdbcCardVoidService.voidCard`：正常路径 `LOCK(FOR UPDATE, 带 site_id 作用域) → VOID → AUDIT`、事务 `autoCommit=false → commit → 恢复 → close`，审计 5 参数；已兑换/已作废/未找到（错站点）/已过期均返回 false 并回滚；`expires_at` 为 NULL 的永久卡可作废；作废行 0 行（并发）与审计 0 行均回滚，审计失败抛 `SQLException`；锁查询失败回滚后重抛；null `traceId` 自动生成、null `actorId` 绑定 NULL（schema 允许）；null 卡 id/站点抛 `NullPointerException`。
`SessionTokens`：签发/校验往返正确、过期、未来 `iat`、authVersion 不匹配、篡改载荷、错 keyId、错密钥、`null`/空/单段/三段/超长/非 Base64URL 分隔符均拒绝；版本查询抛异常时**向外传播**（调用方按 500 处理，非静默放行）；构造校验 keyId 格式、密钥 <32 字节、TTL >900 秒、非整秒 TTL 均拒绝；共享密钥未被改动。
`AdminApprovalTokens`：正常审批 `APPROVED` 且预留仅消耗一次；预留返回 false 时 `REPLAY`；错审批人/错执行人/错动作/错对象/错载荷/已过期/未来签发/篡改签名/`null`/超长 token 均 `INVALID`；自审批（approver == actor）拒绝；动作名大小写、空对象、>256 字符对象、含换行对象、>64KiB 载荷均拒绝；同一输入两次签发 id 不同。
`LoginService`：活跃账号正确口令返回账号与 authVersion、SQL 用 `lower(email) = lower(?)`；错误口令、未知账号（实测约 459ms，与真实账号同量级，时序均衡生效）、`locked`/`closed`/`pending`/`disabled` 状态、authVersion 不匹配均拒绝；版本查询抛异常转 `SQLException`；DB 异常向外抛；null/空白/超长 email 与 null/空/超长口令在**不产生 SQL** 的前提下拒绝。
`PasswordHasher`：同口令两次哈希不同（随机盐）、验证通过、错口令拒绝、格式为 `pbkdf2_sha256$210000$…`、null/空/超长口令拒绝、错前缀/错迭代数/短盐/短验证值/非规范 Base64/段数不足均拒绝；空口令/超长口令/null 哈希输入按预期抛出。
`ResponseSigner`：签名校验往返、状态/响应体/nonce/服务端时间任一不符即拒绝、±300 秒内时钟偏移接受而 301 秒拒绝、null/超长/非 Base64 签名与负 `now` 拒绝；`sign` 对状态码越界、null/超大响应体、null/非法 nonce、负服务端时间均抛 `IllegalArgumentException`；构造时密钥被克隆（构造后修改原数组不影响验签）、<32 字节与 null 密钥拒绝。
**`NonceStore` 性能缺陷修复（2026-12-16）：** `reserveDigest` 原先**每次调用**都执行 `seen.entrySet().removeIf(...)` 全表扫描，单次 O(n)、填满 10 万条整体 O(n²)——探针在填充阶段直接**超时（>180 秒）**，等价于攻击者可用合法 nonce 把监听线程拖死。现改为按调用方时间**每秒最多清理一次**；实测 10 万条填充从超时降至约 1.4 秒，满载时 20 次调用从 330ms 降至 0ms。其余行为确认：首次消费 true、同 key 重放 false、不同 keyId 独立、非法 keyId/null/负时间戳/非 Base64/短 nonce/非规范 Base64 均 false；保留期到期后同一 nonce 可再次消费（`PRUNE_AFTER=true`）；保留期 <600 秒、0、null 拒绝；满载时拒绝新 nonce。
**严格 JSON 与 HMAC 规范化探针（2026-12-16）：** `LoginJson.parse`：正常/带空白/字段顺序颠倒均可解析；空对象、缺字段、重复键、额外键、嵌套值、数组、尾随字符、尾随逗号、空 email/password、超长 email(321)/password(257)、`\u0001` 转义控制字符、原始控制字符、非法转义、未闭合、null/空/超 4096 字节均返回 null；`\u0040` 与 `\"` 正确反转义。`GrantJson.parse`：正常与带 `expiresAtEpochSeconds` 通过；`PLATFORM_ADMIN`（不可经此接口授予）、小写角色、负过期、数字溢出、字符串形式的过期、重复键、坏 UUID、缺 siteId、未知键、经 `\u0001` 注入 UUID 或角色名均返回 null。`parseRevoke` 同构校验。**注**：`GrantJson.string()` 与 `LoginJson` 不同，未拒绝 `<0x20` 的 `\u00XX` 转义，但所有取该值的字段随后都经 `UUID.fromString` 或角色白名单校验，控制字符无法通过——已由 `CTRL_IN_UUID`/`CTRL_IN_ROLE` 实测确认，属可接受的纵深差异。
`HmacSignature.canonicalQuery`：空/null 归一空串；键按字典序排序、值重新百分号编码（`%20`、UTF-8 多字节 `%E4%B8%AD`）、无值键归一 `k=`、非规范编码 `%61` 与规范 `a` 归一为同一结果；`+`、重复键（含编码变体）、空段、`%2`/`%zz`、原始空格、`%FF` 非法 UTF-8、空键均抛 `IllegalArgumentException`。`canonicalString`：方法名转大写、查询参与规范化、null body 归一空 SHA-256；非法方法、相对路径、`..`/`.`（含 `%2e%2e` 编码形式）、双斜杠、内嵌查询串、`#`、反斜杠、空格、坏百分号、负时间戳、非法 nonce、非法 keyId 均拒绝。`sign`/`verify`：往返通过；方法/路径/keyId/密钥任一不符即拒绝；±300 秒边界精确（300 接受、301 拒绝，双向）；null/超长/非 Base64 签名、短密钥、负 `now` 拒绝；查询串顺序无关（`a=1&b=2` 与 `b=2&a=1` 等价）；短密钥与 null 密钥签名抛异常；nonce 22 字符 URL-safe 且互不相同；`sha256Hex` 对空串与 `abc` 与标准值一致；调用方密钥未被改动。

**登录失败跟踪器容量缺陷修复（2026-12-16，Java 17，10 万真实地址）：** `LoginFailureTracker` 原先只在 deque 内部清理过期时间戳，**从不把已空的 deque 从 map 移除**。后果是每个曾经失败过的地址永久占一个槽位，`trackedAddresses()` 只增不减；一旦累计到 `MAX_ADDRESSES=100_000`，`recordFailure` 对新地址直接 `return`——**登录爆破防护彻底失效**。实测：先填充 10 万个地址（失败早已过期），再用一个全新攻击地址连续失败 5 次，`allow()` 仍返回 **true**（攻击者可无限尝试）。修复：`allow()` 在 deque 清空后用 `remove(key,deque)` 移除条目；`recordFailure` 在表满时先回收过期地址。复测：过期后 `trackedAddresses` 从 500 降到 **0**；10 万表满后新攻击地址 5 次失败后 `allow()=false`，且仅跟踪 1 个地址。

同时避免把修复变成新的放大点：**清扫不能用“每秒一次”的时间节流**。第一版按 `nowEpochSeconds` 分秒节流，被探针立即证伪——攻击者递增时间戳即可每次触发 10 万条全表扫描（`200_ATTEMPTS_NEW_SECONDS_MS=2867`），而按挂钟节流又会让回收延迟、重新打开绕过口子（`T2_AFTER_SWEEP=100000`、`ATTACKER_ALLOWED_AFTER_5_FAILURES=true`）。最终改为**按最早到期时间门控**：维护 `nextExpiryEpochSecond`，只有当前时间越过它才清扫，且清扫时重新计算新的最早到期时间。这样清扫恰好在该回收时才发生，既不放大也不延迟。复测：表满且全为存活条目时 2000 次尝试耗时 **1ms**、200 次跨秒尝试 **0ms**；一旦过期立即回收（`T2_AFTER_SWEEP=1`）且防护有效。

并发验证（**注：早先一轮 `CONC_BLOCKED_ALL=false` 是探针逻辑错误**——循环把地址序号写进了失败计数，每个地址只记录 1 次从未达到阈值；修正后）：6400 个地址 × 每个 10 次失败**全部阻塞**；16 线程对同一地址各写 50 次后仍阻塞且只跟踪 1 个地址；`allow` 与 `recordFailure` 混跑无丢失、无异常。窗口语义不变：`maxFailures=2` 时首次过期于 160 秒、第二次于 170 秒，均精确，全部过期后条目被彻底遗忘（`trackedAddresses()==0`）。

**RBAC / CSRF / 卡密编码 / 离线降级 / 审计探针（2026-12-16，Java 17）：**

`PlatformRbac.authorize`：平台管理员对任意站点、任意权限均 ALLOW；站点管理员在**本站点**可 `CARD_ISSUE`、跨站点为 `DENY_SCOPE`；站点运维可 `CARD_READ` 但 `CARD_ISSUE` 为 `DENY_PERMISSION`；站点只读可 `AUDIT_READ` 但不可签发；站点服务仅心跳/读取类；非活跃账号 `DENY_INACTIVE`；已过期授权 `DENY_EXPIRED`、差 1 秒未过期仍 ALLOW；**空授权集返回 `DENY_PERMISSION`**（而非 `DENY_SCOPE`，因为无任何授权时不存在“作用域不匹配”）；仅持有他站点授权返回 `DENY_SCOPE`；站点角色配 null 目标站点 `DENY_SCOPE`，平台管理员配 null 目标 ALLOW。`Grant` 记录拒绝「平台角色带站点」与「站点角色无站点」。`mayManageGrant`：管理员可授站点角色与平台角色；站点管理员可授本站点角色但**不可授 `PLATFORM_ADMIN`**；站点运维不可授权。`GrantPolicy.authorize` 与之一致：null actor 为 `DENY_INACTIVE`、null 角色为 `DENY_PERMISSION`、null 站点与跨站点为 `DENY_SCOPE`。

`CsrfTokens`：43 字符 URL-safe、两次生成不同；正确令牌通过；错令牌、null 任一侧、非 Base64、8 字节短令牌、空串、**同长度篡改 1 位**均拒绝。

`CardCode`：27 字符四段分组（`XXXXXX-XXXXXX-XXXXXX-XXXXXX`）、字符集排除易混淆的 `I`/`O`/`0`/`1`；带连字符与不带连字符两种形式都能 normalize，小写转大写；前缀 4 字符；null/短/错误分组位置/非法字符均拒绝；`secretHash` 32 字节且拒绝 15 字节盐与 null 盐；`lookupDigest` 32 字节、hex 64 字符、拒绝 31 字节密钥、同码同密钥确定、异码异结果；`constantTimeEquals` 正确且 null 安全；**2000 次生成无重复**。

`OfflineDegradation`：默认策略下 0 秒 → `ACTIVE`、301 秒 → `GRACE`、72 小时 → `READ_ONLY`、30 天 → `LOCKED`；投影过期 → `READ_ONLY`；从未同步与缓存损坏 → `CONSERVATIVE`；`now` 早于持久化最大时间、以及 `lastSuccessAt` 在未来 → `CLOCK_ROLLBACK`；`lastSuccessAt` 为 null → `CONSERVATIVE`；`grantsCommercialCapabilities` **仅 `ACTIVE` 为 true**（GRACE 为 false，与既有测试一致）；策略校验拒绝零心跳与 `lockAfter <= disconnectGrace`。

`AuditLog`：容量 3 时保留最新 3 条、null 与空 metadata 均归一为空 map；7 个白名单键（含大写形式）接受，未知键/`password`/`token`/空键拒绝；值校验拒绝控制字符、超 128 字符、空白，以及包含 `password`/`token`/`secret`/`cardcode`/`signature`/`authorization`/`bearer` 的文本；**`VULA7V-WGTUVY`、完整四段卡密、小写形式均被拒绝**（正则 `[A-Z0-9]{6}-[A-Z0-9]{6}` 在 `(?i)` 下命中）；各字段拒绝 null/空白/超长/控制字符；容量 0 与超 100000 拒绝。

`PlatformError`：10 个错误码均有非空且 ≤160 字符的稳定消息，每次 `of` 生成不同 traceId；null code 与 null traceId 抛 `NullPointerException`，空白/超 160 字符/含控制字符的消息抛 `IllegalArgumentException`。

**本轮未发现产品缺陷**；`OFF_GRANTS_COMMERCIAL_GRACE=true` 与 `ERR_NULL_CODE` 两处异常均为探针标签/异常类型预期问题，已核实源码行为正确。

**API 边界与套餐目录探针（2026-12-16，Java 17，未发现产品缺陷）：**

`PlatformApiBoundary.authenticateAndAuthorize`：合法签名请求通过并返回主体与唯一 traceId；同一 nonce 重放 → `Denial.REPLAY`；签名无效 → `AUTHENTICATION`；**resolver 对未知 keyId 返回 null 时 → `AUTHENTICATION`**；认证账户 id 与主体不符 → `AUTHENTICATION`；null 主体与 null 账户 id 均 → `AUTHENTICATION`；权限不足（站点只读尝试 `CARD_ISSUE`）→ `AUTHORIZATION`；时间戳早 1 小时 → `AUTHENTICATION`。`SignedRequest` 的 body 在构造与 getter 两处均克隆，null body 归一为空数组。

**一处重要且正确的语义**：签名验证先于身份绑定与权限校验，因此**权限校验失败时 nonce 已被消耗**——实测同一请求以更高权限重试返回 `REPLAY` 而非 `AUTHORIZATION`。这防止了“先探测权限再复用 nonce”的路径，是更严格的设计。

`TierCatalog.read`：非活跃套餐被过滤、结果按 code 排序、ETag 带引号且长度 66；同一表示在不同时刻 ETag 稳定；**价格变更与能力集变更都会改变 ETag**，而仅展示名变更不影响 ETag（符合“表示语义变更才换 ETag”）；站点只读角色可读目录，非活跃账号被 `PlatformRbac` 拒绝。`Tier` 校验拒绝大写/含空格的 code、空名称、负价格、有价格无币种、有币种无价格、revision 0、非规范能力名；免费套餐（无价格无币种）允许。

**探针自身三处构造错误**（已修正，非产品缺陷）：`nonce` 必须恰为 16 字节规范 base64url 编码，4 字节会被 `HmacSignature` 拒绝；resolver 写成 `k->key` 使任何 keyId 都解析成功，导致“未知 key 被接受”的假象；`TierCatalog.read` 的 `siteId` 为必填非空。

## 站点机器协议端点（2026-12-17 新增）

- `POST /v1/site/authorize`、`POST /v1/site/heartbeat`：站点 key 签名认证，返回
  `{"data":{"authorized","status","serverTime","bindingVersion","graceDays"[,"lastSeenAt"]},"traceId"}`。
  实现位置 `PlatformHttpApi.handleSiteMachine`，装配入口 `api.attachSiteMachine(new JdbcSiteBindingDirectory(ds))`
  （未装配时两条路由返回 404，不会静默放行）。
- 请求体严格解析：`SiteProtocolJson`（上限 2048 字节，未知键/重复键/尾随字节/非法类型一律拒绝），
  符合契约“不可夹带游戏数据”。
- 认证顺序：限流 → 读体 → `HmacRequestVerifier.verifyAndConsume`（签名+时间窗+nonce 原子预占）→ body
  `keyId` 与头部一致 → 目录查绑定 → `siteId` 一致 → 指纹摘要一致 → 授权判定。
  验签失败 401、重放 409、目录无绑定 401、越站或指纹不符 403、体畸形 400。
- **早期拒绝也带响应签名**：处理器在任何可能失败之前先取 `X-BP-Nonce`，因此已签名请求收到的 404/405/
  413/429 同样可验签。这一点是被测试逼出来的：不传 nonce 时 `PlatformClient` 会抛“缺少响应签名”，
  调用方就无法区分「方法不允许」与「传输坏了」。
- 审计动作名 `site.authorize` / `site.heartbeat`，结果取 `ok`/`suspended`/`signature_invalid`/`replay` 等；
  审计器为 null 时静默跳过（既有已知限制）。

## 组装根的路由接线（2026-12-17 新增）

- `PlatformMain.main` 的装配段提取为 `start(plan, dataSource, bindings, tokens, signer)`：`main` 只留环境读取、打印、shutdown hook，装配可被测试直接驱动。分出来的理由是「路由存在」与「路由有 reader」正好在这段分岔——没接 reader 的路由回 404，而部署文档把它列为可用，配置校验完全看不出这种偏差。
- 本轮接上：`attachSiteBindingReader(JdbcSiteBindingStore::listBySite)`、`attachOrderReader(JdbcOrderStore::listBySite)`（`attachSiteMachine` 见上一节）。
- 本轮**故意不接**，并在代码注释里写明原因：`GET /v1/site/subscription` 需要 subscriptions reader，但 `Subscription` 记录在 `read_only` 状态要求 `readOnlyUntil` 非空，而契约的 `subscriptions` 表没有这一列——凭空造一个值等于编造权限到期时间；`GET /v1/site/audit` 需要数据库 reader，接内存 `AuditLog` 会把本进程环形缓冲当成审计链。
- `PlatformAssemblyTest`：脚本化假驱动 + 真实回环 socket。断言 bindings/orders 两条会话路由确实返回存储内容；机器端点确实跑通「验签 → nonce 落库 → 目录查询 → 审计写入」；无效 Bearer 在触库之前就被拒；未接 reader 的两条路由返回 404 而不是编造数据。假驱动按子句匹配语句、不解析 SQL——语法、约束、事务、`now()` 语义仍未验证。
- 会话响应签名的 nonce 回退，以及由此暴露的「未检异常逸出 handler 导致连接重置」缺陷，见威胁模型 F6。

## 授权投影刷新端点（2026-12-17 新增）

- 现在有 `POST /v1/site/refresh`：站点机器身份签名 → `HmacRequestVerifier` → 绑定目录（active 才授权）→
  `SiteSubscriptionCursor`（按 `site_id` + `key_id` 经 binding 的 account 关联）→ `TierCatalog.readForSiteMachine` →
  `SiteProjectionDocument.render` → `ProjectionSignature.seal`。路由走 `attachSiteMachine(directory, secretResolver, cursor)`；
  没接 secret 或 cursor 时返回 503 而非降级成空投影——缺配置不能被误当作「该站点没有订阅」。
- 投影签名密钥是 `ProjectionSignature.deriveProjectionKey(siteSecret)`（HMAC-SHA-256，label `BP-PROJECTION-KEY-V1`），
  不是请求签名密钥、也不是站点原始密钥；因此一个请求签名无法伪装成投影。站点侧对应 `PlatformProjectionSource`，
  它把 `PlatformClient` 的签名请求与 `SiteHeartbeatClient` 的验签串起来，并**不自己算密码学**。
- 「没变化」不返回 304：304 不会刷新 `valid_until`，键控一旦收到 304 就会在 15 分钟后无声过期。改为 200 +
  `notChanged:true` + 重新签发的 metadata/签名，只是省略 `projection` 正文；服务器仍对同一份正文重算签名。
  `notChanged` 由三版本游标全等或 `If-None-Match` 命中（支持弱校验符与列表）触发，且**不会**因为只有部分游标相等就省略正文。
- 游标下限沿用 `ProjectionCache.Metadata` 的约束（binding/subscription ≥1、tierRevision ≥0）；目录为空时 tierRevision=0
  是合法值而不是「未知」。没有订阅行时 `subscription:null` 且版本取 1，这是「未订阅」的可表示形态。
- 机器路径没有 RBAC 主体，`readForSiteMachine` 的跳过 RBAC 在注释里写明理由；这是契约里「授权心跳严格限于绑定 key」的直接结果。
- `SiteProjectionDocument` 的正文不含有效期字段，因此 ETag = `sha256(正文)` 对同一版本内容稳定；正文里的 tiers 按 code 再按 id
  排序、capabilities 排序（JDK 不可变集合会随机化迭代顺序）。tier 名称等自由文本按 JSON 规则转义，因此 `"专业版"` 与
  引号都能原样往返。
- 本轮**接线**：`GET /v1/site/audit`（`JdbcAuditReader`，见下节）与 `GET /v1/site/subscription`
  （`JdbcSubscriptionReader`，见再下节；依赖契约增补 §13 的 `read_only_until` 列）。
  refresh 机器路径同日起读五列（含 `s.read_only_until`），投影正文 `version` 升到 2 并新增
  `subscription.readOnlyUntil`；`Row` 复刻迁移 002 的约束，坏行按游标语义降为「无订阅」而非编造边界。
- 证据：`SiteRefreshEndpointTest` 8 项（真实 `PlatformHttpApi` + 真实 `PlatformClient` + 真实 `SiteHeartbeatClient`，
  覆盖验签、密钥分离、游标/ETag 省略正文、篡改 metadata 后解析成功但验签失败、suspended 不下发投影、未接线 503、
  405/401/400/403 守卫、无订阅取版本下限），`SiteProjectionDocument` 确定性/转义、`JdbcSiteSubscriptionCursor`（假驱动，
  SQL 形状与绑定参数）、`SiteProtocolJson.parseRefresh`、`JsonValues` 严格 JSON、`ProjectionSignatureDerivationTest`
  （含钉住的派生向量）。`PlatformAssemblyTest.refreshRouteIssuesAProjectionTheAssembledKeyCanVerify` 把 refresh 拉到组装根层面：
  假驱动新增 `FROM subscriptions s JOIN site_bindings b` 与 `FROM tiers WHERE active = TRUE` 两条语句，并补上 `wasNull()`
  追踪（`JdbcTierCatalogReader` 用 `getLong`+`wasNull` 判空价，桩不记录上一列会把 NULL 价格读成 0）。
- **变异对照**：把 `PlatformMain` 的三参 `attachSiteMachine` 改回一参后重编译运行，全套 222 项中**恰好**只有组装根那条
  refresh 用例失败，响应为 503 `INTERNAL_ERROR`，其余用例不受影响；随后按 SHA256 校验还原源文件并重新编译复绿
  （58 类 / 222 项 / 0 失败）。这条对照证明该用例不是恒真断言：它确实依赖装配把 secret 解析器与 cursor 接上。
- **仍没有真实 PostgreSQL**：`JdbcSiteSubscriptionCursor` 只在假驱动下校验了语句文本与绑定参数。

## 绑定生命周期与待绑定记录的可见性（2026-12-17 新增）

- `SiteBindingWriter`（接口）+ `JdbcSiteBindingStore.insert/switchStatus`：创建**不覆盖**（`ON CONFLICT DO NOTHING`，
  覆盖 `site_id` 与 `key_id` 两个唯一约束），状态变更是 **compare-and-switch**（`WHERE site_id=? AND key_id=? AND
  status=? AND version=?` + `version = version + 1`），返回受影响行数，0 行=有人抢先。可选列（`fingerprint_digest`、
  `bound_at`）为 null 时**从语句里删掉**而不是绑未定型 NULL：PostgreSQL 会拒绝无类型的二进制/时间参数，
  `COALESCE(?, col)` 写法把这点藏起来。`last_seen_at` 不在写语句里——它是心跳的证据，管理动作不能伪造。
- `BindingLifecycle`：`create/activate/suspend/revoke`，规则是三条：转移必须由**当前存储行**的状态许可（`revoked` 终态，
  旧界面的请求只能拿到 `STALE`）；**激活要求密钥材料存在**（`secretResolver` 返回 null、短于 32 字节、或抛异常都拒绝——
  激活一个永远无法验签的绑定只会产生无声的 401）；`FINGERPRINT_INVALID` 在任何写入之前判定（必须是小写 32 字节 hex）。
  密钥字节用后立即清零。`bound_at` 由调用方传入（审计时间戳），`updated_at` 交给数据库时钟。
- 修掉的缺陷见威胁模型 **F8**：待绑定记录（`account_id`/`bound_at` 为 NULL）此前在三条读路径里被当作损坏行丢弃。
- 幂等性没有单独的键：create 靠 `site_id`/`key_id` 唯一约束（重放得到 409），状态变更靠 body 里的 `version`（重放得到 409），两者都不会重复生效。

- **管理端点已接**：`POST /v1/site/bindings:create|activate|suspend|revoke`（`PlatformHttpApi.handleBindingAdmin`）。
  会话鉴权 + 角色校验，刻意**不**接受站点 HMAC 密钥：站点密钥证明的是身份而非权限，泄漏一把站点密钥不应能把自己的
  绑定重新激活。`create` 只允许平台管理员（新站点的账户此刻还没有该站点的任何授权，站点管理员判定必然失败），
  其余三个允许平台管理员或**该 body 里那个站点**的站点管理员。body 必须带操作员读到的 `version`，不匹配即 409，
  于是一次过期的「激活」点击不会覆盖已经发生的撤销。未装配 writer → 503（不是 404：路由存在，缺的是这次部署）。
  请求体解析走新的 `FlatJson`（严格扁平对象：无重复键、无嵌套、无负数/前导零、UTF-8 必须可解码）+ `BindingJson`
  的字段校验（key_id 形状、UUID、`graceDays≤365`、`version≥1`、指纹必须是 32 字节小写 hex）。
  测试：`PlatformAssemblyTest` 4 项（真实装配 + 有状态假驱动：401/405/404/400 门槛、平台管理员门槛、
  创建→列表可见→激活→过期重放 409 且不写、撤销终态）与 `BindingAdminRouteTest` 5 项（writer 未装配的 503、
  密钥缺失的 503 且不发 UPDATE、成功后渲染新行、body 站点决定改哪一行、畸形 body 一律先拒后写）。
  **变异对照**：把角色判定改成恒真后重编译，248 项中恰好 `bindingCreateNeedsAPlatformAdministrator` 失败，
  其余全绿，按 SHA256 还原源文件复绿。

## 审计轨迹读路径（2026-12-17 新增）

- `AuditReader` 接口（`platform.audit`）把「选一页」的所有权交给数据源：内存 `AuditLog` 用 `snapshot()` +
  `AuditJson.render` 过滤分页，数据库用 `count(*)` + `LIMIT/OFFSET`。两条路径最终都走同一个
  `AuditJson.renderWindow`，所以响应形状不会随数据源漂移（有用例逐字节比较两者对同一窗口的输出）。
- `JdbcAuditReader`（`platform.persistence`）：两条语句都带 `site_id = ?` 绑定参数；`before` 是该站点
  **时间线（oldest-first）里的位置**，`-1` 表示最新一页；`ORDER BY created_at ASC, id ASC` 用随机 UUID 破平，
  至少让同一次数据库状态下的翻页边界可复现（真实并发下仍可能移动，见阶段 8 的读一致性说明）。
- **存储故障一律向外抛**：审计读路径上「这个站点没有事件」和「audit_events 读不出来」是两个不同的事实，
  把后者渲染成空页面等于替操作员宣布「无异常活动」。这与绑定读路径的 `catch -> null` 相反，理由见威胁模型 **F9**。
- `safe_metadata` 用 `com.blockpivot.platform.json.FlatJson`（本轮从 `platform.http` 提到独立包，因为持久层
  也需要）解析：只接受扁平字符串对象、键必须在白名单内；解析失败**丢元数据不丢行**——一行审计记录比它的
  装饰重要。
- `PlatformMain` 只接持久 reader，**不接**进程内的 `AuditLog`：把环形缓冲当作「审计轨迹」会漏掉这个进程之外
  发生的一切。没有任一来源时路由 404，而不是返回空页。
## 订阅投影读路径（2026-12-17 新增）

`GET /v1/site/subscription` 之前 404 不是遗漏，而是没有可信的数据来源：`SubscriptionStateMachine.Subscription`
要求 `READ_ONLY` 必须带截止时刻，而库里没有那一列——接上就只能编。契约增补 §13 与 `002_subscription_read_only_until.sql`
补上列与约束后，`JdbcSubscriptionReader` 才接线：

- **「站点的订阅」到底指哪一行**：`subscriptions` 唯一在 `(site_id, account_id)`，一个站点可有多个账户的订阅。
  读路径沿 refresh 游标同一原则，经站点绑定**联到绑定账户**（`ON b.site_id = s.site_id AND b.account_id = s.account_id`）。
  `site_bindings.site_id` 唯一 → 至多一行 → 不需要也不能写 `ORDER BY`（有 ORDER BY 就意味着在用「任选一行」掩盖歧义）。
  `account_id IS NULL` 的待绑定行匹配不到任何订阅，这正是正确答复。
- **不按 `b.status` 过滤**：机器游标必须 `active`（那是一次授权判定），运维查看被暂停站点的订阅是合法需求，授权由 RBAC 承担。
- **坏行报错而不是当成「没有订阅」**：这与游标的选择相反，且是刻意的。游标把坏行降为「无订阅」是因为少发一份投影对站点是安全降级；
  运维读路径如果把一个真实存在却自相矛盾的行（`read_only` 没有期限、`grace` 没有宽限、`version` 为空）渲染成 404，
  就是在告诉运维「这个站点没有订阅」，掩盖数据已损坏。因此这类行写一条 `BLOCKPIVOT_SUBSCRIPTION_ROW_INVALID`（只含站点 id
  与固定原因串，不含行内容）并抛错 → 路由 500。这条不对称连同审计侧一起记在威胁模型 **F9**。

## 机器投影携带只读期限（2026-12-17 新增）

- `SiteSubscriptionCursor.Row` 现为 `(status, expiresAt, graceUntil, readOnlyUntil, version)`，并在紧凑构造器里
  复刻迁移 002 的两条规则：`read_only` 必须带期限、期限不得早于 `expires_at`（后者也挡住 002 之前写入的旧行）。
  **为什么不复用 `SubscriptionStateMachine.Subscription`**：它要求 `id`（机器投影不需要）、要求 `state` 枚举
  （游标只有文本列），且它在不变式被违反时抛异常——心跳循环要的是「这一行不能展示就当作没有」，
  而不是让一次 refresh 变成 500。两处校验因此必须同义但不能同类。
- 游标把坏行降为 `null`（站点少一份投影 = 安全降级），运维读路径把坏行报错（对人说「没有订阅」= 错误信息）。
  这组相反的选择是刻意的，两侧 Javadoc 互指，威胁模型 **F9** 记录理由。
- 正文形状：字段恒在、值可为 `null`，因此 `status` 不改变 JSON 形状；ETag = `sha256(正文)` 会因新增字段
  变化一次，站点按原字节验签，无需客户端改动。

## 尚缺

真实 PostgreSQL 集成与并发验证（所有 JDBC 断言只在假驱动下校验语句形状与绑定参数，`PlatformMain` 装配也只在假驱动下跑过真实 socket）、migration runner（`002` 与 `001` 一样只是落盘的文件，没有执行器，`DO $$` 幂等块未在真实 PostgreSQL 上跑过）、
卡密兑换与订单的跨表事务落库验证、
站点侧不解析投影正文，因此 `read_only_until` 尚未进入 `OfflineDegradation` 的判定输入（阶段 6）、
订阅写入侧尚未产生 `status=read_only` 的行（状态机有、落库无，`read_only_until` 目前靠运维手工维护，见契约 §13 与阶段 5）、
TLS 终止与证书策略、密钥轮换双 key 窗口的运行验证、备份恢复演练。阶段仍为原型，不宣称生产就绪。
