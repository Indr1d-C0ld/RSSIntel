package io.github.indr1dc0ld.rssintel

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/* ------------------------------------------------------------------ JSON */

fun JSONObject.str(k: String, d: String = ""): String = if (has(k) && !isNull(k)) optString(k, d) else d
fun JSONObject.strN(k: String): String? = if (has(k) && !isNull(k)) optString(k) else null
fun JSONObject.int(k: String, d: Int = 0): Int = if (has(k) && !isNull(k)) optInt(k, d) else d
fun JSONObject.intN(k: String): Int? = if (has(k) && !isNull(k)) optInt(k) else null
fun JSONObject.long(k: String, d: Long = 0): Long = if (has(k) && !isNull(k)) optLong(k, d) else d
fun JSONObject.longN(k: String): Long? = if (has(k) && !isNull(k)) optLong(k) else null
fun JSONObject.bool(k: String): Boolean = optBoolean(k, false)
fun JSONObject.obj(k: String): JSONObject = optJSONObject(k) ?: JSONObject()
fun JSONObject.arr(k: String): JSONArray = optJSONArray(k) ?: JSONArray()
fun JSONArray.oggetti(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONArray.stringhe(): List<String> = (0 until length()).map { optString(it) }

/* ------------------------------------------------------------------ formati */

private val IT = Locale.ITALY
private fun fmt(p: String) = DateTimeFormatter.ofPattern(p, IT)

fun adesso(): Long = System.currentTimeMillis() / 1000
private fun locale(ts: Long) = Instant.ofEpochSecond(ts).atZone(ZoneId.systemDefault())

/** «14:40» oggi, «ieri 14:40», «21 dic 14:40», «21/12/2025»: la data serve solo quando non e' oggi. */
fun quando(ts: Long, oggi: LocalDate = LocalDate.now()): String {
    if (ts <= 0) return "—"
    val t = locale(ts); val g = t.toLocalDate()
    return when {
        g == oggi -> t.format(fmt("HH:mm"))
        g == oggi.minusDays(1) -> "ieri " + t.format(fmt("HH:mm"))
        g.year == oggi.year -> t.format(fmt("d MMM HH:mm"))
        else -> t.format(fmt("d/MM/yyyy"))
    }
}

fun dataOra(ts: Long): String = if (ts <= 0) "n/d" else locale(ts).format(fmt("dd/MM/yyyy HH:mm"))
fun soloData(ts: Long): String = if (ts <= 0) "n/d" else locale(ts).format(fmt("dd/MM/yyyy"))
fun giorno(iso: String): LocalDate = try { LocalDate.parse(iso) } catch (_: Exception) { LocalDate.now() }
fun giornoLungo(iso: String): String = giorno(iso).format(fmt("EEEE d MMMM yyyy"))
fun giornoBreve(iso: String): String = giorno(iso).format(fmt("dd/MM/yyyy"))
fun meseBreve(am: String): String = giorno("$am-01").format(fmt("MMM yy"))
fun numero(n: Number): String = NumberFormat.getIntegerInstance(IT).format(n)
fun decimale(d: Double): String = "%.1f".format(IT, d)
fun mega(b: Long): String = "%.1f MB".format(IT, b / 1048576.0)

/** «1 articolo», «12 articoli». */
fun quanti(n: Int, uno: String, tanti: String): String = if (n == 1) "1 $uno" else "${numero(n)} $tanti"

/** Il dominio di un indirizzo, senza «www.». */
fun dominio(url: String): String = try { (URI(url).host ?: "").lowercase().removePrefix("www.") } catch (_: Exception) { "" }

/* ------------------------------------------------------------------ indirizzo del server */

/**
 * Dall'indirizzo scritto dall'utente alla cartella del portale: aggiunge https://, toglie la
 * pagina («…/rssintel/login.php») e la barra finale. Null se non e' un indirizzo.
 */
fun normalizzaServer(s: String): String? {
    var u = s.trim()
    if (u.isEmpty()) return null
    if (!u.contains("://")) u = "https://$u"
    u = u.substringBefore('#').substringBefore('?').trimEnd('/')
    if (u.substringAfterLast('/').endsWith(".php")) u = u.substringBeforeLast('/').trimEnd('/')
    val uri = try { URI(u) } catch (_: Exception) { return null }
    if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty() || uri.userInfo != null) return null
    return u
}

/* ------------------------------------------------------------------ testo dell'articolo */

/** Il testo estratto, un paragrafo per riga: via le righe vuote e gli spazi doppi. */
fun paragrafi(testo: String): List<String> =
    testo.split('\n').map { it.trim().replace(Regex("[ \\t\\u00a0]+"), " ") }.filter { it.isNotEmpty() }

/** Le parole di una ricerca da evidenziare nel testo: senza operatori, colonne, virgolette e asterischi. */
fun paroleDaEvidenziare(q: String): List<String> {
    val out = LinkedHashSet<String>()
    var resto = q
    Regex("\"([^\"]+)\"").findAll(q).forEach { m -> out += m.groupValues[1].trim(); resto = resto.replace(m.value, " ") }
    resto.split(Regex("[\\s()]+")).forEach { t ->
        if (t in setOf("AND", "OR", "NOT") || t.startsWith("NEAR")) return@forEach
        val p = t.substringAfter(':').trim('*', '"', '^', '-', '+', ',')
        if (p.length >= 3) out += p
    }
    return out.filter { it.length >= 2 }
}

/** Gli intervalli da evidenziare in [testo]; una parola vale dall'inizio di parola, come nell'indice. */
fun evidenze(testo: String, parole: List<String>): List<IntRange> {
    if (parole.isEmpty()) return emptyList()
    val re = Regex("(?<![\\p{L}\\p{N}])(" + parole.joinToString("|") { Regex.escape(it) } + ")", RegexOption.IGNORE_CASE)
    return re.findAll(testo).map { it.range }.toList()
}

/** «1.0.10» e' piu' nuova di «1.0.9»? */
fun versioneMaggiore(a: String, b: String): Boolean {
    val x = a.split('.').map { it.toIntOrNull() ?: 0 }; val y = b.split('.').map { it.toIntOrNull() ?: 0 }
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/* ------------------------------------------------------------------ preferenze */

object Preferenze {
    private fun p(ctx: Context) = ctx.getSharedPreferences("preferenze", Context.MODE_PRIVATE)

    /** Chiave di un tema, oppure "sito": quello scelto dall'amministratore sul portale. */
    var tema by mutableStateOf("sito")
    /** Tema da usare quando il telefono e' in modalita' scura; "" = sempre lo stesso. */
    var temaNotte by mutableStateOf("redacted")
    var temaSito by mutableStateOf("dossier-vintage")

    var carattere by mutableStateOf("macchina")      // macchina | grazie | lineare
    var corpo by mutableFloatStateOf(16f)            // sp del testo degli articoli
    var segnaAprendo by mutableStateOf(true)
    var letti by mutableStateOf<Set<Int>>(emptySet())
    var cercati by mutableStateOf<List<String>>(emptyList())

    fun carica(ctx: Context) {
        val pr = p(ctx)
        tema = pr.getString("tema", null) ?: "sito"
        temaNotte = pr.getString("tema_notte", null) ?: "redacted"
        temaSito = pr.getString("tema_sito", null) ?: "dossier-vintage"
        carattere = pr.getString("carattere", null) ?: "macchina"
        corpo = pr.getFloat("corpo", 16f)
        segnaAprendo = pr.getBoolean("segna_aprendo", true)
        letti = pr.getString("letti", "")!!.split(',').mapNotNull { it.toIntOrNull() }.toCollection(LinkedHashSet())
        cercati = pr.getString("cercati", "")!!.split('\n').filter { it.isNotBlank() }
    }

    fun tema(ctx: Context, t: String) { tema = t; p(ctx).edit().putString("tema", t).apply() }
    fun temaNotte(ctx: Context, t: String) { temaNotte = t; p(ctx).edit().putString("tema_notte", t).apply() }
    fun temaSito(ctx: Context, t: String) { if (t != temaSito) { temaSito = t; p(ctx).edit().putString("tema_sito", t).apply() } }
    fun carattere(ctx: Context, c: String) { carattere = c; p(ctx).edit().putString("carattere", c).apply() }
    fun corpo(ctx: Context, c: Float) { corpo = c.coerceIn(12f, 26f); p(ctx).edit().putFloat("corpo", corpo).apply() }
    fun segnaAprendo(ctx: Context, si: Boolean) { segnaAprendo = si; p(ctx).edit().putBoolean("segna_aprendo", si).apply() }

    /** Gli articoli aperti su questo telefono: gli ultimi 3.000, solo per mostrarli attenuati. */
    fun letto(ctx: Context, id: Int, si: Boolean = true) {
        if ((id in letti) == si) return
        val n = LinkedHashSet(letti)
        if (si) n += id else n -= id
        letti = if (n.size > 3000) n.drop(n.size - 3000).toCollection(LinkedHashSet()) else n
        p(ctx).edit().putString("letti", letti.joinToString(",")).apply()
    }

    fun cercato(ctx: Context, q: String) {
        cercati = (listOf(q) + cercati.filter { !it.equals(q, ignoreCase = true) }).take(12)
        p(ctx).edit().putString("cercati", cercati.joinToString("\n")).apply()
    }
    fun dimenticaCercato(ctx: Context, q: String) {
        cercati = cercati - q
        p(ctx).edit().putString("cercati", cercati.joinToString("\n")).apply()
    }

    fun server(ctx: Context): String = p(ctx).getString("server", null) ?: normalizzaServer(BuildConfig.SERVER) ?: ""
    fun server(ctx: Context, s: String) { p(ctx).edit().putString("server", s).apply() }
    fun utente(ctx: Context): String = p(ctx).getString("utente", "")!!
    fun utente(ctx: Context, s: String) { p(ctx).edit().putString("utente", s).apply() }

    /** Interruttori: notifica_allerte, notifica_fonti, fuori_rete. */
    fun si(ctx: Context, nome: String, predefinito: Boolean): Boolean = p(ctx).getBoolean(nome, predefinito)
    fun si(ctx: Context, nome: String, v: Boolean, @Suppress("UNUSED_PARAMETER") scrivi: Unit) { p(ctx).edit().putBoolean(nome, v).apply() }
    fun minuti(ctx: Context): Int = p(ctx).getInt("minuti", 30)
    fun minuti(ctx: Context, m: Int) { p(ctx).edit().putInt("minuti", m).apply() }

    /** All'uscita: via tutto cio' che racconta che cosa si legge e si cerca. Restano aspetto e server. */
    fun dimentica(ctx: Context) {
        letti = emptySet(); cercati = emptyList()
        p(ctx).edit().remove("letti").remove("cercati").apply()
    }
}
