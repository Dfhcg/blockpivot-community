# 阶段 6：站点连接器、投影、加密缓存与离线降级

当前仅为阶段 6 起始切片，不能视为验收完成。

状态更新（2026-12-17）：heartbeat、加密缓存、离线降级、投影签名均已有实现与探针；站点侧已签名
HTTP 客户端 `PlatformClient` 已补齐（响应验签），并且 `PlatformProjectionSource` 已实现
`SiteHeartbeatClient.Transport`：`POST /v1/site/refresh` → 验响应签名 → 验投影签名 → 加密缓存整条链路
在真实回环 API 上跑通。**阶段 6 仍未验收**——缺初次绑定端到端流程、真实 TLS/证书策略校验、密钥轮换演练。

## 已实现

- `SubscriptionProjection`：由权威 `SubscriptionStateMachine` 状态派生能力集合与有界有效窗口；`allows` fail-closed。未签名、未缓存、未接入站点/daemon。
- `CsrfTokens`：为后续 cookie 管理界面准备的 CSRF 令牌原语（32 字节 CSPRNG、恒时比较）；当前 Bearer API 尚未使用 cookie，未接入路由。
- `OfflineDegradation`：断连/离线判定器（阶段 1 第 6 节默认参数：心跳 5 分钟、投影 TTL 15 分钟、断连宽限 72 小时、30 天锁定）。输入为 last_success_at、projection valid_until、当前时钟、persisted max now、cacheIntact、everSynced。缺失/损坏/时钟回拨一律更严格状态；`grantsCommercialCapabilities` 仅 ACTIVE 为 true。**尚未接入单调时钟源或持久化层。**
- `ProjectionCache`：AES-256-GCM 投影缓存原型。记录 metadata：siteId、binding_version、subscription_version、tier_revision、fetched_at、valid_until、server_time、source_signature；AAD 由 metadata 与 signature 摘要构成；解密失败/篡改返回 null；`isRollback` 拒绝版本倒退。
- `ProjectionCacheFile`：原子文件缓存——写入同目录临时文件、fsync、原子重命名（要求 ATOMIC_MOVE，POSIX 权限 0600 可用时设置）；`load` 同时校验 metadata 与 GCM，篡改/损坏返回 null；`store` 前先解密现有记录比对版本（回滚或现有记录无法认证时拒绝覆盖）。探针验证往返、无残留临时文件、版本回滚拒绝且旧记录保持可读、篡改后 load=null 且 store 拒绝、删除成功。Windows 无 POSIX 权限（ACL 策略属阶段 8）。
- `SiteHeartbeatClient`：站点心跳客户端原型。`heartbeat(now)` 通过 `Transport.fetch` 获取投影，校验 siteId、sourceSignature ≥32 字节且与 metadata 副本恒时一致，随后用 `ProjectionSignature.verify` 对平台投影做真实 HMAC-SHA-256 验签，再 load 现有缓存检查版本/有效期不倒退，最后原子 store；失败不覆盖缓存并保留 lastSuccessAt；`degrade(now)` 用现有缓存与 lastSuccessAt 评估 `OfflineDegradation`。探针验证首同步成功→ACTIVE、同版本成功、下一版本成功并更新 lastSuccess、版本回退 VERSION_ROLLBACK、离线 fetch 失败仍保留缓存、72h→READ_ONLY、30 天→LOCKED；后续真实签名探针验证正确签名 SUCCESS、篡改 payload → SIGNATURE_MISSING、错误密钥签名 → SIGNATURE_MISSING 且缓存版本未变。现已通过 `PlatformProjectionSource` 接入 HTTP（真实回环 API 下端到端验证）；TLS 与证书策略仍未接入。
- `ProjectionSignature`：阶段 6 投影 HMAC-SHA-256 签名/验签原语。规范化输入包含算法名、siteId、binding/subscription/tier 版本、fetched_at、valid_until、server_time 与 plaintext SHA-256；恒时比较；密钥 ≥32 字节（平台/站点边界对称 HMAC，密钥配置与轮换未实现）。已接入 `SiteHeartbeatClient`。
- 投影密钥派生（2026-12-17）：平台与站点都用 `ProjectionSignature.deriveProjectionKey(siteSecret)`（HMAC-SHA-256，密钥=站点密钥，输入=`BP-PROJECTION-KEY-V1|` + 算法名）。请求签名密钥与投影签名密钥因此分离，一个通过机器认证的请求签名不能当作投影签名使用；测试里用原始密钥验证投影必须失败，作为「派生确实发生了」的阳性对照。`deriveProjectionKey` 对短于 32 字节的密钥抛 `IllegalArgumentException`（不可配置的失败方向）；派生向量已钉在测试里，因为改动它会使所有站点已有缓存失效。
- 投影正文 v2（2026-12-17）：`SiteProjectionDocument` 的正文新增 `subscription.readOnlyUntil`（迁移 002 的列，
  契约增补 §13），`version` 1→2。站点侧仍把正文当不透明字节并按收到的原字节验签，因此不需要解析器改动；
  代价是缓存正文的 ETag 变化一次。`SiteSubscriptionCursor.Row` 同步读五列并复刻两条约束
  （`read_only` 必须有期限、期限不早于 `expires_at`），坏行按既有语义降为「无订阅」。
  **仍未做**：站点侧不解析正文，故只读期限目前不参与 `OfflineDegradation` 判定（它仍只看投影 `validUntil` 与
  最后成功时间），要让它参与就必须引入正文解析与相应的严格失败策略。
- `SiteRefreshResponse` + `JsonValues` + `PlatformProjectionSource`（2026-12-17）：站点侧消费 `POST /v1/site/refresh`。严格 JSON 读入（拒绝重复键、小数/指数、前导零、控制字符、非法 UTF-8、超深/超长），响应解析在缺字段或违反 `ProjectionCache.Metadata` 下限时**整体返回 null**，不产出半个投影；`notChanged` 与 `projection` 同时出现视为协议错误。`PlatformProjectionSource` 只发全量请求（不带游标/ETag）——它没有旧正文可比对，声称「未变化」却拿不到内容对它是无用的。
- **心跳回拨修复（2026-12-16，Java 17）：** 探针发现 `SiteHeartbeatClient.heartbeat(now)` 不校验 `now` 是否早于 `lastSuccessAt`：传入回拨 1 小时的时刻仍返回 `SUCCESS`，把 `lastSuccessAt` 往回写，随后 `degrade` 仍报 `ACTIVE`。现新增 `Step.CLOCK_ROLLBACK`，在任何网络/缓存动作之前拒绝，且 `lastSuccessAt` 不回退。复测：`CLOCK_ROLLBACK_STEP=CLOCK_ROLLBACK`、`MOVED_BACK=false`、`DEGRADE_AFTER_CLOCK=CLOCK_ROLLBACK`。同时确认 `validUntil` 回退被 `VERSION_ROLLBACK` 拒绝且缓存未覆盖、签名不匹配 → `SIGNATURE_MISSING`、transport 异常 → `FETCH_FAILED` 且保留 `lastSuccessAt`、`cache.load` 异常 → `STORE_FAILED`、`store` 返回 false → `VERSION_ROLLBACK/store_rejected`、无缓存未同步 → `CONSERVATIVE`、`isDue` 1 分钟 false / 5 分钟 true、16 字节密钥与零间隔被拒。
- **本轮探针（2026-12-16，Java 17）：** `OfflineDegradation.DEFAULT_POLICY`：30 秒前成功且投影有效 → ACTIVE；400 秒前 → GRACE；投影过期 → READ_ONLY；80 小时 → READ_ONLY；31 天 → LOCKED；从未同步/缓存损坏 → CONSERVATIVE；时钟回拨（now < persistedMaxNow）或 lastSuccessAt 在未来 → CLOCK_ROLLBACK；`grantsCommercialCapabilities` 仅 ACTIVE 为 true（GRACE 为 false）。策略校验：零心跳拒绝、lockAfter ≤ disconnectGrace 拒绝。`CardRedemptionService` 事务协调（阶段 5 切片顺带探针）：REDEEMED/REPLAYED → commit+close；UNAVAILABLE/IDEMPOTENCY_CONFLICT → rollback+close；repository 抛异常 → rollback+close 并原样重抛；commit 抛异常 → rollback+close 并重抛；非法输入（短 idem/坏 code/短 hash/NULL site）不进事务返回 UNAVAILABLE；requestHash 防御拷贝生效。`platform` 包编译 exit 0。**仍未接真实 HTTP/TLS 传输、单调时钟源与持久化层。**


## 本轮投影缓存与会话探针（2026-12-16，Java 17，未发现产品缺陷）

`ProjectionCache`（AES-256-GCM，96 位 nonce，AAD 绑定元数据）：加解密往返正确；**AAD 覆盖全部 8 个元数据字段**——siteId、bindingVersion、subscriptionVersion、tierRevision、fetchedAt、validUntil、serverTime、sourceSignature，任一被改动即解密失败返回 null；错误密钥、末字节翻转、nonce 翻转、截断、null blob、null expected 均返回 null；密钥长度必须恰为 32 字节且调用方密钥不被改动；同一输入两次密封产生不同 blob（nonce 新鲜）且都能解封；`Metadata` 校验拒绝 null siteId、binding/subscription < 1、tier < 0、空签名与超 128 字节签名，tier=0 允许，**签名字节数组做防御性拷贝**；`isRollback` 对三个版本号分别检测下降，null current 不视为回滚、null incoming 视为回滚，混合场景（binding 升但 subscription 降）正确判为回滚。

`ProjectionSignature`（HMAC-SHA-256）：32 字节签名、同输入确定；错密钥、错明文、错元数据、全零签名、31 字节签名、null 签名、31 字节密钥、null 密钥均验签失败；签名密钥 < 32 字节抛 `IllegalArgumentException`。

`ProjectionCacheFile`：`store` 后 `load` 能还原元数据全部字段与明文；错误密钥返回 null；**版本回滚被拒绝且旧缓存保持完整**（`ROLLBACK_STILL_OLD=true`），前向版本与相同版本均可写入；篡改末字节、破坏 magic、截断到 6 字节、超 128 KiB、文件缺失均返回 null 或判为回滚；`isRollback` 对 null 入参保守返回 true，文件缺失时返回 false（首次写入允许）；`delete` 幂等；null key/metadata/plaintext 均拒绝；**原子写入不残留 `.tmp` 文件**。

`SiteHeartbeatClient`：成功路径返回 `SUCCESS` 并推进 `lastSuccessAt`、写入缓存、`isDue` 1 分钟 false / 5 分钟 true、`degrade` 为 `ACTIVE`；transport 抛异常 → `FETCH_FAILED`（reason 为异常类名）且不推进 `lastSuccessAt`；transport 返回 null → `FETCH_FAILED/empty`；站点不匹配 → `SITE_MISMATCH`；空签名、8 字节短签名、与元数据签名字段不符、HMAC 本身无效四种情况均 → `SIGNATURE_MISSING`；版本回滚 → `VERSION_ROLLBACK/rollback` 且**缓存未被覆盖、`lastSuccessAt` 未推进**；`validUntil` 回退 → `VERSION_ROLLBACK/validity_rollback` 且缓存完整；`store` 返回 false → `VERSION_ROLLBACK/store_rejected`；时钟回拨 → `CLOCK_ROLLBACK/clock_rollback` 且 `lastSuccessAt` 不回退；构造校验拒绝 null 站点、31 字节密钥、零间隔、超 24 小时间隔，密钥被克隆；无缓存时 `degrade` 为 `CONSERVATIVE`。

**说明**：`store` 返回 false 时 `step` 复用 `VERSION_ROLLBACK` 但 `reason` 为 `store_rejected`，与真正的 `rollback`/`validity_rollback` 可区分，且 `store` 返回 false 本身即意味着 `ProjectionCacheFile.isRollback` 判定为回滚，语义一致。

## 已实现（截至 2026-12-17）

- **站点侧已签名 HTTP 客户端**：`com.blockpivot.site.PlatformClient` 负责请求签名与**响应验签**，
  验签失败抛 `ResponseRejected` 且调用方拿不到未校验字节；响应体硬上限 2,000,000 字节；非回环地址
  拒绝明文 http。端到端测试打在真实 `PlatformHttpApi` 上（见 `PlatformClientTest` 15 项，含
  「关验签则篡改体通过」的正负对照）。这是本阶段此前完全缺失的一环——契约要求站点
  「验证 HTTPS、响应签名/证书策略、版本单调性」，而仓库内曾无任何验签调用方。
- **投影签名**（`ProjectionSignature`，HMAC-SHA-256）、**防重放**（`HmacSignature` ±300 秒窗 +
  `HmacRequestVerifier` 原子 nonce 预占）、**版本不倒退**（`ProjectionCache.isRollback` +
  `SiteHeartbeatClient` 的 `VERSION_ROLLBACK`）、**原子替换加密缓存**（`ProjectionCache` AES-256-GCM +
  `ProjectionCacheFile` 同目录临时文件/fsync/原子重命名）、**离线降级**（`OfflineDegradation`）
  均已实现并有探针/测试覆盖。
- **心跳与间隔策略**：默认 5 分钟同步、投影 15 分钟有效、72 小时断连宽限、30 天锁定
  （`OfflineDegradation.DEFAULT_POLICY`），策略参数非法时构造即拒绝。

## 仍未完成

- 初次绑定 fail-closed 的端到端流程（绑定材料签发→配置→首请求→置 `active`）**服务层已实现**：
  `BindingLifecycle.create/activate/suspend/revoke` 加 `SiteBindingWriter` 写路径（见 `docs/phase-4-platform.md`），
  并已接上管理端点 `POST /v1/site/bindings:create|activate|suspend|revoke`（会话 + 角色 + version 乐观锁）。
  同时修掉了「待绑定记录在管理面不存在」的缺陷（威胁模型 F8），否则即便接上路由也读不到待激活的行。
  剩下的端到端缺口是「站点如何拿到 key_id 与密钥」：目前由部署者手工落到 daemon 配置，没有自动下发。
- **真实 HTTPS/TLS 验证**：`PlatformClient` 只在明文 http 回环上端到端跑通；它不增删 TLS，
  契约要求的「站点校验证书策略」没有代码。
- 密钥轮换与恢复演练。
- 站点/daemon 本地能力执行器白名单映射、降级行为（不杀 MC 进程）与审计接线。
- **站点机器协议端点（2026-12-17 补齐两个）**：`POST /v1/site/authorize` 与 `POST /v1/site/heartbeat`
  已在 `PlatformHttpApi` 实现并由真实回环端到端测试覆盖（`SiteMachineEndpointTest` 11 项）。二者以
  **站点 key 签名**认证（签名覆盖整个 body；body 内 `keyId` 必须等于已签名的头部 `X-BP-Key-Id`，否则
  400——防止截获的请求只改头部就被挪到别的绑定身份下重放），返回 `authorized`/`status`/`serverTime`/
  `bindingVersion`/`graceDays`，heartbeat 另返回 `lastSeenAt`；响应同样带 `X-BP-Response-Signature`，
  因此 `PlatformClient` 能验证它。**被停用的站点**现在能得到「已认证但未授权」的明确答复，而不是一个
  含义模糊的 401：为此 `JdbcBindingResolver.secretFor` 不再按 status 过滤密钥（授权判定仍fail-closed：
  `resolve()` 要求 active、机器端点查自己的目录、heartbeat 的 `UPDATE` 在 SQL 里带
  `status = 'active'`，故非活动密钥**不会推进 `last_seen_at`**——「见到过」与「被授权」保持是两个事实）。
- **接线已闭合（2026-12-17）**：`POST /v1/site/refresh` 已实现，平台侧返回签名投影，站点侧
  `PlatformProjectionSource` 实现 `SiteHeartbeatClient.Transport`，串起「签名请求 → 验响应签名 →
  解析 → 验投影签名 → 加密缓存」的整条路径（`SiteRefreshEndpointTest.heartbeatConsumerAcceptsTheRealTransportEndToEnd`
  走的是真实 API 与真实客户端，不是 Transport 桩）。`PlatformHttpApi.dispatch` 现在接受这三个机器 POST
  （authorize/heartbeat/refresh），其余方法仍 405。refresh 的取舍（不返回 304、用 200+`notChanged` 续期、
  游标下限、机器路径无 RBAC）记在阶段 4 文档。**仍未闭合**：真实 HTTPS/TLS 与证书策略、密钥轮换双 key
  窗口实战演练、初次绑定原子校验流程；`PlatformClient` 目前签 `http://` 回环，TLS 终止仍是部署文档项。
- **refresh 的阻塞点如何解开**：先前认为 refresh 必须产出 `Subscription` 记录，而该记录在
  `read_only` 状态要求 `readOnlyUntil` 非空、契约表又没有这一列，于是端点被判为「做不了」。实际上
  `ProjectionCache.Metadata` 需要的是**版本游标**（`bindingVersion`/`subscriptionVersion`/`tierRevision`）
  与签发/有效期，不是状态机对象：`subscriptionVersion` 由一条只取「认证密钥所绑定账号那一行」的查询
  得到（`subscriptions` JOIN `site_bindings` ON `(site_id, account_id)`，`UNIQUE(site_id, account_id)`
  保证至多一行，只读 `status`/`expires_at`/`grace_until`/`version` 四个已存在的列），明文投影里也只放这
  四列加 tier 目录，不承诺 read_only→locked 的时间边界（该边界仍不可表示，继续记为契约缺口）。投影签名
  密钥按 `ProjectionSignature.deriveProjectionKey(siteSecret)` 派生（HMAC-SHA256 + 域分隔标签），平台与
  站点共用同一派生函数，避免与请求签名密钥同用途复用。
