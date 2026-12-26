-- BlockPivot 站点数据库结构（MySQL 8.0+，utf8mb4）
-- 与 docs/phase-10-tiers-permissions.md 的档位契约对齐。
--
-- 外键约束要求所有关联表字符集/排序规则一致。面板预建库的默认字符集可能
-- 不是 utf8mb4（如 latin1），导致 1215 错误；导入期间关闭外键检查并在
-- 每张表上显式声明字符集，绕开默认值差异。

SET FOREIGN_KEY_CHECKS = 0;

CREATE TABLE IF NOT EXISTS users (
    id            BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    username      VARCHAR(32)  NOT NULL UNIQUE,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role          ENUM('admin','primary','secondary') NOT NULL DEFAULT 'primary',
    status        ENUM('active','disabled')   NOT NULL DEFAULT 'active',
    failed_attempts INT UNSIGNED NOT NULL DEFAULT 0,
    locked_until  DATETIME NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS plans (
    id            BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    code          ENUM('free','pro','business') NOT NULL UNIQUE,
    name          VARCHAR(64)  NOT NULL,
    price_cents   INT UNSIGNED NOT NULL DEFAULT 0,
    duration_days INT UNSIGNED NOT NULL DEFAULT 30,
    description   TEXT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS orders (
    id             BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    order_no       CHAR(32) NOT NULL UNIQUE,
    user_id        BIGINT UNSIGNED NOT NULL,
    plan_id        BIGINT UNSIGNED NOT NULL,
    amount_cents   INT UNSIGNED NOT NULL,
    status         ENUM('pending','paid','cancelled','refunded') NOT NULL DEFAULT 'pending',
    payment_method VARCHAR(32) NULL,
    trade_no       VARCHAR(64) NULL,
    created_at     DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    paid_at        DATETIME NULL,
    CONSTRAINT fk_orders_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_orders_plan FOREIGN KEY (plan_id) REFERENCES plans(id),
    INDEX idx_orders_user (user_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 卡密只存哈希，不存明文；兑换时对输入做同样的哈希查找。
CREATE TABLE IF NOT EXISTS cards (
    id            BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    code_hash     CHAR(64) NOT NULL UNIQUE,
    plan_id       BIGINT UNSIGNED NOT NULL,
    status        ENUM('unused','used','disabled') NOT NULL DEFAULT 'unused',
    batch_no      CHAR(16) NOT NULL,
    used_by       BIGINT UNSIGNED NULL,
    used_at       DATETIME NULL,
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_cards_plan FOREIGN KEY (plan_id) REFERENCES plans(id),
    CONSTRAINT fk_cards_user  FOREIGN KEY (used_by) REFERENCES users(id),
    INDEX idx_cards_batch (batch_no, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 用户当前档位与到期时间（兑换/购买成功后写入）
CREATE TABLE IF NOT EXISTS entitlements (
    user_id     BIGINT UNSIGNED PRIMARY KEY,
    plan_id     BIGINT UNSIGNED NOT NULL,
    expires_at  DATETIME NOT NULL,
    updated_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_ent_user FOREIGN KEY (user_id) REFERENCES users(id),
    CONSTRAINT fk_ent_plan FOREIGN KEY (plan_id) REFERENCES plans(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS audit_log (
    id         BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    actor      VARCHAR(64) NOT NULL,
    action     VARCHAR(64) NOT NULL,
    target     VARCHAR(128) NOT NULL DEFAULT '',
    detail     VARCHAR(512) NOT NULL DEFAULT '',
    ip         VARCHAR(45)  NOT NULL DEFAULT '',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_audit_actor (actor, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 种子档位（价格占位，可后台调整）
INSERT INTO plans (code, name, price_cents, duration_days, description) VALUES
  ('free',     '免费版', 0,      3650, '文件管理全开、FRP 隧道 2 条、备份 10 份、2 个席位'),
  ('pro',      '专业版', 4900,   30,   '模组热重载、内存调整、隧道与备份放宽、10 个席位、OneBot 适配层'),
  ('business', '商业版', 19900,  30,   'AI 自动运维、3D 地图、备份不限、席位不限、OneBot 反向 WS')
ON DUPLICATE KEY UPDATE name = VALUES(name);

-- 密码重置验证码。只存哈希；10 分钟有效；一次性。
CREATE TABLE IF NOT EXISTS password_resets (
    id          BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    user_id     BIGINT UNSIGNED NOT NULL,
    code_hash   CHAR(64) NOT NULL,
    expires_at  DATETIME NOT NULL,
    used_at     DATETIME NULL,
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_reset_user FOREIGN KEY (user_id) REFERENCES users(id),
    INDEX idx_reset_user (user_id, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 站内邮箱：验证码/系统通知直接投递到站内收件箱，用户登录后在 /mailbox.php 查看。
CREATE TABLE IF NOT EXISTS mail_messages (
    id         BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    user_id    BIGINT UNSIGNED NOT NULL,
    sender     VARCHAR(64)  NOT NULL DEFAULT 'system',
    subject    VARCHAR(255) NOT NULL,
    body       TEXT NOT NULL,
    is_read    TINYINT UNSIGNED NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_mail_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
    INDEX idx_mail_user (user_id, is_read, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

SET FOREIGN_KEY_CHECKS = 1;

-- 系统设置（KV）：支付接口参数、站点开关等，值由管理后台写入。
CREATE TABLE IF NOT EXISTS settings (
    name       VARCHAR(64) PRIMARY KEY,
    value      TEXT NOT NULL,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 促销活动：限时折扣/立减，后台创建，购买页自动应用。
CREATE TABLE IF NOT EXISTS promotions (
    id          BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(64) NOT NULL,
    plan_code   ENUM('pro','business') NOT NULL,
    discount_pct TINYINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '折扣百分比，10=九折',
    amount_off_cents INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '立减（分），与折扣二选一',
    starts_at   DATETIME NOT NULL,
    ends_at     DATETIME NOT NULL,
    enabled     TINYINT UNSIGNED NOT NULL DEFAULT 1,
    created_at  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_promo_plan (plan_code, enabled, starts_at, ends_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
