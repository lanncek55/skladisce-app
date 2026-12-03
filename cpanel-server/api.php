<?php
declare(strict_types=1);

header('Content-Type: application/json; charset=utf-8');
header('Cache-Control: no-store, no-cache, must-revalidate, max-age=0');
header('X-Content-Type-Options: nosniff');

function json_ok(array $data = [], int $status = 200): never
{
    http_response_code($status);
    echo json_encode(array_merge(['ok' => true], $data), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function json_error(string $message, int $status = 400, array $extra = []): never
{
    http_response_code($status);
    echo json_encode(array_merge(['ok' => false, 'error' => $message], $extra), JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function read_json_body(): array
{
    $raw = file_get_contents('php://input');
    if (!is_string($raw) || trim($raw) === '') {
        return [];
    }
    $decoded = json_decode($raw, true);
    if (!is_array($decoded)) {
        json_error('Neveljavna JSON zahteva.', 400);
    }
    return $decoded;
}

function iso_with_seq(int $seq): string
{
    $msTotal = (int) round(microtime(true) * 1000) + $seq;
    return gmdate('Y-m-d\TH:i:s', (int) floor($msTotal / 1000)) . sprintf('.%03dZ', $msTotal % 1000);
}

require_once __DIR__ . '/inc/db.php';
require_once __DIR__ . '/inc/auth.php';
require_once __DIR__ . '/inc/sync.php';

try {
    $cfg    = load_app_config();
    if (!empty($cfg['force_https']) && !is_https_request()) {
        json_error('Za dostop do API je obvezen varen HTTPS.', 403);
    }
    $pdo    = get_pdo($cfg);
    $method = strtoupper((string) ($_SERVER['REQUEST_METHOD'] ?? 'GET'));
    $action = trim((string) ($_GET['action'] ?? ''));

    // --- 1. JAVNI KONČNI TOČKI: HEALTH & PRVA NASTAVITEV ---
    if ($action === 'health' && $method === 'GET') {
        $meta = get_sync_meta_info($pdo);
        json_ok([
            'needsSetup' => !has_any_users($pdo),
            'serverTime' => iso_now(),
            'version'    => '2.0-cpanel',
            'dbVersion'  => $meta['dbVersion'],
            'hashHex'    => $meta['hashHex'],
        ]);
    }

    if ($action === 'setup' && $method === 'POST') {
        if (has_any_users($pdo)) {
            json_error('Začetni skrbnik je že ustvarjen. Za dostop se prijavi.', 403);
        }
        $body     = read_json_body();
        $username = trim((string) ($body['username'] ?? ''));
        $display  = trim((string) ($body['displayName'] ?? '')) ?: $username;
        $password = (string) ($body['password'] ?? '');

        if (!preg_match('/^[A-Za-z0-9_.\-]{3,32}$/', $username)) {
            json_error('Uporabniško ime naj vsebuje 3–32 znakov (črke, številke, _ . -).', 400);
        }
        if (strlen($password) < 8) {
            json_error('Geslo mora biti dolgo vsaj 8 znakov.', 400);
        }

        $now  = iso_now();
        $hash = password_hash($password, PASSWORD_DEFAULT);
        $stmt = $pdo->prepare(
            'INSERT INTO users (username, display_name, password_hash, role, is_active, created_at, last_login_at)
             VALUES (?, ?, ?, ?, 1, ?, ?)'
        );
        $stmt->execute([$username, $display, $hash, 'admin', $now, $now]);
        $uid  = (int) $pdo->lastInsertId();
        $uRow = $pdo->query("SELECT * FROM users WHERE id = {$uid}")->fetch();

        $csrf = login_session_for_user($cfg, $uRow);
        json_ok([
            'user'      => sanitize_user_row($uRow),
            'csrfToken' => $csrf,
            'syncMeta'  => get_sync_meta_info($pdo),
        ], 201);
    }

    // --- 2. PRIJAVA & ODJAVA ---
    if ($action === 'login' && $method === 'POST') {
        $body     = read_json_body();
        $username = trim((string) ($body['username'] ?? ''));
        $password = (string) ($body['password'] ?? '');
        $mode     = trim((string) ($body['mode'] ?? 'session')); // 'session' | 'token'
        $ip       = get_client_ip();

        if ($username === '' || $password === '') {
            json_error('Vnesi uporabniško ime in geslo.', 400);
        }

        if (is_rate_limited($pdo, $cfg, $ip, $username)) {
            json_error('Preveč neuspešnih poskusov prijave. Počakaj 15 minut.', 429);
        }

        $stmt = $pdo->prepare('SELECT * FROM users WHERE LOWER(username) = LOWER(?) LIMIT 1');
        $stmt->execute([$username]);
        $uRow = $stmt->fetch();

        $ok = $uRow && ((int) $uRow['is_active']) === 1 && password_verify($password, (string) $uRow['password_hash']);
        record_login_attempt($pdo, $ip, $username, (bool) $ok);

        if (!$ok) {
            json_error('Napačno uporabniško ime ali geslo (ali onemogočen račun).', 401);
        }

        $now = iso_now();
        $upd = $pdo->prepare('UPDATE users SET last_login_at = ? WHERE id = ?');
        $upd->execute([$now, (int) $uRow['id']]);
        $uRow['last_login_at'] = $now;

        $syncMeta = get_sync_meta_info($pdo);
        if ($mode === 'token') {
            $deviceId   = trim((string) ($body['deviceId'] ?? 'apk'));
            $deviceName = trim((string) ($body['deviceName'] ?? 'Android Skladišče'));
            $token      = create_api_token($pdo, $cfg, (int) $uRow['id'], $deviceId, $deviceName);
            json_ok([
                'token'    => $token,
                'user'     => sanitize_user_row($uRow),
                'syncMeta' => $syncMeta,
            ]);
        }

        $csrf = login_session_for_user($cfg, $uRow);
        json_ok([
            'user'      => sanitize_user_row($uRow),
            'csrfToken' => $csrf,
            'syncMeta'  => $syncMeta,
        ]);
    }

    if ($action === 'logout' && $method === 'POST') {
        $bearer = extract_bearer_token();
        if ($bearer !== null && $bearer !== '') {
            revoke_bearer_token($pdo, $bearer);
        }
        start_hardened_session($cfg);
        $_SESSION = [];
        if (ini_get('session.use_cookies')) {
            $p = session_get_cookie_params();
            setcookie(session_name(), '', time() - 42000, $p['path'], $p['domain'], (bool) $p['secure'], (bool) $p['httponly']);
        }
        session_destroy();
        json_ok(['message' => 'Uspešna odjava.']);
    }

    // --- 3. AVTENTIKACIJA ZA VSE PREOSTALE KONČNE TOČKE ---
    $body = ($method === 'POST' || $method === 'PUT' || $method === 'DELETE') ? read_json_body() : [];

    if ($action === 'me' && $method === 'GET') {
        $auth  = require_auth($pdo, $cfg, false, false);
        $items = build_inventory_view($pdo);
        $low   = 0;
        foreach ($items as $it) {
            if (!empty($it['isLowStock'])) {
                $low++;
            }
        }
        $mixedCnt = (int) $pdo->query('SELECT COUNT(*) FROM mixed_boxes')->fetchColumn();

        json_ok([
            'user'       => $auth['user'],
            'csrfToken'  => $auth['authType'] === 'session' ? get_csrf_token() : null,
            'syncMeta'   => get_sync_meta_info($pdo),
            'needsSetup' => false,
            'counts'     => [
                'articles'   => count($items),
                'lowStock'   => $low,
                'mixedBoxes' => $mixedCnt,
            ],
        ]);
    }

    if ($action === 'change_password' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, false, true, $body);
        $cur  = (string) ($body['currentPassword'] ?? '');
        $new  = (string) ($body['newPassword'] ?? '');

        if (strlen($new) < 8) {
            json_error('Novo geslo mora biti dolgo vsaj 8 znakov.', 400);
        }

        $stmt = $pdo->prepare('SELECT password_hash FROM users WHERE id = ?');
        $stmt->execute([$auth['user']['id']]);
        $hash = (string) $stmt->fetchColumn();
        if (!password_verify($cur, $hash)) {
            json_error('Trenutno geslo ni pravilno.', 400);
        }

        $upd = $pdo->prepare('UPDATE users SET password_hash = ? WHERE id = ?');
        $upd->execute([password_hash($new, PASSWORD_DEFAULT), $auth['user']['id']]);
        json_ok(['message' => 'Geslo je posodobljeno.']);
    }

    if ($action === 'inventory' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $warehouses = $pdo->query('SELECT * FROM warehouses ORDER BY is_default DESC, name ASC')->fetchAll();
        $whOut = array_map(fn($w) => [
            'id'        => (string) $w['id'],
            'name'      => (string) $w['name'],
            'isStore'   => ((int) $w['is_store']) === 1,
            'isDefault' => ((int) $w['is_default']) === 1,
            'colorHex'  => (string) $w['color_hex'],
        ], $warehouses);

        json_ok([
            'items'      => build_inventory_view($pdo),
            'warehouses' => $whOut,
            'syncMeta'   => get_sync_meta_info($pdo),
        ]);
    }

    // --- 4. SPLETNA IZDAJA BLAGA (ATOMICNA TRANSAKCIJA) ---
    if ($action === 'dispatch' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, false, true, $body);
        $reqItems  = is_array($body['items'] ?? null) ? $body['items'] : [];
        $receiptNo = trim((string) ($body['receiptNo'] ?? ''));
        $baseNote  = trim((string) ($body['note'] ?? ''));

        if (empty($reqItems)) {
            json_error('Seznam za izdajo je prazen.', 400);
        }

        $actor     = $auth['user']['username'];
        $deviceTag = 'WEB:' . $actor;
        $now       = iso_now();
        $prefix    = $receiptNo !== '' ? "Spletna izdaja #{$receiptNo}" : 'Spletna izdaja';
        if ($baseNote !== '') {
            $prefix .= " ({$baseNote})";
        }

        $dispatchedSummary = [];
        $pdo->beginTransaction();
        try {
            $stmtArt     = $pdo->prepare('SELECT * FROM articles WHERE sku = ?');
            $stmtStocks  = $pdo->prepare('SELECT * FROM stock_locations WHERE sku = ? ORDER BY is_primary DESC, count DESC, id ASC');
            $stmtStockId = $pdo->prepare('SELECT * FROM stock_locations WHERE id = ?');
            $stmtUpdSt   = $pdo->prepare('UPDATE stock_locations SET count = ?, last_updated = ? WHERE id = ?');
            $stmtInsLog  = $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
            );

            $seq = 0;
            foreach ($reqItems as $req) {
                if (!is_array($req)) {
                    continue;
                }
                $rawCode = trim((string) ($req['sku'] ?? $req['code'] ?? ''));
                $qty  = max(1, (int) ($req['qty'] ?? 1));
                $mode = trim((string) ($req['mode'] ?? 'complete_set')); // 'complete_set' | 'location'

                if ($rawCode === '') {
                    throw new InvalidArgumentException('Manjka šifra artikla (SKU) ali črtna koda.');
                }
                $sku = resolve_sku_or_barcode($pdo, $rawCode);
                $stmtArt->execute([$sku]);
                $art = $stmtArt->fetch();
                if (!$art) {
                    throw new InvalidArgumentException("Artikel {$rawCode} ne obstaja v bazi strežnika.");
                }
                $boxTotal = max(1, (int) $art['box_total']);

                if ($mode === 'location') {
                    $targetId = trim((string) ($req['stockId'] ?? ''));
                    if ($targetId === '') {
                        $bNum  = max(1, (int) ($req['boxNum'] ?? 1));
                        $shelf = trim((string) ($req['shelf'] ?? ''));
                        if ($shelf === '') {
                            throw new InvalidArgumentException("Manjka lokacija/polica za artikel {$sku}.");
                        }
                        $targetId = build_stock_id($sku, $bNum, $shelf);
                    }
                    $stmtStockId->execute([$targetId]);
                    $stRow = $stmtStockId->fetch();
                    if (!$stRow || (string) $stRow['sku'] !== $sku) {
                        throw new InvalidArgumentException("Lokacija za artikel {$sku} ni bila najdena.");
                    }
                    $avail = (int) $stRow['count'];
                    if ($avail < $qty) {
                        throw new InvalidArgumentException("Premalo zaloge za {$art['name']} ({$sku}) na polici {$stRow['shelf']}: na voljo {$avail}, zahtevano {$qty}.");
                    }
                    $newCount = $avail - $qty;
                    $stmtUpdSt->execute([$newCount, $now, (string) $stRow['id']]);

                    $seq++;
                    $tsValid = iso_with_seq($seq);
                    $bNum    = max(1, (int) $stRow['box_num']);
                    $shelf   = (string) $stRow['shelf'];
                    $dk      = build_log_dedup_key($tsValid, $sku, $bNum, $shelf, 'out', -$qty, $deviceTag);
                    $stmtInsLog->execute([
                        $dk,
                        $sku,
                        (string) $art['name'],
                        $bNum,
                        $shelf,
                        'out',
                        -$qty,
                        $newCount,
                        "{$prefix} – Šk.{$bNum} iz {$shelf} (-{$qty} kos, preostalo {$newCount})",
                        $deviceTag,
                        $actor,
                        $tsValid,
                    ]);
                    $dispatchedSummary[] = "{$sku} ({$art['name']}) x{$qty} [{$shelf}]";
                } else {
                    // Izdaja popolnega kompleta (vse škatle 1..boxTotal)
                    $stmtStocks->execute([$sku]);
                    $stocks = $stmtStocks->fetchAll();

                    // Preveri zadostnost vseh škatel za komplet
                    for ($b = 1; $b <= $boxTotal; $b++) {
                        $sumBox = 0;
                        foreach ($stocks as $s) {
                            if ((int) $s['box_num'] === $b) {
                                $sumBox += max(0, (int) $s['count']);
                            }
                        }
                        if ($sumBox < $qty) {
                            throw new InvalidArgumentException("Premalo popolnih kompletov za {$art['name']} ({$sku}): škatla {$b}/{$boxTotal} ima {$sumBox} kos, zahtevano {$qty}.");
                        }
                    }

                    $picks = [];
                    for ($b = 1; $b <= $boxTotal; $b++) {
                        $remaining = $qty;
                        foreach ($stocks as $idx => $s) {
                            if ((int) $s['box_num'] !== $b || (int) $s['count'] <= 0 || $remaining <= 0) {
                                continue;
                            }
                            $take     = min((int) $s['count'], $remaining);
                            $remaining -= $take;
                            $newCount = (int) $s['count'] - $take;
                            $stocks[$idx]['count'] = $newCount;
                            $stmtUpdSt->execute([$newCount, $now, (string) $s['id']]);

                            $seq++;
                            $tsValid = iso_with_seq($seq);
                            $shelf   = (string) $s['shelf'];
                            $dk      = build_log_dedup_key($tsValid, $sku, $b, $shelf, 'out', -$take, $deviceTag);
                            $stmtInsLog->execute([
                                $dk,
                                $sku,
                                (string) $art['name'],
                                $b,
                                $shelf,
                                'out',
                                -$take,
                                $newCount,
                                "{$prefix} – Šk.{$b}/{$boxTotal} iz {$shelf} (-{$take}x, preostalo {$newCount})",
                                $deviceTag,
                                $actor,
                                $tsValid,
                            ]);
                            $picks[] = "Šk.{$b}: {$take}x {$shelf}";
                        }
                    }
                    $dispatchedSummary[] = "{$sku} ({$art['name']}) x{$qty} [" . implode(', ', $picks) . ']';
                }
            }

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
        } catch (InvalidArgumentException $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            json_error($e->getMessage(), 400);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }

        json_ok([
            'dispatchedCount' => count($dispatchedSummary),
            'summary'         => $dispatchedSummary,
            'receiptNo'       => $receiptNo,
            'items'           => build_inventory_view($pdo),
            'syncMeta'        => $meta,
        ]);
    }

    // --- 5. SPLETNA INVENTURA (USKLADITEV STANJA) ---
    if ($action === 'audit_apply' && $method === 'POST') {
        $auth    = require_auth($pdo, $cfg, false, true, $body);
        $entries = is_array($body['entries'] ?? null) ? $body['entries'] : [];
        $note    = trim((string) ($body['note'] ?? ''));

        if (empty($entries)) {
            json_error('Ni preštetih postavk za inventurno uskladitev.', 400);
        }

        $actor     = $auth['user']['username'];
        $deviceTag = 'WEB:' . $actor;
        $now       = iso_now();
        $changed   = 0;

        $pdo->beginTransaction();
        try {
            $stmtArt     = $pdo->prepare('SELECT * FROM articles WHERE sku = ?');
            $stmtStockId = $pdo->prepare('SELECT * FROM stock_locations WHERE id = ?');
            $stmtInsLog  = $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
            );

            $seq = 0;
            foreach ($entries as $e) {
                if (!is_array($e)) {
                    continue;
                }
                $sku          = trim((string) ($e['sku'] ?? ''));
                $shelf        = trim((string) ($e['shelf'] ?? '')) ?: 'Brez lokacije';
                $boxNum       = max(1, (int) ($e['boxNum'] ?? 1));
                $countedCount = max(0, (int) ($e['countedCount'] ?? 0));
                $stockId      = trim((string) ($e['stockId'] ?? '')) ?: build_stock_id($sku, $boxNum, $shelf);

                if ($sku === '') {
                    continue;
                }
                $stmtArt->execute([$sku]);
                $art = $stmtArt->fetch();
                $itemName = $art ? (string) $art['name'] : "Artikel {$sku}";

                $stmtStockId->execute([$stockId]);
                $existing  = $stmtStockId->fetch();
                $bookCount = $existing ? max(0, (int) $existing['count']) : 0;
                $diff      = $countedCount - $bookCount;
                $wh        = $existing ? (string) $existing['warehouse'] : (trim((string) ($e['warehouse'] ?? '')) ?: infer_warehouse_from_shelf($shelf));
                $isPrimary = $existing ? (int) $existing['is_primary'] : 1;

                if ($existing && $diff === 0) {
                    continue;
                }

                db_upsert($pdo, 'stock_locations', [
                    'id'           => $stockId,
                    'sku'          => $sku,
                    'box_num'      => $boxNum,
                    'shelf'        => $shelf,
                    'warehouse'    => $wh,
                    'box_id'       => $existing['box_id'] ?? null,
                    'count'        => $countedCount,
                    'is_primary'   => $isPrimary,
                    'last_updated' => $now,
                ], ['id']);

                $seq++;
                $tsValid = iso_with_seq($seq);
                $sign    = $diff > 0 ? "+{$diff}" : (string) $diff;
                $extraNote = $note !== '' ? " | {$note}" : '';
                $dk      = build_log_dedup_key($tsValid, $sku, $boxNum, $shelf, 'adjust', $diff, $deviceTag);
                $stmtInsLog->execute([
                    $dk,
                    $sku,
                    $itemName,
                    $boxNum,
                    $shelf,
                    'adjust',
                    $diff,
                    $countedCount,
                    "Inventura (splet): knjižno {$bookCount}, prešteto {$countedCount}, razlika {$sign}{$extraNote}",
                    $deviceTag,
                    $actor,
                    $tsValid,
                ]);
                $changed++;
            }

            $meta = $changed > 0 ? bump_server_sync_meta($pdo, $actor) : get_sync_meta_info($pdo);
            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }

        json_ok([
            'adjustedCount' => $changed,
            'items'         => build_inventory_view($pdo),
            'syncMeta'      => $meta,
        ]);
    }

    // --- 6. DNEVNIK PREMIKOV ---
    if ($action === 'logs' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $q     = trim((string) ($_GET['q'] ?? ''));
        $type  = trim((string) ($_GET['type'] ?? 'all'));
        $limit = max(1, min(500, (int) ($_GET['limit'] ?? 200)));

        $where  = [];
        $params = [];
        if ($type !== '' && $type !== 'all') {
            $where[]  = 'change_type = ?';
            $params[] = $type;
        }
        if ($q !== '') {
            $where[]  = '(LOWER(sku) LIKE LOWER(?) OR LOWER(item_name) LIKE LOWER(?) OR LOWER(note) LIKE LOWER(?) OR LOWER(shelf) LIKE LOWER(?) OR LOWER(user_name) LIKE LOWER(?))';
            $like     = '%' . $q . '%';
            $params[] = $like;
            $params[] = $like;
            $params[] = $like;
            $params[] = $like;
            $params[] = $like;
        }

        $sql = 'SELECT * FROM logs';
        if (!empty($where)) {
            $sql .= ' WHERE ' . implode(' AND ', $where);
        }
        $sql .= " ORDER BY timestamp DESC, id DESC LIMIT {$limit}";

        $stmt = $pdo->prepare($sql);
        $stmt->execute($params);
        $rows = $stmt->fetchAll();

        $out = array_map(fn($l) => [
            'id'           => (int) $l['id'],
            'sku'          => (string) $l['sku'],
            'itemName'     => (string) $l['item_name'],
            'boxNum'       => (int) $l['box_num'],
            'shelf'        => (string) $l['shelf'],
            'changeType'   => (string) $l['change_type'],
            'changeAmount' => (int) $l['change_amount'],
            'resultingQty' => (int) $l['resulting_qty'],
            'note'         => (string) $l['note'],
            'deviceId'     => (string) $l['device_id'],
            'userName'     => (string) $l['user_name'],
            'timestamp'    => (string) $l['timestamp'],
        ], $rows);

        json_ok(['logs' => $out, 'syncMeta' => get_sync_meta_info($pdo)]);
    }

    // --- 7. SINHRONIZACIJA ZA ANDROID APK (OFFLINE -> ONLINE PUSH & PULL) ---
    if ($action === 'sync_status' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $meta = get_sync_meta_info($pdo);
        $artCount = (int) $pdo->query('SELECT COUNT(*) FROM articles')->fetchColumn();
        json_ok([
            'dbVersion'     => $meta['dbVersion'],
            'stateHash'     => $meta['stateHash'],
            'hashHex'       => $meta['hashHex'],
            'serverTime'    => $meta['serverTime'],
            'lastSyncAt'    => $meta['lastSyncAt'],
            'articlesCount' => $artCount,
        ]);
    }

    if ($action === 'sync' && $method === 'POST') {
        $auth  = require_auth($pdo, $cfg, false, true, $body);
        $actor = $auth['user']['username'];
        $stats = merge_sync_payload($pdo, $body, $actor);
        $full  = build_sync_payload($pdo, false);

        json_ok([
            'mergeStats' => [
                'addedArticles'     => $stats['addedArticles'],
                'updatedRecords'    => $stats['updatedRecords'],
                'addedLogs'         => $stats['addedLogs'],
                'mixedBoxes'        => $stats['mixedBoxes'],
                'replenishments'    => $stats['replenishments'],
                'receivingSessions' => $stats['receivingSessions'],
            ],
            'serverTime' => iso_now(),
            'syncMeta'   => $stats['syncMeta'],
            'payload'    => $full,
        ]);
    }

    // --- 8. SKRBNIŠKE FUNKCIJE (UPORABNIKI, ŽETONI, VARNOSTNE KOPIJE) ---
    if ($action === 'admin_users' && $method === 'GET') {
        require_auth($pdo, $cfg, true, false);
        $users = array_map('sanitize_user_row', $pdo->query('SELECT * FROM users ORDER BY id ASC')->fetchAll());
        $tokRows = $pdo->query(
            'SELECT t.id, t.user_id, t.device_id, t.device_name, t.created_at, t.last_used_at, t.expires_at, t.revoked, u.username, u.display_name
             FROM api_tokens t
             JOIN users u ON u.id = t.user_id
             ORDER BY t.id DESC
             LIMIT 100'
        )->fetchAll();
        $tokens = array_map(fn($t) => [
            'id'          => (int) $t['id'],
            'userId'      => (int) $t['user_id'],
            'username'    => (string) $t['username'],
            'displayName' => (string) $t['display_name'],
            'deviceId'    => (string) $t['device_id'],
            'deviceName'  => (string) $t['device_name'],
            'createdAt'   => (string) $t['created_at'],
            'lastUsedAt'  => $t['last_used_at'],
            'expiresAt'   => (string) $t['expires_at'],
            'revoked'     => ((int) $t['revoked']) === 1,
        ], $tokRows);

        json_ok(['users' => $users, 'tokens' => $tokens]);
    }

    if ($action === 'admin_create_user' && $method === 'POST') {
        require_auth($pdo, $cfg, true, true, $body);
        $username = trim((string) ($body['username'] ?? ''));
        $display  = trim((string) ($body['displayName'] ?? '')) ?: $username;
        $password = (string) ($body['password'] ?? '');
        $role     = trim((string) ($body['role'] ?? 'staff'));
        if (!in_array($role, ['admin', 'staff'], true)) {
            $role = 'staff';
        }
        if (!preg_match('/^[A-Za-z0-9_.\-]{3,32}$/', $username)) {
            json_error('Uporabniško ime naj vsebuje 3–32 veljavnih znakov.', 400);
        }
        if (strlen($password) < 8) {
            json_error('Geslo mora biti dolgo vsaj 8 znakov.', 400);
        }

        $chk = $pdo->prepare('SELECT COUNT(*) FROM users WHERE LOWER(username) = LOWER(?)');
        $chk->execute([$username]);
        if ((int) $chk->fetchColumn() > 0) {
            json_error('Uporabnik s tem imenom že obstaja.', 409);
        }

        $now  = iso_now();
        $stmt = $pdo->prepare(
            'INSERT INTO users (username, display_name, password_hash, role, is_active, created_at) VALUES (?, ?, ?, ?, 1, ?)'
        );
        $stmt->execute([$username, $display, password_hash($password, PASSWORD_DEFAULT), $role, $now]);
        $uid  = (int) $pdo->lastInsertId();
        $uRow = $pdo->query("SELECT * FROM users WHERE id = {$uid}")->fetch();
        json_ok(['user' => sanitize_user_row($uRow)], 201);
    }

    if ($action === 'admin_update_user' && $method === 'POST') {
        $auth   = require_auth($pdo, $cfg, true, true, $body);
        $targetId = (int) ($body['userId'] ?? 0);
        if ($targetId <= 0) {
            json_error('Manjka userId.', 400);
        }
        $stmt = $pdo->prepare('SELECT * FROM users WHERE id = ?');
        $stmt->execute([$targetId]);
        $target = $stmt->fetch();
        if (!$target) {
            json_error('Uporabnik ne obstaja.', 404);
        }

        $newDisplay  = isset($body['displayName']) ? trim((string) $body['displayName']) : (string) $target['display_name'];
        $newRole     = isset($body['role']) && in_array($body['role'], ['admin', 'staff'], true) ? (string) $body['role'] : (string) $target['role'];
        $newActive   = isset($body['isActive']) ? (!empty($body['isActive']) ? 1 : 0) : (int) $target['is_active'];
        $newPassword = (string) ($body['newPassword'] ?? '');

        if ($targetId === $auth['user']['id'] && ($newActive === 0 || $newRole !== 'admin')) {
            json_error('Sebi ne moreš odvzeti skrbniške vloge ali deaktivirati svojega računa.', 400);
        }

        if ($newPassword !== '' && strlen($newPassword) < 8) {
            json_error('Novo geslo mora biti dolgo vsaj 8 znakov.', 400);
        }

        if ($newPassword !== '') {
            $upd = $pdo->prepare('UPDATE users SET display_name = ?, role = ?, is_active = ?, password_hash = ? WHERE id = ?');
            $upd->execute([$newDisplay ?: $target['username'], $newRole, $newActive, password_hash($newPassword, PASSWORD_DEFAULT), $targetId]);
        } else {
            $upd = $pdo->prepare('UPDATE users SET display_name = ?, role = ?, is_active = ? WHERE id = ?');
            $upd->execute([$newDisplay ?: $target['username'], $newRole, $newActive, $targetId]);
        }

        // Če račun onemogočimo, takoj prekličemo vse njegove aktivne API žetone
        if ($newActive === 0) {
            $pdo->prepare('UPDATE api_tokens SET revoked = 1 WHERE user_id = ?')->execute([$targetId]);
        }

        $updatedRow = $pdo->query("SELECT * FROM users WHERE id = {$targetId}")->fetch();
        json_ok(['user' => sanitize_user_row($updatedRow)]);
    }

    if ($action === 'admin_revoke_token' && $method === 'POST') {
        require_auth($pdo, $cfg, true, true, $body);
        $tokenId = (int) ($body['tokenId'] ?? 0);
        if ($tokenId <= 0) {
            json_error('Manjka tokenId.', 400);
        }
        $pdo->prepare('UPDATE api_tokens SET revoked = 1 WHERE id = ?')->execute([$tokenId]);
        json_ok(['message' => 'Žeton naprave preklican.']);
    }

    if ($action === 'backup_download' && $method === 'GET') {
        require_auth($pdo, $cfg, true, false);
        $payload = build_sync_payload($pdo, true);
        if (!empty($_GET['download'])) {
            $fname = 'skladisce-backup-' . gmdate('Y-m-d') . '.json';
            header('Content-Disposition: attachment; filename="' . $fname . '"');
        }
        http_response_code(200);
        echo json_encode($payload, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
        exit;
    }

    if ($action === 'admin_import_backup' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, true, true, $body);
        $backupPayload = isset($body['payload']) && is_array($body['payload']) ? $body['payload'] : $body;
        if (empty($backupPayload['articles']) && empty($backupPayload['stockLocations'])) {
            json_error('JSON ne vsebuje artiklov ali zalog.', 400);
        }
        $stats = merge_sync_payload($pdo, $backupPayload, $auth['user']['username']);
        json_ok([
            'mergeStats' => $stats,
            'syncMeta'   => $stats['syncMeta'],
        ]);
    }

    // --- 7. NADZORNA PLOŠČA (DASHBOARD) ---
    if ($action === 'dashboard' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        json_ok(get_dashboard_summary($pdo));
    }

    // --- 8. UREJANJE ARTIKLOV IN ZALOG ---
    if ($action === 'article_save' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, false, true, $body);
        $sku  = trim((string) ($body['sku'] ?? ''));
        $name = trim((string) ($body['name'] ?? ''));
        if ($sku === '' || strlen($sku) > 64) {
            json_error('Šifra artikla (SKU) mora imeti 1–64 znakov.', 400);
        }
        if ($name === '') {
            json_error('Ime artikla je obvezno.', 400);
        }

        $category     = trim((string) ($body['category'] ?? '')) ?: 'Splošno';
        $boxTotal     = max(1, min(99, (int) ($body['boxTotal'] ?? 1)));
        $minQuantity  = max(0, (int) ($body['minQuantity'] ?? 0));
        $shelfCap     = max(0, (int) ($body['shelfCapacity'] ?? 0));
        $shelfLoc     = trim((string) ($body['shelfLocation'] ?? ''));
        $categoryType = trim((string) ($body['categoryType'] ?? '')) ?: 'furniture';
        $primaryWh    = trim((string) ($body['primaryWarehouse'] ?? ''));
        $unit         = trim((string) ($body['unit'] ?? '')) ?: 'kos';
        $notes        = trim((string) ($body['notes'] ?? ''));
        $now          = iso_now();
        $actor        = $auth['user']['username'];

        $pdo->beginTransaction();
        try {
            db_upsert($pdo, 'articles', [
                'sku'               => $sku,
                'name'              => substr($name, 0, 190),
                'category'          => substr($category, 0, 100),
                'box_total'         => $boxTotal,
                'min_quantity'      => $minQuantity,
                'shelf_capacity'    => $shelfCap,
                'shelf_location'    => substr($shelfLoc, 0, 120),
                'category_type'     => substr($categoryType, 0, 32),
                'primary_warehouse' => substr($primaryWh, 0, 64),
                'unit'              => substr($unit, 0, 32),
                'notes'             => $notes,
                'last_updated'      => $now,
            ], ['sku']);

            $initShelf = trim((string) ($body['initialShelf'] ?? ''));
            $initCount = isset($body['initialCount']) ? max(0, (int) $body['initialCount']) : null;
            if ($initShelf !== '' && $initCount !== null) {
                $initWh = trim((string) ($body['initialWarehouse'] ?? '')) ?: infer_warehouse_from_shelf($initShelf);
                $stmtGetSt = $pdo->prepare('SELECT count FROM stock_locations WHERE id = ?');
                $stmtInsLog = $pdo->prepare(
                    'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
                );
                for ($b = 1; $b <= $boxTotal; $b++) {
                    $sid = build_stock_id($sku, $b, $initShelf);
                    $stmtGetSt->execute([$sid]);
                    $exCount = $stmtGetSt->fetchColumn();
                    $newCount = ($exCount !== false ? (int) $exCount : 0) + $initCount;
                    db_upsert($pdo, 'stock_locations', [
                        'id'           => $sid,
                        'sku'          => $sku,
                        'box_num'      => $b,
                        'shelf'        => $initShelf,
                        'warehouse'    => $initWh,
                        'box_id'       => null,
                        'count'        => $newCount,
                        'is_primary'   => 1,
                        'last_updated' => $now,
                    ], ['id']);
                    if ($initCount > 0) {
                        $tsValid = iso_with_seq($b);
                        $dk = build_log_dedup_key($tsValid, $sku, $b, $initShelf, 'in', $initCount, "WEB:{$actor}");
                        $stmtInsLog->execute([
                            $dk,
                            $sku,
                            substr($name, 0, 190),
                            $b,
                            $initShelf,
                            'in',
                            $initCount,
                            $newCount,
                            "Začetna zaloga prek spleta (+{$initCount})",
                            "WEB:{$actor}",
                            $actor,
                            $tsValid,
                        ]);
                    }
                }
            }

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
            json_ok(['sku' => $sku, 'syncMeta' => $meta]);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }
    }

    if ($action === 'article_delete' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, true, true, $body);
        $sku  = trim((string) ($body['sku'] ?? ''));
        if ($sku === '') {
            json_error('Manjka šifra artikla (SKU).', 400);
        }
        $stmtArt = $pdo->prepare('SELECT name FROM articles WHERE sku = ?');
        $stmtArt->execute([$sku]);
        $artName = $stmtArt->fetchColumn();
        if ($artName === false) {
            json_error("Artikel {$sku} ne obstaja.", 404);
        }

        $actor = $auth['user']['username'];
        $now   = iso_now();
        $pdo->beginTransaction();
        try {
            $pdo->prepare('DELETE FROM stock_locations WHERE sku = ?')->execute([$sku]);
            $pdo->prepare('DELETE FROM article_barcodes WHERE sku = ?')->execute([$sku]);
            $pdo->prepare('DELETE FROM replenishment_list WHERE sku = ?')->execute([$sku]);
            $pdo->prepare('DELETE FROM articles WHERE sku = ?')->execute([$sku]);

            $dk = build_log_dedup_key($now, $sku, 1, '', 'delete', 0, "WEB:{$actor}");
            $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, 1, ?, ?, 0, 0, ?, ?, ?, ?)'
            )->execute([
                $dk,
                $sku,
                (string) $artName,
                '',
                'delete',
                'Artikel izbrisan prek spletnega portala',
                "WEB:{$actor}",
                $actor,
                $now,
            ]);

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
            json_ok(['sku' => $sku, 'syncMeta' => $meta]);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }
    }

    if ($action === 'stock_adjust' && $method === 'POST') {
        $auth    = require_auth($pdo, $cfg, false, true, $body);
        $rawCode = trim((string) ($body['sku'] ?? $body['code'] ?? ''));
        $reqSid  = trim((string) ($body['stockId'] ?? ''));
        $boxNum  = max(1, (int) ($body['boxNum'] ?? 1));
        $shelf   = trim((string) ($body['shelf'] ?? ''));
        $note    = trim((string) ($body['note'] ?? ''));

        $pdo->beginTransaction();
        try {
            $stmtSt = $pdo->prepare('SELECT * FROM stock_locations WHERE id = ?');
            $existing = false;
            if ($reqSid !== '') {
                $stmtSt->execute([$reqSid]);
                $existing = $stmtSt->fetch();
            }

            if ($existing) {
                $sku    = (string) $existing['sku'];
                $boxNum = max(1, (int) $existing['box_num']);
                $shelf  = $shelf !== '' ? $shelf : (string) $existing['shelf'];
                $sid    = (string) $existing['id'];
            } else {
                if ($rawCode === '' || $shelf === '') {
                    throw new InvalidArgumentException('Manjka šifra artikla (SKU) ali polica.');
                }
                $sku = resolve_sku_or_barcode($pdo, $rawCode);
                $sid = build_stock_id($sku, $boxNum, $shelf);
                $stmtSt->execute([$sid]);
                $existing = $stmtSt->fetch();
            }

            $stmtArt = $pdo->prepare('SELECT name FROM articles WHERE sku = ?');
            $stmtArt->execute([$sku]);
            $artName = $stmtArt->fetchColumn();
            if ($artName === false) {
                throw new InvalidArgumentException("Artikel {$sku} ne obstaja.");
            }

            $oldCount = $existing ? (int) $existing['count'] : 0;
            $wh = trim((string) ($body['warehouse'] ?? ''))
                ?: ($existing ? (string) $existing['warehouse'] : infer_warehouse_from_shelf($shelf));

            if (array_key_exists('setCount', $body) && $body['setCount'] !== null && $body['setCount'] !== '') {
                $newCount = max(0, (int) $body['setCount']);
                $delta    = $newCount - $oldCount;
                $cType    = 'adjust';
            } else {
                $delta = (int) ($body['delta'] ?? 0);
                if ($delta === 0) {
                    throw new InvalidArgumentException('Sprememba zaloge (delta) ne sme biti 0.');
                }
                $newCount = $oldCount + $delta;
                if ($newCount < 0) {
                    throw new InvalidArgumentException("Premalo zaloge na polici {$shelf} (na voljo {$oldCount}).");
                }
                $cType = $delta > 0 ? 'in' : 'out';
            }

            $isPrimary = $existing ? (int) $existing['is_primary'] : 0;
            if (!$existing) {
                $chkP = $pdo->prepare('SELECT COUNT(*) FROM stock_locations WHERE sku = ? AND box_num = ? AND is_primary = 1');
                $chkP->execute([$sku, $boxNum]);
                $isPrimary = ((int) $chkP->fetchColumn() === 0) ? 1 : 0;
            }

            $now   = iso_now();
            $actor = $auth['user']['username'];
            db_upsert($pdo, 'stock_locations', [
                'id'           => $sid,
                'sku'          => $sku,
                'box_num'      => $boxNum,
                'shelf'        => $shelf,
                'warehouse'    => $wh,
                'box_id'       => $existing ? ($existing['box_id'] ?: null) : null,
                'count'        => $newCount,
                'is_primary'   => $isPrimary,
                'last_updated' => $now,
            ], ['id']);

            $logNote = $note !== '' ? $note : "Spletna sprememba zaloge ({$oldCount} -> {$newCount})";
            $dk = build_log_dedup_key($now, $sku, $boxNum, $shelf, $cType, $delta, "WEB:{$actor}");
            $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
            )->execute([
                $dk,
                $sku,
                (string) $artName,
                $boxNum,
                $shelf,
                $cType,
                $delta,
                $newCount,
                $logNote,
                "WEB:{$actor}",
                $actor,
                $now,
            ]);

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
            json_ok([
                'stockId'  => $sid,
                'sku'      => $sku,
                'oldCount' => $oldCount,
                'newCount' => $newCount,
                'syncMeta' => $meta,
            ]);
        } catch (InvalidArgumentException $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            json_error($e->getMessage(), 400);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }
    }

    if ($action === 'stock_move' && $method === 'POST') {
        $auth    = require_auth($pdo, $cfg, false, true, $body);
        $fromId  = trim((string) ($body['fromStockId'] ?? ''));
        $toShelf = trim((string) ($body['toShelf'] ?? ''));
        $qty     = max(1, (int) ($body['qty'] ?? 1));
        $note    = trim((string) ($body['note'] ?? ''));

        if ($fromId === '' || $toShelf === '') {
            json_error('Manjka izvorna lokacija ali ciljna polica.', 400);
        }

        $pdo->beginTransaction();
        try {
            $stmtSt = $pdo->prepare('SELECT * FROM stock_locations WHERE id = ?');
            $stmtSt->execute([$fromId]);
            $src = $stmtSt->fetch();
            if (!$src) {
                throw new InvalidArgumentException('Izvorna lokacija ne obstaja.');
            }
            $srcCount = (int) $src['count'];
            if ($srcCount < $qty) {
                throw new InvalidArgumentException("Premalo zaloge za premik (na voljo {$srcCount}, zahtevano {$qty}).");
            }

            $sku    = (string) $src['sku'];
            $boxNum = max(1, (int) $src['box_num']);
            $boxId  = !empty($src['box_id']) ? (string) $src['box_id'] : null;
            $toWh   = trim((string) ($body['toWarehouse'] ?? '')) ?: infer_warehouse_from_shelf($toShelf);
            $destId = build_stock_id($sku, $boxNum, $toShelf, $boxId);
            if ($destId === $fromId) {
                throw new InvalidArgumentException('Izvorna in ciljna polica sta enaki.');
            }

            $stmtArt = $pdo->prepare('SELECT name FROM articles WHERE sku = ?');
            $stmtArt->execute([$sku]);
            $artName = (string) ($stmtArt->fetchColumn() ?: $sku);

            $stmtSt->execute([$destId]);
            $dest = $stmtSt->fetch();
            $destOld = $dest ? (int) $dest['count'] : 0;
            $destNew = $destOld + $qty;
            $srcNew  = $srcCount - $qty;
            $now     = iso_now();
            $actor   = $auth['user']['username'];

            $pdo->prepare('UPDATE stock_locations SET count = ?, last_updated = ? WHERE id = ?')
                ->execute([$srcNew, $now, $fromId]);

            db_upsert($pdo, 'stock_locations', [
                'id'           => $destId,
                'sku'          => $sku,
                'box_num'      => $boxNum,
                'shelf'        => $toShelf,
                'warehouse'    => $toWh,
                'box_id'       => $boxId,
                'count'        => $destNew,
                'is_primary'   => $dest ? (int) $dest['is_primary'] : 0,
                'last_updated' => $now,
            ], ['id']);

            $moveLoc  = "{$src['shelf']} ➔ {$toShelf}";
            $moveNote = $note !== '' ? $note : "Premik {$qty} kos (Šk.{$boxNum}): {$moveLoc}";
            $dk = build_log_dedup_key($now, $sku, $boxNum, $moveLoc, 'move', $qty, "WEB:{$actor}");
            $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
            )->execute([
                $dk,
                $sku,
                $artName,
                $boxNum,
                $moveLoc,
                'move',
                $qty,
                $destNew,
                $moveNote,
                "WEB:{$actor}",
                $actor,
                $now,
            ]);

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
            json_ok([
                'fromStockId' => $fromId,
                'toStockId'   => $destId,
                'movedQty'    => $qty,
                'srcCount'    => $srcNew,
                'destCount'   => $destNew,
                'syncMeta'    => $meta,
            ]);
        } catch (InvalidArgumentException $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            json_error($e->getMessage(), 400);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }
    }

    // --- 9. ČRTNE KODE ---
    if ($action === 'barcodes' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $rows = $pdo->query(
            'SELECT b.barcode, b.sku, b.box_num, b.label, b.created_at, a.name AS article_name, a.box_total
             FROM article_barcodes b
             LEFT JOIN articles a ON a.sku = b.sku
             ORDER BY b.created_at DESC'
        )->fetchAll();
        $items = array_map(fn($r) => [
            'barcode'     => (string) $r['barcode'],
            'sku'         => (string) $r['sku'],
            'boxNum'      => (int) $r['box_num'],
            'label'       => (string) $r['label'],
            'createdAt'   => (string) $r['created_at'],
            'articleName' => $r['article_name'] !== null ? (string) $r['article_name'] : null,
            'boxTotal'    => $r['box_total'] !== null ? (int) $r['box_total'] : 1,
        ], $rows);
        json_ok(['items' => $items]);
    }

    if ($action === 'barcode_pair' && $method === 'POST') {
        $auth    = require_auth($pdo, $cfg, false, true, $body);
        $barcode = trim((string) ($body['barcode'] ?? ''));
        $sku     = trim((string) ($body['sku'] ?? ''));
        $boxNum  = max(1, (int) ($body['boxNum'] ?? 1));
        $label   = substr(trim((string) ($body['label'] ?? '')), 0, 120);

        if ($barcode === '' || strlen($barcode) > 128) {
            json_error('Črtna koda mora vsebovati 1–128 znakov.', 400);
        }
        if ($sku === '') {
            json_error('Manjka šifra artikla (SKU).', 400);
        }

        $stmtArt = $pdo->prepare('SELECT sku FROM articles WHERE sku = ?');
        $stmtArt->execute([$sku]);
        if (!$stmtArt->fetch()) {
            json_error("Artikel {$sku} ne obstaja v bazi strežnika.", 404);
        }

        $now = iso_now();
        db_upsert($pdo, 'article_barcodes', [
            'barcode'    => $barcode,
            'sku'        => $sku,
            'box_num'    => $boxNum,
            'label'      => $label,
            'created_at' => $now,
        ], ['barcode']);
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok([
            'item' => [
                'barcode'   => $barcode,
                'sku'       => $sku,
                'boxNum'    => $boxNum,
                'label'     => $label,
                'createdAt' => $now,
            ],
            'syncMeta' => $meta,
        ]);
    }

    if ($action === 'barcode_unpair' && $method === 'POST') {
        $auth    = require_auth($pdo, $cfg, false, true, $body);
        $barcode = trim((string) ($body['barcode'] ?? ''));
        if ($barcode === '') {
            json_error('Manjka črtna koda.', 400);
        }
        $pdo->prepare('DELETE FROM article_barcodes WHERE barcode = ?')->execute([$barcode]);
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok(['barcode' => $barcode, 'syncMeta' => $meta]);
    }

    // --- 10. POLICE, DOPOLNITEV & MEŠANE ŠKATLE ---
    if ($action === 'replenishments' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $rows = $pdo->query(
            "SELECT * FROM replenishment_list ORDER BY CASE WHEN status = 'pending' THEN 0 ELSE 1 END, created_at DESC, id DESC"
        )->fetchAll();
        $items = array_map(fn($r) => [
            'id'              => (int) $r['id'],
            'sku'             => (string) $r['sku'],
            'name'            => (string) $r['name'],
            'neededQty'       => (int) $r['needed_qty'],
            'currentShelfQty' => (int) $r['current_shelf_qty'],
            'targetShelf'     => (string) $r['target_shelf'],
            'warehouse'       => (string) $r['warehouse'],
            'sourceLocation'  => (string) $r['source_location'],
            'boxId'           => $r['box_id'],
            'status'          => (string) $r['status'],
            'transferredQty'  => (int) $r['transferred_qty'],
            'createdAt'       => (string) $r['created_at'],
            'completedAt'     => $r['completed_at'],
        ], $rows);
        json_ok(['items' => $items]);
    }

    if ($action === 'replenishment_add' && $method === 'POST') {
        $auth        = require_auth($pdo, $cfg, false, true, $body);
        $rawCode     = trim((string) ($body['sku'] ?? $body['code'] ?? ''));
        $neededQty   = max(1, (int) ($body['neededQty'] ?? 1));
        $targetShelf = trim((string) ($body['targetShelf'] ?? '')) ?: 'Prodajne police';
        $warehouse   = trim((string) ($body['warehouse'] ?? '')) ?: infer_warehouse_from_shelf($targetShelf);

        if ($rawCode === '') {
            json_error('Manjka šifra artikla (SKU) ali črtna koda.', 400);
        }
        $sku = resolve_sku_or_barcode($pdo, $rawCode);
        $stmtArt = $pdo->prepare('SELECT name FROM articles WHERE sku = ?');
        $stmtArt->execute([$sku]);
        $artName = $stmtArt->fetchColumn();
        if ($artName === false) {
            json_error("Artikel {$rawCode} ne obstaja.", 404);
        }

        $stmtSrc = $pdo->prepare('SELECT shelf, count, box_id FROM stock_locations WHERE sku = ? AND count > 0 ORDER BY count DESC LIMIT 1');
        $stmtSrc->execute([$sku]);
        $srcRow = $stmtSrc->fetch();
        $srcLoc = $srcRow ? "{$srcRow['shelf']} ({$srcRow['count']} kos)" : 'Ni zaloge v skladišču';

        $stmtCur = $pdo->prepare('SELECT SUM(count) FROM stock_locations WHERE sku = ? AND shelf = ?');
        $stmtCur->execute([$sku, $targetShelf]);
        $curShelfQty = (int) ($stmtCur->fetchColumn() ?: 0);

        $now = iso_now();
        $pdo->prepare(
            'INSERT INTO replenishment_list (sku, name, needed_qty, current_shelf_qty, target_shelf, warehouse, source_location, box_id, status, transferred_qty, created_at)
             VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?)'
        )->execute([
            $sku,
            (string) $artName,
            $neededQty,
            $curShelfQty,
            substr($targetShelf, 0, 120),
            substr($warehouse, 0, 64),
            substr($srcLoc, 0, 140),
            $srcRow && !empty($srcRow['box_id']) ? (string) $srcRow['box_id'] : null,
            'pending',
            $now,
        ]);
        $id   = (int) $pdo->lastInsertId();
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok([
            'item' => [
                'id'              => $id,
                'sku'             => $sku,
                'name'            => (string) $artName,
                'neededQty'       => $neededQty,
                'currentShelfQty' => $curShelfQty,
                'targetShelf'     => $targetShelf,
                'warehouse'       => $warehouse,
                'sourceLocation'  => $srcLoc,
                'status'          => 'pending',
                'transferredQty'  => 0,
                'createdAt'       => $now,
            ],
            'syncMeta' => $meta,
        ], 201);
    }

    if ($action === 'replenishment_complete' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, false, true, $body);
        $id   = (int) ($body['id'] ?? 0);
        if ($id <= 0) {
            json_error('Manjka ID zahteve za dopolnitev.', 400);
        }
        $stmt = $pdo->prepare('SELECT * FROM replenishment_list WHERE id = ?');
        $stmt->execute([$id]);
        $row = $stmt->fetch();
        if (!$row) {
            json_error('Zahteva za dopolnitev ne obstaja.', 404);
        }
        $transferred = isset($body['transferredQty']) ? max(0, (int) $body['transferredQty']) : (int) $row['needed_qty'];
        $now = iso_now();
        $pdo->prepare("UPDATE replenishment_list SET status = 'completed', transferred_qty = ?, completed_at = ? WHERE id = ?")
            ->execute([$transferred, $now, $id]);
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok(['id' => $id, 'syncMeta' => $meta]);
    }

    if ($action === 'replenishment_clear' && $method === 'POST') {
        $auth = require_auth($pdo, $cfg, false, true, $body);
        $stmt = $pdo->prepare("DELETE FROM replenishment_list WHERE status = 'completed'");
        $stmt->execute();
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok(['cleared' => $stmt->rowCount(), 'syncMeta' => $meta]);
    }

    if ($action === 'mixed_boxes' && $method === 'GET') {
        require_auth($pdo, $cfg, false, false);
        $rows = $pdo->query('SELECT * FROM mixed_boxes ORDER BY updated_at DESC')->fetchAll();
        $items = array_map(fn($r) => [
            'boxId'      => (string) $r['box_id'],
            'boxNumber'  => (string) $r['box_number'],
            'warehouse'  => (string) $r['warehouse'],
            'shelf'      => (string) $r['shelf'],
            'notes'      => (string) $r['notes'],
            'totalItems' => (int) $r['total_items'],
            'items'      => json_decode((string) $r['items_json'], true) ?: [],
            'createdAt'  => (string) $r['created_at'],
            'updatedAt'  => (string) $r['updated_at'],
        ], $rows);
        json_ok(['items' => $items]);
    }

    if ($action === 'warehouse_add' && $method === 'POST') {
        $auth  = require_auth($pdo, $cfg, true, true, $body);
        $name  = trim((string) ($body['name'] ?? ''));
        $rawId = trim((string) ($body['id'] ?? ''));
        if ($name === '') {
            json_error('Ime skladišča je obvezno.', 400);
        }
        $slugSource = $rawId !== '' ? $rawId : $name;
        $slug = strtr(mb_strtolower($slugSource, 'UTF-8'), ['č' => 'c', 'š' => 's', 'ž' => 'z', 'ć' => 'c', 'đ' => 'd']);
        $slug = trim(preg_replace('/[^a-z0-9_-]+/', '-', $slug), '-_');
        $slug = substr($slug, 0, 32);
        if (strlen($slug) < 2) {
            json_error('ID skladišča mora vsebovati vsaj 2 veljavna znaka.', 400);
        }
        $color = trim((string) ($body['colorHex'] ?? '#38bdf8'));
        if (!preg_match('/^#[0-9A-Fa-f]{6}$/', $color)) {
            $color = '#38bdf8';
        }
        $isStore = !empty($body['isStore']) ? 1 : 0;
        db_upsert($pdo, 'warehouses', [
            'id'         => $slug,
            'name'       => substr($name, 0, 140),
            'is_store'   => $isStore,
            'is_default' => 0,
            'color_hex'  => $color,
        ], ['id']);
        $meta = bump_server_sync_meta($pdo, $auth['user']['username']);
        json_ok(['warehouse' => ['id' => $slug, 'name' => $name, 'isStore' => $isStore === 1, 'colorHex' => $color], 'syncMeta' => $meta], 201);
    }

    // --- 11. ADMIN NAPREDNO (DEMO PODATKI, VARNOSTNI DNEVNIK, PREKLIC ŽETONOV) ---
    if ($action === 'admin_seed_demo' && $method === 'POST') {
        $auth  = require_auth($pdo, $cfg, true, true, $body);
        $actor = $auth['user']['username'];
        $now   = iso_now();

        $defaultWhs = [
            ['id' => 'trgovina', 'name' => 'Prodajalna (Police)', 'is_store' => 1, 'is_default' => 1, 'color_hex' => '#38bdf8'],
            ['id' => 'zgornje',  'name' => 'Zgornje skladišče (Soft)', 'is_store' => 0, 'is_default' => 1, 'color_hex' => '#10b981'],
            ['id' => 'spodnje',  'name' => 'Spodnje skladišče (Pohištvo)', 'is_store' => 0, 'is_default' => 1, 'color_hex' => '#f59e0b'],
        ];
        $demoArticles = [
            ['3600123', 'Vrtni stol MELLBY jeklo/tekstilen črna', 'Vrtno pohištvo', 1, 4, 'kos', 'furniture', 'spodnje', 'Enodelni stol, zložljiv', [[1, 'Regal A-01', 12, 'spodnje']]],
            ['3600456', 'Vrtna miza SANDVIG Š82xD140 siva', 'Vrtno pohištvo', 1, 2, 'kos', 'furniture', 'spodnje', 'Zadnji kos na zalogi', [[1, 'Regal A-03', 1, 'spodnje']]],
            ['3651003', 'Garderobna omara TARP 3 vrata bela', 'Pohištvo', 3, 1, 'garnitura', 'furniture', 'spodnje', 'Velika omara 150x200 cm, 3 škatle', [[1, 'Regal G-01 (ogrodje)', 3, 'spodnje'], [2, 'Regal G-02 (police)', 3, 'spodnje'], [3, 'Regal G-03 (vrata z ogledalom)', 3, 'spodnje']]],
            ['3698710', 'Posteljni okvir ABILD 160x200 hrast', 'Vzmetnice & Nadvložki', 2, 2, 'garnitura', 'furniture', 'spodnje', '2 cela kompleta, 3x Box 1/2 je viška', [[1, 'Regal P-01 (vzglavje)', 5, 'spodnje'], [2, 'Regal P-02 (okvir & stranice)', 2, 'spodnje']]],
            ['3618930', 'Predalnik LIMFJORDEN 4 predali bela', 'Pohištvo', 2, 2, 'garnitura', 'furniture', 'spodnje', 'Škatla 1/2 razdeljena na P-04 in P-09 rezervo', [[1, 'Regal P-04 (ogrodje)', 4, 'spodnje'], [1, 'Regal P-09 (rezerva)', 2, 'spodnje'], [2, 'Regal P-05 (predali)', 6, 'spodnje']]],
            ['3670619', 'DIVERSES', 'Splošno', 1, 2, 'kos', 'soft', 'zgornje', 'Pomožni artikel za račune', [[1, 'Regal D-01', 8, 'zgornje']]],
            ['3601370', 'Zložljiv stol VOEL žamet temno siva', 'Stoli & Mize', 1, 2, 'kos', 'soft', 'zgornje', 'Zložljivi stoli (Zgornje skladišče)', [[1, 'Regal S-01', 6, 'zgornje']]],
            ['3600634', 'Računalniška miza HALSTED 60x120 črna', 'Pohištvo', 1, 1, 'kos', 'furniture', 'spodnje', 'Pisarniške in računalniške mize', [[1, 'Regal M-02', 4, 'spodnje']]],
            ['3680079', 'Gaming stol RANDRUP črno umetno usnje/mr', 'Pohištvo', 1, 1, 'kos', 'furniture', 'spodnje', 'Gaming stoli v škatlah', [[1, 'Regal S-04', 3, 'spodnje']]],
            ['3600628', 'Klubska mizica RANDERUP Ø47 črna', 'Pohištvo', 1, 2, 'kos', 'furniture', 'spodnje', 'Klubske mizice', [[1, 'Regal M-05', 5, 'spodnje']]],
            ['3650044', 'Pisarniška miza ASTRUP 60x120 črna', 'Mize & Pisarna', 1, 2, 'kos', 'furniture', 'spodnje', 'Desk ASTRUP 60x120 black', [[1, 'Regal M-01', 4, 'spodnje']]],
            ['3640447', 'Miza MARSTRAND 50x100 hrast', 'Mize & Pisarna', 1, 2, 'kos', 'furniture', 'spodnje', 'Desk MARSTRAND 50x100 n.oak', [[1, 'Regal M-03', 3, 'spodnje']]],
            ['3690176', 'Gaming miza LINDHOLM z LED črna', 'Mize & Pisarna', 1, 2, 'kos', 'furniture', 'spodnje', 'Gaming desk LINDHOLM w/LED black', [[1, 'Regal M-04', 2, 'spodnje']]],
        ];
        $demoBarcodes = [
            ['5708294360123', '3600123', 1, 'Glavni EAN-13'],
            ['5708294365003', '3651003', 1, 'TARP Škatla 1/3'],
            ['5708294361893', '3618930', 1, 'LIMFJORDEN EAN'],
        ];

        $pdo->beginTransaction();
        try {
            foreach ($defaultWhs as $w) {
                db_upsert($pdo, 'warehouses', $w, ['id']);
            }
            foreach ($demoArticles as $da) {
                [$sku, $name, $cat, $bTotal, $minQ, $unit, $cType, $pWh, $notes, $boxes] = $da;
                db_upsert($pdo, 'articles', [
                    'sku'               => $sku,
                    'name'              => $name,
                    'category'          => $cat,
                    'box_total'         => $bTotal,
                    'min_quantity'      => $minQ,
                    'shelf_capacity'    => 0,
                    'shelf_location'    => $boxes[0][1] ?? '',
                    'category_type'     => $cType,
                    'primary_warehouse' => $pWh,
                    'unit'              => $unit,
                    'notes'             => $notes,
                    'last_updated'      => $now,
                ], ['sku']);
                foreach ($boxes as $idx => [$bNum, $shelf, $cnt, $wh]) {
                    db_upsert($pdo, 'stock_locations', [
                        'id'           => build_stock_id($sku, $bNum, $shelf),
                        'sku'          => $sku,
                        'box_num'      => $bNum,
                        'shelf'        => $shelf,
                        'warehouse'    => $wh,
                        'box_id'       => null,
                        'count'        => $cnt,
                        'is_primary'   => $idx === 0 ? 1 : 0,
                        'last_updated' => $now,
                    ], ['id']);
                }
            }
            foreach ($demoBarcodes as [$bc, $sku, $bNum, $lbl]) {
                db_upsert($pdo, 'article_barcodes', [
                    'barcode'    => $bc,
                    'sku'        => $sku,
                    'box_num'    => $bNum,
                    'label'      => $lbl,
                    'created_at' => $now,
                ], ['barcode']);
            }

            $dk = build_log_dedup_key($now, 'DEMO', 1, 'Splet', 'seed', count($demoArticles), "WEB:{$actor}");
            $pdo->prepare(
                'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
                 VALUES (?, ?, ?, 1, ?, ?, ?, ?, ?, ?, ?, ?)'
            )->execute([
                $dk,
                'DEMO',
                'Vzorčni katalog artiklov',
                'Splet',
                'seed',
                count($demoArticles),
                count($demoArticles),
                'Naložen vzorčni katalog (13 artiklov, 3 črtne kode)',
                "WEB:{$actor}",
                $actor,
                $now,
            ]);

            $meta = bump_server_sync_meta($pdo, $actor);
            $pdo->commit();
            json_ok([
                'seededArticles' => count($demoArticles),
                'seededBarcodes' => count($demoBarcodes),
                'syncMeta'       => $meta,
            ]);
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) {
                $pdo->rollBack();
            }
            throw $e;
        }
    }

    if ($action === 'admin_security_log' && $method === 'GET') {
        require_auth($pdo, $cfg, true, false);
        $rows = $pdo->query('SELECT id, ip_address, username, attempted_at, success FROM login_attempts ORDER BY attempted_at DESC, id DESC LIMIT 100')->fetchAll();
        $since24h = time() - 86400;
        $stmtFail = $pdo->prepare('SELECT COUNT(*) FROM login_attempts WHERE success = 0 AND attempted_at >= ?');
        $stmtFail->execute([$since24h]);
        $failedLast24h = (int) $stmtFail->fetchColumn();
        $activeTokensCount = (int) $pdo->query('SELECT COUNT(*) FROM api_tokens WHERE revoked = 0')->fetchColumn();

        $events = array_map(fn($r) => [
            'id'        => (int) $r['id'],
            'ipAddress' => (string) $r['ip_address'],
            'username'  => (string) $r['username'],
            'timestamp' => gmdate('Y-m-d\TH:i:s.000\Z', (int) $r['attempted_at']),
            'success'   => ((int) $r['success']) === 1,
        ], $rows);

        json_ok([
            'events'            => $events,
            'failedLast24h'     => $failedLast24h,
            'activeTokensCount' => $activeTokensCount,
        ]);
    }

    if ($action === 'admin_revoke_all_tokens' && $method === 'POST') {
        require_auth($pdo, $cfg, true, true, $body);
        $stmt = $pdo->prepare('UPDATE api_tokens SET revoked = 1 WHERE revoked = 0');
        $stmt->execute();
        json_ok([
            'revokedCount' => $stmt->rowCount(),
            'message'      => 'Vsi aktivni mobilni žetoni so bili preklicani.',
        ]);
    }

    json_error('Neznana API akcija ali napačna HTTP metoda.', 404);
} catch (Throwable $e) {
    error_log('Skladisce API error: ' . $e->getMessage());
    json_error('Strežniška napaka pri obdelavi zahteve.', 500);
}
