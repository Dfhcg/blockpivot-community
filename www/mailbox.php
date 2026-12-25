<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/auth.php';
require __DIR__ . '/lib/mailbox.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = require_login();
$userId = (int) $user['id'];

// 读信：?read=<id>
if ($_SERVER['REQUEST_METHOD'] === 'GET' && isset($_GET['read'])) {
    $messageId = (int) $_GET['read'];
    if ($messageId > 0) {
        mailbox_mark_read($userId, $messageId);
    }
    header('Location: /mailbox.php');
    exit;
}

$messages = mailbox_list($userId);
$unread = mailbox_unread_count($userId);
$title = '站内邮箱';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:720px;margin:0 auto;">
  <h2>站内邮箱</h2>
  <p class="muted" style="font-size:14px;">
    你的站内地址：<code><?= e(mailbox_address((string) $user['username'])) ?></code>
    · 系统通知与验证码直接投递到这里，无需外部邮箱。
    <?php if ($unread > 0): ?><span class="badge warn">未读 <?= $unread ?></span><?php endif; ?>
  </p>

  <div class="panel">
    <?php if (!$messages): ?>
      <p class="muted">收件箱是空的。注册确认、密码重置、订单发货等通知会出现在这里。</p>
    <?php else: ?>
      <table>
        <tr><th style="width:30px;"></th><th>主题</th><th>发件人</th><th>时间</th><th></th></tr>
        <?php foreach ($messages as $message): ?>
          <tr style="<?= $message['is_read'] ? '' : 'font-weight:600;' ?>">
            <td><?= $message['is_read'] ? '' : '<span class="badge warn">新</span>' ?></td>
            <td>
              <?= e($message['subject']) ?>
              <div class="muted" style="font-size:13px;max-width:420px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">
                <?= e(mb_strimwidth(strip_tags((string) $message['body']), 0, 80, '...')) ?>
              </div>
            </td>
            <td class="muted"><?= e($message['sender']) ?></td>
            <td class="muted" style="white-space:nowrap;"><?= e($message['created_at']) ?></td>
            <td>
              <?php if (!$message['is_read']): ?>
                <a class="btn" style="padding:4px 12px;font-size:13px;" href="/mailbox.php?read=<?= (int) $message['id'] ?>">标为已读</a>
              <?php else: ?>-<?php endif; ?>
            </td>
          </tr>
        <?php endforeach; ?>
      </table>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
