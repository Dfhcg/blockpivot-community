# 阶段 2：daemon 实现（进行中）

本阶段持续补齐 daemon 契约。当前代码为尚未经过 Java 21/Gradle 执行验证的实现切片，不能视为阶段验收完成，也不能直接部署公网。

## 当前切片

- Java 21 `HttpServer` 虚拟线程 executor、命名线程、关闭钩子；默认只绑定 loopback。可选 PKCS#12 keystore 原生 HTTPS listener，限制 TLS 1.2/1.3；非 loopback 必须启用 TLS。
- API key CSPRNG 生成、PBKDF2-HMAC-SHA256 verifier（210,000 次迭代）、恒定时间比对。运行配置要求 API key + 至少 128-bit 随机盐（hex）；key/verifier 当前在内存派生，生产需 secret manager 和轮换。
- 按来源地址固定窗口限流（120 次/分钟，有界地址表；地址表达到上限时拒绝未见来源），统一 JSON 错误/traceId、无请求正文/密钥日志。限流实现及并发一致性需运行测试确认。
- 实例注册仅存内存（可选元数据持久化）；目录要求真实路径在允许根目录内并拒绝路径段符号链接。进程用明确 argv 运行，不经过 shell；受控 stdin 单行输入、stdout/stderr 收集至每实例有界 ring buffer；单行字符缓冲上限 16 KiB，超长截断；停止调用 `Process.destroy()` 并有限等待，不调用 `destroyForcibly()`；超时保留/恢复运行态。仍需 OS 级文件句柄/权限隔离评审。
- 路径检查加固（新增）：`InstanceRegistry.create` 与 `ProcessController.start` 改为对 `toRealPath()` 后的真实路径调用 `containsSymlink(real)`，避免 Windows 8.3 短路径与 real path 长前缀不一致造成的误判越界/误放行。探针验证短路径与绝对路径创建均成功、根目录外路径被拒绝。
- `InstancePersistence`（新增）：实例元数据（id、name、工作目录、argv）以制表符分隔的百分号转义 UTF-8 记录写入同目录临时文件、fsync、ATOMIC_MOVE 原子替换，上限 4096 行/每行 8 KiB；加载 fail-closed（坏列、重复 id、路径越出根目录或过大/不可读文件 → 空快照 + intact=false）。仅存元数据，不存进程/控制台/状态。根目录在构造时转换为 real path（解决 Windows 8.3 短路径与长路径不一致），读写路径同样规范化。
- Java 17 可用性：`ProcessController` 通过反射尝试 `Executors.newVirtualThreadPerTaskExecutor()`，不可用时回退到 daemon cached thread pool；`ResourceSampler` 改用显式 `Thread` 命名线程（`bp-metrics-N`）。`DaemonMain` 的 HTTP 执行器/关闭钩子同样改为 `Thread.ofVirtual`/`Thread.ofPlatform` 反射回退（Java 21 虚拟线程优先，Java 17 回退命名 daemon 线程池）。这是为在 Java 17 上静态编译与运行探针，Java 21 正式构建仍待验证。
- 探针专用 Jackson 桩（临时目录，非生产依赖，探针后已删除）：为在无网络/无 Jackson jar 的机器上编译并运行 `daemon.http`，临时写了一个含极简 JSON 对象/数组解析器的 `com.fasterxml.jackson.*` 编译桩。**这仅用于本地探针，不代表真实 Jackson 行为；仓库中不存在该桩。**
- `RuntimeEvents`（新增，阶段 2/3 切点）：有界内存事件环（容量上限 100k），事件含 sequence/kind/instanceId/detail/at；detail 时长与 ISO 控制字符校验；`sinceSequence` 拉取式读取（慢消费者不阻塞生产者）；仅元数据、不含控制台内容。`InstanceRegistry` 新增三参构造器与 `record()`/`events()`，create/restore 发布 INSTANCE_CREATED/INSTANCE_RESTORED；`InstanceOperations` 经进程级 `Events.install` 发布 STARTED/STOPPED/STOP_FAILED。`DaemonMain` 安装 4096 容量事件流并接线 Registry。新增 `GET /api/v1/events?after=N`（返回 latestSequence 与事件数组，detail 经 JSON 转义，仅 GET）。**尚未实现真正的 WebSocket/SSE 推送与事件订阅鉴权；共享可变全局 `Events` 仅为原型接线。**
- 持久化接入（新增）：`InstanceRegistry(root, persistence)` 在构造时恢复快照（记录恢复为 STOPPED 初态、不自动启动进程，工作目录必须仍在根目录内且存在；任何损坏/越界/无效命令/非法名称 → 清空恢复并置 `restoreIntact=false`，fail-closed）；`create` 成功后把全部实例元数据原子写回，若持久化失败则回滚内存实例并关闭进程句柄后再抛错；`DaemonMain` 以 `<root 同级>/instances.tsv` 接线。`InstancePersistence.delete()` 与 `InstanceRegistry.clearPersistence()` 提供元数据文件删除。`ProcessController.command()` 暴露 argv 供元数据保存。恢复后未自动启动，运行状态不持久化。
- 实例列表/查询/创建、控制台分页读取/写入、启动/停止、JVM heap/thread 采样 REST 路由。危险写操作要求 daemon 本地 HMAC 审批证明，绑定 action、subject（实例/命令摘要或原始请求体 SHA-256）、approval ID 和签发时间；两分钟内有效、进程内单次使用。审批发行端使用单独 `BP_DAEMON_ADMIN_PROOF` 共享密钥原型认证。严格 JSON 拒绝重复字段、尾随 token，并限制深度/字符串/数字长度。
- 审批证明持久化（新增）：`ApprovalReplayStore` 将已消费审批 id 与过期 epoch 秒写入 TSV（上限 50k 行），load 对坏行/重复 id 置 `clean=false` 并按 fail-closed 忽略整份记录（verifier 构造时仅加载 clean 快照）；`AdminApprovalVerifier(secret,clock,maxAge,store)` 在消费成功后同步持久化，保存失败则从内存撤销该次消费并拒绝（fail-closed）。探针：首次消费 true、重启后新 verifier 重放 false、过期条目在下次保存时被清理、坏行/重复 id clean=false、isConsumed 对过期返回 false。`DaemonMain` 已接线 `<root 同级>/approval-replay.tsv`；本轮已用临时 Jackson 桩在 Java 17 下编译并真实启动 daemon 验证。
- TPS 采样器提供有界 API 注入槽，但尚未接入插件协议；当前只有 daemon JVM heap/thread metrics，不是主机 CPU/磁盘资源。实例查询时会将已退出子进程的状态同步为 STOPPED。
- 单测覆盖状态机、key 校验/随机盐、审批绑定/重放/过期/并发防重放、限流、缓冲、采样、路径约束、路由拒绝/请求绑定等（测试尚未执行）。
- 补充约束：请求守卫明确按 listener TLS 模式执行 loopback 限制；控制台分页上限 500；进程输出按行最多暂存 16 Ki 字符。
- 控制台分页修复（新增）：`ConsoleRingBuffer.after` 原先要求 `limit ≤ buffer 容量(2000)`，与路由默认 `limit=100`/上限 500 的语义不一致（经 HTTP 探针发现：空 console GET 返回 400）。现改为只要求 `limit ≥ 1 且 ≤ 500`；并给 `ConsoleRingBuffer` 增加可注入 `Clock`、`size()`、`isEmpty()`。真实 HTTP 探针：console POST（含 `password=hunter2`）→ 202 且 GET 返回 `password=[redacted]`；`limit=9999` → 400；`instance=not-a-uuid` → 400；空 console（`limit=100`）→ 200 `{"lines":[]}`。
- 进程停止升级（新增）：`ProcessController.stopGracefully` 原先在 `destroy()` 超时后直接返回失败，子进程可能继续存活。现超时后追加一次 `destroyForcibly()` 并再等待（上限 `min(timeout,5)+1` 秒），仍失败才返回 false。同时 `ProcessController` 构造器把 `allowedRoot` 归一化为 real path（此前仅 `normalize()`，在 Windows 短路径/符号链接根目录下会与 `start()` 的 `toRealPath()` 前缀比较不一致而误判“outside allowed root”）。Java 17 探针：短命进程 `stopGracefully` 成功；长命 `ping -n 60` 进程 `destroy` 后 `isRunning=false`；未启动进程停止返回 true；`timeout=0` 被拒。**未验证真正忽略终止信号的子进程，也未做跨平台验证。**
- 生命周期事件补全（新增）：`InstanceOperations.refresh` 在发现进程自行退出并把状态从 RUNNING 落到 STOPPED 时，此前不发任何事件，事件流只有 CREATED/STARTED。现补发 `INSTANCE_STOPPED`（detail=`process-exited`）。Java 17 探针：`echo hello` 实例创建/启动/自行退出后事件序列为 `INSTANCE_CREATED, INSTANCE_STARTED, INSTANCE_STOPPED`；双击启动被拒；对已停止实例 stop 为 no-op；`timeout=0` 被拒；console 捕获到 `hello` 输出。
- 持久化加载校验（新增）：`InstancePersistence.load` 此前允许 `command` 列为空的记录（`command=[]`），而 `save` 明确拒绝空命令，导致手工/损坏文件可构造出无法启动的实例。现 load 对空命令或超过 32 项返回 `bad_command` 且 `intact=false`。Java 17 探针：名称/命令含逗号、空格、`%`、中文往返一致；路径越界（含同前缀兄弟目录）在 save 与 load 两侧均拒绝；重复 id、坏列、坏 UUID、坏转义、超长行、目录代替文件均 fail-closed；缺失文件 intact=true 空快照；失败 save 不留 `.tmp` 残留。
- 新增 `WebSocketTickets`（CSPRNG 一次性 60 秒 WS ticket、实例绑定、容量上限、单次消费）及测试；WS 服务端握手/推送尚未实现。控制台每行入库前经 `OutputRedactor` 对常见凭据模式脱敏（模式匹配，非完整 DLP）。

## 关键未完成项/安全限制

**尚未实现：** 生产 RBAC/管理员确认签名或二次认证、WS 服务端事件推送、插件握手和 TPS 采集、OS CPU/内存/磁盘指标、命令策略审查、事件审计、API key 双 key 轮换、完整协议错误 schema、并发与故障集成测试、部署验收。（实例元数据持久化、控制台输出脱敏、跨重启审批防重放、事件拉取流与强制停止升级已在原型中实现并有 Java 17 探针。）

审批 proof 的 `action`/`subject` 绑定已做长度与换行/回车校验，避免 payload 边界注入。审批证明由 daemon HMAC secret 校验，可阻止 API key 持有者自行伪造/重放；已有可选 `ApprovalReplayStore` 跨重启防重放并在 `DaemonMain` 接线 `<root 同级>/approval-replay.tsv`（Java 17 下已编译并做过持久化重放探针），但仍没有独立管理员登录、审批签发端或审批人身份绑定，因此仍**不是完整生产审批/RBAC**。实例创建允许指定命令，必须仅由可信管理端操作；不要向不可信站点暴露。停止先调用 Java `Process.destroy()` 发送平台默认终止请求，超时后追加一次 `destroyForcibly()`（见上）；是否优雅退出仍由被管理程序决定。进程输出已做常见凭据模式脱敏（`OutputRedactor`），但**不是完整 DLP**，仍可能漏掉未匹配格式的秘密。TLS keystore 密码当前来自环境变量；部署时应通过安全的 secret manager 注入。HTTPS 已用自签 keystore 做过 loopback 握手探针，但未经真实 CA/生产客户端验证。

## 环境与验证

目标 Java 21、Gradle 8.x；本机仅检测到 Java 17，未发现 Gradle 或 `gradlew`，网络探测通往 Adoptium/Gradle/Maven Central 全部超时，因此没有可报告的成功构建/测试证据。详见 [`verification-log.md`](verification-log.md)：Java 17 下 `bridge` 与 `security` 包编译通过，`core` 仅因 Java 21 线程 API 报错，`http` 仅因缺 Jackson classpath 与 Java 21 API 报错。配置在 `build.gradle` 中使用 JUnit 5.11.4（Maven Central）。安装 JDK 21 与官方 Gradle 后应先运行 `gradle wrapper --gradle-version 8.10.2`，审阅生成文件，再运行 `./gradlew test`。

近期代码增量包括：进程输出无换行时的行缓冲上限、根目录下符号链接路径拒绝、审批 UUID 并发单次消费保护、API key 候选长度限制、请求守卫的 loopback/TLS 模式绑定及路由边界测试。均未执行编译或测试，属于未经验证的实现变更。

## 审批证明接口（原型）

路由 `POST /api/v1/admin/approvals` 同样要求 daemon API key，并额外要求 `BP_DAEMON_ADMIN_PROOF`（Base64URL 编码的至少 32-byte 随机共享 secret）。请求 `{ "action":"instance.stop", "subjectId":"<64-char lowercase sha256 hex>", "adminProof":"<共享 secret>" }`，响应一次性 `approvalId` 和短期 HMAC proof；后续危险操作通过 `X-BP-Approval-Id`、`X-BP-Approval-Proof` 提交。create subject 是原始 JSON body SHA-256；start/stop subject 是 `SHA-256(action + LF + instanceId)`；console.input subject 是 `SHA-256(instanceId + LF + line)`。此原型共享 secret 不是独立管理员身份或多用户审批系统，不能用于公网生产。

## 本地启动样例

```powershell
$env:BP_DAEMON_API_KEY = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_')
$env:BP_DAEMON_API_KEY_SALT_HEX = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(16))
$env:BP_DAEMON_BIND = '127.0.0.1'
$env:BP_DAEMON_PORT = '8787'
$env:BP_DAEMON_ROOT = './instances'
$env:BP_DAEMON_APPROVAL_SECRET_HEX = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:BP_DAEMON_ADMIN_PROOF = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)).TrimEnd('=').Replace('+','-').Replace('/','_')
$env:BP_DAEMON_TLS_ENABLED = 'false'
./gradlew test
./gradlew run
```

可选 TLS 变量：`BP_DAEMON_TLS_ENABLED=true`、`BP_DAEMON_TLS_KEYSTORE=<PKCS#12 path>`、`BP_DAEMON_TLS_KEYSTORE_PASSWORD=<secret>`。不要把实际密码写入仓库或 shell history。仅当完成 TLS/RBAC/审计与安全评估后，才配置非 loopback bind。

```bash
curl -H "X-BP-Daemon-Key: $BP_DAEMON_API_KEY" http://127.0.0.1:8787/api/v1/health
curl -H "X-BP-Daemon-Key: $BP_DAEMON_API_KEY" http://127.0.0.1:8787/api/v1/instances
curl -H "X-BP-Daemon-Key: $BP_DAEMON_API_KEY" http://127.0.0.1:8787/api/v1/metrics
# 先计算请求体 SHA-256，调用审批发行端取得短期 proof，再在 create 请求中携带两个审批头。
# 不要把 admin proof 放入日志；示例需根据运行端安全地算哈希与保存响应字段。
$body = '{"name":"test","directory":"./instances/test","command":"java -jar server.jar nogui"}'
$bytes = [Text.Encoding]::UTF8.GetBytes($body)
$subject = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes)).ToLowerInvariant()
$approval = @{ action='instance.create'; subjectId=$subject; adminProof=$env:BP_DAEMON_ADMIN_PROOF } | ConvertTo-Json -Compress
curl -X POST -H "X-BP-Daemon-Key: $env:BP_DAEMON_API_KEY" -H 'Content-Type: application/json' --data $approval http://127.0.0.1:8787/api/v1/admin/approvals
# 将审批响应字段安全解析到 $approvalId / $proof，再提交与审批时逐字节一致的 $body
curl -X POST -H "X-BP-Daemon-Key: $env:BP_DAEMON_API_KEY" -H "X-BP-Approval-Id: <approvalId>" `
  -H "X-BP-Approval-Proof: <proof>" -H 'Content-Type: application/json' --data $body `
  http://127.0.0.1:8787/api/v1/instances/create
```

启停、控制台路由示例见契约文档；它们同样只适用于本机原型，管理员确认 header 不可视为生产审批。

## 本轮探针结果（2026-12-16，Java 17，无构建）

`InstanceStateMachine`：STOPPED→STARTING→RUNNING→STOPPING→STOPPED 全周期正确；STARTING→STOPPED（进程启动失败）与 STOPPING→RUNNING（停机中止）两条恢复边可用；非法转换（STOPPED→RUNNING/STOPPING、RUNNING→STARTING/RUNNING、自转换）均抛 `IllegalStateException`；null 目标抛 `IllegalArgumentException`；`recover` 在期望值不匹配时返回 false，非法恢复边抛 `IllegalArgumentException`。并发 64 线程 × 20 轮竞争 STARTING，每轮恰好 1 个成功、63 个拒绝，最终状态恒为 STARTING。

`AddressRateLimiter`：顺序 3 次允许、第 4 次拒绝并累加拒绝计数；窗口到期后重置；null 地址拒绝；maxRequests 0、零窗口拒绝，纳秒级窗口可接受。并发 300 线程 / limit 50 × 8 轮，每轮 `ALLOWED=50`、`REJECTED=250`，无击穿。

`WebSocketTickets`：签发 43 字符 URL-safe 票据；绑定实例不符返回 null 且票据**不被消耗**（仍可被正确实例使用）；首次消费成功、重放失败；TTL 边界精确（60s 到期拒绝，59.999999999s 仍有效）；null token / null 实例 / 超长 token 返回 null；null 实例签发抛 `NullPointerException`；200 次签发无重复。

`ApprovalReplayStore`：缺失文件返回空且 clean；保存会丢弃已过期条目；`isConsumed` 对有效/过期/未知/null 判断正确；畸形行、重复 id、负过期、三列行、目录占位均置 clean=false；超过 50000 条保存抛 `IllegalArgumentException`；null 条目与 null id 被跳过；空行容忍；`delete` 幂等。

`AdminApprovalVerifier`：正常审批通过、重放拒绝；动作/对象/审批 id 任一不符即拒绝且**票据仍可正常使用**（失败不消耗）；篡改、null、超长、无分隔符、坏时间戳均拒绝；超过 maxAge 拒绝；动作名超 64、对象超 128、含 `\n`/`\r`、null id 在签发时抛 `IllegalArgumentException`；短密钥与零有效期拒绝。并发 64 线程 × 8 轮消费同一票据，每轮恰好 1 个成功。

### 本轮修复的两个 O(n²) 缺陷

**1. `AdminApprovalVerifier` 每次审批全表清理**：`verifyAndConsume` 原先每次都在 `used` 上执行 `entrySet().removeIf(...)`，单次 O(n)、累计 O(n²)。探针实测 20000 次审批耗时 **18.7 秒**，且在 2 万条目下每次校验耗时 **5ms**（实测 20 次 98ms）。改为按 clock 秒**最多清理一次**后，填充降至 **1.3 秒**，满载校验降至 **0~5ms**。

**2. `ApprovalReplayStore` 每次审批重写整个文件**：原先 `verifyAndConsume` 每成功一次就 `save()` 全量重写，写入总量随条目数平方增长（300 条约 682ms，按趋势 5100 条需约 100 秒）。新增 `append()` 单条追加：每行 `id<TAB>expiry`，在内存中缓存行数（`knownLines`）避免每次重新数行，父目录只创建一次；仅当行数达到 `COMPACT_LINES=5000` 时才做一次压缩重写（顺带丢弃过期与重复 id）。实测 5100 次追加 **6.3 秒**（约 1.24ms/次，已是 Windows 单次文件追加的系统调用成本），压缩后文件仍 clean、最新条目保留、过期条目被清除。

以上均为本地 Java 17 探针，**未运行 Gradle/JUnit、未启动真实 daemon、未做真实 HTTP/WebSocket 传输**。

### 控制台脱敏缺陷修复（2026-12-16）

`OutputRedactor` 原先对 **JSON 格式的控制台日志完全失效**。原因是所有规则的值部分都写成 `([^\s,;"]+)`，遇到 `{"password":"hunter2"}` 时值从 `"` 开始、首字符即被排除，匹配失败——**整行原样保留**。实测 10 种 JSON 形式（`password`/`token`/`apiKey`/`secret`/`card`/`cardCode`/`Authorization`/`X-BP-Daemon-Key`/`X-BP-Approval-Proof`/`pwd`）全部泄漏。JSON 是控制台日志的常见输出格式，等于密钥、密码、卡密会被直接写入持久化控制台缓冲区。

修复内容：
1. 值部分改为 `("(?:[^"\\]|\\.)*"|'[^']*'|[^\s,;"']+)`——**优先匹配 JSON 引号字符串**，其次单引号，最后才是裸值。
2. 前缀捕获组增加可选前导引号 `\"?`，使 `{"key":"secret"}` 变成 `{"key":"[redacted]"}` 而不是 `{"key":[redacted]}`，**保持 JSON 结构合法**。
3. 短通用词（`password`/`passwd`/`pwd`/`token`/`secret`/`api_key`/`card`/`cardcode`）加 `(?<![A-Za-z0-9])` 左边界，消除误伤：修复前 `postcard=abc`、`discard=3`、`cardboard=box` 都被改写，修复后不再误伤；`tokenizer`、`secretary` 同理。`X-BP-Daemon-Key`、`X-BP-Approval-Proof`、`Authorization` 因名称无歧义，保持不限边界的宽松匹配。

复测：10 种 JSON 形式全部脱敏且引号结构完整；`password : hunter2`（空格冒号）、嵌套 JSON、大写 `PASSWORD`、查询串 `/login?password=…` 均脱敏；多行与制表符分隔的既有行为不变；`discard`/`postcard`/`cardboard`/`tokenizer`/`secretary` 不再被误伤；`password=`（空值）与 `password\tabc` 保持不脱敏（前者无值可脱，后者非 `:`/`=` 分隔）。**已知限制**：`["password","hunter2"]` 这类数组形式仍不脱敏——它没有键值分隔符，无法与普通文本区分；生产环境不应把凭证以数组形式写入控制台。

`ApiKeyAuthenticator` 与 `ConsoleRingBuffer` 本轮探针结果：密钥生成 43 字符 URL-safe；正确密钥通过、错误/大小写不同/null/空/超 512 字符拒绝；盐被克隆（调用方后续修改不影响）；短盐、空密钥、超长密钥、null 密钥在构造时拒绝；`createStored` 产生 32 位盐十六进制与 64 位验证值十六进制，`fromStoredVerifier` 往返验证通过、错误密钥拒绝、同密钥两次生成盐不同；`fromEnvironmentKey` 正常，非法十六进制拒绝。`ConsoleRingBuffer`：环形覆盖与顺序正确（容量 3 时保留最后 3 条）、序列号单调、`after` 过滤与 limit 生效、负序列/零 limit/超 500 limit/非法 stream/零容量/过小 maxLineBytes/null clock 均拒绝；多字节字符按 UTF-8 字节截断（20 个「中」在 32 字节上限下截为 10 个字符 = 30 字节）、控制字符替换为 `U+FFFD` 但保留制表符、null 输入归空串、**缓冲区内部会调用脱敏器**、时间戳来自注入的 clock。

**以上仍为本地 Java 17 探针，未运行 Gradle/JUnit、未启动真实 daemon。**

### 实例注册表与持久化缺陷修复（2026-12-16）

`InstancePersistence` 往返正确：ASCII 与 Unicode 名称（含空格与制表符）、多参数命令、`%`/`/`/`:`/`\`/逗号等需转义字符、**含换行符的名称**均能原样还原且不破坏行结构（换行被转义为 `%0A`，仍是单行）。

**修复（未转义非 ASCII 字节被静默篡改）**：`decode` 原先把每个 UTF-16 字符直接强转为单字节 `(byte)c`。当文件被手工编辑或损坏、含有未转义的原始非 ASCII 字符时，「名字」（U+540D U+5B57）会被解码成 **U+000D（回车）+ U+0057（'W'）**——既篡改了数据，又凭空**制造出控制字符**，而 `load()` 仍返回 `intact=true`，与“损坏即失败关闭”的声明矛盾。由于 `encode` 从不输出 0x7F 以上的原始字节，现在遇到即抛异常并归为 `bad_escape`。修复后：原始中文与 Latin-1 字节文件均 `intact=false`；`InstanceRegistry` 恢复层随之拒绝该快照（`restoreIntact=false`、恢复 0 个实例），形成两道独立防线。

同时把失败原因从**异常类名**改为**稳定错误码**：`bad_id`、`bad_escape`、`bad_path`、`bad_columns`、`duplicate_id`、`path_outside_root`、`bad_command`、`line_too_long`、`not_regular`、`too_large`、`too_many_lines`。原先 `UUID.fromString` 或 `decode` 抛出的 `IllegalArgumentException` 会让 `error()` 返回 `"IllegalArgumentException"`，运维无法区分是 id 坏了还是转义坏了。

`InstanceRegistry`：创建、按 id 查询、快照、关闭后拒绝创建均正确；空名/超 80 字符名/空命令/根目录外路径拒绝；**相对工作目录正确解析到根目录之下**；带持久化时重启可恢复实例，恢复后状态为 `STOPPED`（不恢复运行态，符合“只持久化 id/名称/工作目录/命令”的设计）；损坏快照时 `restoreIntact=false` 且不恢复任何实例。

`ResourceSampler`：容量上限生效（容量 3 时快照不超过 3 条）、采样非空、TPS 与堆内存字段有效；`reportTps` 拒绝 NaN、负数、超 1000、正无穷；容量 0 与间隔 0 在构造时拒绝。

**仍未做**：真实磁盘故障注入（只读卷、磁盘满）、跨平台路径语义验证。

### 进程控制缺陷修复（2026-12-16，真实子进程）

`ProcessController` 使用真实子进程（`cmd /c`）验证：stdout/stderr 分别泵入控制台缓冲区且流标记正确；进程退出后追加 `[process exited code=0]` 标记并清除运行状态；重复启动抛 `IllegalStateException`；优雅停止生效（含强制终止升级），空闲时停止幂等返回 true；`writeConsole` 对存活进程成功、对已停止进程返回 false；命令行校验拒绝空命令、超 4096 字符参数、空参数、null 参数、含 NUL 字符参数、超 32 个参数；工作目录在根外时拒绝启动。

**修复（启动失败泄漏子进程）**：`start()` 原先**先启动子进程、再提交输出泵任务**。当控制器已 `close()`（执行器已关闭）时，`ProcessBuilder.start()` 已成功创建子进程，随后 `submit()` 抛 `RejectedExecutionException`，于是留下一个**没有任何线程读取其 stdout/stderr 的活子进程**——管道缓冲区填满后子进程永久阻塞，且无任何组件持有它。实测确认：失败启动后 `isRunning()=true`、子进程数 +1。修复：启动前先检查执行器是否已关闭并抛清晰的 `IllegalStateException`；启动后若提交仍失败，则清除引用、`destroyForcibly()` 并在 2 秒内等待退出，再把原异常抛出。修复后失败启动 `isRunning()=false`、子进程数增量 **0**。

`RuntimeEvents`：容量 3 时保留最后 3 条、序列号单调递增、`sinceSequence` 严格大于语义正确（`sinceSequence(3)` 返回 2 条）；容量 0 与超 100000 拒绝；超 200 字符 detail、含控制字符 detail、null kind、null instanceId 均拒绝；2000 次并发发布后容量仍为 100、最新序列号 2000、可见序列单调。

**HTTP 请求守卫与 API Key 认证探针（2026-12-16，Java 17）：**

`DaemonRequestGuard.check`（用最小 `HttpExchange` 桩驱动）：TLS 监听器 + TLS 已启用 → `ALLOW`；TLS 监听器但交换标记未加密 → `TLS_REQUIRED`；明文监听器下**双向 loopback** 才放行（`ALLOW`），远端地址非 loopback 或本端地址非 loopback 均 → `TLS_REQUIRED`；错误/缺失/空 API key → `AUTH_DENIED`；限流阈值 2 时第 3 次 → `RATE_LIMITED`。

**校验顺序已验证**：非 loopback 明文请求即使携带**错误** key 也返回 `TLS_REQUIRED` 而非 `AUTH_DENIED`；限流耗尽后携带错误 key 返回 `RATE_LIMITED`。即 TLS → 限流 → 认证的次序正确，PBKDF2（210k 次迭代）不会被未加密或已超限的请求消耗。

`ApiKeyAuthenticator`：`generateKey()` 产出 43 字符；正确 key 通过，错误/null/空/超 512 字符均拒绝；`createStored` 产出 32 字符盐 hex 与 64 字符 verifier hex，`fromStoredVerifier` 能还原并通过原 key、拒绝其他 key；同盐不同 key 的 verifier 互不通过；盐短于 16 字节、空 key、超 512 字符 key、畸形 verifier hex 均拒绝；构造时盐做防御性拷贝。

**仍未做**：真实 Minecraft 服务器进程驱动、进程组/子进程树终止、Windows Job Object 级别的孤儿回收。
