<?php
declare(strict_types=1);

require __DIR__ . '/db.php';

/**
 * 系统设置 KV 与促销活动。管理后台写，前台读；值一律字符串，由调用方解释。
 */
function setting_get(string $name, string $default = ''): string
{
    try {
        $stmt = db()->prepare('SELECT value FROM settings WHERE name = ?');
        $stmt->execute([$name]);
        $value = $stmt->fetchColumn();
        return $value === false ? $default : (string) $value;
    } catch (PDOException $missing) {
        if (str_contains($missing->getMessage(), '1146')) return $default; // 未安装
        throw $missing;
    }
}

function setting_set(string $name, string $value): void
{
    db()->prepare(
        'INSERT INTO settings (name, value) VALUES (?, ?)
         ON DUPLICATE KEY UPDATE value = VALUES(value)'
    )->execute([$name, $value]);
}

function settings_all(): array
{
    return db()->query('SELECT name, value, updated_at FROM settings ORDER BY name')->fetchAll();
}

/**
 * 支付接口配置（后台可调）。返回结构化数组；未配置时 gateway 为 none。
 * 真实支付网关接入时读取这里；当前模拟支付也走这些开关。
 */
function payment_config(): array
{
    return [
        'gateway'     => setting_get('pay.gateway', 'none'),        // none | simulated | epay | alipay_f2f ...
        'pid'         => setting_get('pay.pid', ''),
        'key'         => setting_get('pay.key', ''),
        'notify_url'  => setting_get('pay.notify_url', ''),
        'return_url'  => setting_get('pay.return_url', ''),
        'sandbox'     => setting_get('pay.sandbox', '1') === '1',
    ];
}

/** 生效中的活动（含时间窗校验），按档位取最优的一张。 */
function active_promotion(string $planCode): ?array
{
    $stmt = db()->prepare(
        'SELECT * FROM promotions
         WHERE plan_code = ? AND enabled = 1 AND NOW() BETWEEN starts_at AND ends_at
         ORDER BY created_at DESC LIMIT 1'
    );
    $stmt->execute([$planCode]);
    return $stmt->fetch() ?: null;
}

/** 活动折算后的实付价（分）。无活动返回原价。 */
function discounted_price(int $priceCents, ?array $promo): int
{
    if ($promo === null) return $priceCents;
    if ((int) $promo['amount_off_cents'] > 0) {
        return max(1, $priceCents - (int) $promo['amount_off_cents']);
    }
    $pct = (int) $promo['discount_pct'];
    if ($pct > 0 && $pct < 100) {
        return max(1, (int) round($priceCents * $pct / 100));
    }
    return $priceCents;
}
