<?php
declare(strict_types=1);

/**
 * 注册 / 登录 / 锁定。密码用 password_hash（bcrypt），失败次数超限锁定。
 */
function auth_register(string $username, string $email, string $password): array
{
    $username = trim($username);
    $email = strtolower(trim($email));
    if (!preg_match('/^[A-Za-z0-9_]{3,32}$/', $username)) {
        return [false, '用户名需 3-32 位字母、数字或下划线。'];
    }
    if (!filter_var($email, FILTER_VALIDATE_EMAIL)) {
        return [false, '邮箱格式不正确。'];
    }
    if (strlen($password) < 8) {
        return [false, '密码至少 8 位。'];
    }
    $pdo = db();
    $stmt = $pdo->prepare('SELECT id FROM users WHERE username = ? OR email = ?');
    $stmt->execute([$username, $email]);
    if ($stmt->fetch()) {
        return [false, '用户名或邮箱已被注册。'];
    }
    $pdo->prepare('INSERT INTO users (username, email, password_hash) VALUES (?, ?, ?)')
        ->execute([$username, $email, password_hash($password, PASSWORD_DEFAULT)]);
    audit('user:' . $pdo->lastInsertId(), 'auth.register', $username);
    return [true, '注册成功，请登录。'];
}

function auth_login(string $username, string $password): array
{
    $config = require __DIR__ . '/../config.php';
    $maxAttempts = (int) $config['security']['max_failed_attempts'];
    $lockMinutes = (int) $config['security']['lock_minutes'];

    $stmt = db()->prepare('SELECT * FROM users WHERE username = ? OR email = ?');
    $stmt->execute([trim($username), strtolower(trim($username))]);
    $user = $stmt->fetch();

    if (!$user) {
        return [false, '用户名或密码不正确。'];
    }
    if ($user['status'] !== 'active') {
        return [false, '账户已被停用，请联系管理员。'];
    }
    if ($user['locked_until'] !== null && strtotime($user['locked_until']) > time()) {
        return [false, '失败次数过多，请 ' . ceil((strtotime($user['locked_until']) - time()) / 60) . ' 分钟后再试。'];
    }
    if (!password_verify($password, $user['password_hash'])) {
        $failed = (int) $user['failed_attempts'] + 1;
        if ($failed >= $maxAttempts) {
            db()->prepare('UPDATE users SET failed_attempts = 0, locked_until = DATE_ADD(NOW(), INTERVAL ? MINUTE) WHERE id = ?')
                ->execute([$lockMinutes, $user['id']]);
            audit('user:' . $user['id'], 'auth.locked', $user['username']);
        } else {
            db()->prepare('UPDATE users SET failed_attempts = ? WHERE id = ?')
                ->execute([$failed, $user['id']]);
        }
        return [false, '用户名或密码不正确。'];
    }
    db()->prepare('UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?')
        ->execute([$user['id']]);
    session_regenerate_id(true);
    $_SESSION['user'] = [
        'id'       => (int) $user['id'],
        'username' => $user['username'],
        'role'     => $user['role'],
    ];
    audit('user:' . $user['id'], 'auth.login', $user['username']);
    return [true, '登录成功。'];
}

function auth_logout(): void
{
    $user = current_user();
    if ($user) {
        audit('user:' . $user['id'], 'auth.logout', $user['username']);
    }
    session_unset();
    session_destroy();
}

function entitlement_of(int $userId): ?array
{
    try {
        $stmt = db()->prepare(
            'SELECT e.*, p.name AS plan_name, p.code AS plan_code
             FROM entitlements e JOIN plans p ON p.id = e.plan_id
             WHERE e.user_id = ?'
        );
        $stmt->execute([$userId]);
        return $stmt->fetch() ?: null;
    } catch (PDOException $missing) {
        // 安装未完成（表缺失）时按"未开通"处理，页面可打开并提示先完成安装
        if ($missing->getCode() !== '42S02' && !str_contains($missing->getMessage(), '1146')) {
            throw $missing;
        }
        return null;
    }
}
