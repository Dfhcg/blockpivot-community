# 阶段 9：发布候选与验收准备（未达发布状态）

当前项目**不具备发布候选资格**：阶段 2–8 均未完成验收，无 Java 21/Gradle 构建与测试证据，所有 JDBC/SQL 未连接真实 PostgreSQL，UI 仅静态起始壳，阶段 6 无 HTTP/TLS，阶段 8 无真实部署演练。本阶段只整理了后续打包/验收所需的清单与事实核对，不构成发布。

## 构建与产物

- 构建配置：`build.gradle`（Java toolchain 21、`options.release=21`、Jackson Databind 2.18.2、JUnit Jupiter 5.11.4），`settings.gradle` 根项目名 `blockpivot`；**无 Gradle Wrapper**。
- 声明依赖：`com.fasterxml.jackson.core:jackson-databind:2.18.2`（及其传递 core/annotations）和测试用 `org.junit.jupiter:junit-jupiter:5.11.4`。未解析 artifact/POM，未核对传递许可证，未生成 SBOM。详见 `THIRD_PARTY_NOTICES.md`。
- 当前无发布归档、无 `application` 发行物、无容器镜像、无系统服务单元文件。Stage 2–6 的源码为多模块/多入口原型（`DaemonMain`、`PlatformHttpApi`、协议类），尚未拆分为独立 Gradle 子项目。
- 未来发布步骤（待有构建环境后执行）：Gradle Wrapper 固定版本 → `./gradlew clean test` → 集成测试（真实 PostgreSQL、真实 HTTP/TLS）→ 构建可运行发行物 → 生成 SBOM 与 license bundle → 签名与校验和 → 安装脚本 + systemd/Caddy 模板 → 发布说明与回滚说明。

## 发布前必须满足（未满足）

1. 阶段 2/3：JDK 21 全量构建与 JUnit 测试；真实 HTTP/TLS 集成；daemon 实例持久化；bridge 凭据认证；至少一个官方 Paper/目标加载器适配器验证。
2. 阶段 4/5：PostgreSQL migrations 执行与 schema 版本；真实数据库事务/并发/唯一约束/行锁验证；账户登录（含契约要求的 bcrypt 或经评审替代）；完整商业流程（发卡批次、兑换、订单支付入账、退款、卡密作废）。
3. 阶段 6：站点连接器 HTTP/TLS 传输、平台签名验签与密钥轮换、缓存轮换与恢复演练、daemon 能力执行器白名单映射。
4. 阶段 7：Vue 3 + TS 管理 UI 实际实现与 XSS/CSRF/可访问性测试。
5. 阶段 8：Caddy 配置验证、TLS 握手测试、备份/恢复演练、秘密管理与威胁模型复核。
6. 阶段 9：全量 CI 绿灯、SBOM/许可证核对、安装/升级/回滚说明、发布签名。

## 已知阻塞事实

- 本机仅 Java 17.0.20.1，无 Gradle/Wrapper/Node/Caddy，网络不可达；遵照用户“不构建”指令未安装或运行构建工具。
- 平台原型使用 JDK `HttpServer` 与静态内存存储片段，缺少完整启动编排与配置加载。
- 测试源码已写但未执行；所有“探针”仅为临时目录中的手写 Java main 程序，非可重复测试套件。
- 会话中曾泄露 GitHub PAT（已提醒撤销）；仓库文本基础扫描未发现常见明文 token 模式，但不代表历史或未识别格式安全。

## 验收证据状态

| 领域 | 状态 | 证据 |
|---|---|---|
| Java 21 构建 | 未验证 | 无 Gradle/JDK 21 |
| JUnit 测试 | 未运行 | 无依赖/环境 |
| PostgreSQL migrations | 未执行 | 无数据库 |
| 真实 HTTP 平台边界 | 部分回环探针 | `docs/verification-log.md` 手写探针 |
| 真实 HTTP/TLS daemon | 未验证 | 无 TLS 握手测试 |
| 站点连接器加密缓存 | 仅内存/文件探针 | `docs/verification-log.md` |
| UI | 仅静态审查 | `docs/phase-7-ui.md` |
| 部署与恢复 | 仅文档草案 | `deploy/README.md` |
| SBOM/许可证 | 仅登记草稿 | `THIRD_PARTY_NOTICES.md` |

## 发布阻断结论

在任何构建与集成验证完成之前，**不发布、不宣称完成**。
