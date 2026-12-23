<?php
declare(strict_types=1);

/**
 * Carica la configurazione da config.php (vedi config.sample.php).
 * Il risultato e' memoizzato per l'intera richiesta.
 */
function cfg(): array {
  static $c = null;
  if ($c === null) {
    $f = dirname(__DIR__) . '/config.php';
    if (!is_file($f)) {
      $f = __DIR__ . '/config.php'; // layout piatto (webapp servita dalla root)
    }
    if (!is_file($f)) {
      http_response_code(500);
      die('config.php mancante: copia config.sample.php in config.php e adatta i valori.');
    }
    $c = require $f;
  }
  return $c;
}

function db_ro(): SQLite3 {
  $db = new SQLite3(cfg()['db_path'], SQLITE3_OPEN_READONLY);
  $db->busyTimeout(3000);
  $db->exec("PRAGMA foreign_keys=ON;");
  return $db;
}

function db_rw(): SQLite3 {
  $db = new SQLite3(cfg()['db_path'], SQLITE3_OPEN_READWRITE);
  $db->busyTimeout(3000);
  $db->exec("PRAGMA foreign_keys=ON;");
  return $db;
}

function h(string $s): string {
  return htmlspecialchars($s, ENT_QUOTES | ENT_SUBSTITUTE, 'UTF-8');
}

/**
 * URL sicuro per un attributo href, gia' escapato.
 *
 * h() impedisce di uscire dall'attributo ma NON filtra lo schema: un link
 * `javascript:...` o `data:text/html,...` resterebbe cliccabile ed eseguirebbe
 * script nell'origine del portale. I link degli articoli arrivano da
 * <link> nei feed remoti, quindi sono input non fidato.
 *
 * Ritorna '' se lo schema non e' http/https: il chiamante mostra il link
 * come semplice testo invece che come ancora.
 */
function safe_url(?string $u): string {
  $u = trim((string)$u);
  if ($u === '' || !preg_match('~^https?://~i', $u)) return '';
  // Niente caratteri di controllo (spezzerebbero l'attributo o l'header).
  if (preg_match('~[\x00-\x1F\x7F]~', $u)) return '';
  return h($u);
}

/**
 * Fuso orario del portale. Il DB conserva sempre UTC (datetime('now') di
 * SQLite), qui si decide come viene mostrato e come si interpretano i giorni
 * scelti dall'utente.
 *
 * date.timezone in php.ini e' UTC mentre il sistema (e quindi il 'localtime'
 * di SQLite) e' su Europe/Rome: stats.php mescolava i due, generando le
 * etichette dei giorni con PHP (UTC) e i bucket con SQL (Roma). Fissandolo qui
 * i due allineano.
 */
const RSSINTEL_TZ = 'Europe/Rome';
date_default_timezone_set(RSSINTEL_TZ);

/** Estremi UTC di un giorno di calendario italiano, per confronti su colonne UTC. */
function day_bounds_utc(string $day): array {
  $tz = new DateTimeZone(RSSINTEL_TZ);
  $utc = new DateTimeZone('UTC');
  $a = (new DateTime($day . ' 00:00:00', $tz))->setTimezone($utc)->format('Y-m-d H:i:s');
  $b = (new DateTime($day . ' 23:59:59', $tz))->setTimezone($utc)->format('Y-m-d H:i:s');
  return [$a, $b];
}

/**
 * Data/ora del DB (UTC) formattata all'italiana nel fuso di Roma.
 *   fmt_dt('2026-08-27 21:14:34')        -> '27/08/2026 23:14'
 *   fmt_dt('2026-08-27 21:14:34', false) -> '27/08/2026'
 * Stringa vuota o non parsabile -> ritorna il valore grezzo (o '').
 */
function fmt_dt(?string $s, bool $with_time = true): string {
  $s = trim((string)$s);
  if ($s === '' || str_starts_with($s, '0000-00-00')) return '';
  try {
    $dt = new DateTime($s, new DateTimeZone('UTC'));
    $dt->setTimezone(new DateTimeZone(RSSINTEL_TZ));
    return $dt->format($with_time ? 'd/m/Y H:i' : 'd/m/Y');
  } catch (Throwable $e) {
    return $s;
  }
}

/** Giorno di calendario 'AAAA-MM-GG' -> 'GG/MM/AAAA' (nessuna conversione di fuso). */
function fmt_day(string $s): string {
  return preg_match('~^(\d{4})-(\d{2})-(\d{2})~', $s, $m) ? "$m[3]/$m[2]/$m[1]" : $s;
}

/* =====================  Sessione + CSRF  ===================== */

// L'API dell'app (api.php) definisce RSSINTEL_API: niente sessione PHP, che e' un
// file riscritto a ogni richiesta. L'utente arriva dal gettone (app_token_auth()).
if (!defined('RSSINTEL_API') && session_status() === PHP_SESSION_NONE) {
  // Il sito e' servito via HTTPS (certificato Let's Encrypt) e il vhost :80
  // redirige con 301: senza il flag `secure` il PHPSESSID viaggerebbe comunque
  // in chiaro nella prima richiesta HTTP, prima che il redirect scatti.
  // Nota: con 'secure' => true la sessione non funziona su HTTP puro — per una
  // prova locale con `php -S` metti temporaneamente false.
  session_name('RSSINTELSESSID');
  session_set_cookie_params([
    'lifetime' => 0,
    'path'     => '/',
    'httponly' => true,
    'samesite' => 'Lax',
    'secure'   => true,
  ]);
  session_start();
}
if (!defined('RSSINTEL_API') && empty($_SESSION['csrf'])) {
  $_SESSION['csrf'] = bin2hex(random_bytes(16));
}

function csrf_token(): string {
  return (string)($_SESSION['csrf'] ?? '');
}

function csrf_check(): bool {
  $t = (string)($_POST['csrf'] ?? '');
  return $t !== '' && hash_equals((string)($_SESSION['csrf'] ?? ''), $t);
}

/* =====================  Utenti / ruoli  ===================== */

/** Ruoli validi, dal meno al piu' privilegiato. */
const RSSINTEL_ROLES = ['reader', 'collaborator', 'admin'];

/* Tetti di lunghezza per i testi inseriti dagli utenti (caratteri).
   Senza, una singola POST poteva memorizzare megabyte per riga. */
const ANNOTATION_MAX_NOTE  = 20000;
const ANNOTATION_MAX_QUOTE = 4000;
const FAVORITE_MAX_NOTE    = 4000;

/**
 * bcrypt usa al massimo i primi 72 byte: oltre, i caratteri in piu' vengono
 * ignorati in silenzio. Una passphrase lunga verrebbe quindi accettata alla
 * creazione e troncata alla verifica, senza che nessuno se ne accorga.
 * Ritorna un messaggio d'errore, oppure '' se la password va bene.
 */
function password_length_error(string $pw): string {
  if (strlen($pw) < 8) {
    return 'Password troppo corta (minimo 8 caratteri).';
  }
  if (strlen($pw) > 72) {
    return 'Password troppo lunga (massimo 72 byte: bcrypt ignorerebbe il resto).';
  }
  return '';
}

/** DDL della tabella utenti (usata anche a runtime da login.php / users.php). */
function users_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS users (
      id            INTEGER PRIMARY KEY AUTOINCREMENT,
      username      TEXT NOT NULL UNIQUE,
      password_hash TEXT NOT NULL,
      role          TEXT NOT NULL DEFAULT 'reader',
      disabled      INTEGER NOT NULL DEFAULT 0,
      created_by    TEXT,
      created_at    TEXT NOT NULL DEFAULT (datetime('now')),
      last_login_at TEXT
    );
  ";
}

function users_ensure(SQLite3 $dbw): void {
  $dbw->exec(users_schema());
}

/** DDL della tabella favoriti (creata anche a runtime da favorites.php). */
function favorites_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS favorites (
      id         INTEGER PRIMARY KEY AUTOINCREMENT,
      owner      TEXT NOT NULL,
      item_id    INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
      note       TEXT NOT NULL DEFAULT '',
      created_at TEXT NOT NULL DEFAULT (datetime('now')),
      UNIQUE(owner, item_id)
    );
    CREATE INDEX IF NOT EXISTS idx_favorites_owner ON favorites(owner, created_at DESC);
  ";
}

function favorites_ensure(SQLite3 $dbw): void {
  $dbw->exec(favorites_schema());
}

/** true se l'utente corrente ha gia' nei favoriti l'item indicato. */
function is_favorite(SQLite3 $db, int $item_id): bool {
  if (!$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='favorites'")) {
    return false;
  }
  $st = $db->prepare("SELECT 1 FROM favorites WHERE owner = :o AND item_id = :i");
  $st->bindValue(':o', current_user(), SQLITE3_TEXT);
  $st->bindValue(':i', $item_id, SQLITE3_INTEGER);
  return (bool)$st->execute()->fetchArray(SQLITE3_ASSOC);
}

/** true se la tabella users esiste. */
function users_table_exists(SQLite3 $db): bool {
  return (bool)$db->querySingle(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='users'"
  );
}

/**
 * Riga dell'utente autenticato (id, username, role, disabled) o null.
 * Riallinea username/role nella sessione ad ogni richiesta e invalida la
 * sessione se l'utente e' stato disabilitato o rimosso.
 */
function auth_user(): ?array {
  static $cache = null;
  if ($cache !== null) {
    return $cache ?: null;
  }
  if (empty($_SESSION['uid'])) {
    $cache = false;
    return null;
  }
  try {
    $db = db_ro();
    $st = $db->prepare("SELECT id, username, role, disabled FROM users WHERE id = :id");
    $st->bindValue(':id', (int)$_SESSION['uid'], SQLITE3_INTEGER);
    $r = $st->execute()->fetchArray(SQLITE3_ASSOC);
  } catch (Throwable $e) {
    $r = false;
  }
  if (!$r || (int)$r['disabled'] === 1) {
    $_SESSION = [];
    $cache = false;
    return null;
  }
  $_SESSION['uname'] = $r['username'];
  $_SESSION['role']  = $r['role'];
  $cache = $r;
  return $r;
}

function current_user(): string {
  return (string)($_SESSION['uname'] ?? '');
}

function current_role(): string {
  return (string)($_SESSION['role'] ?? '');
}

/** Compat: firma storica is_admin($u); ora conta solo il ruolo di sessione. */
function is_admin(string $u = ''): bool {
  return current_role() === 'admin';
}

/** reader = sola lettura; collaborator/admin possono annotare e taggare. */
function can_annotate(): bool {
  return in_array(current_role(), ['collaborator', 'admin'], true);
}

/** Redirige a login.php se non autenticato. Da chiamare in cima alle pagine HTML. */
function require_login(): void {
  if (auth_user() === null) {
    $next = (string)($_SERVER['REQUEST_URI'] ?? '');
    header('Location: login.php' . ($next !== '' ? '?next=' . urlencode($next) : ''));
    exit;
  }
}

/** require_login + ruolo tra quelli indicati, altrimenti 403. */
function require_role(string ...$roles): void {
  require_login();
  if (!in_array(current_role(), $roles, true)) {
    http_response_code(403);
    die('403 — permesso negato (ruolo: ' . h(current_role() ?: 'nessuno') . ').');
  }
}

/* =====================  Log accessi / attivita'  ===================== */

/** IP del client (dietro reverse proxy affidabile si potrebbe usare X-Forwarded-For). */
function client_ip(): string {
  return (string)($_SERVER['REMOTE_ADDR'] ?? '');
}

function access_log_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS access_log (
      id           INTEGER PRIMARY KEY AUTOINCREMENT,
      ts           TEXT NOT NULL DEFAULT (datetime('now')),
      ip           TEXT NOT NULL DEFAULT '',
      username     TEXT,
      role         TEXT,
      path         TEXT NOT NULL DEFAULT '',
      method       TEXT NOT NULL DEFAULT '',
      query_string TEXT,
      status_code  INTEGER,
      user_agent   TEXT,
      referer      TEXT
    );
    CREATE INDEX IF NOT EXISTS idx_access_log_ts   ON access_log(ts);
    CREATE INDEX IF NOT EXISTS idx_access_log_ip   ON access_log(ip);
    CREATE INDEX IF NOT EXISTS idx_access_log_user ON access_log(username);
    CREATE INDEX IF NOT EXISTS idx_access_log_path ON access_log(path);
    CREATE TABLE IF NOT EXISTS login_attempts (
      id         INTEGER PRIMARY KEY AUTOINCREMENT,
      created_at TEXT NOT NULL DEFAULT (datetime('now')),
      username   TEXT NOT NULL DEFAULT '',
      ip         TEXT NOT NULL DEFAULT '',
      success    INTEGER NOT NULL DEFAULT 0
    );
    CREATE INDEX IF NOT EXISTS idx_login_attempts_ip   ON login_attempts(ip, created_at);
    CREATE INDEX IF NOT EXISTS idx_login_attempts_user ON login_attempts(username, created_at);
    CREATE TABLE IF NOT EXISTS ip_geo_cache (
      ip           TEXT PRIMARY KEY,
      country_code TEXT,
      country_name TEXT,
      resolved_at  TEXT NOT NULL DEFAULT (datetime('now'))
    );
  ";
}

function logging_ensure(SQLite3 $dbw): void {
  $dbw->exec(access_log_schema());
}

/** Registra questa richiesta nel log accessi, in shutdown (non blocca la pagina). */
function log_access(): void {
  static $registered = false;
  if ($registered || PHP_SAPI === 'cli') return;
  $registered = true;

  // Dal 2026-10-21 non si registrano le richieste automatiche che la
  // pagina fa da sola (miniature e immagini delle catture, controllo dello stato
  // ogni 8 secondi): erano scritture nel DB senza valore per il log.
  $script = basename((string)($_SERVER['SCRIPT_NAME'] ?? ''));
  if ($script === 'capture.php' && ($_SERVER['REQUEST_METHOD'] ?? '') === 'GET') return;
  // Lo stesso per quelle dell'app: controllo periodico, immagini, scaricamento
  // degli articoli per la lettura fuori rete (api.php lo dichiara).
  if (defined('RSSINTEL_NO_LOG')) return;

  register_shutdown_function(function () {
    try {
      $db = db_rw();
      logging_ensure($db);
      $u = auth_user();
      $st = $db->prepare("
        INSERT INTO access_log
          (ip, username, role, path, method, query_string, status_code, user_agent, referer)
        VALUES (:ip, :un, :role, :path, :method, :qs, :sc, :ua, :ref)
      ");
      $st->bindValue(':ip',     client_ip(), SQLITE3_TEXT);
      if ($u) { $st->bindValue(':un', (string)$u['username'], SQLITE3_TEXT); }
      else    { $st->bindValue(':un', null, SQLITE3_NULL); }
      $role = current_role();
      if ($role !== '') { $st->bindValue(':role', $role, SQLITE3_TEXT); }
      else              { $st->bindValue(':role', null, SQLITE3_NULL); }
      $st->bindValue(':path',   basename((string)($_SERVER['SCRIPT_NAME'] ?? '')), SQLITE3_TEXT);
      $st->bindValue(':method', (string)($_SERVER['REQUEST_METHOD'] ?? ''), SQLITE3_TEXT);
      $st->bindValue(':qs',     (string)($_SERVER['QUERY_STRING'] ?? ''), SQLITE3_TEXT);
      $st->bindValue(':sc',     (int)(http_response_code() ?: 0), SQLITE3_INTEGER);
      $st->bindValue(':ua',     mb_substr((string)($_SERVER['HTTP_USER_AGENT'] ?? ''), 0, 500), SQLITE3_TEXT);
      $st->bindValue(':ref',    mb_substr((string)($_SERVER['HTTP_REFERER'] ?? ''), 0, 500), SQLITE3_TEXT);
      $st->execute();
      // Potatura occasionale: senza, la tabella cresceva senza limite.
      if (random_int(1, 200) === 1) { access_log_prune($db); }
    } catch (Throwable $e) {
      // il logging non deve mai rompere la risposta
    }
  });
}

/**
 * Giorni di conservazione del log accessi (0 = per sempre, default).
 * access_log cresce di una riga per richiesta HTTP e conserva IP, user-agent,
 * referer e query string. Su un portale OSINT la query string di search.php
 * E' il termine di ricerca dell'analista: tenerlo per sempre e' il dato piu'
 * sensibile dell'installazione.
 */
function access_log_retention_days(): int {
  // Default 0 = illimitato. Un default che cancella dati senza che nessuno
  // l'abbia chiesto e' la scelta sbagliata: la potatura si attiva solo se
  // config.php indica esplicitamente un numero di giorni.
  $d = cfg()['access_log_retention_days'] ?? 0;
  return max(0, (int)$d);
}

/**
 * Elimina le righe piu' vecchie della retention. Chiamata con parsimonia
 * (1 richiesta su 200) per non pagare il costo a ogni pagina.
 * Ritorna il numero di righe rimosse.
 */
function access_log_prune(SQLite3 $dbw, ?int $days = null): int {
  $days = $days ?? access_log_retention_days();
  if ($days <= 0) return 0;
  if (!$dbw->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='access_log'")) {
    return 0;
  }
  $st = $dbw->prepare("DELETE FROM access_log WHERE ts < datetime('now', :w)");
  $st->bindValue(':w', '-' . $days . ' days', SQLITE3_TEXT);
  $st->execute();
  return $dbw->changes();
}

/** Registra un tentativo di login (riuscito o fallito). */
function record_login_attempt(string $username, string $ip, bool $success): void {
  try {
    $db = db_rw();
    logging_ensure($db);
    $st = $db->prepare("INSERT INTO login_attempts (username, ip, success) VALUES (:u, :i, :s)");
    $st->bindValue(':u', mb_substr($username, 0, 64), SQLITE3_TEXT);
    $st->bindValue(':i', $ip, SQLITE3_TEXT);
    $st->bindValue(':s', $success ? 1 : 0, SQLITE3_INTEGER);
    $st->execute();
  } catch (Throwable $e) {
    // non bloccante
  }
}

/** Tentativi di login falliti da questo IP negli ultimi $minutes minuti. */
function recent_failed_logins(SQLite3 $db, string $ip, int $minutes = 15): int {
  if (!$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='login_attempts'")) {
    return 0;
  }
  $st = $db->prepare("
    SELECT COUNT(*) c FROM login_attempts
    WHERE ip = :ip AND success = 0 AND created_at >= datetime('now', :win)
  ");
  $st->bindValue(':ip', $ip, SQLITE3_TEXT);
  $st->bindValue(':win', '-' . $minutes . ' minutes', SQLITE3_TEXT);
  return (int)$st->execute()->fetchArray(SQLITE3_ASSOC)['c'];
}

/* --- Geolocalizzazione IP (opzionale, cache-first) --- */

function ipgeo_enabled(): bool {
  return !empty(cfg()['ipgeo']);
}

/** Bandiera emoji da codice ISO alpha-2 (nessuna chiamata esterna). */
function flag_emoji(?string $cc): string {
  $cc = strtoupper(trim((string)$cc));
  if (!preg_match('/^[A-Z]{2}$/', $cc)) return '';
  $base = 0x1F1E6 - 65;
  return mb_chr(ord($cc[0]) + $base, 'UTF-8') . mb_chr(ord($cc[1]) + $base, 'UTF-8');
}

/** Paese di un IP: cache-first; risolve via ip-api.com solo se cfg()['ipgeo']. */
function resolve_ip_geo(SQLite3 $dbw, string $ip): array {
  $none = ['country_code' => null, 'country_name' => null];
  if (!filter_var($ip, FILTER_VALIDATE_IP, FILTER_FLAG_NO_PRIV_RANGE | FILTER_FLAG_NO_RES_RANGE)) {
    return $none; // IP privato/riservato o non valido
  }
  try {
    logging_ensure($dbw);
    $st = $dbw->prepare("SELECT country_code, country_name, resolved_at FROM ip_geo_cache WHERE ip = :ip");
    $st->bindValue(':ip', $ip, SQLITE3_TEXT);
    $row = $st->execute()->fetchArray(SQLITE3_ASSOC);
    if ($row && (time() - strtotime((string)$row['resolved_at'])) < 30 * 86400) {
      return ['country_code' => $row['country_code'], 'country_name' => $row['country_name']];
    }
    if (!ipgeo_enabled()) {
      return $row ? ['country_code' => $row['country_code'], 'country_name' => $row['country_name']] : $none;
    }
    $ctx = stream_context_create(['http' => ['timeout' => 4, 'ignore_errors' => true]]);
    $raw = @file_get_contents('http://ip-api.com/json/' . urlencode($ip) . '?fields=status,countryCode,country', false, $ctx);
    $cc = null; $cn = null;
    if ($raw && ($j = json_decode($raw, true)) && ($j['status'] ?? '') === 'success') {
      $cc = $j['countryCode'] ?? null;
      $cn = $j['country'] ?? null;
    }
    $up = $dbw->prepare("
      INSERT INTO ip_geo_cache (ip, country_code, country_name, resolved_at)
      VALUES (:ip, :cc, :cn, datetime('now'))
      ON CONFLICT(ip) DO UPDATE SET country_code = excluded.country_code,
        country_name = excluded.country_name, resolved_at = datetime('now')
    ");
    $up->bindValue(':ip', $ip, SQLITE3_TEXT);
    $up->bindValue(':cc', $cc, $cc === null ? SQLITE3_NULL : SQLITE3_TEXT);
    $up->bindValue(':cn', $cn, $cn === null ? SQLITE3_NULL : SQLITE3_TEXT);
    $up->execute();
    return ['country_code' => $cc, 'country_name' => $cn];
  } catch (Throwable $e) {
    return $none;
  }
}

/* =====================  Classificazione delle fonti  ===================== */

/**
 * Categorie di fonte: descrivono il TIPO di testata, non il suo orientamento.
 * Etichette come "alternativa" o "mainstream" sarebbero gia' un giudizio.
 * chiave => [etichetta breve, descrizione]. Aggiungerne una = una riga qui.
 */
function source_categories(): array {
  return [
    'generalista'   => ['generalista',   'Testata o agenzia a copertura generale'],
    'specialistica' => ['specialistica', 'Settoriale: difesa, aviazione, intelligence, energia...'],
    'istituzionale' => ['istituzionale', 'Organismo ufficiale: ONU, governi, forze armate'],
    'analisi'       => ['analisi',       'Rivista, think tank, analisi e commento'],
    'blog'          => ['blog',          'Blog o newsletter individuale'],
    'advocacy'      => ['advocacy',      'Associazione o testata con una causa dichiarata'],
  ];
}

/**
 * Affidabilita' della FONTE secondo il codice dell'Ammiragliato (NATO).
 * Il codice completo ha anche una cifra 1-6 per la credibilita' della singola
 * informazione: quella appartiene all'articolo, non al feed, e non sta qui.
 * NULL nel DB = non ancora valutata; F = valutata, ma senza basi per giudicare.
 */
function source_reliability_scale(): array {
  return [
    'A' => 'Completamente affidabile',
    'B' => 'Generalmente affidabile',
    'C' => 'Abbastanza affidabile',
    'D' => 'Non sempre affidabile',
    'E' => 'Inaffidabile',
    'F' => 'Affidabilita\' non valutabile',
  ];
}

/** Colonne di classificazione su feeds, se mancano. Idempotente. */
function feeds_classification_ensure(SQLite3 $dbw): void {
  $cols = [];
  $r = $dbw->query("PRAGMA table_info(feeds)");
  while ($r && ($x = $r->fetchArray(SQLITE3_ASSOC))) $cols[(string)$x['name']] = true;
  if (!$cols) return;
  if (!isset($cols['category']))         $dbw->exec("ALTER TABLE feeds ADD COLUMN category TEXT");
  if (!isset($cols['reliability']))      $dbw->exec("ALTER TABLE feeds ADD COLUMN reliability TEXT");
  if (!isset($cols['reliability_note'])) $dbw->exec("ALTER TABLE feeds ADD COLUMN reliability_note TEXT");
}

/** true se la tabella feeds ha gia' le colonne di classificazione. */
function feeds_classified(SQLite3 $db): bool {
  return (bool)$db->querySingle("SELECT 1 FROM pragma_table_info('feeds') WHERE name='category'");
}

/**
 * Distintivo "B · specialistica" accanto al nome della fonte. Vuoto se la
 * fonte non e' ne' classificata ne' valutata. Il tooltip spiega la lettera,
 * che da sola non dice molto a chi non conosce il codice.
 */
function source_badge(?string $category, ?string $reliability): string {
  $cats  = source_categories();
  $scale = source_reliability_scale();
  $rel = strtoupper((string)$reliability);
  $cat = (string)$category;
  $parts = []; $tip = [];
  if (isset($scale[$rel])) { $parts[] = $rel; $tip[] = 'Affidabilità ' . $rel . ' — ' . $scale[$rel]; }
  if (isset($cats[$cat]))  { $parts[] = $cats[$cat][0]; $tip[] = $cats[$cat][1]; }
  if (!$parts) return '';
  return '<span class="badge" title="' . h(implode(' · ', $tip)) . '">' . h(implode(' · ', $parts)) . '</span>';
}

/**
 * Colonne di classificazione da aggiungere a una SELECT che ha `feeds f`.
 * Se la migrazione non e' ancora stata fatta restituisce NULL al loro posto:
 * le pagine continuano a funzionare, solo senza distintivi.
 */
function source_select_cols(SQLite3 $db): string {
  return feeds_classified($db)
    ? ', f.category AS src_category, f.reliability AS src_reliability'
    : ', NULL AS src_category, NULL AS src_reliability';
}

/**
 * Filtro per categoria nelle query: '' = tutte, '__none' = non classificate,
 * altrimenti una chiave valida. Ritorna [frammento SQL, valore da legare o null].
 * Il frammento presuppone l'alias f per feeds.
 */
function source_category_filter(string $cat, ?SQLite3 $db = null): array {
  if ($cat === '') return ['', null];
  if ($db !== null && !feeds_classified($db)) return ['', null];
  if ($cat === '__none') return [' AND f.category IS NULL ', null];
  if (isset(source_categories()[$cat])) return [' AND f.category = :cat ', $cat];
  return ['', null];
}

/* =====================  Allerte sulle ricerche salvate  ===================== */

/**
 * Aggiunge le colonne delle allerte a saved_searches e crea watch_hits, se
 * mancano. Idempotente (a differenza di ALTER TABLE ADD COLUMN da solo, che
 * fallisce alla seconda esecuzione): controlla prima cosa c'e' gia'.
 * Le corrispondenze le produce rssintel_watch.py dopo ogni giro del fetcher.
 */
function watch_ensure(SQLite3 $dbw): void {
  $cols = [];
  $r = $dbw->query("PRAGMA table_info(saved_searches)");
  while ($r && ($x = $r->fetchArray(SQLITE3_ASSOC))) $cols[(string)$x['name']] = true;
  if (!$cols) return; // saved_searches non esiste ancora: la crea search.php
  if (!isset($cols['watch']))           $dbw->exec("ALTER TABLE saved_searches ADD COLUMN watch INTEGER NOT NULL DEFAULT 0");
  if (!isset($cols['last_checked_at'])) $dbw->exec("ALTER TABLE saved_searches ADD COLUMN last_checked_at TEXT");
  if (!isset($cols['last_error']))      $dbw->exec("ALTER TABLE saved_searches ADD COLUMN last_error TEXT");
  $dbw->exec("
    CREATE TABLE IF NOT EXISTS watch_hits (
      id        INTEGER PRIMARY KEY AUTOINCREMENT,
      search_id INTEGER NOT NULL REFERENCES saved_searches(id) ON DELETE CASCADE,
      item_id   INTEGER NOT NULL REFERENCES items(id)          ON DELETE CASCADE,
      found_at  TEXT    NOT NULL DEFAULT (datetime('now')),
      seen      INTEGER NOT NULL DEFAULT 0,
      UNIQUE(search_id, item_id)
    );
    CREATE INDEX IF NOT EXISTS idx_watch_hits_unseen ON watch_hits(search_id, seen);
  ");
}

function watch_table_exists(SQLite3 $db): bool {
  return (bool)$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='watch_hits'");
}

/** Corrispondenze non ancora viste, per ricerca, dell'utente indicato: search_id => n. */
function watch_unseen_by_search(SQLite3 $db, string $owner): array {
  $out = [];
  if ($owner === '' || !watch_table_exists($db)) return $out;
  $st = $db->prepare("
    SELECT w.search_id, COUNT(*) n
    FROM watch_hits w JOIN saved_searches s ON s.id = w.search_id
    WHERE s.owner = :o AND w.seen = 0
    GROUP BY w.search_id
  ");
  $st->bindValue(':o', $owner, SQLITE3_TEXT);
  $r = $st->execute();
  while ($x = $r->fetchArray(SQLITE3_ASSOC)) $out[(int)$x['search_id']] = (int)$x['n'];
  return $out;
}

/** Totale delle corrispondenze non viste (per il contatore nella navigazione). */
function watch_unseen_count(SQLite3 $db, string $owner): int {
  return array_sum(watch_unseen_by_search($db, $owner));
}

/* =====================  Catture visive  ===================== */

/**
 * Cartella delle catture. Sta FUORI dal webroot di proposito: sotto
 * /var/www/html/ i file sarebbero scaricabili da chiunque senza autenticazione
 * (stessa classe di problema dei backup *.php~). Vengono serviti da
 * capture.php, che passa da require_login().
 */
function captures_dir(): string {
  $d = (string)(cfg()['captures_dir'] ?? '');
  if ($d === '') $d = dirname((string)cfg()['db_path']) . '/captures';
  return rtrim($d, '/');
}

function captures_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS captures (
      id           INTEGER PRIMARY KEY AUTOINCREMENT,
      item_id      INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
      requested_by TEXT    NOT NULL,
      requested_at TEXT    NOT NULL DEFAULT (datetime('now')),
      status       TEXT    NOT NULL DEFAULT 'pending',
      started_at   TEXT,
      finished_at  TEXT,
      url          TEXT    NOT NULL,
      final_url    TEXT,
      png_path     TEXT,
      width        INTEGER,
      height       INTEGER,
      bytes        INTEGER,
      sha256       TEXT,
      error        TEXT
    );
    CREATE INDEX IF NOT EXISTS idx_captures_item   ON captures(item_id, requested_at DESC);
    CREATE INDEX IF NOT EXISTS idx_captures_status ON captures(status, requested_at);
  ";
}

function captures_ensure(SQLite3 $dbw): void { $dbw->exec(captures_schema()); }

function captures_table_exists(SQLite3 $db): bool {
  return (bool)$db->querySingle(
    "SELECT 1 FROM sqlite_master WHERE type='table' AND name='captures'"
  );
}

/**
 * Catture di piu' articoli in una sola query (niente N+1 nell'elenco favoriti).
 * Ritorna item_id => [righe, dalla piu' recente].
 */
function captures_for_items(SQLite3 $db, array $item_ids): array {
  $out = [];
  $ids = array_values(array_unique(array_map('intval', $item_ids)));
  if (!$ids || !captures_table_exists($db)) return $out;
  $in = implode(',', array_fill(0, count($ids), '?'));
  $st = $db->prepare("
    SELECT id, item_id, status, requested_at, finished_at, png_path,
           width, height, bytes, sha256, final_url, error, requested_by
    FROM captures WHERE item_id IN ($in)
    ORDER BY requested_at DESC, id DESC
  ");
  foreach ($ids as $i => $v) $st->bindValue($i + 1, $v, SQLITE3_INTEGER);
  $r = $st->execute();
  while ($x = $r->fetchArray(SQLITE3_ASSOC)) $out[(int)$x['item_id']][] = $x;
  return $out;
}

/** true se per questo articolo c'e' gia' una richiesta non conclusa. */
function capture_in_flight(SQLite3 $db, int $item_id): bool {
  if (!captures_table_exists($db)) return false;
  $st = $db->prepare("SELECT 1 FROM captures
                      WHERE item_id = :i AND status IN ('pending','running')");
  $st->bindValue(':i', $item_id, SQLITE3_INTEGER);
  return (bool)$st->execute()->fetchArray(SQLITE3_ASSOC);
}

/** Etichetta leggibile dello stato di una cattura. */
function capture_badge(array $c): string {
  return match ((string)$c['status']) {
    'pending' => 'in coda',
    'running' => 'in corso',
    'done'    => 'pronta',
    'error'   => 'errore',
    default   => (string)$c['status'],
  };
}

/* =====================  Testi estratti  ===================== */

function stopwords(): array {
  static $sw = null;
  if ($sw === null) {
    $f = __DIR__ . '/stopwords.php';
    $list = is_file($f) ? require $f : [];
    // normalizza a minuscolo per confronto coerente con extract_keywords()
    $sw = array_fill_keys(array_map(
      static fn($w) => mb_strtolower((string)$w, 'UTF-8'),
      is_array($list) ? $list : []
    ), true);
  }
  return $sw;
}

function extract_keywords(string $text, int $limit = 8): array {
  $text = mb_strtolower($text, 'UTF-8');
  $text = preg_replace('/[^\p{L}\s]/u', ' ', $text);
  $text = preg_replace('/\s+/', ' ', $text);

  $words = explode(' ', $text);
  $freq = [];
  $stop = stopwords(); // gia' come mappa [parola => true]

  foreach ($words as $w) {
    $w = trim($w);
    if ($w === '') continue;
    if (mb_strlen($w, 'UTF-8') < 4) continue;
    if (isset($stop[$w])) continue;
    $freq[$w] = ($freq[$w] ?? 0) + 1;
  }

  arsort($freq);

  // Scarta gli hapax (1 sola occorrenza): la frequenza e' significativa solo
  // se la parola ricorre. Se cosi' restano meno di $limit candidati (testi
  // brevi), ripiega sull'elenco completo per non svuotare la sezione.
  $strong = array_filter($freq, static fn($c) => $c >= 2);
  $pool = count($strong) >= $limit ? $strong : $freq;

  return array_slice(array_keys($pool), 0, $limit);
}

function read_text_maybe_gz(string $path): string {
  if ($path === '' || !is_file($path)) return '';

  if (str_ends_with($path, '.gz')) {
    $raw = @file_get_contents($path);
    if ($raw === false) return '';
    $dec = @gzdecode($raw);
    return ($dec === false) ? '' : (string)$dec;
  }

  $raw = @file_get_contents($path);
  return ($raw === false) ? '' : (string)$raw;
}

/* =====================  App Android: gettoni dei dispositivi  ===================== */

/**
 * Un gettone per dispositivo, come i collegamenti Telegram: casuale (256 bit),
 * nel DB solo la sua impronta sha256, revocabile dal Profilo o dall'app.
 * Vale 90 giorni dall'ultimo uso. L'ultimo uso si scrive al massimo una volta al
 * giorno: per il resto le richieste dell'app sono sole letture.
 */
const APP_TOKEN_DAYS = 90;

function app_tokens_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS app_tokens (
      id           INTEGER PRIMARY KEY AUTOINCREMENT,
      user_id      INTEGER NOT NULL REFERENCES users(id) ON DELETE CASCADE,
      token_hash   TEXT    NOT NULL UNIQUE,
      device       TEXT    NOT NULL DEFAULT '',
      app_version  TEXT,
      created_at   TEXT    NOT NULL DEFAULT (datetime('now')),
      last_seen_at TEXT    NOT NULL DEFAULT (datetime('now')),
      expires_at   TEXT    NOT NULL,
      revoked_at   TEXT
    );
    CREATE INDEX IF NOT EXISTS idx_app_tokens_user ON app_tokens(user_id);
  ";
}

function app_tokens_ensure(SQLite3 $dbw): void {
  $dbw->exec(app_tokens_schema());
}

function app_tokens_exist(SQLite3 $db): bool {
  return (bool)$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='app_tokens'");
}

/** Crea il gettone di un dispositivo e lo restituisce in chiaro, per l'unica volta. */
function app_token_create(SQLite3 $dbw, int $user_id, string $device, string $version): string {
  app_tokens_ensure($dbw);
  // Le righe morte da un mese non servono piu' a nessuno.
  $dbw->exec("DELETE FROM app_tokens WHERE COALESCE(revoked_at, expires_at) < datetime('now', '-30 days')");
  $token = rtrim(strtr(base64_encode(random_bytes(32)), '+/', '-_'), '=');
  $st = $dbw->prepare("
    INSERT INTO app_tokens(user_id, token_hash, device, app_version, expires_at)
    VALUES(:u, :h, :d, :v, datetime('now', '+" . APP_TOKEN_DAYS . " days'))
  ");
  $st->bindValue(':u', $user_id, SQLITE3_INTEGER);
  $st->bindValue(':h', hash('sha256', $token), SQLITE3_TEXT);
  $st->bindValue(':d', mb_substr($device, 0, 80), SQLITE3_TEXT);
  $st->bindValue(':v', mb_substr($version, 0, 20), SQLITE3_TEXT);
  $st->execute();
  return $token;
}

/**
 * Riga del gettone (id, user_id, last_seen_at) se e' valido, altrimenti null.
 * L'utente disattivato lo ferma auth_user(), che rilegge `users` a ogni richiesta.
 */
function app_token_auth(SQLite3 $db, string $token): ?array {
  if (!preg_match('~^[A-Za-z0-9_-]{43}$~', $token) || !app_tokens_exist($db)) return null;
  $st = $db->prepare("
    SELECT id, user_id, last_seen_at, last_seen_at < datetime('now', '-1 day') AS stale
    FROM app_tokens
    WHERE token_hash = :h AND revoked_at IS NULL AND expires_at > datetime('now')
  ");
  $st->bindValue(':h', hash('sha256', $token), SQLITE3_TEXT);
  return $st->execute()->fetchArray(SQLITE3_ASSOC) ?: null;
}

/** Ultimo uso e nuova scadenza: da chiamare solo quando app_token_auth() dice `stale`. */
function app_token_touch(SQLite3 $dbw, int $id, string $version): void {
  $st = $dbw->prepare("
    UPDATE app_tokens SET last_seen_at = datetime('now'), app_version = :v,
           expires_at = datetime('now', '+" . APP_TOKEN_DAYS . " days')
    WHERE id = :i
  ");
  $st->bindValue(':v', mb_substr($version, 0, 20), SQLITE3_TEXT);
  $st->bindValue(':i', $id, SQLITE3_INTEGER);
  $st->execute();
}

/** Dispositivi attivi di un utente, dal piu' recente. */
function app_tokens_of(SQLite3 $db, int $user_id): array {
  if (!app_tokens_exist($db)) return [];
  $st = $db->prepare("
    SELECT id, device, app_version, created_at, last_seen_at, expires_at FROM app_tokens
    WHERE user_id = :u AND revoked_at IS NULL AND expires_at > datetime('now')
    ORDER BY last_seen_at DESC, id DESC
  ");
  $st->bindValue(':u', $user_id, SQLITE3_INTEGER);
  $r = $st->execute();
  $out = [];
  while ($x = $r->fetchArray(SQLITE3_ASSOC)) $out[] = $x;
  return $out;
}

/** Revoca un dispositivo dell'utente, o tutti ($id = null). Ritorna quanti ne ha revocati. */
function app_tokens_revoke(SQLite3 $dbw, int $user_id, ?int $id = null): int {
  if (!app_tokens_exist($dbw)) return 0;
  $st = $dbw->prepare("
    UPDATE app_tokens SET revoked_at = datetime('now')
    WHERE user_id = :u AND revoked_at IS NULL" . ($id !== null ? " AND id = :i" : ""));
  $st->bindValue(':u', $user_id, SQLITE3_INTEGER);
  if ($id !== null) $st->bindValue(':i', $id, SQLITE3_INTEGER);
  $st->execute();
  return $dbw->changes();
}

/* =====================  Tema grafico (scelto dall'admin per tutti)  ===================== */

/**
 * Temi disponibili: chiave file (assets/themes/<chiave>.css) => [nome, descrizione].
 * Aggiungere un tema = aggiungere un file CSS + una riga qui.
 */
function available_themes(): array {
  // key => [nome, descrizione, colore-carta, colore-inchiostro, colore-timbro, colore-muto]
  return [
    'dossier-vintage' => ['Dossier Vintage', "Fascicolo d'archivio anni '40-'50: carta invecchiata, timbro rosso confidenziale.",
      '#f2e6d8', '#2c2418', '#b13b2d', '#5c4f3a'],
    'samizdat'        => ['Samizdat', 'Copia clandestina su carta carbone: grigia, violacea, nervosa — il tema storico di RSSIntel.',
      '#e7e4de', '#2a2733', '#4c3f7a', '#635f6c'],
    'archivio-stato'  => ['Archivio di Stato', 'Burocrazia da Guerra Fredda: cartellina manila, timbro protocollo verde-petrolio.',
      '#eee6cf', '#2a2a24', '#1f5c52', '#5b5644'],
    'redacted'        => ['Redacted', 'Fotocopia di un documento declassificato: fondo quasi nero, inchiostro ambra, censure piene.',
      '#171410', '#e3d6a8', '#c23b2e', '#8c8266'],
    'telex'           => ['Telex', 'Sala macchine, monitor a fosfori verdi: monocromo, scanline, per leggere di notte.',
      '#0a1410', '#8fe6ac', '#39ff6a', '#4f8f66'],
    'neutro'          => ['Neutro', 'Nessuna messinscena: pannello di controllo chiaro, senza texture ne timbri.',
      '#ffffff', '#1c1c1e', '#2f6feb', '#6b7280'],
  ];
}

const RSSINTEL_DEFAULT_THEME = 'dossier-vintage';

function site_settings_schema(): string {
  return "
    CREATE TABLE IF NOT EXISTS site_settings (
      key        TEXT PRIMARY KEY,
      value      TEXT,
      updated_at TEXT NOT NULL DEFAULT (datetime('now'))
    );
  ";
}

function site_settings_ensure(SQLite3 $dbw): void {
  $dbw->exec(site_settings_schema());
}

/** Tema attivo per l'intero sito (scelto dall'admin), con fallback sicuro. */
function active_theme(): string {
  static $t = null;
  if ($t !== null) return $t;
  $themes = available_themes();
  try {
    $db = db_ro();
    if ($db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='site_settings'")) {
      $st = $db->prepare("SELECT value FROM site_settings WHERE key = 'theme'");
      $v = $st->execute()->fetchArray(SQLITE3_ASSOC);
      if ($v && isset($themes[$v['value']])) {
        $t = $v['value'];
        return $t;
      }
    }
  } catch (Throwable $e) {
    // ignora: ripiega sul default
  }
  $t = RSSINTEL_DEFAULT_THEME;
  return $t;
}

/** Imposta il tema del sito (richiede ruolo admin: controllato dal chiamante). */
function set_active_theme(SQLite3 $dbw, string $theme): void {
  site_settings_ensure($dbw);
  $st = $dbw->prepare("
    INSERT INTO site_settings(key, value, updated_at) VALUES('theme', :v, datetime('now'))
    ON CONFLICT(key) DO UPDATE SET value = excluded.value, updated_at = excluded.updated_at
  ");
  $st->bindValue(':v', $theme, SQLITE3_TEXT);
  $st->execute();
}

/** URL (con cache-bust) del foglio di stile del tema attivo, per il tag <link>. */
function theme_href(): string {
  $t = active_theme();
  $file = __DIR__ . '/assets/themes/' . $t . '.css';
  $base = __DIR__ . '/assets/base.css';
  if (!is_file($file)) {
    $t = RSSINTEL_DEFAULT_THEME;
    $file = __DIR__ . '/assets/themes/' . $t . '.css';
  }
  $v = max((int)(@filemtime($file) ?: 0), (int)(@filemtime($base) ?: 0)) ?: time();
  return 'assets/themes/' . $t . '.css?v=' . $v;
}

// Ogni pagina che include lib.php viene registrata nel log accessi.
log_access();
