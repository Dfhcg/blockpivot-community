<?php
declare(strict_types=1);

/**
 * 全局配置。生产环境用环境变量覆盖默认值，禁止把真实凭证提交进代码库。
 */
return [
    'db' => [
        'host'    => getenv('BP_DB_HOST') ?: '127.0.0.1',
        'port'    => (int) (getenv('BP_DB_PORT') ?: 3306),
        'name'    => getenv('BP_DB_NAME') ?: 'ser787514201037',
        'user'    => getenv('BP_DB_USER') ?: 'ser787514201037',
        'pass'    => getenv('BP_DB_PASS') ?: 'YjuC2gnUD6LJKxtR',
        'charset' => 'utf8mb4',
    ],
    'site' => [
        'name'    => 'BlockPivot 方寸枢',
        'tagline' => 'Minecraft 服务器管理与商业化平台',
        'debug'   => (getenv('BP_DEBUG') ?: '0') === '1',
    ],
    'security' => [
        // 登录失败锁定
        'max_failed_attempts' => 5,
        'lock_minutes'        => 15,
        // 会话空闲超时（秒）
        'session_idle_timeout'=> 1800,
    ],
];
