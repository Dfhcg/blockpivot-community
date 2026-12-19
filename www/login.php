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
    [ $ok, $message ] = auth_login(
        (string) ($_POST['username'] ?? ''),
        (string) ($_POST['password'] ?? '')
    );
    if ($ok) {
        header('Location: /dashboard.php');
        exit;
    }
    $error = $message;
}
$title = '登录';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:420px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">登录</h2>
    <?php if (($_GET['registered'] ?? '') === '1'): ?>
      <div class="flash ok">注册成功，请登录。</div>
    <?php endif; ?>
    <?php if (($_GET['reset'] ?? '') === '1'): ?>
      <div class="flash ok">密码已重置，请用新密码登录。</div>
    <?php endif; ?>
    <?php if ($error): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
    <form method="post" action="">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <label for="username">用户名或邮箱</label>
      <input id="username" type="text" name="username" required maxlength="255" autofocus>
      <label for="password">密码</label>
      <input id="password" type="password" name="password" required autocomplete="current-password">
      <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;margin-top:10px;" type="submit">登录</button></p>
    </form>
    <p class="muted" style="margin-bottom:0;">
      还没有账户？<a href="/register.php">免费注册</a> ·
      <a href="/forgot_password.php">忘记密码</a>
    </p>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
