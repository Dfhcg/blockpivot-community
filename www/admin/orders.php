<?php
declare(strict_types=1);
require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/security.php';
require __DIR__ . '/../lib/plans.php';
require __DIR__ . '/../lib/admin.php';
bp_session_start();
$config = require __DIR__ . '/../config.php';
$site = $config['site'];
$user = require_admin();

$flash = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $orderNo = trim((string) ($_POST['order_no'] ?? ''));
    if (preg_match('/^[a-f0-9]{32}$/', $orderNo)) {
        // 人工补单：仅对 pending 订单生效，order_mark_paid 天然幂等
        if (order_mark_paid($orderNo, 'manual-' . bin2hex(random_bytes(4)), 'manual')) {
            audit('admin:' . $user['id'], 'order.manual_paid', $orderNo);
            $flash = '订单已补单发货。';
        } else {
            $flash = '订单不存在或状态不允许补单。';
        }
    } else {
        $flash = '订单号格式不正确。';
    }
}

$keyword = trim((string) ($_GET['q'] ?? ''));
if (mb_strlen($keyword) > 64) {
    $keyword = mb_substr($keyword, 0, 64);
}
$stmt = db()->prepare(
    'SELECT o.*, p.name AS plan_name, u.username
     FROM orders o
     JOIN plans p ON p.id = o.plan_id
     JOIN users u ON u.id = o.user_id
     ' . ($keyword !== '' ? 'WHERE o.order_no LIKE ? OR u.username LIKE ?' : '') . '
     ORDER BY o.created_at DESC LIMIT 200'
);
$stmt->execute($keyword !== '' ? ['%' . $keyword . '%', '%' . $keyword . '%'] : []);
$orders = $stmt->fetchAll();
$title = '订单管理';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:960px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>订单管理</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>

  <div class="panel" style="margin-bottom:22px;">
    <h3 style="margin-top:0;">人工补单（仅待支付订单）</h3>
    <form method="post" style="display:flex;gap:10px;align-items:end;">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <div style="flex:1;">
        <label for="order_no">订单号（32 位十六进制）</label>
        <input id="order_no" type="text" name="order_no" required maxlength="32">
      </div>
      <button class="btn solid" style="border:none;cursor:pointer;" type="submit">补单发货</button>
    </form>
    <p class="muted" style="font-size:13px;margin-bottom:0;">用于线下收款后手工发货；已支付/已取消订单会被拒绝，发货动作幂等。</p>
  </div>

  <div class="panel">
    <h3 style="margin-top:0;">订单列表</h3>
    <form method="get" style="display:flex;gap:10px;margin-bottom:14px;">
      <input type="text" name="q" value="<?= e($keyword) ?>" placeholder="按订单号或用户名搜索" style="max-width:320px;">
      <button class="btn" type="submit">搜索</button>
    </form>
    <table>
      <tr><th>订单号</th><th>用户</th><th>档位</th><th>金额</th><th>状态</th><th>支付方式</th><th>创建时间</th><th>支付时间</th></tr>
      <?php foreach ($orders as $order): ?>
        <tr>
          <td><code><?= e($order['order_no']) ?></code></td>
          <td><?= e($order['username']) ?></td>
          <td><?= e($order['plan_name']) ?></td>
          <td>¥<?= number_format($order['amount_cents'] / 100, 2) ?></td>
          <td>
            <?php $state = ['pending' => '待支付', 'paid' => '已支付', 'cancelled' => '已取消', 'refunded' => '已退款']; ?>
            <span class="badge <?= $order['status'] === 'paid' ? 'ok' : ($order['status'] === 'pending' ? 'warn' : '') ?>">
              <?= e($state[$order['status']] ?? $order['status']) ?>
            </span>
          </td>
          <td class="muted"><?= e((string) ($order['payment_method'] ?? '-')) ?></td>
          <td class="muted"><?= e($order['created_at']) ?></td>
          <td class="muted"><?= e((string) ($order['paid_at'] ?? '-')) ?></td>
        </tr>
      <?php endforeach; ?>
      <?php if (!$orders): ?>
        <tr><td colspan="8" class="muted">没有匹配的订单。</td></tr>
      <?php endif; ?>
    </table>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
