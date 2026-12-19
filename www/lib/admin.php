<?php
declare(strict_types=1);

/**
 * 管理后台守卫与统计查询。
 */
function require_admin(): array
{
    $user = require_login();
    if (($user['role'] ?? '') !== 'admin') {
        http_response_code(403);
        exit('仅平台管理员可访问。');
    }
    return $user;
}

function admin_stats(): array
{
    $pdo = db();
    return [
        'users_total'   => (int) $pdo->query('SELECT COUNT(*) FROM users')->fetchColumn(),
        'users_today'   => (int) $pdo->query('SELECT COUNT(*) FROM users WHERE created_at >= CURDATE()')->fetchColumn(),
        'orders_paid'   => (int) $pdo->query('SELECT COUNT(*) FROM orders WHERE status = "paid"')->fetchColumn(),
        'orders_pending'=> (int) $pdo->query('SELECT COUNT(*) FROM orders WHERE status = "pending"')->fetchColumn(),
        'revenue_cents' => (int) $pdo->query('SELECT COALESCE(SUM(amount_cents),0) FROM orders WHERE status = "paid"')->fetchColumn(),
        'cards_unused'  => (int) $pdo->query('SELECT COUNT(*) FROM cards WHERE status = "unused"')->fetchColumn(),
        'cards_used'    => (int) $pdo->query('SELECT COUNT(*) FROM cards WHERE status = "used"')->fetchColumn(),
    ];
}
