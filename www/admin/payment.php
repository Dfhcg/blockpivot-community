<?php
declare(strict_types=1);
require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/security.php';
require __DIR__ . '/../lib/admin.php';
require __DIR__ . '/../lib/settings.php';
bp_session_start();
$config = require __DIR__ . '/../config.php';
$site = $config['site'];
$user = require_admin();

$flash = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $gateway = (string) ($_POST['gateway'] ?? 'none');
    if (!in_array($gateway, ['none', 'simulated', 'epay', 'alipay_f2f'], true)) {
        $gateway = 'none';
    }
    setting_set('pay.gateway', $gateway);
    setting_set('pay.pid', trim((string) ($_POST['pid'] ?? '')));
    setting_set('pay.key', (string) ($_POST['key'] ?? ''));
    setting_set('pay.notify_url', trim((string) ($_POST['notify_url'] ?? '')));
    setting_set('pay.return_url', trim((string) ($_POST['return_url'] ?? '')));
    setting_set('pay.sandbox', ($_POST['sandbox'] ?? '0') === '1' ? '1' : '0');
    audit('admin:' . $user['id'], 'payment.config', $gateway);
    $flash = '支付接口已保存。';
}
$pay = payment_config();
$title = '支付接口';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:640px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>支付接口</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>
  <div class="panel">
    <form method="post">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <label for="gateway">支付通道</label>
      <select id="gateway" name="gateway" style="padding:10px;border-radius:8px;border:1px solid var(--line);background:#0c111c;color:var(--text);width:100%;">
        <option value="none" <?= $pay['gateway'] === 'none' ? 'selected' : '' ?>>关闭（不收款）</option>
        <option value="simulated" <?= $pay['gateway'] === 'simulated' ? 'selected' : '' ?>>模拟支付（测试用，下单即成功）</option>
        <option value="epay" <?= $pay['gateway'] === 'epay' ? 'selected' : '' ?>>易支付（彩虹聚合）</option>
        <option value="alipay_f2f" <?= $pay['gateway'] === 'alipay_f2f' ? 'selected' : '' ?>>支付宝当面付</option>
      </select>
      <label for="pid">商户 ID / PID</label>
      <input id="pid" type="text" name="pid" value="<?= e($pay['pid']) ?>" maxlength="64">
      <label for="key">支付密钥 / 私钥</label>
      <input id="key" type="password" name="key" value="<?= e($pay['key']) ?>" autocomplete="new-password" placeholder="留空表示不修改">
      <label for="notify_url">异步通知地址（notify_url）</label>
      <input id="notify_url" type="text" name="notify_url" value="<?= e($pay['notify_url']) ?>" maxlength="255" placeholder="https://你的域名/pay_notify.php">
      <label for="return_url">同步跳回地址（return_url）</label>
      <input id="return_url" type="text" name="return_url" value="<?= e($pay['return_url']) ?>" maxlength="255">
      <label style="display:flex;gap:8px;align-items:center;margin-top:16px;">
        <input type="checkbox" name="sandbox" value="1" <?= $pay['sandbox'] ? 'checked' : '' ?> style="width:auto;">
        <span class="muted">沙箱/测试模式</span>
      </label>
      <p class="muted" style="font-size:13px;">
        当前下单流程：非 none 且非 simulated 时，订单创建后跳转支付网关（需按网关文档补 sign 与跳转 URL）。
        密钥只存数据库，页面不回显明文。
      </p>
      <p><button class="btn solid" style="border:none;cursor:pointer;" type="submit">保存</button></p>
    </form>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
