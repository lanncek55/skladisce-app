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

function format_iso_millis(int $ms): string
{
    if ($ms <= 0) {
        return iso_now();
    }
    $sec = intdiv($ms, 1000);
    $rem = $ms % 1000;
    if ($rem < 0) {
        $sec--;
        $rem += 1000;
    }
    return gmdate('Y-m-d\TH:i:s', $sec) . sprintf('.%03dZ', $rem);
}

function canonical_rep_sync_uid(?string $syncUid, string $sku, string $targetShelf, string $createdAt): string
{
    $cleanUid = trim((string) $syncUid);
    if ($cleanUid !== '') {
        return substr($cleanUid, 0, 96);
    }
    $raw = trim($sku) . '|' . trim($targetShelf) . '|' . trim($createdAt);
    if (strlen($raw) <= 96) {
        return $raw;
    }
    return 'rep_' . substr(sha1($raw), 0, 40);
}

function is_default_warehouse_id(string $wid): bool
{
    return in_array(trim($wid), ['trgovina', 'zgornje', 'spodnje'], true);
}

function record_tombstone(PDO $pdo, string $entityType, string $entityId, string $deletedAt, string $deletedBy = ''): void
{
    $type = trim($entityType);
    $id   = trim($entityId);
    if ($type === '' || $id === '') {
        return;
    }
    if ($type === 'warehouse' && is_default_warehouse_id($id)) {
        return;
    }
    $delAt = trim($deletedAt) !== '' ? trim($deletedAt) : iso_now();
    $stmt  = $pdo->prepare('SELECT deleted_at FROM sync_tombstones WHERE entity_type = ? AND entity_id = ? LIMIT 1');
    $stmt->execute([$type, $id]);
    $ex = $stmt->fetchColumn();
    if ($ex === false || parse_iso_millis($delAt) >= parse_iso_millis((string) $ex)) {
        db_upsert($pdo, 'sync_tombstones', [
            'entity_type' => substr($type, 0, 32),
            'entity_id'   => substr($id, 0, 190),
            'deleted_at'  => substr($delAt, 0, 40),
            'deleted_by'  => substr(trim($deletedBy), 0, 64),
        ], ['entity_type', 'entity_id']);
    }
}

function clear_tombstone(PDO $pdo, string $entityType, string $entityId): void
{
    $type = trim($entityType);
    $id   = trim($entityId);
    if ($type === '' || $id === '') {
        return;
    }
    $pdo->prepare('DELETE FROM sync_tombstones WHERE entity_type = ? AND entity_id = ?')->execute([$type, $id]);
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
        'updatedAt' => (string) ($w['updated_at'] ?? ''),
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
            'syncUid'         => canonical_rep_sync_uid($r['sync_uid'] ?? '', (string) $r['sku'], (string) $r['target_shelf'], (string) $r['created_at']),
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

    $tombRows = $pdo->query('SELECT entity_type, entity_id, deleted_at, deleted_by FROM sync_tombstones ORDER BY deleted_at DESC LIMIT 2000')->fetchAll();
    $tombOut  = array_map(fn($t) => [
        'entityType' => (string) $t['entity_type'],
        'entityId'   => (string) $t['entity_id'],
        'deletedAt'  => (string) $t['deleted_at'],
        'deletedBy'  => (string) $t['deleted_by'],
    ], $tombRows);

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
        'tombstones'        => $tombOut,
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
            'deletedRecords'       => 0,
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
    $deletedRecords   = 0;
    $tombChanged      = 0;
    $addedLogs        = 0;
    $mixedCount       = 0;
    $repCount         = 0;
    $warehousesCount  = 0;
    $receivingCount   = 0;
    $barcodesCount    = 0;

    // Pripravi množico dedup ključev prihajajočih logov in prihajajočih inventur ('adjust') pred korakom 2
    $incomingLogs = is_array($payload['logs'] ?? null) ? $payload['logs'] : [];
    $incomingLogKeys = [];
    $incomingAdjustByStock = [];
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
        $incomingLogKeys[$dk] = true;

        if ($changeType === 'adjust' && $sku !== '' && $shelf !== '' && strpos($shelf, '➔') === false) {
            $sid = build_stock_id($sku, $bNum, $shelf);
            $lMs = parse_iso_millis($ts);
            if ($lMs > ($incomingAdjustByStock[$sid] ?? 0)) {
                $incomingAdjustByStock[$sid] = $lMs;
            }
        }
    }

    $pdo->beginTransaction();
    try {
        // 0a. Tombstones (zapisi o brisanjih): združi in uveljavi PRED ostalimi tabelami
        $tombMap = [];
        foreach ($pdo->query('SELECT entity_type, entity_id, deleted_at, deleted_by FROM sync_tombstones')->fetchAll() as $tb) {
            $k = $tb['entity_type'] . '|' . $tb['entity_id'];
            $tombMap[$k] = [
                'type'       => (string) $tb['entity_type'],
                'id'         => (string) $tb['entity_id'],
                'deleted_at' => (string) $tb['deleted_at'],
                'deleted_by' => (string) $tb['deleted_by'],
                'ms'         => parse_iso_millis((string) $tb['deleted_at']),
            ];
        }

        $incTombstones = is_array($payload['tombstones'] ?? null) ? $payload['tombstones'] : [];
        foreach ($incTombstones as $tb) {
            if (!is_array($tb)) {
                continue;
            }
            $tType = trim((string) ($tb['entityType'] ?? ''));
            $tId   = trim((string) ($tb['entityId'] ?? ''));
            $tDel  = trim((string) ($tb['deletedAt'] ?? ''));
            if ($tType === '' || $tId === '' || $tDel === '') {
                continue;
            }
            if ($tType === 'warehouse' && is_default_warehouse_id($tId)) {
                continue;
            }
            $tMs = parse_iso_millis($tDel);
            if ($tMs <= 0) {
                continue;
            }
            if ($clientBeforeWipe && $tMs <= $serverWipeMs) {
                continue;
            }
            $tBy = substr(trim((string) ($tb['deletedBy'] ?? '')), 0, 64);
            $k   = "{$tType}|{$tId}";
            if (!isset($tombMap[$k]) || $tMs > $tombMap[$k]['ms']) {
                db_upsert($pdo, 'sync_tombstones', [
                    'entity_type' => substr($tType, 0, 32),
                    'entity_id'   => substr($tId, 0, 190),
                    'deleted_at'  => substr($tDel, 0, 40),
                    'deleted_by'  => $tBy,
                ], ['entity_type', 'entity_id']);
                $tombMap[$k] = [
                    'type'       => $tType,
                    'id'         => $tId,
                    'deleted_at' => $tDel,
                    'deleted_by' => $tBy,
                    'ms'         => $tMs,
                ];
                $tombChanged++;
            }
        }

        $stmtArtTs   = $pdo->prepare('SELECT last_updated FROM articles WHERE sku = ? LIMIT 1');
        $stmtStkBySku = $pdo->prepare('SELECT id, last_updated FROM stock_locations WHERE sku = ?');
        $stmtDelStkById = $pdo->prepare('DELETE FROM stock_locations WHERE id = ?');
        $stmtBcBySku = $pdo->prepare('SELECT barcode, created_at FROM article_barcodes WHERE sku = ?');
        $stmtDelBc   = $pdo->prepare('DELETE FROM article_barcodes WHERE barcode = ?');
        $stmtRepBySku = $pdo->prepare('SELECT id, sync_uid, target_shelf, created_at, completed_at FROM replenishment_list WHERE sku = ?');
        $stmtDelRepById = $pdo->prepare('DELETE FROM replenishment_list WHERE id = ?');
        $stmtStkTs   = $pdo->prepare('SELECT last_updated FROM stock_locations WHERE id = ? LIMIT 1');
        $stmtBcTs    = $pdo->prepare('SELECT created_at FROM article_barcodes WHERE barcode = ? LIMIT 1');
        $stmtMixTs   = $pdo->prepare('SELECT updated_at, created_at FROM mixed_boxes WHERE box_id = ? LIMIT 1');
        $stmtStkByBox = $pdo->prepare('SELECT id, last_updated FROM stock_locations WHERE box_id = ?');
        $stmtRepChk  = $pdo->prepare('SELECT id, sku, target_shelf, created_at, completed_at FROM replenishment_list WHERE sync_uid = ? LIMIT 1');
        $stmtRecTs   = $pdo->prepare('SELECT started_at, finished_at FROM receiving_sessions WHERE id = ? LIMIT 1');
        $stmtWhTs    = $pdo->prepare('SELECT updated_at FROM warehouses WHERE id = ? LIMIT 1');

        foreach (array_keys($tombMap) as $k) {
            if (!isset($tombMap[$k])) {
                continue;
            }
            $t     = $tombMap[$k];
            $tType = $t['type'];
            $tId   = $t['id'];
            $tMs   = $t['ms'];
            $tIso  = $t['deleted_at'];

            if ($tType === 'article') {
                $stmtArtTs->execute([$tId]);
                $exTs = $stmtArtTs->fetchColumn();
                if ($exTs !== false) {
                    if (parse_iso_millis((string) $exTs) <= $tMs) {
                        $stmtStkBySku->execute([$tId]);
                        foreach ($stmtStkBySku->fetchAll() as $sr) {
                            if (parse_iso_millis((string) $sr['last_updated']) <= $tMs) {
                                $stmtDelStkById->execute([$sr['id']]);
                                record_tombstone($pdo, 'stock_location', (string) $sr['id'], $tIso, $t['deleted_by']);
                                $tombMap['stock_location|' . $sr['id']] = [
                                    'type' => 'stock_location', 'id' => (string) $sr['id'], 'deleted_at' => $tIso, 'deleted_by' => $t['deleted_by'], 'ms' => $tMs,
                                ];
                            }
                        }
                        $stmtBcBySku->execute([$tId]);
                        foreach ($stmtBcBySku->fetchAll() as $br) {
                            if (parse_iso_millis((string) $br['created_at']) <= $tMs) {
                                $stmtDelBc->execute([$br['barcode']]);
                                record_tombstone($pdo, 'barcode', (string) $br['barcode'], $tIso, $t['deleted_by']);
                                $tombMap['barcode|' . $br['barcode']] = [
                                    'type' => 'barcode', 'id' => (string) $br['barcode'], 'deleted_at' => $tIso, 'deleted_by' => $t['deleted_by'], 'ms' => $tMs,
                                ];
                            }
                        }
                        $stmtRepBySku->execute([$tId]);
                        foreach ($stmtRepBySku->fetchAll() as $rr) {
                            $rrMs = max(parse_iso_millis((string) $rr['created_at']), parse_iso_millis((string) ($rr['completed_at'] ?? '')));
                            if ($rrMs <= $tMs) {
                                $rUid = canonical_rep_sync_uid($rr['sync_uid'] ?? '', $tId, (string) $rr['target_shelf'], (string) $rr['created_at']);
                                $stmtDelRepById->execute([(int) $rr['id']]);
                                record_tombstone($pdo, 'replenishment', $rUid, $tIso, $t['deleted_by']);
                                $tombMap['replenishment|' . $rUid] = [
                                    'type' => 'replenishment', 'id' => $rUid, 'deleted_at' => $tIso, 'deleted_by' => $t['deleted_by'], 'ms' => $tMs,
                                ];
                            }
                        }
                        $pdo->prepare('DELETE FROM articles WHERE sku = ?')->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'article', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'stock_location') {
                $stmtStkTs->execute([$tId]);
                $exTs = $stmtStkTs->fetchColumn();
                if ($exTs !== false) {
                    if (parse_iso_millis((string) $exTs) <= $tMs) {
                        $stmtDelStkById->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'stock_location', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'barcode') {
                $stmtBcTs->execute([$tId]);
                $exTs = $stmtBcTs->fetchColumn();
                if ($exTs !== false) {
                    if (parse_iso_millis((string) $exTs) <= $tMs) {
                        $stmtDelBc->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'barcode', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'mixed_box') {
                $stmtMixTs->execute([$tId]);
                $ex = $stmtMixTs->fetch();
                if ($ex) {
                    $exMs = max(parse_iso_millis((string) $ex['updated_at']), parse_iso_millis((string) $ex['created_at']));
                    if ($exMs <= $tMs) {
                        $stmtStkByBox->execute([$tId]);
                        foreach ($stmtStkByBox->fetchAll() as $sr) {
                            if (parse_iso_millis((string) $sr['last_updated']) <= $tMs) {
                                $stmtDelStkById->execute([$sr['id']]);
                                record_tombstone($pdo, 'stock_location', (string) $sr['id'], $tIso, $t['deleted_by']);
                                $tombMap['stock_location|' . $sr['id']] = [
                                    'type' => 'stock_location', 'id' => (string) $sr['id'], 'deleted_at' => $tIso, 'deleted_by' => $t['deleted_by'], 'ms' => $tMs,
                                ];
                            }
                        }
                        $pdo->prepare('DELETE FROM mixed_boxes WHERE box_id = ?')->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'mixed_box', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'replenishment') {
                $stmtRepChk->execute([$tId]);
                $ex = $stmtRepChk->fetch();
                if ($ex) {
                    $exMs = max(parse_iso_millis((string) $ex['created_at']), parse_iso_millis((string) ($ex['completed_at'] ?? '')));
                    if ($exMs <= $tMs) {
                        $stmtDelRepById->execute([(int) $ex['id']]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'replenishment', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'receiving_session') {
                $stmtRecTs->execute([$tId]);
                $ex = $stmtRecTs->fetch();
                if ($ex) {
                    $exMs = max(parse_iso_millis((string) $ex['started_at']), parse_iso_millis((string) ($ex['finished_at'] ?? '')));
                    if ($exMs <= $tMs) {
                        $pdo->prepare('DELETE FROM receiving_sessions WHERE id = ?')->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'receiving_session', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            } elseif ($tType === 'warehouse' && !is_default_warehouse_id($tId)) {
                $stmtWhTs->execute([$tId]);
                $exTs = $stmtWhTs->fetchColumn();
                if ($exTs !== false) {
                    if (parse_iso_millis((string) $exTs) <= $tMs) {
                        $pdo->prepare('DELETE FROM warehouses WHERE id = ?')->execute([$tId]);
                        $deletedRecords++;
                    } else {
                        clear_tombstone($pdo, 'warehouse', $tId);
                        unset($tombMap[$k]);
                        $tombChanged++;
                    }
                }
            }
        }

        // 0b. Lokacije (warehouses)
        $incWh = is_array($payload['warehouses'] ?? null) ? $payload['warehouses'] : [];
        $stmtGetWh = $pdo->prepare('SELECT * FROM warehouses WHERE id = ?');
        foreach ($incWh as $w) {
            if (!is_array($w)) {
                continue;
            }
            $wid   = trim((string) ($w['id'] ?? ''));
            $wname = trim((string) ($w['name'] ?? ''));
            if ($wid === '' || $wname === '') {
                continue;
            }
            $whUpdated = trim((string) ($w['updatedAt'] ?? ''));
            $whMs      = parse_iso_millis($whUpdated);
            if (!is_default_warehouse_id($wid) && isset($tombMap["warehouse|{$wid}"])) {
                if ($whMs <= $tombMap["warehouse|{$wid}"]['ms']) {
                    continue;
                }
                clear_tombstone($pdo, 'warehouse', $wid);
                unset($tombMap["warehouse|{$wid}"]);
                $tombChanged++;
            }
            $stmtGetWh->execute([$wid]);
            $exWh = $stmtGetWh->fetch();
            $whRow = [
                'id'         => $wid,
                'name'       => $wname,
                'is_store'   => !empty($w['isStore']) ? 1 : 0,
                'is_default' => !empty($w['isDefault']) ? 1 : 0,
                'color_hex'  => trim((string) ($w['colorHex'] ?? '')) ?: '#38bdf8',
                'updated_at' => $whUpdated,
            ];
            if (!$exWh) {
                db_upsert($pdo, 'warehouses', $whRow, ['id']);
                $warehousesCount++;
            } else {
                $exWhMs  = parse_iso_millis((string) ($exWh['updated_at'] ?? ''));
                $differs = ((string) $exWh['name'] !== $whRow['name'])
                    || ((int) $exWh['is_store'] !== $whRow['is_store'])
                    || ((string) $exWh['color_hex'] !== $whRow['color_hex']);
                if ($whMs > $exWhMs || ($whMs === $exWhMs && $differs)) {
                    db_upsert($pdo, 'warehouses', $whRow, ['id']);
                    $warehousesCount++;
                }
            }
        }

        // 1. Artikli (LWW po lastUpdated + zaščita pred vstajanjem)
        $incArticles = is_array($payload['articles'] ?? null) ? $payload['articles'] : [];
        $stmtGetArt  = $pdo->prepare('SELECT * FROM articles WHERE sku = ?');
        foreach ($incArticles as $a) {
            if (!is_array($a)) {
                continue;
            }
            $sku = trim((string) ($a['sku'] ?? ''));
            if ($sku === '') {
                continue;
            }
            $rawUpdated = trim((string) ($a['lastUpdated'] ?? ''));
            $incMs      = parse_iso_millis($rawUpdated);
            if ($clientBeforeWipe && $incMs <= $serverWipeMs) {
                continue;
            }
            $incUpdated = $rawUpdated !== '' ? $rawUpdated : $now;
            if ($incMs === 0) {
                $incMs = parse_iso_millis($incUpdated);
            }

            if (isset($tombMap["article|{$sku}"])) {
                if ($incMs <= $tombMap["article|{$sku}"]['ms']) {
                    continue;
                }
                clear_tombstone($pdo, 'article', $sku);
                unset($tombMap["article|{$sku}"]);
                $tombChanged++;
            }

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
            } else {
                $exMs    = parse_iso_millis((string) $ex['last_updated']);
                $differs = ((string) $ex['name'] !== $rowData['name'])
                    || ((string) $ex['category'] !== $rowData['category'])
                    || ((int) $ex['box_total'] !== $rowData['box_total'])
                    || ((int) $ex['min_quantity'] !== $rowData['min_quantity'])
                    || ((int) $ex['shelf_capacity'] !== $rowData['shelf_capacity'])
                    || ((string) $ex['shelf_location'] !== $rowData['shelf_location'])
                    || ((string) $ex['category_type'] !== $rowData['category_type'])
                    || ((string) $ex['primary_warehouse'] !== $rowData['primary_warehouse'])
                    || ((string) $ex['unit'] !== $rowData['unit'])
                    || ((string) $ex['notes'] !== $rowData['notes']);
                if ($incMs > $exMs || ($incMs === $exMs && $differs)) {
                    db_upsert($pdo, 'articles', $rowData, ['sku']);
                    $updatedRecords++;
                }
            }
        }

        // Preberi najnovejše strežniške in prihajajoče inventurne izravnave ('adjust') za posamezno polico
        $latestAdjustByStock = $incomingAdjustByStock;
        $serverLogsAll = $pdo->query("SELECT * FROM logs WHERE shelf != '' AND change_type IN ('in','out','adjust')")->fetchAll();
        $serverDeltasByStock = [];
        foreach ($serverLogsAll as $sl) {
            $slShelf = (string) $sl['shelf'];
            if (strpos($slShelf, '➔') !== false) {
                continue;
            }
            $sid  = build_stock_id((string) $sl['sku'], (int) $sl['box_num'], $slShelf);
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
            $incPrimary = !empty($st['isPrimary']) ? 1 : 0;
            $rawUpdated = trim((string) ($st['lastUpdated'] ?? ''));
            $incTsMs    = parse_iso_millis($rawUpdated);
            if ($clientBeforeWipe && $incTsMs <= $serverWipeMs) {
                continue;
            }
            $incUpdated = $rawUpdated !== '' ? $rawUpdated : $now;
            if ($incTsMs === 0) {
                $incTsMs = parse_iso_millis($incUpdated);
            }

            $artTombMs = $tombMap["article|{$sku}"]['ms'] ?? 0;
            $stkTombMs = $tombMap["stock_location|{$id}"]['ms'] ?? 0;
            $effTombMs = max($artTombMs, $stkTombMs);
            if ($effTombMs > 0 && $incTsMs <= $effTombMs) {
                continue;
            }
            if ($stkTombMs > 0 && $incTsMs > $stkTombMs && ($artTombMs === 0 || $incTsMs > $artTombMs)) {
                clear_tombstone($pdo, 'stock_location', $id);
                unset($tombMap["stock_location|{$id}"]);
                $tombChanged++;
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
                    'is_primary'   => $incPrimary,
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
                    // po zadnji sinhronizaciji klienta ($clientLastSyncMs) in po zadnji inventuri, jih prištejemo!
                    $unseenServerDelta = 0;
                    if ($clientLastSyncMs > 0 && !empty($serverDeltasByStock[$id])) {
                        $minAuditMs = $latestAdjustByStock[$id] ?? 0;
                        foreach ($serverDeltasByStock[$id] as $srvLog) {
                            $srvMs = parse_iso_millis((string) $srvLog['timestamp']);
                            $srvDk = (string) $srvLog['dedup_key'];
                            if ($srvMs > $clientLastSyncMs && !isset($incomingLogKeys[$srvDk]) && $srvMs >= $minAuditMs) {
                                $unseenServerDelta += (int) $srvLog['change_amount'];
                            }
                        }
                        if ($unseenServerDelta !== 0) {
                            $finalCount   = max(0, $finalCount + $unseenServerDelta);
                            $finalUpdated = format_iso_millis(max(parse_iso_millis($now), $existTsMs, $incTsMs) + 1);
                        }
                    }

                    $differs = ((int) $ex['count'] !== $finalCount)
                        || ((string) $ex['warehouse'] !== $wh)
                        || ((int) $ex['is_primary'] !== $incPrimary)
                        || ((string) ($ex['box_id'] ?? '') !== (string) ($boxId ?? ''))
                        || ((string) $ex['shelf'] !== $shelf);

                    if ($incTsMs > $existTsMs || ($incTsMs === $existTsMs && ($differs || $unseenServerDelta !== 0))) {
                        db_upsert($pdo, 'stock_locations', [
                            'id'           => $id,
                            'sku'          => $sku,
                            'box_num'      => $boxNum,
                            'shelf'        => $shelf,
                            'warehouse'    => $wh,
                            'box_id'       => $boxId,
                            'count'        => $finalCount,
                            'is_primary'   => $incPrimary,
                            'last_updated' => $finalUpdated,
                        ], ['id']);
                        $updatedRecords++;
                    }
                    $overwrittenByRemote[$id] = $incTsMs;
                }
                // Če ima strežnik novejši zapis ($existTsMs > $incTsMs), ga ohranimo;
                // prihajajoči novi 'in'/'out' logi se bodo prišteli v koraku 5.
            }
        }

        // 3. Mešane škatle (LWW po updatedAt + tombstone)
        $incMixed = is_array($payload['mixedBoxes'] ?? null) ? $payload['mixedBoxes'] : [];
        $stmtGetMixed = $pdo->prepare('SELECT * FROM mixed_boxes WHERE box_id = ?');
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
            $updMs     = max(parse_iso_millis($updatedAt), parse_iso_millis($createdAt));

            if (isset($tombMap["mixed_box|{$boxId}"])) {
                if ($updMs <= $tombMap["mixed_box|{$boxId}"]['ms']) {
                    continue;
                }
                clear_tombstone($pdo, 'mixed_box', $boxId);
                unset($tombMap["mixed_box|{$boxId}"]);
                $tombChanged++;
            }

            $itemsJson = json_encode($m['items'] ?? [], JSON_UNESCAPED_UNICODE);
            if (!is_string($itemsJson)) {
                $itemsJson = '[]';
            }
            $rowData = [
                'box_id'      => $boxId,
                'box_number'  => trim((string) ($m['boxNumber'] ?? '')) ?: $boxId,
                'warehouse'   => trim((string) ($m['warehouse'] ?? '')) ?: 'zgornje',
                'shelf'       => trim((string) ($m['shelf'] ?? '')) ?: 'Brez lokacije',
                'notes'       => (string) ($m['notes'] ?? ''),
                'total_items' => max(0, (int) ($m['totalItems'] ?? 0)),
                'items_json'  => $itemsJson,
                'created_at'  => $createdAt,
                'updated_at'  => $updatedAt,
            ];

            $stmtGetMixed->execute([$boxId]);
            $ex = $stmtGetMixed->fetch();
            if (!$ex) {
                db_upsert($pdo, 'mixed_boxes', $rowData, ['box_id']);
                $mixedCount++;
            } else {
                $exMs    = parse_iso_millis((string) $ex['updated_at']);
                $differs = ((string) $ex['box_number'] !== $rowData['box_number'])
                    || ((string) $ex['warehouse'] !== $rowData['warehouse'])
                    || ((string) $ex['shelf'] !== $rowData['shelf'])
                    || ((string) $ex['notes'] !== $rowData['notes'])
                    || ((int) $ex['total_items'] !== $rowData['total_items'])
                    || ((string) $ex['items_json'] !== $rowData['items_json']);
                if ($updMs > $exMs || ($updMs === $exMs && $differs)) {
                    db_upsert($pdo, 'mixed_boxes', $rowData, ['box_id']);
                    $mixedCount++;
                }
            }
        }

        // 4. Nabiralni seznam polic (ujemanje izključno po syncUid, brez trkov lokalnih ID-jev)
        $incReps = is_array($payload['replenishmentList'] ?? null) ? $payload['replenishmentList'] : [];
        $stmtGetRepByUid = $pdo->prepare('SELECT * FROM replenishment_list WHERE sync_uid = ? LIMIT 1');
        $stmtGetRep = $pdo->prepare('SELECT * FROM replenishment_list WHERE sku = ? AND target_shelf = ? AND created_at = ? LIMIT 1');
        foreach ($incReps as $r) {
            if (!is_array($r)) {
                continue;
            }
            $sku = trim((string) ($r['sku'] ?? ''));
            if ($sku === '') {
                continue;
            }
            $incStatus   = trim((string) ($r['status'] ?? '')) ?: 'pending';
            $rawCreated  = trim((string) ($r['createdAt'] ?? ''));
            $rawComp     = trim((string) ($r['completedAt'] ?? ''));
            $repTsMs     = max(parse_iso_millis($rawCreated), parse_iso_millis($rawComp));
            if ($clientBeforeWipe && $repTsMs <= $serverWipeMs) {
                continue;
            }
            $incCreated  = $rawCreated !== '' ? $rawCreated : $now;
            $targetShelf = trim((string) ($r['targetShelf'] ?? '')) ?: 'Prodajne police';
            $syncUid     = canonical_rep_sync_uid(isset($r['syncUid']) ? (string) $r['syncUid'] : '', $sku, $targetShelf, $incCreated);

            $artTombMs = $tombMap["article|{$sku}"]['ms'] ?? 0;
            $repTombMs = $tombMap["replenishment|{$syncUid}"]['ms'] ?? 0;
            $effTombMs = max($artTombMs, $repTombMs);
            if ($effTombMs > 0 && $repTsMs <= $effTombMs) {
                continue;
            }
            if ($repTombMs > 0 && $repTsMs > $repTombMs && ($artTombMs === 0 || $repTsMs > $artTombMs)) {
                clear_tombstone($pdo, 'replenishment', $syncUid);
                unset($tombMap["replenishment|{$syncUid}"]);
                $tombChanged++;
            }

            $stmtGetRepByUid->execute([$syncUid]);
            $existing = $stmtGetRepByUid->fetch();
            if (!$existing) {
                $stmtGetRep->execute([$sku, $targetShelf, $incCreated]);
                $existing = $stmtGetRep->fetch();
            }

            $repData = [
                'sync_uid'          => $syncUid,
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
                    'INSERT INTO replenishment_list (sync_uid, sku, name, needed_qty, current_shelf_qty, target_shelf, warehouse, source_location, box_id, status, transferred_qty, created_at, completed_at)
                     VALUES (:sync_uid, :sku, :name, :needed_qty, :current_shelf_qty, :target_shelf, :warehouse, :source_location, :box_id, :status, :transferred_qty, :created_at, :completed_at)'
                );
                $insRep->execute($repData);
                $repCount++;
            } elseif ($incStatus === 'completed' && $existing['status'] !== 'completed') {
                $repData['id'] = (int) $existing['id'];
                db_upsert($pdo, 'replenishment_list', $repData, ['id']);
                $repCount++;
            } elseif ($existing['status'] !== 'completed') {
                $incMs   = parse_iso_millis($incCreated);
                $exMs    = parse_iso_millis((string) $existing['created_at']);
                $differs = ((string) ($existing['sync_uid'] ?? '') !== $syncUid)
                    || ((int) $existing['needed_qty'] !== $repData['needed_qty'])
                    || ((string) $existing['source_location'] !== $repData['source_location']);
                if ($incMs > $exMs || ($incMs === $exMs && $differs)) {
                    $repData['id'] = (int) $existing['id'];
                    db_upsert($pdo, 'replenishment_list', $repData, ['id']);
                    $repCount++;
                }
            }
        }

        // 4b. Prevzemne seje (združevanje vnosov po ID + finished zmaga nad active)
        $incRec = is_array($payload['receivingSessions'] ?? null) ? $payload['receivingSessions'] : [];
        $stmtGetRec = $pdo->prepare('SELECT * FROM receiving_sessions WHERE id = ?');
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

            if (isset($tombMap["receiving_session|{$rsId}"])) {
                if ($recTsMs <= $tombMap["receiving_session|{$rsId}"]['ms']) {
                    continue;
                }
                clear_tombstone($pdo, 'receiving_session', $rsId);
                unset($tombMap["receiving_session|{$rsId}"]);
                $tombChanged++;
            }

            $incActive   = !empty($rs['active']) ? 1 : 0;
            $incBoxes    = max(0, (int) ($rs['totalBoxes'] ?? 0));
            $incInitJson = isset($rs['initialStockJson']) && is_string($rs['initialStockJson'])
                ? $rs['initialStockJson']
                : (json_encode($rs['initialStock'] ?? new stdClass(), JSON_UNESCAPED_UNICODE) ?: '{}');
            $incEntJson  = isset($rs['entriesJson']) && is_string($rs['entriesJson'])
                ? $rs['entriesJson']
                : (json_encode($rs['entries'] ?? [], JSON_UNESCAPED_UNICODE) ?: '[]');
            $incName     = trim((string) ($rs['name'] ?? '')) ?: 'Prevzem';
            $incWh       = trim((string) ($rs['warehouse'] ?? '')) ?: 'all';
            $incStarted  = $rawStarted !== '' ? $rawStarted : $now;
            $incFinished = $rawFinished !== '' ? $rawFinished : null;

            $stmtGetRec->execute([$rsId]);
            $ex = $stmtGetRec->fetch();
            if (!$ex) {
                db_upsert($pdo, 'receiving_sessions', [
                    'id'                     => $rsId,
                    'name'                   => $incName,
                    'warehouse'              => $incWh,
                    'active'                 => $incActive,
                    'started_at'             => $incStarted,
                    'finished_at'            => $incFinished,
                    'initial_stock_json'     => $incInitJson,
                    'entries_json'           => $incEntJson,
                    'total_boxes'            => $incBoxes,
                    'unique_skus_count'      => max(0, (int) ($rs['uniqueSkusCount'] ?? 0)),
                    'total_completed_sets'   => max(0, (int) ($rs['totalCompletedSets'] ?? 0)),
                    'incomplete_items_count' => max(0, (int) ($rs['incompleteItemsCount'] ?? 0)),
                ], ['id']);
                $receivingCount++;
            } else {
                // Združi vnose iz obeh naprav po ID, da noben sken ne izgine
                $exEntries = json_decode((string) $ex['entries_json'], true);
                if (!is_array($exEntries)) {
                    $exEntries = [];
                }
                $inEntries = json_decode($incEntJson, true);
                if (!is_array($inEntries)) {
                    $inEntries = [];
                }
                $mergedEntriesMap = [];
                foreach (array_merge($exEntries, $inEntries) as $ent) {
                    if (!is_array($ent)) {
                        continue;
                    }
                    $eid = trim((string) ($ent['id'] ?? ''));
                    if ($eid === '') {
                        $eid = ((string) ($ent['timestamp'] ?? '')) . '|' . ((string) ($ent['sku'] ?? '')) . '|' . ((string) ($ent['boxNum'] ?? '')) . '|' . ((string) ($ent['shelf'] ?? '')) . '|' . ((string) ($ent['count'] ?? ''));
                    }
                    if (!isset($mergedEntriesMap[$eid])) {
                        $mergedEntriesMap[$eid] = $ent;
                    }
                }
                $mergedEntries = array_values($mergedEntriesMap);
                usort($mergedEntries, fn($x, $y) => strcmp((string) ($x['timestamp'] ?? ''), (string) ($y['timestamp'] ?? '')));

                $exInit = json_decode((string) $ex['initial_stock_json'], true);
                if (!is_array($exInit)) {
                    $exInit = [];
                }
                $inInit = json_decode($incInitJson, true);
                if (!is_array($inInit)) {
                    $inInit = [];
                }
                $mergedInit = $exInit;
                foreach ($inInit as $kSku => $bMap) {
                    if (!isset($mergedInit[$kSku])) {
                        $mergedInit[$kSku] = $bMap;
                    }
                }

                $mergedActive   = ($incActive === 0 || ((int) $ex['active']) === 0) ? 0 : 1;
                $mergedFinished = $ex['finished_at'] ?: $incFinished;
                if ($incActive === 0 && $incFinished !== null) {
                    $mergedFinished = $incFinished;
                }

                $mergedEntJson = json_encode($mergedEntries, JSON_UNESCAPED_UNICODE) ?: '[]';
                $mergedInitJson = empty($mergedInit) ? '{}' : (json_encode($mergedInit, JSON_UNESCAPED_UNICODE) ?: '{}');

                $calcBoxes = 0;
                $calcSkus  = [];
                foreach ($mergedEntries as $me) {
                    $calcBoxes += max(0, (int) ($me['count'] ?? 0));
                    if (!empty($me['sku'])) {
                        $calcSkus[(string) $me['sku']] = true;
                    }
                }
                $mergedTotalBoxes = max($calcBoxes, $incBoxes, (int) $ex['total_boxes']);
                $mergedUniqueSkus = max(count($calcSkus), (int) ($rs['uniqueSkusCount'] ?? 0), (int) $ex['unique_skus_count']);
                $mergedCompleted  = ($incActive === 0 && ((int) $ex['active']) === 1)
                    ? max(0, (int) ($rs['totalCompletedSets'] ?? 0))
                    : max((int) $ex['total_completed_sets'], (int) ($rs['totalCompletedSets'] ?? 0));
                $mergedIncomplete = ($incActive === 0 && ((int) $ex['active']) === 1)
                    ? max(0, (int) ($rs['incompleteItemsCount'] ?? 0))
                    : max((int) $ex['incomplete_items_count'], (int) ($rs['incompleteItemsCount'] ?? 0));

                $differs = ($mergedActive !== (int) $ex['active'])
                    || ((string) ($ex['finished_at'] ?? '') !== (string) ($mergedFinished ?? ''))
                    || (count($mergedEntries) !== count($exEntries))
                    || ($mergedInitJson !== (string) $ex['initial_stock_json'])
                    || ($mergedTotalBoxes !== (int) $ex['total_boxes'])
                    || ($incWh !== (string) $ex['warehouse'] && $incActive === 1);

                if ($differs) {
                    db_upsert($pdo, 'receiving_sessions', [
                        'id'                     => $rsId,
                        'name'                   => $incName !== 'Prevzem' ? $incName : (string) $ex['name'],
                        'warehouse'              => $incWh,
                        'active'                 => $mergedActive,
                        'started_at'             => (string) $ex['started_at'],
                        'finished_at'            => $mergedFinished,
                        'initial_stock_json'     => $mergedInitJson,
                        'entries_json'           => $mergedEntJson,
                        'total_boxes'            => $mergedTotalBoxes,
                        'unique_skus_count'      => $mergedUniqueSkus,
                        'total_completed_sets'   => $mergedCompleted,
                        'incomplete_items_count' => $mergedIncomplete,
                    ], ['id']);
                    $receivingCount++;
                }
            }
        }

        // 4c. Povezane črtne kode (LWW po createdAt + tombstone)
        $incBarcodes = is_array($payload['barcodes'] ?? null) ? $payload['barcodes'] : [];
        $stmtGetBc = $pdo->prepare('SELECT * FROM article_barcodes WHERE barcode = ?');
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
            $bcMs       = parse_iso_millis($rawCreated);
            if ($clientBeforeWipe && $bcMs <= $serverWipeMs) {
                continue;
            }
            $createdAt = $rawCreated !== '' ? $rawCreated : $now;
            if ($bcMs === 0) {
                $bcMs = parse_iso_millis($createdAt);
            }

            $artTombMs = $tombMap["article|{$sku}"]['ms'] ?? 0;
            $bcTombMs  = $tombMap["barcode|{$code}"]['ms'] ?? 0;
            $effTombMs = max($artTombMs, $bcTombMs);
            if ($effTombMs > 0 && $bcMs <= $effTombMs) {
                continue;
            }
            if ($bcTombMs > 0 && $bcMs > $bcTombMs && ($artTombMs === 0 || $bcMs > $artTombMs)) {
                clear_tombstone($pdo, 'barcode', $code);
                unset($tombMap["barcode|{$code}"]);
                $tombChanged++;
            }

            $bcBoxNum = max(1, (int) ($bc['boxNum'] ?? 1));
            $bcLabel  = substr(trim((string) ($bc['label'] ?? '')), 0, 120);

            $stmtGetBc->execute([$code]);
            $ex = $stmtGetBc->fetch();
            if (!$ex) {
                db_upsert($pdo, 'article_barcodes', [
                    'barcode'    => $code,
                    'sku'        => $sku,
                    'box_num'    => $bcBoxNum,
                    'label'      => $bcLabel,
                    'created_at' => $createdAt,
                ], ['barcode']);
                $barcodesCount++;
            } else {
                $exMs    = parse_iso_millis((string) $ex['created_at']);
                $differs = ((string) $ex['sku'] !== $sku)
                    || ((int) $ex['box_num'] !== $bcBoxNum)
                    || ((string) $ex['label'] !== $bcLabel);
                if ($bcMs > $exMs || ($bcMs === $exMs && $differs)) {
                    db_upsert($pdo, 'article_barcodes', [
                        'barcode'    => $code,
                        'sku'        => $sku,
                        'box_num'    => $bcBoxNum,
                        'label'      => $bcLabel,
                        'created_at' => $createdAt,
                    ], ['barcode']);
                    $barcodesCount++;
                }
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

            // Primer A: varna delta projekcija samo če ta log ni že zajet v LWW posnetku iz koraka 2,
            // ni pokrit z izbrisom (tombstone) in ni starejši od morebitne novejše inventure ('adjust') na tej polici.
            if ($delta !== 0 && $sku !== '' && $shelf !== '' && strpos($shelf, '➔') === false && in_array($changeType, ['in', 'out'], true)) {
                $stockId = build_stock_id($sku, $bNum, $shelf);
                $logMs   = parse_iso_millis($ts);
                $tombMs  = max($tombMap["stock_location|{$stockId}"]['ms'] ?? 0, $tombMap["article|{$sku}"]['ms'] ?? 0);
                if ($tombMs > 0 && $logMs <= $tombMs) {
                    continue;
                }

                $overwrittenAt = $overwrittenByRemote[$stockId] ?? null;
                $lastAdjustAt  = $latestAdjustByStock[$stockId] ?? 0;

                $alreadyCapturedByRemote = ($overwrittenAt !== null) && ($logMs <= $overwrittenAt + 2000);
                $supersededByAudit       = ($lastAdjustAt > 0) && ($logMs < $lastAdjustAt);

                if (!$alreadyCapturedByRemote && !$supersededByAudit) {
                    $stmtGetStock->execute([$stockId]);
                    $curr = $stmtGetStock->fetch();
                    if ($curr) {
                        $newCount = max(0, ((int) $curr['count']) + $delta);
                        $convTs   = format_iso_millis(max(parse_iso_millis($now), parse_iso_millis((string) $curr['last_updated']), $logMs) + 1);
                        $updSt = $pdo->prepare('UPDATE stock_locations SET count = ?, last_updated = ? WHERE id = ?');
                        $updSt->execute([$newCount, $convTs, $stockId]);
                        $updatedRecords++;
                    }
                }
            }
        }

        $totalChanges = $addedArticles + $updatedRecords + $deletedRecords + $tombChanged + $addedLogs + $mixedCount + $repCount + $warehousesCount + $receivingCount + $barcodesCount;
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
        'deletedRecords'       => $deletedRecords,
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
