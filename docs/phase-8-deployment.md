# 阶段 8：部署、安全审计与运维

## 当前实现

- `deploy/README.md`：部署拓扑草案（Caddy 终止 TLS、平台监听仅回环、daemon 独立 TLS 监听、PostgreSQL 仅本机可达）、秘密注入方式、备份恢复草案、日志与告警要点、威胁模型范围。
- `deploy/Caddyfile.example`：最小 Caddy 配置示例（关闭 admin API、HSTS、`X-Content-Type-Options`、`Referrer-Policy`、去除 `Server` 头、反代到回环）。
- `tools/SecretScan.java`：仓库明文凭据扫描器（12 条规则，含标识符与占位符抑制）。
- `tools/RestoreVerify.java`：恢复后完整性校验器（6 项检查）。
- `com.blockpivot.platform.PlatformMain`：**平台组装根**（本轮新增，详见下节）。
- `com.blockpivot.platform.persistence.DriverManagerDataSource`：无池 `DriverManager` 数据源，用于把组装根接到一个真实接缝上。
- `docs/threat-model.md`：逐控制措施的威胁模型复核（本轮新增）。

## 本轮新增的可执行验证

### 1. 明文凭据扫描

对全仓库 148 个文本文件执行扫描，0 跳过、0 命中。

**关键点：阴性结果本身不是证据。** 首次运行返回 CLEAN 后，我构造了阳性对照（伪造的 GitHub token、AWS key、Stripe key、带密码连接串、私钥 PEM 块），才发现扫描器把 **`.pem` 文件整体跳过**了——扩展名白名单只含代码与文档类型，而私钥文件是最该被扫描的对象。补充 `pem/key/crt/cer/p12/pfx/jks/env/ini/cfg` 后阳性对照 8 项全部检出，此后再扫全仓库的 CLEAN 才成立。

扫描器输出的命中值经过掩码（前 3 字符 + 总长度），避免扫描工具自己把凭据写进日志。

### 2. 恢复后完整性校验

`deploy/README.md` 原本第 4 步“恢复后验证完整性”只有文字描述、无可执行实现。新增的 `tools/RestoreVerify.java` 落实为六项检查：

| 检查 | 检出目标 | 为何重要 |
|---|---|---|
| 行数基线比对 | 六表行数低于或**高于**基线 | 低于即数据丢失；高于说明备份来自不同时点，不应静默采信 |
| 兑换记录悬挂引用 | `card_redemptions` 指向不存在的卡密 | 恢复不完整，或导入时未启用外键 |
| 订阅悬挂引用 | `subscriptions` 指向不存在的账号 | 同上 |
| 审计时间线连续性 | `LAG(occurred_at)` 出现倒序 | 恢复合并了两条时间线，或导入乱序 |
| 撤销授权复活 | `revoked_at` 位于未来 | **恢复最危险的后果：静默重新授予已撤销的访问权** |
| 卡密/兑换一致性 | 两表对兑换状态判断不一致 | 两表来自不同时点 |

“撤销授权复活”是本轮特意加入的检查。一般恢复校验只数行数，但行数正确而撤销状态被回退，等于把一个已被收回的权限重新发出去，且不会有任何报错。这正是备份恢复最隐蔽的失效模式。

### 3. 平台组装根（本轮新增）

复核阶段 8 时发现一个此前没有被任何文档记录的事实：**平台从来没有入口**。全项目唯一的 `main()` 是 daemon 的 `DaemonMain`，`build.gradle` 也是 `mainClass = '...daemon.http.DaemonMain'`，而 `PlatformHttpApi` 的 6 个构造器重载在 `src/main` 里**没有任何调用方**。这意味着本文件上面的拓扑描述（平台仅监听回环、Caddy 反代到平台）此前无法被任何代码实现或检验。

`PlatformMain` 补上这段接线，并把配置约束变成可执行代码（完整变量表见 `deploy/README.md`）：

- **必填即必填**：`BP_DB_URL`/`BP_DB_USER`/`BP_DB_PASSWORD`、`BP_SESSION_KEY_ID`、`BP_SESSION_SECRET_HEX`、`BP_RESPONSE_SIGNING_SECRET_HEX`、`BP_SECRET_PROVIDER` 缺任何一项都拒绝启动，**没有任何秘密默认值**。空白值等同缺失。
- **回环守卫**：`BP_BIND` 默认 `127.0.0.1`；非回环地址直接拒绝，需要显式 `BP_ALLOW_NON_LOOPBACK=true`。回环判定走 `InetAddress.isLoopbackAddress()`，无法解析的主机名按**非**回环处理，这样守卫不会因为拼写错误而失效。
- **秘密形状**：hex 必须偶数长度、合法字符、≥32 字节；解析出的数组交给会自行克隆的组件后立刻擦除。
- **TTL 上限 900 秒**，与 `SessionTokens.MAX_TTL_SECONDS` 对齐——配置层不能允许越过硬上限。
- **密钥存储必须点名**：`file`（`BP_SECRET_DIR` 必须是存在可读目录，否则启动失败）、`env`（额外需要 `BP_ALLOW_ENV_SECRETS=true`）、`kms`（**明确报错**，因为本构建里没有云 SDK）。最后一条是刻意的：如果 `kms` 静默返回 `null`，服务器会看起来正常启动却拒绝所有 HMAC 请求，这比启动失败危险得多。

顺带补上两处此前**完全缺失**的接线：`PlatformHttpApi.GrantOperations` 没有任何实现类（`JdbcGrantStore` 方法齐全但未声明该接口），以及 `JdbcAuditSink.append(UUID, AuditLog.Entry)` 与 `AuditRecorder.record(7×String)` 的形状适配。

**`BP_DRY_RUN=true`** 只校验配置并打印脱敏计划，用于部署前检查；合法配置退出码 0，被拒配置退出码 2。

### 4. SecretScan 的两处漏检（阳性对照再次证明必要）

上一轮我用阳性对照发现了 `.pem` 被整体跳过。本轮扩充对照样本到 10 个，**只检出 4 个**：

| 漏检形态 | 原因 |
|---|---|
| `BP_SESSION_SECRET_HEX=<128位hex>` | `assigned-secret` 的关键字要求词边界，`SECRET_HEX` 中 `_` 是单词字符 → 边界不成立 |
| `api_key=1234567890abcdef...` | `assigned-secret` **强制值带引号**，而无引号正是配置文件最常见的写法 |
| `Authorization: Basic U2VjcmV0...` | 没有对应规则 |

也就是说，**本项目自己正在使用的秘密形态（环境变量名 + 十六进制值、无引号）原本一律扫不出来**。新增 `env-secret-assignment`（行首锚定，因此 `resolve("BP_SESSION_SECRET_HEX")` 这类普通代码不会误报）与 `basic-auth-header`，并加入两类抑制以免把工具用废：标识符抑制（`*_key_id`、`*_id`、`*_alg`、`*_version` 是键引用而非键材料）与占位符抑制（`${...}`、`<...>`、`REPLACE_ME`、`EXAMPLE` 等）。

抑制逻辑必须双向验证，否则放宽规则后再得到 CLEAN 依然毫无意义。八文件双向对照结果：**4 个真秘密全部检出，4 个非秘密全部抑制**。此后重扫真实仓库 **176 文件、0 跳过、0 命中**。

## 验证与限制

**已执行**：`SecretScan` 全仓库扫描（含阳性对照与双向抑制对照）；`RestoreVerify` 判定逻辑用假 JDBC 驱动验证 33 项（健康库通过、六表逐一丢行、异常增长、六类结构缺陷各自独立检出、多重缺陷全部报告、空库提示、渲染格式）；`PlatformMain` 配置校验经 `ComposeProbe` 38 项 + 真实进程 6 例（退出码 0/2 已实测）+ `PlatformMainTest` 10 项常设测试；`PlatformClient` 请求签名/响应验签 15 项常设测试（happy path 打在真实 `PlatformHttpApi` 上，含「关闭验签则篡改体通过」的正负对照）；`CallerScan` 7 项静态断言把文档中的安全说法与代码实际形状绑定（十页无 HTML sink/无网络调用、投影路径确有验签、平台确实写出响应签名头、确有人验签、`PlatformClient` 确被测试驱动）。

**明确未执行**：

- 无真实 PostgreSQL 连接。假驱动不解析 SQL、不执行查询、不受事务与约束影响，因此**未覆盖**：SQL 语法正确性、`LAG` 在目标版本的行为、`now()` 时区语义、外键约束是否真实存在、大表查询性能、并发写入一致性。
- 无 Caddy 可执行文件，未做配置语法校验。
- 无真实证书与网络，未做 TLS 握手、证书链或 HSTS 验证。
- 无 PostgreSQL 客户端，未做真实 `pg_dump`/`pg_restore` 演练。
- 未做秘密管理器注入验证、防火墙规则验证、故障切换演练。
- 未执行任何扫描器（如 Trivy、Grype、Semgrep），本仓库的 `SecretScan` 只覆盖 12 类凭据形态，且**只扫明文凭据、不做依赖漏洞匹配**。
- **`api.start()` 之后的路径未跑通**：dry-run 只覆盖配置校验与对象组装；真实监听、请求处理、数据库连接均未执行（无可连 PostgreSQL、无 JDBC 驱动）。因此「平台仅监听回环」现在是代码里的守卫（非回环需显式 opt-in），但仍**没有**在真实进程上观察到套接字确实绑在 `127.0.0.1`。
- 未验证 `DriverManagerDataSource` 的真实连接行为；该类按 `DriverManager` 的实际 API 只能持不可变 `String` 口令，无法擦除（已在其类注释中如实记录）。

## 尚未完成

- 真实备份/恢复演练与 RTO/RPO 实测。
- TLS 终止与证书轮换演练。
- 依赖漏洞扫描与 SBOM（见阶段 9）。已有依赖 `jackson-databind:2.18.2` 未经任何扫描器检查。
- 秘密管理器（Vault/KMS）实际接入——`BP_SECRET_PROVIDER=kms` 目前**故意启动失败**，接入后需替换。
- 监控告警落地（当前只有文字清单）。
- 平台进程真实启动演练：**部分完成**。`PlatformAssemblyTest` 已用脚本化假驱动跑通**真实 `PlatformMain.start` 装配 + 真实回环 HTTP 请求**（会话路由、机器端点全链路、审计写入）；但 `PlatformMain.main` 在非 dry-run 下仍未连过真实 PostgreSQL 启动，TLS 前置与证书链也不参与。
- 响应签名每站点密钥派生：验签消费者已就位（`PlatformClient`，F1 已闭合），但签名密钥仍是**全局单一
  对称密钥**，任一站点理论上可伪造「平台」响应；应按 `key_id` 派生并让 `sendResponse` 依请求绑定的
  key 选择签名器。另：`PlatformClient` 只在明文 http 回环上端到端跑通，真实 TLS 握手与证书策略校验
  仍无验证。
- 会话路由的响应签名依赖调用方主动发送规范 nonce（F6）：不发 `X-BP-Nonce` 就没有签名，浏览器与阶段 7
  的页面接线必须先约定这一点，否则「有签名」会被误当成默认保障。
- `PlatformClient` 尚未接入 `SiteHeartbeatClient.Transport`：两边各自有测试，但真实拉取路径没接线。

## 已完成（本轮）

- 响应验签消费方：新增 `com.blockpivot.site.PlatformClient`（请求签名 + 对每个响应 `ResponseSigner.verify`，
  不匹配抛 `ResponseRejected`），15 项测试含正负对照；`CallerScan` 按类型解析变量名的精确扫描确认
  `RESPONSESIGNER_CONSUMER_FILES=[PlatformClient.java]`、`INSTANTIATIONS=2`、`HEADER_PRODUCING_FILES=1`。
  **威胁模型 F1 闭合**；残余为全局单一密钥与未验证的真实 TLS。
- 组装根接线与 F6 闭合：`PlatformMain` 装配段提取为可测的 `start(...)`，接上 `attachSiteBindingReader`、
  `attachOrderReader`（订阅与审计 reader **故意不接**并在注释与阶段 4 里写明原因）；`sendResponse` 在缺少
  已验证信封 nonce 时回退使用请求头 `X-BP-Nonce`，使会话路由也可签名，并修掉回退第一版引入的断连缺陷
  （未检异常逸出 `HttpHandler` → JDK `HttpServer` 重置连接）。新增 `ResponseSigner.isSignableNonce` 作为
  唯一判定，配套 `PlatformAssemblyTest`（5 项）与 `ResponseSignerTest` 谓词一致性用例。**威胁模型 F6 闭合**。
- 威胁模型复核：见 `docs/threat-model.md`，含 14 项威胁-控制对照、9 项发现（F1 响应签名无消费方→已闭合、F2 口令哈希非 bcrypt、F3 过期授权缺陷已修、F4 不可变集合顺序系统性排查、F5 组装根缺失已补、F6 会话响应无签名已闭合、F7 refresh 的三处设计陷阱已规避、F8 待绑定记录不可见已修、F9 存储故障折叠为无数据（审计侧已闭合，绑定侧残留））、范围外假设的失效后果，以及**初稿被机械检查推翻的两条论断**。
