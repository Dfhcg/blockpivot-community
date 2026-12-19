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
$generated = [];
if ($_SERVER['REQUEST_METHOD'] === 'POST') {
    csrf_check();
    $action = (string) ($_POST['action'] ?? '');
    if ($action === 'generate') {
        $plan = plan_find((int) ($_POST['plan_id'] ?? 0));
        $count = (int) ($_POST['count'] ?? 0);
        try {
            if (!$plan || $plan['price_cents'] === 0) {
                $flash = '请选择付费档位。';
            } else {
                $generated = card_generate((int) $plan['id'], $count);
                audit('admin:' . $user['id'], 'card.generate', 'plan:' . $plan['code'], 'count:' . $count);
            }
        } catch (InvalidArgumentException $e) {
            $flash = '数量需在 1-100 之间。';
        }
    } elseif ($action === 'disable') {
        $cardId = (int) ($_POST['card_id'] ?? 0);
        db()->prepare('UPDATE cards SET status = "disabled" WHERE id = ? AND status = "unused"')
            ->execute([$cardId]);
        audit('admin:' . $user['id'], 'card.disable', 'card:' . $cardId);
        $flash = '已停用。';
    }
}

$plans = plans_all();
$batchFilter = trim((string) ($_GET['batch'] ?? ''));
if ($batchFilter !== '' && !preg_match('/^[A-F0-9]{16}$/', $batchFilter)) {
    $batchFilter = '';
}
$stmt = db()->prepare(
    'SELECT c.*, p.name AS plan_name, u.username AS used_by_name
     FROM cards c
     JOIN plans p ON p.id = c.plan_id
     LEFT JOIN users u ON u.id = c.used_by
     ' . ($batchFilter !== '' ? 'WHERE c.batch_no = ?' : '') . '
     ORDER BY c.created_at DESC LIMIT 200'
);
$stmt->execute($batchFilter !== '' ? [$batchFilter] : []);
$cards = $stmt->fetchAll();
$title = '卡密管理';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:960px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>卡密管理</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>

  <?php if ($generated): ?>
    <div class="panel" style="margin-bottom:22px;border-color:rgba(62,207,142,.5);">
      <h3 style="margin-top:0;color:var(--ok);">生成成功，明文仅本次显示，请立即保存</h3>
      <?php foreach ($generated as $code): ?>
        <div><code><?= e($code) ?></code></div>
      <?php endforeach; ?>
    </div>
  <?php endif; ?>

  <div class="panel" style="margin-bottom:22px;">
    <h3 style="margin-top:0;">批量生成</h3>
    <form method="post" style="display:flex;gap:12px;flex-wrap:wrap;align-items:end;">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <input type="hidden" name="action" value="generate">
      <div>
        <label for="plan_id">档位</label>
        <select id="plan_id" name="plan_id" style="padding:10px;border-radius:8px;border:1px solid var(--line);background:#0c111c;color:var(--text);">
          <?php foreach ($plans as $plan): if ($plan['price_cents'] === 0) continue; ?>
            <option value="<?= (int) $plan['id'] ?>"><?= e($plan['name']) ?>（¥<?= number_format($plan['price_cents'] / 100, 0) ?>）</option>
          <?php endforeach; ?>
        </select>
      </div>
      <div>
        <label for="count">数量（1-100）</label>
        <input id="count" type="number" name="count" min="1" max="100" value="10" required>
      </div>
      <button class="btn solid" style="border:none;cursor:pointer;" type="submit">生成</button>
    </form>
  </div>

  <div class="panel">
    <h3 style="margin-top:0;">卡密列表</h3>
    <form method="get" style="display:flex;gap:10px;margin-bottom:14px;">
      <input type="text" name="batch" value="<?= e($batchFilter) ?>" placeholder="按批次号筛选（16 位十六进制）" style="max-width:320px;">
      <button class="btn" type="submit">筛选</button>
    </form>
    <table>
      <tr><th>批次</th><th>档位</th><th>状态</th><th>使用者</th><th>生成时间</th><th>操作</th></tr>
      <?php foreach ($cards as $card): ?>
        <tr>
          <td><code><?= e($card['batch_no']) ?></code></td>
          <td><?= e($card['plan_name']) ?></td>
          <td>
            <?php $state = ['unused' => '未使用', 'used' => '已使用', 'disabled' => '已停用']; ?>
            <span class="badge <?= $card['status'] === 'unused' ? 'ok' : ($card['status'] === 'used' ? '' : 'warn') ?>">
              <?= e($state[$card['status']] ?? $card['status']) ?>
            </span>
          </td>
          <td><?= e((string) ($card['used_by_name'] ?? '-')) ?></td>
          <td class="muted"><?= e($card['created_at']) ?></td>
          <td>
            <?php if ($card['status'] === 'unused'): ?>
              <form method="post" style="margin:0;">
                <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
                <input type="hidden" name="action" value="disable">
                <input type="hidden" name="card_id" value="<?= (int) $card['id'] ?>">
                <button class="btn" style="padding:4px 12px;font-size:13px;" type="submit">停用</button>
              </form>
            <?php else: ?>-<?php endif; ?>
          </td>
        </tr>
      <?php endforeach; ?>
      <?php if (!$cards): ?>
        <tr><td colspan="6" class="muted">暂无卡密。</td></tr>
      <?php endif; ?>
    </table>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
