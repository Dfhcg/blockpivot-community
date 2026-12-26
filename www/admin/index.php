<?php
declare(strict_types=1);
require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/security.php';
require __DIR__ . '/../lib/auth.php';
require __DIR__ . '/../lib/admin.php';
bp_session_start();
$config = require __DIR__ . '/../config.php';
$site = $config['site'];
$user = require_admin();
$stats = admin_stats();
$title = '管理后台';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:900px;margin:0 auto;">
  <h2>管理后台</h2>
  <div class="grid cols3" style="margin-bottom:26px;">
    <div class="panel">
      <div class="muted" style="font-size:14px;">注册用户</div>
      <div style="font-size:28px;font-weight:700;"><?= (int) $stats['users_total'] ?></div>
      <div class="muted" style="font-size:13px;">今日新增 <?= (int) $stats['users_today'] ?></div>
    </div>
    <div class="panel">
      <div class="muted" style="font-size:14px;">已收款项</div>
      <div style="font-size:28px;font-weight:700;">¥<?= number_format($stats['revenue_cents'] / 100, 2) ?></div>
      <div class="muted" style="font-size:13px;">已支付 <?= (int) $stats['orders_paid'] ?> 单 / 待支付 <?= (int) $stats['orders_pending'] ?> 单</div>
    </div>
    <div class="panel">
      <div class="muted" style="font-size:14px;">卡密</div>
      <div style="font-size:28px;font-weight:700;"><?= (int) $stats['cards_unused'] ?></div>
      <div class="muted" style="font-size:13px;">未使用 / 已用 <?= (int) $stats['cards_used'] ?></div>
    </div>
  </div>

  <div class="grid cols3">
    <a class="panel" href="/admin/cards.php" style="display:block;">
      <h3 style="margin:0 0 6px;">卡密管理</h3>
      <p class="muted" style="margin:0;">批量生成、查看批次、停用</p>
    </a>
    <a class="panel" href="/admin/orders.php" style="display:block;">
      <h3 style="margin:0 0 6px;">订单管理</h3>
      <p class="muted" style="margin:0;">查询订单、人工补单</p>
    </a>
    <a class="panel" href="/admin/users.php" style="display:block;">
      <h3 style="margin:0 0 6px;">用户管理</h3>
      <p class="muted" style="margin:0;">查看用户、停用/启用、重置登录保护</p>
    </a>
    <a class="panel" href="/admin/audit.php" style="display:block;">
      <h3 style="margin:0 0 6px;">审计日志</h3>
      <p class="muted" style="margin:0;">注册、登录、兑换、购买、后台操作全量记录</p>
    </a>
    <a class="panel" href="/admin/pricing.php" style="display:block;">
      <h3 style="margin:0 0 6px;">定价管理</h3>
      <p class="muted" style="margin:0;">调整各档位价格、时长与简介</p>
    </a>
    <a class="panel" href="/admin/payment.php" style="display:block;">
      <h3 style="margin:0 0 6px;">支付接口</h3>
      <p class="muted" style="margin:0;">切换支付通道、配置商户密钥与回调</p>
    </a>
    <a class="panel" href="/admin/promotions.php" style="display:block;">
      <h3 style="margin:0 0 6px;">活动管理</h3>
      <p class="muted" style="margin:0;">限时折扣/立减活动，购买页自动应用</p>
    </a>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
