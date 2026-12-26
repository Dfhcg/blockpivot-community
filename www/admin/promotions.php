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
    $action = (string) ($_POST['action'] ?? 'create');
    if ($action === 'create') {
        $name = trim((string) ($_POST['name'] ?? ''));
        $planCode = (string) ($_POST['plan_code'] ?? 'pro');
        $discount = (int) ($_POST['discount_pct'] ?? 0);
        $amountOff = (int) round(((float) ($_POST['amount_off'] ?? '0')) * 100);
        $startsAt = (string) ($_POST['starts_at'] ?? '');
        $endsAt = (string) ($_POST['ends_at'] ?? '');
        if ($name === '' || !in_array($planCode, ['pro', 'business'], true)
            || !strtotime($startsAt) || !strtotime($endsAt)
            || strtotime($endsAt) <= strtotime($startsAt)) {
            $flash = '请完整填写活动名称、档位、开始/结束时间（结束需晚于开始）。';
        } elseif ($discount <= 0 && $amountOff <= 0) {
            $flash = '折扣百分比或立减金额至少填一个。';
        } elseif ($discount >= 100) {
            $flash = '折扣百分比需在 1-99 之间（100 无意义）。';
        } else {
            // 同一档位同时只保留一个活动：旧的自动停用
            db()->prepare('UPDATE promotions SET enabled = 0 WHERE plan_code = ? AND enabled = 1')
                ->execute([$planCode]);
            db()->prepare(
                'INSERT INTO promotions (name, plan_code, discount_pct, amount_off_cents, starts_at, ends_at, enabled)
                 VALUES (?, ?, ?, ?, ?, ?, 1)'
            )->execute([$name, $planCode, $discount, $amountOff, date('Y-m-d H:i:s', strtotime($startsAt)), date('Y-m-d H:i:s', strtotime($endsAt))]);
            audit('admin:' . $user['id'], 'promo.create', $planCode, $name);
            $flash = '活动已创建。';
        }
    } elseif ($action === 'toggle') {
        $id = (int) ($_POST['id'] ?? 0);
        db()->prepare('UPDATE promotions SET enabled = 1 - enabled WHERE id = ?')->execute([$id]);
        audit('admin:' . $user['id'], 'promo.toggle', 'promo:' . $id);
        $flash = '活动状态已切换。';
    } elseif ($action === 'delete') {
        $id = (int) ($_POST['id'] ?? 0);
        db()->prepare('DELETE FROM promotions WHERE id = ?')->execute([$id]);
        audit('admin:' . $user['id'], 'promo.delete', 'promo:' . $id);
        $flash = '活动已删除。';
    }
}
$promotions = db()->query('SELECT * FROM promotions ORDER BY created_at DESC LIMIT 100')->fetchAll();
$title = '活动管理';
require __DIR__ . '/../views/layout_header.php';
?>
<div style="max-width:900px;margin:0 auto;">
  <p><a href="/admin/index.php">← 返回后台</a></p>
  <h2>活动管理</h2>
  <?php if ($flash !== ''): ?><div class="flash ok"><?= e($flash) ?></div><?php endif; ?>

  <div class="panel" style="margin-bottom:22px;">
    <h3 style="margin-top:0;">新建活动</h3>
    <form method="post">
      <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
      <input type="hidden" name="action" value="create">
      <div style="display:grid;grid-template-columns:1fr 1fr;gap:14px;">
        <div><label>活动名称</label><input type="text" name="name" required maxlength="64"></div>
        <div>
          <label>适用档位</label>
          <select name="plan_code" style="padding:10px;border-radius:8px;border:1px solid var(--line);background:#0c111c;color:var(--text);width:100%;">
            <option value="pro">专业版</option>
            <option value="business">商业版</option>
          </select>
        </div>
        <div><label>折扣百分比（10=九折，0=不用）</label><input type="number" name="discount_pct" min="0" max="99" value="0"></div>
        <div><label>立减金额（元，0=不用）</label><input type="number" step="0.01" name="amount_off" min="0" value="0"></div>
        <div><label>开始时间</label><input type="datetime-local" name="starts_at" required></div>
        <div><label>结束时间</label><input type="datetime-local" name="ends_at" required></div>
      </div>
      <p><button class="btn solid" style="border:none;cursor:pointer;margin-top:12px;" type="submit">创建活动</button></p>
      <p class="muted" style="font-size:13px;">同一档位同时只保留一个生效活动，新活动会停用旧的。折扣与立减二选一（立减优先）。购买页实时应用。</p>
    </form>
  </div>

  <div class="panel">
    <h3 style="margin-top:0;">活动列表</h3>
    <table>
      <tr><th>名称</th><th>档位</th><th>优惠</th><th>时间窗</th><th>状态</th><th>操作</th></tr>
      <?php foreach ($promotions as $p): $live = $p['enabled'] && strtotime($p['starts_at']) <= time() && strtotime($p['ends_at']) >= time(); ?>
        <tr>
          <td><?= e($p['name']) ?></td>
          <td><?= $p['plan_code'] === 'pro' ? '专业版' : '商业版' ?></td>
          <td><?= (int) $p['amount_off_cents'] > 0 ? '立减 ¥' . number_format($p['amount_off_cents'] / 100, 2) : ((int) $p['discount_pct'] . '% 折扣') ?></td>
          <td class="muted" style="font-size:13px;"><?= e($p['starts_at']) ?><br>~ <?= e($p['ends_at']) ?></td>
          <td><span class="badge <?= $live ? 'ok' : '' ?>"><?= $live ? '生效中' : ($p['enabled'] ? '未到/已过' : '已停用') ?></span></td>
          <td style="white-space:nowrap;">
            <form method="post" style="display:inline;">
              <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
              <input type="hidden" name="action" value="toggle">
              <input type="hidden" name="id" value="<?= (int) $p['id'] ?>">
              <button class="btn" style="padding:4px 10px;font-size:13px;" type="submit"><?= $p['enabled'] ? '停用' : '启用' ?></button>
            </form>
            <form method="post" style="display:inline;">
              <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
              <input type="hidden" name="action" value="delete">
              <input type="hidden" name="id" value="<?= (int) $p['id'] ?>">
              <button class="btn" style="padding:4px 10px;font-size:13px;" type="submit">删除</button>
            </form>
          </td>
        </tr>
      <?php endforeach; ?>
      <?php if (!$promotions): ?><tr><td colspan="6" class="muted">还没有活动。</td></tr><?php endif; ?>
    </table>
  </div>
</div>
<?php require __DIR__ . '/../views/layout_footer.php'; ?>
