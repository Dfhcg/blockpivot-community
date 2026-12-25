<?php
declare(strict_types=1);

/**
 * 本机专用配置模板。复制为 config.secrets.php 并填入真实值。
 * config.secrets.php 已在 .gitignore 中，永远不会被提交。
 */
return [
    'db' => [
        'host' => '127.0.0.1',
        'port' => 3306,
        'name' => '在这里填数据库名',
        'user' => '在这里填数据库用户名',
        'pass' => '在这里填数据库密码',
    ],
    'site' => [
        'debug' => false, // 生产环境保持 false；排查问题时临时改 true
    ],
];
