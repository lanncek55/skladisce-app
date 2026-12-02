<?php
declare(strict_types=1);

/**
 * Vzorčna konfiguracija strežnika Skladišče za cPanel.
 * Kopiraj v config.php in po želji nastavi MySQL podatke.
 */
return [
    // 'sqlite' (brez nastavitev, baza se ustvari v storage/skladisce.sqlite) ali 'mysql'
    'db_driver' => 'sqlite',
    'sqlite_path' => __DIR__ . '/storage/skladisce.sqlite',

    // Uporabljeno samo, če je db_driver === 'mysql'
    'mysql_host' => 'localhost',
    'mysql_port' => 3306,
    'mysql_db'   => 'cpanel_user_skladisce',
    'mysql_user' => 'cpanel_user_db',
    'mysql_pass' => '',

    // Varnost in seje
    'force_https'             => false, // Na cPanelu s SSL certifikatom nastavi na true
    'session_lifetime_sec'    => 43200, // 12 ur za spletno sejo
    'token_lifetime_days'     => 90,    // 90 dni veljavnosti Bearer žetona za Android APK
    'rate_limit_max_attempts' => 5,     // Maksimalno število napačnih prijav v oknu
    'rate_limit_window_sec'   => 900,   // 15 minut zaklepa po preseženih poskusih
];
