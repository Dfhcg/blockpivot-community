<?php
declare(strict_types=1);
require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/security.php';
require __DIR__ . '/../lib/admin.php';
bp_session_start();
$config = require __DIR__ . '/../config.php';
$site = $config['site'];
$user = require_admin();

$flash = '';
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $targetId = (int) ($_POST['user_id'] ?? 0);
    $action = (string) ($_POST['action'] ?? '');
    $stmt = db()->prepare('SELECT id, username, role FROM users WHERE id = ?');
    $stmt->execute([$targetId]);
    $target = $stmt->fetch();

    if (!$target) {
        $flash = '用户不存在。';
    } elseif ((int) $target['id'] === (int) $user['id']) {
        $flash = '不能对管理员自己的账户执行该操作。';
    } elseif ($target['role'] === 'admin') {
        $flash = '不能对其他管理员执行该操作。';
    } else {
        match ($action) {
            'disable' => (function () use ($target, $user, &$flash) {
                db()->prepare('UPDATE users SET status = "disabled" WHERE id = ?')->execute([$target['id']]);
                audit('admin:' . $user['id'], 'user.disable', $target['username']);
                $flash = '已停用 ' . $target['username'] . '。';
            })(),
            'enable' => (function () use ($target, $user, &$flash) {
                db()->prepare('UPDATE users SET status = "active", failed_attempts = 0, locked_until = NULL WHERE id = ?')
                    ->execute([$target['id']]);
                audit('admin:' . $user['id'], 'user.enable', $target['username']);
                $flash = '已启用 ' . $target['username'] . '。';
            })(),
            'unlock' => (function () use ($target, $user, &$flash) {
                db()->prepare('UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?')
                    ->execute([$target['id']]);
                audit('admin:' . $user['id'], 'user.unlock', $target['username']);
                $flash = '已解除登录锁定。';
            })(),
            default => $flash = '未知操作。',
        };
    }
}

$keyword = trim((string) ($_GET['q'] ?? ''));
if (mb_strlen($keyword) > 32) {
    $keyword = mb_substr($keyword, 0, 32);
}
$stmt = db()->prepare(
    'SELECT u.id, u.username, u.email, u.role, u.status, u.locked_until, u.created_at,
            p.name AS plan_name, e.expires_at
     FROM users u
     LEFT JOIN entitlements e ON e.user_id = u.id
     LEFT JOIN plans p ON p.id = e.plan_id
     ' . ($keyword !== '' ? 'WHERE u.username LIKE ? OR u.email LIKE ?' : '') . '
     ORDER BY u.created_at DESC LIMIT 200'
);
$stmt->execute($keyword !== '' ? ['%' . $keyword . '%', '%' . $keyword . '%'] : []);
$users = $stmt->fetchAll();
$title = '用户管理';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:1040px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>用户管理</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>

  <div class="panel">
    <form method="get" style="display:flex;gap:10px;margin-bottom:14px;">
      <input type="text" name="q" value="<?= e($keyword) ?>" placeholder="按用户名或邮箱搜索" style="max-width:320px;">
      <button class="btn" type="submit">搜索</button>
    </form>
    <table>
      <tr><th>ID</th><th>用户名</th><th>邮箱</th><th>角色</th><th>状态</th><th>档位</th><th>到期</th><th>注册时间</th><th>操作</th></tr>
      <?php foreach ($users as $row): ?>
        <?php
          $isSelf = (int) $row['id'] === (int) $user['id'];
          $isAdminRow = $row['role'] === 'admin';
          $canOperate = !$isSelf && !$isAdminRow;
        ?>
        <tr>
          <td><?= (int) $row['id'] ?></td>
          <td><?= e($row['username']) ?></td>
          <td class="muted"><?= e($row['email']) ?></td>
          <td><?= ['admin' => '管理员', 'primary' => '主账户', 'secondary' => '副账户'][$row['role']] ?? e($row['role']) ?></td>
          <td>
            <span class="badge <?= $row['status'] === 'active' ? 'ok' : 'warn' ?>">
              <?= $row['status'] === 'active' ? '正常' : '已停用' ?>
            </span>
            <?php if ($row['locked_until'] !== null && strtotime($row['locked_until']) > time()): ?>
              <span class="badge warn">锁定中</span>
            <?php endif; ?>
          </td>
          <td><?= e((string) ($row['plan_name'] ?? '-')) ?></td>
          <td class="muted"><?= e((string) ($row['expires_at'] ?? '-')) ?></td>
          <td class="muted"><?= e($row['created_at']) ?></td>
          <td style="white-space:nowrap;">
            <?php if ($canOperate): ?>
              <form method="post" style="display:inline;">
                <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
                <input type="hidden" name="user_id" value="<?= (int) $row['id'] ?>">
                <?php if ($row['status'] === 'active'): ?>
                  <input type="hidden" name="action" value="disable">
                  <button class="btn" style="padding:4px 12px;font-size:13px;" type="submit">停用</button>
                <?php else: ?>
                  <input type="hidden" name="action" value="enable">
                  <button class="btn" style="padding:4px 12px;font-size:13px;" type="submit">启用</button>
                <?php endif; ?>
              </form>
              <?php if ($row['locked_until'] !== null && strtotime($row['locked_until']) > time()): ?>
                <form method="post" style="display:inline;">
                  <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
                  <input type="hidden" name="user_id" value="<?= (int) $row['id'] ?>">
                  <input type="hidden" name="action" value="unlock">
                  <button class="btn" style="padding:4px 12px;font-size:13px;" type="submit">解锁</button>
                </form>
              <?php endif; ?>
            <?php else: ?>-<?php endif; ?>
          </td>
        </tr>
      <?php endforeach; ?>
      <?php if (!$users): ?>
        <tr><td colspan="9" class="muted">没有匹配的用户。</td></tr>
      <?php endif; ?>
    </table>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
