# BlockPivot 测试策略（不构建模式下的验收基线）

用户已确认本机**不构建**（无 JDK 21 / Gradle / 依赖网络）。因此本项目当前只做：
1. Java 17 可行的局部 `javac` 编译检查（`bridge`、`daemon.security` 通过；`core`/`http` 仅 Java 21 API 或 Jackson 缺失）；
2. 手工走查与代码审查；
3. 文档化下一阶段在有构建环境时必须执行的验证清单。

## 阶段 2 daemon 必须验证项

- [ ] `ApiKeyAuthenticator`：正确 key 通过、错误 key 拒绝、最大长度拒绝、盐不足 16 字节拒绝。
- [ ] `AddressRateLimiter`：固定窗口限额、拒绝计数、并发限额、地址表上限拒绝。
- [ ] `AdminApprovalVerifier`：绑定 action/subject/id/time、±30s 未来窗口、2 分钟过期、并发单次消费、容量上限。
- [ ] `DaemonRequestGuard`：TLS 模式一致性、loopback 限制、限流先于认证、key 认证。
- [ ] `Router`：严格 JSON（重复键/尾随 token/深度）、路径编码拒绝、审批 subject 算法（create/ console/ start-stop）、409 映射。
- [ ] `ConsoleRingBuffer` + `OutputRedactor`：字节上限、控制字符清理、常见凭据脱敏、序号过滤。
- [ ] `InstanceRegistry` / `ProcessController`：根目录 real-path、symbolic link 拒绝、argv 无 shell、16Ki 行截断、受控 stdin。
- [ ] `WebSocketTickets`：60 秒 TTL、实例绑定、单次消费、容量上限。
- [ ] 真实 HTTP/TLS 集成测试（当前 `RouterTest` 为 FakeExchange，不覆盖网络层）。

## 阶段 3 Bridge 必须验证项

- [ ] `HelloRequest`/`HelloResponse`：schema major、能力白名单、32 项上限、版本字符集。
- [ ] `BridgeHandshakeService`：admin 能力交集、capability digest 校验、counter 单调防重放、过期/未来时间、容量清理。
- [ ] `BridgeFrameCodec`：4-byte 长度前缀、EOF、截断、超限拒绝。
- [ ] `OfflinePlayerdataQuery`：section 白名单、拒绝任意路径；结果不暴露原始 NBT。
- [ ] `SkillRegistry`：SKILL_REGISTER 授权、skill 权限子集、高风险 skill 审批有效期、异常映射失败、审计 ID 递增。
- [ ] `CapabilityGuard`：未授权返回 `CAPABILITY_UNAVAILABLE`。
- [ ] daemon bridge endpoint 凭据认证（hello 不是认证）、session 与来源绑定、WSS/TLS。

## 阶段 4–9 验收基线（尚未实现）

- 阶段 4：平台后端（PostgreSQL）、签名/防重放、RBAC/审计、DB migration。
- 阶段 5：卡密格式/熵/索引、兑换幂等与事务回滚、订阅到期状态机。
- 阶段 6：站点连接器、投影、AES-GCM 缓存、离线宽限与恢复。
- 阶段 7：Vue 3 + TypeScript 原创 UI。
- 阶段 8：部署、Caddy/TLS、备份恢复、威胁模型。
- 阶段 9：打包、SBOM、许可证登记、升级/回滚说明。

## 首次实际执行测试套件（2026-12-16）

此前全部 39 个测试文件**从未被编译或执行过**。本轮用一个最小 JUnit 兼容层（`Assertions`/`@Test`/`@TempDir` 三个类型，非官方 JUnit）与反射运行器实际执行了它们。

### 结果

| 阶段 | 类数 | 测试数 | 通过 | 失败 |
|---|---|---|---|---|
| 首次编译 | 35（4 个因 Java 21 API 排除） | — | — | 编译失败 |
| 修复测试缺陷后 | 39 | 74 | 73 | 1 |
| 替换 JSON 桩后 | 39 | 74 | **74** | **0** |

首次运行中唯一失败是 `RouterTest.approvalBindsExactRequestAndCannotReplay`：当时的 Jackson 替代桩 `readTree` 返回 `null`，路由在解析阶段即 400，走不到审批逻辑。**该缺口已在本轮消除**：桩被替换为一个真正实现严格 JSON 解析的原创解析器（非 Jackson），支持对象/数组/字符串/数字/布尔/null、转义与 `\u` 解码，并强制三条 `Router` 依赖的约束——重复键拒绝、尾随 token 拒绝、嵌套深度与字符串长度上限。

### 对 JSON 桩本身的反向验证（防止"桩太宽松导致假通过"）

替换后 74/74 全绿，但"全绿"本身不是证据——一个什么都接受的桩同样能让测试通过。因此做了两层验证：

1. **桩的单元验证（34 项全部通过）**：正确解析 `RouterTest` 实际发送的请求体（含 Windows 反斜杠转义）、`size()` 为 3、字段值正确；拒绝重复键（含重复同值）、尾随 token、前导垃圾、未闭合对象/字符串、缺冒号、尾逗号、未加引号键、单引号、裸词、**未转义控制字符**；嵌套 40 层被拒而 10 层接受；8193 字符字符串被拒而 8192 接受；整数、负数、布尔、`null` 与缺失字段的 `hasNonNull` 区分、数组长度、`\u4e2d` 解码、转义引号均正确。
2. **路由层的正负对照（9 项全部通过）**：同一个 `Router`，格式正确且审批正确的请求体返回 **201**；截断 JSON、两个 JSON 文档、重复键、字段数不符、非文本字段、多余字段、尾随垃圾、空对象各自返回 **400**。**正向 201 是关键**——它证明 400 不是"无差别拒绝"，而是精确的解析拒绝。

`RouterTest` 的两个断言因此获得了真实语义：审批绑定到精确请求体、同一审批不可重放、绑定到不同请求体的伪造审批被拒。

### 发现并修复的真实缺陷

1. **`SubscriptionStateMachine` 的 `EXPIRE`/`GRACE_EXPIRE` 守卫方向完全反了。** 原代码用 `effectiveState(current,now)!=State.ACTIVE` 作守卫，导致：
   - 订阅**仍在有效期内**（`now < expiresAt`）时 `effectiveState` 返回 ACTIVE，`EXPIRE` 被接受，付费用户被提前降级为 GRACE，且 `expiresAt` 被改写成当前时刻——**已付费用被抹掉**；
   - 订阅**真正到期后** `effectiveState` 已返回 GRACE，守卫反而拒绝，`EXPIRE` 永远无法在它唯一该生效的场景触发。

   修复为检查**记录状态 + 时钟**（`current.state==ACTIVE && now >= expiresAt`），并保留原 `expiresAt`。`GRACE_EXPIRE` 同理。这是本轮最重要的产品缺陷。

2. **`NonceStoreTest` 从未编译通过。** 它调用 `store.consume(String,String,long)`，而 `NonceStore` 只有 `consumeNonce`；且传 64 字符十六进制串，而该方法要求 base64url 编码的 16 字节。已改为正确方法名与合法 nonce，并新增 `rejectsMalformedNonces` 覆盖十六进制串、15/17 字节、带 padding、非法 keyId 四类拒绝。

3. **`CardRedemptionServiceTest` 从未编译通过**（`redeem` 声明 `throws Exception`，三个测试方法缺 `throws`）；修复后又暴露两个逻辑缺陷：构造了 `denying` 仓储却从未使用（断言仍驱动接受方），以及用 `"bad-code"` 触发拒绝——该输入在 `CardCode.normalize` 就抛异常，根本到不了 `begin()`，rollback 分支永远不执行。

4. **`SkillRegistryTest` 的断言因错误原因通过**：`OfflinePlayerdataQuery` 要求 id 匹配 `[0-9a-fA-F-]{1,64}`，测试传 `"r"`/`"p"`，`assertThrows` 命中的是 id 校验而非它声称验证的 section 校验。

5. **`ProcessControllerTest` 依赖 `python`**，本机 `python` 是 Microsoft Store 占位符，打印安装提示后立即退出。改用当前 JDK 自身作为被测子进程。

### 探针自身的假阳性（重要教训）

验证 `ProcessController` 输出边界时，我连续三轮得到 `PASS`，直到打印实际捕获内容才发现：子进程从未真正运行，捕获到的两行是 `Picked up JAVA_TOOL_OPTIONS` 与 `Error: Could not find or load main class`。原因是 `JAVA_TOOL_OPTIONS` 被继承，`-Dbp.gen=...` 被当作主类名。

**若未打印实际内容，我会带着三个假阳性报告“验证成功”。** 修正后真实结果：1,000,000 字节无换行输出被截断为 1 行 1000 字符，边界行为正确。

### 环境与工具限制

- 4 个测试用 `Thread.ofVirtual()`（Java 21 API），本机 JDK 17 无法编译。已替换为平台线程——**互斥逻辑相同，但虚拟线程的载体调度与争用特性未被覆盖**。
- JSON 桩已替换为真正解析的原创实现（见上），不再是限制。但它仍**不是 Jackson**：不实现数据绑定到 POJO、不实现流式 API、不校验数字长度上限、不区分数值精度（超出 `long` 的字面量退化为文本节点）。生产环境的行为以真实 Jackson 为准。
- 兼容层无生命周期钩子、无参数解析、无扩展，`@TempDir` 仅支持 `Path` 字段。
- 测试用 `FakeExchange` 而非真实 HTTP，**网络层、TLS、连接管理完全未覆盖**。
- 这些结果**不是** `./gradlew test` 的输出，不能作为 Gradle/JUnit 验收证据。

## 禁止事项

- 未执行测试不得写成通过；未验证阶段不得标为完成。
- 不复制/改编第三方源码，不仿制第三方 UI/资产/文案/独特交互。
- 不接入真实支付；支付仅为占位适配器。
