<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
require __DIR__ . '/lib/mailbox.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = require_login();

// 本环境为原型：不接真实支付网关。创建订单后模拟支付成功并发放档位，
// 真实接入时把"模拟支付"替换为支付回调里的 order_mark_paid() 调用即可。
$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $plan = plan_find((int) ($_POST['plan_id'] ?? 0));
    if (!$plan || $plan['price_cents'] === 0) {
        $error = '档位不存在或不可购买。';
    } else {
        $orderNo = order_create((int) $user['id'], (int) $plan['id'], (int) $plan['price_cents']);
        order_mark_paid($orderNo, 'sim-' . bin2hex(random_bytes(8)), 'simulated');
        audit('user:' . $user['id'], 'order.paid', $orderNo, 'plan:' . $plan['code']);
        mailbox_deliver((int) $user['id'], '订单已发货',
            "订单 {$orderNo} 已支付完成，「{$plan['name']}」已开通，有效期 {$plan['duration_days']} 天。",
            'billing');
        header('Location: /dashboard.php?paid=' . urlencode($orderNo));
        exit;
    }
}
$plan = plan_find((int) ($_GET['plan'] ?? 0));
$title = '购买';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:480px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">确认订单</h2>
    <?php if ($error): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
    <?php if (!$plan || $plan['price_cents'] === 0): ?>
      <p class="muted">请从<a href="/#pricing">价格表</a>选择付费档位。</p>
    <?php else: ?>
      <p>档位：<strong><?= e($plan['name']) ?></strong></p>
      <p>时长：<?= (int) $plan['duration_days'] ?> 天</p>
      <p class="price">¥<?= number_format($plan['price_cents'] / 100, 2) ?></p>
      <form method="post" action="">
        <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
        <input type="hidden" name="plan_id" value="<?= (int) $plan['id'] ?>">
        <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;" type="submit">提交订单（模拟支付）</button></p>
      </form>
      <p class="muted" style="font-size:13px;margin-bottom:0;">
        当前部署未接入真实支付渠道；接入后由支付网关回调完成发货。
      </p>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
