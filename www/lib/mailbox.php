<?php
declare(strict_types=1);

require __DIR__ . '/db.php';
require __DIR__ . '/security.php';

/**
 * 站内邮箱：系统邮件直接落库，用户登录后在 /mailbox.php 查看与读取。
 * 这是"内置邮箱"的投递通道——不依赖外部 SMTP，注册即有地址
 * （形如 username@blockpivot.internal）。
 */
function mailbox_deliver(int $userId, string $subject, string $body, string $sender = 'system'): bool
{
    if ($userId < 1 || $subject === '' || $body === '') {
        return false;
    }
    $stmt = db()->prepare(
        'INSERT INTO mail_messages (user_id, sender, subject, body) VALUES (?, ?, ?, ?)'
    );
    return $stmt->execute([$userId, mb_substr($sender, 0, 64), mb_substr($subject, 0, 255), $body]);
}

function mailbox_list(int $userId, int $limit = 100): array
{
    $stmt = db()->prepare(
        'SELECT id, sender, subject, body, is_read, created_at
         FROM mail_messages WHERE user_id = ?
         ORDER BY created_at DESC LIMIT ' . max(1, min($limit, 500))
    );
    $stmt->execute([$userId]);
    return $stmt->fetchAll();
}

function mailbox_unread_count(int $userId): int
{
    $stmt = db()->prepare('SELECT COUNT(*) FROM mail_messages WHERE user_id = ? AND is_read = 0');
    $stmt->execute([$userId]);
    return (int) $stmt->fetchColumn();
}

function mailbox_mark_read(int $userId, int $messageId): bool
{
    $stmt = db()->prepare('UPDATE mail_messages SET is_read = 1 WHERE id = ? AND user_id = ?');
    $stmt->execute([$messageId, $userId]);
    return true;
}

function mailbox_address(string $username): string
{
    return $username . '@blockpivot.internal';
}
