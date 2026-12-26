# BlockPivot Docker 部署

两个镜像：

| 镜像 | 内容 | 端口 |
|---|---|---|
| `blockpivot-daemon` | Java 守护进程（JRE 21 运行时，非 root 用户） | 8443 |
| `blockpivot-site` | PHP 店面（php-fpm）+ nginx 双阶段 | 8080→80 |

MySQL 8.4 由 compose 提供，首次启动自动导入 `www/sql/schema.sql`。

## 一键启动

```bash
cd docker
cp .env.example .env        # 填入强密码与密钥
docker compose up -d --build
```

启动后：

- 店面：`http://localhost:8080`（`install.php` 已被 nginx 拦截，走 schema 自动导入，无需再装）
- daemon：`http://localhost:8443/api/v1/health`（需 `X-BP-Daemon-Key` 头）

## 密钥与密码（全部来自 .env，不进镜像、不进仓库）

| 变量 | 用途 |
|---|---|
| `BP_DB_PASS` / `BP_DB_ROOT_PASS` | MySQL |
| `BP_DAEMON_API_KEY` | daemon API key（Base64URL） |
| `BP_DAEMON_API_KEY_SALT_HEX` | key 派生盐（32 位 hex） |
| `BP_DAEMON_ADMIN_PROOF` | 管理员操作证明（Base64URL） |
| `BP_DAEMON_APPROVAL_SECRET_HEX` | 审批令牌 HMAC 密钥（64 位 hex） |

生成方式：

```bash
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='   # Base64URL 类
openssl rand -hex 16                                  # 盐
openssl rand -hex 32                                  # HMAC 密钥
```

## 安全设计

- daemon 容器以 `bp` 系统用户（uid 10001）运行，无 shell、无家目录
- `config.php` 权限 640，属主 www-data；`/lib/`、`/sql/`、`/tools/`、`/config.php`、`/install.php` 均被 nginx 拒绝
- daemon 的实例目录挂载在 `daemon-data` 卷，容器重建不丢实例
- Jackson 依赖在构建期按 SHA256 固定校验，防供应链投毒
- 两个服务均 `restart: unless-stopped`

## 构建说明

- `Dockerfile.daemon`：三阶段。`build` 用 Gradle（需外网，走阿里云镜像）；`build-offline` 用 javac + SHA256 校验过的 Jackson 三 jar（内网可用）；`runtime` 只带 classes + 依赖 jar
- `Dockerfile.site`：双阶段。php 目标装 `pdo_mysql` + `opcache`；nginx 目标只带配置与静态文件
