<?php
declare(strict_types=1);

/**
 * 管理员卡密生成（CLI 专用，禁止放到 web 可访问目录）。
 * 用法：php gen_cards.php <plan_code> <数量>
 */
if (PHP_SAPI !== 'cli') {
    http_response_code(403);
    exit('CLI only');
}

require __DIR__ . '/../lib/db.php';
require __DIR__ . '/../lib/plans.php';

$planCode = (string) ($argv[1] ?? '');
$count = (int) ($argv[2] ?? 0);

if (!in_array($planCode, ['pro', 'business'], true) || $count < 1 || $count > 100) {
    fwrite(STDERR, "用法: php gen_cards.php <pro|business> <1-100>\n");
    exit(1);
}

$plan = db()->prepare('SELECT id FROM plans WHERE code = ?');
$plan->execute([$planCode]);
$planId = $plan->fetchColumn();
if (!$planId) {
    fwrite(STDERR, "档位不存在: {$planCode}\n");
    exit(1);
}

$codes = card_generate((int) $planId, $count);
echo "批次生成成功，明文卡密仅显示一次，请立即保存：\n";
foreach ($codes as $code) {
    echo $code, "\n";
}
