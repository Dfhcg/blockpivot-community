<?php
declare(strict_types=1);
/**
 * 发起支付跳转。当前实现「易支付（彩虹聚合）」标准协议；其他网关按注释扩展。
 * 订单状态：order_no 为待支付；支付成功后由 pay_notify.php 异步回调发货。
 */
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
require __DIR__ . '/lib/settings.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = require_login();

$orderNo = (string) ($_GET['order'] ?? '');
if (!preg_match('/^[a-f0-9]{32}$/', $orderNo)) {
    http_response_code(400);
    exit('订单号无效。');
}
$stmt = db()->prepare('SELECT * FROM orders WHERE order_no = ? AND user_id = ?');
$stmt->execute([$orderNo, (int) $user['id']]);
$order = $stmt->fetch();
if (!$order || $order['status'] !== 'pending') {
    http_response_code(404);
    exit('订单不存在或已处理。');
}

$pay = payment_config();
if ($pay['gateway'] === 'none') {
    exit('支付未开放。');
}

if ($pay['gateway'] === 'epay') {
    // 易支付标准：提交表单到网关 submit.php（此处以构造跳转 URL 方式）
    $base = rtrim($pay['notify_url'] !== '' ? dirname($pay['notify_url']) : '', '/');
    // 说明：真实部署时把 SUBMIT_URL 换成你的易支付服务商提交地址
    $submitUrl = $pay['sandbox'] === true ? 'https://pay.example.com/submit.php' : 'https://pay.example.com/submit.php';
    $params = [
        'pid'          => $pay['pid'],
        'type'         => 'alipay',
        'out_trade_no' => $orderNo,
        'notify_url'   => $pay['notify_url'],
        'return_url'   => $pay['return_url'],
        'name'         => 'BlockPivot 档位购买',
        'money'        => number_format($order['amount_cents'] / 100, 2, '.', ''),
    ];
    // 签名：按参数名 ASCII 升序拼接，末尾拼 key 后 md5（易支付约定）
    ksort($params);
    $signStr = '';
    foreach ($params as $k => $v) {
        if ($v === '' || $v === null) continue;
        $signStr .= $k . '=' . $v . '&';
    }
    $signStr = rtrim($signStr, '&');
    $params['sign'] = md5($signStr . $pay['key']);
    $params['sign_type'] = 'MD5';
    $query = http_build_query($params);
    header('Location: ' . $submitUrl . '?' . $query);
    exit;
}

// 其他网关（alipay_f2f 等）在此分支实现各自的签名与跳转
http_response_code(501);
exit('该支付通道尚未实现跳转逻辑，请在 pay_redirect.php 中扩展。');
