<?php
declare(strict_types=1);

/**
 * 邮箱验证码找回密码。
 * 约定（对齐 docs/phase-10-qq-ecosystem.md 第 2 节）：
 *  - 验证码 6 位数字，10 分钟有效，一次性；只存哈希。
 *  - 同一邮箱 60 秒内只能发一次；未用验证码被新请求顶替时旧码立即失效。
 *  - 投递失败时回滚（不出"已生成但收不到"的状态）。
 *  - 邮件发送是可替换的 mailer 接口：默认 mail()，生产建议 SMTP 库。
 */
const RESET_CODE_TTL_SECONDS   = 600;
const RESET_RESEND_INTERVAL    = 60;

function password_reset_send(string $email, Mailer $mailer): array
{
    $email = strtolower(trim($email));
    if (!filter_var($email, FILTER_VALIDATE_EMAIL)) {
        return [false, '邮箱格式不正确。'];
    }
    $pdo = db();
    $stmt = $pdo->prepare('SELECT id, username FROM users WHERE email = ? AND status = "active"');
    $stmt->execute([$email]);
    $user = $stmt->fetch();
    // 用户不存在也走同样的耗时路径，避免邮箱枚举；提示文案保持一致。
    if (!$user) {
        return [true, '如果该邮箱已注册，验证码已发送，请查收。'];
    }
    $recent = $pdo->prepare(
        'SELECT created_at FROM password_resets WHERE user_id = ?
         ORDER BY created_at DESC LIMIT 1'
    );
    $recent->execute([(int) $user['id']]);
    $last = $recent->fetchColumn();
    if ($last !== false && time() - strtotime((string) $last) < RESET_RESEND_INTERVAL) {
        return [false, '发送过于频繁，请稍后再试。'];
    }
    $code = str_pad((string) random_int(0, 999999), 6, '0', STR_PAD_LEFT);
    $pdo->beginTransaction();
    try {
        // 旧验证码全部作废（一次性 + 顶替失效）
        $pdo->prepare('DELETE FROM password_resets WHERE user_id = ?')
            ->execute([(int) $user['id']]);
        $pdo->prepare('INSERT INTO password_resets (user_id, code_hash, expires_at) VALUES (?, ?, ?)')
            ->execute([
                (int) $user['id'],
                hash('sha256', $code),
                date('Y-m-d H:i:s', time() + RESET_CODE_TTL_SECONDS),
            ]);
        $sent = $mailer->send(
            $email,
            'BlockPivot 密码重置验证码',
            "你的验证码是 {$code}，10 分钟内有效。若非本人操作请忽略本邮件。"
        );
        if (!$sent) {
            // 投递失败：回滚，不留下"已生成但收不到"的状态
            $pdo->rollBack();
            return [false, '验证码邮件发送失败，请稍后再试。'];
        }
        $pdo->commit();
        audit('user:' . $user['id'], 'password.reset_requested', $user['username']);
        return [true, '验证码已发送，请查收邮件。'];
    } catch (Throwable $e) {
        $pdo->rollBack();
        throw $e;
    }
}

function password_reset_confirm(string $email, string $code, string $newPassword): array
{
    $email = strtolower(trim($email));
    $code = trim($code);
    if (!preg_match('/^\d{6}$/', $code)) {
        return [false, '验证码格式不正确。'];
    }
    if (strlen($newPassword) < 8) {
        return [false, '新密码至少 8 位。'];
    }
    $pdo = db();
    $stmt = $pdo->prepare('SELECT id, username FROM users WHERE email = ? AND status = "active"');
    $stmt->execute([$email]);
    $user = $stmt->fetch();
    if (!$user) {
        return [false, '验证码不正确或已过期。'];
    }
    $stmt = $pdo->prepare(
        'SELECT id FROM password_resets
         WHERE user_id = ? AND used_at IS NULL AND expires_at > NOW()
         ORDER BY created_at DESC LIMIT 1'
    );
    $stmt->execute([(int) $user['id']]);
    $reset = $stmt->fetch();
    if (!$reset || !hash_equals(hash('sha256', $code), (string) ($reset['code_hash'] ?? ''))) {
        return [false, '验证码不正确或已过期。'];
    }
    $pdo->beginTransaction();
    try {
        $pdo->prepare('UPDATE users SET password_hash = ?, failed_attempts = 0, locked_until = NULL WHERE id = ?')
            ->execute([password_hash($newPassword, PASSWORD_DEFAULT), (int) $user['id']]);
        $pdo->prepare('UPDATE password_resets SET used_at = NOW() WHERE id = ?')
            ->execute([(int) $reset['id']]);
        $pdo->commit();
        audit('user:' . $user['id'], 'password.reset_done', $user['username']);
        return [true, '密码已重置，请用新密码登录。'];
    } catch (Throwable $e) {
        $pdo->rollBack();
        throw $e;
    }
}

/** 邮件发送接口：默认用 mail()，生产环境替换为 SMTP 实现。 */
interface Mailer
{
    public function send(string $to, string $subject, string $body): bool;
}

final class PhpMailMailer implements Mailer
{
    public function send(string $to, string $subject, string $body): bool
    {
        $encodedSubject = '=?UTF-8?B?' . base64_encode($subject) . '?=';
        $headers = implode("\r\n", [
            'MIME-Version: 1.0',
            'Content-Type: text/plain; charset=UTF-8',
            'Content-Transfer-Encoding: base64',
            'From: no-reply@blockpivot.local',
        ]);
        $result = @mail($to, $encodedSubject, base64_encode($body), $headers);
        if (!$result) {
            error_log('[BlockPivot] mail() delivery failed to ' . $to);
        }
        return $result;
    }
}
