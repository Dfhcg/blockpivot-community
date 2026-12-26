# BlockPivot Linux 部署指南

两套服务：**PHP 站点**（管理面板/官网）与 **Java daemon**（实例管理守护进程）。
下面以 Ubuntu 22.04 / Debian 12 为主，附 CentOS/RHEL 差异。全部命令用 root 或 sudo。

---

## 一、系统准备

```bash
# Ubuntu / Debian
apt update && apt upgrade -y
apt install -y nginx php8.2-fpm php8.2-mysql php8.2-mbstring php8.2-openssl unzip curl certbot python3-certbot-nginx

# CentOS / RHEL / Rocky
dnf install -y nginx php-fpm php-mysqlnd php-mbstring php-openssl unzip curl certbot python3-certbot-nginx
```

确认 PHP 版本 ≥ 8.2：

```bash
php -v
```

---

## 二、部署 PHP 站点（管理面板）

### 1. 上传文件

把站点包解压到 `/var/www/blockpivot`：

```bash
mkdir -p /var/www/blockpivot
unzip blockpivot-site-0.1.0.zip -d /tmp/bp-site
cp -r /tmp/bp-site/www/* /var/www/blockpivot/
```

或从仓库直接拉：

```bash
git clone <你的仓库地址> /opt/blockpivot
cp -r /opt/blockpivot/www/* /var/www/blockpivot/
```

### 2. 目录权限

```bash
chown -R www-data:www-data /var/www/blockpivot
find /var/www/blockpivot -type d -exec chmod 755 {} \;
find /var/www/blockpivot -type f -exec chmod 644 {} \;
# www 目录需可写（安装时写 config.secrets.php 与 install.lock）
chmod 755 /var/www/blockpivot
```

> CentOS 上是 `nginx` 用户：`chown -R nginx:nginx /var/www/blockpivot`

### 3. 建数据库（面板/命令行预建）

**站点不能自己 CREATE DATABASE**，先建库（若用的云面板，直接在面板建）：

```bash
mysql -u root -p
```

```sql
CREATE DATABASE blockpivot CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER 'blockpivot'@'localhost' IDENTIFIED BY '换成强密码';
GRANT ALL PRIVILEGES ON blockpivot.* TO 'blockpivot'@'localhost';
FLUSH PRIVILEGES;
```

### 4. nginx 站点配置

创建 `/etc/nginx/sites-available/blockpivot`（CentOS 用 `/etc/nginx/conf.d/blockpivot.conf`）：

```nginx
server {
    listen 80;
    server_name blockpivot.cc www.blockpivot.cc;   # 换成你的域名

    root /var/www/blockpivot;
    index index.php index.html;

    client_max_body_size 10m;

    # 拒绝访问内部目录与密钥文件
    location ^~ /lib/       { deny all; }
    location ^~ /sql/       { deny all; }
    location ^~ /tools/     { deny all; }
    location ~ /\.          { deny all; }
    location = /config.php          { deny all; }
    location = /config.secrets.php  { deny all; }
    location = /install.php { deny all; }   # 安装完成后启用这条（见下文）

    location / {
        try_files $uri $uri/ /index.php?$query_string;
    }

    location ~ \.php$ {
        include snippets/fastcgi-php.conf;          # CentOS: include /etc/nginx/fastcgi_params;
        fastcgi_pass unix:/run/php/php8.2-fpm.sock; # CentOS: fastcgi_pass unix:/run/php-fpm/www.sock;
        fastcgi_param SCRIPT_FILENAME $document_root$fastcgi_script_name;
    }
}
```

启用并重载：

```bash
ln -s /etc/nginx/sites-available/blockpivot /etc/nginx/sites-enabled/
nginx -t && systemctl reload nginx
```

> **安装阶段**要先能访问 install.php，所以先**注释掉** `location = /install.php { deny all; }` 那一行，装完再恢复。

### 5. 运行安装向导

浏览器打开 `https://你的域名/install.php`，填：
- 数据库：主机 `127.0.0.1`、库名、用户名、密码（第 3 步建的）
- 发件邮箱：SMTP（可选，填了可给客户注册邮箱发验证码；QQ/163 需用「授权码」）

点「测试并安装」→ 全部通过后点「写入 install.lock」。

### 6. 验证与加固

```bash
# 打开 /check.php 应全绿
```

装完务必：

```bash
# 恢复 nginx 对 install.php 的拦截，并删除安装文件
# 1) 取消 /etc/nginx/.../blockpivot 里 location = /install.php 的注释
nginx -t && systemctl reload nginx
# 2) 删除安装相关文件
rm -f /var/www/blockpivot/install.php /var/www/blockpivot/install.lock /var/www/blockpivot/check.php
```

### 7. HTTPS

```bash
certbot --nginx -d blockpivot.cc -d www.blockpivot.cc
# 自动改 nginx 配置并续期；测试续期：
certbot renew --dry-run
```

---

## 三、部署 Java daemon（实例守护进程）

daemon 用 JDK/JRE 21 运行；若用发布包内自带的 jlink 运行时则无需另装 JRE。

### 1. 建系统用户与目录

```bash
useradd --system --home /opt/blockpivot-daemon --shell /usr/sbin/nologin bp
mkdir -p /opt/blockpivot-daemon /data/blockpivot/instances
unzip blockpivot-daemon-0.1.0-win64.zip -d /tmp/bp-daemon
# 包内含 runtime/(jlink) + lib/(jar) + start-daemon.sh
cp -r /tmp/bp-daemon/blockpivot-daemon/* /opt/blockpivot-daemon/
chown -R bp:bp /opt/blockpivot-daemon /data/blockpivot
chmod +x /opt/blockpivot-daemon/start-daemon.sh
```

> 若包里的 runtime 是 Windows 版，Linux 上改用系统 JRE：
> `apt install -y openjdk-21-jre-headless`，启动命令把 `runtime/bin/java` 换成 `java`。

### 2. 生成密钥（全部走环境变量，不写文件）

```bash
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='   # BP_DAEMON_API_KEY
openssl rand -hex 16                                  # BP_DAEMON_API_KEY_SALT_HEX
openssl rand -base64 32 | tr '+/' '-_' | tr -d '='   # BP_DAEMON_ADMIN_PROOF
openssl rand -hex 32                                  # BP_DAEMON_APPROVAL_SECRET_HEX
```

### 3. systemd 服务

创建 `/etc/systemd/system/blockpivot-daemon.service`：

```ini
[Unit]
Description=BlockPivot Daemon
After=network.target

[Service]
Type=simple
User=bp
Group=bp
WorkingDirectory=/opt/blockpivot-daemon
Environment=BP_DAEMON_BIND=127.0.0.1
Environment=BP_DAEMON_PORT=8443
Environment=BP_DAEMON_ROOT=/data/blockpivot/instances
Environment=BP_DAEMON_API_KEY=把上面生成的填进来
Environment=BP_DAEMON_API_KEY_SALT_HEX=填进来
Environment=BP_DAEMON_ADMIN_PROOF=填进来
Environment=BP_DAEMON_APPROVAL_SECRET_HEX=填进来
ExecStart=/opt/blockpivot-daemon/start-daemon.sh
Restart=on-failure
RestartSec=3

# 安全加固
NoNewPrivileges=true
PrivateTmp=true
ProtectSystem=strict
ReadWritePaths=/data/blockpivot

[Install]
WantedBy=multi-user.target
```

启动：

```bash
systemctl daemon-reload
systemctl enable --now blockpivot-daemon
systemctl status blockpivot-daemon
```

### 4. 验证

```bash
curl -H "X-BP-Daemon-Key: <你的API_KEY>" http://127.0.0.1:8443/api/v1/health
# 期望：{"status":"ok","protocol":"bp.daemon/1"}
```

daemon 默认只监听 `127.0.0.1`，由本机 nginx 反代（可选）：

```nginx
location /daemon/ {
    proxy_pass http://127.0.0.1:8443/;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
}
```

---

## 四、日常运维

```bash
# 日志
journalctl -u blockpivot-daemon -f          # daemon
tail -f /var/log/nginx/error.log            # 站点

# 升级站点（保留 config.secrets.php）
cd /var/www/blockpivot && git pull
chown -R www-data:www-data /var/www/blockpivot

# 备份数据库
mysqldump -u root -p blockpivot > /backup/blockpivot-$(date +%F).sql

# 备份实例目录
tar czf /backup/instances-$(date +%F).tar.gz -C /data/blockpivot instances
```

---

## 五、上线前检查清单

- [ ] `config.secrets.php` 存在且权限 640，属主 www-data
- [ ] `install.php` / `install.lock` / `check.php` 已删除，nginx 拦截 `install.php`
- [ ] `check.php` 曾显示全绿（数据库连接、扩展齐全）
- [ ] HTTPS 已启用，HTTP 自动跳转
- [ ] `/lib/`、`/sql/`、`/tools/`、`/config.php` 访问返回 403
- [ ] daemon 密钥只在 systemd Environment 里，未写进任何仓库文件
- [ ] daemon 只监听 127.0.0.1 或经反代 + 鉴权
- [ ] 数据库有定时备份

---

## 常见问题

**权限问题（500 / 打不开）**：`chown -R www-data:www-data /var/www/blockpivot`，并确认 www 目录可写（安装需要写 secrets/锁）。

**php-fpm sock 路径不对**：`ls /run/php/` 看实际 sock 名，改 nginx 里 `fastcgi_pass`。

**建表报 1215（外键）**：库默认字符集不是 utf8mb4。面板里把库字符集改成 utf8mb4，清空半截表后重装。

**daemon 起不来**：`journalctl -u blockpivot-daemon -n 50` 看缺哪个环境变量（缺密钥会直接拒绝启动，这是有意的）。

**邮件发不出**：多数云厂商封出站 25 端口。用 SMTP（465/587）方案即可；若要用直接投递 MX 模式需申请解封 25。
