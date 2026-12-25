<?php
/** @var string $title */
/** @var array|null $user */
?>
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title><?= e($title) ?> - <?= e($site['name']) ?></title>
<style>
:root { --bg:#0f1420; --panel:#171e2e; --line:#24304a; --text:#e6ecf5; --muted:#93a1b8; --accent:#4f8cff; --accent2:#7c5cff; --ok:#3ecf8e; --warn:#ffb454; }
* { box-sizing:border-box; }
body { margin:0; font:16px/1.65 system-ui,"Segoe UI","Microsoft YaHei",sans-serif; background:var(--bg); color:var(--text); }
a { color:var(--accent); text-decoration:none; }
a:hover { text-decoration:underline; }
.wrap { max-width:1080px; margin:0 auto; padding:0 20px; }
header.site { border-bottom:1px solid var(--line); background:rgba(15,20,32,.9); position:sticky; top:0; backdrop-filter:blur(6px); }
header.site .wrap { display:flex; align-items:center; gap:24px; height:64px; }
.brand { font-weight:700; font-size:18px; color:var(--text); }
.brand span { color:var(--accent); }
nav.main { display:flex; gap:18px; margin-left:auto; align-items:center; }
nav.main a { color:var(--muted); font-size:15px; }
nav.main a:hover { color:var(--text); text-decoration:none; }
.btn { display:inline-block; padding:9px 20px; border-radius:8px; border:1px solid var(--accent); color:var(--accent); font-size:15px; }
.btn:hover { background:rgba(79,140,255,.12); text-decoration:none; }
.btn.solid { background:linear-gradient(135deg,var(--accent),var(--accent2)); color:#fff; border:none; font-weight:600; }
.btn.big { padding:13px 30px; font-size:17px; }
main { padding:48px 0 80px; }
.panel { background:var(--panel); border:1px solid var(--line); border-radius:14px; padding:28px; }
.grid { display:grid; gap:20px; }
.grid.cols3 { grid-template-columns:repeat(auto-fit,minmax(260px,1fr)); }
h1 { font-size:34px; line-height:1.25; margin:0 0 14px; }
h2 { font-size:24px; margin:0 0 18px; }
.muted { color:var(--muted); }
.kicker { color:var(--accent); font-weight:600; letter-spacing:.12em; font-size:13px; text-transform:uppercase; }
table { width:100%; border-collapse:collapse; font-size:15px; }
th,td { text-align:left; padding:10px 12px; border-bottom:1px solid var(--line); }
th { color:var(--muted); font-weight:600; }
label { display:block; margin:14px 0 6px; color:var(--muted); font-size:14px; }
input[type=text],input[type=email],input[type=password],input[type=number] {
  width:100%; padding:11px 13px; border-radius:8px; border:1px solid var(--line);
  background:#0c111c; color:var(--text); font-size:15px;
}
input:focus { outline:2px solid var(--accent); border-color:transparent; }
.flash { padding:12px 16px; border-radius:8px; margin:0 0 18px; font-size:15px; }
.flash.err { background:rgba(255,90,90,.12); border:1px solid rgba(255,90,90,.4); color:#ff9c9c; }
.flash.ok { background:rgba(62,207,142,.1); border:1px solid rgba(62,207,142,.4); color:var(--ok); }
footer.site { border-top:1px solid var(--line); padding:28px 0; color:var(--muted); font-size:14px; }
.price { font-size:30px; font-weight:700; }
.price small { font-size:14px; color:var(--muted); font-weight:400; }
.badge { display:inline-block; padding:2px 10px; border-radius:999px; font-size:13px; border:1px solid var(--line); color:var(--muted); }
.badge.ok { color:var(--ok); border-color:rgba(62,207,142,.4); }
.badge.warn { color:var(--warn); border-color:rgba(255,180,84,.4); }
code { background:#0c111c; padding:2px 8px; border-radius:6px; font-size:14px; }
</style>
</head>
<body>
<header class="site">
  <div class="wrap">
    <a class="brand" href="/"><?= e($site['name']) ?> <span>枢</span></a>
    <nav class="main">
      <a href="/#features">功能</a>
      <a href="/#pricing">价格</a>
      <a href="/redeem.php">卡密兑换</a>
      <?php if ($user): ?>
        <a href="/dashboard.php">控制台</a>
        <a href="/mailbox.php">邮箱<?php
          if (is_file(__DIR__ . '/../lib/mailbox.php')) {
              require_once __DIR__ . '/../lib/db.php';
              require_once __DIR__ . '/../lib/mailbox.php';
              try {
                  $unread = mailbox_unread_count((int) $user['id']);
                  if ($unread > 0) echo ' <span class="badge warn">' . (int) $unread . '</span>';
              } catch (Throwable $ignored) { /* DB not installed yet */ }
          }
        ?></a>
        <span class="badge ok"><?= e($user['username']) ?></span>
        <a href="/logout.php">退出</a>
      <?php else: ?>
        <a href="/login.php">登录</a>
        <a class="btn solid" href="/register.php">注册</a>
      <?php endif; ?>
    </nav>
  </div>
</header>
<main class="wrap">
