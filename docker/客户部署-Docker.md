# BlockPivot 管理面板 — Docker 部署（客户版）

给客户服务器装了 Docker 的情况。全程 3 条命令。要求：Docker 20.10+、Docker Compose v2。

---

## 一、准备

### 1. 安装 Docker（已装可跳过）

**Ubuntu / Debian：**
```bash
curl -fsSL https://get.docker.com | bash
systemctl enable --now docker
```

**CentOS / Rocky：**
```bash
curl -fsSL https://get.docker.com | bash
systemctl enable --now docker
```

验证：`docker compose version` 有输出即可。

### 2. 拿到部署包

把 `blockpivot-docker-1.0.0.zip` 上传到服务器，解压：

```bash
unzip blockpivot-docker-1.0.0.zip -d /opt/blockpivot
cd /opt/blockpivot
```

目录里应有 `compose.yaml`、`.env.example`、`Dockerfile.daemon`、`Dockerfile.site`、`nginx-site.conf`、`schema.sql`、`www/`、`src/`。

---

## 二、生成配置

### 1. 复制环境变量模板

```bash
cp .env.example .env
```

### 2. 生成随机密钥（把输出填进 .env）

```bash
echo "BP_DAEMON_API_KEY=$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')"
echo "BP_DAEMON_API_KEY_SALT_HEX=$(openssl rand -hex 16)"
echo "BP_DAEMON_ADMIN_PROOF=$(openssl rand -base64 32 | tr '+/' '-_' | tr -d '=')"
echo "BP_DAEMON_APPROVAL_SECRET_HEX=$(openssl rand -hex 32)"
```

### 3. 编辑 .env

```bash
nano .env
```

**必须填：**
```ini
BP_DB_PASS=数据库用户密码（自己定一个强密码）
BP_DB_ROOT_PASS=数据库root密码（自己定一个强密码）
BP_DAEMON_API_KEY=上面生成的第一个
BP_DAEMON_API_KEY_SALT_HEX=第二个
BP_DAEMON_ADMIN_PROOF=第三个
BP_DAEMON_APPROVAL_SECRET_HEX=第四个
```

**可选（发件邮箱，填了能给客户注册邮箱发验证码）：**
```ini
BP_MAIL_HOST=smtp.qq.com
BP_MAIL_PORT=465
BP_MAIL_USER=你的发件邮箱@qq.com
BP_MAIL_PASS=邮箱授权码（不是登录密码）
```

> 不填 SMTP 也能用，验证码会只投递到站内邮箱（登录后右上角「邮箱」查看）。

---

## 三、启动

```bash
docker compose up -d --build
```

首次会构建镜像（拉取 php / nginx / mysql / eclipse-temurin 基础镜像），需要几分钟。

查看状态：

```bash
docker compose ps
```

四个服务都 `running`（db 为 `healthy`）即正常。

---

## 四、访问与建管理员

1. 浏览器打开 `http://服务器IP:8080`（端口在 .env 的 `BP_SITE_PORT`）
2. 注册一个账号
3. 进数据库把该账号设为管理员：

```bash
docker compose exec db mysql -uroot -p"你的BP_DB_ROOT_PASS" blockpivot \
  -e "UPDATE users SET role='admin' WHERE username='你注册的用户名';"
```

4. 退出重新登录 → 出现「后台」入口 → 进入 `/admin/`

数据库表由 MySQL 初始化脚本自动创建（首次启动时导入 `schema.sql`），**不需要手动装表**。

---

## 五、日常运维

```bash
# 查看日志
docker compose logs -f daemon
docker compose logs -f nginx

# 停止 / 启动
docker compose stop
docker compose start

# 升级到新版本（先把新版文件覆盖过来）
docker compose up -d --build

# 备份数据库
docker compose exec db mysqldump -uroot -p"你的BP_DB_ROOT_PASS" blockpivot > backup-$(date +%F).sql

# 备份 MC 实例数据（命名卷 instances）
docker run --rm -v blockpivot_instances:/data -v $(pwd):/backup alpine \
  tar czf /backup/instances-$(date +%F).tar.gz -C /data .
```

---

## 六、上公网 / HTTPS（可选）

Docker 版站点监听 `8080`。要对外提供域名 + HTTPS，在**宿主机**再跑一层反向代理（宝塔/nginx/caddy 均可），把域名转发到 `127.0.0.1:8080`。

nginx 示例（宿主机 `/etc/nginx/conf.d/blockpivot.conf`）：
```nginx
server {
    listen 80;
    server_name panel.example.com;
    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
    }
}
```
然后 `certbot --nginx -d panel.example.com` 签证书。

---

## 常见问题

| 现象 | 处理 |
|---|---|
| `docker compose up` 报缺少变量 | .env 里必填项没填（尤其 4 个 daemon 密钥） |
| 站点打开 502 | php 容器没起来：`docker compose logs php` |
| 数据库连接失败 | 等 db 变 `healthy` 再访问；或核对 BP_DB_PASS |
| 端口被占用 | 改 .env 的 `BP_SITE_PORT` / `BP_DAEMON_PORT` |
| 镜像构建失败（拉不到基础镜像） | 服务器配国内镜像加速器后重试 |
| 忘记管理员 | 用上面第 4 步的 SQL 把任意账号设为 admin |

---

## 交付物清单

- [ ] `blockpivot-docker-1.0.0.zip`（compose + 源码 + 站点）
- [ ] 本文档
- [ ] 服务器：装好 Docker 与 Compose
- [ ] 域名（可选）
