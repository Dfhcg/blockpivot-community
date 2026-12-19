# 阶段 8 验证工具

本目录存放阶段 8（部署与运维）中**可在当前受限环境真实执行**的验证工具。两个工具都是单文件 Java，无第三方依赖，用 Java 17 编译运行。

> **范围声明**：这些工具验证的是*判定逻辑*，不是数据库或网络行为。本仓库从未连接真实 PostgreSQL、从未执行 Caddy 配置校验、从未做 TLS 握手或真实备份恢复演练。

## `SecretScan.java` — 仓库明文凭据扫描

递归扫描仓库文本文件，按 10 条规则匹配凭据形态：GitHub token/PAT、AWS access key、Slack token、Google API key、Stripe key、私钥块、JWT、带密码的数据库 URL、以及 `password=…` 一类赋值。

命中值在输出中被掩码（保留前 3 字符与总长度），因此扫描结果本身不会把凭据写进日志或终端。

```powershell
javac -encoding UTF-8 -d $env:TEMP\bp-sec tools\SecretScan.java
java -cp $env:TEMP\bp-sec SecretScan .
```

退出码 0 表示无命中，1 表示需人工复核。

### 关键教训：阴性结果必须先证明扫描器有效

首次运行返回 `FINDINGS=0 RESULT=CLEAN`。但“没找到”可能意味着“扫描器坏了”。构造阳性对照（`ghp_…`、`AKIA…`、`sk_live_…`、带密码的连接串、私钥 PEM）后，发现 **`.pem` 文件被整体跳过**——扩展名白名单只含 `java/md/html/js/json/gradle/sql` 等，而私钥文件恰恰是最该被扫描的对象。

补充 `pem/key/crt/cer/p12/pfx/jks/env/ini/cfg` 后，阳性对照 8 项全部检出，再扫全仓库 148 个文件、0 跳过、0 命中，这个阴性结果才有意义。

**通用原则**：任何“未发现问题”的结论，若没有配套的阳性对照，都不能作为证据。

## `RestoreVerify.java` — 恢复后完整性校验

对应 `deploy/README.md` 备份恢复草案的第 4 步（“恢复后验证完整性”）。此前该步骤只有文字描述、无任何可执行实现。六项检查：

1. **行数基线比对**：`accounts`/`card_codes`/`card_redemptions`/`subscriptions`/`audit_events`/`site_grants` 六表。低于基线判为数据丢失，**高于基线也判为异常**——说明备份可能来自不同时点，不应静默采信。
2. **兑换记录悬挂引用**：`card_redemptions` 指向不存在的 `card_codes`，说明恢复不完整或导入时未启用外键。
3. **订阅悬挂引用**：`subscriptions` 指向不存在的 `accounts`。
4. **审计时间线连续性**：用 `LAG(occurred_at)` 检测时间倒序。倒序说明恢复合并了两条时间线，或导入乱序。
5. **撤销授权复活**：`revoked_at` 位于未来属于撤销状态异常。**这是恢复最危险的后果**——静默重新授予了已被撤销的访问权。
6. **卡密与兑换记录一致性**：已标记兑换却无兑换行、或有兑换行却未标记兑换，说明两表来自不同时点。

```powershell
javac -encoding UTF-8 -d $env:TEMP\bp-rv tools\RestoreVerify.java
java -cp $env:TEMP\bp-rv RestoreVerify   # 需由调用方提供 Connection
```

输出格式：

```
VERDICT=PASS
COUNTS accounts=10 cards=50 redemptions=30 subscriptions=12 audit_events=900 grants=7
FAILURE <中文原因>
NOTE <提示>
```

### 验证状态

`tools/RestoreVerify.java` 的判定逻辑已用**假 JDBC 驱动**（动态代理按 SQL 子串返回脚本化计数）验证 33 项：健康库通过、六表逐一丢行均被检出且指出表名、行数异常增长被检出、六类结构缺陷各自独立检出、多重缺陷全部报告而非只报第一个、空库给出“确认是全新部署”提示、渲染格式与 `baselineFrom` 辅助方法正确。

**这些都不构成真实 PostgreSQL 验证**。假驱动不解析 SQL、不执行查询、不受事务或约束影响，因此下列问题完全未被覆盖：SQL 语法是否正确、`LAG` 窗口函数在目标版本的行为、`now()` 时区语义、外键约束是否真实存在、大表上的查询性能、以及并发写入下的一致性。

## 未实现

- Caddy 配置语法校验（需 Caddy 可执行文件）
- TLS 握手与证书链验证（需真实证书与网络）
- 真实 `pg_dump`/`pg_restore` 演练（需 PostgreSQL 客户端与实例）
- 秘密管理器注入验证
- 防火墙规则验证
