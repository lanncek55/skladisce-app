<?php
declare(strict_types=1);
require_once __DIR__ . '/inc/db.php';
require_once __DIR__ . '/inc/auth.php';
$cfg = load_app_config();
if (!empty($cfg['force_https']) && !is_https_request() && !empty($_SERVER['HTTP_HOST'])) {
    $target = 'https://' . $_SERVER['HTTP_HOST'] . ($_SERVER['REQUEST_URI'] ?? '/');
    header('Location: ' . $target, true, 301);
    exit;
}
header('X-Content-Type-Options: nosniff');
header('X-Frame-Options: DENY');
header('Referrer-Policy: same-origin');
header('Cache-Control: no-store, no-cache, must-revalidate');
header('Pragma: no-cache');
$vCss = (int) @filemtime(__DIR__ . '/assets/app.css');
$vBc  = (int) @filemtime(__DIR__ . '/assets/barcode-scanner.js');
$vRec = (int) @filemtime(__DIR__ . '/assets/receipt-scanner.js');
$vQr  = (int) @filemtime(__DIR__ . '/assets/shelf-qr-pdf.js');
$vApp = (int) @filemtime(__DIR__ . '/assets/app.js');
?><!DOCTYPE html>
<html lang="sl">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <title>Skladišče – Spletna izdaja &amp; inventura</title>
    <link rel="stylesheet" href="assets/app.css?v=<?= $vCss ?>">
</head>
<body>
    <div id="appRoot">
        <div class="loading-shell">
            <div class="brand-badge">S</div>
            <p>Nalaganje skladiščnega portala...</p>
        </div>
    </div>

    <div id="modalHost" class="modal-host"></div>
    <div id="toastHost" class="toast-host" aria-live="polite"></div>
    <script src="assets/barcode-scanner.js?v=<?= $vBc ?>" defer></script>
    <script src="assets/receipt-scanner.js?v=<?= $vRec ?>" defer></script>
    <script src="assets/shelf-qr-pdf.js?v=<?= $vQr ?>" defer></script>
    <script src="assets/app.js?v=<?= $vApp ?>" defer></script>
</body>
</html>
