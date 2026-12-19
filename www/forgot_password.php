<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/auth.php';
require __DIR__ . '/lib/password_reset.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = current_user();
if ($user) { header('Location: /dashboard.php'); exit; }

$stage = 'request'; // request | verify
$message = '';
$ok = false;
$email = '';

if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $stage = (string) ($_POST['stage'] ?? 'request');
    if ($stage === 'request') {
        $email = (string) ($_POST['email'] ?? '');
        [ $ok, $message ] = password_reset_send($email, new PhpMailMailer());
        if ($ok) {
            $stage = 'verify';
        }
    } elseif ($stage === 'verify') {
        $email = (string) ($_POST['email'] ?? '');
        [ $ok, $message ] = password_reset_confirm(
            $email,
            (string) ($_POST['code'] ?? ''),
            (string) ($_POST['password'] ?? '')
        );
        if ($ok) {
            header('Location: /login.php?reset=1');
            exit;
        }
        $stage = 'verify';
    }
}
$title = '找回密码';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:440px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">找回密码</h2>
    <?php if ($message !== ''): ?>
      <div class="flash <?= $ok ? 'ok' : 'err' ?>"><?= e($message) ?></div>
    <?php endif; ?>

    <?php if ($stage === 'request'): ?>
      <form method="post">
        <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
        <input type="hidden" name="stage" value="request">
        <label for="email">注册邮箱</label>
        <input id="email" type="email" name="email" required maxlength="255" autofocus
               value="<?= e($email) ?>">
        <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;margin-top:10px;" type="submit">发送验证码</button></p>
      </form>
    <?php else: ?>
      <form method="post">
        <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
        <input type="hidden" name="stage" value="verify">
        <input type="hidden" name="email" value="<?= e($email) ?>">
        <p class="muted" style="font-size:14px;">验证码已发送至 <strong><?= e($email) ?></strong>，10 分钟内有效。</p>
        <label for="code">6 位验证码</label>
        <input id="code" type="text" name="code" required maxlength="6" inputmode="numeric" pattern="\d{6}" autofocus>
        <label for="password">新密码（至少 8 位）</label>
        <input id="password" type="password" name="password" required minlength="8" autocomplete="new-password">
        <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;margin-top:10px;" type="submit">重置密码</button></p>
      </form>
      <form method="post">
        <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
        <input type="hidden" name="stage" value="request">
        <input type="hidden" name="email" value="<?= e($email) ?>">
        <p><button class="btn" style="width:100%;" type="submit">重新发送验证码</button></p>
      </form>
    <?php endif; ?>
    <p class="muted" style="margin-bottom:0;"><a href="/login.php">返回登录</a></p>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
