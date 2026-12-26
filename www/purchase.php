<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
require __DIR__ . '/lib/mailbox.php';
require __DIR__ . '/lib/settings.php';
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
    $pay = payment_config();
    if (!$plan || $plan['price_cents'] === 0) {
        $error = '档位不存在或不可购买。';
    } elseif ($pay['gateway'] === 'none') {
        $error = '当前未开放支付，请联系管理员。';
    } else {
        $promo = active_promotion($plan['code']);
        $amount = discounted_price((int) $plan['price_cents'], $promo);
        $orderNo = order_create((int) $user['id'], (int) $plan['id'], $amount);
        audit('user:' . $user['id'], 'order.create', $orderNo, 'plan:' . $plan['code'] . ' amount:' . $amount);
        if ($pay['gateway'] === 'simulated') {
            // 模拟通道：下单即视为支付成功（测试用）
            order_mark_paid($orderNo, 'sim-' . bin2hex(random_bytes(8)), 'simulated');
            audit('user:' . $user['id'], 'order.paid', $orderNo, 'plan:' . $plan['code']);
            mailbox_deliver((int) $user['id'], '订单已发货',
                "订单 {$orderNo} 已支付完成，「{$plan['name']}」已开通，有效期 {$plan['duration_days']} 天。",
                'billing');
            header('Location: /dashboard.php?paid=' . urlencode($orderNo));
            exit;
        }
        // 真实网关：跳转到统一支付页（按 pay.gateway 发起，见 pay_redirect.php 说明）
        header('Location: /pay_redirect.php?order=' . urlencode($orderNo));
        exit;
    }
}
$plan = plan_find((int) ($_GET['plan'] ?? 0));
$promo = $plan ? active_promotion($plan['code']) : null;
$pay = payment_config();
$finalPrice = $plan ? discounted_price((int) $plan['price_cents'], $promo) : 0;
$title = '购买';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:480px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">确认订单</h2>
    <?php if ($error): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
    <?php if (!$plan || $plan['price_cents'] === 0): ?>
      <p class="muted">请从<a href="/#pricing">价格表</a>选择付费档位。</p>
    <?php elseif ($pay['gateway'] === 'none'): ?>
      <p class="muted">当前未开放在线支付，请联系管理员开通。</p>
    <?php else: ?>
      <p>档位：<strong><?= e($plan['name']) ?></strong></p>
      <p>时长：<?= (int) $plan['duration_days'] ?> 天</p>
      <?php if ($promo && $finalPrice < (int) $plan['price_cents']): ?>
        <p class="price">
          <span style="text-decoration:line-through;color:var(--muted);font-size:20px;">¥<?= number_format($plan['price_cents'] / 100, 2) ?></span>
          ¥<?= number_format($finalPrice / 100, 2) ?>
          <span class="badge ok"><?= e($promo['name']) ?></span>
        </p>
      <?php else: ?>
        <p class="price">¥<?= number_format($finalPrice / 100, 2) ?></p>
      <?php endif; ?>
      <form method="post" action="">
        <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
        <input type="hidden" name="plan_id" value="<?= (int) $plan['id'] ?>">
        <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;" type="submit">
          <?= $pay['gateway'] === 'simulated' ? '提交订单（模拟支付）' : '前往支付' ?>
        </button></p>
      </form>
      <p class="muted" style="font-size:13px;margin-bottom:0;">
        <?= $pay['gateway'] === 'simulated' ? '当前为模拟支付通道，下单即开通。' : '将跳转到支付网关完成付款，成功后自动开通。' ?>
      </p>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
