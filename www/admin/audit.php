<?php
declare(strict_types=1);
require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/security.php';
require __DIR__ . '/../lib/admin.php';
bp_session_start();
$config = require __DIR__ . '/../config.php';
$site = $config['site'];
$user = require_admin();

$keyword = trim((string) ($_GET['q'] ?? ''));
if (mb_strlen($keyword) > 64) {
    $keyword = mb_substr($keyword, 0, 64);
}
$stmt = db()->prepare(
    'SELECT actor, action, target, detail, ip, created_at
     FROM audit_log
     ' . ($keyword !== '' ? 'WHERE actor LIKE ? OR action LIKE ? OR target LIKE ?' : '') . '
     ORDER BY created_at DESC LIMIT 300'
);
$stmt->execute($keyword !== '' ? ['%' . $keyword . '%', '%' . $keyword . '%', '%' . $keyword . '%'] : []);
$records = $stmt->fetchAll();
$title = '审计日志';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:960px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>审计日志</h2>
  <div class="panel">
    <form method="get" style="display:flex;gap:10px;margin-bottom:14px;">
      <input type="text" name="q" value="<?= e($keyword) ?>" placeholder="按操作人、动作或对象搜索" style="max-width:320px;">
      <button class="btn" type="submit">搜索</button>
    </form>
    <table>
      <tr><th>时间</th><th>操作人</th><th>动作</th><th>对象</th><th>详情</th><th>IP</th></tr>
      <?php foreach ($records as $record): ?>
        <tr>
          <td class="muted" style="white-space:nowrap;"><?= e($record['created_at']) ?></td>
          <td><?= e($record['actor']) ?></td>
          <td><code><?= e($record['action']) ?></code></td>
          <td class="muted"><?= e($record['target']) ?></td>
          <td class="muted"><?= e($record['detail']) ?></td>
          <td class="muted"><?= e($record['ip']) ?></td>
        </tr>
      <?php endforeach; ?>
      <?php if (!$records): ?>
        <tr><td colspan="6" class="muted">没有匹配的记录。</td></tr>
      <?php endif; ?>
    </table>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
