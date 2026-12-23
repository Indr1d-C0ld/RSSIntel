PRAGMA journal_mode=WAL;
PRAGMA foreign_keys=ON;

CREATE TABLE IF NOT EXISTS feeds (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  url           TEXT NOT NULL UNIQUE,
  title         TEXT,
  enabled       INTEGER NOT NULL DEFAULT 1,
  etag          TEXT,
  last_modified TEXT,
  last_fetch_at TEXT,
  last_status   INTEGER,
  last_error    TEXT,
  created_at    TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at    TEXT,
  -- classificazione dell'analista (feeds.php): tipo di testata e affidabilita'
  -- della FONTE secondo il codice dell'Ammiragliato (A-F; NULL = non valutata)
  category         TEXT,
  reliability      TEXT,
  reliability_note TEXT
);

CREATE TABLE IF NOT EXISTS items (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  feed_id       INTEGER NOT NULL REFERENCES feeds(id) ON DELETE CASCADE,
  guid          TEXT,
  title         TEXT,
  link          TEXT,
  author        TEXT,
  published_at  TEXT,
  fetched_at    TEXT NOT NULL DEFAULT (datetime('now')),
  raw_path      TEXT,
  text_path     TEXT,
  content_hash  TEXT,
  UNIQUE(feed_id, guid),
  UNIQUE(feed_id, link)
);

-- FTS: indicizza titolo + testo + url + feed title (se vuoi)
-- FTS5 self-contained (senza content=''): conserva il testo indicizzato, cosi'
-- snippet()/highlight() funzionano nei risultati di ricerca.
CREATE VIRTUAL TABLE IF NOT EXISTS items_fts USING fts5(
  title,
  body,
  link,
  feed,
  tokenize='unicode61'
);

-- Niente trigger in inserimento (dal 2026-10-21): la riga dell'indice la
-- scrive il fetcher una volta sola, gia' con il testo (prima un trigger inseriva
-- una riga vuota e il fetcher la rifaceva: ogni articolo scritto due volte).
DROP TRIGGER IF EXISTS items_ai;

-- ...e anche in cancellazione: senza questo trigger, eliminare un feed (cascata
-- su items) lasciava le righe degli articoli nell'indice. Scatta anche sulle
-- cancellazioni prodotte dalla cascata della chiave esterna.
CREATE TRIGGER IF NOT EXISTS items_ad AFTER DELETE ON items BEGIN
  DELETE FROM items_fts WHERE rowid = old.id;
END;

CREATE TABLE IF NOT EXISTS annotations (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  item_id     INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
  note        TEXT NOT NULL,
  quote       TEXT,
  author      TEXT NOT NULL,
  created_at  TEXT NOT NULL DEFAULT (datetime('now')),
  updated_at  TEXT
);

CREATE TABLE IF NOT EXISTS tags (
  id    INTEGER PRIMARY KEY AUTOINCREMENT,
  name  TEXT NOT NULL UNIQUE
);

CREATE TABLE IF NOT EXISTS annotation_tags (
  annotation_id INTEGER NOT NULL REFERENCES annotations(id) ON DELETE CASCADE,
  tag_id        INTEGER NOT NULL REFERENCES tags(id) ON DELETE CASCADE,
  PRIMARY KEY(annotation_id, tag_id)
);

-- Utenti applicativi (autenticazione gestita dalla webapp: login.php).
-- La webapp la crea anche a runtime (login.php / users.php).
CREATE TABLE IF NOT EXISTS users (
  id            INTEGER PRIMARY KEY AUTOINCREMENT,
  username      TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  role          TEXT NOT NULL DEFAULT 'reader',   -- reader | collaborator | admin
  disabled      INTEGER NOT NULL DEFAULT 0,
  created_by    TEXT,
  created_at    TEXT NOT NULL DEFAULT (datetime('now')),
  last_login_at TEXT
);

-- Criteri di ricerca salvati, per utente (owner = username applicativo).
-- La webapp la crea anche a runtime al primo salvataggio (search.php).
CREATE TABLE IF NOT EXISTS saved_searches (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  owner        TEXT NOT NULL,
  name         TEXT NOT NULL,
  q            TEXT NOT NULL,
  feed_id      INTEGER,
  result_limit INTEGER,
  created_at   TEXT NOT NULL DEFAULT (datetime('now')),
  -- allerta: la ricerca viene rieseguita dopo ogni giro del fetcher sui soli
  -- articoli nuovi (rssintel_watch.py), le corrispondenze in watch_hits
  watch           INTEGER NOT NULL DEFAULT 0,
  last_checked_at TEXT,
  last_error      TEXT,
  UNIQUE(owner, name)
);

CREATE INDEX IF NOT EXISTS idx_items_feed ON items(feed_id);
-- La vista cronologica (browse.php) filtra e ordina per
-- COALESCE(published_at, fetched_at): l'espressione non e' sargable, quindi
-- serve un indice d'espressione, altrimenti ogni caricamento fa SCAN di items.
CREATE INDEX IF NOT EXISTS idx_items_when ON items(COALESCE(published_at, fetched_at) DESC);
CREATE INDEX IF NOT EXISTS idx_items_published_at ON items(published_at DESC);
CREATE INDEX IF NOT EXISTS idx_ann_item   ON annotations(item_id);
CREATE INDEX IF NOT EXISTS idx_saved_searches_owner ON saved_searches(owner, name);

-- Articoli salvati tra i favoriti, per utente, con nota personale.
-- La webapp la crea anche a runtime (favorites.php).
CREATE TABLE IF NOT EXISTS favorites (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  owner      TEXT NOT NULL,
  item_id    INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
  note       TEXT NOT NULL DEFAULT '',
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  UNIQUE(owner, item_id)
);
CREATE INDEX IF NOT EXISTS idx_favorites_owner ON favorites(owner, created_at DESC);

-- Log accessi: una riga per richiesta HTTP (scritta in shutdown da log_access()).
-- La webapp la crea anche a runtime.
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

-- Tentativi di login (riusciti e falliti): visibilita' brute-force + rate-limit.
CREATE TABLE IF NOT EXISTS login_attempts (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  username   TEXT NOT NULL DEFAULT '',
  ip         TEXT NOT NULL DEFAULT '',
  success    INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX IF NOT EXISTS idx_login_attempts_ip   ON login_attempts(ip, created_at);
CREATE INDEX IF NOT EXISTS idx_login_attempts_user ON login_attempts(username, created_at);

-- Cache paese per IP (risoluzione opzionale via ip-api.com se cfg()['ipgeo']).
CREATE TABLE IF NOT EXISTS ip_geo_cache (
  ip           TEXT PRIMARY KEY,
  country_code TEXT,
  country_name TEXT,
  resolved_at  TEXT NOT NULL DEFAULT (datetime('now'))
);

-- Impostazioni globali del sito (es. 'theme'): scelte dall'admin per tutti.
-- La webapp la crea anche a runtime (theme.php).
CREATE TABLE IF NOT EXISTS site_settings (
  key        TEXT PRIMARY KEY,
  value      TEXT,
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);

-- Catture visive degli articoli (PNG a pagina intera), su richiesta.
-- Il DB conserva solo metadati e percorso relativo: i file stanno in
-- <cartella del db>/captures/<item_id>/<id>.png, FUORI dalla webroot, e li
-- serve capture.php dopo require_login(). Li produce rssintel_capture.py
-- (timer systemd). La webapp crea la tabella anche a runtime (capture.php).
CREATE TABLE IF NOT EXISTS captures (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  item_id      INTEGER NOT NULL REFERENCES items(id) ON DELETE CASCADE,
  requested_by TEXT    NOT NULL,
  requested_at TEXT    NOT NULL DEFAULT (datetime('now')),
  status       TEXT    NOT NULL DEFAULT 'pending',  -- pending|running|done|error
  started_at   TEXT,
  finished_at  TEXT,
  url          TEXT    NOT NULL,   -- congelato al momento della richiesta
  final_url    TEXT,               -- dopo i redirect
  png_path     TEXT,               -- relativo alla cartella delle catture
  width        INTEGER,
  height       INTEGER,
  bytes        INTEGER,
  sha256       TEXT,               -- impronta del file
  error        TEXT
);
CREATE INDEX IF NOT EXISTS idx_captures_item   ON captures(item_id, requested_at DESC);
CREATE INDEX IF NOT EXISTS idx_captures_status ON captures(status, requested_at);

-- Corrispondenze delle allerte. Niente storico all'attivazione: solo articoli
-- indicizzati dopo. ON DELETE CASCADE su entrambi i lati: eliminare la ricerca
-- o l'articolo elimina la corrispondenza.
CREATE TABLE IF NOT EXISTS watch_hits (
  id        INTEGER PRIMARY KEY AUTOINCREMENT,
  search_id INTEGER NOT NULL REFERENCES saved_searches(id) ON DELETE CASCADE,
  item_id   INTEGER NOT NULL REFERENCES items(id)          ON DELETE CASCADE,
  found_at  TEXT    NOT NULL DEFAULT (datetime('now')),
  seen      INTEGER NOT NULL DEFAULT 0,
  UNIQUE(search_id, item_id)
);
CREATE INDEX IF NOT EXISTS idx_watch_hits_unseen ON watch_hits(search_id, seen);

-- Bot Telegram (bot/rssintel_bot.py). Le crea anche il bot all'avvio: sono qui
-- per documentarle e per il ripristino. Collegamenti tra account Telegram e
-- utenti RSSIntel: si revocano (revoked_at), non si cancellano, e spariscono con
-- l'utente. Nel backup privato tg_user_id e chat_id vengono anonimizzati.
CREATE TABLE IF NOT EXISTS tg_links (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  username     TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE ON UPDATE CASCADE,
  tg_user_id   INTEGER NOT NULL,
  chat_id      INTEGER NOT NULL,
  linked_at    TEXT NOT NULL DEFAULT (datetime('now')),
  last_seen_at TEXT,
  revoked_at   TEXT,
  blocked_at   TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_tg_links_active
  ON tg_links(tg_user_id) WHERE revoked_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_tg_links_user ON tg_links(username);

-- Codici monouso per /start: si conserva solo l'impronta sha256, durata 15 minuti.
CREATE TABLE IF NOT EXISTS tg_link_codes (
  code_hash  TEXT PRIMARY KEY,
  username   TEXT NOT NULL REFERENCES users(username) ON DELETE CASCADE ON UPDATE CASCADE,
  created_at TEXT NOT NULL DEFAULT (datetime('now')),
  expires_at TEXT NOT NULL,
  used_at    TEXT
);

-- Preferenze delle sentinelle che riguardano solo il bot Telegram: modalita' di
-- notifica (istantanea / riepilogo / solo Novita'), pausa e scadenza. La
-- sentinella vera resta la ricerca salvata (saved_searches.watch): queste
-- spariscono con lei. Senza riga, la modalita' e' 'digest'.
CREATE TABLE IF NOT EXISTS tg_watch_prefs (
  search_id    INTEGER PRIMARY KEY REFERENCES saved_searches(id) ON DELETE CASCADE,
  mode         TEXT NOT NULL DEFAULT 'digest' CHECK (mode IN ('instant', 'digest', 'novita')),
  detail       TEXT NOT NULL DEFAULT 'titles' CHECK (detail IN ('titles', 'counts')),
  paused_until TEXT,
  expires_at   TEXT,
  reminded_at  TEXT,
  updated_at   TEXT NOT NULL DEFAULT (datetime('now'))
);

-- App Android (webapp/api.php): un gettone per dispositivo, di cui si conserva
-- solo l'impronta sha256. Vale 90 giorni dall'ultimo uso; si revoca dal Profilo,
-- dall'app o cambiando la password. La crea anche la webapp al primo accesso.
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
