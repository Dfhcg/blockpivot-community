<?php
declare(strict_types=1);

/**
 * 档位与卡密/订单的业务操作。所有金额单位为分。
 */
function plans_all(): array
{
    return db()->query('SELECT * FROM plans ORDER BY price_cents ASC')->fetchAll();
}

function plan_find(int $id): ?array
{
    $stmt = db()->prepare('SELECT * FROM plans WHERE id = ?');
    $stmt->execute([$id]);
    return $stmt->fetch() ?: null;
}

function order_create(int $userId, int $planId, int $amountCents): string
{
    $orderNo = bin2hex(random_bytes(16));
    $stmt = db()->prepare(
        'INSERT INTO orders (order_no, user_id, plan_id, amount_cents) VALUES (?, ?, ?, ?)'
    );
    $stmt->execute([$orderNo, $userId, $planId, $amountCents]);
    return $orderNo;
}

function order_mark_paid(string $orderNo, string $tradeNo, string $method): bool
{
    $pdo = db();
    $stmt = $pdo->prepare('SELECT * FROM orders WHERE order_no = ? FOR UPDATE');
    $pdo->beginTransaction();
    try {
        $stmt->execute([$orderNo]);
        $order = $stmt->fetch();
        if (!$order || $order['status'] !== 'pending') {
            $pdo->rollBack();
            return false;
        }
        $pdo->prepare('UPDATE orders SET status = "paid", trade_no = ?, payment_method = ?, paid_at = NOW() WHERE id = ?')
            ->execute([$tradeNo, $method, $order['id']]);
        entitle((int) $order['user_id'], (int) $order['plan_id']);
        $pdo->commit();
        return true;
    } catch (Throwable $e) {
        $pdo->rollBack();
        throw $e;
    }
}

function entitle(int $userId, int $planId): void
{
    $plan = plan_find($planId);
    if (!$plan) {
        throw new InvalidArgumentException('plan not found');
    }
    $pdo = db();
    $stmt = $pdo->prepare('SELECT expires_at FROM entitlements WHERE user_id = ?');
    $stmt->execute([$userId]);
    $current = $stmt->fetch();
    // 同档位续期顺延，换更高档位立即生效
    if ($current) {
        $base = strtotime($current['expires_at']) > time() ? strtotime($current['expires_at']) : time();
    } else {
        $base = time();
    }
    $expires = date('Y-m-d H:i:s', $base + $plan['duration_days'] * 86400);
    $pdo->prepare(
        'INSERT INTO entitlements (user_id, plan_id, expires_at) VALUES (?, ?, ?)
         ON DUPLICATE KEY UPDATE plan_id = VALUES(plan_id), expires_at = VALUES(expires_at)'
    )->execute([$userId, $planId, $expires]);
}

function card_redeem(int $userId, string $rawCode): array
{
    $code = strtoupper(trim($rawCode));
    if (!preg_match('/^BP-[A-Z0-9]{4}-[A-Z0-9]{4}-[A-Z0-9]{4}$/', $code)) {
        return [false, '卡密格式不正确。'];
    }
    $hash = hash('sha256', $code);
    $pdo = db();
    $pdo->beginTransaction();
    try {
        $stmt = $pdo->prepare('SELECT * FROM cards WHERE code_hash = ? FOR UPDATE');
        $stmt->execute([$hash]);
        $card = $stmt->fetch();
        if (!$card) {
            $pdo->rollBack();
            return [false, '卡密不存在。'];
        }
        if ($card['status'] !== 'unused') {
            $pdo->rollBack();
            return [false, '卡密已被使用或已停用。'];
        }
        $pdo->prepare('UPDATE cards SET status = "used", used_by = ?, used_at = NOW() WHERE id = ? AND status = "unused"')
            ->execute([$userId, $card['id']]);
        if ($pdo->query('SELECT ROW_COUNT()')->fetchColumn() === 0) {
            $pdo->rollBack();
            return [false, '卡密已被使用或已停用。'];
        }
        entitle($userId, (int) $card['plan_id']);
        $pdo->commit();
        audit('user:' . $userId, 'card.redeem', 'card:' . $card['batch_no'], 'plan:' . $card['plan_id']);
        return [true, '兑换成功。'];
    } catch (Throwable $e) {
        $pdo->rollBack();
        throw $e;
    }
}

/** 生成一批卡密，返回明文列表（仅生成时可见一次）。 */
function card_generate(int $planId, int $count): array
{
    if ($count < 1 || $count > 100) {
        throw new InvalidArgumentException('count out of range');
    }
    $batchNo = strtoupper(bin2hex(random_bytes(8)));
    $alphabet = '0123456789ABCDEFGHJKLMNPQRSTUVWXYZ'; // 去掉易混淆的 I O
    $codes = [];
    $pdo = db();
    $stmt = $pdo->prepare('INSERT INTO cards (code_hash, plan_id, batch_no) VALUES (?, ?, ?)');
    $pdo->beginTransaction();
    try {
        for ($i = 0; $i < $count; $i++) {
            $groups = [];
            for ($g = 0; $g < 3; $g++) {
                $group = '';
                for ($c = 0; $c < 4; $c++) {
                    $group .= $alphabet[random_int(0, strlen($alphabet) - 1)];
                }
                $groups[] = $group;
            }
            $code = 'BP-' . implode('-', $groups);
            $codes[] = $code;
            $stmt->execute([hash('sha256', $code), $planId, $batchNo]);
        }
        $pdo->commit();
    } catch (Throwable $e) {
        $pdo->rollBack();
        throw $e;
    }
    return $codes;
}
