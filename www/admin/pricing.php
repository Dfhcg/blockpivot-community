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
    // 逐档位保存价格与时长
    foreach (['free', 'pro', 'business'] as $code) {
        $priceYuan = $_POST['price_' . $code] ?? null;
        $days = $_POST['days_' . $code] ?? null;
        $desc = $_POST['desc_' . $code] ?? null;
        if ($priceYuan === null || $days === null) continue;
        $priceCents = (int) round(((float) $priceYuan) * 100);
        $duration = (int) $days;
        if ($priceCents < 0 || $duration < 1) continue;
        if ($code === 'free' && $priceCents !== 0) {
            $flash = '免费版必须为 0 元。';
            continue;
        }
        db()->prepare('UPDATE plans SET price_cents = ?, duration_days = ?, description = ? WHERE code = ?')
            ->execute([$priceCents, $duration, (string) $desc, $code]);
    }
    if ($flash === '') {
        audit('admin:' . $user['id'], 'plans.update', 'plans');
        $flash = '价格已更新。';
    }
}
$plans = plans_all();
$title = '定价管理';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:820px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>定价管理</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>
  <form method="post">
    <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
    <?php foreach ($plans as $plan): $c = $plan['code']; ?>
      <div class="panel" style="margin-bottom:16px;">
        <h3 style="margin-top:0;"><?= e($plan['name']) ?> <span class="badge"><?= e($c) ?></span></h3>
        <div style="display:grid;grid-template-columns:1fr 1fr;gap:14px;">
          <div>
            <label for="price_<?= $c ?>">价格（元<?= $c === 'free' ? '，固定 0' : '' ?>）</label>
            <input id="price_<?= $c ?>" type="number" step="0.01" min="0" name="price_<?= $c ?>"
                   value="<?= number_format($plan['price_cents'] / 100, 2, '.', '') ?>"
                   <?= $c === 'free' ? 'readonly' : '' ?>>
          </div>
          <div>
            <label for="days_<?= $c ?>">时长（天）</label>
            <input id="days_<?= $c ?>" type="number" min="1" name="days_<?= $c ?>"
                   value="<?= (int) $plan['duration_days'] ?>">
          </div>
        </div>
        <label for="desc_<?= $c ?>">简介</label>
        <input id="desc_<?= $c ?>" type="text" name="desc_<?= $c ?>" maxlength="255"
               value="<?= e((string) $plan['description']) ?>">
      </div>
    <?php endforeach; ?>
    <button class="btn solid" style="border:none;cursor:pointer;" type="submit">保存价格</button>
  </form>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
