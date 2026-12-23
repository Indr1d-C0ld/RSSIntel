#!/usr/bin/env python3
"""Collaudo di webapp/api.php su una COPIA di RSSIntel, mai sull'installazione vera.

Confronta le risposte dell'API con le pagine del portale (bollettino, lettura,
ricerca, novita'), poi prova scritture, ruoli, revoche e richieste ostili.

  python3 prova_api.py --url http://127.0.0.1:8191 --db /percorso/copia/rssintel.db

Nella copia crea due utenti di prova con password casuali. Solo libreria standard.
"""
import argparse, gzip, html, http.client, json, os, re, secrets, sqlite3, subprocess, sys, time
from urllib.parse import quote, urlencode, urlsplit

ap = argparse.ArgumentParser()
ap.add_argument("--url", required=True)
ap.add_argument("--db", required=True)
ap.add_argument("--fetcher", default=os.path.join(os.path.dirname(__file__), "../../fetcher"))
A = ap.parse_args()
if os.path.realpath(A.db).startswith("/var/lib/rssintel/"):
    sys.exit("Questa e' l'installazione vera: serve una copia.")
U = urlsplit(A.url)
good = bad = 0


def check(name, cond, extra=""):
    global good, bad
    if cond:
        good += 1
    else:
        bad += 1
    if not cond or os.environ.get("VERBOSO"):
        print(("  ok   " if cond else "  NO   ") + name + (f"  [{extra}]" if extra != "" and not cond else ""))


def sql(q, *p):
    con = sqlite3.connect(A.db, timeout=10)
    try:
        with con:
            con.execute("PRAGMA foreign_keys=ON")
            return con.execute(q, p).fetchall()
    finally:
        con.close()


def http_(method, path, body=None, headers=None):
    c = http.client.HTTPConnection(U.hostname, U.port, timeout=30)
    c.request(method, U.path + "/" + path, body, headers or {})
    r = c.getresponse()
    data = r.read()
    c.close()
    return r.status, r.headers, data


class App:
    def __init__(self):
        self.token = None

    def call(self, a, post=None, raw=False, headers=None, **q):
        h = {"User-Agent": "RSSIntelApp/9.9.9 (prova)"}
        if self.token:
            h["Authorization"] = "Bearer " + self.token
        body = None
        if post is not None:
            body = json.dumps(post)
            h |= {"Content-Type": "application/json", "X-RSSIntel-App": "1"}
        h |= headers or {}
        s, hd, d = http_("POST" if post is not None else "GET", "api.php?" + urlencode({"a": a, **q}), body, h)
        if raw:
            return s, hd, d
        return s, json.loads(d)

    def get(self, a, **q):
        s, j = self.call(a, **q)
        if not j.get("ok"):
            raise AssertionError(f"{a} {q}: {s} {j}")
        return j

    def post(self, a, **p):
        s, j = self.call(a, post=p)
        if not j.get("ok"):
            raise AssertionError(f"{a} {p}: {s} {j}")
        return j


class Web:
    """Il portale, con il suo cookie (il flag Secure qui non conta: siamo su 127.0.0.1)."""

    def __init__(self, user, pw):
        s, h, d = http_("GET", "login.php")
        self.cookie = h["Set-Cookie"].split(";")[0]
        s, h, d = self.req("POST", "login.php", {"username": user, "password": pw, "csrf": self.csrf(d)})
        for c in h.get_all("Set-Cookie") or []:
            self.cookie = c.split(";")[0]
        assert s == 302, "login sul portale"

    def csrf(self, d):
        return re.search(rb'name="csrf" value="([0-9a-f]+)"', d).group(1).decode()

    def req(self, m, path, form=None):
        h = {"Cookie": self.cookie}
        if form is not None:
            h["Content-Type"] = "application/x-www-form-urlencoded"
        return http_(m, path, urlencode(form) if form is not None else None, h)

    def page(self, path):
        s, _, d = self.req("GET", path)
        assert s == 200, (path, s)
        return d.decode()


def ids(page):
    out = []
    for m in re.finditer(r'<a href="item\.php\?id=(\d+)"><b>', page):
        out.append(int(m.group(1)))
    return out


def user(name, role):
    pw = secrets.token_urlsafe(12)
    hsh = subprocess.run(["php", "-r", "echo password_hash($argv[1], PASSWORD_DEFAULT, ['cost' => 10]);", pw],
                         capture_output=True, text=True, check=True).stdout
    sql("DELETE FROM users WHERE username = ?", name)
    sql("INSERT INTO users(username, password_hash, role) VALUES (?, ?, ?)", name, hsh, role)
    return pw


sql("DELETE FROM login_attempts")
for t in ("saved_searches", "favorites", "annotations", "tags", "captures"):
    sql(f"DELETE FROM {t}")
pw = user("prova-admin", "admin")
pr = user("prova-lettore", "reader")

print("accesso")
a = App()
s, j = a.call("info");                                   check("info senza accesso", s == 200 and j["app"] == "rssintel")
s, j = a.call("start");                                  check("senza gettone 401", s == 401 and j["code"] == "auth", j)
s, j = a.call("login", post={"username": "prova-admin", "password": "sbagliata"})
check("password sbagliata 401", s == 401 and j["code"] == "credentials", j)
s, j = a.call("login", post={"username": "nessuno", "password": "x"}); check("utente inesistente uguale", s == 401 and j["code"] == "credentials")
s, _, d = a.call("login", raw=True, headers={"Content-Type": "application/json"}, post=None)
check("login in GET 405", s == 405)
s, h, d = http_("POST", "api.php?a=login", json.dumps({"username": "prova-admin", "password": pw}), {"Content-Type": "application/json"})
check("POST senza intestazione 403", s == 403)
s, h, d = a.call("login", raw=True, post={"username": "prova-admin", "password": pw, "device": "Prova"})
j = json.loads(d); a.token = j["token"]
check("login riuscito", s == 200 and j["user"]["role"] == "admin")
check("nessun cookie di sessione", h.get("Set-Cookie") is None)
check("nel DB solo l'impronta", not sql("SELECT 1 FROM app_tokens WHERE token_hash = ?", a.token) and len(a.token) == 43)
r = App(); r.token = r.post("login", username="prova-lettore", password=pr, device="Lettore")["token"]
x = App(); x.token = "A" * 43;                            check("gettone inventato 401", x.call("start")[0] == 401)
x.token = "' OR 1=1 --";                                 check("gettone ostile 401", x.call("start")[0] == 401)
st = a.get("start");                                     check("avvio", st["user"]["admin"] and len(st["feeds"]) > 5 and st["today"])

print("parita' con il portale")
w = Web("prova-admin", pw)
days = [d for (d,) in sql("SELECT DISTINCT date(published_at) FROM items WHERE published_at IS NOT NULL ORDER BY 1 DESC LIMIT 6")][1:]
for d in days[:4]:
    b = a.get("bulletin", day=d); p = w.page("bollettino.php?day=" + d)
    check(f"bollettino {d}", [i["id"] for s_ in b["sections"] for i in s_["items"]] == ids(p), len(ids(p)))
    check(f"totale {d}", f'{b["n"]:,}'.replace(",", ".") + f' articoli da {b["sources"]} fonti' in p)
    check(f"salute {d}", all(html.escape(q["name"], quote=True).replace("&#x27;", "&#039;") in p for q in b["problems"]))
for q in ({"mode": "day"}, {"mode": "week"}, {"mode": "month"}, {"mode": "month", "cat": "analisi"}, {"mode": "week", "cat": "__none"}, {"mode": "month", "page": 3}):
    j = a.get("browse", day=days[0], **q)
    p = w.page("browse.php?" + urlencode({"day": days[0], "date": q["mode"], "cat": q.get("cat", ""), "page": q.get("page", 1)}))
    check(f"lettura {q}", [i["id"] for i in j["items"]] == ids(p) and f'<b>{j["total"]} articoli</b>' in p)
for q in ("iran", "nato AND baltic", '"black sea"', "title:ukraine", "drone OR missile", "zzzznessuno"):
    j = a.get("search", q=q); p = w.page("search.php?" + urlencode({"q": q, "limit": 200}))
    want = ids(p)[:30]; got = [i["id"] for i in j["items"]]
    when = dict(sql("SELECT id, COALESCE(published_at, fetched_at) FROM items"))
    check(f"ricerca {q!r}", f'<b>{j["total"]} risultati</b>' in p and [when[i] for i in got] == [when[i] for i in want], (j["total"], got[:3], want[:3]))
j = a.get("search", q="iran", page=2);                    check("ricerca, pagina 2", not set(i["id"] for i in j["items"]) & set(i["id"] for i in a.get("search", q="iran")["items"]))
for q in ("l'Iran", "Al-Aqsa", 'virgolette " aperte', "(", "NEAR(", "a:b:c", "*"):
    s, j = a.call("search", q=q);                         check(f"ripiego {q!r}", (s == 200 and j["ok"]) or j["code"] == "query", j)
j = a.get("search", q="iran", sort="rank", days=30);      check("per pertinenza e periodo", j["total"] > 0 and j["items"][0]["snippet"].count("\x02") > 0)
it = a.get("search", q="iran")["items"][0]["id"]
j = a.get("item", id=it)["item"]; p = w.page(f"item.php?id={it}")
check("testo uguale", html.escape(j["text"], quote=True).replace("&#x27;", "&#039;") in p)
check("parole chiave uguali", all(f"search.php?q={quote(k)}" in p for k in j["keywords"]) and len(j["keywords"]) > 0)
check("articolo inesistente 404", a.call("item", id=999999999)[0] == 404)

print("allerte e novita'")
e = a.get("estimate", q="iran");                          check("stima", e["recent"] > 0 and e["mode"] in ("instant", "digest"))
sid = a.post("search_save", name="Iran", q="iran", watch=True, mode="instant")["id"]
s, j = a.call("search_save", post={"name": "Iran", "q": "iraq"}); check("nome occupato 409", s == 409 and j["code"] == "exists")
check("stesso nome, stessa ricerca", a.post("search_save", name="Iran", q="iran")["id"] == sid)
s2 = a.post("search_save", name="L'Iran", q="l'Iran", watch=True)["id"]
check("salvata la forma valida", sql("SELECT q FROM saved_searches WHERE id = ?", s2)[0][0] == '"l\'Iran"')
sql("UPDATE saved_searches SET last_checked_at = datetime('now', '-3 days')")
subprocess.run([sys.executable, "-I", os.path.join(A.fetcher, "rssintel_watch.py")], env={**os.environ, "RSSINTEL_DB": A.db}, check=True, capture_output=True)
n = a.get("news"); u = n["unseen"];                       check("segnalazioni trovate", u > 0)
check("contatore uguale al portale", f"<b>{u} nuove segnalazioni</b>" in w.page("novita.php"))
pu = a.get("pulse", after=0);                             check("controllo periodico", pu["unseen"] == u and pu["hits"] and pu["last_hit"] >= pu["hits"][0]["hit"])
check("solo le nuove dopo l'ultima", a.get("pulse", after=pu["last_hit"])["hits"] == [])
mirate = [x["category"] not in (None, "generalista") for x in pu["top"]]
check("articoli per il widget", len(pu["top"]) == 5 and mirate == sorted(mirate, reverse=True)
      and all(x["at"] <= time.time() + 5 for x in pu["top"]))
hit = n["watches"][0]["items"][0]["hit"]
check("una vista", a.post("seen", hits=[hit])["unseen"] == u - 1)
check("rimessa fra le nuove", a.post("seen", hits=[hit], seen=False)["unseen"] == u)
check("le mie, non di altri", r.post("seen", hits=[hit])["n"] == 0 and r.post("seen", all=True)["n"] == 0 and a.get("news")["unseen"] == u)
check("ricerca di altri 404", r.call("search_delete", post={"id": sid})[0] == 404 and r.call("watch", post={"id": sid, "on": False})[0] == 404)
a.post("watch_prefs", id=sid, mode="novita", pause_days=3, expire_days=7)
q = next(z for z in a.get("searches")["searches"] if z["id"] == sid); check("preferenze", q["mode"] == "novita" and q["paused"] and q["expires"])
a.post("watch_prefs", id=sid, pause_days=0, expire_days=0)
q = next(z for z in a.get("searches")["searches"] if z["id"] == sid); check("preferenze tolte", q["paused"] is None and q["expires"] is None and q["mode"] == "novita")
a.post("seen", search_id=sid);                            check("viste per ricerca", next(z for z in a.get("news", all=1)["watches"] if z["id"] == sid)["unseen"] == 0)
a.post("watch", id=sid, on=False);                        check("allerta spenta", not next(z for z in a.get("searches")["searches"] if z["id"] == sid)["watch"])
a.post("search_delete", id=sid);                          check("eliminata con le segnalazioni", not sql("SELECT 1 FROM watch_hits WHERE search_id = ?", sid))

print("preferiti, note, catture")
a.post("favorite", id=it, on=True); a.post("favorite", id=it, on=True, note="da rivedere")
check("preferito con nota", a.get("favorites")["items"][0]["note"] == "da rivedere" and "da rivedere" in w.page("favorites.php"))
a.post("favorite", id=it, on=True);                       check("la nota resta", a.get("item", id=it)["item"]["favorite_note"] == "da rivedere")
check("preferiti separati", r.get("favorites")["items"] == [])
other = a.get("search", q="iran")["items"][1]["id"]
nid = a.post("note_add", item_id=it, note="Prima <b>nota</b>", quote="citazione", tags="Iran, Golfo Persico!, iran")["id"]
a.post("note_add", item_id=other, note="Seconda", tags="iran")
j = a.get("item", id=it)["item"];                         check("tag normalizzati", sorted(j["notes"][0]["tags"]) == ["golfo persico", "iran"], j["notes"][0]["tags"])
check("correlati per tag", [z["id"] for z in j["related"]] == [other])
check("nota visibile sul portale", "Prima &lt;b&gt;nota" in w.page(f"item.php?id={it}"))
a.post("note_edit", id=nid, note="Corretta");             check("nota modificata", a.get("notes", tag="golfo persico")["notes"][0]["note"] == "Corretta")
check("nota vuota rifiutata", a.call("note_add", post={"item_id": it, "note": " "})[0] == 400)
check("nota troppo lunga", a.call("note_add", post={"item_id": it, "note": "x" * 20001})[0] == 413)
for act, body in (("note_add", {"item_id": it, "note": "x"}), ("note_delete", {"id": nid}), ("capture_add", {"id": it}), ("feed_add", {"url": "https://example.org/f"}), ("feed_toggle", {"id": 1, "on": False})):
    check(f"lettore, {act} 403", r.call(act, post=body)[0] == 403)
check("lettore, fonti 403", r.call("feeds")[0] == 403)
a.post("note_delete", id=nid);                            check("nota eliminata", a.get("item", id=it)["item"]["notes"] == [])
c = a.post("capture_add", id=it)["captures"][0];          check("cattura in coda", c["status"] == "pending")
check("una alla volta", a.call("capture_add", post={"id": it})[0] == 409)
check("file-segnale", os.path.exists(os.path.join(os.path.dirname(A.db), "captures/.richiesta")))
cap = os.path.join(os.path.dirname(A.db), "captures")
os.makedirs(f"{cap}/{it}", exist_ok=True)
open(f"{cap}/{it}/{c['id']}.jpg", "wb").write(b"\xff\xd8intera"); open(f"{cap}/{it}/{c['id']}_thumb.jpg", "wb").write(b"\xff\xd8mini")
sql("UPDATE captures SET status='done', finished_at=datetime('now'), png_path=?, width=1, height=1, bytes=8 WHERE id=?", f"{it}/{c['id']}.jpg", c["id"])
check("immagine e miniatura", a.call("image", raw=True, id=c["id"])[2] == b"\xff\xd8intera" and a.call("image", raw=True, id=c["id"], thumb=1)[2] == b"\xff\xd8mini")
check("immagine senza accesso 401", App().call("image", raw=True, id=c["id"])[0] == 401)
sql("UPDATE captures SET png_path='../rssintel.db' WHERE id=?", c["id"]); check("percorso fuori cartella 404", a.call("image", raw=True, id=c["id"])[0] == 404)
sql("UPDATE captures SET png_path=? WHERE id=?", f"{it}/{c['id']}.jpg", c["id"])
a.post("capture_delete", id=c["id"]);                     check("cattura e file eliminati", not os.listdir(f"{cap}/{it}"))

print("fonti e statistiche")
f = a.get("feeds")["feeds"];                              check("fonti", len(f) == len(st["feeds"]))
fid = a.post("feed_add", url="https://example.org/feed.xml")["id"]
check("fonte doppia 409", a.call("feed_add", post={"url": "https://example.org/feed.xml"})[0] == 409)
check("schema rifiutato", a.call("feed_add", post={"url": "javascript:alert(1)"})[0] == 400)
a.post("feed_classify", id=fid, category="analisi", rel="b", note="prova"); a.post("feed_toggle", id=fid, on=False)
q = next(z for z in a.get("feeds")["feeds"] if z["id"] == fid); check("classificata e spenta", (q["category"], q["rel"], q["note"], q["enabled"]) == ("analisi", "B", "prova", False))
sql("DELETE FROM feeds WHERE id = ?", fid)
j = a.get("stats");                                       check("statistiche", j["items"] == sql("SELECT COUNT(*) FROM items")[0][0] and len(j["by_day"]) == 30)
oggi = time.strftime("%Y-%m"); mesi = [x["m"] for x in j["by_month"]]
y, m = map(int, oggi.split("-")); attesi = [f"{(y * 12 + m - 1 - k) // 12}-{(y * 12 + m - 1 - k) % 12 + 1:02d}" for k in range(11, -1, -1)]
check("statistiche: dodici mesi di calendario", mesi == attesi and j["by_day"][-1]["d"] == time.strftime("%Y-%m-%d"), str(mesi))

print("log, revoche")
n0 = sql("SELECT COUNT(*) FROM access_log")[0][0]
a.get("pulse"); a.get("item", id=it, auto=1); a.call("image", raw=True, id=1)
check("richieste automatiche fuori dal log", sql("SELECT COUNT(*) FROM access_log")[0][0] == n0)
a.get("search", q="iran");                                check("la ricerca resta nel log", sql("SELECT username, path FROM access_log ORDER BY id DESC LIMIT 1")[0] == ("prova-admin", "api.php"))
b2 = App(); b2.token = b2.post("login", username="prova-admin", password=pw, device="Secondo")["token"]
dv = a.get("devices")["devices"];                         check("due dispositivi", len(dv) == 2 and sum(z["this"] for z in dv) == 1)
check("dispositivi nel Profilo", "Secondo" in w.page("profile.php"))
check("revoca di altri 404", r.call("device_revoke", post={"id": dv[0]["id"]})[0] == 404)
a.post("device_revoke", id=next(z["id"] for z in dv if not z["this"])); check("revocato dall'app", b2.call("start")[0] == 401)
b2.token = b2.post("login", username="prova-admin", password=pw, device="Terzo")["token"]
p = w.page("profile.php"); tid = re.search(r'Terzo.*?name="token_id" value="(\d+)"', p, re.S).group(1)
w.req("POST", "profile.php", {"csrf": w.csrf(p.encode()), "action": "app_unlink", "token_id": tid}); check("revocato dal Profilo", b2.call("start")[0] == 401)
sql("UPDATE app_tokens SET last_seen_at = datetime('now', '-2 days'), expires_at = datetime('now', '+5 days') WHERE revoked_at IS NULL")
a.get("start");                                           check("uso prolunga la scadenza", sql("SELECT expires_at > datetime('now', '+80 days') FROM app_tokens WHERE revoked_at IS NULL AND device = 'Prova'")[0][0] == 1)
sql("UPDATE app_tokens SET expires_at = datetime('now', '-1 minute') WHERE device = 'Lettore'"); check("scaduto 401", r.call("start")[0] == 401)
r.token = r.post("login", username="prova-lettore", password=pr, device="Lettore")["token"]
sql("UPDATE users SET disabled = 1 WHERE username = 'prova-lettore'"); check("utente disattivato 401", r.call("start")[0] == 401)
np = secrets.token_urlsafe(12)
w.req("POST", "profile.php", {"csrf": w.csrf(p.encode()), "current": pw, "new": np, "new2": np}); check("password cambiata, app fuori", a.call("start")[0] == 401)
a.token = a.post("login", username="prova-admin", password=np, device="Prova")["token"]
t = a.token; a.token = None;                              check("gettone nell'altra intestazione", a.call("start", headers={"X-RSSIntel-Token": t})[0] == 200 and a.call("start")[0] == 401); a.token = t
z = a.call("feeds", raw=True, headers={"Accept-Encoding": "gzip"}); n = a.call("feeds", raw=True)
check("risposta compressa", z[1]["Content-Encoding"] == "gzip" and n[1]["Content-Encoding"] is None and gzip.decompress(z[2]) == n[2] and len(z[2]) < len(n[2]) / 2, f"{len(z[2])} contro {len(n[2])}")
a.post("logout");                                         check("uscita", a.call("start")[0] == 401)
uid = sql("SELECT id FROM users WHERE username = 'prova-lettore'")[0][0]; c0 = sql("SELECT COUNT(*) FROM app_tokens WHERE user_id = ?", uid)[0][0]
sql("DELETE FROM users WHERE id = ?", uid);               check("utente eliminato, gettoni via", c0 > 0 and not sql("SELECT 1 FROM app_tokens WHERE user_id = ?", uid))
for _ in range(10):
    a.call("login", post={"username": "prova-admin", "password": "no"})
s, j = a.call("login", post={"username": "prova-admin", "password": np}); check("troppi tentativi 429", s == 429 and j["code"] == "locked")
sql("DELETE FROM login_attempts")

print(f"\n{good} prove riuscite, {bad} fallite")
sys.exit(1 if bad else 0)
