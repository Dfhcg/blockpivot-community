<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/auth.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = current_user();
if ($user) { header('Location: /dashboard.php'); exit; }

$error = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    [ $ok, $message ] = auth_register(
        (string) ($_POST['username'] ?? ''),
        (string) ($_POST['email'] ?? ''),
        (string) ($_POST['password'] ?? '')
    );
    if ($ok) {
        header('Location: /login.php?registered=1');
        exit;
    }
    $error = $message;
}
$title = '注册';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:420px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">创建账户</h2>
    <?php if ($error): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
    <form method="post" action="">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <label for="username">用户名</label>
      <input id="username" type="text" name="username" required minlength="3" maxlength="32" autofocus>
      <label for="email">邮箱</label>
      <input id="email" type="email" name="email" required maxlength="255">
      <label for="password">密码（至少 8 位）</label>
      <input id="password" type="password" name="password" required minlength="8" autocomplete="new-password">
      <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;margin-top:10px;" type="submit">注册</button></p>
    </form>
    <p class="muted" style="margin-bottom:0;">已有账户？<a href="/login.php">直接登录</a></p>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
