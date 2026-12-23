package io.github.indr1dc0ld.rssintel

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate

class RssintelApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Preferenze.carica(this)
    }
}

/** Lo stato di qualcosa che arriva dal server. */
sealed interface Carico<out T> {
    data object Attesa : Carico<Nothing>
    data class Guasto(val messaggio: String, val codice: String) : Carico<Nothing>
    /** [salvata]: ora della copia, quando il server non risponde. */
    data class Pronto<T>(val v: T, val salvata: Long? = null) : Carico<T>
}
fun <T> Carico<T>.dati(): T? = (this as? Carico.Pronto)?.v
fun Carico<*>.salvata(): Long? = (this as? Carico.Pronto)?.salvata

enum class Scheda(val nome: String) { OGGI("Oggi"), CERCA("Cerca"), NOVITA("Novità"), PREFERITI("Preferiti"), ALTRO("Altro") }

/** Le schermate che si aprono sopra una scheda; [chiave] distingue lo stato salvato di ognuna. */
sealed class Schermata(val chiave: String) {
    data class Cronologia(val giorno: String, val fonte: Int? = null, val categoria: String? = null, val modo: String = "day") : Schermata("cronologia-$giorno-$fonte-$categoria-$modo")
    /** Un articolo, con l'elenco da cui viene: si sfoglia di lato. */
    class Articolo(val elenco: List<io.github.indr1dc0ld.rssintel.Articolo>, val indice: Int) : Schermata("articolo-${elenco[indice].id}-${elenco.size}")
    data class VistaCattura(val cattura: Cattura, val titolo: String) : Schermata("cattura-${cattura.id}")
    data object Allerte : Schermata("allerte")
    data class Annotazioni(val tag: String = "") : Schermata("annotazioni-$tag")
    data object Numeri : Schermata("numeri")
    data object Fonti : Schermata("fonti")
    data object Impostazioni : Schermata("impostazioni")
}

class Avviso(val testo: String, val azione: String? = null, val esegui: (() -> Unit)? = null)

/** Un elenco a pagine (lettura cronologica, ricerca): si allunga scorrendo. */
class Elenco(private val vm: Rssintel, val azione: String, val param: Map<String, String>) {
    val voci = mutableStateListOf<Articolo>()
    var totale by mutableIntStateOf(-1); private set
    var pagine by mutableIntStateOf(1); private set
    var pagina by mutableIntStateOf(0); private set
    var carica by mutableStateOf(false); private set
    var guasto by mutableStateOf<Carico.Guasto?>(null); private set
    var salvata by mutableStateOf<Long?>(null); private set
    var effettiva by mutableStateOf(""); private set
    var dal by mutableStateOf(""); private set
    var al by mutableStateOf(""); private set
    private var lavoro: Job? = null
    val altre get() = pagina < pagine

    fun avanti() {
        if (carica || !altre) return
        carica = true; guasto = null
        lavoro = vm.viewModelScope.launch {
            try {
                val r = vm.api.leggi(azione, param + ("page" to (pagina + 1).toString()), copia = true)
                val visti = voci.mapTo(HashSet()) { it.id }   // fra una pagina e l'altra puo' essere passata una raccolta
                voci += Articolo.elenco(r.j).filter { it.id !in visti }
                totale = r.j.int("total"); pagine = r.j.int("pages"); pagina++
                salvata = r.salvata; effettiva = r.j.str("effective"); dal = r.j.str("from"); al = r.j.str("to")
            } catch (e: ApiErrore) { guasto = Carico.Guasto(e.message!!, e.codice) }
            carica = false
        }
    }

    fun daCapo() { lavoro?.cancel(); carica = false; voci.clear(); pagina = 0; pagine = 1; totale = -1; avanti() }
}

/** I filtri della ricerca. */
data class Filtri(val fonte: Int? = null, val categoria: String? = null, val giorni: Int = 0, val pertinenza: Boolean = false) {
    val attivi get() = fonte != null || categoria != null || giorni > 0
}

class Rssintel(app: Application, private val salvato: SavedStateHandle) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    val api = Api(app)

    var collegato by mutableStateOf(api.collegato); private set
    var sessione by mutableStateOf<Sessione?>(null); private set
    var nuove by mutableIntStateOf(0); private set
    val avvisi = Channel<Avviso>(Channel.BUFFERED)

    fun avviso(testo: String, azione: String? = null, esegui: (() -> Unit)? = null) { avvisi.trySend(Avviso(testo, azione, esegui)) }

    /* ---------- navigazione ---------- */

    var scheda by mutableStateOf(salvato.get<String>("scheda")?.let { n -> Scheda.entries.firstOrNull { it.name == n } } ?: Scheda.OGGI); private set
    val pila = mutableStateListOf<Schermata>()
    /** Aumenta quando si tocca la scheda gia' aperta: l'elenco torna in cima. */
    var inCima by mutableIntStateOf(0); private set

    fun vai(s: Scheda) {
        if (s == scheda && pila.isEmpty()) inCima++
        scheda = s; salvato["scheda"] = s.name
        pila.clear()
    }
    fun apri(s: Schermata) { if (pila.lastOrNull()?.chiave != s.chiave) pila += s }
    fun indietro(): Boolean = when {
        pila.isNotEmpty() -> { pila.removeAt(pila.lastIndex); true }
        scheda != Scheda.OGGI -> { vai(Scheda.OGGI); true }
        else -> false
    }
    fun apriArticolo(a: Articolo, elenco: List<Articolo> = listOf(a)) {
        val i = elenco.indexOfFirst { it.id == a.id && it.hit == a.hit }
        val s = if (i < 0) Schermata.Articolo(listOf(a), 0) else Schermata.Articolo(elenco.toList(), i)
        // sui pannelli larghi l'articolo sta accanto all'elenco: il nuovo prende il posto del vecchio
        if (pila.lastOrNull() is Schermata.Articolo && elenco.size > 1) pila[pila.lastIndex] = s else pila += s
    }

    fun intento(i: Intent) {
        val testo = when (i.action) {
            Intent.ACTION_PROCESS_TEXT -> i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.trim()?.replace(Regex("\\s+"), " ")?.take(200)
        when {
            !testo.isNullOrEmpty() -> cerca(testo)
            i.getIntExtra("articolo", 0) > 0 -> {
                val a = Articolo(i.getIntExtra("articolo", 0), i.getStringExtra("titolo") ?: "", "", 0, 0, "", null, null, hit = i.getIntExtra("hit", 0))
                pila.clear(); apriArticolo(a)
            }
            else -> when (i.getStringExtra("vai")) {
                "cerca" -> { vai(Scheda.CERCA); fuocoRicerca = true }
                "novita" -> { vai(Scheda.NOVITA); caricaNovita() }
                "fonti" -> { vai(Scheda.ALTRO); if (sessione?.admin != false) apri(Schermata.Fonti) }
                "impostazioni" -> { vai(Scheda.ALTRO); apri(Schermata.Impostazioni) }
            }
        }
    }

    /* ---------- letture ---------- */

    private val lavori = HashMap<String, Job>()

    /**
     * Legge [a] in [stato]. Con [copia] mostra subito cio' che c'e' sul telefono e intanto chiede al
     * server; se il server non risponde, la copia resta con la sua data.
     */
    private fun <T> carica(chiave: String, stato: MutableState<Carico<T>>, a: String, param: Map<String, String> = emptyMap(), copia: Boolean = true,
                           fine: (Carico<T>) -> Unit = {}, da: (JSONObject) -> T): Job {
        lavori[chiave]?.cancel()
        return viewModelScope.launch {
            var daCopia: Long? = null
            if (copia && stato.value !is Carico.Pronto) {
                api.copia(a, param)?.let { r -> runCatching { da(r.j) }.getOrNull()?.let { daCopia = r.salvata; stato.value = Carico.Pronto(it) } }
                    ?: run { stato.value = Carico.Attesa }
            }
            try {
                val r = api.leggi(a, param, copia)
                stato.value = Carico.Pronto(withContext(Dispatchers.Default) { da(r.j) }, r.salvata)
            } catch (e: ApiErrore) {
                val prima = stato.value
                if (prima is Carico.Pronto) { stato.value = prima.copy(salvata = daCopia ?: prima.salvata); if (e.codice != "auth") avviso(e.message!!) }
                else stato.value = Carico.Guasto(e.message!!, e.codice)
            }
            fine(stato.value)
        }.also { lavori[chiave] = it }
    }

    /** Una scrittura: l'esito passa a [poi], un errore diventa un avviso (o va a [errore]). */
    fun fai(a: String, dati: JSONObject, errore: ((ApiErrore) -> Unit)? = null, poi: (JSONObject) -> Unit = {}): Job = viewModelScope.launch {
        try { poi(api.scrivi(a, dati)) } catch (e: ApiErrore) { if (errore != null) errore(e) else avviso(e.message!!) }
    }

    private fun j(vararg c: Pair<String, Any?>) = JSONObject().apply { c.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    /* ---------- accesso e avvio ---------- */

    var accesso by mutableStateOf<String?>(null)   // null = fermo, "" = in corso, altro = errore

    fun accedi(server: String, utente: String, password: String) {
        val s = normalizzaServer(server)
        if (s == null) { accesso = "Indirizzo del server non valido."; return }
        accesso = ""
        viewModelScope.launch {
            try {
                api.accedi(s, utente.trim(), password)
                accesso = null; collegato = true
                avvia()
            } catch (e: ApiErrore) { accesso = e.message }
        }
    }

    fun avvia() {
        viewModelScope.launch {
            api.copia("start")?.let { if (sessione == null) sessione = Sessione.da(it.j) }
            try {
                val r = api.leggi("start", copia = true)
                sessione = Sessione.da(r.j)
                Preferenze.temaSito(ctx, r.j.str("theme", "dossier-vintage"))
                if (r.salvata == null) {
                    nuove = r.j.int("unseen")
                    // Servono anche fuori da «Novità»: un articolo aperto dal bollettino segna viste le sue segnalazioni.
                    if (nuove > 0) caricaNovita()
                }
            } catch (_: ApiErrore) { /* senza rete si legge la copia; «auth» passa da allUscita */ }
        }
        Sentinella.programma(ctx)
        caricaBollettino()
    }

    /** Al ritorno in primo piano: badge e bollettino di oggi, se e' passato qualche minuto. */
    private var ultimoGiro = System.currentTimeMillis()
    fun risveglio() {
        if (!collegato || System.currentTimeMillis() - ultimoGiro < 5 * 60_000) return
        ultimoGiro = System.currentTimeMillis()
        avvia()
        if (scheda == Scheda.NOVITA) caricaNovita()
    }

    fun esci(avvisa: String? = null) {
        viewModelScope.launch {
            if (avvisa == null) runCatching { api.scrivi("logout") }
            withContext(Dispatchers.IO) { Segreti.gettone(ctx, null); Archivio.svuota(ctx); File(ctx.cacheDir, "catture").deleteRecursively(); File(ctx.cacheDir, "condivise").deleteRecursively() }
            Preferenze.dimentica(ctx)
            Sentinella.ferma(ctx); Widget.spento(ctx)
            lavori.values.forEach { it.cancel() }
            sessione = null; nuove = 0; pila.clear(); scheda = Scheda.OGGI; salvato["scheda"] = scheda.name
            _bollettino.value = Carico.Attesa; giornoVisto = ""; risultati = null; cercata = ""; filtri = Filtri()
            _novita.value = Carico.Attesa; _salvate.value = Carico.Attesa; _preferiti.value = Carico.Attesa; _annotazioni.value = Carico.Attesa
            _numeri.value = Carico.Attesa; _fonti.value = Carico.Attesa; _dispositivi.value = Carico.Attesa; dettagli.clear(); cronologie.clear()
            accesso = avvisa; collegato = false
        }
    }

    /* ---------- bollettino ---------- */

    private val _bollettino = mutableStateOf<Carico<Bollettino>>(Carico.Attesa)
    val bollettino: Carico<Bollettino> by _bollettino
    /** "" = oggi (e domani, a mezzanotte passata, il giorno nuovo). */
    var giornoVisto by mutableStateOf(""); private set
    var aggiorna by mutableStateOf(false)

    fun caricaBollettino(giorno: String = giornoVisto) {
        val oggi = LocalDate.now().toString()
        val g = if (giorno >= oggi) "" else giorno
        if (g != giornoVisto) { giornoVisto = g; _bollettino.value = Carico.Attesa }
        carica("bollettino", _bollettino, "bulletin", mapOf("day" to g.ifEmpty { oggi }), fine = { aggiorna = false }) { Bollettino.da(it) }
    }
    fun spostaGiorno(d: Long) = caricaBollettino((if (giornoVisto.isEmpty()) LocalDate.now() else giorno(giornoVisto)).plusDays(d).toString())

    /** Avanzamento dello scarico per leggere fuori rete: fatti / totale. */
    var scarico by mutableStateOf<Pair<Int, Int>?>(null); private set

    fun scaricaBollettino() {
        val b = bollettino.dati() ?: return
        if (scarico != null) return
        viewModelScope.launch {
            val r = scaricaArticoli(api, b.sezioni.flatMap { it.articoli }) { f, t -> scarico = f to t }
            scarico = null
            withContext(Dispatchers.IO) { Archivio.sfoltisci(ctx) }
            avviso(if (r.second == 0) "Tutti gli articoli del bollettino sono sul telefono." else "${quanti(r.second, "articolo non scaricato", "articoli non scaricati")}: riprova più tardi.")
        }
    }

    /* ---------- lettura cronologica ---------- */

    private val cronologie = HashMap<String, Elenco>()
    fun cronologia(s: Schermata.Cronologia): Elenco = cronologie.getOrPut(s.chiave) {
        if (cronologie.size > 12) cronologie.clear()
        Elenco(this, "browse", mapOf("mode" to s.modo, "day" to s.giorno, "feed" to (s.fonte?.toString() ?: ""), "cat" to (s.categoria ?: ""))).also { it.avanti() }
    }
    /** Cambia giorno, periodo o filtro restando sulla stessa schermata. */
    fun sostituisci(s: Schermata) { if (pila.isNotEmpty()) pila[pila.lastIndex] = s }

    /* ---------- ricerca ---------- */

    var testoRicerca by mutableStateOf("")
    var fuocoRicerca by mutableStateOf(false)
    var filtri by mutableStateOf(Filtri()); private set
    var cercata by mutableStateOf(""); private set
    var risultati by mutableStateOf<Elenco?>(null); private set

    fun cerca(q: String, f: Filtri = Filtri()) { testoRicerca = q; filtri = f; vai(Scheda.CERCA); esegui() }
    fun filtra(f: Filtri) { filtri = f; if (cercata.isNotEmpty()) esegui() }
    fun esegui() {
        val q = testoRicerca.trim()
        if (q.isEmpty()) return
        cercata = q; Preferenze.cercato(ctx, q)
        risultati = Elenco(this, "search", mapOf("q" to q, "feed" to (filtri.fonte?.toString() ?: ""), "cat" to (filtri.categoria ?: ""),
            "days" to (if (filtri.giorni > 0) filtri.giorni.toString() else ""), "sort" to (if (filtri.pertinenza) "rank" else ""))).also { it.avanti() }
    }
    fun pulisciRicerca() { testoRicerca = ""; cercata = ""; risultati = null }

    suspend fun stima(q: String, fonte: Int?): JSONObject = api.leggi("estimate", mapOf("q" to q, "feed" to (fonte?.toString() ?: ""))).j

    fun salvaRicerca(nome: String, q: String, fonte: Int?, allerta: Boolean, modo: String, sovrascrivi: Boolean, esiste: () -> Unit, fatto: () -> Unit) =
        fai("search_save", j("name" to nome, "q" to q, "feed_id" to (fonte ?: 0), "watch" to allerta, "mode" to modo, "overwrite" to sovrascrivi),
            errore = { if (it.codice == "exists") esiste() else avviso(it.message!!) }) {
            fatto(); caricaSalvate(); caricaNovita()
            avviso(if (allerta) "Allerta «$nome» accesa: conta gli articoli raccolti da ora in poi." else "Ricerca «$nome» salvata.", "Apri") { apri(Schermata.Allerte) }
        }

    /* ---------- novita' ---------- */

    private val _novita = mutableStateOf<Carico<List<Allerta>>>(Carico.Attesa)
    val novita: Carico<List<Allerta>> by _novita
    var tutteLeNovita by mutableStateOf(false); private set

    fun caricaNovita(tutte: Boolean = tutteLeNovita) {
        tutteLeNovita = tutte
        carica("novita", _novita, "news", if (tutte) mapOf("all" to "1") else emptyMap(), fine = { c ->
            aggiorna = false
            if (c is Carico.Pronto && c.salvata == null) { nuove = c.v.sumOf { it.nuove }; if (nuove == 0) Sentinella.togliNotifiche(ctx) }
        }) { x -> x.arr("watches").oggetti().map { Allerta.da(it) } }
    }

    /** Cresce a ogni «Annulla»: la riga che torna non deve ricordarsi di essere gia' stata scorsa via. */
    var ripristini by mutableIntStateOf(0); private set

    /** Segna viste (o di nuovo nuove) alcune segnalazioni: prima sullo schermo, poi sul server. */
    fun segna(hits: Collection<Int>, viste: Boolean = true, conAnnulla: Boolean = false) {
        if (hits.isEmpty()) return
        val h = hits.toSet()
        if (!viste) ripristini++
        val c = _novita.value
        if (c is Carico.Pronto) _novita.value = c.copy(v = c.v.map { w ->
            val art = w.articoli.map { if (it.hit in h) it.copy(visto = viste) else it }
            w.copy(articoli = art, nuove = (w.nuove + (art.count { !it.visto } - w.articoli.count { !it.visto })).coerceAtLeast(0))
        })
        fai("seen", j("hits" to JSONArray(h.toList()), "seen" to viste), errore = { avviso(it.message!!); caricaNovita() }) {
            nuove = it.int("unseen")
            if (nuove == 0) Sentinella.togliNotifiche(ctx)
            if (conAnnulla) avviso(if (h.size == 1) "Segnalazione vista." else "${h.size} segnalazioni viste.", "Annulla") { segna(h, false) }
        }
    }

    fun segnaTutte(ricerca: Int? = null) {
        val vecchie = novita.dati().orEmpty().filter { ricerca == null || it.id == ricerca }.flatMap { w -> w.articoli.filter { !it.visto }.map { it.hit } }
        fai("seen", if (ricerca != null) j("search_id" to ricerca) else j("all" to true)) {
            nuove = it.int("unseen")
            if (nuove == 0) Sentinella.togliNotifiche(ctx)
            caricaNovita()
            avviso("${quanti(it.int("n"), "segnalazione vista", "segnalazioni viste")}.", if (vecchie.isEmpty()) null else "Annulla") { segna(vecchie, false); caricaNovita() }
        }
    }

    /* ---------- ricerche salvate e allerte ---------- */

    private val _salvate = mutableStateOf<Carico<List<Salvata>>>(Carico.Attesa)
    val salvate: Carico<List<Salvata>> by _salvate
    fun caricaSalvate() = carica("salvate", _salvate, "searches", fine = { aggiorna = false }) { x -> x.arr("searches").oggetti().map { Salvata.da(it) } }
    fun allerta(s: Salvata, accesa: Boolean) = fai("watch", j("id" to s.id, "on" to accesa)) { caricaSalvate(); caricaNovita() }
    fun preferenzeAllerta(s: Salvata, vararg c: Pair<String, Any?>) = fai("watch_prefs", j("id" to s.id, *c)) { caricaSalvate() }
    fun togliRicerca(s: Salvata) = fai("search_delete", j("id" to s.id)) { caricaSalvate(); caricaNovita(); avviso("Ricerca «${s.nome}» eliminata.") }

    /* ---------- articolo ---------- */

    private val dettagli = HashMap<Int, MutableState<Carico<Dettaglio>>>()

    fun dettaglio(id: Int): MutableState<Carico<Dettaglio>> = dettagli.getOrPut(id) { mutableStateOf(Carico.Attesa) }
    fun caricaArticolo(id: Int, forza: Boolean = false) {
        val s = dettaglio(id)
        if (!forza && s.value is Carico.Pronto && s.value.salvata() == null) return
        carica("articolo-$id", s, "item", mapOf("id" to id.toString())) { Dettaglio.da(it) }
    }

    /** L'articolo e' davvero sullo schermo: letto qui, visto fra le novita'. */
    fun aperto(a: Articolo) {
        Preferenze.letto(ctx, a.id)
        if (!Preferenze.segnaAprendo) return
        val h = novita.dati().orEmpty().flatMap { it.articoli }.filter { it.id == a.id && !it.visto }.map { it.hit }.toMutableSet()
        if (a.hit > 0 && !a.visto) h += a.hit
        segna(h)
    }

    private fun aggiornaDettaglio(id: Int, f: (Dettaglio) -> Dettaglio) {
        val s = dettagli[id] ?: return
        (s.value as? Carico.Pronto)?.let { s.value = it.copy(v = f(it.v)) }
    }

    fun preferito(a: Articolo, si: Boolean, nota: String? = null) {
        val dati = j("id" to a.id, "on" to si).apply { if (nota != null) put("note", nota) }
        val prima = dettagli[a.id]?.value?.dati()
        aggiornaDettaglio(a.id) { it.copy(preferito = si, notaPreferito = nota ?: it.notaPreferito) }
        fai("favorite", dati, errore = { e -> prima?.let { p -> aggiornaDettaglio(a.id) { p } }; avviso(e.message!!) }) {
            caricaPreferiti()
            if (!si) avviso("Tolto dai preferiti.", "Annulla") { preferito(a, true, prima?.notaPreferito ?: a.nota) }
            else if (nota == null) avviso("Aggiunto ai preferiti.")
        }
    }

    fun annota(articolo: Int, id: Int?, nota: String, citazione: String, tag: String, fatto: () -> Unit) =
        fai(if (id == null) "note_add" else "note_edit",
            if (id == null) j("item_id" to articolo, "note" to nota, "quote" to citazione, "tags" to tag) else j("id" to id, "note" to nota, "quote" to citazione)) {
            fatto(); caricaArticolo(articolo, forza = true); if (_annotazioni.value is Carico.Pronto) caricaAnnotazioni()
        }
    fun togliNota(n: Annotazione, articolo: Int) = fai("note_delete", j("id" to n.id)) {
        if (dettagli.containsKey(articolo)) caricaArticolo(articolo, forza = true)
        if (_annotazioni.value is Carico.Pronto) caricaAnnotazioni()
        avviso("Annotazione eliminata.")
    }

    fun cattura(articolo: Int) = fai("capture_add", j("id" to articolo)) { r ->
        aggiornaDettaglio(articolo) { it.copy(catture = Cattura.elenco(r)) }
        avviso("Cattura richiesta: la pagina viene fotografata sul server.")
        seguiCatture(articolo)
    }
    fun togliCattura(articolo: Int, c: Cattura) = fai("capture_delete", j("id" to c.id)) {
        aggiornaDettaglio(articolo) { d -> d.copy(catture = d.catture.filter { it.id != c.id }) }
        avviso("Cattura eliminata.")
    }
    /** Finche' una cattura e' in lavorazione si chiede a che punto e': ogni 5 secondi, per 3 minuti al massimo. */
    fun seguiCatture(articolo: Int) {
        val k = "catture-$articolo"
        if (lavori[k]?.isActive == true) return
        lavori[k] = viewModelScope.launch {
            repeat(36) {
                if (dettagli[articolo]?.value?.dati()?.catture?.any { it.inAttesa } != true) return@launch
                delay(5000)
                try { val r = api.leggi("capture_status", mapOf("item" to articolo.toString())); aggiornaDettaglio(articolo) { it.copy(catture = Cattura.elenco(r.j)) } }
                catch (_: ApiErrore) { }
            }
        }
    }

    /** Il file di una cattura, scaricato una volta e tenuto nella cache. */
    suspend fun fileCattura(id: Int, miniatura: Boolean): File {
        val f = File(ctx.cacheDir, "catture/$id${if (miniatura) "-m" else ""}")
        if (!f.exists()) api.scarica("image", mapOf("id" to id.toString(), "thumb" to if (miniatura) "1" else ""), f)
        return f
    }

    /* ---------- preferiti, annotazioni, numeri, fonti, dispositivi ---------- */

    private val _preferiti = mutableStateOf<Carico<List<Articolo>>>(Carico.Attesa)
    val preferiti: Carico<List<Articolo>> by _preferiti
    fun caricaPreferiti() = carica("preferiti", _preferiti, "favorites", fine = { aggiorna = false }) { Articolo.elenco(it) }

    class Annotazioni(val note: List<Annotazione>, val tag: List<Pair<String, Int>>)
    private val _annotazioni = mutableStateOf<Carico<Annotazioni>>(Carico.Attesa)
    val annotazioni: Carico<Annotazioni> by _annotazioni
    var tagNote by mutableStateOf(""); private set
    var testoNote by mutableStateOf(""); private set
    fun caricaAnnotazioni(tag: String = tagNote, testo: String = testoNote) {
        if (tag != tagNote || testo != testoNote) { tagNote = tag; testoNote = testo; _annotazioni.value = Carico.Attesa }
        carica("annotazioni", _annotazioni, "notes", mapOf("tag" to tag, "contains" to testo), fine = { aggiorna = false }) { x ->
            Annotazioni(x.arr("notes").oggetti().map { Annotazione.da(it) }, x.arr("tags").oggetti().map { it.str("name") to it.int("n") })
        }
    }

    private val _numeri = mutableStateOf<Carico<Numeri>>(Carico.Attesa)
    val numeri: Carico<Numeri> by _numeri
    fun caricaNumeri() = carica("numeri", _numeri, "stats", fine = { aggiorna = false }) { Numeri.da(it) }

    private val _fonti = mutableStateOf<Carico<List<FonteDettaglio>>>(Carico.Attesa)
    val fonti: Carico<List<FonteDettaglio>> by _fonti
    fun caricaFonti() = carica("fonti", _fonti, "feeds", fine = { aggiorna = false }) { x -> x.arr("feeds").oggetti().map { FonteDettaglio.da(it) } }
    fun fonteNuova(url: String, fatto: () -> Unit) = fai("feed_add", j("url" to url)) { fatto(); caricaFonti(); avviso("Fonte aggiunta: gli articoli arrivano alla prossima raccolta.") }
    fun fonteAccesa(f: FonteDettaglio, si: Boolean) = fai("feed_toggle", j("id" to f.id, "on" to si)) { caricaFonti() }
    fun classifica(f: FonteDettaglio, categoria: String, grado: String, nota: String, fatto: () -> Unit) =
        fai("feed_classify", j("id" to f.id, "category" to categoria, "rel" to grado, "note" to nota)) { fatto(); caricaFonti(); avvia() }

    private val _dispositivi = mutableStateOf<Carico<List<Dispositivo>>>(Carico.Attesa)
    val dispositivi: Carico<List<Dispositivo>> by _dispositivi
    fun caricaDispositivi() = carica("dispositivi", _dispositivi, "devices", copia = false) { x ->
        x.arr("devices").oggetti().map { Dispositivo(it.int("id"), it.str("device"), it.str("version"), it.long("created"), it.long("seen"), it.bool("this")) }
    }
    fun scollega(d: Dispositivo) = fai("device_revoke", j("id" to d.id)) { caricaDispositivi(); avviso("«${d.nome}» scollegato.") }

    /** L'aggiornamento dell'app dal proprio server: si scarica qui, lo installa Android (che controlla la firma). */
    var scaricaApk by mutableStateOf(false); private set
    fun aggiornamento(versione: String, installa: (File) -> Unit) {
        if (scaricaApk) return
        scaricaApk = true
        viewModelScope.launch {
            try {
                val f = File(ctx.cacheDir, "condivise/RSSIntel-Android-$versione.apk")
                api.scarica("apk", emptyMap(), f)
                installa(f)
            } catch (e: ApiErrore) { avviso(e.message!!) }
            scaricaApk = false
        }
    }

    // In fondo alla classe apposta: prima, le proprieta' dichiarate piu' giu' non esisterebbero ancora.
    init {
        api.allUscita = { viewModelScope.launch { esci(avvisa = "L'accesso è scaduto o è stato revocato: rientra.") } }
        if (collegato) avvia()
    }
}

/**
 * Porta sul telefono gli articoli che ancora non ci sono, tre alla volta. Restituisce (sul telefono, mancati).
 * «auto=1» dice al server di non contarli fra le letture nel registro degli accessi.
 */
suspend fun scaricaArticoli(api: Api, articoli: List<Articolo>, passo: (Int, Int) -> Unit = { _, _ -> }): Pair<Int, Int> = withContext(Dispatchers.Main.immediate) {
    val ids = articoli.map { it.id }.distinct()
    val mancano = withContext(Dispatchers.IO) { ids.filter { !api.haCopia("item", mapOf("id" to it.toString())) } }
    var fatti = 0; var falliti = 0
    passo(0, mancano.size)
    val corsie = Semaphore(3)
    mancano.map { id -> async {
        corsie.withPermit {
            try { if (falliti < 5 && api.leggi("item", mapOf("id" to id.toString(), "auto" to "1"), copia = true).salvata == null) fatti++ else falliti++ }
            catch (e: CancellationException) { throw e }
            catch (_: ApiErrore) { falliti++ }
            passo(fatti + falliti, mancano.size)
        }
    } }.awaitAll()
    (ids.size - falliti) to falliti
}
