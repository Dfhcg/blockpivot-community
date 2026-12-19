# BlockPivot 威胁模型复核（2026-12-17）

阶段 8 待办之一是「威胁模型复核：现有模型把『代理被攻陷』『平台进程被攻陷』『数据库管理员误操作』列为范围外，需在真实部署前重新评估」。本文是该复核。

**方法**：逐条对照代码实现与 `deploy/README.md` 的假设，记录控制措施、验证状态与残余风险。这是**代码审阅与已执行探针的汇总，不是渗透测试**，也没有在真实部署环境上运行。

## 1. 资产

| 资产 | 位置 | 泄漏后果 |
|---|---|---|
| 站点 HMAC secret | 平台 KMS 隔离存储，表内仅 `key_id` | 可伪造任一站点请求 |
| 账户口令哈希 | `accounts` 表 | 离线破解后可登录管理界面 |
| 会话令牌 | 客户端内存 | 在 TTL 内冒充该账户 |
| 卡密明文 | 仅在生成响应中出现一次 | 盗用卡密兑换订阅 |
| 卡密摘要 | `cards` 表 | 离线碰撞/穷举风险 |
| 订阅状态与版本 | `subscriptions` 表 | 篡改可延长或剥夺服务 |
| 审计日志 | `audit_events` 表 | 抹除可掩盖入侵 |
| 硬件指纹摘要 | `site_bindings.fingerprint_digest` | 仅摘要，不可逆；原始标识不落库 |
| 投影缓存 | 站点本地加密文件 | 篡改可伪造能力集 |

## 2. 信任边界

1. 浏览器/站点客户端 → Caddy（TLS 终止）→ 平台回环监听
2. 平台 → PostgreSQL（仅本机/可信网络可达）
3. 站点服务 → 平台（HMAC 签名 + Bearer 会话）
4. daemon → 桥接插件（本地会话 + 能力协商）
5. 人工管理员 → 平台管理 API（强认证 + 双重确认）

## 3. 范围内威胁与控制对照

| 威胁 | 控制 | 验证状态 |
|---|---|---|
| 网络攻击者窃听/篡改 | 假设 TLS 在代理终止；响应带 `X-BP-Response-Signature` 与 `X-BP-Server-Time` | **未验证**：仓库内无 TLS/证书/握手代码，无 Caddy 可执行文件 |
| 伪造或重放站点请求 | `HmacSignature` 签名（±300 秒时钟窗）+ `HmacRequestVerifier` 原子 nonce 预占（nonce 过期 600 秒）；未知 key 与签名错误统一返回 `INVALID`，不泄露是哪一项失败；secret 克隆后擦除 | 单元测试与假驱动覆盖；**未在真实 PostgreSQL 上验证唯一约束的原子性** |
| 伪造平台响应 | 平台侧 `ResponseSigner` 对 status/body hash/nonce/serverTime 签名；站点侧 `PlatformClient` 对每个响应验签，不匹配即拒（F1 已闭合） | 端到端 15 项测试（含正负对照）；**残余**：响应密钥全局单一、每站点独立派生未做，且真实 TLS/证书策略校验仍无代码 |
| 越权访问其他站点对象 | 站点范围只取 `X-BP-Site-Id`；查询串仅作一致性检查，不一致即 403；`JdbcSiteBindingStore` 把 `site_id` 直接写进 `WHERE`；`JdbcOrderStore` 同理；查询后再复核一次 | 端点探针覆盖（跨站点 403、站点 B 数据不泄漏） |
| 授权过期后仍被当作有效 | `PlatformRbac` 区分 `DENY_EXPIRED` 与 `DENY_PERMISSION` | **本轮之前存在真实缺陷，已修复**：两个 JDBC 解析器把 `expiresAt` 硬编码为 `null` 并在 SQL 中过滤过期行，导致 `DENY_EXPIRED` 分支永远不可达 |
| 缓存篡改 | `ProjectionCache` 使用 AES-256-GCM，AAD 绑定 8 个元数据字段；写入为同目录临时文件 + fsync + 原子重命名（POSIX 0600 可用时设置） | 探针覆盖：任一元数据被改即解密失败；版本回滚被拒且旧缓存保持完整 |
| 时钟操纵 | `HmacSignature` ±300 秒窗；`ResponseSigner.verify` 窗口 300 秒；`SiteHeartbeatClient` 检测 `now` 早于 `lastSuccessAt` → `CLOCK_ROLLBACK`；`OfflineDegradation` 用持久化的最大时间 | 探针覆盖（回拨被拒且 `lastSuccessAt` 不回退） |
| 暴力破解登录 | `LoginFailureTracker`（5 次 / 900 秒）；`AddressRateLimiter`；`PlatformRateLimiter` | 单元测试覆盖；**未做真实压力测试** |
| 跨站请求伪造（CSRF） | 当前管理 API 用 `Authorization: Bearer`，非环境凭据（cookie），浏览器不会自动携带 → 经典 CSRF 不可利用。`CsrfTokens`（32 字节 CSPRNG + 恒时比较）为将来 cookie 传输预留 | **未接入路由**；若改为 cookie 传输必须同时接入 double-submit |
| 跨站脚本（XSS） | 十个页面全部用 `textContent`/`createElement`，无 `innerHTML`/`innerHTML` 等价物；无内联事件处理器 | 静态审计 476 项跨十页 |
| 审计日志被网页渲染为 HTML | 审计与订单 JSON 通过 `AuditJson.quote` 转义控制字符；页面只写 `textContent` | 单元测试 + 静态审计 |
| 密钥/凭据泄漏进仓库 | `tools/SecretScan.java`（10 类规则，扩展名白名单含 `pem/key/crt/cer/p12/pfx/jks/env/ini/cfg`） | 全仓扫描 0 命中；**带阳性对照**——首次 CLEAN 时发现 `.pem` 被整体跳过，补白名单后阳性对照 8 项全部检出 |
| 备份恢复引入已撤销权限复活 | `tools/RestoreVerify.java` 六项检查之一「`revoked_at` 位于未来」 | 假驱动验证 33 项；**无真实 PostgreSQL 演练** |
| 依赖供应链 | `build.gradle` 声明 `jackson-databind:2.18.2`（runtime）与 `junit-jupiter:5.11.4`（test）。**这是真实的第三方依赖**，仓库未内联实现；`Router`/`BridgeRouter` 有 8 处 `com.fasterxml` 导入 | **未执行 Trivy/Grype/Semgrep 等扫描器；无 SBOM；未核对传递依赖树**。jackson-databind 有大量历史反序列化 CVE，因此该项不是可选项 |

## 4. 发现

### F1（新增）：响应签名只有生产方，没有消费方

`ResponseSigner` 在 `PlatformHttpApi` 里被用来写 `X-BP-Response-Signature`，但仓库主源码中**没有任何代码调用 `ResponseSigner.verify`**——唯一调用方是它自己的单元测试。站点侧的投影同步走的是另一条路径（`ProjectionSignature` 对投影明文与元数据签名，`SiteHeartbeatClient` 确实调用了它的 `verify`）。

后果：投影路径受保护；**其余普通 API 的响应签名目前是装饰性的**。如果部署方以为站点会校验这个头，那是误解。补救方向：在站点 HTTP 传输层接入 `ResponseSigner.verify`，或明确记录该头仅为将来保留。

**机械证据**（`CallerScan`，而非人工阅读结论；本轮补上组装根后重跑）：扫描 93 个 `src/main` 文件与 10 个页面，结果为
`RESPONSESIGNER_INSTANTIATIONS_IN_MAIN=1`、`RESPONSESIGNER_VERIFY_CALLS_IN_MAIN=0`、
`PROJECTION_SIGNATURE_VERIFY_CALLS_IN_MAIN=1`。

复核当时的实测值是 `INSTANTIATIONS=0`（主源码连一个 `ResponseSigner` 都没有，默认部署下这个响应头根本不会出现）。本轮的 `PlatformMain` 把它推进到 1：**平台现在确实会签名**，但当时**整个仓库仍然没有任何代码验签**——F1 的实质未变，只是从「头不会产生」变成「头会产生、无人校验」。

### F1 已闭合（同日，第二轮）：站点侧验签消费者

新增 `com.blockpivot.site.PlatformClient`——站点侧的已签名 HTTP 客户端，它对**每一个**响应执行
`ResponseSigner.verify(status, body, 本次请求 nonce, serverTime, signature, 本地 now)`，不匹配即抛
`ResponseRejected`，**调用方拿不到未经校验的字节**。它同时覆盖：请求签名（`X-BP-Key-Id`/
`X-BP-Timestamp`/`X-BP-Nonce`/`X-BP-Content-SHA256`/`X-BP-Signature`）、每次调用使用新 nonce、
响应体硬上限 2,000,000 字节（与 `ResponseSigner` 可签名上限一致）、非回环地址拒绝明文 http。

重跑 `CallerScan`（这次按**类型解析变量名**再匹配调用，而不是匹配固定变量名——旧写法会把
`sessionTokens.verify()` 误算成响应验签，也会漏掉变量名不同的真实消费者）：
`HEADER_PRODUCING_FILES=1`、`RESPONSESIGNER_INSTANTIATIONS_IN_MAIN=2`、
`RESPONSESIGNER_CONSUMER_FILES=[PlatformClient.java]`。

**证据强度**：`PlatformClientTest` 15 项，其中**正负对照成对出现**——
`tlsOnlyModeAcceptsWhatSignedModeRejects` 用同一个「签名覆盖 A、实际发送 B」的服务器证明：
关掉验签时篡改体能通过、开启验签时被拒。没有这条对照，所有拒绝测试都可能只是脚本本身坏了。
其余拒绝路径包括错误密钥、nonce 不符、server time 超出 ±300 秒、缺签名头、缺时间头、超量响应体；
happy path 打在**真实 `PlatformHttpApi`** 上（由生产用的同一个 `HmacSignature.verify` 判定请求），
不是自定义桩。

**残余（重要）**：验签密钥仍是**全局单一对称密钥**——所有站点共享同一把响应签名密钥，任一站点可伪造
「平台」响应给**其他站点**（若它能诱导对方走自己的通道）。契约未强制每站点独立，且跨站注入需要额外
通道，因此记为设计取舍而非缺陷；**若要消除**，应按 `key_id` 派生每站点响应密钥（例如
`HMAC(siteSecret, "BP-RESPONSE-KEY-V1")`），使平台侧 `sendResponse` 依请求绑定的 key 选择签名器。

### 机器端点的认证取舍（2026-12-17，随 `POST /v1/site/authorize` / `heartbeat` 引入）

为让**被停用的站点**拿到“已认证但未授权”的明确答复（契约要求 authorize *返回授权状态*），
`JdbcBindingResolver.secretFor` 不再按 `status` 过滤密钥——即 `suspended`/`revoked` 的密钥仍能完成
**验签**。这不是授权放宽，取舍点如下，且每一条都有用例锚定：

| 潜在担忧 | 现有约束 | 锚定用例 |
|---|---|---|
| 非活动 key 获得能力 | 验签≠授权：目录返回状态，`authorized:false`；tiers 路径仍需 `resolve()` 且其要求 active | `suspendedBindingIsReportedNotAuthorisedAndNeverTouched` |
| 非活动 key 刷新“在线”印象 | `UPDATE` 在 SQL 里带 `status = 'active'`，Java 层不补救 | `heartbeatUpdatesOnlyActiveRowsScopedBySiteAndKey`、`heartbeatReportsFalseWhenNoActiveRowChanged` |
| 用截获请求冒充另一绑定 | body `keyId` 必须等于**已签名**头部 `keyId`；签名覆盖整个 body | `bodyKeyIdMustEqualHeaderKeyId`、`tamperedBodyBreaksTheRequestSignature` |
| 重放已花掉的请求 | nonce 原子预占，二次同 nonce → 409 | `reusesOfOneSignedRequestAreRejected` |
| 有密钥无绑定的幽灵 key | 目录查不到即 401，不放行 | `knownSecretWithoutBindingFailsClosed` |

**残留代价（诚实记录）**：非活动密钥仍消耗 nonce 存储槽位并占用限流额度，等于把一次数据库查询的开销
暴露给任何持有效旧密钥者；量级小（每次请求一行 nonce + 一次 `findByKeyId`），且这类密钥本就该被运维轮换
掉。若日后要消除，可在 `secretFor` 之外增加“授权层专用”的密钥解析，让 authorize 用可返回非活动状态的
独立解析路径。

### F5（新增，阻塞部署）：平台没有组装根 —— **本轮已闭合**

复核时 `src/main/java/com/blockpivot/daemon/http/DaemonMain.java` 是**全项目唯一的 `main()`**，
`build.gradle` 里也是 `application { mainClass = 'com.blockpivot.daemon.http.DaemonMain' }`。
`com.blockpivot.platform` 包下没有任何入口类，`PlatformHttpApi` 的 6 个构造器重载没有一处被生产代码调用。

后果当时是真实的：平台从未被组装成可运行进程，"平台监听仅回环"、"Caddy 反代到平台"只是纸面配置；
`PlatformRateLimiter`、`SessionTokens`、`HmacRequestVerifier`、`ResponseSigner` 与各 `Jdbc*` 持久层之间的
接线方式、缺配置时的失败行为，全都没有被任何代码固定下来。

**本轮新增 `com.blockpivot.platform.PlatformMain` 与 `DriverManagerDataSource`**，并让它 fail closed：

| 规则 | 行为 |
|---|---|
| `BP_DB_URL` / `BP_DB_USER` / `BP_DB_PASSWORD` | 必填；URL 必须以 `jdbc:` 开头；空白值等同缺失 |
| `BP_BIND` | 默认 `127.0.0.1`；非回环地址一律拒绝，除非显式 `BP_ALLOW_NON_LOOPBACK=true` |
| `BP_SESSION_SECRET_HEX` / `BP_RESPONSE_SIGNING_SECRET_HEX` | 必须是偶数长度合法 hex 且 ≥32 字节；解析出的副本用毕擦除 |
| `BP_SESSION_KEY_ID` | 必须匹配 `[A-Za-z0-9._-]{1,64}`，`../etc/passwd` 这类值被拒 |
| `BP_SESSION_TTL_SECONDS` | 上限 900，与 `SessionTokens.MAX_TTL_SECONDS` 一致；超出即拒绝启动 |
| `BP_SECRET_PROVIDER` | 必填且只能是 `file`/`env`/`kms`；`kms` 会**明确报错**而不是静默返回空密钥 |
| `env` provider | 需要额外的 `BP_ALLOW_ENV_SECRETS=true`，因为环境变量会进入子进程与 core dump |
| `file` provider | `BP_SECRET_DIR` 必须是存在且可读的目录，否则启动失败（而不是变成一片认证拒绝） |

组装根同时补上了此前**没有任何实现**的 `GrantOperations` 接线（`JdbcGrantStore` 并未声明该接口），
并把 `JdbcAuditSink.append(UUID, AuditLog.Entry)` 适配到 `AuditRecorder.record(7×String)`。

**证据**：`ComposeProbe` 38/38；真实进程启动路径 6 例（合法 dry-run 退出码 0 并打印
`BLOCKPIVOT_PLATFORM_DRY_RUN_OK`；`0.0.0.0` 无 opt-in、缺 `BP_SECRET_PROVIDER`、`kms`、过短密钥、
越界端口全部以退出码 **2** 拒绝）；`PlatformMainTest` 10 个测试已进入常设套件
（当前 **48 类 / 133 测试 / 0 失败**）。

**仍未验证**：`api.start()` 之后真实绑定与请求处理路径没有跑通——那需要一个可连的数据库，
而 `DriverManagerDataSource` 在没有 JDBC 驱动时会在 `getConnection()` 失败。dry-run 覆盖到配置与
组装，不覆盖监听。

### F2（既有，未变）：口令哈希不是契约要求的 bcrypt cost=12

`PasswordHasher` 是 PBKDF2-HMAC-SHA256、210,000 次迭代。它在源码注释里已被标注为"生产前需切换"，但契约目标是 bcrypt cost=12。这不属于"缺陷"，属于**未完成项**：应在部署前决定是切换算法还是修订契约并记录理由。

### F3（本轮已修复）：授权过期被当作永久有效

见上表。修复后过期授权解析出 `DENY_EXPIRED`；五次独立 JVM 运行验证授权顺序稳定（`UNIQUE=1`）。

### F4（观察）：`Set.of`/`Set.copyOf` 的迭代顺序跨 JVM 随机

本项目连续在四处（`SubscriptionJson`、`PlatformRbac.Principal`、`SubscriptionProjection`、`CapabilityPolicy.negotiate`）发现同一根因。已全部改为排序集合，并用跨进程重复运行 + 多输入排列断言钉住。**这类缺陷单次运行内完全正常，只有跨进程才暴露**，因此常规单进程测试无法发现。

### F6（本轮发现并闭合）：会话认证路由的响应不签名；修它时又发现异常逸出会切断连接

**发现方式**：为了让「路由到底接没接 reader」不再靠读源码判断，本轮把 `PlatformMain` 的装配段提取为 `start(plan, dataSource, bindings, tokens, signer)`，并用 `PlatformAssemblyTest`（真实回环 socket + 脚本化假驱动）驱动它。测试里「会话路由响应没有 `X-BP-Response-Signature`」这条断言把一个协议空洞固定了下来：

`sendResponse` 只在 `requestNonce != null` 时签名。四条会话路由（`/v1/site/bindings`、`/v1/site/orders`、`/v1/site/subscription`、`/v1/site/audit`）认证来自 Bearer 会话，没有 HMAC 信封，也就没有信封里的 nonce，于是全部传 `null`——它们返回的恰是契约第 8 节要求可验签的敏感数据。

**修复**（收在 `PlatformHttpApi.sendResponse` 一处）：`requestNonce` 为空时回退读取请求头 `X-BP-Nonce`。这把响应绑定到发起它的那次请求，抓到的已签名响应无法重放到后续请求。但它**不是请求认证**：没有任何东西证明这个 nonce 是谁发的，所以它只在 TLS 通道内提供绑定，也不替代 HMAC 路径上已验证的信封 nonce。

**修复过程中引入并随即修掉的真实缺陷**：`ResponseSigner.canonical` 只接受「16 字节、无填充、规范 base64url」的 nonce，其余值抛未检异常。回退逻辑起初只做长度与可打印字符检查，于是任意 `X-BP-Nonce: short` 会让 `sign()` 抛异常，异常从 `HttpHandler` 逸出后 JDK `HttpServer` 直接重置连接——客户端拿到的是 `HTTP/1.1 header parser received no bytes`，而不是任何响应。**任何能发一条请求头的客户端都能把会话路由打成断连**。修法：回退前先问新增的 `ResponseSigner.isSignableNonce`，并在签名周围加未检异常兜底，使异常最多降级为「不签名」，绝不吞掉响应。

**证据**：`PlatformAssemblyTest` 5 项 + `ResponseSignerTest.signableNoncePredicateMatchesWhatSignRejects`。后者断言谓词的拒绝集合与 `sign` 完全一致（`null`、空串、短串、带填充、15 字节）；前者用五条畸形头断言「200 + 无签名 + 仍有 `X-BP-Server-Time`」，再用规范 nonce 断言验签通过，并带两个阳性对照（改一个字节、换 nonce 都必须验签失败）。

**残留**：站点侧 `PlatformClient` 总会发送规范 nonce，但阶段 7 的页面不直连平台，验签消费者仍只有 `PlatformClient`；会话路由的签名不覆盖方法/路径/请求体，绑定强度低于 HMAC 路径。

### F7（新增，设计期规避，非既有缺陷）：refresh 端点的三个「看起来更简单」的做法

`POST /v1/site/refresh` 是站点缓存的唯一授时来源，这里记下三个曾被考虑、但会让安全属性静默退化的做法，及最终选择：

1. **用 304 表示「没变化」**：304 不携带新的 metadata，站点手里的 `valid_until` 不会推进；只要服务端连续返回 304，一个健康站点会在 15 分钟后进入只读。选择 200 + `notChanged:true` + 重新签发的 metadata/签名，只省略正文。ETag 只对内容（不含有效期）取 hash，所以在续期时保持稳定。
2. **投影签名复用请求签名密钥**：机器请求的 HMAC 覆盖 `method|path|body|nonce`，若投影也用同一把密钥、同一 canonical 输入（`ProjectionSignature` 的输入不含 method/path），两个签名就处在同一可信域里。选择 `ProjectionSignature.deriveProjectionKey(siteSecret)`（HMAC-SHA-256 + 域分隔标签 `BP-PROJECTION-KEY-V1`），站点与平台共用同一函数；测试用「原始密钥验投影必须失败」作为阳性对照，防止两边悄悄用回原始密钥。
3. **缺配置时降级成「无订阅」**：若 cursor 未接、密钥查不到，返回一个 `subscription:null` 的正常投影，站点会把它当作权威结果缓存。选择返回 503 `INTERNAL_ERROR`——「没有配置」与「该站点没订阅」必须在响应上可区分，否则一次部署失误会静默取消全部付费能力。

**残留**：`read_only_until` 已落库（契约增补 §13 + `002` 迁移）并被运维读路径使用，且 refresh 机器投影正文亦已携带该列（正文 version 2）；订阅写入侧尚不产生 `read_only` 行，该列目前靠手工维护；refreshed 投影的消费端只有站点侧代码，浏览器页面仍不直连；真实 TLS 下 `derived key` 与站点密钥的配置/轮换流程未演练。

### F8（本轮发现并闭合）：待绑定记录在管理面完全不存在

**发现方式**：为补齐阶段 6 缺的「初次绑定流程」而检查写路径时，把 `db/migrations/001_platform_core.sql` 的列约束与 `SiteBinding` 的前置条件逐条对照。schema 写的是 `account_id uuid NULL`、`bound_at timestamptz NULL`，而 `SiteBinding` 要求两者非空，`JdbcSiteBindingStore.read()` 遇到 NULL 直接 `return null`。

**后果**：契约第 3 节的第一步就是「管理员创建待绑定记录」，这种行天然没有 `bound_at`。于是它在 `listBySite`、`listAll`、`find` 三条读路径里**全部不存在**——操作员看不到自己刚创建的记录，任何经由 `find()` 的激活路径也找不到它，UI 只能显示「无绑定」。站点侧 meanwhile 已拿到 key_id，会持续收到 401。这不是崩溃类缺陷，是**静默的**：没有任何日志或响应说明有一行被当作「损坏」丢掉了。

**修复**：`SiteBinding` 允许 `accountId`/`boundAt` 为 null（`siteId` 仍必填，因为它决定作用域），`SiteJson.renderOne` 把两者渲染为 JSON `null`，`JdbcSiteBindingStore.read()` 只在 `site_id` 缺失或记录自身校验失败时丢行。`status='active'` 且 `bound_at IS NULL` 的行仍被**保留并显示**：隐藏一条正在授权的记录，比暴露一个数据不一致更危险。

**证据**：`JdbcSiteBindingStoreTest.pendingBindingsAreReturnedRatherThanSilentlyDropped`、`SiteJsonTest.rendersPendingBindingWithoutAccountOrBoundAt`。变异对照：把 `read()` 改回「account/bound_at 为 NULL 即丢行」重编译，239 项中恰好只有可见性那条用例失败，其余全绿，之后按 SHA256 还原源文件复绿。**注意**：这条对照只证明读路径的守卫存在；SQL 是否真能插入 `bound_at IS NULL` 的行仍取决于未经 PostgreSQL 验证的 DDL。

**残留**：绑定写路径已接上管理端点（`POST /v1/site/bindings:create|activate|suspend|revoke`，Bearer 会话 + 角色校验，未装配 writer 时 503），因此 F8 修复后操作员确实能看到并激活待绑定记录；仍未验证的是 `ON CONFLICT DO NOTHING` 与 `version = version + 1` 在**真实 PostgreSQL** 下的并发语义（假驱动不解析 SQL），以及「站点如何拿到自己的 key_id 与密钥」这一步——当前仍由部署者手工写入 daemon 配置，见 `deploy/README.md`。

### F9（本轮记录，部分闭合）：JDBC 读路径把「故障」折叠成「没有数据」

`JdbcSiteBindingStore` 与 `JdbcBindingDirectory` 的读方法形如 `catch (SQLException | RuntimeException failure) { return null; }`。
一次连接池耗尽、一次列类型对不上（本轮变异对照里就撞过一次：假驱动把 `bytea` 列给成 String，`getBytes` 抛 ClassCastException
被吞掉，激活成功后重读回 `binding:null`），在调用方看来都与「这个站点没有绑定」完全相同。

**安全方向上这是正确的**（授权查询失败必须拒绝，绝不能放行），所以**不准备改成 fail-open**。代价是可运维性：
数据库故障时站点侧表现为持续 401、管理侧表现为「绑定不存在」，与一次真实的撤销无法区分。

**本轮闭合的部分**：新增的 `JdbcAuditReader` 刻意**向外抛**存储故障——审计读路径上「空页面」和「读不出来」是两个不同的事实，
把后者渲染成前者等于让操作员以为这个站点没有活动。`AuditReader.page` 的 Javadoc 把这条写成契约，
`JdbcAuditReaderTest.storeFailurePropagatesSoTheRouteCannotShowAnEmptyPage` 钉住它。

**残留**：绑定/授权读路径仍返回 null（保留 fail-closed），但尚未把「存储不可用」与「无此记录」区分成不同的错误码——
这需要给 `SiteBindingDirectory` 引入结果类型（或让异常穿透并由路由映射成 503），属于阶段 5/8 的运行性改造，
本轮只在 `deploy/README.md` 里把它写成值班必须先看的判定项。

## 5. 范围外假设与失效后果

现有模型把这些列为范围外。**它们是假设，不是控制**；假设破裂时没有代码层防线：

| 假设 | 破裂后的后果 | 本文的处理 |
|---|---|---|
| 代理未被攻陷 | 代理可读取明文 Bearer 令牌与响应体，可伪造任意响应 | 仍列为范围外，但**要求部署时使探测代理与本进程处于同一管理员域**，并在部署文档里显式写出 |
| 平台进程未被攻陷 | 进程内可读取内存中的 secret 与签名密钥 | 列为范围外；缓解方向是最小权限运行、内存不落盘、密钥不长期缓存 |
| PostgreSQL 仅可信网络可达 | 任一能连库者可改订阅、抹审计 | 列为范围外；但恢复了「撤销授权复活」检查作为误操作防线 |
| 数据库管理员不误操作 | 误删行、误改状态 | **部分纳入**：`RestoreVerify` 的行数基线与撤销复活检查就是为了捕获误操作与恢复错误 |
| 站点之间不共享 secret | 一个站点被攻陷即等于全部站点 | 仍为假设；**部署检查项**：每站点独立 `key_id` 与 secret，禁止复用 |

## 6. 明确未验证

- 无真实 TLS 握手、证书链、HSTS（无 Caddy 可执行文件，无证书）
- 无真实 PostgreSQL 连接：假驱动不解析 SQL、不执行查询、不受事务与约束影响，因此 SQL 语法、`LAG` 行为、`now()` 时区语义、外键是否真实存在、并发写入一致性**均未覆盖**
- 无真实备份/恢复演练与 RTO/RPO 实测
- 无秘密管理器（Vault/KMS）实际接入
- 无监控告警落地（仅有文字清单）
- **平台组装根（F5）本轮新增，但只验证到配置与组装**：`api.start()` 之后的真实监听、请求处理、
  数据库连接全部未跑通（无可连数据库，也无 JDBC 驱动）
- 无依赖漏洞扫描与 SBOM（阶段 9）；已有依赖 `jackson-databind:2.18.2` 未经任何扫描器检查
- 无真实浏览器测试；十个页面仍是粘贴式，未发生真实 HTTP 交互
- 未做任何渗透测试或红队演练

## 6b. 本次复核中被推翻的两条初稿论断

记录这两处，是为了说明**本文的结论以机械检查为准，不以初稿为准**：

1. 初稿写"主源码只用 JDK 标准库，`com.fasterxml.jackson` 在仓库内是自写兼容层"。核对 `build.gradle`
   后推翻：`implementation 'com.fasterxml.jackson.core:jackson-databind:2.18.2'` 是真实运行时依赖，
   仓库未内联，`src/main` 有 8 处相关导入。我本地编译用的 Jackson 替身只存在于临时探针工作区，
   **不是产品的一部分**，把它当作产品事实写进模型是错误。
2. 初稿把 F1 表述为"平台会签名但没人验签"。`CallerScan` 显示更严重：主源码里连 `ResponseSigner`
   都没有实例化（`INSTANTIATIONS=0`，补上 `PlatformMain` 后重测已变为 1），所以当时默认部署下这个头压根不会产生——问题不只是"没消费方"。

3. **本文档随后被自己的改动弄过期**：补上 `PlatformMain` 会让 `INSTANTIATIONS` 从 0 变 1。若不在改代码后重跑 `CallerScan`，第 4 节就会继续断言一条已经失效的事实，而这条断言本身是上一节论证的核心证据。已重跑并在 F1 处更新；F1 结论不变，因为 `VERIFY_CALLS=0` 仍然成立。**记录这一条是为了确立规矩：文档里的测量数字属于测量结果，改完代码必须重新测量，不能沿用。**

## 7. 复核触发条件

出现以下任一情况必须重新做本复核：

1. 认证方式从 Bearer 改为 cookie（CSRF 面立即出现）
2. 引入真实 TLS 终止之外的传输层（例如站点直连平台）
3. 新增或升级第三方运行时依赖（当前已有 `jackson-databind:2.18.2`，任何版本变动都要重扫）
4. 任何涉及密钥轮换、跨站点数据访问或审计写入路径的改动
5. 平台进程或代理的部署拓扑变化

---

**一句话结论**：范围内的控制大多有测试或探针支撑，但**全部建立在“无真实 TLS、无真实数据库、无真实浏览器”的前提上**；F1（响应签名无消费方）已在同日闭合，F2（口令哈希非 bcrypt）仍未符合契约，F5（平台无组装根）已补但只验证到配置与组装。阶段 8 的验收不能仅凭本文宣告完成。