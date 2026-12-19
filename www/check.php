<?php
declare(strict_types=1);

/**
 * 部署自检页：检查 PHP 版本/扩展、数据库连通性、目录权限与安装状态。
 * 不显示任何密码；生产环境检查完可删除本文件。
 */
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';

bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];

$checks = [];
$allOk = true;

$add = function (string $name, bool $ok, string $detail) use (&$checks, &$allOk): void {
    $checks[] = ['name' => $name, 'ok' => $ok, 'detail' => $detail];
    if (!$ok) $allOk = false;
};

$add('PHP 版本 >= 8.2', PHP_VERSION_ID >= 80200, PHP_VERSION);
foreach (['pdo_mysql', 'openssl', 'mbstring', 'session'] as $ext) {
    $add("扩展 {$ext}", extension_loaded($ext), extension_loaded($ext) ? '已加载' : '缺失');
}

try {
    db()->query('SELECT 1');
    $add('数据库连接', true, $config['db']['host'] . ':' . $config['db']['port'] . ' / ' . $config['db']['name']);
    $tables = db()->query("SHOW TABLES")->fetchAll(PDO::FETCH_COLUMN);
    $need = ['users', 'plans', 'orders', 'cards', 'entitlements', 'audit_log'];
    $missing = array_diff($need, $tables);
    $add('数据表', $missing === [], $missing === [] ? '6 张表齐全' : '缺少: ' . implode(', ', $missing));
    $planCount = (int) db()->query('SELECT COUNT(*) FROM plans')->fetchColumn();
    $add('种子档位', $planCount >= 3, "plans 表有 {$planCount} 条");
} catch (Throwable $e) {
    $add('数据库连接', false, '连接失败（检查环境变量 BP_DB_* 与 MySQL 状态）');
}

$writable = is_writable(__DIR__);
$add('站点目录可写（install.lock 需要）', $writable, $writable ? __DIR__ : '目录只读');
$add('安装状态', file_exists(__DIR__ . '/install.lock'),
    file_exists(__DIR__ . '/install.lock') ? '已安装锁定' : '未安装（打开 /install.php 完成建表）');

$title = '部署自检';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:640px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">部署自检</h2>
    <table>
      <?php foreach ($checks as $check): ?>
        <tr>
          <td style="width:36px;">
            <span class="badge <?= $check['ok'] ? 'ok' : 'warn' ?>"><?= $check['ok'] ? '通过' : '异常' ?></span>
          </td>
          <td><strong><?= e($check['name']) ?></strong><br>
              <span class="muted" style="font-size:13px;"><?= e($check['detail']) ?></span></td>
        </tr>
      <?php endforeach; ?>
    </table>
    <?php if ($allOk): ?>
      <div class="flash ok" style="margin-top:16px;">全部通过，站点可以正常使用。</div>
    <?php else: ?>
      <div class="flash err" style="margin-top:16px;">存在异常项，按上面的提示处理后刷新本页。</div>
    <?php endif; ?>
    <p class="muted" style="font-size:13px;margin-bottom:0;">本页不显示任何密码；排查完成后建议删除 check.php。</p>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
