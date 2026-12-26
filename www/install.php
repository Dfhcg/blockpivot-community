<?php
declare(strict_types=1);

/**
 * 一键安装向导：数据库连接 + 建表 + 内置发件邮箱。
 *
 * 表单填写数据库连接（万岁云等面板预建的库，本向导不 CREATE DATABASE）
 * 与发件邮箱（SMTP，用于给客户注册邮箱发验证码），保存到 config.secrets.php
 * （.gitignore 排除，不入库）。密码框不回显。完成后写入 install.lock 上锁。
 */
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';

bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];

$lockFile = __DIR__ . '/install.lock';
$secretsFile = __DIR__ . '/config.secrets.php';
$locked = file_exists($lockFile);

$log = [];
$error = '';
$done = false;

/** 用表单提交的连接信息做一次真实连接测试（不落盘）。 */
function install_test_connection(array $db): string
{
    try {
        $dsn = sprintf('mysql:host=%s;port=%d;dbname=%s;charset=%s',
            $db['host'], (int) $db['port'], $db['name'], $db['charset'] ?? 'utf8mb4');
        $pdo = new PDO($dsn, $db['user'], $db['pass'], [
            PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_TIMEOUT => 5,
        ]);
        $pdo->query('SELECT 1');
        return '';
    } catch (Throwable $e) {
        $message = $e->getMessage();
        if (str_contains($message, 'Access denied')) {
            return '数据库拒绝访问：用户名或密码不正确。';
        }
        if (str_contains($message, 'Unknown database')) {
            return '数据库不存在：请在主机面板先创建数据库，再回到本页填写库名。';
        }
        if (str_contains($message, 'Connection refused') || str_contains($message, 'timed out')) {
            return '连接不上数据库服务器：检查主机地址与端口，以及 MySQL 是否运行。';
        }
        return '连接失败：' . $message;
    }
}

/** 用表单提交的 SMTP 信息发一封测试邮件（不落盘）。空配置则跳过。 */
function install_test_mail(array $mail, string $to): string
{
    if (($mail['host'] ?? '') === '') {
        return ''; // 未配置发件邮箱：跳过（注册验证码将只投站内邮箱）
    }
    require_once __DIR__ . '/lib/mailer.php';
    require_once __DIR__ . '/lib/smtp.php';
    $smtp = new SmtpMailer(
        (string) $mail['host'],
        (int) ($mail['port'] ?? 465),
        (string) ($mail['user'] ?? ''),
        (string) ($mail['pass'] ?? ''),
        (int) ($mail['timeout_seconds'] ?? 10)
    );
    $ok = $smtp->send($to !== '' ? $to : (string) $mail['user'],
        'BlockPivot 安装测试邮件', '这是一封安装向导发出的测试邮件，收到即说明发件邮箱配置正确。');
    return $ok ? '' : 'SMTP 连接或认证失败：检查服务器地址、端口（465=SSL / 587=STARTTLS）、账号与授权码。';
}

/** 把表单配置写入 config.secrets.php（覆盖已有的 db/mail 段；文件不入库）。 */
function install_write_secrets(array $db, array $mail): string
{
    $existing = [];
    if (is_file($GLOBALS['secretsFile'])) {
        $loaded = require $GLOBALS['secretsFile'];
        if (is_array($loaded)) $existing = $loaded;
    }
    $existing['db'] = [
        'host' => $db['host'], 'port' => (int) $db['port'],
        'name' => $db['name'], 'user' => $db['user'], 'pass' => $db['pass'],
        'charset' => 'utf8mb4',
    ];
    $existing['mail'] = [
        'host' => $mail['host'], 'port' => (int) ($mail['port'] ?? 465),
        'user' => $mail['user'], 'pass' => $mail['pass'],
        'from_name' => $mail['from_name'] ?? 'BlockPivot',
        'timeout_seconds' => 10,
    ];
    $export = "<?php\ndeclare(strict_types=1);\n\n// 本文件由 install.php 生成，含真实凭证；已在 .gitignore 排除，绝不提交。\nreturn " . var_export($existing, true) . ";\n";
    return file_put_contents($GLOBALS['secretsFile'], $export) !== false
        ? '' : '无法写入 config.secrets.php，请检查 www 目录写权限。';
}

/** 执行 schema.sql 中的语句序列。返回失败的语句描述（若有）。 */
function install_run_schema(string $sql, array &$log): string
{
    $statements = array_filter(array_map('trim', explode(';', $sql)), static fn ($s) => $s !== '');
    foreach ($statements as $statement) {
        if (str_starts_with(ltrim($statement), '--')) continue;
        try {
            db()->exec($statement);
        } catch (PDOException $e) {
            // 重复执行时"表已存在"不算失败，继续断点续装
            if (!str_contains($e->getMessage(), '1050') && !str_contains($e->getMessage(), 'already exists')) {
                return $e->getMessage();
            }
        }
        $head = strtok(ltrim($statement), "\r\n") ?: '';
        $log[] = mb_substr($head, 0, 72);
    }
    return '';
}

if ($_SERVER['REQUEST_METHOD'] === 'POST' && !$locked) {
    csrf_check();
    $action = (string) ($_POST['action'] ?? '');

    if ($action === 'install') {
        $db = [
            'host' => trim((string) ($_POST['db_host'] ?? '127.0.0.1')),
            'port' => (int) ($_POST['db_port'] ?? 3306),
            'name' => trim((string) ($_POST['db_name'] ?? '')),
            'user' => trim((string) ($_POST['db_user'] ?? '')),
            'pass' => (string) ($_POST['db_pass'] ?? ''),
            'charset' => 'utf8mb4',
        ];
        $mail = [
            'host' => trim((string) ($_POST['mail_host'] ?? '')),
            'port' => (int) ($_POST['mail_port'] ?? 465),
            'user' => trim((string) ($_POST['mail_user'] ?? '')),
            'pass' => (string) ($_POST['mail_pass'] ?? ''),
            'from_name' => trim((string) ($_POST['mail_from_name'] ?? 'BlockPivot')),
            'timeout_seconds' => 10,
        ];
        if ($db['name'] === '' || $db['user'] === '') {
            $error = '数据库名与用户名必填（主机面板已预建的库）。';
        } else {
            // 1) 真实连接测试（不落盘）
            $error = install_test_connection($db);
            if ($error === '') {
                // 2) SMTP 测试（填了才测；失败阻断并提示，避免装完才发现发不了信）
                $error = install_test_mail($mail, trim((string) ($_POST['mail_test_to'] ?? '')));
                if ($error === '') {
                    // 3) 落盘 secrets
                    $error = install_write_secrets($db, $mail);
                    if ($error === '') {
                        // 4) 建表（用落盘后的配置，走 db()）
                        try {
                            $sql = file_get_contents(__DIR__ . '/sql/schema.sql');
                            if ($sql === false) throw new RuntimeException('无法读取 sql/schema.sql');
                            $schemaError = install_run_schema($sql, $log);
                            if ($schemaError !== '') {
                                $error = '建表中断：' . $schemaError
                                    . '。已建成的表会保留；请按上方提示排查后直接重试安装（幂等续装，不会破坏已有表）。';
                            } else {
                                $done = true;
                                audit('system', 'install.complete', 'database+mail', 'tables=' . count($log));
                            }
                        } catch (Throwable $e) {
                            $message = $e->getMessage();
                            if (str_contains($message, '1215') || str_contains($message, 'foreign key')) {
                                $error = '建表失败（外键约束 1215）：通常是数据库默认字符集不是 utf8mb4。'
                                    . '请在主机面板把数据库默认字符集设为 utf8mb4 后重试；'
                                    . '或先删除该库中已建的半截表（DROP TABLE）再点安装。原始错误：' . $message;
                            } elseif (str_contains($message, '1146') || str_contains($message, "doesn't exist")) {
                                $error = '建表中断：前序表创建失败。建议在面板清空数据库（面板有「清空数据库」按钮）后重新安装。原始错误：' . $message;
                            } else {
                                $error = '建表失败：' . $message;
                            }
                        }
                    }
                }
            }
        }
        if ($error !== '') {
            audit('system', 'install.failed', 'database', $error);
        }
    } elseif ($action === 'lock') {
        if (file_put_contents($lockFile, 'installed at ' . date('c') . "\n") !== false) {
            header('Location: /install.php');
            exit;
        }
        $error = '无法写入 install.lock，请检查目录权限。';
    }
}

$title = '安装向导';
require __DIR__ . '/views/layout_header.php';
?>
<div style="max-width:680px;margin:30px auto;">
  <div class="panel">
    <h2 style="margin-top:0;">安装向导</h2>

    <?php if ($locked): ?>
      <div class="flash ok">已安装并锁定。如需重装，请删除 <code>www/install.lock</code> 后刷新本页。</div>
      <p class="muted">安全提示：确认站点正常运行后，建议删除 <code>install.php</code> 与 <code>install.lock</code>。</p>
    <?php else: ?>
      <?php if ($error !== ''): ?><div class="flash err"><?= e($error) ?></div><?php endif; ?>
      <?php if ($done): ?>
        <div class="flash ok">安装成功：数据库已连接、<?= count($log) ?> 条建表语句已执行、发件邮箱已配置。</div>
        <ul class="muted" style="font-size:14px;">
          <?php foreach ($log as $line): ?><li><code><?= e($line) ?></code></li><?php endforeach; ?>
        </ul>
        <form method="post">
          <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
          <input type="hidden" name="action" value="lock">
          <button class="btn solid" style="border:none;cursor:pointer;" type="submit">写入 install.lock 并完成安装</button>
        </form>
      <?php else: ?>
        <p class="muted" style="font-size:14px;">
          填写主机面板<b>已预建</b>的数据库（本向导不会创建数据库）与发件邮箱。
          提交时会先真实测试连接与 SMTP，全部通过才保存并建表。
          凭证保存到 <code>config.secrets.php</code>（已排除出代码库，密码不回显）。
        </p>
        <form method="post">
          <input type="hidden" name="csrf" value="<?= e(csrf_token()) ?>">
          <input type="hidden" name="action" value="install">

          <h3 style="margin:18px 0 4px;">数据库（面板预建）</h3>
          <label for="db_host">主机地址</label>
          <input id="db_host" type="text" name="db_host" value="127.0.0.1" required>
          <label for="db_port">端口</label>
          <input id="db_port" type="number" name="db_port" value="3306" required min="1" max="65535">
          <label for="db_name">数据库名（面板里显示的库名）</label>
          <input id="db_name" type="text" name="db_name" required maxlength="64" autofocus>
          <label for="db_user">用户名</label>
          <input id="db_user" type="text" name="db_user" required maxlength="64">
          <label for="db_pass">密码</label>
          <input id="db_pass" type="password" name="db_pass" required autocomplete="new-password">

          <h3 style="margin:26px 0 4px;">发件邮箱（给客户注册邮箱发验证码）</h3>
          <p class="muted" style="font-size:13px;margin:4px 0;">
            使用你的邮箱服务商提供的 SMTP 账号（推荐专门注册一个发件账号，如
            <code>noreply@你的域名</code>）。QQ 邮箱/163 等需在邮箱设置里开启 SMTP 并生成「授权码」当密码用。
          </p>
          <label for="mail_host">SMTP 服务器</label>
          <input id="mail_host" type="text" name="mail_host" placeholder="例如 smtp.qq.com / smtp.163.com" maxlength="255">
          <label for="mail_port">端口</label>
          <select id="mail_port" name="mail_port">
            <option value="465">465（SSL，推荐）</option>
            <option value="587">587（STARTTLS）</option>
          </select>
          <label for="mail_user">发件邮箱账号</label>
          <input id="mail_user" type="email" name="mail_user" maxlength="255">
          <label for="mail_pass">授权码 / 密码</label>
          <input id="mail_pass" type="password" name="mail_pass" autocomplete="new-password">
          <label for="mail_from_name">发件人显示名</label>
          <input id="mail_from_name" type="text" name="mail_from_name" value="BlockPivot" maxlength="64">
          <label for="mail_test_to">测试收件邮箱（可选，提交时发一封测试邮件验证）</label>
          <input id="mail_test_to" type="email" name="mail_test_to" maxlength="255" placeholder="填你自己的邮箱，收到测试邮件说明配置成功">

          <p class="muted" style="font-size:13px;">
            SMTP 留空也可以完成安装：验证码会只投递到站内邮箱（用户登录后在「邮箱」页收取）。
          </p>
          <p><button class="btn solid" style="width:100%;border:none;cursor:pointer;" type="submit">测试并安装</button></p>
        </form>
      <?php endif; ?>
    <?php endif; ?>
  </div>
</div>
<?php require __DIR__ . '/views/layout_footer.php'; ?>
