<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/auth.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = require_login();
$entitlement = entitlement_of((int) $user['id']);
$title = '控制台';
require __DIR__ . '/views/layout_header.php';

$planName = $entitlement['plan_name'] ?? '未开通';
$expires = $entitlement['expires_at'] ?? null;
$expired = $expires !== null && strtotime($expires) < time();
?>
<div style="max-width:760px;margin:0 auto;">
  <h2>控制台</h2>
  <div class="panel" style="margin-bottom:20px;">
    <div style="display:flex;justify-content:space-between;flex-wrap:wrap;gap:12px;align-items:center;">
      <div>
        <div class="muted" style="font-size:14px;">当前档位</div>
        <div style="font-size:22px;font-weight:700;"><?= e($planName) ?>
          <?php if ($entitlement): ?>
            <span class="badge <?= $expired ? 'warn' : 'ok' ?>"><?= $expired ? '已过期' : '生效中' ?></span>
          <?php endif; ?>
        </div>
        <?php if ($expires): ?>
          <div class="muted" style="font-size:14px;margin-top:4px;">有效期至 <?= e($expires) ?></div>
        <?php endif; ?>
      </div>
      <div style="display:flex;gap:10px;">
        <a class="btn" href="/redeem.php">卡密兑换</a>
        <a class="btn solid" href="/purchase.php">升级档位</a>
      </div>
    </div>
  </div>

  <div class="panel">
    <h3 style="margin-top:0;">我的订单</h3>
    <?php
    $stmt = db()->prepare(
        'SELECT o.order_no, o.amount_cents, o.status, o.created_at, p.name AS plan_name
         FROM orders o JOIN plans p ON p.id = o.plan_id
         WHERE o.user_id = ? ORDER BY o.created_at DESC LIMIT 20'
    );
    $stmt->execute([(int) $user['id']]);
    $orders = $stmt->fetchAll();
    ?>
    <?php if (!$orders): ?>
      <p class="muted">暂无订单。</p>
    <?php else: ?>
      <table>
        <tr><th>订单号</th><th>档位</th><th>金额</th><th>状态</th><th>时间</th></tr>
        <?php foreach ($orders as $order): ?>
          <tr>
            <td><code><?= e($order['order_no']) ?></code></td>
            <td><?= e($order['plan_name']) ?></td>
            <td>¥<?= number_format($order['amount_cents'] / 100, 2) ?></td>
            <td>
              <?php $statusText = ['pending' => '待支付', 'paid' => '已支付', 'cancelled' => '已取消', 'refunded' => '已退款']; ?>
              <span class="badge <?= $order['status'] === 'paid' ? 'ok' : ($order['status'] === 'pending' ? 'warn' : '') ?>">
                <?= e($statusText[$order['status']] ?? $order['status']) ?>
              </span>
            </td>
            <td class="muted"><?= e($order['created_at']) ?></td>
          </tr>
        <?php endforeach; ?>
      </table>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
