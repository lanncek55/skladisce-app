# Namestitev Skladišče strežnika na cPanel (Web portal + Sync API)

Mapa `cpanel-server/` vsebuje samostojen PHP 8+ zaledni sistem in spletni portal za **izdajo**, **inventuro**, **pregled zaloge** in **dvosmerno sinhronizacijo z Android APK**.

---

## 1. Prenos na cPanel gostovanje
1. Odpri **cPanel -> File Manager**.
2. Ustvari podmapo npr. `public_html/skladisce/`.
3. Naloži celotno vsebino mape `cpanel-server/` v `public_html/skladisce/` (vključno s skrito datoteko `.htaccess`, mapo `inc/`, `storage/`, `assets/`, `api.php`, `index.php`, `config.php`).
4. Preveri, da ima mapa `storage/` dovoljenja **`0750`** (ali `0755`), da lahko PHP ustvari SQLite bazo `storage/skladisce.sqlite`.

## 2. Podatkovna baza (SQLite privzeto ali MySQL)
- **Brez nastavitev (SQLite – priporočeno za hitri zagon):** privzeti `config.php` uporablja `db_driver => 'sqlite'`. Baza `storage/skladisce.sqlite` se ustvari samodejno ob prvem odprtju strani. Neposreden HTTP dostop do mape `storage/` je blokiran z `.htaccess`.
- **MySQL / MariaDB (opcijsko v cPanelu):** v cPanelu ustvari bazo in uporabnika v *MySQL® Databases*, nato v `config.php` nastavi `'db_driver' => 'mysql'` ter vpiši `mysql_host`, `mysql_db`, `mysql_user` in `mysql_pass`. Tabele se bodo ustvarile samodejno ob prvem klicu.

## 3. Obvezen HTTPS (AutoSSL)
- Android aplikacija zahteva **HTTPS** za vse oddaljene strežnike (HTTP brez šifriranja je dovoljen samo lokalno na `localhost`).
- V cPanelu pod **SSL/TLS Status** zaženi **Run AutoSSL** za svojo domeno.
- Po želji v `.htaccess` odkomentiraj vrstici za prisilno preusmeritev HTTP → HTTPS in v `config.php` nastavi `'force_https' => true`.

## 4. Prva nastavitev skrbnika in uporabniki
1. Odpri `https://tvoja-domena.si/skladisce/` v brskalniku.
2. Ob prvem obisku se prikaže čarovnik **Prva nastavitev skrbnika** – ustvari prvo skrbniško uporabniško ime in močno geslo (vsaj 8 znakov).
3. V zavihku **Uporabniki & Sinhro** lahko skrbnik nato dodaja račune za prodajalce/skladiščnike (`staff`), ponastavlja gesla ter pregleduje ali preklice aktivne žetone Android telefonov.

## 5. Povezava Android APK (delo brez signala + samodejna sinhronizacija)
1. V Android aplikaciji tapni zgoraj desno značko **Strežnik** ali odpri **Nastavitve -> Strežniška sinhronizacija (cPanel)**.
2. Vpiši URL strežnika (npr. `https://tvoja-domena.si/skladisce`), uporabniško ime in geslo ter tapni **Prijava in prvi prenos**.
3. Ko telefon zgubi signal, vse spremembe (skeniranja, izdaje, prenosi, inventure) nemoteno delujejo v lokalni SQLite (Room) bazi in se označijo za sinhronizacijo. Takoj ko se signal vrne, aplikacija spremembe samodejno pošlje na cPanel in prevzame spletne izdaje ter inventure.
