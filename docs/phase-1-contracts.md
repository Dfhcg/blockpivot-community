# BlockPivot（方寸枢）阶段 1：契约文档

**状态：** 供审阅；本阶段仅定义契约，不包含实现代码。  
**版本：** 0.1-draft · **日期：** 2026-12-15 · **默认时区：** UTC，展示层可本地化。  
**术语：** MUST/必须、MUST NOT/不得、SHOULD/建议按 RFC 2119 解释。

> 安全提示：此前对话中出现过 GitHub Personal Access Token（PAT）明文。它已暴露，应立即在 GitHub 撤销并轮换；不得写入仓库、脚本、日志或本契约，也不要用该 token 创建仓库或推送代码。此阶段不会访问 GitHub 或上传内容。后续如需私有仓库，应由你在本机安全登录后通过最小权限、短期凭据操作。

## 0. 架构边界与基线决策

1. **平台**是账号、档位、卡密、订单占位、订阅到期、绑定授权的唯一商业权威。只接收站点身份/授权校验所需的站点 ID 与经规范化的指纹摘要，以及明确列出的商业 API 请求；绝不接触客户 MC 实例、世界、存档、控制台或游戏日志。
2. **客户站点**持有用户门户与 daemon 连接器，仅缓存有来源/时间戳/有效期的投影，不创建卡密、不裁定权威到期时间，不把游戏数据上送平台。站点调用平台时只发送对应业务 API 所需的用户/兑换资料；授权心跳严格限于绑定 key、指纹摘要与协议元数据。
3. **daemon**只管理站点本机授权范围内的 MC 进程、控制台、资源与插件消息，不含账号/档位/卡密生成、订阅裁决或收费逻辑。daemon 不因客户数量而跨站共享身份；每站点独立随机 API key。
4. **桥接插件**不连接数据库、不存商业权威，不直接发卡；只通过稳定的 daemon 协议执行明确授权的读取/消息转发。
5. 平台↔站点 HTTPS；站点↔daemon HTTPS；日志 WebSocket 使用 WSS。内部服务不得以 HTTP 明文回退。反向代理终止 TLS 时，代理到上游也必须 TLS 或受保护的本机回环/私有网络通道，部署章节另定。
6. 选择 **Vue 3 + TypeScript**：管理/控制台交互以组件化表单和状态视图为主，组合式 API 便于将来分拆模块；最终以官方仓库发行物为依赖来源。选择 **PostgreSQL**：事务/唯一约束/行锁适用于卡密兑换幂等与并发状态变更，JSONB 可容纳受控审计元数据；不存游戏世界数据。选择 **Caddy** 作为反代默认方案，自动化 TLS 配置简洁；如运维标准已有 Nginx 可等价替换，安全边界不变。
7. 所有存储时间用 UTC；金额为整数最小货币单位 + ISO 4217 币种，不用浮点。所有 ID 为随机 UUIDv4 或数据库生成的不可预测 UUIDv4（仅作主键，不作卡密熵）。API 版本前缀 `/v1`；JSON UTF-8；最大请求体、分页上限和限流值由部署配置设定并公开。
8. 依赖仅允许官方项目仓库/官方发布渠道中的依赖；每项外部依赖在后续 `THIRD_PARTY_NOTICES` 记录版本、来源、许可证及用途。不得引入来源不明的 Maven 仓库/镜像。支付接口为占位适配器，不配置真实密钥、不发起真实交易。

## 1. 平台 ↔ 客户站点：数据表、接口与时序

### 1.1 权威表结构（PostgreSQL 概念 DDL）

所有表含 `created_at timestamptz NOT NULL`、`updated_at timestamptz NOT NULL`；业务状态变更通过事务和审计记录完成，禁止物理删除已发行卡密/已发生兑换/订单/订阅。以下字段为契约基线，实施可加字段但不得改变权威归属或安全语义。

| 表 | 关键字段与约束 | 所有者/说明 |
|---|---|---|
| `accounts` | `id uuid PK`; `email citext UNIQUE NOT NULL`; `password_hash text NOT NULL`; `status enum(active,locked,closed)`; `email_verified_at timestamptz NULL`; `auth_version bigint NOT NULL DEFAULT 1` | 平台账号权威。密码使用 bcrypt cost=12（部署基准性能测试后只能上调或经安全评审调整）；不存明文/可逆密码。登录限速与凭据 stuffing 防护。 |
| `tiers` | `id uuid PK`; `code text UNIQUE`; `name text`; `capabilities jsonb`; `price_minor bigint NULL`; `currency char(3) NULL`; `active bool`; `revision bigint` | 平台档位权威。价格/权益仅由平台 API 提供；`capabilities` 只接受 schema 白名单，不接受前端任意功能开关。免费/专业/商业为初始数据而非前端硬编码。 |
| `cards` | `id uuid PK`; `site_id uuid NOT NULL`; `prefix char(4) NOT NULL`; `salt bytea NOT NULL`; `secret_hash bytea NOT NULL`; `lookup_digest bytea UNIQUE NOT NULL`; `lookup_key_version smallint NOT NULL`; `hash_version smallint NOT NULL`; `tier_id uuid FK`; `duration_seconds bigint NOT NULL`; `status enum(issued,redeemed,void,expired)`; `expires_at timestamptz NULL`; `issued_by uuid`; `redeemed_at timestamptz NULL`; `UNIQUE(site_id, prefix, id)`; 索引 `(site_id,prefix,status)` | 只存逐卡独立随机盐 + SHA-256 摘要 + 前四字符前缀；绝不存明文。明文只在批量生成响应展示一次。摘要唯一索引可选 `UNIQUE(secret_hash)`（盐不同会令摘要不同，不能替代碰撞检测）；碰撞检测以规范化卡密的 keyed digest 唯一索引/冲突重试实现，见第 4 节。 |
| `redemptions` | `id uuid PK`; `site_id uuid NOT NULL`; `account_id uuid FK`; `card_id uuid FK NULL`; `card_lookup_digest bytea NOT NULL`; `http_idempotency_key text NOT NULL`; `request_hash bytea NOT NULL`; `outcome jsonb NOT NULL`; `created_at`; `UNIQUE(site_id,account_id,card_lookup_digest)`; `UNIQUE(site_id,account_id,http_idempotency_key)`; `UNIQUE(card_id)` where non-null | 平台兑换事实。成功唯一消费卡；失败尝试可用独立安全审计事件记录，不能让 `card_id` 空值形成冲突。幂等命中同请求返回原结果、请求不同冲突。`outcome` 不含卡密。
| `orders` | `id uuid PK`; `site_id uuid`; `account_id uuid`; `tier_id uuid`; `amount_minor bigint`; `currency char(3)`; `status enum(created,pending,paid,cancelled,refunded,failed)`; `provider_code text DEFAULT 'manual_placeholder'`; `provider_ref text NULL`; `idempotency_key text`; `UNIQUE(site_id,account_id,idempotency_key)` | 支付占位；不接真实渠道。状态 `paid` 只能由受信任的人工/未来经过评审的支付适配器设置，客户端不得提交。 |
| `subscriptions` | `id uuid PK`; `site_id uuid`; `account_id uuid`; `tier_id uuid FK`; `status enum(active,grace,read_only,locked,cancelled)`; `starts_at timestamptz`; `expires_at timestamptz`; `grace_until timestamptz`; `read_only_until timestamptz NULL`（增补，见 §13）; `version bigint`; `source_order_id uuid NULL FK`; `UNIQUE(site_id,account_id)` | 平台权威订阅。延期/变档采用行锁、版本号和审计事件；状态由平台状态机导出，站点只缓存。 |
| `site_bindings` | `id uuid PK`; `site_id uuid UNIQUE`; `account_id uuid FK`; `key_id text UNIQUE`; `fingerprint_digest bytea`; `status enum(pending,active,suspended,revoked)`; `last_seen_at timestamptz NULL`; `grace_days int`; `version bigint`; `bound_at timestamptz` | 平台授权绑定。仅存指纹摘要，不存硬件原始标识。API secret 单独放平台 KMS/权限隔离密钥存储，表内仅 `key_id`/算法版本；轮换支持短暂双 key 窗口。 |

附加平台表（必须实现而不改变上述实体语义）：`api_nonces(key_id, nonce_digest, expires_at, created_at)` 以 `(key_id,nonce_digest)` 唯一；`audit_events(id, actor_id, site_id, action, subject_type, subject_id, outcome, trace_id, safe_metadata, created_at)`；档位/订阅/绑定变更审计不可改写。审计元数据禁放口令、token、卡密、签名原文、游戏数据。

> `citext` 若不使用扩展，邮箱规范化后由 `lower(email)` 唯一索引实现。UUID 仅标识用途；严禁 UUID 截断用作卡密。

### 1.2 平台公开 API 清单

所有请求均经第 8 节签名认证；响应统一 `{ "data": ..., "traceId": "..." }`，错误统一 `{ "error": {"code":"...","message":"...","retryable":false}, "traceId":"..." }`。校验错误不回显秘密或卡密。涉及写操作必须提供 `Idempotency-Key`（站点侧生成 CSPRNG 128-bit 随机值；卡密兑换的业务幂等键另按第 4 节定义）。

| 方法/路由 | 用途/权限 | 核心语义 |
|---|---|---|
| `POST /v1/site/authorize` | 绑定授权校验 | 校验绑定、签名、指纹摘要；返回授权状态、服务器时间、绑定版本及宽限配置；不可夹带游戏数据。 |
| `POST /v1/site/heartbeat` | 站点保活 | 只更新 `last_seen_at`，接收 site ID/key ID/指纹摘要/版本；返回授权与状态同步游标。 |
| `GET /v1/site/catalog/tiers` | 站点展示 | 返回当前公开档位、价格、币种、权益及 `revision`；不接受客户端覆盖。 |
| `GET /v1/site/subscription` | 用户/站点可见订阅投影 | 返回 tier/status/starts/expires/version/服务器时间；需要主体授权。 |
| `POST /v1/cards/validate` | 卡密可用性检查 | 只返回可兑换/不可兑换和泛化原因，不泄露存在性、归属或候选信息；检查不预留卡密。 |
| `POST /v1/cards/redeem` | 兑换 | 要求用户主体、站点授权、卡密和幂等键；在同一平台数据库事务内锁卡并写兑换及订阅变更。卡密只通过 TLS 请求体发送，服务端日志脱敏。 |
| `GET /v1/account/cards` | 我的卡密状态 | 只返回当前主体可见的脱敏摘要（如前缀、状态、兑换时间），不返回可再次使用的明文。 |
| `POST /v1/orders` | 创建支付占位订单 | 创建 `pending`，明确响应“暂未接入支付”；不得假报成功。 |
| `GET /v1/orders/{id}` | 查询占位订单 | 主体/站点隔离。 |
| `POST /v1/site/refresh` | 拉取授权投影 | 支持 `If-None-Match`/版本游标，站点可缓存；投影包含签发时间、过期时间、版本号。 |

平台管理 API（仅后台强认证 + RBAC + CSRF 防护 + 审计）：档位增改、站点绑定/解绑、批量卡密生成/作废、订阅查询/人工调整、订单占位状态、审计查询。批量卡密明文仅在生成响应展示一次；禁止后台重新取回。高危变更需管理员二次确认/重认证。站点不能管理其他站点对象。

### 1.3 文字时序

**初次绑定：** 管理员创建待绑定记录 → 平台生成一次性绑定材料 → 客户站点运维安全配置 site ID/key（密钥不进前端）→ 站点以签名请求发送 site ID、key ID、指纹摘要 → 平台原子校验并置 `active`、递增 `version` → 返回短期授权投影 → 站点加密缓存并记录 `fetched_at`/`valid_until`。不得自动采集硬件原始标识或 MC 数据。

**目录/状态同步：** 站点定时签名拉取 tiers 与 subscription → 平台按服务端权威时间计算状态并返回版本/ETag → 站点验证 HTTPS、响应签名/证书策略、版本单调性 → 加密写缓存 → 前端只读站点本地 API 投影。连接失败不覆盖旧缓存的权威字段，仅更新 `last_attempt_at` 并按第 6 节推进本地保守降级状态。

**卡密兑换：** 用户登录平台签发身份或经后端受信任的 token 透传 → 站点后端以自身 site 身份和用户 token 调平台 `redeem` → 平台验证签名/主体、限流，查前缀候选并逐条常数时间比对 → 开启 DB 事务、锁唯一卡记录、检查状态/站点/期限 → 写 redemption 与订阅延期/状态版本、审计 → commit → 返回脱敏结果 → 站点写加密缓存投影。任何失败回滚卡状态/订阅/成功兑换事实；重复相同幂等请求返回原成功响应，不重复延期。

**站点离线恢复：** 站点发现平台不可达 → 按最后一次成功同步时间计宽限并限制敏感商业能力 → 恢复联网后先做签名授权刷新、校验 binding/subscription 单调版本与服务器时间 → 接受平台权威状态并审计恢复 → 逐步恢复被暂停能力；离线期间不自行改写到期时间、不补造兑换或订单。

## 2. 客户站点 ↔ daemon：路由、WS 与鉴权

### 2.1 身份与授权

站点后端是 daemon 的唯一网络客户端；浏览器不得持有 daemon API key。初始部署时 daemon 生成每站点独立的 32-byte CSPRNG API key（Base64URL 展示一次），只以 `HMAC-SHA-256` verifier 存储；配置文件权限仅服务账号可读。`X-BP-Daemon-Key` 经 TLS 发送，恒定时间比较；支持双 key 轮换（新 key 验证生效、确认切换后撤旧）。生产强制 TLS/WSS，允许的本机回环例外必须显式配置并禁止公网监听。每请求限速、请求体上限、来源网络 ACL、授权动作 RBAC；只读与进程控制权限分开。不得把 key 写日志、URL、浏览器存储。错误响应统一：`{"code":"DAEMON_NOT_FOUND","message":"Resource not found","traceId":"..."}`，不给内部路径/异常栈。

所有 REST 请求可以带 `X-BP-Request-Id`（UUIDv4，仅关联追踪），不能代替认证/重放防护。破坏性动作（停止/强杀/删除实例/执行任意命令）必须有站点管理员授权；daemon 本身拒绝未授权主体。实例路径必须经规范化后限制在 daemon 配置的根目录，禁止路径穿越/符号链接逃逸。

### 2.2 路由表

| 方法/路径 | 作用 | 访问级别 |
|---|---|---|
| `GET /api/v1/health` | 进程健康与协议版本；不泄露主机信息 | 只读 key |
| `GET /api/v1/instances` | 实例 ID、状态、受限展示名称 | 只读 key |
| `GET /api/v1/instances/{instanceId}` | 状态/资源快照 | 只读 key |
| `POST /api/v1/instances/{instanceId}/start` | 启动，异步返回 operation ID | 管理员确认 |
| `POST /api/v1/instances/{instanceId}/stop` | 优雅停止；超时可请求强制停止，第二次确认 | 管理员确认 |
| `GET /api/v1/instances/{instanceId}/console` | 分页读取有界环形缓冲，默认脱敏 | 控制台只读权限 |
| `POST /api/v1/instances/{instanceId}/console/input` | 向 stdin 写一行；禁止隐式 shell 拼接；危险命令策略/二次确认 | 管理员确认/专门权限 |
| `GET /api/v1/instances/{instanceId}/metrics` | CPU/内存/磁盘/TPS 快照和采样时间 | 只读 key |
| `GET /api/v1/instances/{instanceId}/events` | WebSocket 日志/状态流（见下） | 只读 key + WS 握手鉴权 |
| `POST /api/v1/plugins/{pluginId}/messages` | 受限转发白名单插件消息 | 插件消息权限，schema 校验 |
| `POST /api/v1/cards/validate` | 转发平台卡密校验请求；daemon 不验证商业规则，不保存卡密 | 专用转发权限；无请求/响应正文日志 |
| `GET /api/v1/ai/skills` / `POST /api/v1/ai/skills/{skillId}:invoke` | 注册技能清单与受控调用 | 每技能授权；高危确认 |

任何不存在资源对未授权主体返回统一错误，避免对象枚举。REST JSON 时间 RFC3339 UTC；分页游标不含敏感数据。

### 2.3 WebSocket `/api/v1/instances/{id}/events`

通过 HTTPS API 获取一次性、单次使用、60 秒有效的 WS ticket（其本身仍由 `X-BP-Daemon-Key` 鉴权）；客户端通过 WSS 握手头 `Authorization: Bearer <ticket>` 发送，禁止 query string 放 key/token。ticket 绑定 instance、权限、过期时间、nonce，使用后立即作废。连接每 25 秒 ping，客户端 60 秒无 pong 关闭；重连使用带上限指数退避。

服务端→客户端信封：

```json
{"schema":"bp.daemon.event/1","eventId":"随机UUIDv4","instanceId":"随机UUIDv4","seq":1842,"at":"2026-12-15T01:00:00Z","kind":"console.line","data":{"line":"[INFO] Ready","stream":"stdout"}}
```

`kind` 允许：`console.line`（`line` 最大 16 KiB，控制字符清理；敏感串脱敏）、`instance.state`（`from`,`to`,`operationId`）、`metrics.sample`（CPU/内存/TPS 和采样周期）、`stream.gap`（丢失序号范围）、`heartbeat.ping`。未知 schema major 拒绝；未知 kind 忽略并告警。客户端→服务端只允许 `heartbeat.pong` 与 `stream.ack`；不能在 WS 上发控制台命令。消息上限 64 KiB；队列/环形缓存有界，慢客户端断开并以 gap 告知。`seq` 每实例单调递增但不作为安全 nonce。

## 3. daemon ↔ 桥接插件协议

插件只连接本机 daemon 的 TLS/WSS 端点（开发可配置 localhost，但必须显式开启），通过安装期注册的插件身份凭据认证；身份凭据由 daemon 独立随机签发、逐实例/站点隔离、可撤销，插件不得复用 daemon 管理 API key。协议传输 JSON UTF-8，REST/WS 字段与加载器无关；所有实现使用 schema major `bp.bridge/1`。消息含 `requestId` UUIDv4（仅关联）、`sentAt` 和业务字段；涉及有副作用技能还含一次性 nonce 与过期时间。

### 3.1 握手与心跳

插件启动 `POST /bridge/v1/hello`：

```json
{"schema":"bp.bridge.hello/1","pluginInstanceId":"uuid","loader":"paper","minecraftVersion":"1.21.4","bridgeVersion":"1.0.0","capabilities":["player.inventory.read","offline.playerdata.read"],"protocolMajor":1}
```

服务器返回 `sessionId`、`serverTime`、`heartbeatSeconds`、`leaseExpiresAt`、协商能力白名单、最大消息尺寸。`loader` 枚举仅供诊断/兼容协商，不改变后续 payload 字段。能力需最小授权，未识别版本拒绝敏感能力。每 30 秒 `POST /bridge/v1/heartbeat` 发送 session、递增 `counter`、当前能力摘要；daemon 60 秒租约过期则撤销会话并记录安全事件。重放 counter 或过期会话拒绝。不得在心跳上传玩家列表、世界数据、日志或环境指纹。

### 3.2 在线背包与离线 NBT 只读查询

请求 `POST /bridge/v1/query/player-inventory`：

```json
{"schema":"bp.bridge.inventory-query/1","requestId":"uuid","playerId":"规范UUID","includeEnderStorage":false}
```

响应 `{"schema":"bp.bridge.inventory-result/1","requestId":"uuid","playerId":"规范UUID","online":true,"capturedAt":"RFC3339","items":[{"slot":0,"item":{"namespace":"minecraft","itemId":"stone","count":64,"displayName":"Stone","lore":[],"enchantments":[],"components":{}}}]}`。严格只读，不允许查询任意文件路径；离线查询按 UUID 映射到配置世界数据根中受限 `.dat` 文件，由 daemon 提供安全文件句柄或插件使用平台官方 API 读取，不能让插件接受路径字符串。查询结果按权限过滤，默认屏蔽敏感 NBT/自定义 payload；最大条目/字节数有界。

离线 `POST /bridge/v1/query/offline-playerdata` 使用 `playerId`、白名单 `sections`（例如 `inventory`,`enderStorage`,`locationSummary`）和 `requestId`，响应包含 `online:false`、`sourceVersion`、规范化只读投影。原始 NBT 默认不出接口，不可写回 `.dat`；读写冲突/损坏只返回泛化错误并留内部 trace。授权按玩家数据读取权限区分。位置字段仅在管理员明确请求时允许。

### 3.3 物品详情

物品 DTO 固定字段：`namespace`、`itemId`、`count`、`displayName`、`lore[]`、`enchantments[{id,level}]`、`components{}`、`legacyData?`。`components` 是有版本化命名空间的受限 JSON 值，不携带任意 NBT 二进制；无法识别组件保留安全摘要，不伪造信息。字段含义与命名在所有加载器一致；加载器只负责映射。字符串长度、嵌套深度和总字节数均有限制。

### 3.4 卡密校验转发

插件向 daemon `POST /bridge/v1/commerce/card-check` 提供 `{schema,requestId,cardCode,siteContext}`。daemon 不校验、不哈希缓存、不落盘，只经站点配置的商业服务连接器转发平台；平台决定商业结果。响应仅 `{valid,reasonCode,subscriptionProjection?}`；卡密和 token 必须在内存最短驻留，禁止日志/遥测/异常内容；失败不得把原文返回客户端。禁止插件或 daemon生成、兑换、作废卡密。

### 3.5 AI 技能注册/调用

插件在 hello 后注册 `skillId`（自定稳定命名）、`displayName`、`description`、`inputSchema`（受限 JSON Schema 子集）、`risk` (`read_only`,`reversible`,`high_risk`)、`permissions[]`、`supportsRollback`。调用格式：

```json
{"schema":"bp.bridge.skill-invoke/1","requestId":"uuid","skillId":"world.inspect","actorId":"uuid","arguments":{},"approval":{"approvalId":"uuid","approvedBy":"uuid","approvedAt":"RFC3339","expiresAt":"RFC3339"}}
```

回执含 `status`,`result`（有界/脱敏）、`auditId`,`rollbackToken?`。高危操作没有未过期且主体/参数匹配的管理员确认必须拒绝；AI 不得提升权限。仅声明且测试过可回滚的低风险动作可申请自动执行；每次调用包含 actor、参数摘要、授权决策、结果、回滚状态的不可抵赖审计。回滚 token 不可写日志，单次使用且短期有效。插件执行异常必须报告失败，不吞异常。

## 4. 卡密格式、哈希、幂等键、事务边界与回滚

### 4.1 格式与熵

选定 **24 个随机字符，分 4 组，每组 6 字符**：`XXXXXX-XXXXXX-XXXXXX-XXXXXX`。字符集严格为 `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`（24 个大写字母，排除 I/O，加数字 2–9，合计 32 字符）。总熵 `24 × log2(32) = 120 bit`。用 Java `SecureRandom` 每字符独立均匀抽取（避免取模偏差：拒绝采样），不能用 Math.random、时间戳、UUID 截断或自定义可预测种子。展示格式中的连字符不参与校验；规范化仅移除连字符并转大写，其他字符直接拒绝。

### 4.2 生成与存储

每卡生成独立 16-byte `salt`，存 `SHA-256(salt || normalizedCardBytes)`。为高熵凭证 SHA-256 足够，盐确保逐卡独立；比较摘要使用常数时间函数（Java `MessageDigest.isEqual` 或经验证等价实现），不提前因首字节不等退出。存前 4 个卡字符用于候选缩小（前缀仍有约 20 bit 信息，不视作秘密）。为同时处理唯一碰撞检测与随机盐哈希不可唯一约束的性质，另存平台密钥 `K_card_index` 计算的 `HMAC-SHA-256(K_card_index, normalizedCardBytes)` 作为 `lookup_digest UNIQUE`；该索引密钥置于 KMS/密钥文件，key version 随记录存储。此字段是不可逆唯一索引，不是普通裸 SHA。数据库中严禁卡密明文。生成服务计算候选后插入；唯一冲突则丢弃候选并重新用 CSPRNG 生成，有限重试后整体失败告警，不泄露碰撞卡值。批次事务可分片，但每一张卡必须原子写入；只在首次响应逐卡展示明文，响应若丢失不能重新取回，管理员只能作废未兑换卡并重发。

### 4.3 兑换幂等与事务

业务幂等键语义定义为 `(siteId, userId, HMAC-SHA-256(K_card_index, normalizedCardCode))`，对应 `redemptions` 的复合唯一约束；**数据库不保存原始卡密或其无盐摘要**。这是“站点 ID + 用户 ID + 卡密哈希”的密钥化实现，可防数据库泄露后离线猜测。HTTP `Idempotency-Key` 仅用于传输重试关联，另有唯一约束，不能替换业务唯一键。同一业务键关联不同 HTTP 幂等键也只允许首次兑换成功并返回其原结果；若请求参数摘要不同则返回 `IDEMPOTENCY_CONFLICT`。

事务步骤：先在事务外做输入格式校验和计算 lookup digest（不持久化原文）→ `BEGIN` → 按业务幂等键尝试获取/创建兑换处理记录并锁定冲突行 → 以 lookup digest 精确取卡并 `SELECT ... FOR UPDATE` → 校验 site 归属、issued 状态、时效、订阅账户状态 → 将卡置 `redeemed`、把该事务内仅成功兑换的事实写入 redemption → 锁定 subscription → 按产品策略在原 `max(now,expires_at)` 基础累加档期秒数/升级权益，更新状态/version → 写审计 → `COMMIT`。计时统一用平台 DB/受信任服务器 UTC，不用客户端时间。余额/期限计算溢出拒绝。处理中的幂等行不可先于兑换提交成独立“处理中”事实；可用事务级 advisory lock 或唯一插入冲突等待协调并发。

同键并发由唯一索引/事务锁串行化：如果已成功，返回首次持久化的脱敏 outcome；若同键 `request_hash` 不同，返回 `IDEMPOTENCY_CONFLICT`。校验失败不消费卡，写事务整体回滚；卡状态/站点不匹配统一泛化错误防探测，必要时仅写独立安全审计事件。commit 前任何失败一律 rollback，卡保持原状态、订阅不变、无成功兑换记录；commit 后响应丢失，重试读出原结果，不重复延期。作废/过期用状态转换和审计，不删除。

## 5. 到期降级状态机与能力矩阵

订阅平台状态由服务端时钟判定；状态只允许单向推进，续费/恢复通过明确事件恢复，不由站点自行回拨。

| 状态 | 进入条件 | 能力 | 数据行为/退出 |
|---|---|---|---|
| `正常 active` | `now < expires_at` 且授权有效 | 按 tiers capabilities 提供功能；daemon 本地实例控制不受站点商业失联直接破坏 | 缓存平台签名投影；到期进入 `grace`。 |
| `宽限 grace` | 到期后配置宽限期内，或站点短期失联宽限 | 已创建实例可继续运行/查看/备份；禁止购买权益、创建新的付费功能资源、卡密状态变更；高阶地图/AI 新任务可暂停。对已有任务采取安全收尾 | 数据不删；联网确认续订回 active，宽限截止进入 read_only。 |
| `只读 read_only` | 宽限届满、平台明确暂停/降级，或授权状态无法安全确认超过失联宽限 | 仅查看账户/订阅缓存、实例状态/资源、导出已有用户数据；禁止启动新实例、写控制台命令、修改配置、商业兑换与创建任务。已运行 MC 进程默认不断服、不杀服；尊重用户数据可访问性 | 本地数据保留；恢复有效订阅/授权且平台确认后回 active/grace；管理员可申请数据导出。 |
| `锁定 locked` | 平台明确撤销/欺诈/安全事件，或站点配置的长期失联上限 | 禁止站点商业写操作及 daemon 写控制；允许运维管理员只读导出/备份和恢复授权流程。默认不自动停止正在运行的 MC 进程，除非本地管理员单独确认或法律/安全处置策略要求 | 不物理删除任何本地数据；只能经平台恢复授权+管理员复核退出，记录审计。 |

`取消` 为订阅终态但按到期时间进入宽限/只读；`revoked` 绑定状态可直接触发 locked。任何状态变更必须原子更新版本，发审计事件。站点 API 在降级时后端强制校验，不能仅隐藏前端按钮。付费能力清单由平台 tiers 下发，降级执行器只套用本地映射白名单，不执行平台下发代码。

## 6. 断连宽限期、判定和恢复

默认参数：站点每 5 分钟尝试 heartbeat；投影有效期 15 分钟；平台不可达后 **72 小时连接宽限**，但断连期间按最后已知订阅剩余有效期取更严格者；到 72 小时进入 `read_only`，持续 **30 天**无法认证后进入 `locked`。部署可收紧，不可无审计地放宽；初次绑定若从未成功同步则 fail closed（仅提供本地诊断/导出，不启用商业特权）。这些天数是默认产品策略，不是订阅延长期。

判定使用单调时钟计算进程运行期间间隔，并将可信 UTC `last_success_at` 持久化；检测本机时钟大幅回拨、缓存损坏、密文认证失败或版本回滚时按更严格状态处理并告警。缓存记录 `fetched_at`,`valid_until`,`server_time`,`binding_version`,`subscription_version`,`tier_revision`,`source_signature`。平台投影签名验证失败不得更新缓存。

恢复时：网络恢复 → HTTPS/TLS 校验 → 重新签名授权请求 → 平台返回最新 binding/subscription 版本及权威时间 → 本地验证签名、site ID、nonce、版本不倒退 → 原子替换加密缓存 → 记录恢复审计 → 按新平台状态恢复功能。若平台明确撤销/订阅仍过期，不能因恢复联网而自动解锁；需要重新订阅或管理员处理。离线期间累积队列只允许非敏感、明确授权的诊断元数据；不得缓存卡密明文、待兑换卡密或游戏数据待上传。

## 7. 多加载器适配矩阵与 API 演进

支持目标矩阵（构建矩阵需逐格验证；运行时以对应官方 API 可用性为准，不承诺不受上游 EOL 影响）：

| 加载器 | 1.16.5 | 1.18.2 | 1.19.4 | 1.20.x | 1.21.x | 适配原则 |
|---|---|---|---|---|---|---|
| Paper | Paper API（其 API/运行时基线按对应版本官方文档） | Paper API | Paper API | Paper API；1.20.5+ 新物品组件 | Paper API；组件模型 | Bukkit/Paper 实现层只映射事件/玩家/物品，核心不依赖 Bukkit 类。 |
| Spigot | Spigot API | Spigot API | Spigot API | Spigot API；新版本组件支持差异需能力探测 | Spigot API | 不假定 Paper-only API；与 Paper 适配可共享薄 Bukkit 层但单独编译/运行测试。 |
| Fabric | Fabric Loader + Fabric API（版本锁定兼容 MC） | 同 | 同 | 同；1.20.5+ 组件 | 同 | 官方 Fabric API/Minecraft 映射适配；入口与事件订阅独立模块。 |
| Forge | Forge 官方 API（目标版本官方可用性核验；旧版 1.16.5/1.18.2/1.19.4/1.20.x） | Forge API | Forge API | Forge API；版本特定组件映射 | 不将 Forge 作为 1.21.x 默认承诺，需核验官方发行支持；缺席时标记不支持 | 仅在官方支持版本有对应发行物；不以兼容声明替代实测。 |
| NeoForge | 1.16.5/1.18.2/1.19.4/1.20.x 若无官方适配版本则明确“不支持” | 同左 | 同左 | NeoForge 官方支持分支（重点验证 1.20.4+） | NeoForge 官方支持分支 | 不伪造历史版本支持；按官方版本矩阵发独立适配物。 |

共享核心模块只含协议 DTO、JSON schema 校验、心跳/重试、权限策略接口、规范化物品模型；不得引入任一加载器类型。每个加载器薄层实现 `PlayerAccess`,`ItemSnapshotMapper`,`LifecycleHooks`,`PermissionBridge`。每个 loader/MC 版本独立构建产物，不强行跨加载器单 jar；Gradle 多模块和依赖约束仅使用官方仓库发行依赖。适配能力启动时报告协议一致的 capability 列表；不支持的读法明确返回 `CAPABILITY_UNAVAILABLE`。

**NBT/物品 API 变化：** 1.20.5 起 Minecraft 物品数据从大量基于旧 NBT tag 的表示迁向 Data Components，物品组件、序列化与访问路径存在版本差异。适配层将旧版本 NBT 与新版本 components 映射至统一 Item DTO；核心层不暴露 NBT 类。离线 `.dat` 读取采用版本识别 + 有界只读解析器，未知版本只输出最小安全摘要或拒绝，不写回；1.20.5 后不能假设原有物品 NBT 布局可直接解释为新组件。实际模块/类/API 名按目标版本官方文档核实，不在此绑定可能变化的内部实现。

## 8. 签名与防重放

**算法：** `HMAC-SHA-256`；比较 32-byte MAC 常数时间。每站点独立 256-bit 随机 secret，key ID 与 secret 分离；平台存密钥管理服务/受限密钥文件中，站点从环境注入的秘密管理器或权限 0600 密钥文件读取，绝不进前端/仓库/日志。TLS 仍强制；HMAC 不替代 TLS。

每个签名请求必须包含：`X-BP-Key-Id`、`X-BP-Timestamp`（Unix 秒 UTC）、`X-BP-Nonce`（CSPRNG 16 bytes Base64URL，无 padding）、`X-BP-Content-SHA256`（原始 body SHA-256 hex）、`X-BP-Signature`（Base64URL HMAC）。签名原文按 UTF-8 LF 拼接：

```text
BP-HMAC-SHA256-V1\n{UPPERCASE_METHOD}\n{canonical_path_and_sorted_query}\n{timestamp}\n{nonce}\n{lowercase_body_sha256}\n{key_id}
```

Canonical path 必须百分号编码规范化、拒绝重复/歧义 query key；代理不得改写已签名路径。响应敏感授权投影另附平台响应签名，或通过 TLS + 受信任平台证书和短有效期保护；优先响应签名 `X-BP-Response-Signature` 覆盖状态码、响应 body hash、请求 nonce、server time。

**时间窗：** 平台与客户端时间差最多 ±300 秒；过期/未来过远请求拒绝 `SIGNATURE_TIME_INVALID`。**nonce：** 16 byte CSPRNG；平台先验证签名，再原子插入 `(key_id, SHA-256(nonce), expires_at)` 唯一记录；重复冲突一律拒绝 `REPLAY_DETECTED`。保留不少于 10 分钟（时间窗 + 容错），清理过期记录异步执行；清理不影响唯一性窗口。nonce 存储高可用部署必须具备跨节点原子唯一性（共享 PostgreSQL），不可用则写请求 fail closed。响应重试需生成新 nonce；业务写请求用幂等键避免副作用重复。密钥轮换支持 active/next 双 key 最长 24 小时，撤销 key 立即拒绝并审计。签名失败响应不区分 key 存在与否，限速并记录安全事件但不记录原文/密钥。

## 9. 客户站点缓存加密

本地敏感缓存包括平台 access/refresh token（若有）、卡密兑换状态/脱敏关联、绑定授权投影及敏感账户标识。公开 tiers 可缓存但需验证来源/版本。浏览器只获取站点后端授权后的最小投影；不能读密文密钥，禁止 localStorage 保存长期 token。

**静态加密：** AES-256-GCM，随机 96-bit nonce 每次加密唯一，认证 tag 128-bit；AAD 包含 `site_id || record_type || schema_version || key_version`。密文记录 `{algorithm,keyVersion,nonce,ciphertext,tag,updatedAt}`；不得复用 nonce。密钥至少 256-bit，由环境变量注入的外部密钥管理器引用或权限 0600 的密钥文件读取，生产优先 KMS/secret manager；不硬编码、不提交仓库、不放数据库同一权限域。应用启动时执行密钥存在性与解密自检；密钥缺失、错 key 或 tag 校验失败则拒绝启用商业功能并安全启动为只读诊断模式，不生成默认密钥、不静默清空数据。

**轮换：** 密钥以 `keyVersion` 标记；新写只用当前版本，读取时按受限旧版本 key 解密；轮换流程先安全配置新 key → 验证 → 后台分批解密/重加密并事务替换 → 校验计数/抽样认证 → 撤销旧 key；全过程审计，不记录明文。紧急泄露时撤销旧 key、失效相关缓存并强制重新向平台同步/重新认证。密文备份需与密钥分离保存并定期恢复演练。卡密明文不应被站点缓存；若兑换请求失败，不持久化待重试明文。

## 10. 通用错误、可观测性与日志

HTTP 错误码包括 `AUTH_REQUIRED`,`AUTH_DENIED`,`SIGNATURE_INVALID`,`SIGNATURE_TIME_INVALID`,`REPLAY_DETECTED`,`IDEMPOTENCY_CONFLICT`,`CARD_UNAVAILABLE`,`SUBSCRIPTION_READ_ONLY`,`DAEMON_UNAVAILABLE`,`CAPABILITY_UNAVAILABLE`,`VALIDATION_FAILED`,`INTERNAL_ERROR`。消息对用户安全、非枚举；每响应附 `traceId`。结构化日志用字段 allowlist；必须对 password、token、API key、卡密、签名、完整请求体、玩家 NBT、控制台敏感数据做默认禁止或脱敏；禁止在异常栈、指标标签、追踪 baggage 中携带秘密。卡密只允许在发卡响应通道明文出现一次，不写审计。高危操作必须管理员再次确认；AI 所有执行有审计，自动执行仅限可验证回滚的低风险操作。

## 11. 原创性说明与命名注册表

本项目将自行定义以下命名和字段，**不抄袭、复制、改编或移植任何第三方代码**，也不复制或仿照第三方 UI（包括页面布局、视觉风格、图标组合、插画、文案、动效、交互流程等具有识别性的表达），更不仿造第三方产品的包名、类名、命令名、权限节点、配置键、协议字段或其他受保护/易混淆元素。只使用自行编写的实现、自行创作或有明确许可的素材；引用第三方依赖时仅按其许可证使用并记录，不复制其源代码或 UI 资产。功能需求可以是通用概念，但实现表达、视觉设计和命名须独立创作。开始编码前，需对自定命名及 UI 草案做仓库/公开资料冲突检查；发现实质性相似或授权不明素材即停止使用、重做并记录。此声明为项目约束，不宣称对常见通用词（如 `heartbeat`、`inventory`、HTTP、JSON、UUID、HMAC）拥有专有权，也不替代法律审查。

- 项目/产品：`BlockPivot`、`方寸枢`。
- 插件根包：`com.blockpivot.bridge`（用户指定）；推荐自定义子包 `com.blockpivot.bridge.core`, `.paper`, `.fabric`, `.forge`, `.neoforge`。类名与方法名尚未实施，编码时建立唯一命名清单并搜索校验。
- 自定 REST 根路由：平台 `/v1/site/*`,`/v1/cards/*`,`/v1/orders/*`；daemon `/api/v1/*`；插件通道 `/bridge/v1/*`。
- 自定 schema 标识：`bp.daemon.event/1`,`bp.bridge.hello/1`,`bp.bridge.inventory-query/1`,`bp.bridge.inventory-result/1`,`bp.bridge.skill-invoke/1` 等本文件所列 `bp.*` schema；字段包括 `schema`,`traceId`,`eventId`,`instanceId`,`requestId`,`pluginInstanceId`,`protocolMajor`,`capabilities`,`heartbeatSeconds`,`leaseExpiresAt`,`playerId`,`includeEnderStorage`,`capturedAt`,`sourceVersion`,`namespace`,`itemId`,`displayName`,`lore`,`enchantments`,`components`,`risk`,`supportsRollback`,`approval`,`rollbackToken` 等。
- 自定状态/错误/事件：实例 `stopped/starting/running/stopping`；商业 `active/grace/read_only/locked`；卡密 `issued/redeemed/void/expired`；WS `console.line`,`instance.state`,`metrics.sample`,`stream.gap`,`heartbeat.ping`,`heartbeat.pong`,`stream.ack`；错误码见第 10 节。
- 自定头部：`X-BP-Key-Id`,`X-BP-Timestamp`,`X-BP-Nonce`,`X-BP-Content-SHA256`,`X-BP-Signature`,`X-BP-Response-Signature`,`X-BP-Daemon-Key`,`X-BP-Request-Id`；签名方案标识 `BP-HMAC-SHA256-V1`。
- 卡密契约：32 字符集、24 字符/4×6 格式、120-bit 熵、逐卡盐、SHA-256 摘要及 HMAC 唯一索引（第 4 节）。
- 自定 API 权限/能力标识：`player.inventory.read`,`offline.playerdata.read` 及本契约涉及的 capability/role；不得复用其他插件命令或配置键。
- UI 原创要求：不复制/临摹任何现有管理面板、控制台、地图或插件 UI 的页面结构、视觉风格、图标、插画、文案、动画或独特交互；自行设计 BlockPivot 的信息架构、布局、配色与组件，并对素材保留来源/许可证记录。不得用第三方截图、资源包或代码生成近似复刻。
- 未定义任何可冒充已有第三方产品的命令名、权限节点或配置键；实现阶段必须选用 `blockpivot.*` 独有命名空间并进行冲突检查。第三方依赖按官方渠道与各自许可证单独登记；本项目不复制任何第三方源码、类名、包名、配置、协议、UI 设计或素材。尚未下载或复用任何第三方代码。

## 12. 阶段 1 审阅清单与后续边界

本阶段交付并等待审阅的九项：①权威表/接口/时序；②站点↔daemon 路由/WS/鉴权；③daemon↔插件握手/心跳/NBT/物品/卡密/AI；④卡密幂等与事务回滚；⑤到期状态与能力；⑥断连宽限及恢复；⑦加载器矩阵及 1.20.5+ 变化；⑧签名和防重放；⑨站点缓存加密及轮换。另含原创性说明。

**本阶段不包含代码、构建脚本、测试、Docker、GitHub 操作或支付接入。** 用户确认本契约后，阶段 2 才开始 daemon 实现；若审阅要求调整，应先修订契约并再次确认，再进入阶段 2。之后各阶段按既定顺序逐阶段交付、停下等待确认；不因“一次性搞完整个项目”绕过用户指定的分阶段审阅门槛。

## 13. 契约增补（2026-12-17）：`subscriptions.read_only_until`

**动机**：`SubscriptionStateMachine.Subscription` 的不变式要求 `state=read_only` 必须携带一个可与 `now()` 比较的截止时刻（`GRACE` 同理要求 `grace_until`）。001 迁移只有 `grace_until`，于是 `read_only` 在纯状态机与投影里存在、在数据库里不可表示：面向运维的 `GET /v1/site/subscription` 要么不接，要么在渲染时**编造**一个期限。编造等于凭空给站点一个商业权限边界，与「平台是唯一商业权威」这条契约冲突。

**增补**：`db/migrations/002_subscription_read_only_until.sql` 增加 `read_only_until timestamptz NULL`，并加两条约束——`status='read_only'` 时该列非空；该列非空时不得早于 `expires_at`。列可空是因为只有 `read_only` 需要它。

**不做的事**：迁移不回填 `now() + 30d`。§6 的 30 天是**默认产品参数**（部署可收紧、不可无审计放宽），把它当成已有事实写进历史行，等于替运营宣布一个从未被决定的期限；若库中存在 `status='read_only'` 且无期限的行，让约束拒绝迁移、由人来定，比代码猜更安全。

**机器投影已跟随（同日）**：`SiteSubscriptionCursor.Row` 与 refresh 游标改读五列（含 `s.read_only_until`），投影正文 `version` 由 1 升到 2 并新增 `subscription.readOnlyUntil` 字段（无期限时为 `null`，字段恒在，形状不随状态变化）。站点侧把正文当作不透明字节、按收到的原字节验签，因此正文加字段不需要客户端改动；代价是缓存正文的 ETag 变化一次，这正是内容变了应有的表现。`Row` 复刻迁移 002 的两条规则（`read_only` 必须有期限、期限不得早于 `expires_at`），坏行按游标既有语义降为「无订阅」而不是编造边界。
**仍未闭合**：订阅写入侧尚不产生 `read_only` 行，`read_only_until` 目前由运维/迁移脚本维护；站点侧不解析正文，因此该期限尚未参与 `OfflineDegradation` 的判定输入。
