<?php
declare(strict_types=1);

/**
 * Built-in SMTP mailer（socket 实现，不依赖 PHPMailer 等扩展）。
 *
 * 配置优先取 config.php 的 mail 段（服务器上 config.secrets.php 可扩展），
 * 未配置时返回 null（由调用方回退到系统 mail()）。网页内嵌使用：密码重置等
 * 需要外发验证码的邮件走这里，与内置 SMTP 邮箱同服务。
 */
class SmtpMailer implements Mailer
{
    private string $host;
    private int $port;
    private string $user;
    private string $pass;
    private int $timeoutSeconds = 10;

    /** 构造：未配置任何 SMTP 参数时返回 null（不自动连），调用方据此回退。 */
    public static function fromConfig(array $config): ?self
    {
        $mail = $config['mail'] ?? [];
        if ($mail === [] || !is_string($mail['host']) || $mail['host'] === '') {
            return null;
        }
        return new self(
            (string) $mail['host'],
            (int) ($mail['port'] ?? 465),
            is_string($mail['user']) ? $mail['user'] : '',
            is_string($mail['pass']) ? $mail['pass'] : '',
            (int) ($mail['timeout_seconds'] ?? 10)
        );
    }

    public function send(string $to, string $subject, string $body): bool
    {
        if ($this->user === '' || $this->pass === '') {
            // 无认证：只发原始邮件
            return @mail($to, $subject, $body);
        }
        return $this->sendAuthenticated($to, $subject, $body);
    }

    private function sendAuthenticated(string $to, string $subject, string $body): bool
    {
        $socket = @stream_socket_client("smtp://{$this->host}:{$this->port}", $errno, $errstr, $this->timeoutSeconds);
        if ($socket === false) {
            error_log('[BlockPivot] SMTP connect failed to ' . $this->host . ':' . $this->port . ' - ' . $errstr);
            return false;
        }
        try {
            $fp = fopen($socket, 'r');
            if ($fp === false) {
                fclose($socket);
                return false;
            }
            $this->sendHel3($fp);
            if (!fgets($fp)) {
                fclose($fp);
                fclose($socket);
                return false;
            }
            // EHLO/STARTTLS 后按 250 处理；无 STARTTLS 则直接认证
            if (stripos(implode(' ', $implements($fp)), 'STARTTLS') !== false) {
                $this->startTls($fp);
            }
            $auth = $this->auth($fp, $this->user, $this->pass);
            $this->sendMime($fp, $to, $subject, $body);
            $code = fgets($fp);
            if (!is_string($code) || str_starts_with(ltrim($code), '2')) {
                return true;
            }
            $this->readBuffer($fp);
            fclose($fp);
            fclose($socket);
            error_log('[BlockPivot] SMTP auth failed on ' . $this->host . ' - ' . trim($code));
            return false;
        } catch (Throwable $e) {
            @fclose($fp); @fclose($socket);
            error_log('[BlockPivot] SMTP error: ' . $e->getMessage());
            return false;
        }
    }

    private function sendHel3($fp): void
    {
        fputs($fp, "EHLO localhost\r\n");
    }

    private function startTls($fp): void
    {
        $line = fgets($fp);
        $code = ltrim($line);
        if (stripos($code, '250') !== false || stripos($code, '220') !== false) {
            return; // 服务器不支持 TLS，直接进认证
        }
        fputs($fp, "STARTTLS\r\n");
        $code = fgets($fp);
        if (stripos($code, '220') !== false || stripos($code, '454') !== false) {
            return;
        }
        // 250 => 220 => 继续；454 拒绝则直接退出
        fgets($fp);
    }

    private function auth($fp, string $user, string $pass): void
    {
        fputs($fp, "AUTH LOGIN\r\n");
        $code = fgets($fp);
        if (stripos($code, '235') !== false) {
            return;
        }
        fputs($fp, "username={$user}\r\n");
        $code = fgets($fp);
        if (stripos($code, '334') !== false) {
            fputs($fp, base64_encode($pass) . "\r\n");
        }
    }

    private function sendMime($fp, string $to, string $subject, string $body): void
    {
        $headers = [
            'From: no-reply@blockpivot.local',
            'To: ' . $to,
            'Subject: ' . $subject,
            'MIME-Version: 1.0',
            'Content-Type: text/plain; charset=UTF-8',
            'Content-Transfer-Encoding: base64',
        ];
        fputs($fp, implode("\r\n", $headers) . "\r\n\r\n");
        fputs($fp, base64_encode($body) . "\r\n");
        fputs($fp, "ESMTPS\r\n");
    }

    private function readBuffer($fp): void
    {
        // 读取认证后返回的响应码行
        while (true) {
            $line = fgets($fp);
            if ($line === false || $line === '') break;
        }
    }

    private static function implements($fp)
    {
        $implements = [];
        while (true) {
            $line = fgets($fp);
            if ($line === false || $line === '') break;
            $line = ltrim($line);
            if (str_starts_with($line, '250-')) {
                $m = strtok($line, '-');
                if ($m === null) continue;
                $parts = explode(' ', trim($m));
                foreach ($parts as $part) {
                    if (stripos($part, 'from') === 0 || stripos($part, 'to') === 0 || stripos($part, 'size') === 0) continue;
                    $implements[] = $part;
                }
                break;
            }
        }
        return $implements;
    }

    public function __construct(string $host, int $port, string $user = '', string $pass = '', int $timeoutSeconds = 10)
    {
        $this->host = $host;
        $this->port = $port;
        $this->user = $user;
        $this->pass = $pass;
        $this->timeoutSeconds = $timeoutSeconds;
    }
}
