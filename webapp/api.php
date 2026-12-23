<?php
declare(strict_types=1);

/**
 * API dell'app Android (app-android/ nel repository).
 *
 *   api.php?a=<azione>     JSON: {ok: true, ...} oppure {ok: false, code, error}
 *
 * Accesso: a=login (POST) controlla utente e password come login.php, con lo
 * stesso limite di tentativi, e rende un gettone casuale per quel dispositivo.
 * L'app lo manda in «Authorization: Bearer …»; nel DB ne resta solo l'impronta
 * (app_tokens, vedi lib.php) e si revoca dal Profilo o dall'app.
 *
 * Niente sessione PHP: e' un file riscritto a ogni richiesta, e l'app controlla
 * le novita' da sola. Le letture non scrivono nulla, tranne la riga del log
 * accessi che lascia anche una pagina del portale; le richieste automatiche
 * (controllo periodico, immagini, scaricamento per la lettura fuori rete) no.
 *
 * Un gettone in un'intestazione non parte da solo da un'altra pagina, come
 * farebbe un cookie: per questo non serve il CSRF. Le POST vogliono comunque
 * X-RSSIntel-App, che un modulo HTML di un altro sito non puo' mettere.
 *
 * Regole, limiti e permessi sono quelli delle pagine: bollettino.php,
 * browse.php, search.php, novita.php, item.php, annotations.php,
 * favorites.php, capture.php, feeds.php. Chi cambia una regola la' la cambi
 * anche qui (app-android/strumenti/prova_api.py confronta i risultati).
 * Eliminare una fonte con il suo archivio resta solo sul portale.
 *
 * Le date escono come secondi Unix; i giorni sono di calendario RSSINTEL_TZ.
 */

const RSSINTEL_API = 1;

$GLOBALS['api_action'] = (string)($_GET['a'] ?? '');
if (in_array($GLOBALS['api_action'], ['pulse', 'image', 'capture_status', 'apk', 'info'], true)
    || !empty($_GET['auto'])) {
  define('RSSINTEL_NO_LOG', 1);
}

ini_set('display_errors', '0');
set_time_limit(20);
$_SESSION = [];
require __DIR__ . '/lib.php';

const API_VERSION     = 1;
const API_PER_PAGE    = 30;
const API_HITS_MAX    = 100;    // segnalazioni mostrate per allerta
const API_NAME_MAX    = 80;     // come search.php
const API_FEED_NOTE   = 500;    // come feeds.php
const API_ESTIMATE    = 14;     // giorni della stima, come il bot

/* =====================  Risposte  ===================== */

function out(array $x, int $code = 200): never {
  http_response_code($code);
  header('Content-Type: application/json; charset=utf-8');
  header('X-Content-Type-Options: nosniff');
  header('Cache-Control: no-store');
  $j = (string)json_encode($x, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_INVALID_UTF8_SUBSTITUTE);
  // Compresso qui: mod_deflate, di serie, il JSON non lo tocca, e in rete mobile conta.
  header('Vary: Accept-Encoding');
  if (strlen($j) > 1024 && str_contains((string)($_SERVER['HTTP_ACCEPT_ENCODING'] ?? ''), 'gzip')) {
    $j = (string)gzencode($j, 5);
    header('Content-Encoding: gzip');
  }
  header('Content-Length: ' . strlen($j));
  echo $j;
  exit;
}

function ok(array $x = []): never { out(['ok' => true] + $x); }

function fail(string $code, string $msg, int $http = 400, array $extra = []): never {
  out(['ok' => false, 'code' => $code, 'error' => $msg] + $extra, $http);
}

// Tempo scaduto (ricerca troppo larga) o errore fatale: anche li' l'app riceve JSON.
register_shutdown_function(static function (): void {
  $e = error_get_last();
  if (!$e || !in_array($e['type'], [E_ERROR, E_CORE_ERROR, E_COMPILE_ERROR], true) || headers_sent()) return;
  $slow = str_contains($e['message'], 'Maximum execution time');
  http_response_code($slow ? 503 : 500);
  header('Content-Type: application/json; charset=utf-8');
  echo json_encode($slow
    ? ['ok' => false, 'code' => 'slow', 'error' => 'La richiesta è troppo ampia: aggiungi una parola o un filtro.']
    : ['ok' => false, 'code' => 'server', 'error' => 'Errore interno del server.'], JSON_UNESCAPED_UNICODE);
});

/* =====================  Attrezzi  ===================== */

function api_db(): SQLite3 {
  static $db = null;
  if ($db === null) { $db = db_ro(); $db->enableExceptions(true); }
  return $db;
}

function api_dbw(): SQLite3 {
  static $db = null;
  if ($db === null) { $db = db_rw(); $db->enableExceptions(true); }
  return $db;
}

/** Esegue una query con i parametri indicati (int, testo o null) e ritorna le righe. */
function rows(SQLite3 $db, string $sql, array $params = []): array {
  $st = $db->prepare($sql);
  foreach ($params as $k => $v) {
    $st->bindValue($k, $v, $v === null ? SQLITE3_NULL : (is_int($v) ? SQLITE3_INTEGER : SQLITE3_TEXT));
  }
  $r = $st->execute();
  $out = [];
  if ($r->numColumns() > 0) while ($x = $r->fetchArray(SQLITE3_ASSOC)) $out[] = $x;
  $r->finalize();
  return $out;
}

/** Come rows(), per le scritture: ritorna le righe toccate. */
function run(SQLite3 $db, string $sql, array $params = []): int {
  rows($db, $sql, $params);
  return $db->changes();
}

function one(SQLite3 $db, string $sql, array $params = []): mixed {
  $r = rows($db, $sql, $params);
  return $r ? array_values($r[0])[0] : null;
}

/** Data del DB (UTC) -> secondi Unix, null se manca o non si legge. */
function ts(?string $s): ?int {
  $s = trim((string)$s);
  if ($s === '' || str_starts_with($s, '0000')) return null;
  try { return (new DateTime($s, new DateTimeZone('UTC')))->getTimestamp(); }
  catch (Throwable) { return null; }
}

/** Titolo in testo semplice: alcuni feed mandano le entita' gia' scritte (&amp;). */
function plain(?string $s): string {
  return trim(html_entity_decode((string)$s, ENT_QUOTES | ENT_HTML5, 'UTF-8'));
}

/** Come safe_url() ma senza escape HTML: qui l'indirizzo va in JSON. */
function link_ok(?string $u): string {
  return safe_url($u) === '' ? '' : trim((string)$u);
}

/** Giorno valido AAAA-MM-GG, altrimenti oggi (come bollettino.php). */
function day_param(string $day): string {
  $d = DateTime::createFromFormat('!Y-m-d', $day);
  return ($d && $d->format('Y-m-d') === $day) ? $day : date('Y-m-d');
}

/** Corpo di una POST: JSON (l'app) o modulo. */
function body(): array {
  static $b = null;
  if ($b !== null) return $b;
  if (str_starts_with(strtolower((string)($_SERVER['CONTENT_TYPE'] ?? '')), 'application/json')) {
    $j = json_decode((string)file_get_contents('php://input', false, null, 0, 1 << 18), true);
    return $b = is_array($j) ? $j : [];
  }
  return $b = $_POST;
}

function b_str(string $k): string { $v = body()[$k] ?? ''; return is_scalar($v) ? trim((string)$v) : ''; }
function b_int(string $k): int { $v = body()[$k] ?? 0; return is_scalar($v) ? (int)$v : 0; }
function b_bool(string $k): bool { return !empty(body()[$k]); }

/** Le colonne di un articolo in elenco, uguali per tutte le azioni. */
function item_cols(SQLite3 $db): string {
  return "i.id, i.title, i.link, i.published_at, i.fetched_at, i.feed_id,
          COALESCE(f.title, f.url) AS feed_title" . source_select_cols($db);
}

function item_row(array $x): array {
  return [
    'id'       => (int)$x['id'],
    'title'    => plain($x['title']),
    'link'     => link_ok($x['link']),
    'at'       => ts($x['published_at'] ?: $x['fetched_at']),
    'feed_id'  => (int)$x['feed_id'],
    'feed'     => (string)$x['feed_title'],
    'category' => $x['src_category'],
    'rel'      => $x['src_reliability'],
  ];
}

/* =====================  Ricerca  ===================== */

/**
 * La query come l'ha scritta l'utente, poi due ripieghi sempre piu' letterali:
 * «l'Iran», «Al-Aqsa», «iran-israel» per FTS5 sono errori di sintassi. E' la
 * stessa regola del bot (fts_forms() in rssintel_core.py).
 */
function fts_forms(string $q): array {
  $toks  = preg_split('~\s+~u', trim($q), -1, PREG_SPLIT_NO_EMPTY) ?: [];
  $quote = static fn(string $t): string => '"' . str_replace('"', '""', $t) . '"';
  $semi  = implode(' ', array_map(static fn($t) => in_array($t, ['AND', 'OR', 'NOT'], true) ? $t : $quote($t), $toks));
  $full  = implode(' ', array_map($quote, $toks));
  return array_values(array_unique(array_filter([trim($q), $semi, $full], static fn($f) => $f !== '')));
}

/** L'errore viene dalla query (sintassi FTS5) e non dal sistema? */
function fts_rejects(Throwable $e): bool {
  $m = strtolower($e->getMessage());
  foreach (['interrupted', 'locked', 'busy', 'disk i/o', 'unable to open', 'readonly', 'corrupt', 'no such table'] as $s) {
    if (str_contains($m, $s)) return false;
  }
  return true;
}

/** Prima forma che FTS accetta, con il numero di risultati per la condizione data. */
function fts_count(SQLite3 $db, string $q, string $where, array $params): array {
  $last = null;
  foreach (fts_forms($q) as $form) {
    try {
      $n = (int)one($db, "
        SELECT COUNT(*) FROM items_fts JOIN items i ON i.id = items_fts.rowid
        JOIN feeds f ON f.id = i.feed_id
        WHERE items_fts MATCH :q $where", [':q' => $form] + $params);
      return [$form, $n];
    } catch (Throwable $e) {
      if (!fts_rejects($e)) throw $e;
      $last = $e;
    }
  }
  fail('query', "La ricerca non è valida per l'indice" . ($last ? ': ' . $last->getMessage() : '') . '.');
}

/* =====================  Salute dei feed (come bollettino.php)  ===================== */

function feed_health(SQLite3 $db, string $a, string $b): array {
  $list = []; $problems = [];
  foreach (rows($db, "
      SELECT f.id, COALESCE(f.title, f.url) AS name, f.last_fetch_at, f.last_error,
             (SELECT COUNT(*) FROM items i WHERE i.feed_id = f.id
                AND COALESCE(i.published_at, i.fetched_at) BETWEEN :a AND :b) AS n_day,
             (SELECT COUNT(*) FROM items i WHERE i.feed_id = f.id
                AND COALESCE(i.published_at, i.fetched_at) >  datetime(:b, '-7 days')
                AND COALESCE(i.published_at, i.fetched_at) <= :b) AS n_7d,
             (SELECT COUNT(*) FROM items i WHERE i.feed_id = f.id
                AND COALESCE(i.published_at, i.fetched_at) >  datetime(:b, '-30 days')
                AND COALESCE(i.published_at, i.fetched_at) <= datetime(:b, '-7 days')) AS n_base
      FROM feeds f WHERE f.enabled = 1
      ORDER BY n_day DESC, name COLLATE NOCASE", [':a' => $a, ':b' => $b]) as $x) {
    $why = [];
    if (!empty($x['last_error'])) {
      $why[] = ['kind' => 'error', 'text' => 'errore: ' . mb_substr((string)$x['last_error'], 0, 120)];
    }
    if (!empty($x['last_fetch_at']) && strtotime((string)$x['last_fetch_at'] . ' UTC') < time() - 7 * 3600) {
      $why[] = ['kind' => 'stale', 'text' => 'non aggiornato dal ' . fmt_dt((string)$x['last_fetch_at'])];
    }
    $expected = (int)$x['n_base'] / 23 * 7;
    if ((int)$x['n_7d'] === 0 && $expected >= 3) {
      $why[] = ['kind' => 'silent', 'text' => sprintf(
        'nessun articolo in 7 giorni, contro ~%s attesi al suo ritmo abituale', number_format($expected, 1, ',', '.'))];
    }
    $list[] = ['id' => (int)$x['id'], 'name' => (string)$x['name'], 'day' => (int)$x['n_day'],
               'week' => (int)$x['n_7d'], 'base' => (int)$x['n_base']];
    if ($why) $problems[] = ['id' => (int)$x['id'], 'name' => (string)$x['name'], 'why' => $why];
  }
  return [$list, $problems];
}

/* =====================  APK (facoltativo)  ===================== */

/** L'APK piu' recente nella cartella indicata da `apk_dir` in config.php: [percorso, versione]. */
function latest_apk(): ?array {
  $dir = rtrim((string)(cfg()['apk_dir'] ?? ''), '/');
  if ($dir === '') return null;
  $best = null;
  foreach (glob($dir . '/RSSIntel-Android-*.apk') ?: [] as $f) {
    if (!preg_match('~^RSSIntel-Android-(\d+\.\d+\.\d+)\.apk$~', basename($f), $m) || !is_file($f) || is_link($f)) continue;
    if ($best === null || version_compare($m[1], $best[1], '>')) $best = [$f, $m[1]];
  }
  return $best;
}

/* =====================  Catture  ===================== */

function capture_row(array $c): array {
  return [
    'id'       => (int)$c['id'],
    'status'   => (string)$c['status'],
    'label'    => capture_badge($c),
    'at'       => ts($c['finished_at'] ?: $c['requested_at']),
    'width'    => (int)$c['width'],
    'height'   => (int)$c['height'],
    'bytes'    => (int)$c['bytes'],
    'sha256'   => (string)$c['sha256'],
    'error'    => (string)($c['error'] ?? ''),
    'mine'     => is_admin() || (string)$c['requested_by'] === current_user(),
  ];
}

/** File di una cattura, solo se cade dentro la cartella delle catture (come capture.php). */
function capture_file(string $rel, bool $thumb): ?string {
  if ($rel === '') return null;
  if ($thumb) $rel = (string)preg_replace('~\.(png|jpg)$~', '_thumb.jpg', $rel);
  $root = realpath(captures_dir());
  $full = realpath(captures_dir() . '/' . $rel);
  return ($root !== false && $full !== false && str_starts_with($full, $root . '/')) ? $full : null;
}

/* =====================  Allerte: preferenze di notifica  ===================== */

/** Le preferenze del bot (modalita', pausa, scadenza) valgono anche per le notifiche dell'app. */
function prefs_exist(SQLite3 $db): bool {
  return (bool)$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='tg_watch_prefs'");
}

function saved_exist(SQLite3 $db): bool {
  return (bool)$db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='saved_searches'");
}

function owned_search(int $id): array {
  $s = saved_exist(api_db())
    ? rows(api_db(), "SELECT * FROM saved_searches WHERE id = :i AND owner = :o", [':i' => $id, ':o' => current_user()])
    : [];
  if (!$s) fail('missing', 'Ricerca non trovata.', 404);
  return $s[0];
}

/* =====================  Accesso  ===================== */

$action = $GLOBALS['api_action'];
$post   = ($_SERVER['REQUEST_METHOD'] ?? '') === 'POST';
$agent  = (string)($_SERVER['HTTP_USER_AGENT'] ?? '');
$version = preg_match('~^RSSIntelApp/([0-9.]{1,20})~', $agent, $m) ? $m[1] : '';

if ($post && empty($_SERVER['HTTP_X_RSSINTEL_APP'])) {
  fail('app', "Intestazione dell'app mancante.", 403);
}

try {

if ($action === 'info') ok(['app' => 'rssintel', 'api' => API_VERSION]);

if ($action === 'login') {
  if (!$post) fail('method', 'POST richiesto.', 405);
  $dbw = api_dbw();
  users_ensure($dbw);
  if ((int)$dbw->querySingle("SELECT COUNT(*) FROM users") === 0) {
    fail('bootstrap', "Sul server non c'è ancora nessun utente: crea il primo amministratore dal portale.", 409);
  }
  $username = b_str('username');
  $password = body()['password'] ?? '';
  $password = is_string($password) ? $password : '';
  $ip = client_ip();
  if (recent_failed_logins($dbw, $ip, 15) >= 10) {
    record_login_attempt($username, $ip, false);
    fail('locked', 'Troppi tentativi falliti. Riprova tra qualche minuto.', 429);
  }
  $row = rows($dbw, "SELECT id, username, password_hash, role, disabled FROM users WHERE username = :u",
              [':u' => $username])[0] ?? null;
  // Come login.php: la password si verifica sempre, o il tempo di risposta
  // direbbe quali utenti esistono.
  $dummy = '$2y$12$9yivyWVJC118NZI6TCIo2O.65wADgKPbN3SC9yhMWjtbYecchtuku';
  $good  = password_verify($password, $row ? (string)$row['password_hash'] : $dummy);
  if (!$row || (int)$row['disabled'] === 1 || !$good) {
    record_login_attempt($username, $ip, false);
    usleep(300000);
    fail('credentials', 'Credenziali non valide.', 401);
  }
  record_login_attempt($username, $ip, true);
  $token = app_token_create($dbw, (int)$row['id'], b_str('device'), $version);
  run($dbw, "UPDATE users SET last_login_at = datetime('now') WHERE id = :i", [':i' => (int)$row['id']]);
  $_SESSION = ['uid' => (int)$row['id'], 'uname' => (string)$row['username'], 'role' => (string)$row['role']];
  ok(['token' => $token, 'user' => ['name' => (string)$row['username'], 'role' => (string)$row['role']]]);
}

// Apache non mette Authorization fra le variabili ($_SERVER): con mod_php la si legge
// dalle intestazioni. X-RSSIntel-Token serve dove PHP passa da FastCGI senza
// CGIPassAuth, e li' non arriva affatto.
$auth  = (string)($_SERVER['HTTP_AUTHORIZATION'] ?? $_SERVER['REDIRECT_HTTP_AUTHORIZATION'] ?? '');
if ($auth === '' && function_exists('getallheaders')) {
  $auth = (string)(array_change_key_case(getallheaders())['authorization'] ?? '');
}
$token = str_starts_with($auth, 'Bearer ') ? substr($auth, 7) : (string)($_SERVER['HTTP_X_RSSINTEL_TOKEN'] ?? '');
$tok   = app_token_auth(api_db(), $token);
if ($tok) $_SESSION = ['uid' => (int)$tok['user_id']];
if (!$tok || auth_user() === null) fail('auth', "Accesso scaduto o revocato: rientra.", 401);
if ((int)$tok['stale'] === 1) {
  try { app_token_touch(api_dbw(), (int)$tok['id'], $version); } catch (Throwable) { /* al prossimo giro */ }
}

$me    = current_user();
$uid   = (int)$tok['user_id'];
$db    = api_db();

$writes = ['logout', 'device_revoke', 'seen', 'search_save', 'search_delete', 'watch', 'watch_prefs', 'favorite',
           'note_add', 'note_edit', 'note_delete', 'capture_add', 'capture_delete', 'feed_add', 'feed_toggle', 'feed_classify'];
if (in_array($action, $writes, true) !== $post) {
  fail('method', $post ? 'Azione di sola lettura o sconosciuta.' : 'POST richiesto.', 405);
}
$need_notes = static function (): void {
  if (!can_annotate()) fail('role', 'Il tuo ruolo è di sola lettura.', 403);
};
$need_admin = static function (): void {
  if (!is_admin()) fail('role', 'Serve il ruolo di amministratore.', 403);
};

switch ($action) {

/* ---------- avvio, controllo periodico, dispositivi ---------- */

case 'start':
  $feeds = [];
  foreach (rows($db, "SELECT f.id, COALESCE(f.title, f.url) AS name, f.enabled" . source_select_cols($db)
                   . " FROM feeds f ORDER BY f.enabled DESC, name COLLATE NOCASE") as $f) {
    $feeds[] = ['id' => (int)$f['id'], 'name' => (string)$f['name'], 'enabled' => (int)$f['enabled'] === 1,
                'category' => $f['src_category'], 'rel' => $f['src_reliability']];
  }
  $cats = [];
  foreach (source_categories() as $k => [$label, $desc]) $cats[] = ['key' => $k, 'label' => $label, 'desc' => $desc];
  $scale = [];
  foreach (source_reliability_scale() as $k => $desc) $scale[] = ['key' => $k, 'desc' => $desc];
  ok([
    'api' => API_VERSION,
    'user' => ['name' => $me, 'role' => current_role(), 'notes' => can_annotate(), 'admin' => is_admin()],
    'theme' => active_theme(),
    'today' => date('Y-m-d'),
    'feeds' => $feeds, 'categories' => $cats, 'reliability' => $scale,
    'unseen' => watch_unseen_count($db, $me),
    'last_fetch' => ts((string)$db->querySingle("SELECT MAX(last_fetch_at) FROM feeds WHERE enabled = 1")),
    'prefs' => prefs_exist($db),
    'apk' => latest_apk()[1] ?? null,
  ]);

case 'pulse':
  // Il controllo periodico dell'app: poche letture, nessuna scrittura.
  $after = (int)($_GET['after'] ?? 0);
  $hits = []; $last = 0;
  if (watch_table_exists($db)) {
    $last = (int)one($db, "SELECT COALESCE(MAX(w.id), 0) FROM watch_hits w JOIN saved_searches s ON s.id = w.search_id
                           WHERE s.owner = :o", [':o' => $me]);
    if ($last > $after) {
      $p = prefs_exist($db);
      foreach (rows($db, "
          SELECT w.id AS hit, w.search_id, s.name AS watch,
                 " . ($p ? "COALESCE(p.mode, 'digest') AS mode, COALESCE(p.detail, 'titles') AS detail,
                 p.paused_until > datetime('now') AS paused" : "'digest' AS mode, 'titles' AS detail, 0 AS paused") . ",
                 " . item_cols($db) . "
          FROM watch_hits w JOIN saved_searches s ON s.id = w.search_id
          JOIN items i ON i.id = w.item_id JOIN feeds f ON f.id = i.feed_id
          " . ($p ? "LEFT JOIN tg_watch_prefs p ON p.search_id = s.id" : "") . "
          WHERE s.owner = :o AND w.seen = 0 AND w.id > :a
          ORDER BY w.id DESC LIMIT 50", [':o' => $me, ':a' => $after]) as $x) {
        $hits[] = ['hit' => (int)$x['hit'], 'watch_id' => (int)$x['search_id'], 'watch' => (string)$x['watch'],
                   'mode' => (string)$x['mode'], 'detail' => (string)$x['detail'], 'paused' => (int)$x['paused'] === 1,
                   'item' => item_row($x)];
      }
    }
  }
  // Per il widget: gli ultimi articoli delle fonti mirate; dove le fonti non sono
  // classificate, gli ultimi e basta. Solo le raccolte recenti, o sarebbe una scansione.
  $top = rows($db, "SELECT " . item_cols($db) . " FROM items i JOIN feeds f ON f.id = i.feed_id
                    WHERE i.id > (SELECT MAX(id) FROM items) - 2000 AND COALESCE(i.published_at, i.fetched_at) <= datetime('now')
                    ORDER BY (COALESCE(src_category, 'generalista') <> 'generalista') DESC,
                             COALESCE(i.published_at, i.fetched_at) DESC, i.id DESC LIMIT 5");
  $problems = [];
  if (is_admin()) {
    [$pa, $pb] = day_bounds_utc(date('Y-m-d'));
    foreach (feed_health($db, $pa, $pb)[1] as $p) {
      $problems[] = ['id' => $p['id'], 'name' => $p['name'], 'kinds' => array_column($p['why'], 'kind'),
                     'text' => implode(' · ', array_column($p['why'], 'text'))];
    }
  }
  ok(['unseen' => watch_unseen_count($db, $me), 'last_hit' => $last, 'hits' => $hits,
      'last_fetch' => ts((string)$db->querySingle("SELECT MAX(last_fetch_at) FROM feeds WHERE enabled = 1")),
      'top' => array_map('item_row', $top), 'problems' => $problems, 'apk' => latest_apk()[1] ?? null]);

case 'devices':
  $list = [];
  foreach (app_tokens_of($db, $uid) as $d) {
    $list[] = ['id' => (int)$d['id'], 'device' => (string)$d['device'], 'version' => (string)$d['app_version'],
               'created' => ts($d['created_at']), 'seen' => ts($d['last_seen_at']), 'this' => (int)$d['id'] === (int)$tok['id']];
  }
  ok(['devices' => $list]);

case 'device_revoke':
  if (app_tokens_revoke(api_dbw(), $uid, b_int('id')) === 0) fail('missing', 'Dispositivo non trovato.', 404);
  ok();

case 'logout':
  app_tokens_revoke(api_dbw(), $uid, (int)$tok['id']);
  ok();

case 'apk':
  $apk = latest_apk();
  if (!$apk) fail('missing', "Sul server non c'è nessun APK dell'app.", 404);
  header('Content-Type: application/vnd.android.package-archive');
  header('Content-Length: ' . (string)filesize($apk[0]));
  header('Content-Disposition: attachment; filename="' . basename($apk[0]) . '"');
  readfile($apk[0]);
  exit;

/* ---------- bollettino ---------- */

case 'bulletin':
  $day = day_param((string)($_GET['day'] ?? ''));
  [$a, $b] = day_bounds_utc($day);
  $cats = source_categories();
  $caps = ['generalista' => 12, '__none' => 12];
  $by = []; $sources = []; $n = 0;
  foreach (rows($db, "
      SELECT " . item_cols($db) . "
      FROM items i JOIN feeds f ON f.id = i.feed_id
      WHERE COALESCE(i.published_at, i.fetched_at) BETWEEN :a AND :b
      ORDER BY COALESCE(i.published_at, i.fetched_at) DESC, i.id DESC", [':a' => $a, ':b' => $b]) as $x) {
    $k = isset($cats[(string)$x['src_category']]) ? (string)$x['src_category'] : '__none';
    $by[$k][] = $x; $sources[(string)$x['feed_title']] = 1; $n++;
  }
  $sections = [];
  foreach (['specialistica', 'istituzionale', 'analisi', 'blog', 'advocacy', 'generalista', '__none'] as $k) {
    if (empty($by[$k])) continue;
    $sections[] = [
      'key' => $k, 'label' => $k === '__none' ? 'non classificate' : $cats[$k][0],
      'desc' => $k === '__none' ? '' : $cats[$k][1], 'n' => count($by[$k]),
      'items' => array_map('item_row', array_slice($by[$k], 0, $caps[$k] ?? 40)),
    ];
  }
  $alerts = []; $watches = 0;
  if (watch_table_exists($db)) {
    foreach (rows($db, "
        SELECT s.id, s.name, COUNT(*) AS n, SUM(w.seen = 0) AS unseen
        FROM watch_hits w JOIN saved_searches s ON s.id = w.search_id
        WHERE s.owner = :o AND w.found_at BETWEEN :a AND :b
        GROUP BY s.id ORDER BY n DESC, s.name", [':o' => $me, ':a' => $a, ':b' => $b]) as $x) {
      $alerts[] = ['id' => (int)$x['id'], 'name' => (string)$x['name'], 'n' => (int)$x['n'], 'unseen' => (int)$x['unseen']];
    }
    $watches = (int)one($db, "SELECT COUNT(*) FROM saved_searches WHERE watch = 1 AND owner = :o", [':o' => $me]);
  }
  [$health, $problems] = feed_health($db, $a, $b);
  ok([
    'day' => $day, 'today' => date('Y-m-d'), 'n' => $n, 'sources' => count($sources),
    'last_fetch' => ts((string)$db->querySingle("SELECT MAX(last_fetch_at) FROM feeds WHERE enabled = 1")),
    'notes' => (int)one($db, "SELECT COUNT(*) FROM annotations WHERE created_at BETWEEN :a AND :b", [':a' => $a, ':b' => $b]),
    'sections' => $sections, 'alerts' => $alerts, 'watches' => $watches,
    'health' => $health, 'problems' => $problems,
  ]);

/* ---------- lettura cronologica ---------- */

case 'browse':
  $day  = day_param((string)($_GET['day'] ?? ''));
  $mode = (string)($_GET['mode'] ?? 'day');
  $dow  = (int)date('N', strtotime($day));
  [$from, $to] = match ($mode) {
    'week'  => [date('Y-m-d', strtotime("$day -" . ($dow - 1) . ' days')), date('Y-m-d', strtotime("$day +" . (7 - $dow) . ' days'))],
    'month' => [date('Y-m-01', strtotime($day)), date('Y-m-t', strtotime($day))],
    default => [$day, $day],
  };
  $params = [':a' => day_bounds_utc($from)[0], ':b' => day_bounds_utc($to)[1]];
  [$cat_sql, $cat_val] = source_category_filter((string)($_GET['cat'] ?? ''), $db);
  $where = 'COALESCE(i.published_at, i.fetched_at) BETWEEN :a AND :b' . $cat_sql;
  if ($cat_val !== null) $params[':cat'] = $cat_val;
  if (($fid = (int)($_GET['feed'] ?? 0)) > 0) { $where .= ' AND i.feed_id = :f'; $params[':f'] = $fid; }
  $total = (int)one($db, "SELECT COUNT(*) FROM items i JOIN feeds f ON f.id = i.feed_id WHERE $where", $params);
  $page  = max(1, (int)($_GET['page'] ?? 1));
  $list  = rows($db, "SELECT " . item_cols($db) . " FROM items i JOIN feeds f ON f.id = i.feed_id WHERE $where
                      ORDER BY COALESCE(i.published_at, i.fetched_at) DESC, i.id DESC LIMIT :l OFFSET :s",
                $params + [':l' => API_PER_PAGE, ':s' => ($page - 1) * API_PER_PAGE]);
  ok(['from' => $from, 'to' => $to, 'total' => $total, 'page' => $page,
      'pages' => (int)ceil($total / API_PER_PAGE), 'items' => array_map('item_row', $list)]);

/* ---------- ricerca ---------- */

case 'search':
  $q = trim((string)($_GET['q'] ?? ''));
  if ($q === '') fail('query', 'Scrivi che cosa cercare.');
  $params = [];
  [$where, $cat_val] = source_category_filter((string)($_GET['cat'] ?? ''), $db);
  if ($cat_val !== null) $params[':cat'] = $cat_val;
  if (($fid = (int)($_GET['feed'] ?? 0)) > 0) { $where .= ' AND i.feed_id = :f'; $params[':f'] = $fid; }
  if (($days = (int)($_GET['days'] ?? 0)) > 0) {
    $where .= " AND COALESCE(i.published_at, i.fetched_at) >= datetime('now', :d)";
    $params[':d'] = '-' . min($days, 36500) . ' days';
  }
  [$form, $total] = fts_count($db, $q, $where, $params);
  $pages = (int)ceil($total / API_PER_PAGE);
  $page  = max(1, (int)($_GET['page'] ?? 1));
  $order = ($_GET['sort'] ?? '') === 'rank'
    ? 'items_fts.rank, i.id DESC' : 'COALESCE(i.published_at, i.fetched_at) DESC, i.id DESC';
  // Come nel bot: niente snippet() qui, che con ORDER BY … LIMIT verrebbe
  // calcolato per tutte le corrispondenze. Gli estratti solo per la pagina.
  $list = rows($db, "
      SELECT " . item_cols($db) . "
      FROM items_fts JOIN items i ON i.id = items_fts.rowid JOIN feeds f ON f.id = i.feed_id
      WHERE items_fts MATCH :q $where ORDER BY $order LIMIT :l OFFSET :s",
      [':q' => $form] + $params + [':l' => API_PER_PAGE, ':s' => ($page - 1) * API_PER_PAGE]);
  $snip = [];
  if ($list) {
    $in = implode(',', array_map(static fn($x) => (int)$x['id'], $list));
    // «+rowid»: una passata sola sulle corrispondenze. Senza, SQLite rifa' la ricerca
    // per ognuna delle 30 righe, e con un prefisso corto («in*») sono secondi.
    foreach (rows($db, "SELECT rowid AS id, snippet(items_fts, 1, char(2), char(3), '…', 24) AS s
                        FROM items_fts WHERE items_fts MATCH :q AND +rowid IN ($in)", [':q' => $form]) as $x) {
      $snip[(int)$x['id']] = trim((string)preg_replace('~\s+~u', ' ', (string)$x['s']));
    }
  }
  ok(['q' => $q, 'effective' => $form, 'total' => $total, 'page' => $page, 'pages' => $pages,
      'items' => array_map(static fn($x) => item_row($x) + ['snippet' => $snip[(int)$x['id']] ?? ''], $list)]);

case 'estimate':
  // Quanti articoli avrebbe trovato un'allerta: la condizione di rssintel_watch.py.
  $q = trim((string)($_GET['q'] ?? ''));
  if ($q === '') fail('query', 'Scrivi che cosa cercare.');
  $where = ''; $params = [];
  if (($fid = (int)($_GET['feed'] ?? 0)) > 0) { $where = ' AND i.feed_id = :f'; $params[':f'] = $fid; }
  [$form, $total] = fts_count($db, $q, $where, $params);
  [, $n] = fts_count($db, $form, $where . " AND i.fetched_at > datetime('now', '-" . API_ESTIMATE . " days')", $params);
  ok(['effective' => $form, 'total' => $total, 'days' => API_ESTIMATE, 'recent' => $n,
      'per_day' => round($n / API_ESTIMATE, 2), 'mode' => $n / API_ESTIMATE > 5 ? 'digest' : 'instant']);

/* ---------- articolo ---------- */

case 'item':
  $id = (int)($_GET['id'] ?? 0);
  $x = rows($db, "SELECT " . item_cols($db) . ", i.guid, i.author, i.text_path, f.url AS feed_url"
           . (feeds_classified($db) ? ', f.reliability_note AS src_note' : ', NULL AS src_note')
           . " FROM items i JOIN feeds f ON f.id = i.feed_id WHERE i.id = :i", [':i' => $id])[0] ?? null;
  if (!$x) fail('missing', 'Articolo non trovato.', 404);
  $text = read_text_maybe_gz((string)$x['text_path']);
  $notes = [];
  foreach (rows($db, "SELECT a.id, a.note, a.quote, a.author, a.created_at, a.updated_at,
                             (SELECT group_concat(t.name, '|') FROM annotation_tags at JOIN tags t ON t.id = at.tag_id
                              WHERE at.annotation_id = a.id) AS tags
                      FROM annotations a WHERE a.item_id = :i ORDER BY a.created_at DESC, a.id DESC", [':i' => $id]) as $n) {
    $notes[] = ['id' => (int)$n['id'], 'note' => (string)$n['note'], 'quote' => (string)$n['quote'],
                'author' => (string)$n['author'], 'created' => ts($n['created_at']), 'updated' => ts($n['updated_at']),
                'tags' => $n['tags'] === null ? [] : explode('|', (string)$n['tags']),
                'mine' => can_annotate() && (is_admin() || (string)$n['author'] === $me)];
  }
  // Correlati per tag condivisi, come item.php.
  $related = rows($db, "
      SELECT " . item_cols($db) . ", COUNT(DISTINCT at.tag_id) AS shared
      FROM annotations a JOIN annotation_tags at ON at.annotation_id = a.id
      JOIN items i ON i.id = a.item_id JOIN feeds f ON f.id = i.feed_id
      WHERE a.item_id <> :i AND at.tag_id IN (
        SELECT at2.tag_id FROM annotation_tags at2 JOIN annotations a2 ON a2.id = at2.annotation_id WHERE a2.item_id = :i)
      GROUP BY i.id ORDER BY shared DESC, i.id DESC LIMIT 10", [':i' => $id]);
  $fav = $db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='favorites'")
    ? (rows($db, "SELECT note FROM favorites WHERE owner = :o AND item_id = :i", [':o' => $me, ':i' => $id])[0] ?? null) : null;
  ok(['item' => item_row($x) + [
    'fetched' => ts($x['fetched_at']), 'published' => ts($x['published_at']),
    'author' => plain($x['author']), 'guid' => (string)$x['guid'],
    'feed_url' => (string)$x['feed_url'], 'src_note' => (string)$x['src_note'],
    'text' => $text, 'keywords' => $text !== '' ? extract_keywords($text, 10) : [],
    'favorite' => $fav !== null, 'favorite_note' => (string)($fav['note'] ?? ''),
    'notes' => $notes,
    'related' => array_map(static fn($r) => item_row($r) + ['shared' => (int)$r['shared']], $related),
    'captures' => array_map('capture_row', captures_for_items($db, [$id])[$id] ?? []),
  ]]);

/* ---------- novità ---------- */

case 'news':
  $all = !empty($_GET['all']);
  $out = [];
  if (watch_table_exists($db)) {
    foreach (rows($db, "SELECT id, name, q, feed_id, last_checked_at, last_error, watch FROM saved_searches s
                        WHERE owner = :o AND (watch = 1 OR EXISTS
                          (SELECT 1 FROM watch_hits w WHERE w.search_id = s.id AND w.seen = 0))
                        ORDER BY name COLLATE NOCASE", [':o' => $me]) as $w) {
      $out[(int)$w['id']] = ['id' => (int)$w['id'], 'name' => (string)$w['name'], 'q' => (string)$w['q'],
        'feed_id' => $w['feed_id'] === null ? null : (int)$w['feed_id'], 'on' => (int)$w['watch'] === 1,
        'checked' => ts($w['last_checked_at']), 'error' => (string)$w['last_error'], 'unseen' => 0, 'n' => 0, 'items' => []];
    }
    foreach (rows($db, "
        SELECT w.id AS hit, w.search_id, w.found_at, w.seen, " . item_cols($db) . "
        FROM watch_hits w JOIN saved_searches s ON s.id = w.search_id
        JOIN items i ON i.id = w.item_id JOIN feeds f ON f.id = i.feed_id
        WHERE s.owner = :o AND (w.seen = 0 OR (:t = 1 AND w.found_at >= datetime('now', '-7 days')))
        ORDER BY w.seen ASC, COALESCE(i.published_at, i.fetched_at) DESC", [':o' => $me, ':t' => $all ? 1 : 0]) as $x) {
      $sid = (int)$x['search_id'];
      if (!isset($out[$sid])) continue;   // allerta spenta, solo segnalazioni gia' viste
      $out[$sid]['n']++;
      if ((int)$x['seen'] === 0) $out[$sid]['unseen']++;
      if (count($out[$sid]['items']) < API_HITS_MAX) {
        $out[$sid]['items'][] = item_row($x) + ['hit' => (int)$x['hit'], 'found' => ts($x['found_at']), 'seen' => (int)$x['seen'] === 1];
      }
    }
  }
  ok(['unseen' => array_sum(array_column($out, 'unseen')), 'watches' => array_values($out)]);

case 'seen':
  // Tutte, una ricerca, o singole segnalazioni (anche da rimettere fra le nuove).
  $dbw = api_dbw();
  watch_ensure($dbw);
  $mine = "search_id IN (SELECT id FROM saved_searches WHERE owner = :o)";
  $hits = body()['hits'] ?? null;
  if (is_array($hits)) {
    $ids = array_slice(array_values(array_unique(array_filter(array_map('intval', $hits)))), 0, 500);
    $val = array_key_exists('seen', body()) && !b_bool('seen') ? 0 : 1;
    $n = $ids ? run($dbw, "UPDATE watch_hits SET seen = :v WHERE seen <> :v AND id IN (" . implode(',', $ids) . ") AND $mine",
                    [':v' => $val, ':o' => $me]) : 0;
  } elseif (($sid = b_int('search_id')) > 0) {
    $n = run($dbw, "UPDATE watch_hits SET seen = 1 WHERE seen = 0 AND search_id = :s AND $mine", [':s' => $sid, ':o' => $me]);
  } elseif (b_bool('all')) {
    $n = run($dbw, "UPDATE watch_hits SET seen = 1 WHERE seen = 0 AND $mine", [':o' => $me]);
  } else {
    fail('input', 'Che cosa segno come visto?');
  }
  ok(['n' => $n, 'unseen' => watch_unseen_count($dbw, $me)]);

/* ---------- ricerche salvate e allerte ---------- */

case 'searches':
  $list = [];
  $p = prefs_exist($db);
  if (saved_exist($db)) {
    $unseen = watch_unseen_by_search($db, $me);
    foreach (rows($db, "
        SELECT s.id, s.name, s.q, s.feed_id, s.watch, s.last_checked_at, s.last_error, "
        . ($p ? "COALESCE(p.mode, 'digest') AS mode, p.expires_at,
                 CASE WHEN p.paused_until > datetime('now') THEN p.paused_until END AS paused_until"
              : "'digest' AS mode, NULL AS expires_at, NULL AS paused_until") . "
        FROM saved_searches s " . ($p ? "LEFT JOIN tg_watch_prefs p ON p.search_id = s.id" : "") . "
        WHERE s.owner = :o ORDER BY s.watch DESC, s.name COLLATE NOCASE", [':o' => $me]) as $s) {
      $list[] = ['id' => (int)$s['id'], 'name' => (string)$s['name'], 'q' => (string)$s['q'],
        'feed_id' => $s['feed_id'] === null ? null : (int)$s['feed_id'], 'watch' => (int)$s['watch'] === 1,
        'checked' => ts($s['last_checked_at']), 'error' => (string)$s['last_error'], 'mode' => (string)$s['mode'],
        'expires' => ts($s['expires_at']), 'paused' => ts($s['paused_until']), 'unseen' => $unseen[(int)$s['id']] ?? 0];
    }
  }
  ok(['prefs' => $p, 'searches' => $list]);

case 'search_save':
  $name = b_str('name'); $q = b_str('q'); $fid = b_int('feed_id') ?: null;
  if ($name === '' || $q === '') fail('input', 'Nome e ricerca sono obbligatori.');
  if (mb_strlen($name, 'UTF-8') > API_NAME_MAX) fail('input', 'Nome troppo lungo (massimo ' . API_NAME_MAX . ' caratteri).');
  if (mb_strlen($q, 'UTF-8') > 500) fail('input', 'Ricerca troppo lunga (massimo 500 caratteri).');
  // Si salva la forma che l'indice accetta: il controllo dopo la raccolta la
  // esegue cosi' com'e', e una query sbagliata non segnalerebbe mai niente.
  [$form] = fts_count($db, $q, '', []);
  $dbw = api_dbw();
  if (!saved_exist($dbw)) fail('missing', 'Il portale non ha ancora la tabella delle ricerche: apri una volta la pagina Ricerca.', 409);
  watch_ensure($dbw);
  $old = rows($dbw, "SELECT q, feed_id FROM saved_searches WHERE owner = :o AND name = :n", [':o' => $me, ':n' => $name])[0] ?? null;
  $same = $old && (string)$old['q'] === $form && ($old['feed_id'] === null ? null : (int)$old['feed_id']) === $fid;
  if ($old && !$same && !b_bool('overwrite')) {
    fail('exists', 'Hai già una ricerca «' . $name . '» con parole diverse.', 409);
  }
  run($dbw, "INSERT INTO saved_searches(owner, name, q, feed_id, result_limit) VALUES(:o, :n, :q, :f, 50)
             ON CONFLICT(owner, name) DO UPDATE SET q = excluded.q, feed_id = excluded.feed_id,
               result_limit = excluded.result_limit, created_at = datetime('now')",
      [':o' => $me, ':n' => $name, ':q' => $form, ':f' => $fid]);
  $sid = (int)one($dbw, "SELECT id FROM saved_searches WHERE owner = :o AND name = :n", [':o' => $me, ':n' => $name]);
  if (b_bool('watch')) {
    run($dbw, "UPDATE saved_searches
               SET last_checked_at = CASE WHEN watch = 1 THEN last_checked_at ELSE datetime('now') END,
                   watch = 1, last_error = NULL WHERE id = :i", [':i' => $sid]);
    if (in_array($mode = b_str('mode'), ['instant', 'digest', 'novita'], true) && prefs_exist($dbw)) {
      run($dbw, "INSERT INTO tg_watch_prefs(search_id, mode) VALUES(:i, :m)
                 ON CONFLICT(search_id) DO UPDATE SET mode = excluded.mode, updated_at = datetime('now')",
          [':i' => $sid, ':m' => $mode]);
    }
  }
  ok(['id' => $sid, 'q' => $form]);

case 'search_delete':
  $s = owned_search(b_int('id'));
  run(api_dbw(), "DELETE FROM saved_searches WHERE id = :i AND owner = :o", [':i' => (int)$s['id'], ':o' => $me]);
  ok();

case 'watch':
  $s = owned_search(b_int('id'));
  $dbw = api_dbw();
  watch_ensure($dbw);
  run($dbw, b_bool('on')
    ? "UPDATE saved_searches SET watch = 1, last_checked_at = datetime('now'), last_error = NULL WHERE id = :i AND watch = 0"
    : "UPDATE saved_searches SET watch = 0 WHERE id = :i", [':i' => (int)$s['id']]);
  ok();

case 'watch_prefs':
  $s = owned_search(b_int('id'));
  $dbw = api_dbw();
  if (!prefs_exist($dbw)) fail('missing', 'Le preferenze delle allerte arrivano con il bot Telegram, che qui non è installato.', 409);
  $i = [':i' => (int)$s['id']];
  run($dbw, "INSERT INTO tg_watch_prefs(search_id) VALUES(:i) ON CONFLICT(search_id) DO NOTHING", $i);
  if (in_array($mode = b_str('mode'), ['instant', 'digest', 'novita'], true)) {
    run($dbw, "UPDATE tg_watch_prefs SET mode = :m, updated_at = datetime('now') WHERE search_id = :i", $i + [':m' => $mode]);
  }
  if (array_key_exists('pause_days', body())) {   // 0 = riprendi
    $d = max(0, min(365, b_int('pause_days')));
    run($dbw, "UPDATE tg_watch_prefs SET paused_until = CASE WHEN :d = 0 THEN NULL ELSE datetime('now', '+' || :d || ' days') END,
               updated_at = datetime('now') WHERE search_id = :i", $i + [':d' => $d]);
  }
  if (array_key_exists('expire_days', body())) {  // 0 = senza scadenza
    $d = max(0, min(3650, b_int('expire_days')));
    run($dbw, "UPDATE tg_watch_prefs SET expires_at = CASE WHEN :d = 0 THEN NULL ELSE datetime('now', '+' || :d || ' days') END,
               reminded_at = NULL, updated_at = datetime('now') WHERE search_id = :i", $i + [':d' => $d]);
  }
  ok();

/* ---------- preferiti ---------- */

case 'favorites':
  $list = [];
  if ($db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='favorites'")) {
    foreach (rows($db, "SELECT fa.note AS fav_note, fa.created_at AS fav_at, " . item_cols($db) . "
                        FROM favorites fa JOIN items i ON i.id = fa.item_id JOIN feeds f ON f.id = i.feed_id
                        WHERE fa.owner = :o ORDER BY fa.created_at DESC, fa.id DESC", [':o' => $me]) as $x) {
      $list[] = item_row($x) + ['note' => (string)$x['fav_note'], 'added' => ts($x['fav_at'])];
    }
  }
  ok(['items' => $list]);

case 'favorite':
  // on = true aggiunge (o aggiorna la nota, se c'e'), on = false toglie.
  $id = b_int('id');
  $dbw = api_dbw();
  favorites_ensure($dbw);
  if (!b_bool('on')) {
    run($dbw, "DELETE FROM favorites WHERE owner = :o AND item_id = :i", [':o' => $me, ':i' => $id]);
    ok(['favorite' => false]);
  }
  if (!one($dbw, "SELECT 1 FROM items WHERE id = :i", [':i' => $id])) fail('missing', 'Articolo inesistente.', 404);
  $note = b_str('note');
  if (mb_strlen($note, 'UTF-8') > FAVORITE_MAX_NOTE) fail('input', 'Nota troppo lunga (massimo ' . FAVORITE_MAX_NOTE . ' caratteri).', 413);
  run($dbw, "INSERT INTO favorites(owner, item_id, note) VALUES(:o, :i, :n) ON CONFLICT(owner, item_id) DO "
          . (array_key_exists('note', body()) ? "UPDATE SET note = excluded.note" : "NOTHING"),
      [':o' => $me, ':i' => $id, ':n' => $note]);
  ok(['favorite' => true]);

/* ---------- annotazioni ---------- */

case 'notes':
  $where = []; $params = []; $join = '';
  if (($c = trim((string)($_GET['contains'] ?? ''))) !== '') {
    $where[] = '(a.note LIKE :c OR a.quote LIKE :c)'; $params[':c'] = '%' . $c . '%';
  }
  if (($t = trim((string)($_GET['tag'] ?? ''))) !== '') {
    $join = 'JOIN annotation_tags at ON at.annotation_id = a.id JOIN tags t ON t.id = at.tag_id';
    $where[] = 't.name = :t'; $params[':t'] = $t;
  }
  $list = [];
  foreach (rows($db, "SELECT a.id AS note_id, a.note, a.quote, a.author AS note_author, a.created_at, a.updated_at,
                             (SELECT group_concat(t2.name, '|') FROM annotation_tags x JOIN tags t2 ON t2.id = x.tag_id
                              WHERE x.annotation_id = a.id) AS tags, " . item_cols($db) . "
                      FROM annotations a JOIN items i ON i.id = a.item_id JOIN feeds f ON f.id = i.feed_id $join
                      " . ($where ? 'WHERE ' . implode(' AND ', $where) : '') . "
                      ORDER BY a.created_at DESC, a.id DESC LIMIT 200", $params) as $x) {
    $list[] = ['id' => (int)$x['note_id'], 'note' => (string)$x['note'], 'quote' => (string)$x['quote'],
      'author' => (string)$x['note_author'], 'created' => ts($x['created_at']), 'updated' => ts($x['updated_at']),
      'tags' => $x['tags'] === null ? [] : explode('|', (string)$x['tags']), 'item' => item_row($x)];
  }
  $tags = [];
  foreach (rows($db, "SELECT t.name, COUNT(*) AS n FROM tags t JOIN annotation_tags at ON at.tag_id = t.id
                      GROUP BY t.id ORDER BY n DESC, t.name COLLATE NOCASE LIMIT 60") as $x) {
    $tags[] = ['name' => (string)$x['name'], 'n' => (int)$x['n']];
  }
  ok(['notes' => $list, 'tags' => $tags]);

case 'note_add':
case 'note_edit':
  $need_notes();
  $note = b_str('note'); $quote = b_str('quote');
  if ($note === '') fail('input', 'La nota è vuota.');
  if (mb_strlen($note, 'UTF-8') > ANNOTATION_MAX_NOTE) fail('input', 'Nota troppo lunga (massimo ' . ANNOTATION_MAX_NOTE . ' caratteri).', 413);
  if (mb_strlen($quote, 'UTF-8') > ANNOTATION_MAX_QUOTE) fail('input', 'Citazione troppo lunga (massimo ' . ANNOTATION_MAX_QUOTE . ' caratteri).', 413);
  $dbw = api_dbw();
  if ($action === 'note_edit') {
    $a = rows($dbw, "SELECT author FROM annotations WHERE id = :i", [':i' => b_int('id')])[0] ?? null;
    if (!$a) fail('missing', 'Annotazione non trovata.', 404);
    if (!is_admin() && (string)$a['author'] !== $me) fail('role', "L'annotazione è di un altro utente.", 403);
    run($dbw, "UPDATE annotations SET note = :n, quote = :q, updated_at = datetime('now') WHERE id = :i",
        [':n' => $note, ':q' => $quote === '' ? null : $quote, ':i' => b_int('id')]);
    ok(['id' => b_int('id')]);
  }
  $item = b_int('item_id');
  if (!one($dbw, "SELECT 1 FROM items WHERE id = :i", [':i' => $item])) fail('missing', 'Articolo non trovato.', 404);
  // Tag normalizzati come annotations.php.
  $tags = [];
  foreach (explode(',', b_str('tags')) as $t) {
    $t = trim(mb_strtolower($t, 'UTF-8'));
    $t = (string)preg_replace(['/[^\p{L}\p{N}\s\-_]/u', '/\s+/'], ['', ' '], $t);
    if ($t !== '' && mb_strlen($t, 'UTF-8') <= 40) $tags[$t] = true;
  }
  $dbw->exec('BEGIN IMMEDIATE');
  try {
    run($dbw, "INSERT INTO annotations(item_id, note, quote, author) VALUES(:i, :n, :q, :a)",
        [':i' => $item, ':n' => $note, ':q' => $quote === '' ? null : $quote, ':a' => $me]);
    $id = $dbw->lastInsertRowID();
    foreach (array_keys($tags) as $t) {
      run($dbw, "INSERT OR IGNORE INTO tags(name) VALUES(:n)", [':n' => (string)$t]);
      run($dbw, "INSERT OR IGNORE INTO annotation_tags(annotation_id, tag_id) SELECT :a, id FROM tags WHERE name = :n",
          [':a' => $id, ':n' => (string)$t]);
    }
    $dbw->exec('COMMIT');
  } catch (Throwable $e) { $dbw->exec('ROLLBACK'); throw $e; }
  ok(['id' => $id]);

case 'note_delete':
  $need_notes();
  $dbw = api_dbw();
  $a = rows($dbw, "SELECT author FROM annotations WHERE id = :i", [':i' => b_int('id')])[0] ?? null;
  if (!$a) fail('missing', 'Annotazione non trovata.', 404);
  if (!is_admin() && (string)$a['author'] !== $me) fail('role', "L'annotazione è di un altro utente.", 403);
  run($dbw, "DELETE FROM annotations WHERE id = :i", [':i' => b_int('id')]);
  ok();

/* ---------- catture visive ---------- */

case 'image':
  $c = captures_table_exists($db)
    ? (rows($db, "SELECT id, status, png_path FROM captures WHERE id = :i", [':i' => (int)($_GET['id'] ?? 0)])[0] ?? null) : null;
  $file = $c && (string)$c['status'] === 'done' ? capture_file((string)$c['png_path'], !empty($_GET['thumb'])) : null;
  if ($file === null) fail('missing', 'Cattura non disponibile.', 404);
  header('Content-Type: ' . (str_ends_with($file, '.png') ? 'image/png' : 'image/jpeg'));
  header('Content-Length: ' . (string)filesize($file));
  header('X-Content-Type-Options: nosniff');
  readfile($file);
  exit;

case 'capture_status':
  $id = (int)($_GET['item'] ?? 0);
  ok(['captures' => array_map('capture_row', captures_for_items($db, [$id])[$id] ?? [])]);

case 'capture_add':
  $need_notes();
  $id = b_int('id');
  $dbw = api_dbw();
  captures_ensure($dbw);
  $x = rows($dbw, "SELECT link FROM items WHERE id = :i", [':i' => $id])[0] ?? null;
  if (!$x) fail('missing', 'Articolo inesistente.', 404);
  if (link_ok((string)$x['link']) === '') fail('input', "L'articolo non ha un link http/https utilizzabile.");
  if (capture_in_flight($dbw, $id)) fail('busy', "Per questo articolo c'è già una cattura in corso.", 409);
  run($dbw, "INSERT INTO captures(item_id, requested_by, url) VALUES(:i, :u, :l)",
      [':i' => $id, ':u' => $me, ':l' => (string)$x['link']]);
  @touch(captures_dir() . '/.richiesta');   // sveglia rssintel-capture.path, come capture.php
  ok(['captures' => array_map('capture_row', captures_for_items($dbw, [$id])[$id] ?? [])]);

case 'capture_delete':
  $need_notes();
  $dbw = api_dbw();
  $c = captures_table_exists($dbw)
    ? (rows($dbw, "SELECT id, status, png_path, requested_by FROM captures WHERE id = :i", [':i' => b_int('id')])[0] ?? null) : null;
  if (!$c) fail('missing', 'Cattura inesistente.', 404);
  if (!is_admin() && (string)$c['requested_by'] !== $me) fail('role', 'Puoi eliminare solo le catture che hai richiesto.', 403);
  if ((string)$c['status'] === 'running') fail('busy', 'Cattura in corso: riprova fra qualche istante.', 409);
  // Prima la riga e poi i file, per il motivo spiegato in capture.php.
  $files = [capture_file((string)$c['png_path'], false), capture_file((string)$c['png_path'], true)];
  run($dbw, "DELETE FROM captures WHERE id = :i", [':i' => (int)$c['id']]);
  foreach (array_filter($files) as $f) @unlink($f);
  ok();

/* ---------- statistiche ---------- */

case 'stats':
  $count = static fn(string $t): int => $db->querySingle("SELECT 1 FROM sqlite_master WHERE type='table' AND name='$t'")
    ? (int)$db->querySingle("SELECT COUNT(*) FROM $t") : 0;
  $when = 'COALESCE(published_at, fetched_at)';
  // Giorni e mesi di calendario, compresi quelli senza articoli: raggruppando soltanto,
  // un mese vuoto sparirebbe e "gli ultimi 12" andrebbero a pescare indietro di anni.
  $serie = static function (string $fmt, string $da, string $passo, int $quanti) use ($db, $when): array {
    $n = [];
    foreach (rows($db, "SELECT strftime('$fmt', $when, 'localtime') AS k, COUNT(*) AS n FROM items
                        WHERE $when >= datetime('now', 'localtime', $da, 'utc') GROUP BY k") as $x) $n[(string)$x['k']] = (int)$x['n'];
    $out = [];
    foreach (rows($db, "WITH RECURSIVE c(i) AS (SELECT 0 UNION ALL SELECT i + 1 FROM c WHERE i + 1 < $quanti)
                        SELECT strftime('$fmt', 'now', 'localtime', $da, '+' || i || ' $passo') AS k FROM c ORDER BY i") as $x) {
      $out[] = [(string)$x['k'], $n[(string)$x['k']] ?? 0];
    }
    return $out;
  };
  $day = array_map(static fn(array $x): array => ['d' => $x[0], 'n' => $x[1]], $serie('%Y-%m-%d', "'start of day', '-29 day'", 'day', 30));
  $month = array_map(static fn(array $x): array => ['m' => $x[0], 'n' => $x[1]], $serie('%Y-%m', "'start of month', '-11 month'", 'month', 12));
  $feeds = [];
  foreach (rows($db, "SELECT f.id, COALESCE(f.title, f.url) AS name, COUNT(i.id) AS n
                      FROM feeds f LEFT JOIN items i ON i.feed_id = f.id GROUP BY f.id ORDER BY n DESC, name COLLATE NOCASE") as $x) {
    $feeds[] = ['id' => (int)$x['id'], 'name' => (string)$x['name'], 'n' => (int)$x['n']];
  }
  ok([
    'items' => $count('items'), 'feeds' => $count('feeds'), 'notes' => $count('annotations'), 'tags' => $count('tags'),
    'favorites' => $count('favorites'), 'searches' => $count('saved_searches'), 'captures' => $count('captures'),
    'day' => (int)$db->querySingle("SELECT COUNT(*) FROM items WHERE $when >= datetime('now', '-1 day')"),
    'week' => (int)$db->querySingle("SELECT COUNT(*) FROM items WHERE $when >= datetime('now', '-7 day')"),
    'first' => ts((string)$db->querySingle("SELECT MIN($when) FROM items")),
    'db_bytes' => (int)(@filesize((string)cfg()['db_path']) ?: 0),
    'by_day' => $day, 'by_month' => $month, 'by_feed' => $feeds,
  ]);

/* ---------- fonti (solo amministratore) ---------- */

case 'feeds':
  $need_admin();
  $list = [];
  $c = feeds_classified($db);
  foreach (rows($db, "SELECT f.id, f.url, f.title, f.enabled, f.last_fetch_at, f.last_status, f.last_error"
           . source_select_cols($db) . ($c ? ', f.reliability_note AS src_note' : ', NULL AS src_note') . ",
             (SELECT COUNT(*) FROM items i WHERE i.feed_id = f.id) AS n,
             (SELECT MAX(COALESCE(i.published_at, i.fetched_at)) FROM items i WHERE i.feed_id = f.id) AS last_item
           FROM feeds f ORDER BY f.enabled DESC, COALESCE(f.title, f.url) COLLATE NOCASE") as $f) {
    $list[] = ['id' => (int)$f['id'], 'url' => (string)$f['url'], 'name' => (string)($f['title'] ?: $f['url']),
      'enabled' => (int)$f['enabled'] === 1, 'category' => $f['src_category'], 'rel' => $f['src_reliability'],
      'note' => (string)$f['src_note'], 'fetched' => ts($f['last_fetch_at']), 'status' => (int)$f['last_status'],
      'error' => (string)$f['last_error'], 'n' => (int)$f['n'], 'last_item' => ts($f['last_item'])];
  }
  ok(['feeds' => $list]);

case 'feed_add':
  $need_admin();
  $url = (string)preg_replace('/\s+/', '', b_str('url'));
  if (link_ok($url) === '') fail('input', "L'indirizzo deve iniziare con http:// o https://.");
  $dbw = api_dbw();
  $n = run($dbw, "INSERT OR IGNORE INTO feeds(url, enabled) VALUES(:u, 1)", [':u' => $url]);
  if ($n === 0) fail('exists', 'Questa fonte c\'è già.', 409);
  ok(['id' => $dbw->lastInsertRowID()]);

case 'feed_toggle':
  $need_admin();
  if (run(api_dbw(), "UPDATE feeds SET enabled = :e, updated_at = datetime('now') WHERE id = :i",
          [':e' => b_bool('on') ? 1 : 0, ':i' => b_int('id')]) === 0) fail('missing', 'Fonte non trovata.', 404);
  ok();

case 'feed_classify':
  $need_admin();
  $cat = b_str('category'); $rel = strtoupper(b_str('rel')); $note = b_str('note');
  if (mb_strlen($note, 'UTF-8') > API_FEED_NOTE) fail('input', 'Nota troppo lunga (massimo ' . API_FEED_NOTE . ' caratteri).', 413);
  $dbw = api_dbw();
  feeds_classification_ensure($dbw);
  if (run($dbw, "UPDATE feeds SET category = :c, reliability = :r, reliability_note = :n, updated_at = datetime('now') WHERE id = :i",
          [':c' => isset(source_categories()[$cat]) ? $cat : null,
           ':r' => isset(source_reliability_scale()[$rel]) ? $rel : null,
           ':n' => $note === '' ? null : $note, ':i' => b_int('id')]) === 0) fail('missing', 'Fonte non trovata.', 404);
  ok();
}

fail('action', 'Azione sconosciuta.', 404);

} catch (Throwable $e) {
  $m = strtolower($e->getMessage());
  if (str_contains($m, 'locked') || str_contains($m, 'busy')) {
    fail('busy', 'Il database è occupato dalla raccolta: riprova fra poco.', 503);
  }
  error_log('RSSIntel api ' . $action . ': ' . $e->getMessage());
  fail('server', 'Errore interno del server.', 500);
}
