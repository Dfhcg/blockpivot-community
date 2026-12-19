# 阶段 7：原创管理 UI（起始切片）

## 当前实现

- `web/console.html`：原创静态控制台壳，深色主题、中文界面，提供"载入站点授权响应"面板（会话令牌输入、站点 UUID、投影 JSON 文本框）与状态/能力展示区。
- 仅本地解析与展示：所有文本用 `textContent` 写入，不使用 `innerHTML`；令牌不写入 localStorage / cookie，不发送网络请求。
- 校验：站点 ID 必须匹配 UUID 正则；state 必须属于 `ACTIVE/GRACE/READ_ONLY/LOCKED/CANCELLED`；subscriptionVersion 若存在须为正整数；validUntil 若存在须可解析为时间；capabilities 若存在须为字符串数组。
- 状态配色通过 `data-state` 属性与 CSS 选择器控制；输入框和按钮有 `:focus-visible` 轮廓；错误区 `role="alert"` + `aria-live`。
- 未使用 Vue 3 / TypeScript / Vite，未接任何平台 API，未签名验签响应，未实现登录流程。

## 状态一致性修复（2026-12-16）

原点击处理器在 `finally` 块中**无条件**把站点 ID 写进状态面板，而校验失败或 JSON 解析失败时其余字段不被重置。后果：

- 首次加载失败 → “站点”显示 UUID，但“状态”仍为“未载入”，面板自相矛盾；
- 先成功载入站点 A，再改成站点 B 并提交坏 JSON → 面板显示**站点 B 配站点 A 的状态与能力集**。

第二点会让运维把错误的站点与过期能力对应起来，属于误导性显示。修复为“校验纯粹化 + 整体应用 + 失败整体重置”：

- 新增 `parseProjection(raw)`：只做校验并返回规范化对象，**不触碰 DOM**；JSON 解析失败与类型/取值错误分别给出中文原因。
- 新增 `reset()`：把状态、`data-state`、站点、版本、有效期、能力集一次性恢复为“未载入 / unknown / — / 暂无”。
- 新增 `apply(site, projection)`：所有字段在同一趟内写入，保证站点、状态、能力永远来自同一次成功解析。
- 点击处理器改为：UUID 或令牌不合法 → `reset()` 后报错；解析失败 → `reset()` 后报错；全部通过 → `apply()`。删除 `finally` 中的无条件写入。
- 附带收紧：`state` 缺失不再被 `String(payload.state || '')` 静默转成空串后报 “unknown state”，而是明确报“未知状态”；数组形式的 JSON 根（`[]`）被拒绝。

## 套餐目录页面（2026-12-16）

新增 `web/catalog.html`，对接平台真实端点 `/v1/site/catalog/tiers` 的响应结构 `{"data":{"tiers":[{id,code,name,revision,priceMinor?,currency?}]},"traceId":"..."}`（字段来源为 `PlatformHttpApi.jsonSnapshot`，已逐字段核对）。两个页面通过 `nav` 互链，当前页用 `aria-current="page"` 标注。

- **校验**（`parseCatalog`，同样不触碰 DOM）：根必须是对象；`data` 必须是对象；`data.tiers` 必须是数组且不超过 500 项；`traceId` 若存在须为 UUID；每项的 `id` 须为 UUID、`code` 须匹配 `[a-z0-9][a-z0-9._-]{0,63}`、`name` 非空白且 ≤128 字符、`revision` 须为正整数；`priceMinor`/`currency` **必须同时缺失或同时存在**，存在时价格须为非负安全整数、币种须为三位大写；重复 `code` 拒绝。
- **免费套餐**：`jsonSnapshot` 对无价格套餐不输出 `priceMinor`/`currency` 两个字段，页面据此判定为“免费”，不把 `0` 当作免费——`priceMinor: 0` 仍显示为付费的 `0 CNY`。
- **价格显示**：直接以最小货币单位（分）展示，**不做浮点换算**，避免 `1000` 被格式化成 `10.00` 之类引入精度与本地化歧义。
- **排序**：按 `code` 升序，与 `TierCatalog.read` 的服务端排序一致。
- **重置语义**：解析失败时表格回到“暂无数据”并清空 `caption`/`summary`，不保留上一次的目录内容。

## 站点授权页面（2026-12-16）

新增 `web/grants.html`，为 `POST /v1/site/grants` 与 `/v1/site/grants:revoke` 构造请求体。字段与约束逐条取自 `GrantJson.parse` / `parseRevoke`，不是凭空设计：

- **角色列表**：下拉仅 `SITE_VIEWER` / `SITE_OPERATOR` / `SITE_ADMIN` / `SITE_SERVICE`，与 `GrantJson.ROLES` 完全一致；**`PLATFORM_ADMIN` 刻意不在选项中**，并在页面注明服务端会拒绝。这与 `PlatformRbac.mayManageGrant` 的规则一致：平台角色只能由平台管理员授予，不走此接口。
- **过期时间**：界面收 ISO 8601 UTC 文本，换算为 `expiresAtEpochSeconds`。`GrantJson` 只接受**非负整数**，因此页面拒绝 1970 年之前的日期（否则会序列化成负数被服务端拒绝），并拒绝超出 `Number.MAX_SAFE_INTEGER` 的值。留空则完全不输出该字段（`GrantJson` 将其视为“不过期”）。
- **撤销**：只需 `grantId` + `siteId` 两个 UUID，与服务端 `RevokeRequest` 一致。
- 三个页面通过 `nav` 互链，各有 `aria-current="page"`。请求体用 `<pre>` 展示、经 `textContent` 写入，错误与状态分别用 `role="alert"` 与 `role="status"`。

## 登录页面（2026-12-16）

新增 `web/login.html`，构造 `POST /v1/auth/login` 请求体并解析两类响应封装。约束取自 `LoginJson.parse` 与 `PlatformHttpApi` 的实际输出：

- **请求体**：`LoginJson` 要求 `email` 与 `password` **都非空**、邮箱 ≤320 字符、密码 ≤256 字符、且只允许这两个键（重复键、未知键、嵌套结构一律拒绝）。页面在构造前做同样的长度与非空校验，边界值 320/256 恰好接受、321/257 拒绝。
- **成功响应**：`{"data":{"tokenType":"Bearer","sessionToken":"…"},"traceId":"…"}`。页面要求 `tokenType` 严格等于 `Bearer`、`sessionToken` 非空且 ≤1024 字符。
- **错误响应**：`{"error":{"code":"…","retryable":bool},"traceId":"…"}`。`code` 必须是 `PlatformError.Code` 的十个枚举值之一，`retryable` 必须是布尔值——`"false"` 字符串被拒绝，因为那是类型错误而非语义错误。
- **互斥性**：`data` 与 `error` 同时存在或同时缺失都被拒绝，避免把畸形容器误判成成功或失败。
- **会话令牌不回显**：面板只显示令牌长度（如“已获取会话令牌（11 字符，未显示）”），不把令牌本身写进 DOM。令牌若出现在界面上，截图、录屏、共享窗口都会泄露它；真实接入时应只保存在内存并随请求头发送。

## 卡密核对页面（2026-12-16）

新增 `web/cards.html`，对用户提交的卡密做规范化与格式校验。规则取自 `CardCode`，且**刻意不含生成功能**：

- **不生成卡密**。卡密生成属平台商业权威（`CardCode.generate()` 用 `SecureRandom` 拒绝采样生成 24 字符），UI 侧若自行生成，会绕开平台的签发记录与库存对账。本页只做核对。
- **字母表严格对齐**：`ABCDEFGHJKLMNPQRSTUVWXYZ23456789`，32 个字符，刻意剔除 `I`/`O`/`0`/`1` 四个易混淆字符。
- **两种输入形式**：27 字符的 6-6-6-6 分组形式（连字符必须落在第 6/13/20 位），或 24 字符无连字符形式。长度不符、连字符错位都拒绝。大小写不敏感，前后空白被裁剪。
- **易混淆字符单独报错**：输入含 `I`/`O`/`0`/`1` 时提示“第 N 位是易混淆字符”，因为这类错误几乎总是抄写失误，比笼统的“字符不合法”更有帮助；其余非法字符给通用提示。
- **规范形式输出**：展示 `ABCDEF-GHJKLM-NPQRST-UVWXYZ` 形式与前 4 位前缀（`CardCode.prefix` 用于索引）。
- 页面明确标注“卡密等同于口令”，提醒不要在共享屏幕或录屏环境下粘贴真实卡密。格式通过**不等于可兑换**，能否兑换由平台判定——这一点在状态行写明，避免用户误以为本地校验通过即可用。

## 尚未完成

- 真实平台 API 接入（响应验签、站点作用域校验、Bearer 会话刷新、401/403 处理）。
- 站点管理、玩家/实例、卡密、订阅、订单、审计等页面与路由。
- XSS/CSRF 自动化检查、可访问性检查、浏览器实测。
- 若后续引入 Vue 3 + TS，需按官方依赖登记并在有 Node 工具链的环境中构建（当前遵照"不构建"未执行）。

## 验证

本机无 Node/Deno/Bun 可执行文件，无法运行 `node --check`，也未做浏览器实测。改用本地静态审计与行为验证：

1. **静态审计（Java 17，239 项全部通过，覆盖五个页面）**：无 `innerHTML`/`outerHTML`/`document.write`/`eval`/`new Function`/`insertAdjacentHTML`/`srcdoc`/`fetch`/`XMLHttpRequest`/`WebSocket`；无 `localStorage.`/`sessionStorage.`/`document.cookie=` 实际调用（说明文案里的“不写入 localStorage/cookie”不计）；无远程 `src`/`href`；无内联事件处理器；每个 `getElementById` 目标 id 都存在；`lang`/`charset`/`viewport`/`role="alert"`/`aria-live`/`:focus-visible`/`'use strict'` 齐备；`html`/`head`/`body`/`main`/`script`/`style` 标签配平；单一 doctype；五页互链且各有唯一 `aria-current`；`catalog.html` 另有 `<caption>`、5 个 `scope="col"`、`colSpan=5`、按 code 排序、重复 code 拒绝、500 上限、UUID/币种校验、免费判定、无 `toFixed`/`parseFloat`。
2. **行为验证（Java 复刻同一管线）**：`console.html` 30 项——正常载入 6 个字段正确；**载入站点 A 后再以站点 B + 坏 JSON 提交，全部字段重置且不存在“站点 B 配 A 状态”的组合**；坏 UUID、空令牌、未知状态各自重置；`subscriptionVersion` 0 拒绝 / 1 接受；坏 `validUntil` 拒绝；小写状态归一化；空能力集显示占位；缺失可选字段显示 `—`；连续两次成功载入完全覆盖旧值。`catalog.html` 32 项——按 `jsonSnapshot` 真实形状解析 2 个套餐、排序、traceId、价格文本、汇总行均正确；免费套餐（两字段皆缺）显示“免费”；无 `traceId` 正常；**17 类拒绝路径**（根数组、缺 `data`、`data` 非对象、`tiers` 非数组、项非对象、坏 id、坏 code、空白 name、revision 0、revision 小数、负价格、有价无币、有币无价、小写币种、重复 code、坏 traceId、非 JSON、截断 JSON）；501 项拒绝而 500 项接受；转义字符与中文名往返正确；`priceMinor: 0` 判为付费而非免费。`grants.html` 39 项——无过期与带过期两种请求体文本正确、epoch 换算精确（`2027-01-01T00:00:00Z` → `1798761600`）、四个角色均被服务端语法接受、`PLATFORM_ADMIN` 客户端即拒绝、坏 UUID / 坏时间 / 缺 `Z` / 1970 前均拒绝、epoch 0 边界允许、撤销体正确；**核心断言：客户端对 4 角色 × 3 种过期组合产出的 12 个请求体，服务端语法全部接受**（无分歧）；反向确认镜像够严——未知键、缺 role、`PLATFORM_ADMIN`、重复键、字符串形式的过期时间均被服务端拒绝。

3. **`login.html` 行为验证 48 项全部通过**：请求体形状正确且被 `LoginJson` 语义接受；引号、反斜杠、换行、控制字符四种转义后仍被接受；空邮箱/空密码/321 字符邮箱/257 字符密码拒绝，320/256 边界接受；成功封装与错误封装按 `PlatformHttpApi` 真实形状解析；十个错误码逐一接受；`429` 的 `retryable:true` 正确读出；14 类拒绝路径（根数组、两者皆缺、两者皆有、坏 traceId、未知码、`retryable` 为字符串、缺 `retryable`、`tokenType` 非 Bearer、空令牌、1025 字符令牌、`data` 为数组、`error` 为数组、非 JSON、截断 JSON）；1024 字符令牌边界接受；缺 `traceId` 容忍。
4. **`cards.html` 行为验证 37 项全部通过**：分组形式与无连字符形式均正确规范化；小写转大写；前后空白裁剪；**与 `CardCode.normalize` 的参考实现逐一比对接受结果一致**（5 组输入全部同意）；空值/全空白/超 64 字符/26/25/28 字符/连字符错位/27 字符无连字符共 9 类拒绝；`I`/`O`/`0`/`1` 四个易混淆字符各自被识别为“易混淆”而非通用错误，其余非法字符走通用提示；服务端对这四字符同样拒绝（拒绝语义一致）；字母表恰为 32 字符且不含四字符；**200 个随机生成形状的卡密在两种输入形式下共 400 次全部被接受**。

**限制**：以上均非浏览器实测，不覆盖真实 DOM 行为、CSS 渲染、键盘导航与屏幕阅读器表现。仍未接任何平台 API，未做响应验签。

**三处探针自身缺陷（已修正，非产品问题）**：
- `java Foo.java` 单文件模式按平台默认字符集（本机 GBK）读取源码，含中文的探针会被静默破坏，曾造成 3 个假失败；改用 `javac -encoding UTF-8` 后为 0 失败。
- 在 Java 探针里用三目表达式返回 `Long` 或 `Double` 时，**两边会被统一提升为 `double`**（字节码 `l2d` + `Double.valueOf(D)`），于是所有整数都被解析成 `Double`，`instanceof Long` 检查全数失败。改为 `if` 语句分别 `return` 后正确。真实 JavaScript 只有单一 number 类型，不存在此问题。

## 审计日志页面与读取端点（2026-12-16）

### 新增平台端点 `GET /v1/site/audit`

此前审计只写不读：`PlatformHttpApi` 在每条路径上都调用 `audit(...)`，但没有任何查询接口。本轮补上读取链路。

- **站点作用域**：站点来自 `X-BP-Site-Id` 请求头，**不接受**查询参数决定作用域。查询串里的 `siteId` 只作为一致性检查，与请求头不一致即返回 403——否则调用方只要改 URL 就能扩大自己的可见范围。
- **权限**：走 `PlatformRbac.require(principal, siteId, AUDIT_READ, now)`。`SITE_ADMIN` 与 `SITE_VIEWER` 均有 `AUDIT_READ`。
- **分页**：`limit` 钳制到 1..200，`before` 为过滤后序列中的排他上界；响应含 `included`、`truncated`、`nextBefore`。
- **转义**：`AuditJson.quote` 对控制字符输出 `\u00XX`，孤立代理项替换为 `\ufffd` 而不产生非法 UTF-8，字符串截断到 512 字符。

### 发现并修复的缺陷：先切片后过滤

`AuditJson.render` 最初先在原始列表上按 `limit` 切片，再在循环里跳过其他站点的条目。后果有两个：

1. **页面条目数不足**：若切片区间内混入其他站点的记录，本页返回的条目会少于 `limit`（探针实测：请求 4 条只得到 3 条）。
2. **`nextBefore` 指向未过滤列表**：调用方按此翻页会跳过或重复记录。

修复为**先过滤出本站点的位置索引，再在该索引上分页**，`nextBefore` 也改为过滤后序列的位置。探针从 42/49 变为 49/49 全通过。

这个缺陷只有靠"三页是否无重无漏"的断言才能发现——只断言状态码 200 的探针完全看不出来。

### `web/audit.html`

- 沿用 `console.html` 的**粘贴响应体**模式，不发起网络请求（与其他页面一致，保持 `fetch`/`XMLHttpRequest` 零使用）。
- `parseAudit` 为纯函数，校验顺序：非空 → 1 MiB 上限 → JSON 解析 → 根为对象 → 无 `error` 信封 → `data` 为对象 → `entries` 为数组 → 条目数 ≤ 200 → 逐条 `action`/`outcome` 非空字符串 → `metadata` 为对象 → 按 `traceId|action|at|subjectId` 去重 → `truncated` 为 true 时 `nextBefore` 必须为正。
- 所有文本经 `textContent` 写入；`outcome` 用 `data-kind` 属性配 CSS 着色。
- 六个页面互链，各自恰有一个 `aria-current="page"`。

### 验证

- **静态审计 261 项全部通过**（六个页面）：无 `innerHTML`/`outerHTML`/`document.write`/`insertAdjacentHTML`/`eval(`/`new Function`/`srcdoc`/`fetch(`/`XMLHttpRequest`/`WebSocket`；无 `localStorage.`/`sessionStorage.`/`document.cookie=`；无内联事件处理器；无远程 `src`/`href`；doctype/`lang`/`charset`/`viewport`/`'use strict'`/`:focus-visible`/`<main>` 齐备；每页恰一个 `aria-current="page"`；每页链到其余五页；所有 `getElementById` 目标 id 都存在；`role="alert"` 与 `aria-live` 存在。
- **端点端到端验证 14 项全部通过**：使用**真实 `HttpServer`**（非 `FakeExchange`）监听 loopback，实测 200/401/403/405，站点 B 的记录未泄漏到站点 A 的响应中，`limit=999999` 被钳制，`before=1` 正常。
- **分页与转义验证 49 项全部通过**：三页各 4/4/2 条，10 个动作无重复无遗漏；`limit` 0/负数钳制为 1；其他站点条目永不渲染；`null` 输入返回空页；引号/反斜杠/换行/控制字符转义正确；孤立高/低代理项替换为 `\ufffd`；合法代理对保留；`parseBounded` 七类输入。
- **审计页行为验证 27 项全部通过**：正常解析、顺序保持、`traceId` 读取、`truncated`/`nextBefore` 读取、`truncated` 但 `nextBefore` 无效时拒绝、完全重复条目折叠为一条、13 类拒绝路径、200 条接受而 201 条拒绝、转义往返。

**探针自身缺陷（已修正，非产品问题）**：`aria-current="page"` 在 CSS 选择器 `nav a[aria-current="page"]` 中也出现，导致六个页面各被误报一次重复；改为只匹配 HTML 属性形式 ` aria-current="page">` 后为 0 失败。

**限制**：真实 TLS 未使用（明文 loopback HTTP）；审计页仍是粘贴式而非真实 API 调用；`AuditLog` 为有界内存实现，生产必须持久化；未做浏览器实测、CSS 渲染、键盘导航与屏幕阅读器验证。
## 订单页面与读取端点（2026-12-16）

### 新增平台端点 `GET /v1/site/orders`

- **站点作用域**：同审计端点，站点只来自 `X-BP-Site-Id` 请求头；查询串的 `siteId` 仅作一致性检查。
- **权限**：`PlatformRbac.Permission.ORDER_READ`（`SITE_ADMIN`/`SITE_VIEWER` 均有）。
- **分页**：`limit` 钳制 1..200，`offset` 为非负行偏移。
- **`JdbcOrderStore.listBySite`**：`site_id` 直接进 `WHERE` 子句，而不是查出来再在 Java 里过滤——后者会让 `LIMIT` 把其他站点的行也计入，且依赖调用方丢弃越权数据。查询结果还做一次 `siteId.equals(order.siteId())` 复核，防止驱动或视图忽略谓词。
- **渲染**：`OrderJson` 复用 `AuditJson.quote`，保证包内只有一份 JSON 字符串编码器。`providerRef` 为 `null` 时输出 JSON `null` 而非字符串 `"null"`——页面需要区分这两者。

### `web/orders.html`

- 沿用粘贴响应体模式，不发起网络请求。
- `parseOrders` 校验：非空 → 1 MiB → JSON → 根为对象 → 无 `error` 信封 → `data` 为对象 → `orders` 为数组 → 条数 ≤200 → 逐条 UUID v4（`id`/`accountId`/`tierId`）→ `amountMinor` 为非负整数且 ≤ `Number.MAX_SAFE_INTEGER` → `currency` 为三位大写 → `state` 属于六个已知值 → `providerCode` 非空 → `providerRef` 为字符串或 `null` → `version` 为正整数 → **`mayCredit` 必须与 `state` 一致**（`PAID` 才为 true）→ `id` 不重复。
- `mayCredit` 一致性检查是有意为之：若响应声称某个 `CREATED` 订单可延长订阅，那是契约矛盾，应拒绝而非照显示。

### 验证

- **订单状态机 26 项全部通过**：`CREATED→PAID` 无 `providerRef` 被拒；`PENDING→PAID` 接受；`PAID→REFUNDED` 保留原 `providerRef`；`PAID→CANCELLED`/`PAID→FAILED`/`REFUNDED→PAID`/同状态转移/`CANCELLED→PAID`/`CANCELLED→FAILED` 全部被拒；`mayCredit` 仅 `PAID` 为真。
- **渲染 5 项**：站点隔离、`providerRef` 原文、`mayCredit:true`、金额为数字、`null` 渲染为 `null` 而非 `"null"`。
- **端点端到端 10 项全部通过**（真实 `HttpServer`）：200/401/403/405，站点 B 不泄漏，`limit=999999` 与 `offset=abc` 均被容忍。
- **订单页行为 31 项全部通过**：六个状态各自接受；`PAID`+`mayCredit:false`、`CREATED`+`mayCredit:true`、`REFUNDED`+`mayCredit:true` 三种矛盾被拒；金额 0 接受、负数/小数拒绝、`MAX_SAFE_INTEGER` 接受、超出拒绝；坏 UUID、未知状态、小写币种、重复 `id`、空响应、非 JSON、数组根、缺 `data`、`orders` 非数组、`error` 信封、`truncated` 无 `nextBefore` 共 11 类拒绝；200 条接受而 201 条拒绝。
- **静态审计 309 项全部通过**（七个页面）：每页恰一个 `aria-current`、链到其余六页、所有 `getElementById` 目标存在、无 `innerHTML`/`fetch`/`WebSocket`/`localStorage`/内联事件/远程资源。
- **测试套件 41 个类 87 项全部通过**（新增 `OrderJsonTest` 6 项）。

**探针自身缺陷（已修正，非产品问题）**：用 `new java.util.UUID(i,0).toString()` 生成测试用订单 id，但该构造器产出的是 **v0** 变体（`00000000-0000-0000-...`），页面的 UUID v4 校验正确地拒绝了它们，于是"200 条接受"一项误报失败。改为生成合法 v4 形状后 31/31 通过。页面行为是对的，是探针的测试数据不合格。

**限制**：未使用真实 PostgreSQL（`listBySite` 只做了编译与逻辑验证，未在真实数据库上执行 SQL）；未使用真实 TLS；订单页仍是粘贴式；无真实支付渠道。
## 订阅页面与读取端点（2026-12-16）

### 新增平台端点 `GET /v1/site/subscription`

- **站点作用域**：同前，只来自 `X-BP-Site-Id`；权限 `SUBSCRIPTION_READ`（`SITE_ADMIN`/`SITE_VIEWER` 均有）。
- **有效状态 vs 存储状态**：响应的 `state` 是 `SubscriptionStateMachine.effectiveState(subscription, now)` 的结果，`storedState` 才是数据库里存的值。两者可以不同：宽限期已过但行里仍写着 `GRACE` 时，`state` 报 `READ_ONLY`。
- **能力集重算**：能力从有效状态经 `SubscriptionStateMachine.capabilities` 重新计算，**不读取**已存储的投影。存储的投影窗口一旦关闭就会呈现过期能力，不能作为展示依据。
- 站点无订阅时返回 404。

### 发现并修复的真实缺陷：能力集顺序每次启动都不同

`SubscriptionStateMachine.capabilities` 返回 `Set.of(...)`。**`Set.of` 的迭代顺序在不同 JVM 运行之间是随机化的**——这不是理论问题，实测三次启动得到三种不同顺序：

```
ORDER=MODIFY_CONFIG,CREATE_INSTANCE,WRITE_COMMANDS,EXPORT_DATA,PURCHASE,VIEW_DATA,REDEEM_CARD,
ORDER=REDEEM_CARD,VIEW_DATA,PURCHASE,EXPORT_DATA,WRITE_COMMANDS,CREATE_INSTANCE,MODIFY_CONFIG,
ORDER=EXPORT_DATA,WRITE_COMMANDS,CREATE_INSTANCE,MODIFY_CONFIG,REDEEM_CARD,VIEW_DATA,PURCHASE,
```

后果是连锁的：同一订阅状态的 JSON 字节序列不稳定 → `X-BP-Response-Signature` 每次签名都不同 → 站点侧任何基于字节的缓存比对或 ETag 判断都会把"未变更"误判为"已变更"。

`SubscriptionProjection` 因为用 `LinkedHashSet` 恰好躲过了这个问题，但我新写的 `SubscriptionJson` 直接迭代了 `Set.of`。修复为按名称排序。修复后五次独立 JVM 运行输出完全一致（`UNIQUE=1`）。

### 我自己引入的第二个缺陷：站点作用域形同虚设

`Subscription` 记录**没有 siteId 字段**。我最初的 `render(List<Subscription>, UUID siteId, ...)` 签名看似在按站点过滤，实际上每个元素都被当作属于 `siteId` 渲染——任何传入的行都会被贴上调用方的站点标签。

修复为引入 `SubscriptionJson.Row(UUID siteId, Subscription subscription)`，让站点归属显式化，并在渲染前按 `Row.siteId()` 过滤。

### `web/subscription.html`

- 沿用粘贴响应体模式。
- `parseSubscription` 校验：非空 → 1 MiB → JSON → 根为对象 → 无 `error` → `data` 为对象 → `subscription` 为对象 → `siteId` 为 UUID v4 → `state`/`storedState` 属于五值 → `version` 正整数 → `expiresAt`/`computedAt` 为 ISO-8601 UTC → `graceUntil`/`readOnlyUntil` 为 ISO-8601 UTC 或 `null` → `capabilities` 为数组且条数 ≤9 → 每项属于已知九种能力且不重复 → **必须按字典序排列**。
- 额外的跨字段检查：响应中的 `siteId` 必须与查询站点一致，否则拒绝显示。
- 排序检查是有意的：服务端已经排序，收到乱序列表说明生产者不同或被篡改，且会破坏下游签名比对。

### 验证

- **端点与状态机 44 项全部通过**：有效状态四阶段推进（`ACTIVE`→`GRACE`→`READ_ONLY`→`LOCKED`）；`EXPIRE` 在到期前被拒、到期后接受且**保留原 `expiresAt`**；能力集随状态单调收缩；**同一次运行内渲染两次字节完全相同**；能力列表已排序；站点隔离；先过滤后分页（4/4/2）；真实 `HttpServer` 的 200/401/403/405。
- **订阅页行为 31 项全部通过**：五种状态各自接受；降级场景（`state=READ_ONLY` + `storedState=ACTIVE`）正确解析；**乱序能力被拒、有序接受**；重复与未知能力被拒；`graceUntil`/`readOnlyUntil` 为 `null` 接受；13 类拒绝路径；九种能力全排序时接受。
- **静态审计 367 项全部通过**（八个页面）。
- **测试套件 42 个类 93 项全部通过**（新增 `SubscriptionJsonTest` 6 项）。

**探针自身缺陷（已修正，非产品问题）**：初版探针里写了 `check("site without subscription is 404", true)`——**恒为真的断言，什么也没验证**。已删除，改为在正式测试中覆盖。

**限制**：未使用真实 PostgreSQL（订阅读取只有内存适配器，没有 `JdbcSubscriptionReader`）；未使用真实 TLS；订阅页仍是粘贴式；无真实订阅续费流程。
## 授权绑定解析的两个真实缺陷（2026-12-16）

本轮没有新增页面，而是修复 `JdbcBindingResolver` 与 `PlatformRbac.Principal` 中两个会直接影响生产授权的缺陷。两者都由同一个根因引出：**JDK 的不可变集合在每次 JVM 启动时随机化迭代顺序**。

### 缺陷一：过期授权被当作永久有效

`JdbcBindingResolver` 把每个授权的 `expiresAt` 硬编码为 `null`：

```java
grants.add(new PlatformRbac.Grant(role, grantSite, null));   // 忽略 rows.getTimestamp("expires_at")
```

而 `GRANTS_SQL` 又用 `expires_at > now` 把过期行过滤掉。两者叠加的后果是：`PlatformRbac.authorize` 里那个 `DENY_EXPIRED` 分支**永远不会执行**——它依赖 `grant.expiresAt() != null`，而该字段恒为 `null`。

于是：
- 过期授权不再被识别为"过期"，而是被 SQL 静默**丢弃**
- 调用方看到的是 `DENY_PERMISSION`（"你从来没有这个权限"），而不是 `DENY_EXPIRED`（"你的授权已到期"）
- 运维无法从错误码区分这两种情况，排障方向完全错误

修复：SQL 不再过滤过期行，`expiresAt` 如实从结果集取出。修复后过期授权解析出 `DENY_EXPIRED`，未过期授权仍为 `ALLOW`。

### 缺陷二：授权顺序跨进程不稳定

`PlatformRbac.Principal` 的紧凑构造器无条件执行 `Set.copyOf(grants)`。`Set.copyOf` 与 `Set.of` 一样，**迭代顺序在不同 JVM 运行之间随机化**。

我先只修了 `JdbcBindingResolver`（改用 `TreeSet`），但 `Principal` 构造器随即又把顺序打乱。这暴露了一个重要事实：**修复必须放在共享核心类，而不是单个持久层**。五次独立 JVM 运行的实测结果：

| 阶段 | `GRANT_ORDER` | `UNIQUE` |
|---|---|---|
| 仅修 resolver | `SITE_ADMIN\|PLATFORM_ADMIN\|SITE_VIEWER` / `PLATFORM_ADMIN\|SITE_VIEWER\|SITE_ADMIN` / … | **4** |
| 修 `Principal` 后 | `PLATFORM_ADMIN\|SITE_ADMIN\|SITE_VIEWER`（五次全同） | **1** |

顺序影响审计文本与任何回显授权列表的响应字节；上一轮的 `SubscriptionJson` 能力集缺陷也是同一类问题。

### 我的验证方法缺陷（已修正）

`BindingProbe` 里"授权顺序稳定"一项，是在**同一个 JVM 内**重复解析 5 次然后断言结果相同——`Set.copyOf` 的顺序在单次运行内确实稳定，所以这项检查**永远会通过**，即使缺陷存在。这是典型的"验证看似覆盖、实则无效"。

修正为两种更有效的手段：
1. 独立 JVM 进程重复运行（`UNIQUE_ORDER=1` 才是真证据）
2. 正式测试里对**多种输入排列**断言同一规范化输出——不依赖重复构造，单进程即可捕获

### 验证

- **假驱动探针 19 项全部通过**（**假 JDBC 驱动，非真实 PostgreSQL**，不解析也不执行 SQL）：过期授权 → `DENY_EXPIRED`；未来到期与永久授权 → `ALLOW`；`suspended`/`revoked`/`pending` 绑定 → `null`；空授权集 → `null`；未知角色码跳过；跨 5 次解析顺序一致；非法 `keyId` 不触库。
- **测试套件 43 个类 100 项全部通过**（新增 `JdbcBindingResolverTest` 7 项，含 4 种输入排列的规范化断言）。
- **静态审计 367 项全部通过**（八个页面未受影响）。

**限制**：假驱动不解析 SQL，因此 `GRANTS_SQL` 去掉 `expires_at > ?` 谓词这件事本身没有被执行验证，只有 Java 侧的映射被验证；真实 PostgreSQL 上仍需确认 `getTimestamp` 对 `timestamptz` 的时区处理。
## 系统性排查：不可变集合的迭代顺序（2026-12-16）

前两轮连续在三个位置撞上同一个根因，说明这是**系统性问题而非孤立缺陷**，于是对全部主源码做了一次扫描：`src/main/java` 下 22 个文件使用了 `Set.of`/`Set.copyOf`/`Map.copyOf`/`toUnmodifiableSet`。

JDK 的不可变集合（`Set.of`、`Set.copyOf`、`Map.copyOf`、`Collectors.toUnmodifiableSet`）**在每次 JVM 启动时以不同的随机顺序迭代**。只要这个顺序泄漏到响应字节、摘要、审计文本或缓存比对，就会出现"同一输入、不同输出"。单次运行内完全正常，只有跨进程才暴露。

### 本轮修复的三处

| 位置 | 症状 | 影响 |
|---|---|---|
| `SubscriptionProjection.Projection` 构造器 | `Set.copyOf` 打乱能力集顺序 | **投影是站点缓存并比对的对象**，重启后同一订阅的字节不同，缓存永远无法命中 |
| `JdbcAccountPrincipalResolver` | `expiresAt` 硬编码 `null` + SQL 过滤过期行 | 位于**会话认证路径**，每个 Bearer 请求都走；过期授权被当作永久有效 |
| `CapabilityPolicy.negotiate` | `toUnmodifiableSet()` 打乱协商结果 | `HelloResponse.grantedCapabilities` 每次重启顺序不同 |

实测跨 5 次独立 JVM 运行的唯一值数（`UNIQUE=1` 才代表稳定）：

| 位置 | 修复前 | 修复后 |
|---|---|---|
| `SubscriptionProjection` | 4 | **1** |
| `CapabilityPolicy.negotiate` | 4 | **1** |
| `JdbcAccountPrincipalResolver` 授权顺序 | 4 | **1** |
| `SubscriptionJson` 能力集 | 4 | **1** |

### 判定为不受影响的几处

- `BridgeHandshakeService.digestCapabilities` —— 已用 `new TreeSet<>(capabilities)` 排序，本身正确。
- `AuditLog` 的 `ALLOWED_META` —— 只用于成员测试，不迭代输出。
- `InstanceRegistry.snapshot()` 的 `Map.copyOf` —— 实例注册表按 UUID 索引，不参与签名或缓存比对。
- `SkillRegistry` 的 `Set.copyOf(grantedCapabilities)` —— 仅用于成员测试。

### 验证

- **测试套件 46 个类 114 项全部通过**（新增 `JdbcAccountPrincipalResolverTest` 5 项、`SubscriptionProjectionTest` 5 项、`CapabilityPolicyOrderTest` 4 项）。
- **四处修复的跨进程唯一值均为 1**（各 4~5 次独立 JVM 运行）。
- **静态审计 367 项全部通过**（八个页面未受影响）。

### 方法教训

单进程内"重复调用 N 次结果相同"**无法**检测这类缺陷——随机顺序在单次运行内是固定的。有效的检测手段只有两种：

1. 独立 JVM 进程重复运行并比较输出
2. 对**多种输入排列**断言同一规范化输出（单进程即可捕获，且能进正式测试）

我上一轮用的正是第一种的弱化版（同进程内重复），它永远通过。
## 站点绑定页面与读取端点（2026-12-17）

### 新增端点 `GET /v1/site/bindings`

- **站点作用域**：来自 `X-BP-Site-Id` 请求头，权限 `SITE_READ`。查询串的 `siteId` 仅作一致性检查——若与请求头不一致直接 403，而不是悄悄采用其中一个（两个权威来源正是作用域缺陷的成因）。
- **响应字段**：`siteId`、`accountId`、`keyId`、`status`、`authorising`、`fingerprintDigest`、`lastSeenAt`、`graceDays`、`version`、`boundAt`、`allowedTransitions`。
- **密钥永不出现**：HMAC secret 由平台 KMS 隔离存储，表内只有 `key_id`。`SiteBinding` 记录**没有能装密钥的字段**，所以即使序列化写错也泄漏不出密钥。
- **指纹只输出摘要**：`SiteBinding` 构造器校验 `fingerprintDigestHex` 必须是 hex 摘要（`([0-9a-f]{2}){16,64}`）。若传入原始硬件标识会直接抛异常——这样"忘了做摘要"会在写入路径就失败，而不是被渲染出去。
- **`allowedTransitions`**：供 UI 禁用不可能的迁移；服务端仍独立校验。

### 新增 `web/sites.html`

- 沿用粘贴响应体模式，不发起网络请求。
- `parseBindings` 校验：非空 → 1 MiB → JSON → 根为对象 → 无 `error` → `data` 对象 → `bindings` 数组 → 条数 ≤200 → **禁止字段检查** → 逐条 UUID v4（`siteId`/`accountId`）→ **站点必须与查询站点一致** → `keyId` 字符集 → `(siteId,keyId)` 不重复 → `status` 属四值 → `authorising` 与 `status` 一致 → `fingerprintDigest` 为 hex 摘要或 `null` → 时间字段为 ISO-8601 UTC → `graceDays` 在 0..365 → `version` 正整数 → `allowedTransitions` 元素合法且**按字典序排列**。
- **禁止字段检查**：任何键名含 `secret`、`token`、`password`（不区分大小写）即拒绝整个响应。绑定端点的输出不含这些字段，出现它们说明数据来源异常。

### 缺陷：我写的 JSON 信封拼出了非法 JSON

第一版用 `indexOf` 取子串再拼接：

```java
"{\"data\":" + rendered.substring(rendered.indexOf("{\"data\":") + 7) + ...
```

实际输出为 `{"data"::{"bindings":[...`——**多了一个冒号**，整个响应不是合法 JSON。端点探针的 `valid JSON envelope` 一项抓到了它。

修复：`SiteJson.renderData` 改为先用 `startsWith("{\"data\":")` 与 `endsWith("}}")` 双重检查再解包，不在处理器里做任何偏移量运算。并用花括号配平与 `"::"` 检测两个结构化断言钉住。

**教训**：用偏移量做字符串外科手术来组装 JSON 是错的形状。这类代码"看起来对"，只有把输出当数据解析才能发现。

### 验证

- **端点探针 20 项全部通过**（真实 `HttpServer`）：200/401/403/405；站点 B 的 key 不泄漏；**查询串与请求头不一致时 403**；一致时 200；缺站点头 403；`limit=999999`/`limit=abc`/`offset=abc` 容忍；响应含 `traceId`、`bindings` 数组、指纹、`allowedTransitions`，且不含任何含 `secret` 的字段。
- **站点页行为探针 29 项全部通过**：合法绑定接受；`secret`/`token`/`password` 顶层与嵌套字段均被拒；`benign` 字段接受；`authorising` 与 `status` 不一致的三种组合被拒；迁移乱序被拒、有序接受、未知目标被拒；跨站点与混合站点被拒；重复 `keyId`、坏 `keyId`、原始指纹被拒；`null` 摘要接受；`201` 条被拒、`200` 条接受；结构类拒绝路径。
- **静态审计 419 项全部通过**（九个页面）：每页恰一个 `aria-current`、链到其余八页、所有 `getElementById` 目标存在、无 `innerHTML`/`fetch`/`WebSocket`/`localStorage`/内联事件/远程资源。
- **测试套件 47 个类 123 项全部通过**（`SiteJsonTest` 9 项，含花括号配平与 `"::"` 检测）。

**探针自身缺陷（已修正，非产品问题）**：`benign fields accepted` 一项误报失败。我构造的"无害字段"叫 `noSecretHereIsFine`——它**包含 `secret` 子串**，页面的禁止字段检查正确地拒绝了它。改用真正无关的 `source` 后通过。与此同时把原字段名保留为一个**正向**断言（"仅含 secret 子串的字段也必须被拒"）。

**限制**：未使用真实 PostgreSQL（`JdbcSiteBindingStore` 只有编译与逻辑验证，SQL 未在真实库执行）；未使用真实 TLS；站点页仍是粘贴式；无真实绑定创建/迁移流程。
## 游戏实例页面（2026-12-17）

阶段 7 的最后一个页面 `web/instances.html`，对应 daemon 的 `GET /api/v1/instances`。

### 与平台页面的两个不同点

1. **信封形状不同**。daemon 的列表响应直接是 `{"instances":[...]}`，错误是 `{"code":"...","message":"..."}`；平台则是 `{"data":{...},"traceId":"..."}`。页面按 daemon 形状校验，粘贴平台响应会明确报「实例列表必须存在于响应中」，而不是静默显示空表。
2. **状态由进程实况推导**。daemon 在返回前会先 `refresh()`：若记录为 `running` 但进程已退出，会即时改为 `stopping` 再到 `stopped`。因此列表里的状态是**读取时刻**的实况。

### `parseInstances` 校验

非空 → 1 MiB → JSON → 根为对象 → 若 `code` 为字符串则视为 daemon 错误 → `instances` 为数组 → 条数 ≤200 → 逐条：

- `id` 为 UUID v4，且不重复（大小写不敏感）
- `name` 非空、≤80 字符、无 ISO 控制字符（与 `InstanceRegistry.create` 的约束一致），且不重复（大小写不敏感）
- `state` 属四值 `stopped`/`starting`/`running`/`stopping`（小写——daemon 用 `name().toLowerCase()`）
- **字段集恰为 `{id,name,state}`**，多一个字段就拒绝

最后一条是有意的：daemon 的列表项只有这三个字段，多出字段说明数据来自别的生产者或端点的演进未同步。

### 允许迁移表

页面内置与 `InstanceStateMachine` 一致的迁移表，并在每行展示「允许迁移到」：

| 当前 | 可迁移到 |
|---|---|
| `stopped` | `starting` |
| `starting` | `running`, `stopped`, `stopping` |
| `running` | `stopping` |
| `stopping` | `running`, `stopped` |

注意 `stopping → running` 是允许的：进程在停止过程中仍可能被报告为运行（例如停止被取消或进程先回到运行态）。这与直觉相反，所以照抄了状态机而不是自己发明。

### 验证

- **页面行为探针 32 项全部通过**：四个状态各接受、大写状态被拒、未知状态被拒；坏 UUID 与 **v0 UUID** 被拒；重复 ID/名称（含大小写变体）被拒；空白名、81 字符名、控制字符名被拒，80 字符接受；额外字段、缺字段、非对象项被拒；201 条被拒、200 条接受；空响应、非 JSON、数组根、daemon 错误信封、**平台信封**、`instances` 非数组均被拒；迁移表四项断言。
- **静态审计 476 项全部通过**（十个页面）。
- **测试套件 47 个类 123 项全部通过**（本轮未改 Java 主源码）。

**限制**：未做真实浏览器测试；未接入真实 daemon（页面仍是粘贴式）；「允许迁移到」只是展示，不能触发操作——启停需要管理员确认令牌。