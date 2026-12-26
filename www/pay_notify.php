<?php
declare(strict_types=1);
/**
 * 支付异步回调（notify_url）。校验签名 → 幂等发货 → 回 "success"。
 * 当前实现「易支付」协议；幂等由 order_mark_paid 保证（重复回调不重复发货）。
 */
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
require __DIR__ . '/lib/settings.php';
require __DIR__ . '/lib/mailbox.php';

$pay = payment_config();
$params = $_GET + $_POST;

$outTradeNo = (string) ($params['out_trade_no'] ?? '');
$tradeNo = (string) ($params['trade_no'] ?? '');
$tradeStatus = (string) ($params['trade_status'] ?? '');
$sign = (string) ($params['sign'] ?? '');

if ($outTradeNo === '' || !preg_match('/^[a-f0-9]{32}$/', $outTradeNo)) {
    http_response_code(400);
    exit('bad order');
}

// 校验签名（易支付：去掉 sign/sign_type 后按 ASCII 升序拼接 + key，md5）
if ($pay['gateway'] === 'epay' && $pay['key'] !== '') {
    $verify = $params;
    unset($verify['sign'], $verify['sign_type']);
    ksort($verify);
    $signStr = '';
    foreach ($verify as $k => $v) {
        if ($v === '' || $v === null) continue;
        $signStr .= $k . '=' . $v . '&';
    }
    $signStr = rtrim($signStr, '&');
    $expected = md5($signStr . $pay['key']);
    if (!hash_equals($expected, $sign)) {
        error_log('[BlockPivot] pay_notify sign mismatch for ' . $outTradeNo);
        http_response_code(400);
        exit('sign error');
    }
}

// 仅处理"支付成功"状态；不同网关字段不同，这里兼容常见写法
$paidOk = $tradeStatus === 'TRADE_SUCCESS' || $tradeStatus === 'success'
    || ($params['trade_status'] ?? '') === 'TRADE_FINISHED';
if (!$paidOk) {
    exit('fail');
}

if (order_mark_paid($outTradeNo, $tradeNo, $pay['gateway'])) {
    audit('gateway', 'order.paid', $outTradeNo, 'via:' . $pay['gateway']);
    // 通知买家（站内邮箱兜底）
    $stmt = db()->prepare('SELECT user_id, plan_id FROM orders WHERE order_no = ?');
    $stmt->execute([$outTradeNo]);
    if ($row = $stmt->fetch()) {
        mailbox_deliver((int) $row['user_id'], '订单已支付',
            "订单 {$outTradeNo} 支付成功，档位已开通。", 'billing');
    }
}
echo 'success';
