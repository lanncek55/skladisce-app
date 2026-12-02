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
                $sku  = trim((string) ($req['sku'] ?? ''));
                $qty  = max(1, (int) ($req['qty'] ?? 1));
                $mode = trim((string) ($req['mode'] ?? 'complete_set')); // 'complete_set' | 'location'

                if ($sku === '') {
                    throw new InvalidArgumentException('Manjka šifra artikla (SKU).');
                }
                $stmtArt->execute([$sku]);
                $art = $stmtArt->fetch();
                if (!$art) {
                    throw new InvalidArgumentException("Artikel {$sku} ne obstaja v bazi strežnika.");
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

    json_error('Neznana API akcija ali napačna HTTP metoda.', 404);
} catch (Throwable $e) {
    error_log('Skladisce API error: ' . $e->getMessage());
    json_error('Strežniška napaka pri obdelavi zahteve.', 500);
}
