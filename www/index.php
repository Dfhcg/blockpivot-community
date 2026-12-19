<?php
declare(strict_types=1);
require __DIR__ . '/lib/db.php';
require __DIR__ . '/lib/security.php';
require __DIR__ . '/lib/plans.php';
bp_session_start();
$config = require __DIR__ . '/config.php';
$site = $config['site'];
$user = current_user();
$plans = plans_all();
$title = '首页';
require __DIR__ . '/views/layout_header.php';
?>

<section style="padding:28px 0 8px;">
  <div class="kicker">MINECRAFT SERVER CONTROL</div>
  <h1>把服务器管理、商业化与机器人生态，<br>收进一块面板。</h1>
  <p class="muted" style="max-width:640px;font-size:18px;">
    BlockPivot 方寸枢是面向 Minecraft 服务器的管理与商业化平台：文件、区块、模组、内网穿透、
    世界备份、QQ 绑定与登录插件、OneBot v11 机器人适配层，按档位逐级开放。
  </p>
  <p style="display:flex;gap:14px;margin-top:26px;">
    <a class="btn solid big" href="/register.php">免费开始</a>
    <a class="btn big" href="#pricing">查看档位</a>
  </p>
</section>

<section id="features" style="padding:56px 0 8px;">
  <h2>核心能力</h2>
  <div class="grid cols3">
    <div class="panel">
      <h3 style="margin-top:0;">文件与区块</h3>
      <p class="muted">浏览器内管理实例文件；区块级扫描、回档与修复，专业版起多核并行。</p>
    </div>
    <div class="panel">
      <h3 style="margin-top:0;">模组与内存</h3>
      <p class="muted">模组启停用改名保护数据；内存按结构化配置调整，受宿主上限约束。</p>
    </div>
    <div class="panel">
      <h3 style="margin-top:0;">内网穿透</h3>
      <p class="muted">免费版 2 条隧道，端口白名单校验；配置由平台下发，token 不落盘。</p>
    </div>
    <div class="panel">
      <h3 style="margin-top:0;">世界备份</h3>
      <p class="muted">流式打包压缩、增量备份、按份数或天数保留，备份文件独立存放。</p>
    </div>
    <div class="panel">
      <h3 style="margin-top:0;">QQ 绑定与登录插件</h3>
      <p class="muted">进服前绑定拦截、游戏内引导页、密码找回；免费版完整开放不衰减。</p>
    </div>
    <div class="panel">
      <h3 style="margin-top:0;">OneBot v11 适配层</h3>
      <p class="muted">把官方机器人事件与 API 双向翻译为 OneBot v11，专业版起提供。</p>
    </div>
  </div>
</section>

<section id="pricing" style="padding:56px 0 8px;">
  <h2>档位与价格</h2>
  <p class="muted">所有档位均含 QQ 绑定、登录插件与密码找回，免费版不做功能裁剪。</p>
  <div class="grid cols3" style="margin-top:22px;">
    <?php foreach ($plans as $plan): ?>
      <div class="panel">
        <div style="display:flex;justify-content:space-between;align-items:baseline;">
          <h3 style="margin:0;"><?= e($plan['name']) ?></h3>
          <?php if ($plan['code'] === 'free'): ?><span class="badge ok">永久免费</span><?php endif; ?>
        </div>
        <p class="price" style="margin:12px 0 4px;">
          <?= $plan['price_cents'] === 0 ? '¥0' : '¥' . number_format($plan['price_cents'] / 100, 0) ?>
          <small>/ <?= $plan['duration_days'] >= 365 ? '长期' : $plan['duration_days'] . ' 天' ?></small>
        </p>
        <p class="muted" style="min-height:72px;"><?= e((string) $plan['description']) ?></p>
        <?php if ($plan['code'] === 'free'): ?>
          <a class="btn" style="width:100%;text-align:center;" href="/register.php">注册即用</a>
        <?php else: ?>
          <a class="btn solid" style="width:100%;text-align:center;" href="/purchase.php?plan=<?= (int) $plan['id'] ?>">立即购买</a>
        <?php endif; ?>
      </div>
    <?php endforeach; ?>
  </div>
</section>

<section style="padding:56px 0 8px;">
  <h2>已有卡密？</h2>
  <p class="muted">登录后在 <a href="/redeem.php">卡密兑换页</a> 输入卡密即可开通对应档位，无需支付流程。</p>
</section>

<?php require __DIR__ . '/views/layout_footer.php'; ?>
