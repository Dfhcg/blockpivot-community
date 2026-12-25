<?php
declare(strict_types=1);

/**
 * 邮件发送抽象。默认实现：
 *  - SmtpMailer（内置 socket SMTP，不依赖 PHPMailer 扩展）
 *  - PhpMailMailer（回退到 PHP 系统 mail()）
 */
interface Mailer
{
    /** 发送一封邮件；成功返回 true，失败返回 false（不抛异常，调用方回滚处理）。 */
    public function send(string $to, string $subject, string $body): bool;
}
