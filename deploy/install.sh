#!/usr/bin/env bash
# BlockPivot 管理面板 — Linux 一键部署脚本
#
# 用法（客户服务器上，root 执行）：
#   chmod +x install.sh
#   ./install.sh
#
# 脚本会：检查环境 → 建数据库 → 拷贝站点 → 写 nginx 配置 → 提示访问安装向导
# 支持 Ubuntu/Debian（apt）与 CentOS/RHEL（dnf/yum）。宝塔用户可跳过本脚本，
# 直接看同目录的 宝塔部署.md。

set -euo pipefail

SITE_DIR="/var/www/blockpivot"
DB_NAME="blockpivot"
DB_USER="blockpivot"
DOMAIN=""
PHP_SOCK=""

red()   { printf '\033[31m%s\033[0m\n' "$*"; }
green() { printf '\033[32m%s\033[0m\n' "$*"; }
yellow(){ printf '\033[33m%s\033[0m\n' "$*"; }
die()   { red "错误：$*"; exit 1; }

need_root() {
  [ "$(id -u)" = "0" ] || die "请用 root 运行（sudo ./install.sh）"
}

detect_pkg() {
  if command -v apt-get >/dev/null 2>&1; then echo "apt";
  elif command -v dnf >/dev/null 2>&1; then echo "dnf";
  elif command -v yum >/dev/null 2>&1; then echo "yum";
  else echo "none"; fi
}

detect_php_sock() {
  for s in /run/php/php8.3-fpm.sock /run/php/php8.2-fpm.sock /run/php/php8.1-fpm.sock /run/php-fpm/www.sock; do
    [ -S "$s" ] && { echo "$s"; return 0; }
  done
  echo ""
}

install_stack() {
  local pm; pm=$(detect_pkg)
  case "$pm" in
    apt)
      green "检测到 apt，安装 nginx + php-fpm + mysql 扩展…"
      export DEBIAN_FRONTEND=noninteractive
      apt-get update -y
      apt-get install -y nginx php-fpm php-mysql php-mbstring php-curl php-xml unzip curl
      ;;
    dnf|yum)
      green "检测到 $pm，安装 nginx + php-fpm + mysql 扩展…"
      $pm install -y nginx php-fpm php-mysqlnd php-mbstring php-curl php-xml unzip curl
      ;;
    *)
      yellow "未识别包管理器，跳过环境安装。请自行确保 nginx + php-fpm(含 pdo_mysql) 已就绪。"
      ;;
  esac
}

setup_db() {
  if ! command -v mysql >/dev/null 2>&1; then
    yellow "未找到 mysql 客户端，跳过数据库创建。请手动执行："
    yellow "  CREATE DATABASE $DB_NAME CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    yellow "  CREATE USER '$DB_USER'@'localhost' IDENTIFIED BY '<密码>';"
    yellow "  GRANT ALL ON $DB_NAME.* TO '$DB_USER'@'localhost';"
    return 0
  fi

  yellow "创建数据库（若已存在则跳过）。请输入 MySQL root 密码（无密码直接回车）："
  read -r -s ROOT_PASS || true
  echo
  local mysql_cmd=(mysql -u root)
  [ -n "${ROOT_PASS:-}" ] && mysql_cmd+=("-p$ROOT_PASS")

  "${mysql_cmd[@]}" <<SQL || yellow "数据库已存在或创建失败，请手动检查。"
CREATE DATABASE IF NOT EXISTS ${DB_NAME} CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS '${DB_USER}'@'localhost' IDENTIFIED BY 'CHANGE_ME_STRONG';
GRANT ALL PRIVILEGES ON ${DB_NAME}.* TO '${DB_USER}'@'localhost';
FLUSH PRIVILEGES;
SQL

  yellow "已创建数据库 $DB_NAME / 用户 $DB_USER，默认密码 CHANGE_ME_STRONG —— 请在安装向导里改成一致，或手动改密："
  yellow "  ALTER USER '$DB_USER'@'localhost' IDENTIFIED BY '<你的强密码>';"
}

copy_site() {
  local src="$1"
  mkdir -p "$SITE_DIR"
  cp -r "$src"/. "$SITE_DIR"/
  if id www-data >/dev/null 2>&1; then
    chown -R www-data:www-data "$SITE_DIR"
  elif id nginx >/dev/null 2>&1; then
    chown -R nginx:nginx "$SITE_DIR"
  fi
  find "$SITE_DIR" -type d -exec chmod 755 {} \;
  find "$SITE_DIR" -type f -exec chmod 644 {} \;
  chmod 755 "$SITE_DIR"
  green "站点已复制到 $SITE_DIR"
}

write_nginx() {
  local sock="$1"
  local conf_dir="/etc/nginx/sites-available"
  local enabled_dir="/etc/nginx/sites-enabled"
  if [ ! -d "$conf_dir" ]; then
    conf_dir="/etc/nginx/conf.d"; enabled_dir=""
  fi

  cat > "/tmp/blockpivot.nginx" <<EOF
server {
    listen 80;
    server_name ${DOMAIN:-_};
    root ${SITE_DIR};
    index index.php index.html;
    client_max_body_size 10m;

    location ^~ /lib/   { deny all; }
    location ^~ /sql/   { deny all; }
    location ^~ /tools/ { deny all; }
    location ~ /\\.      { deny all; }
    location = /config.php         { deny all; }
    location = /config.secrets.php { deny all; }

    location / { try_files \$uri \$uri/ /index.php?\$query_string; }

    location ~ \\.php\$ {
        include fastcgi_params;
        fastcgi_pass unix:${sock};
        fastcgi_param SCRIPT_FILENAME \$document_root\$fastcgi_script_name;
    }
}
EOF

  cp /tmp/blockpivot.nginx "$conf_dir/blockpivot.conf"
  if [ -n "$enabled_dir" ]; then
    ln -sf "$conf_dir/blockpivot.conf" "$enabled_dir/blockpivot.conf"
  fi
  rm -f /tmp/blockpivot.nginx
  nginx -t && systemctl reload nginx || die "nginx 配置校验失败，请检查 $conf_dir/blockpivot.conf"
  green "nginx 站点已配置并重载"
}

main() {
  need_root
  echo "======================================"
  echo " BlockPivot 管理面板 一键部署"
  echo "======================================"

  read -rp "请输入站点域名（如 panel.example.com，留空则用 IP 访问）：" DOMAIN || true
  local pkg_dir; pkg_dir=$(cd "$(dirname "$0")" && pwd)
  [ -f "$pkg_dir/www/index.php" ] || die "未找到 www/index.php，请把脚本放在解压后的部署包根目录运行"

  install_stack
  setup_db
  copy_site "$pkg_dir/www"

  PHP_SOCK=$(detect_php_sock)
  if [ -z "$PHP_SOCK" ]; then
    yellow "未自动找到 php-fpm sock，请手动确认路径（ls /run/php/ 或 /run/php-fpm/）后修改 nginx 配置里的 fastcgi_pass"
    PHP_SOCK="/run/php/php8.2-fpm.sock"
  fi
  write_nginx "$PHP_SOCK"

  echo
  green "=============================================="
  green " 部署完成！请完成最后两步："
  green "=============================================="
  echo " 1. 浏览器打开： http://${DOMAIN:-你的服务器IP}/install.php"
  echo "    填写数据库名 ${DB_NAME} / 用户 ${DB_USER} / 密码，以及发件邮箱 SMTP"
  echo " 2. 安装成功后，删除安装文件："
  echo "    rm -f ${SITE_DIR}/install.php ${SITE_DIR}/install.lock"
  echo
  yellow " 若使用 HTTPS，请执行： certbot --nginx -d ${DOMAIN:-你的域名}"
  yellow " 打包配置可写： nginx 配置已在 $conf_dir/blockpivot.conf"
}

main "$@"
