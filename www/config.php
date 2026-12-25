<?php
declare(strict_types=1);

/**
 * 全局配置。生产环境用环境变量覆盖默认值，禁止把真实凭证提交进代码库。
 *
 * 优先级：环境变量 > config.secrets.php（本机专用，不入库） > 下面的大众默认值。
 * 服务器上复制 config.secrets.example.php 为 config.secrets.php 并填入真实值。
 */
$defaults = [
    'db' => [
        'host'    => '127.0.0.1',
        'port'    => 9072,
        'name'    => 'blockpivot',
        'user'    => 'blockpivot',
        'pass'    => 'L4S6aEnCTpeXndZD',
        'charset' => 'utf8mb4',
    ],
    'site' => [
        'name'    => 'BlockPivot 方寸枢',
        'tagline' => 'Minecraft 服务器管理与商业化平台',
        'debug'   => false,
    ],
    'security' => [
        // 登录失败锁定
        'max_failed_attempts' => 5,
        'lock_minutes'        => 15,
        // 会话空闲超时（秒）
        'session_idle_timeout'=> 1800,
    ],
    // SMTP 邮箱（网页内嵌发送验证码等）。未配置时邮件发送回退到系统 mail()。
    // 服务器上可在 config.secrets.php 的 mail 段或环境变量 BP_MAIL_* 覆盖。
    'mail' => [
        'host'            => '',
        'port'            => 465,
        'user'            => '',
        'pass'            => '',
        'timeout_seconds' => 10,
    ],
];

// 本机专用覆盖文件（.gitignore 排除，只存在于部署服务器上）
$secretsFile = __DIR__ . '/config.secrets.php';
if (is_file($secretsFile)) {
    $overrides = require $secretsFile;
    if (is_array($overrides)) {
        foreach ($overrides as $section => $values) {
            if (isset($defaults[$section]) && is_array($values)) {
                $defaults[$section] = array_merge($defaults[$section], $values);
            }
        }
    }
}

// 环境变量优先级最高（BP_DB_* / BP_DEBUG）
$envMap = [
    'db.host' => 'BP_DB_HOST', 'db.port' => 'BP_DB_PORT', 'db.name' => 'BP_DB_NAME',
    'db.user' => 'BP_DB_USER', 'db.pass' => 'BP_DB_PASS',
];
foreach ($envMap as $path => $var) {
    $value = getenv($var);
    if ($value !== false && $value !== '') {
        [$section, $key] = explode('.', $path);
        $defaults[$section][$key] = $var === 'BP_DB_PORT' ? (int) $value : $value;
    }
}
// SMTP 环境变量覆盖
foreach (['mail.host' => 'BP_MAIL_HOST', 'mail.port' => 'BP_MAIL_PORT', 'mail.user' => 'BP_MAIL_USER', 'mail.pass' => 'BP_MAIL_PASS', 'mail.timeout_seconds' => 'BP_MAIL_TIMEOUT'] as $path => $var) {
    $value = getenv($var);
    if ($value !== false && $value !== '') {
        $section = explode('.', $path)[0];
        $key = explode('.', $path)[1];
        $defaults[$section][$key] = $var === 'BP_MAIL_PORT' || $var === 'BP_MAIL_TIMEOUT' ? (int) $value : $value;
    }
}
if (getenv('BP_DEBUG') !== false) {
    $defaults['site']['debug'] = getenv('BP_DEBUG') === '1';
}

return $defaults;
