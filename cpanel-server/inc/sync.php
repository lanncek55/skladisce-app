<?php
declare(strict_types=1);

/**
 * Skladiščna poslovna logika, LWW + delta CRDT sinhronizacija (v2 JSON shema)
 * in pomožne funkcije, usklajene z Android Kotlin aplikacijo.
 */

function iso_now(): string
{
    $micro = microtime(true);
    $sec = (int) floor($micro);
    $ms  = (int) round(($micro - $sec) * 1000);
    if ($ms >= 1000) {
        $sec++;
        $ms -= 1000;
    }
    return gmdate('Y-m-d\TH:i:s', $sec) . sprintf('.%03dZ', $ms);
}

function parse_iso_millis(?string $iso): int
{
    if ($iso === null) {
        return 0;
    }
    $s = trim($iso);
    if ($s === '') {
        return 0;
    }
    try {
        $dt = new DateTimeImmutable($s, new DateTimeZone('UTC'));
        $sec = (int) $dt->format('U');
        $ms  = (int) substr($dt->format('u'), 0, 3);
        return ($sec * 1000) + $ms;
    } catch (Throwable $e) {
        $ts = strtotime($s);
        return $ts !== false ? ($ts * 1000) : 0;
    }
}

/**
 * Deterministični 32-bit FNV-1a hash (enak kot SyncPrefs.fnv1a32 na Androidu).
 */
function fnv1a32(string $input): int
{
    $hash  = 0x811c9dc5;
    $prime = 0x01000193;
    $len   = strlen($input);
    for ($i = 0; $i < $len; $i++) {
        $hash ^= ord($input[$i]);
        $hash  = ($hash * $prime) & 0xFFFFFFFF;
    }
    // Vrni kot podpisani 32-bit int za združljivost z Kotlin Int
    if ($hash > 0x7FFFFFFF) {
        $hash -= 0x100000000;
    }
    return (int) $hash;
}

function hash_hex_from_int(int $hash): string
{
    $unsigned = $hash & 0xFFFFFFFF;
    return '#' . strtoupper(substr(str_pad(dechex($unsigned), 4, '0', STR_PAD_LEFT), -4));
}

function infer_warehouse_from_shelf(string $shelf): string
{
    $t = trim($shelf);
    if ($t === '') {
        return 'zgornje';
    }
    if (preg_match('/^(?:TRG|Polica|Prodajna)/i', $t)) {
        return 'trgovina';
    }
    return 'zgornje';
}

function build_stock_id(string $sku, int $boxNum, string $shelf, ?string $boxId = null): string
{
    $cleanSku   = trim($sku);
    $cleanShelf = trim($shelf);
    if ($cleanShelf === '') {
        $cleanShelf = 'Brez lokacije';
    }
    $b = max(1, $boxNum);
    if ($boxId !== null && trim($boxId) !== '') {
        return "{$cleanSku}_b{$b}_{$cleanShelf}_box_" . trim($boxId);
    }
    return "{$cleanSku}_b{$b}_{$cleanShelf}";
}

function build_log_dedup_key(
    string $ts,
    string $sku,
    int $boxNum,
    string $shelf,
    string $changeType,
    int $delta,
    string $deviceId
): string {
    $raw = "{$ts}|{$sku}|{$boxNum}|{$shelf}|{$changeType}|{$delta}|{$deviceId}";
    if (strlen($raw) <= 185) {
        return $raw;
    }
    return substr("{$ts}|{$sku}|{$changeType}|" . sha1($raw), 0, 185);
}

function get_sync_meta_info(PDO $pdo): array
{
    $rows = $pdo->query('SELECT meta_key, meta_value FROM sync_meta')->fetchAll();
    $map  = [];
    foreach ($rows as $r) {
        $map[$r['meta_key']] = $r['meta_value'];
    }
    $ver        = max(1, (int) ($map['db_version'] ?? 1));
    $lastLogId  = (string) ($map['last_log_id'] ?? 'srv_init');
    $lastAt     = (string) ($map['last_sync_at'] ?? iso_now());
    $lastWipeAt = (string) ($map['last_wipe_at'] ?? '');
    $hash       = fnv1a32("SRV_v{$ver}_{$lastLogId}");
    return [
        'deviceId'   => 'SRV',
        'dbVersion'  => $ver,
        'stateHash'  => $hash,
        'hashHex'    => hash_hex_from_int($hash),
        'serverTime' => iso_now(),
        'lastSyncAt' => $lastAt,
        'lastWipeAt' => $lastWipeAt,
    ];
}

function bump_server_sync_meta(PDO $pdo, string $actor = 'srv'): array
{
    $cur = get_sync_meta_info($pdo);
    $nextVer = $cur['dbVersion'] + 1;
    $now     = iso_now();
    $logId   = substr($actor, 0, 16) . '_' . (int) (microtime(true) * 1000) . '_' . random_int(100, 9999);

    db_upsert($pdo, 'sync_meta', ['meta_key' => 'db_version', 'meta_value' => (string) $nextVer], ['meta_key']);
    db_upsert($pdo, 'sync_meta', ['meta_key' => 'last_log_id', 'meta_value' => $logId], ['meta_key']);
    db_upsert($pdo, 'sync_meta', ['meta_key' => 'last_sync_at', 'meta_value' => $now], ['meta_key']);

    return get_sync_meta_info($pdo);
}

/**
 * Izračuna celoten pogled zaloge (skupine škatel, popolni kompleti, manjkajoče škatle),
 * 1:1 z WarehouseBusinessLogic.buildInventoryItem.
 */
function build_inventory_view(PDO $pdo): array
{
    $articles = $pdo->query('SELECT * FROM articles ORDER BY name ASC')->fetchAll();
    $stocks   = $pdo->query('SELECT * FROM stock_locations')->fetchAll();
    $bcRows   = $pdo->query('SELECT * FROM article_barcodes ORDER BY box_num ASC, created_at DESC')->fetchAll();

    $bySku = [];
    foreach ($stocks as $st) {
        $bySku[$st['sku']][] = $st;
    }
    $barcodesBySku = [];
    foreach ($bcRows as $bc) {
        $barcodesBySku[$bc['sku']][] = [
            'barcode'   => (string) $bc['barcode'],
            'sku'       => (string) $bc['sku'],
            'boxNum'    => max(1, (int) $bc['box_num']),
            'label'     => (string) $bc['label'],
            'createdAt' => (string) $bc['created_at'],
        ];
    }

    $result = [];
    foreach ($articles as $art) {
        $sku      = trim((string) $art['sku']);
        $boxTotal = max(1, (int) $art['box_total']);
        $skuRows  = $bySku[$sku] ?? [];

        $byBox = [];
        for ($b = 1; $b <= $boxTotal; $b++) {
            $byBox[$b] = [];
        }
        foreach ($skuRows as $row) {
            $bNum = min($boxTotal, max(1, (int) $row['box_num']));
            $byBox[$bNum][] = $row;
        }

        $primaryShelf = 'Brez lokacije';
        $storeQty     = 0;
        $zgornjeQty   = 0;
        $spodnjeQty   = 0;
        $breakdown    = [];
        $boxCounts    = [];
        $mixedIds     = [];

        for ($b = 1; $b <= $boxTotal; $b++) {
            $locRows = $byBox[$b];
            $formattedLocs = [];
            if (empty($locRows)) {
                $formattedLocs[] = [
                    'stockId'   => build_stock_id($sku, $b, 'Brez lokacije'),
                    'name'      => 'Brez lokacije',
                    'count'     => 0,
                    'isPrimary' => true,
                    'warehouse' => 'zgornje',
                    'boxId'     => null,
                ];
            } else {
                foreach ($locRows as $row) {
                    $cnt   = max(0, (int) $row['count']);
                    $shelf = trim((string) $row['shelf']) !== '' ? trim((string) $row['shelf']) : 'Brez lokacije';
                    $wh    = trim((string) $row['warehouse']) !== '' ? trim((string) $row['warehouse']) : infer_warehouse_from_shelf($shelf);
                    if ($wh === 'trgovina') {
                        $storeQty += $cnt;
                    } elseif ($wh === 'spodnje') {
                        $spodnjeQty += $cnt;
                    } else {
                        $zgornjeQty += $cnt;
                    }
                    $boxId = $row['box_id'] !== null && trim((string) $row['box_id']) !== '' ? trim((string) $row['box_id']) : null;
                    if ($boxId !== null) {
                        $mixedIds[$boxId] = true;
                    }
                    $formattedLocs[] = [
                        'stockId'   => (string) $row['id'],
                        'name'      => $shelf,
                        'count'     => $cnt,
                        'isPrimary' => ((int) $row['is_primary']) === 1,
                        'warehouse' => $wh,
                        'boxId'     => $boxId,
                    ];
                }
            }

            $totalCount = 0;
            foreach ($formattedLocs as $fl) {
                $totalCount += $fl['count'];
            }
            $boxCounts[] = $totalCount;

            $activePrimary = $formattedLocs[0];
            foreach ($formattedLocs as $fl) {
                if ($fl['isPrimary']) {
                    $activePrimary = $fl;
                    break;
                }
            }
            if ($b === 1 && $activePrimary['name'] !== 'Brez lokacije') {
                $primaryShelf = $activePrimary['name'];
            }

            if (count($formattedLocs) <= 1) {
                $summary = $formattedLocs[0]['name'];
            } else {
                $parts = [];
                foreach ($formattedLocs as $fl) {
                    $tag = $fl['boxId'] ? " (Škatla #{$fl['boxId']})" : '';
                    $parts[] = "{$fl['name']}{$tag} ({$fl['count']} kos)";
                }
                $summary = implode(' / ', $parts);
            }

            $breakdown[] = [
                'boxNum'    => $b,
                'boxTotal'  => $boxTotal,
                'count'     => $totalCount,
                'location'  => $summary,
                'locations' => $formattedLocs,
            ];
        }

        $minCount     = min($boxCounts);
        $maxCount     = max($boxCounts);
        $completeSets = $boxTotal > 1 ? $minCount : ($boxCounts[0] ?? 0);
        $hasIncomplete = ($boxTotal > 1) && ($maxCount > $minCount);

        $missingParts = [];
        if ($boxTotal > 1) {
            foreach ($breakdown as $bd) {
                if ($bd['count'] < $maxCount) {
                    $diff = $maxCount - $bd['count'];
                    $missingParts[] = "Šk. {$bd['boxNum']}/{$boxTotal} (-{$diff})";
                }
            }
        }

        $minQty = max(0, (int) $art['min_quantity']);
        $shelfCap = max(0, (int) $art['shelf_capacity']);

        $result[] = [
            'sku'              => $sku,
            'name'             => (string) $art['name'],
            'category'         => (string) $art['category'],
            'boxTotal'         => $boxTotal,
            'boxInfo'          => $boxTotal > 1 ? "Garnitura ({$boxTotal} škatli)" : '1 škatla',
            'minQuantity'      => $minQty,
            'shelfCapacity'    => $shelfCap,
            'shelfLocation'    => (string) $art['shelf_location'],
            'categoryType'     => (string) $art['category_type'],
            'primaryWarehouse' => (string) $art['primary_warehouse'],
            'unit'             => (string) $art['unit'],
            'notes'            => (string) $art['notes'],
            'lastUpdated'      => (string) $art['last_updated'],
            'primaryShelf'     => $primaryShelf,
            'completeSets'     => $completeSets,
            'hasIncomplete'    => $hasIncomplete,
            'missingSummary'   => implode(', ', $missingParts),
            'storeQuantity'    => $storeQty,
            'zgornjeQuantity'  => $zgornjeQty,
            'spodnjeQuantity'  => $spodnjeQty,
            'warehouseQuantity'=> $zgornjeQty + $spodnjeQty,
            'neededForShelf'   => max(0, $shelfCap - $storeQty),
            'isLowStock'       => ($minQty > 0 && $completeSets <= $minQty),
            'mixedBoxIds'      => array_keys($mixedIds),
            'barcodes'         => $barcodesBySku[$sku] ?? [],
            'breakdown'        => $breakdown,
        ];
    }

    return $result;
}

/**
 * Zgradi celoten sinhronizacijski JSON paket v2 (100% združljiv z WarehouseRepository.mergeSyncPayloadJson).
 */
function build_sync_payload(PDO $pdo, bool $includeAllLogs = false): array
{
    $meta = get_sync_meta_info($pdo);

    $warehouses = $pdo->query('SELECT * FROM warehouses ORDER BY is_default DESC, name ASC')->fetchAll();
    $whOut = array_map(fn($w) => [
        'id'        => (string) $w['id'],
        'name'      => (string) $w['name'],
        'isStore'   => ((int) $w['is_store']) === 1,
        'isDefault' => ((int) $w['is_default']) === 1,
        'colorHex'  => (string) $w['color_hex'],
    ], $warehouses);

    $articles = $pdo->query('SELECT * FROM articles ORDER BY name ASC')->fetchAll();
    $artOut = array_map(fn($a) => [
        'sku'              => (string) $a['sku'],
        'name'             => (string) $a['name'],
        'category'         => (string) $a['category'],
        'boxTotal'         => (int) $a['box_total'],
        'minQuantity'      => (int) $a['min_quantity'],
        'shelfCapacity'    => (int) $a['shelf_capacity'],
        'shelfLocation'    => (string) $a['shelf_location'],
        'categoryType'     => (string) $a['category_type'],
        'primaryWarehouse' => (string) $a['primary_warehouse'],
        'unit'             => (string) $a['unit'],
        'notes'            => (string) $a['notes'],
        'lastUpdated'      => (string) $a['last_updated'],
    ], $articles);

    $stocks = $pdo->query('SELECT * FROM stock_locations')->fetchAll();
    $stockOut = array_map(function ($s) {
        $row = [
            'id'          => (string) $s['id'],
            'sku'         => (string) $s['sku'],
            'boxNum'      => (int) $s['box_num'],
            'shelf'       => (string) $s['shelf'],
            'warehouse'   => (string) $s['warehouse'],
            'count'       => (int) $s['count'],
            'isPrimary'   => ((int) $s['is_primary']) === 1,
            'lastUpdated' => (string) $s['last_updated'],
        ];
        if ($s['box_id'] !== null && trim((string) $s['box_id']) !== '') {
            $row['boxId'] = (string) $s['box_id'];
        }
        return $row;
    }, $stocks);

    $mixedRows = $pdo->query('SELECT * FROM mixed_boxes')->fetchAll();
    $mixedOut = array_map(function ($m) {
        $items = json_decode((string) $m['items_json'], true);
        if (!is_array($items)) {
            $items = [];
        }
        return [
            'boxId'      => (string) $m['box_id'],
            'boxNumber'  => (string) $m['box_number'],
            'warehouse'  => (string) $m['warehouse'],
            'shelf'      => (string) $m['shelf'],
            'notes'      => (string) $m['notes'],
            'totalItems' => (int) $m['total_items'],
            'items'      => $items,
            'createdAt'  => (string) $m['created_at'],
            'updatedAt'  => (string) $m['updated_at'],
        ];
    }, $mixedRows);

    $repRows = $pdo->query('SELECT * FROM replenishment_list ORDER BY id DESC')->fetchAll();
    $repOut = array_map(function ($r) {
        $row = [
            'id'              => (int) $r['id'],
            'sku'             => (string) $r['sku'],
            'name'            => (string) $r['name'],
            'neededQty'       => (int) $r['needed_qty'],
            'currentShelfQty' => (int) $r['current_shelf_qty'],
            'targetShelf'     => (string) $r['target_shelf'],
            'sourceWarehouse' => (string) $r['warehouse'],
            'sourceLocation'  => (string) $r['source_location'],
            'status'          => (string) $r['status'],
            'transferredQty'  => (int) $r['transferred_qty'],
            'createdAt'       => (string) $r['created_at'],
        ];
        if ($r['box_id'] !== null) {
            $row['boxId'] = (string) $r['box_id'];
        }
        if ($r['completed_at'] !== null) {
            $row['completedAt'] = (string) $r['completed_at'];
        }
        return $row;
    }, $repRows);

    $recRows = $pdo->query('SELECT * FROM receiving_sessions ORDER BY started_at DESC LIMIT 80')->fetchAll();
    $recOut = array_map(function ($rs) {
        return [
            'id'                   => (string) $rs['id'],
            'name'                 => (string) $rs['name'],
            'warehouse'            => (string) $rs['warehouse'],
            'active'               => ((int) $rs['active']) === 1,
            'startedAt'            => (string) $rs['started_at'],
            'finishedAt'           => $rs['finished_at'],
            'initialStockJson'     => (string) $rs['initial_stock_json'],
            'entriesJson'          => (string) $rs['entries_json'],
            'totalBoxes'           => (int) $rs['total_boxes'],
            'uniqueSkusCount'      => (int) $rs['unique_skus_count'],
            'totalCompletedSets'   => (int) $rs['total_completed_sets'],
            'incompleteItemsCount' => (int) $rs['incomplete_items_count'],
        ];
    }, $recRows);

    $logSql = $includeAllLogs
        ? 'SELECT * FROM logs ORDER BY timestamp DESC, id DESC'
        : 'SELECT * FROM logs ORDER BY timestamp DESC, id DESC LIMIT 400';
    $logRows = $pdo->query($logSql)->fetchAll();
    $logsOut = array_map(fn($l) => [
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
    ], $logRows);

    $bcRows = $pdo->query('SELECT * FROM article_barcodes ORDER BY created_at DESC')->fetchAll();
    $bcOut  = array_map(fn($bc) => [
        'barcode'   => (string) $bc['barcode'],
        'sku'       => (string) $bc['sku'],
        'boxNum'    => max(1, (int) $bc['box_num']),
        'label'     => (string) $bc['label'],
        'createdAt' => (string) $bc['created_at'],
    ], $bcRows);

    return [
        'version'           => 2,
        'deviceId'          => 'SRV',
        'dbVersion'         => $meta['dbVersion'],
        'stateHash'         => $meta['stateHash'],
        'hashHex'           => $meta['hashHex'],
        'serverTime'        => $meta['serverTime'],
        'lastWipeAt'        => $meta['lastWipeAt'],
        'exportedAt'        => $meta['serverTime'],
        'warehouses'        => $whOut,
        'articles'          => $artOut,
        'stockLocations'    => $stockOut,
        'mixedBoxes'        => $mixedOut,
        'replenishmentList' => $repOut,
        'receivingSessions' => $recOut,
        'barcodes'          => $bcOut,
        'logs'              => $logsOut,
    ];
}

/**
 * Združi prihajajoči JSON paket s strežniško bazo (LWW + varni CRDT delta brez podvajanja).
 */
function merge_sync_payload(PDO $pdo, array $payload, string $actorName = 'sync', bool $ignoreWipeCutoff = false): array
{
    $now              = iso_now();
    $serverMeta       = get_sync_meta_info($pdo);
    $serverWipeMs     = parse_iso_millis($serverMeta['lastWipeAt'] ?? '');
    $clientLastSyncMs = parse_iso_millis(isset($payload['clientLastSyncAt']) ? (string) $payload['clientLastSyncAt'] : null);
    $clientWipeMs     = parse_iso_millis(isset($payload['clientLastWipeAt']) ? (string) $payload['clientLastWipeAt'] : null);
    $clientBeforeWipe = (!$ignoreWipeCutoff && $serverWipeMs > 0 && $clientWipeMs < $serverWipeMs);

    // Če je bila strežniška baza izbrisana po zadnji sinhronizaciji klienta, prezri star pred-izbrisni paket
    if ($clientBeforeWipe && $clientLastSyncMs > 0 && $clientLastSyncMs < $serverWipeMs) {
        return [
            'addedArticles'        => 0,
            'updatedRecords'       => 0,
            'addedLogs'            => 0,
            'mixedBoxes'           => 0,
            'replenishments'       => 0,
            'warehouses'           => 0,
            'receivingSessions'    => 0,
            'barcodes'             => 0,
            'wipedSinceClientSync' => true,
            'syncMeta'             => $serverMeta,
        ];
    }

    $addedArticles    = 0;
    $updatedRecords   = 0;
    $addedLogs        = 0;
    $mixedCount       = 0;
    $repCount         = 0;
    $warehousesCount  = 0;
    $receivingCount   = 0;

    // Pripravi množico dedup ključev prihajajočih logov, da strežnik v koraku 2 prepozna samo *nevidene* strežniške delte
    $incomingLogs = is_array($payload['logs'] ?? null) ? $payload['logs'] : [];
    $incomingLogKeys = [];
    foreach ($incomingLogs as $l) {
        if (!is_array($l)) {
            continue;
        }
        $ts = trim((string) ($l['timestamp'] ?? ''));
        if ($ts === '') {
            continue;
        }
        if ($clientBeforeWipe && parse_iso_millis($ts) <= $serverWipeMs) {
            continue;
        }
        $sku        = trim((string) ($l['sku'] ?? ''));
        $bNum       = max(1, (int) ($l['boxNum'] ?? 1));
        $shelf      = trim((string) ($l['shelf'] ?? ''));
        $changeType = trim((string) ($l['changeType'] ?? ($l['action'] ?? 'adjust')));
        $delta      = isset($l['delta']) && $l['delta'] !== null ? (int) $l['delta'] : (int) ($l['changeAmount'] ?? 0);
        $devId      = trim((string) ($l['deviceId'] ?? ''));
        $dk         = build_log_dedup_key($ts, $sku, $bNum, $shelf, $changeType, $delta, $devId);
        $incomingLogKeys[$dk] = true;
    }

    $pdo->beginTransaction();
    try {
        // 0. Lokacije (warehouses)
        $incWh = is_array($payload['warehouses'] ?? null) ? $payload['warehouses'] : [];
        foreach ($incWh as $w) {
            if (!is_array($w)) {
                continue;
            }
            $wid   = trim((string) ($w['id'] ?? ''));
            $wname = trim((string) ($w['name'] ?? ''));
            if ($wid === '' || $wname === '') {
                continue;
            }
            $chk = $pdo->prepare('SELECT id FROM warehouses WHERE id = ?');
            $chk->execute([$wid]);
            if (!$chk->fetch()) {
                db_upsert($pdo, 'warehouses', [
                    'id'         => $wid,
                    'name'       => $wname,
                    'is_store'   => !empty($w['isStore']) ? 1 : 0,
                    'is_default' => !empty($w['isDefault']) ? 1 : 0,
                    'color_hex'  => trim((string) ($w['colorHex'] ?? '')) ?: '#38bdf8',
                ], ['id']);
                $warehousesCount++;
            }
        }

        // 1. Artikli (LWW po lastUpdated)
        $incArticles = is_array($payload['articles'] ?? null) ? $payload['articles'] : [];
        $stmtGetArt  = $pdo->prepare('SELECT last_updated FROM articles WHERE sku = ?');
        foreach ($incArticles as $a) {
            if (!is_array($a)) {
                continue;
            }
            $sku = trim((string) ($a['sku'] ?? ''));
            if ($sku === '') {
                continue;
            }
            $rawUpdated = trim((string) ($a['lastUpdated'] ?? ''));
            if ($clientBeforeWipe && parse_iso_millis($rawUpdated) <= $serverWipeMs) {
                continue;
            }
            $incUpdated = $rawUpdated !== '' ? $rawUpdated : $now;
            $stmtGetArt->execute([$sku]);
            $ex = $stmtGetArt->fetch();

            $rowData = [
                'sku'               => $sku,
                'name'              => trim((string) ($a['name'] ?? '')) ?: "Artikel {$sku}",
                'category'          => trim((string) ($a['category'] ?? '')) ?: 'Splošno',
                'box_total'         => max(1, (int) ($a['boxTotal'] ?? 1)),
                'min_quantity'      => max(0, (int) ($a['minQuantity'] ?? 0)),
                'shelf_capacity'    => max(0, (int) ($a['shelfCapacity'] ?? 0)),
                'shelf_location'    => (string) ($a['shelfLocation'] ?? ''),
                'category_type'     => trim((string) ($a['categoryType'] ?? '')) ?: 'furniture',
                'primary_warehouse' => (string) ($a['primaryWarehouse'] ?? ''),
                'unit'              => trim((string) ($a['unit'] ?? '')) ?: 'kos',
                'notes'             => (string) ($a['notes'] ?? ''),
                'last_updated'      => $incUpdated,
            ];

            if (!$ex) {
                db_upsert($pdo, 'articles', $rowData, ['sku']);
                $addedArticles++;
            } elseif (parse_iso_millis($incUpdated) >= parse_iso_millis((string) $ex['last_updated'])) {
                db_upsert($pdo, 'articles', $rowData, ['sku']);
                $updatedRecords++;
            }
        }

        // Preberi najnovejše strežniške inventurne izravnave ('adjust') za posamezno polico
        $latestAdjustByStock = [];
        $serverLogsAll = $pdo->query("SELECT * FROM logs WHERE shelf != '' AND change_type IN ('in','out','adjust')")->fetchAll();
        $serverDeltasByStock = [];
        foreach ($serverLogsAll as $sl) {
            $sid  = build_stock_id((string) $sl['sku'], (int) $sl['box_num'], (string) $sl['shelf']);
            $slMs = parse_iso_millis((string) $sl['timestamp']);
            if ($sl['change_type'] === 'adjust') {
                if (!isset($latestAdjustByStock[$sid]) || $slMs > $latestAdjustByStock[$sid]) {
                    $latestAdjustByStock[$sid] = $slMs;
                }
            } else {
                $serverDeltasByStock[$sid][] = $sl;
            }
        }

        // 2. Zaloge po lokacijah (LWW + ohranitev sočasnih spletnih premikov po clientLastSyncAt)
        $overwrittenByRemote = []; // stockId => incoming timestamp ms
        $incStocks = is_array($payload['stockLocations'] ?? null) ? $payload['stockLocations'] : [];
        $stmtGetStock = $pdo->prepare('SELECT * FROM stock_locations WHERE id = ?');

        foreach ($incStocks as $st) {
            if (!is_array($st)) {
                continue;
            }
            $id  = trim((string) ($st['id'] ?? ''));
            $sku = trim((string) ($st['sku'] ?? ''));
            if ($id === '' || $sku === '') {
                continue;
            }
            $shelf      = trim((string) ($st['shelf'] ?? '')) ?: 'Brez lokacije';
            $boxNum     = max(1, (int) ($st['boxNum'] ?? 1));
            $wh         = trim((string) ($st['warehouse'] ?? '')) ?: infer_warehouse_from_shelf($shelf);
            $boxId      = isset($st['boxId']) && trim((string) $st['boxId']) !== '' ? trim((string) $st['boxId']) : null;
            $incCount   = max(0, (int) ($st['count'] ?? 0));
            $rawUpdated = trim((string) ($st['lastUpdated'] ?? ''));
            $incTsMs    = parse_iso_millis($rawUpdated);
            if ($clientBeforeWipe && $incTsMs <= $serverWipeMs) {
                continue;
            }
            $incUpdated = $rawUpdated !== '' ? $rawUpdated : $now;
            if ($incTsMs === 0) {
                $incTsMs = parse_iso_millis($incUpdated);
            }

            $stmtGetStock->execute([$id]);
            $ex = $stmtGetStock->fetch();

            if (!$ex) {
                db_upsert($pdo, 'stock_locations', [
                    'id'           => $id,
                    'sku'          => $sku,
                    'box_num'      => $boxNum,
                    'shelf'        => $shelf,
                    'warehouse'    => $wh,
                    'box_id'       => $boxId,
                    'count'        => $incCount,
                    'is_primary'   => !empty($st['isPrimary']) ? 1 : 0,
                    'last_updated' => $incUpdated,
                ], ['id']);
                $overwrittenByRemote[$id] = $incTsMs;
                $updatedRecords++;
            } else {
                $existTsMs = parse_iso_millis((string) $ex['last_updated']);
                if ($incTsMs >= $existTsMs) {
                    $finalCount   = $incCount;
                    $finalUpdated = $incUpdated;

                    // Sočasna offline zaščita (Primer B): če je strežnik medtem imel svoje 'in'/'out' premike
                    // po zadnji sinhronizaciji klienta ($clientLastSyncMs), jih prištejemo, da se ne izgubijo!
                    if ($clientLastSyncMs > 0 && !empty($serverDeltasByStock[$id])) {
                        $unseenServerDelta = 0;
                        foreach ($serverDeltasByStock[$id] as $srvLog) {
                            $srvMs = parse_iso_millis((string) $srvLog['timestamp']);
                            $srvDk = (string) $srvLog['dedup_key'];
                            if ($srvMs > $clientLastSyncMs && !isset($incomingLogKeys[$srvDk])) {
                                $unseenServerDelta += (int) $srvLog['change_amount'];
                            }
                        }
                        if ($unseenServerDelta !== 0) {
                            $finalCount   = max(0, $finalCount + $unseenServerDelta);
                            $finalUpdated = $now;
                        }
                    }

                    db_upsert($pdo, 'stock_locations', [
                        'id'           => $id,
                        'sku'          => $sku,
                        'box_num'      => $boxNum,
                        'shelf'        => $shelf,
                        'warehouse'    => $wh,
                        'box_id'       => $boxId,
                        'count'        => $finalCount,
                        'is_primary'   => !empty($st['isPrimary']) ? 1 : 0,
                        'last_updated' => $finalUpdated,
                    ], ['id']);
                    $overwrittenByRemote[$id] = $incTsMs;
                    $updatedRecords++;
                }
                // Če ima strežnik novejši zapis ($existTsMs > $incTsMs), ga ohranimo;
                // prihajajoči novi 'in'/'out' logi se bodo prišteli v koraku 5.
            }
        }

        // 3. Mešane škatle (LWW po updatedAt)
        $incMixed = is_array($payload['mixedBoxes'] ?? null) ? $payload['mixedBoxes'] : [];
        $stmtGetMixed = $pdo->prepare('SELECT updated_at FROM mixed_boxes WHERE box_id = ?');
        foreach ($incMixed as $m) {
            if (!is_array($m)) {
                continue;
            }
            $boxId = trim((string) ($m['boxId'] ?? ($m['id'] ?? '')));
            if ($boxId === '') {
                continue;
            }
            $rawCreated = trim((string) ($m['createdAt'] ?? ''));
            $rawUpdated = trim((string) ($m['updatedAt'] ?? ''));
            $recTsMs    = max(parse_iso_millis($rawUpdated), parse_iso_millis($rawCreated));
            if ($clientBeforeWipe && $recTsMs <= $serverWipeMs) {
                continue;
            }
            $createdAt = $rawCreated !== '' ? $rawCreated : $now;
            $updatedAt = $rawUpdated !== '' ? $rawUpdated : $createdAt;
            $itemsJson = json_encode($m['items'] ?? [], JSON_UNESCAPED_UNICODE);
            if (!is_string($itemsJson)) {
                $itemsJson = '[]';
            }

            $stmtGetMixed->execute([$boxId]);
            $ex = $stmtGetMixed->fetch();
            if (!$ex || parse_iso_millis($updatedAt) >= parse_iso_millis((string) $ex['updated_at'])) {
                db_upsert($pdo, 'mixed_boxes', [
                    'box_id'      => $boxId,
                    'box_number'  => trim((string) ($m['boxNumber'] ?? '')) ?: $boxId,
                    'warehouse'   => trim((string) ($m['warehouse'] ?? '')) ?: 'zgornje',
                    'shelf'       => trim((string) ($m['shelf'] ?? '')) ?: 'Brez lokacije',
                    'notes'       => (string) ($m['notes'] ?? ''),
                    'total_items' => max(0, (int) ($m['totalItems'] ?? 0)),
                    'items_json'  => $itemsJson,
                    'created_at'  => $createdAt,
                    'updated_at'  => $updatedAt,
                ], ['box_id']);
                $mixedCount++;
            }
        }

        // 4. Nabiralni seznam polic
        $incReps = is_array($payload['replenishmentList'] ?? null) ? $payload['replenishmentList'] : [];
        $stmtGetRep = $pdo->prepare('SELECT id, status, created_at FROM replenishment_list WHERE sku = ? AND target_shelf = ? AND created_at = ? LIMIT 1');
        $stmtGetRepById = $pdo->prepare('SELECT id, status, created_at FROM replenishment_list WHERE id = ? LIMIT 1');
        foreach ($incReps as $r) {
            if (!is_array($r)) {
                continue;
            }
            $sku = trim((string) ($r['sku'] ?? ''));
            if ($sku === '') {
                continue;
            }
            $incId       = (int) ($r['id'] ?? 0);
            $incStatus   = trim((string) ($r['status'] ?? '')) ?: 'pending';
            $rawCreated  = trim((string) ($r['createdAt'] ?? ''));
            $rawComp     = trim((string) ($r['completedAt'] ?? ''));
            $repTsMs     = max(parse_iso_millis($rawCreated), parse_iso_millis($rawComp));
            if ($clientBeforeWipe && $repTsMs <= $serverWipeMs) {
                continue;
            }
            $incCreated  = $rawCreated !== '' ? $rawCreated : $now;
            $targetShelf = trim((string) ($r['targetShelf'] ?? '')) ?: 'Prodajne police';

            $existing = null;
            if ($incId > 0) {
                $stmtGetRepById->execute([$incId]);
                $existing = $stmtGetRepById->fetch();
            }
            if (!$existing) {
                $stmtGetRep->execute([$sku, $targetShelf, $incCreated]);
                $existing = $stmtGetRep->fetch();
            }

            $repData = [
                'sku'               => $sku,
                'name'              => trim((string) ($r['name'] ?? '')) ?: "Artikel {$sku}",
                'needed_qty'        => max(1, (int) ($r['neededQty'] ?? 1)),
                'current_shelf_qty' => max(0, (int) ($r['currentShelfQty'] ?? 0)),
                'target_shelf'      => $targetShelf,
                'warehouse'         => trim((string) ($r['sourceWarehouse'] ?? ($r['warehouse'] ?? ''))) ?: 'zgornje',
                'source_location'   => trim((string) ($r['sourceLocation'] ?? '')) ?: 'Ni zaloge v skladišču',
                'box_id'            => isset($r['boxId']) && trim((string) $r['boxId']) !== '' ? trim((string) $r['boxId']) : null,
                'status'            => $incStatus,
                'transferred_qty'   => max(0, (int) ($r['transferredQty'] ?? 0)),
                'created_at'        => $incCreated,
                'completed_at'      => isset($r['completedAt']) && trim((string) $r['completedAt']) !== '' ? trim((string) $r['completedAt']) : null,
            ];

            if (!$existing) {
                $insRep = $pdo->prepare(
                    'INSERT INTO replenishment_list (sku, name, needed_qty, current_shelf_qty, target_shelf, warehouse, source_location, box_id, status, transferred_qty, created_at, completed_at)
                     VALUES (:sku, :name, :needed_qty, :current_shelf_qty, :target_shelf, :warehouse, :source_location, :box_id, :status, :transferred_qty, :created_at, :completed_at)'
                );
                $insRep->execute($repData);
                $repCount++;
            } elseif ($incStatus === 'completed' && $existing['status'] !== 'completed') {
                $repData['id'] = (int) $existing['id'];
                db_upsert($pdo, 'replenishment_list', $repData, ['id']);
                $repCount++;
            } elseif ($existing['status'] !== 'completed' && parse_iso_millis($incCreated) >= parse_iso_millis((string) $existing['created_at'])) {
                $repData['id'] = (int) $existing['id'];
                db_upsert($pdo, 'replenishment_list', $repData, ['id']);
            }
        }

        // 4b. Prevzemne seje (finished zmaga nad active)
        $incRec = is_array($payload['receivingSessions'] ?? null) ? $payload['receivingSessions'] : [];
        $stmtGetRec = $pdo->prepare('SELECT active, finished_at, total_boxes FROM receiving_sessions WHERE id = ?');
        foreach ($incRec as $rs) {
            if (!is_array($rs)) {
                continue;
            }
            $rsId = trim((string) ($rs['id'] ?? ''));
            if ($rsId === '') {
                continue;
            }
            $rawStarted  = trim((string) ($rs['startedAt'] ?? ''));
            $rawFinished = isset($rs['finishedAt']) ? trim((string) $rs['finishedAt']) : '';
            $recTsMs     = max(parse_iso_millis($rawStarted), parse_iso_millis($rawFinished));
            if ($clientBeforeWipe && $recTsMs <= $serverWipeMs) {
                continue;
            }
            $incActive   = !empty($rs['active']) ? 1 : 0;
            $incBoxes    = max(0, (int) ($rs['totalBoxes'] ?? 0));
            $incInitJson = isset($rs['initialStockJson']) && is_string($rs['initialStockJson'])
                ? $rs['initialStockJson']
                : (json_encode($rs['initialStock'] ?? new stdClass(), JSON_UNESCAPED_UNICODE) ?: '{}');
            $incEntJson  = isset($rs['entriesJson']) && is_string($rs['entriesJson'])
                ? $rs['entriesJson']
                : (json_encode($rs['entries'] ?? [], JSON_UNESCAPED_UNICODE) ?: '[]');

            $stmtGetRec->execute([$rsId]);
            $ex = $stmtGetRec->fetch();
            $shouldUpsert = !$ex
                || ($incActive === 0 && ((int) $ex['active']) === 1)
                || ($incActive === ((int) $ex['active']) && $incBoxes >= ((int) $ex['total_boxes']));

            if ($shouldUpsert) {
                db_upsert($pdo, 'receiving_sessions', [
                    'id'                     => $rsId,
                    'name'                   => trim((string) ($rs['name'] ?? '')) ?: 'Prevzem',
                    'warehouse'              => trim((string) ($rs['warehouse'] ?? '')) ?: 'all',
                    'active'                 => $incActive,
                    'started_at'             => trim((string) ($rs['startedAt'] ?? '')) ?: $now,
                    'finished_at'            => isset($rs['finishedAt']) ? (string) $rs['finishedAt'] : null,
                    'initial_stock_json'     => $incInitJson,
                    'entries_json'           => $incEntJson,
                    'total_boxes'            => $incBoxes,
                    'unique_skus_count'      => max(0, (int) ($rs['uniqueSkusCount'] ?? 0)),
                    'total_completed_sets'   => max(0, (int) ($rs['totalCompletedSets'] ?? 0)),
                    'incomplete_items_count' => max(0, (int) ($rs['incompleteItemsCount'] ?? 0)),
                ], ['id']);
                $receivingCount++;
            }
        }

        // 4c. Povezane črtne kode (LWW po createdAt)
        $barcodesCount = 0;
        $incBarcodes = is_array($payload['barcodes'] ?? null) ? $payload['barcodes'] : [];
        $stmtGetBc = $pdo->prepare('SELECT created_at FROM article_barcodes WHERE barcode = ?');
        foreach ($incBarcodes as $bc) {
            if (!is_array($bc)) {
                continue;
            }
            $code = trim((string) ($bc['barcode'] ?? ''));
            $sku  = trim((string) ($bc['sku'] ?? ''));
            if ($code === '' || $sku === '') {
                continue;
            }
            $rawCreated = trim((string) ($bc['createdAt'] ?? ''));
            if ($clientBeforeWipe && parse_iso_millis($rawCreated) <= $serverWipeMs) {
                continue;
            }
            $createdAt = $rawCreated !== '' ? $rawCreated : $now;
            $stmtGetBc->execute([$code]);
            $ex = $stmtGetBc->fetch();
            if (!$ex || parse_iso_millis($createdAt) >= parse_iso_millis((string) $ex['created_at'])) {
                db_upsert($pdo, 'article_barcodes', [
                    'barcode'    => $code,
                    'sku'        => $sku,
                    'box_num'    => max(1, (int) ($bc['boxNum'] ?? 1)),
                    'label'      => substr(trim((string) ($bc['label'] ?? '')), 0, 120),
                    'created_at' => $createdAt,
                ], ['barcode']);
                $barcodesCount++;
            }
        }

        // 5. Dnevnik premikov (deduplikacija + CRDT delta samo za neposodobljene lokacije)
        $existingKeys = [];
        foreach ($pdo->query('SELECT dedup_key FROM logs')->fetchAll() as $lk) {
            $existingKeys[(string) $lk['dedup_key']] = true;
        }

        $stmtInsLog = $pdo->prepare(
            'INSERT INTO logs (dedup_key, sku, item_name, box_num, shelf, change_type, change_amount, resulting_qty, note, device_id, user_name, timestamp)
             VALUES (:dedup_key, :sku, :item_name, :box_num, :shelf, :change_type, :change_amount, :resulting_qty, :note, :device_id, :user_name, :timestamp)'
        );

        foreach ($incomingLogs as $l) {
            if (!is_array($l)) {
                continue;
            }
            $ts = trim((string) ($l['timestamp'] ?? ''));
            if ($ts === '') {
                continue;
            }
            if ($clientBeforeWipe && parse_iso_millis($ts) <= $serverWipeMs) {
                continue;
            }
            $sku        = trim((string) ($l['sku'] ?? ''));
            $bNum       = max(1, (int) ($l['boxNum'] ?? 1));
            $shelf      = trim((string) ($l['shelf'] ?? ''));
            if ($shelf === '' && !empty($l['location']) && strpos((string) $l['location'], '➔') === false) {
                $shelf = trim((string) $l['location']);
            }
            $changeType = trim((string) ($l['changeType'] ?? ($l['action'] ?? 'adjust')));
            $delta      = isset($l['delta']) && $l['delta'] !== null ? (int) $l['delta'] : (int) ($l['changeAmount'] ?? 0);
            $devId      = trim((string) ($l['deviceId'] ?? ''));
            $dk         = build_log_dedup_key($ts, $sku, $bNum, $shelf, $changeType, $delta, $devId);

            if (isset($existingKeys[$dk])) {
                continue;
            }
            $existingKeys[$dk] = true;

            $stmtInsLog->execute([
                'dedup_key'     => $dk,
                'sku'           => $sku,
                'item_name'     => trim((string) ($l['itemName'] ?? '')) ?: $sku,
                'box_num'       => $bNum,
                'shelf'         => $shelf,
                'change_type'   => $changeType,
                'change_amount' => $delta,
                'resulting_qty' => (int) ($l['resultingQty'] ?? 0),
                'note'          => (string) ($l['note'] ?? ''),
                'device_id'     => $devId,
                'user_name'     => trim((string) ($l['userName'] ?? '')) ?: $actorName,
                'timestamp'     => $ts,
            ]);
            $addedLogs++;

            // Primer A: varna delta projekcija samo če ta log ni že zajet v LWW posnetku iz koraka 2
            // in ni starejši od morebitne novejše inventure ('adjust') na tej polici.
            if ($delta !== 0 && $sku !== '' && $shelf !== '' && in_array($changeType, ['in', 'out'], true)) {
                $stockId = build_stock_id($sku, $bNum, $shelf);
                $logMs   = parse_iso_millis($ts);
                $overwrittenAt = $overwrittenByRemote[$stockId] ?? null;
                $lastAdjustAt  = $latestAdjustByStock[$stockId] ?? 0;

                $alreadyCapturedByRemote = ($overwrittenAt !== null) && ($logMs <= $overwrittenAt + 2000);
                $supersededByAudit       = ($lastAdjustAt > 0) && ($logMs < $lastAdjustAt);

                if (!$alreadyCapturedByRemote && !$supersededByAudit) {
                    $stmtGetStock->execute([$stockId]);
                    $curr = $stmtGetStock->fetch();
                    if ($curr) {
                        $newCount = max(0, ((int) $curr['count']) + $delta);
                        $updSt = $pdo->prepare('UPDATE stock_locations SET count = ?, last_updated = ? WHERE id = ?');
                        $updSt->execute([$newCount, $now, $stockId]);
                        $updatedRecords++;
                    }
                }
            }
        }

        $totalChanges = $addedArticles + $updatedRecords + $addedLogs + $mixedCount + $repCount + $warehousesCount + $receivingCount + $barcodesCount;
        $meta = $totalChanges > 0 ? bump_server_sync_meta($pdo, $actorName) : get_sync_meta_info($pdo);

        $pdo->commit();
    } catch (Throwable $e) {
        if ($pdo->inTransaction()) {
            $pdo->rollBack();
        }
        throw $e;
    }

    return [
        'addedArticles'        => $addedArticles,
        'updatedRecords'       => $updatedRecords,
        'addedLogs'            => $addedLogs,
        'mixedBoxes'           => $mixedCount,
        'replenishments'       => $repCount,
        'warehouses'           => $warehousesCount,
        'receivingSessions'    => $receivingCount,
        'barcodes'             => $barcodesCount,
        'wipedSinceClientSync' => false,
        'syncMeta'             => $meta,
    ];
}

function resolve_sku_or_barcode(PDO $pdo, string $codeOrSku): string
{
    $clean = trim($codeOrSku);
    if ($clean === '') {
        return '';
    }
    $stmt = $pdo->prepare('SELECT sku FROM articles WHERE sku = ? LIMIT 1');
    $stmt->execute([$clean]);
    if ($stmt->fetch()) {
        return $clean;
    }
    $bcStmt = $pdo->prepare('SELECT sku FROM article_barcodes WHERE barcode = ? LIMIT 1');
    $bcStmt->execute([$clean]);
    $mapped = $bcStmt->fetchColumn();
    return $mapped !== false ? (string) $mapped : $clean;
}

function compute_scattered_items(array $inventoryItems): array
{
    $out = [];
    foreach ($inventoryItems as $it) {
        $shelves = [];
        foreach ($it['breakdown'] ?? [] as $b) {
            foreach ($b['locations'] ?? [] as $loc) {
                $name = trim((string) ($loc['name'] ?? ''));
                if ($name !== '' && $name !== 'Brez lokacije' && ((int) ($loc['count'] ?? 0)) > 0) {
                    $shelves[$name] = true;
                }
            }
        }
        if (count($shelves) > 1) {
            $out[] = [
                'sku'             => $it['sku'],
                'name'            => $it['name'],
                'category'        => $it['category'],
                'boxTotal'        => $it['boxTotal'],
                'completeSets'    => $it['completeSets'],
                'distinctShelves' => array_keys($shelves),
            ];
        }
    }
    return $out;
}

function get_dashboard_summary(PDO $pdo): array
{
    $items           = build_inventory_view($pdo);
    $incompleteItems = array_values(array_filter($items, fn($i) => !empty($i['hasIncomplete'])));
    $lowStockItems   = array_values(array_filter($items, fn($i) => !empty($i['isLowStock'])));
    $scatteredItems  = compute_scattered_items($items);

    $totalCompleteSets = 0;
    foreach ($items as $it) {
        $totalCompleteSets += (int) ($it['completeSets'] ?? 0);
    }

    $barcodesCount = (int) $pdo->query('SELECT COUNT(*) FROM article_barcodes')->fetchColumn();
    $pendingRep    = (int) $pdo->query("SELECT COUNT(*) FROM replenishment_list WHERE status = 'pending'")->fetchColumn();
    $mixedCount    = (int) $pdo->query('SELECT COUNT(*) FROM mixed_boxes')->fetchColumn();

    $recentLogsRows = $pdo->query('SELECT * FROM logs ORDER BY timestamp DESC, id DESC LIMIT 12')->fetchAll();
    $recentLogs = array_map(fn($l) => [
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
    ], $recentLogsRows);

    $recentDevRows = $pdo->query(
        'SELECT t.device_id, t.device_name, t.last_used_at, u.username, u.display_name
         FROM api_tokens t
         JOIN users u ON u.id = t.user_id
         WHERE t.revoked = 0
         ORDER BY COALESCE(t.last_used_at, t.created_at) DESC
         LIMIT 8'
    )->fetchAll();
    $recentDevices = array_map(fn($d) => [
        'deviceId'    => (string) $d['device_id'],
        'deviceName'  => (string) $d['device_name'],
        'lastUsedAt'  => $d['last_used_at'],
        'username'    => (string) $d['username'],
        'displayName' => (string) $d['display_name'],
    ], $recentDevRows);

    return [
        'kpis' => [
            'articlesCount'        => count($items),
            'completeSetsTotal'    => $totalCompleteSets,
            'lowStockCount'        => count($lowStockItems),
            'incompleteCount'      => count($incompleteItems),
            'scatteredCount'       => count($scatteredItems),
            'barcodesCount'        => $barcodesCount,
            'pendingReplenishCount'=> $pendingRep,
            'mixedBoxesCount'      => $mixedCount,
        ],
        'incompleteItems' => array_slice($incompleteItems, 0, 20),
        'lowStockItems'   => array_slice($lowStockItems, 0, 20),
        'scatteredItems'  => array_slice($scatteredItems, 0, 20),
        'recentLogs'      => $recentLogs,
        'recentDevices'   => $recentDevices,
        'syncMeta'        => get_sync_meta_info($pdo),
    ];
}
