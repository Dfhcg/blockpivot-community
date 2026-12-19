<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = require_login();

$message = '';
$ok = false;
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    [ $ok, $message ] = card_redeem((int) $user['id'], (string) ($_POST['code'] ?? ''));
}
$title = '卡密兑换';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:480px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">卡密兑换</h2>
    <?php if ($message !== ''): ?>
      <div class="flash <?= $ok ? 'ok' : 'err' ?>"><?= e($message) ?></div>
    <?php endif; ?>
    <form method="post" action="">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <label for="code">卡密（形如 BP-XXXX-XXXX-XXXX）</label>
      <input id="code" type="text" name="code" required maxlength="19" placeholder="BP-XXXX-XXXX-XXXX"
             style="text-transform:uppercase;" autofocus>
      <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;margin-top:10px;" type="submit">兑换</button></p>
    </form>
    <p class="muted" style="font-size:13px;margin-bottom:0;">
      卡密由管理员批量生成；每个卡密只能使用一次，兑换后立即开通对应档位。
    </p>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
