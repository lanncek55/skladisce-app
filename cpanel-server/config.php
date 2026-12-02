<?php
declare(strict_types=1);

return [
    'db_driver' => 'sqlite',
    'sqlite_path' => __DIR__ . '/storage/skladisce.sqlite',

    'mysql_host' => 'localhost',
    'mysql_port' => 3306,
    'mysql_db'   => 'cpanel_user_skladisce',
    'mysql_user' => 'cpanel_user_db',
    'mysql_pass' => '',

    'force_https'             => false,
    'session_lifetime_sec'    => 43200,
    'token_lifetime_days'     => 90,
    'rate_limit_max_attempts' => 5,
    'rate_limit_window_sec'   => 900,
];
