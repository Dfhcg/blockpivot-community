# BlockPivot 站点（纯 PHP + MySQL）

面板官网：介绍页、注册/登录、档位购买、卡密兑换、订单查询。**原创实现**，无框架、无 composer 依赖。

## 环境要求

- PHP 8.2+（扩展：pdo_mysql、openssl）
- MySQL 8.0+
- Web 服务器指向 `www/` 为文档根（Nginx/Apache/Caddy 均可）

## 部署步骤

1. 建库（只需要建空库，表结构下一步自动创建）：

   ```sql
   CREATE DATABASE blockpivot CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   ```

2. 创建站点数据库账号（只授予 blockpivot 库权限），通过环境变量注入：

   ```bash
   export BP_DB_HOST=127.0.0.1
   export BP_DB_NAME=blockpivot
   export BP_DB_USER=blockpivot
   export BP_DB_PASS='在此填入强密码，不要提交到代码库'
   ```

3. **一键建表**：浏览器打开 `http://你的域名/install.php`，点击"开始建表"。
   脚本执行 `sql/schema.sql`（全部为 `IF NOT EXISTS`，幂等可重跑），完成后点击
   "写入 install.lock"锁定安装页。锁定后任何再执行都会被拒绝。
   > 安全提示：安装完成后建议删除 `install.php` 与 `install.lock`。
   > 也可手动导入：`mysql -u root -p blockpivot < www/sql/schema.sql`

5. 将 `www/` 配置为站点根目录。`config.php`、`lib/`、`sql/`、`tools/` 不应被直接访问
   （`tools/` 仅 CLI 使用；建议 Nginx 规则拒绝 `tools/`、`sql/` 目录）。

6. 生成卡密（服务器 CLI，或在管理后台页面上操作）：

   ```bash
   php www/tools/gen_cards.php pro 10
   ```

5. 创建第一个管理员（MySQL CLI）：

   ```sql
   -- 先用注册页创建普通账户，再提升为 admin：
   UPDATE users SET role = 'admin' WHERE username = '你的用户名';
   ```

## 管理后台（/admin/，仅 admin 角色可见）

- **卡密管理**：按档位批量生成（1-100 个/批）、按批次筛选、停用未用卡密；明文仅生成时显示一次。
- **订单管理**：搜索订单、对线下收款的待支付订单人工补单（幂等，重复提交不会重复发货）。
- **用户管理**：搜索用户、停用/启用、解除登录锁定；不能操作管理员账户（含自己）。
- **审计日志**：注册/登录/锁定/兑换/购买/后台操作全量记录，支持按操作人、动作、对象搜索。

## 功能与安全约定

- 密码：`password_hash`（bcrypt），登录失败 5 次锁定 15 分钟；支持邮箱验证码找回（10 分钟有效、一次性、投递失败回滚）。
- 密码找回：打开 `/forgot_password.php`。默认用系统 `mail()` 发信，生产环境建议在
  `lib/password_reset.php` 中实现 `Mailer` 接口接入 SMTP。
- 会话：HttpOnly + SameSite=Lax（HTTPS 下 Secure），空闲 30 分钟超时。
- CSRF：所有 POST 表单带 token 校验。
- 卡密：数据库只存 SHA-256 哈希，明文仅生成时显示一次；兑换走行锁 + 事务防重放。
- 订单：`order_mark_paid()` 在事务内改状态并发放档位，幂等（重复回调不重复发货）。
- 审计：注册/登录/兑换/购买写 `audit_log`。
- 支付：当前为模拟支付（原型标注）。接入真实支付时，在回调处理器调用
  `order_mark_paid($orderNo, $tradeNo, $method)` 即可，业务逻辑不变。

## 与 Java 平台的关系

本站点只负责门户与商业化（账户、档位、订单、卡密），与 Java 平台侧的
授权校验共享同一数据库（`entitlements` 表）；Java 侧按 `docs/phase-10-tiers-permissions.md`
的档位契约读取该表执行配额。
