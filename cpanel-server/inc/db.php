<?php
declare(strict_types=1);

/**
 * Podatkovni sloj PDO (SQLite ali MySQL/MariaDB) in migracija sheme.
 */

function load_app_config(): array
{
    $cfgPath = __DIR__ . '/../config.php';
    if (!is_file($cfgPath)) {
        $cfgPath = __DIR__ . '/../config.sample.php';
    }
    $cfg = require $cfgPath;
    if (!is_array($cfg)) {
        throw new RuntimeException('Neveljavna konfiguracija strežnika.');
    }
    return $cfg;
}

function get_pdo(array $cfg): PDO
{
    $driver = strtolower((string) ($cfg['db_driver'] ?? 'sqlite'));

    if ($driver === 'mysql') {
        $host = (string) ($cfg['mysql_host'] ?? 'localhost');
        $port = (int) ($cfg['mysql_port'] ?? 3306);
        $db   = (string) ($cfg['mysql_db'] ?? '');
        $user = (string) ($cfg['mysql_user'] ?? '');
        $pass = (string) ($cfg['mysql_pass'] ?? '');
        $dsn  = "mysql:host={$host};port={$port};dbname={$db};charset=utf8mb4";
        $pdo = new PDO($dsn, $user, $pass, [
            PDO::ATTR_ERRMODE            => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
            PDO::ATTR_EMULATE_PREPARES   => false,
        ]);
    } else {
        $driver = 'sqlite';
        $sqlitePath = (string) ($cfg['sqlite_path'] ?? (__DIR__ . '/../storage/skladisce.sqlite'));
        $dir = dirname($sqlitePath);
        if (!is_dir($dir)) {
            if (!mkdir($dir, 0750, true) && !is_dir($dir)) {
                throw new RuntimeException('Ni mogoče ustvariti mape storage/.');
            }
        }
        $pdo = new PDO('sqlite:' . $sqlitePath, null, null, [
            PDO::ATTR_ERRMODE            => PDO::ERRMODE_EXCEPTION,
            PDO::ATTR_DEFAULT_FETCH_MODE => PDO::FETCH_ASSOC,
            PDO::ATTR_EMULATE_PREPARES   => false,
        ]);
        $pdo->exec('PRAGMA journal_mode = WAL;');
        $pdo->exec('PRAGMA busy_timeout = 5000;');
        $pdo->exec('PRAGMA foreign_keys = ON;');
    }

    ensure_schema($pdo, $driver);
    return $pdo;
}

function get_db_driver(PDO $pdo): string
{
    return strtolower((string) $pdo->getAttribute(PDO::ATTR_DRIVER_NAME)) === 'mysql' ? 'mysql' : 'sqlite';
}

function ensure_schema(PDO $pdo, string $driver): void
{
    static $initialized = [];
    $key = spl_object_id($pdo);
    if (isset($initialized[$key])) {
        return;
    }

    $isMysql = ($driver === 'mysql');
    $autoPk  = $isMysql ? 'BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY' : 'INTEGER PRIMARY KEY AUTOINCREMENT';
    $tinyInt = $isMysql ? 'TINYINT(1)' : 'INTEGER';
    $bigInt  = $isMysql ? 'BIGINT' : 'INTEGER';
    $longTxt = $isMysql ? 'LONGTEXT' : 'TEXT';
    $engine  = $isMysql ? ' ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci' : '';

    $ddl = [
        "CREATE TABLE IF NOT EXISTS users (
            id {$autoPk},
            username VARCHAR(64) NOT NULL UNIQUE,
            display_name VARCHAR(120) NOT NULL,
            password_hash VARCHAR(255) NOT NULL,
            role VARCHAR(20) NOT NULL DEFAULT 'staff',
            is_active {$tinyInt} NOT NULL DEFAULT 1,
            created_at VARCHAR(40) NOT NULL,
            last_login_at VARCHAR(40) DEFAULT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS api_tokens (
            id {$autoPk},
            user_id {$bigInt}" . ($isMysql ? ' UNSIGNED' : '') . " NOT NULL,
            token_hash VARCHAR(64) NOT NULL UNIQUE,
            device_id VARCHAR(32) NOT NULL DEFAULT '',
            device_name VARCHAR(120) NOT NULL DEFAULT '',
            created_at VARCHAR(40) NOT NULL,
            last_used_at VARCHAR(40) DEFAULT NULL,
            expires_at VARCHAR(40) NOT NULL,
            revoked {$tinyInt} NOT NULL DEFAULT 0,
            CONSTRAINT fk_tokens_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS login_attempts (
            id {$autoPk},
            ip_address VARCHAR(64) NOT NULL,
            username VARCHAR(64) NOT NULL,
            attempted_at {$bigInt} NOT NULL,
            success {$tinyInt} NOT NULL DEFAULT 0
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS sync_meta (
            meta_key VARCHAR(64) NOT NULL PRIMARY KEY,
            meta_value TEXT NOT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS warehouses (
            id VARCHAR(64) NOT NULL PRIMARY KEY,
            name VARCHAR(140) NOT NULL,
            is_store {$tinyInt} NOT NULL DEFAULT 0,
            is_default {$tinyInt} NOT NULL DEFAULT 0,
            color_hex VARCHAR(16) NOT NULL DEFAULT '#38bdf8',
            updated_at VARCHAR(40) NOT NULL DEFAULT ''
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS sync_tombstones (
            entity_type VARCHAR(32) NOT NULL,
            entity_id VARCHAR(190) NOT NULL,
            deleted_at VARCHAR(40) NOT NULL,
            deleted_by VARCHAR(64) NOT NULL DEFAULT '',
            PRIMARY KEY (entity_type, entity_id)
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS articles (
            sku VARCHAR(64) NOT NULL PRIMARY KEY,
            name VARCHAR(190) NOT NULL,
            category VARCHAR(100) NOT NULL DEFAULT 'Splošno',
            box_total INT NOT NULL DEFAULT 1,
            min_quantity INT NOT NULL DEFAULT 0,
            shelf_capacity INT NOT NULL DEFAULT 0,
            shelf_location VARCHAR(120) NOT NULL DEFAULT '',
            category_type VARCHAR(32) NOT NULL DEFAULT 'furniture',
            primary_warehouse VARCHAR(64) NOT NULL DEFAULT '',
            unit VARCHAR(32) NOT NULL DEFAULT 'kos',
            notes TEXT NOT NULL,
            last_updated VARCHAR(40) NOT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS stock_locations (
            id VARCHAR(190) NOT NULL PRIMARY KEY,
            sku VARCHAR(64) NOT NULL,
            box_num INT NOT NULL DEFAULT 1,
            shelf VARCHAR(120) NOT NULL DEFAULT 'Brez lokacije',
            warehouse VARCHAR(64) NOT NULL DEFAULT 'zgornje',
            box_id VARCHAR(64) DEFAULT NULL,
            count INT NOT NULL DEFAULT 0,
            is_primary {$tinyInt} NOT NULL DEFAULT 0,
            last_updated VARCHAR(40) NOT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS logs (
            id {$autoPk},
            dedup_key VARCHAR(190) NOT NULL UNIQUE,
            sku VARCHAR(64) NOT NULL,
            item_name VARCHAR(190) NOT NULL,
            box_num INT NOT NULL DEFAULT 1,
            shelf VARCHAR(120) NOT NULL DEFAULT '',
            change_type VARCHAR(32) NOT NULL,
            change_amount INT NOT NULL DEFAULT 0,
            resulting_qty INT NOT NULL DEFAULT 0,
            note TEXT NOT NULL,
            device_id VARCHAR(64) NOT NULL DEFAULT '',
            user_name VARCHAR(80) NOT NULL DEFAULT '',
            timestamp VARCHAR(40) NOT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS mixed_boxes (
            box_id VARCHAR(64) NOT NULL PRIMARY KEY,
            box_number VARCHAR(64) NOT NULL,
            warehouse VARCHAR(64) NOT NULL DEFAULT 'zgornje',
            shelf VARCHAR(120) NOT NULL DEFAULT 'Brez lokacije',
            notes TEXT NOT NULL,
            total_items INT NOT NULL DEFAULT 0,
            items_json {$longTxt} NOT NULL,
            created_at VARCHAR(40) NOT NULL,
            updated_at VARCHAR(40) NOT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS replenishment_list (
            id {$autoPk},
            sync_uid VARCHAR(96) NOT NULL DEFAULT '',
            sku VARCHAR(64) NOT NULL,
            name VARCHAR(190) NOT NULL,
            needed_qty INT NOT NULL DEFAULT 1,
            current_shelf_qty INT NOT NULL DEFAULT 0,
            target_shelf VARCHAR(120) NOT NULL DEFAULT 'Prodajne police',
            warehouse VARCHAR(64) NOT NULL DEFAULT 'zgornje',
            source_location VARCHAR(140) NOT NULL DEFAULT 'Ni zaloge v skladišču',
            box_id VARCHAR(64) DEFAULT NULL,
            status VARCHAR(24) NOT NULL DEFAULT 'pending',
            transferred_qty INT NOT NULL DEFAULT 0,
            created_at VARCHAR(40) NOT NULL,
            completed_at VARCHAR(40) DEFAULT NULL
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS receiving_sessions (
            id VARCHAR(80) NOT NULL PRIMARY KEY,
            name VARCHAR(160) NOT NULL,
            warehouse VARCHAR(64) NOT NULL DEFAULT 'all',
            active {$tinyInt} NOT NULL DEFAULT 1,
            started_at VARCHAR(40) NOT NULL,
            finished_at VARCHAR(40) DEFAULT NULL,
            initial_stock_json {$longTxt} NOT NULL,
            entries_json {$longTxt} NOT NULL,
            total_boxes INT NOT NULL DEFAULT 0,
            unique_skus_count INT NOT NULL DEFAULT 0,
            total_completed_sets INT NOT NULL DEFAULT 0,
            incomplete_items_count INT NOT NULL DEFAULT 0
        ){$engine}",

        "CREATE TABLE IF NOT EXISTS article_barcodes (
            barcode VARCHAR(128) NOT NULL PRIMARY KEY,
            sku VARCHAR(64) NOT NULL,
            box_num INT NOT NULL DEFAULT 1,
            label VARCHAR(120) NOT NULL DEFAULT '',
            created_at VARCHAR(40) NOT NULL
        ){$engine}",
    ];

    foreach ($ddl as $sql) {
        $pdo->exec($sql);
    }

    // Idempotentna migracija manjkajočih stolpcev v obstoječih SQLite / MySQL bazah
    $hasCol = function (string $tbl, string $col) use ($pdo, $isMysql): bool {
        if ($isMysql) {
            $st = $pdo->prepare(
                'SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?'
            );
            $st->execute([$tbl, $col]);
            return ((int) $st->fetchColumn()) > 0;
        }
        $colsInfo = $pdo->query("PRAGMA table_info({$tbl})")->fetchAll();
        foreach ($colsInfo as $ci) {
            if (($ci['name'] ?? '') === $col) {
                return true;
            }
        }
        return false;
    };

    if (!$hasCol('warehouses', 'updated_at')) {
        $pdo->exec("ALTER TABLE warehouses ADD COLUMN updated_at VARCHAR(40) NOT NULL DEFAULT ''");
    }
    if (!$hasCol('replenishment_list', 'sync_uid')) {
        $pdo->exec("ALTER TABLE replenishment_list ADD COLUMN sync_uid VARCHAR(96) NOT NULL DEFAULT ''");
    }
    if ($isMysql) {
        $pdo->exec("UPDATE replenishment_list SET sync_uid = LEFT(CONCAT(sku, '|', target_shelf, '|', created_at), 96) WHERE sync_uid = ''");
    } else {
        $pdo->exec("UPDATE replenishment_list SET sync_uid = SUBSTR(sku || '|' || target_shelf || '|' || created_at, 1, 96) WHERE sync_uid = ''");
    }

    // Indeksi (varno idempotentno ustvarjanje)
    $indexes = [
        ['stock_locations', 'idx_stock_sku', 'sku'],
        ['stock_locations', 'idx_stock_wh', 'warehouse'],
        ['stock_locations', 'idx_stock_shelf', 'shelf'],
        ['logs', 'idx_logs_ts', 'timestamp'],
        ['logs', 'idx_logs_sku', 'sku'],
        ['login_attempts', 'idx_attempts_lookup', 'ip_address, username, attempted_at'],
        ['replenishment_list', 'idx_rep_sku', 'sku'],
        ['replenishment_list', 'idx_rep_status', 'status'],
        ['replenishment_list', 'idx_rep_sync_uid', 'sync_uid'],
        ['article_barcodes', 'idx_barcodes_sku', 'sku'],
        ['sync_tombstones', 'idx_tomb_deleted', 'deleted_at'],
    ];

    foreach ($indexes as [$tbl, $idxName, $cols]) {
        if ($isMysql) {
            $stmt = $pdo->prepare(
                'SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?'
            );
            $stmt->execute([$tbl, $idxName]);
            if ((int) $stmt->fetchColumn() === 0) {
                $pdo->exec("CREATE INDEX {$idxName} ON {$tbl} ({$cols})");
            }
        } else {
            $pdo->exec("CREATE INDEX IF NOT EXISTS {$idxName} ON {$tbl} ({$cols})");
        }
    }

    // Privzete lokacije (enake kot v DemoCatalogSeeder.kt)
    $defaultWarehouses = [
        ['trgovina', 'Prodajalna (Police)', 1, 1, '#34d399'],
        ['zgornje', 'Zgornje skladišče (Soft)', 0, 1, '#38bdf8'],
        ['spodnje', 'Spodnje skladišče (Pohištvo)', 0, 1, '#fbbf24'],
    ];
    foreach ($defaultWarehouses as [$id, $name, $isStore, $isDefault, $color]) {
        $stmt = $pdo->prepare('SELECT COUNT(*) FROM warehouses WHERE id = ?');
        $stmt->execute([$id]);
        if ((int) $stmt->fetchColumn() === 0) {
            $ins = $pdo->prepare('INSERT INTO warehouses (id, name, is_store, is_default, color_hex) VALUES (?, ?, ?, ?, ?)');
            $ins->execute([$id, $name, $isStore, $isDefault, $color]);
        }
    }

    // Privzeti sync_meta ključi
    $metaDefaults = [
        'db_version'    => '1',
        'last_log_id'   => 'srv_init',
        'last_sync_at'  => gmdate('Y-m-d\TH:i:s.000\Z'),
    ];
    foreach ($metaDefaults as $k => $v) {
        $stmt = $pdo->prepare('SELECT COUNT(*) FROM sync_meta WHERE meta_key = ?');
        $stmt->execute([$k]);
        if ((int) $stmt->fetchColumn() === 0) {
            $ins = $pdo->prepare('INSERT INTO sync_meta (meta_key, meta_value) VALUES (?, ?)');
            $ins->execute([$k, $v]);
        }
    }

    $initialized[$key] = true;
}

/**
 * Univerzalni UPSERT za SQLite in MySQL znotraj ali zunaj transakcije.
 */
function db_upsert(PDO $pdo, string $table, array $data, array $conflictKeys): void
{
    if (empty($data)) {
        return;
    }
    $driver = get_db_driver($pdo);
    $cols = array_keys($data);
    $placeholders = implode(', ', array_map(fn($c) => ':' . $c, $cols));
    $colList = implode(', ', $cols);

    $updateCols = array_values(array_diff($cols, $conflictKeys));

    if ($driver === 'mysql') {
        if (empty($updateCols)) {
            $sql = "INSERT IGNORE INTO {$table} ({$colList}) VALUES ({$placeholders})";
        } else {
            $updates = implode(', ', array_map(fn($c) => "{$c} = VALUES({$c})", $updateCols));
            $sql = "INSERT INTO {$table} ({$colList}) VALUES ({$placeholders}) ON DUPLICATE KEY UPDATE {$updates}";
        }
    } else {
        $conflictTarget = implode(', ', $conflictKeys);
        if (empty($updateCols)) {
            $sql = "INSERT INTO {$table} ({$colList}) VALUES ({$placeholders}) ON CONFLICT({$conflictTarget}) DO NOTHING";
        } else {
            $updates = implode(', ', array_map(fn($c) => "{$c} = excluded.{$c}", $updateCols));
            $sql = "INSERT INTO {$table} ({$colList}) VALUES ({$placeholders}) ON CONFLICT({$conflictTarget}) DO UPDATE SET {$updates}";
        }
    }

    $stmt = $pdo->prepare($sql);
    $stmt->execute($data);
}
