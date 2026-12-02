<?php
declare(strict_types=1);

/**
 * Avtentikacija (utrjene PHP seje + CSRF za splet, Bearer žetoni za Android APK),
 * zaščita pred grobo silo (rate limit) in nadzor vlog (RBAC).
 */

function is_https_request(): bool
{
    if (!empty($_SERVER['HTTPS']) && strtolower((string) $_SERVER['HTTPS']) !== 'off') {
        return true;
    }
    if ((int) ($_SERVER['SERVER_PORT'] ?? 0) === 443) {
        return true;
    }
    if (strtolower((string) ($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '')) === 'https') {
        return true;
    }
    return false;
}

function get_client_ip(): string
{
    $remote = trim((string) ($_SERVER['REMOTE_ADDR'] ?? ''));
    return $remote !== '' ? substr($remote, 0, 64) : '0.0.0.0';
}

function start_hardened_session(array $cfg): void
{
    if (session_status() === PHP_SESSION_ACTIVE) {
        return;
    }
    $lifetime = max(300, (int) ($cfg['session_lifetime_sec'] ?? 43200));
    $secure = is_https_request() || !empty($cfg['force_https']);

    ini_set('session.use_strict_mode', '1');
    ini_set('session.use_only_cookies', '1');
    ini_set('session.gc_maxlifetime', (string) $lifetime);

    session_name('SKLADISCE_SID');
    session_set_cookie_params([
        'lifetime' => 0,
        'path'     => '/',
        'domain'   => '',
        'secure'   => $secure,
        'httponly' => true,
        'samesite' => 'Lax',
    ]);
    session_start();
}

function get_csrf_token(): string
{
    if (empty($_SESSION['csrf_token']) || !is_string($_SESSION['csrf_token'])) {
        $_SESSION['csrf_token'] = bin2hex(random_bytes(32));
    }
    return $_SESSION['csrf_token'];
}

function verify_csrf_token(array $jsonBody = []): bool
{
    if (empty($_SESSION['csrf_token']) || !is_string($_SESSION['csrf_token'])) {
        return false;
    }
    $candidate = (string) ($_SERVER['HTTP_X_CSRF_TOKEN'] ?? ($jsonBody['_csrf'] ?? ''));
    if ($candidate === '') {
        return false;
    }
    return hash_equals($_SESSION['csrf_token'], $candidate);
}

function has_any_users(PDO $pdo): bool
{
    $cnt = (int) $pdo->query('SELECT COUNT(*) FROM users')->fetchColumn();
    return $cnt > 0;
}

function is_rate_limited(PDO $pdo, array $cfg, string $ip, string $username): bool
{
    $maxAttempts = max(3, (int) ($cfg['rate_limit_max_attempts'] ?? 5));
    $windowSec   = max(60, (int) ($cfg['rate_limit_window_sec'] ?? 900));
    $cutoff      = time() - $windowSec;

    // 1. Omejitev po paru (IP + uporabniško ime)
    $stmt = $pdo->prepare(
        'SELECT COUNT(*) FROM login_attempts WHERE ip_address = ? AND LOWER(username) = LOWER(?) AND success = 0 AND attempted_at >= ?'
    );
    $stmt->execute([$ip, $username, $cutoff]);
    if ((int) $stmt->fetchColumn() >= $maxAttempts) {
        return true;
    }

    // 2. Dodatna IP zaščita proti pršenju gesel čez več računov
    $stmtIp = $pdo->prepare(
        'SELECT COUNT(*) FROM login_attempts WHERE ip_address = ? AND success = 0 AND attempted_at >= ?'
    );
    $stmtIp->execute([$ip, $cutoff]);
    return (int) $stmtIp->fetchColumn() >= ($maxAttempts * 3);
}

function record_login_attempt(PDO $pdo, string $ip, string $username, bool $success): void
{
    $stmt = $pdo->prepare(
        'INSERT INTO login_attempts (ip_address, username, attempted_at, success) VALUES (?, ?, ?, ?)'
    );
    $stmt->execute([$ip, substr($username, 0, 64), time(), $success ? 1 : 0]);

    if ($success) {
        // Ob uspešni prijavi počisti pretekle napačne poskuse s tega IP-ja za to ime
        $del = $pdo->prepare('DELETE FROM login_attempts WHERE ip_address = ? AND LOWER(username) = LOWER(?) AND success = 0');
        $del->execute([$ip, $username]);
    }
}

function extract_bearer_token(): ?string
{
    $headers = [];
    if (!empty($_SERVER['HTTP_AUTHORIZATION'])) {
        $headers[] = (string) $_SERVER['HTTP_AUTHORIZATION'];
    }
    if (!empty($_SERVER['REDIRECT_HTTP_AUTHORIZATION'])) {
        $headers[] = (string) $_SERVER['REDIRECT_HTTP_AUTHORIZATION'];
    }
    if (function_exists('apache_request_headers')) {
        $apacheHeaders = @apache_request_headers();
        if (is_array($apacheHeaders)) {
            foreach ($apacheHeaders as $k => $v) {
                if (strtolower((string) $k) === 'authorization') {
                    $headers[] = (string) $v;
                }
            }
        }
    }

    foreach ($headers as $h) {
        if (preg_match('/^\s*Bearer\s+([A-Za-z0-9._~+\/-]+=*)\s*$/i', $h, $m)) {
            return trim($m[1]);
        }
    }
    return null;
}

function create_api_token(PDO $pdo, array $cfg, int $userId, string $deviceId, string $deviceName): string
{
    $rawToken  = bin2hex(random_bytes(32)); // 64 hex znakov (256 bitov entropije)
    $tokenHash = hash('sha256', $rawToken);
    $now       = gmdate('Y-m-d\TH:i:s.000\Z');
    $days      = max(1, (int) ($cfg['token_lifetime_days'] ?? 90));
    $expires   = gmdate('Y-m-d\TH:i:s.000\Z', time() + ($days * 86400));

    $stmt = $pdo->prepare(
        'INSERT INTO api_tokens (user_id, token_hash, device_id, device_name, created_at, last_used_at, expires_at, revoked)
         VALUES (?, ?, ?, ?, ?, ?, ?, 0)'
    );
    $stmt->execute([
        $userId,
        $tokenHash,
        substr(trim($deviceId), 0, 32),
        substr(trim($deviceName), 0, 120),
        $now,
        $now,
        $expires,
    ]);

    return $rawToken;
}

function revoke_bearer_token(PDO $pdo, string $rawToken): void
{
    $hash = hash('sha256', $rawToken);
    $stmt = $pdo->prepare('UPDATE api_tokens SET revoked = 1 WHERE token_hash = ?');
    $stmt->execute([$hash]);
}

function sanitize_user_row(array $u): array
{
    return [
        'id'          => (int) $u['id'],
        'username'    => (string) $u['username'],
        'displayName' => (string) $u['display_name'],
        'role'        => (string) $u['role'],
        'isActive'    => ((int) $u['is_active']) === 1,
        'createdAt'   => (string) $u['created_at'],
        'lastLoginAt' => $u['last_login_at'],
    ];
}

/**
 * Preveri avtentikacijo (Bearer žeton za APK ali Session + CSRF za splet).
 * Vrne [ 'authType' => 'bearer'|'session', 'user' => [...], 'tokenId' => ?int ].
 */
function require_auth(PDO $pdo, array $cfg, bool $requireAdmin = false, bool $requireCsrfForSession = false, array $jsonBody = []): array
{
    $bearer = extract_bearer_token();
    if ($bearer !== null && $bearer !== '') {
        $hash = hash('sha256', $bearer);
        $stmt = $pdo->prepare(
            'SELECT t.id AS token_id, t.expires_at, t.revoked, u.*
             FROM api_tokens t
             JOIN users u ON u.id = t.user_id
             WHERE t.token_hash = ?
             LIMIT 1'
        );
        $stmt->execute([$hash]);
        $row = $stmt->fetch();

        if (!$row || ((int) $row['revoked']) === 1 || ((int) $row['is_active']) !== 1) {
            json_error('Neveljaven ali preklican dostopni žeton.', 401);
        }
        if (strtotime((string) $row['expires_at']) < time()) {
            json_error('Dostopni žeton je potekel. Ponovno se prijavi.', 401);
        }

        $upd = $pdo->prepare('UPDATE api_tokens SET last_used_at = ? WHERE id = ?');
        $upd->execute([gmdate('Y-m-d\TH:i:s.000\Z'), (int) $row['token_id']]);

        $user = sanitize_user_row($row);
        if ($requireAdmin && $user['role'] !== 'admin') {
            json_error('Za to dejanje so potrebne skrbniške pravice.', 403);
        }
        return [
            'authType' => 'bearer',
            'user'     => $user,
            'tokenId'  => (int) $row['token_id'],
        ];
    }

    start_hardened_session($cfg);
    $uid = (int) ($_SESSION['user_id'] ?? 0);
    if ($uid <= 0) {
        json_error('Potrebna je prijava.', 401);
    }

    // Ponovno preveri uporabnika v bazi (da deaktiviran račun takoj izgubi dostop)
    $stmt = $pdo->prepare('SELECT * FROM users WHERE id = ? LIMIT 1');
    $stmt->execute([$uid]);
    $uRow = $stmt->fetch();
    if (!$uRow || ((int) $uRow['is_active']) !== 1) {
        $_SESSION = [];
        session_destroy();
        json_error('Račun je onemogočen ali ne obstaja.', 401);
    }

    if ($requireCsrfForSession && !verify_csrf_token($jsonBody)) {
        json_error('Neveljaven varnostni žeton (CSRF). Osveži stran.', 403);
    }

    $user = sanitize_user_row($uRow);
    if ($requireAdmin && $user['role'] !== 'admin') {
        json_error('Za to dejanje so potrebne skrbniške pravice.', 403);
    }

    return [
        'authType' => 'session',
        'user'     => $user,
        'tokenId'  => null,
    ];
}

function login_session_for_user(array $cfg, array $userRow): string
{
    start_hardened_session($cfg);
    session_regenerate_id(true);
    $_SESSION['user_id'] = (int) $userRow['id'];
    $_SESSION['role']    = (string) $userRow['role'];
    $_SESSION['csrf_token'] = bin2hex(random_bytes(32));
    return $_SESSION['csrf_token'];
}
