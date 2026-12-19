# 阶段 10 契约：QQ 生态（绑定 / 登录插件 / 内置机器人 / 多用户）

> 状态：**规格契约，未实现**。

## 1. QQ 账号 ↔ 玩家绑定（玩家侧，进服前拦截）

- 服主可对**每个实例**单独开关「进服前 QQ 绑定拦截」，**默认关闭**。
- 关闭：玩家正常进服，不展示引导页，不校验绑定。
- 开启：未绑定玩家在进服阶段被拦截，展示**游戏内引导页**（GUI / 书页 / 记分板 / 标题消息），不进入主世界。
- 引导页由服主在面板配置：群号、机器人触发词、绑定指令格式、提示文案，支持多语言。
- 绑定流程：
  1. 玩家在 QQ 群 @ 机器人发绑定指令；
  2. 机器人回传**一次性绑定码**（5 分钟有效，签名 + 时间戳 + nonce）；
  3. 玩家在游戏内拦截页输入绑定码，登录插件校验通过后放行；
  4. 写入 QQ号 ↔ 实例ID ↔ 玩家名/UUID 映射。
- 已绑定玩家**直接放行**；换绑走「群内申请 → 游戏内确认」两步；同一游戏 ID 已被其他 QQ 占用时**拒绝**。
- 绑定成员**退出目标 QQ 群时自动解除绑定**。
- 档位：免费版完整开放且不设绑定数量上限、不衰减；专业版 / 商业版可设「一个 QQ 最多绑定玩家数」。
- 绑定关系变更**全量审计**：操作人 QQ、实例、玩家名、时间、结果。

## 2. 内置登录插件与密码找回

- 插件**内置在面板**，一键启用，玩家无需装 jar；支持注册、密码登录、改密、登出。
- 找回：QQ 邮箱验证码 / 邮箱绑定验证码；投递失败**自动回滚**，不出现「密码已改但收不到」。
- 支持每 IP 注册数限制、同 IP 自动登录开关、多语言、登录成功后动作。
- 数据库 SQLite 或 MySQL；多子服可由登录服统一认证。
- 免费版**同样开放，不做功能裁剪**。

## 3. 内置 QQ 机器人（面板侧）

### 3.1 接入与鉴权

- AppID / AppSecret → POST `https://api.bot.qq.com/app/getAppAccessToken` 换 `access_token`（7200s，过期前 60s 窗口内新旧均有效）。
- 调用 API 统一地址 `https://api.bot.qq.com`，Header `Authorization: QQBot {ACCESS_TOKEN}`。
- **HTTP 200 不代表成功**，按响应体 `err_code` 判断。

### 3.2 连接方式

- WebSocket / WebHook 二选一，管理端可切换，**立即生效**。
- WebHook：需 HTTPS，端口限 80/443/8080/8443，自实现签名认证；配置时平台发 `op=13` 验证请求，回传 `plain_token` 与 `signature`。
- 回调验签：Bot Secret + **Ed25519** 校验 `X-Signature-Ed25519`、`X-Signature-Timestamp` 与请求体。
- WebSocket：取网关地址 → OpCode 10 Hello（heartbeat_interval 45000）→ OpCode 2 Identify（`QQBot {AccessToken}`，intents `GROUP_AND_C2C_EVENT (1<<25)`，按 shard 分片）。

### 3.3 事件订阅

- `GROUP_AT_MESSAGE_CREATE`（群内 @，content 已去除 @ 前缀）用于绑定指令。
- 全量群消息需另开 `GROUP_MESSAGE_CREATE` 并在平台开启「接收所有消息」。
- 身份字段：`author.id` / `member_openid` / `group_openid` 均为 OpenID，绑定以 **OpenID 为主键**，不假设能拿到 QQ 号。
- 群角色 `member_role`：`member` / `admin` / `owner`；管理指令只放行 admin / owner。

### 3.4 幂等与指令

- 按 `msg_id + msg_seq` 去重；回复带 `msg_id` 与 `msg_seq`，相同组合重复发送会失败。
- 指令处理：@机器人 + 触发词 → 校验群号白名单与发送者群角色 → 生成一次性绑定码（5 分钟）→ 群内或私聊回传。
- 与游戏侧通过**内部 API** 共享绑定码校验与映射，**不直接操作服务器文件**。

### 3.5 其他能力与边界

- 复用通道：进服/退服/死亡/成就通知、查在线人数与 TPS、白名单申请查询、管理员远程指令。
- 远程指令按 admins 白名单鉴权、限流、**截断输出**；群消息转发游戏前转义 **MiniMessage**。
- 凭证由主账户填入，**加密存储、不回显、不写日志**，副账户不可查看修改，变更全量审计。
- 服务限制：未认证机器人只能加创建者是群主/管理员的群；个人认证进群上限 2000；企业认证可公开。

### 3.6 新增端点

`/api/bot/config`、`/api/bot/status`、`/api/bot/group`、`/api/bot/send`、`/api/bot/log`。

## 4. 多用户与权限（面板侧）

### 4.1 免费版（2 席，粗粒度）

- 主账户：全部权限（创建/删除副账户、全局设置、档位配额、实例增删、模组内存、FRP、备份、绑定开关、机器人凭证、审计、续费支付）。
- 副账户：仅日常运维——查看被授权实例、开关机/重启、查看控制台、查看备份列表、查看绑定列表。
- 副账户禁止：创建/删除用户、改档位配额、改内存、改 FRP、删模组、区块回档、批量删除、恢复备份、强制解绑、改绑定数量上限、改机器人凭证、充值退款、导出审计。
- 副账户只看被分配实例，看不到其他实例、余额、账单。
- 副账户全量审计，主账户可查看；副账户看不到自己日志之外的审计。
- 副账户停用立即失效并强制下线；删除不删历史审计。

### 4.2 专业版 / 商业版

- 专业版：10 席，「角色 + 实例」两级，可按实例分配，无功能点级细分。
- 商业版：席位不限，**功能点级权限标识**（`files.read`、`files.write`、`mods.toggle`、`memory.update`、`frp.config`、`backup.create`、`bind.toggle` 等），前端按权限显示入口。

### 4.3 通用规则

- 高危操作（删模组、改内存、区块回档、批量删除、强制解绑、恢复备份）：**任何非主账户执行都需主账户二次确认**。
- 每用户独立凭证，禁止共用；主账户可强制重置副账户密码，副账户只能改自己。
- 主账户可开启 MFA、会话超时、IP 白名单；副账户会话超时由主账户设定，不可自行放宽。
- 临时访问：一次性授权链接，5 分钟有效、用后即失效，权限等同副账户。

### 4.4 新增端点

`/api/user/list`、`/api/user/create`、`/api/user/update`、`/api/user/delete`、`/api/user/log`。

## 5. 通用安全与审计

- 前端只传文件 ID；realpath 校验；符号链接逐级解析拒绝越界；统一 SafePath。
- 全量审计：操作人、来源 IP、文件 ID、操作类型、时间、结果。
- 配额执行位置：见 `phase-10-tiers-permissions.md` 第 4 节。
- 断连降级：见 `phase-10-tiers-permissions.md` 第 5 节。

## 6. 新增端点汇总

- 文件/区块：`/api/files/list`、`/api/files/read`、`/api/files/write`、`/api/chunks/scan`、`/api/chunks/repair`
- 模组/内存/FRP：`/api/mods/toggle`、`/api/memory/update`、`/api/frp/config`
- 备份：`/api/backup/create`、`/api/backup/list`、`/api/backup/restore`、`/api/backup/config`、`/api/backup/delete`
- 绑定：`/api/bind/start`、`/api/bind/confirm`、`/api/bind/list`、`/api/bind/unbind`、`/api/bind/toggle`
- 机器人：`/api/bot/*`（见 3.6）
- 用户：`/api/user/*`（见 4.4）
- **统一请求格式**：签名 + 时间戳 + nonce 防重放。
- **统一响应格式**：任务 ID + 状态 + 进度。
