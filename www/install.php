<?php
declare(strict_types=1);

/**
 * 数据库一键建表（安装向导）。
 *
 * 用法：浏览器打开 /install.php，按提示执行；完成后该文件会自动上锁。
 * 安全约定：
 *  - 仅允许在建表完成后写入 install.lock；已锁定时拒绝任何再执行。
 *  - 页面不显示数据库密码，也不把任何凭证写入输出。
 *  - 删除自身是高风险动作，因此默认只上锁，由用户手动删除本文件。
 */
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';

bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];

$lockFile = __DIR__ . '/install.lock';
$locked = file_exists($lockFile);

$log = [];
$error = '';
$done = false;

/** 执行 schema.sql 中的语句序列。 */
function install_run_schema(string $sql, array &$log): void
{
    // 按分号切分；schema.sql 内不含存储过程，简单切分足够。
    $statements = array_filter(array_map('trim', explode(';', $sql)), static fn ($s) => $s !== '');
    foreach ($statements as $statement) {
        if (str_starts_with(ltrim($statement), '--')) {
            continue;
        }
        db()->exec($statement);
        $head = strtok(ltrim($statement), "\r\n") ?: '';
        $log[] = mb_substr($head, 0, 72);
    }
}

if ($_SERVER['REQUEST_METHOD'] === 'POST' && !$locked) {
    csrf_check();
    $action = (string) ($_POST['action'] ?? '');

    if ($action === 'install') {
        try {
            $sql = file_get_contents(__DIR__ . '/sql/schema.sql');
            if ($sql === false) {
                throw new RuntimeException('无法读取 sql/schema.sql');
            }
            install_run_schema($sql, $log);
            $done = true;
            audit('system', 'install.schema', 'database', 'tables created');
        } catch (Throwable $e) {
            $error = $e->getMessage();
        }
    } elseif ($action === 'lock') {
        if (file_put_contents($lockFile, 'installed at ' . date('c') . "\n") !== false) {
            header('Location: /install.php');
            exit;
        }
        $error = '无法写入 install.lock，请检查目录权限。';
    }
}

$title = '数据库安装';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:640px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">数据库一键建表</h2>

    <?php if ($locked): ?>
      <div class="flash ok">已安装并锁定。如需重装，请删除 <code>www/install.lock</code> 后刷新本页。</div>
      <p class="muted">安全提示：确认站点正常运行后，建议删除 <code>install.php</code> 与 <code>install.lock</code>。</p>
    <?php else: ?>
      <?php if ($error !== ''): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
      <?php if ($done): ?>
        <div class="flash ok">建表成功，共执行 <?= count($log) ?> 条语句。</div>
        <ul class="muted" style="font-size:14px;">
          <?php foreach ($log as $line): ?><li><code><?= e($line) ?></code></li><?php endforeach; ?>
        </ul>
        <form method="post">
          <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
          <input type="hidden" name="action" value="lock">
          <button class="btn solid" style="border:none;cursor:pointer;" type="submit">写入 install.lock 并完成安装</button>
        </form>
      <?php else: ?>
        <p>将执行 <code>www/sql/schema.sql</code>：创建 6 张表（users、plans、orders、cards、entitlements、audit_log）并写入种子档位。</p>
        <p class="muted" style="font-size:14px;">所有语句均为 <code>CREATE TABLE IF NOT EXISTS</code> / 幂等种子，重复执行不会破坏已有数据。数据库连接信息来自环境变量，本页不会显示任何密码。</p>
        <form method="post">
          <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
          <input type="hidden" name="action" value="install">
          <button class="btn solid" style="border:none;cursor:pointer;" type="submit">开始建表</button>
        </form>
      <?php endif; ?>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
