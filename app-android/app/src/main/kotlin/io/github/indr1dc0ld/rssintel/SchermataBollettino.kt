package io.github.indr1dc0ld.rssintel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** L'elenco torna in cima quando si tocca di nuovo la scheda. */
@Composable
fun statoElenco(vm: Rssintel): LazyListState {
    val st = rememberLazyListState()
    var prima by remember { mutableIntStateOf(vm.inCima) }
    LaunchedEffect(vm.inCima) { if (vm.inCima != prima) { prima = vm.inCima; st.animateScrollToItem(0) } }
    return st
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tirabile(vm: Rssintel, ricarica: () -> Unit, contenuto: @Composable BoxScope.() -> Unit) =
    PullToRefreshBox(vm.aggiorna, { vm.aggiorna = true; ricarica() }, Modifier.fillMaxSize(), content = contenuto)

/** Il bollettino del giorno: allerte, articoli per tipo di fonte, salute della raccolta. */
@Composable
fun SchermataBollettino(vm: Rssintel) {
    val t = LocalTema.current
    val c = vm.bollettino
    var calendario by remember { mutableStateOf(false) }
    val oggi = vm.giornoVisto.isEmpty()
    val g = vm.giornoVisto.ifEmpty { LocalDate.now().toString() }
    Column {
        Testata("Bollettino", sotto = giornoLungo(g)) {
            Icona(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Giorno prima") { vm.spostaGiorno(-1) }
            Icona(Icons.Outlined.CalendarMonth, "Scegli il giorno") { calendario = true }
            Icona(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Giorno dopo", attiva = !oggi) { vm.spostaGiorno(1) }
        }
        FasciaCopia(c.salvata())
        Tirabile(vm, { vm.caricaBollettino() }) {
            val st = statoElenco(vm)
            LaunchedEffect(g) { if (st.firstVisibleItemIndex > 0 && c is Carico.Attesa) st.scrollToItem(0) }
            Esito(c, { vm.caricaBollettino() }) { b ->
                val tutti = remember(b) { b.sezioni.flatMap { it.articoli } }
                LazyColumn(Modifier.fillMaxSize(), st, contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item("sommario") {
                        Scheda(strisciata = true) {
                            Text(if (b.n == 0) "Nessun articolo" else quanti(b.n, "articolo", "articoli") + " da " + quanti(b.fonti, "fonte", "fonti"), style = MaterialTheme.typography.headlineSmall)
                            Text("Ultima raccolta: " + quando(b.ultimaRaccolta) + (if (b.annotazioni > 0) " · " + quanti(b.annotazioni, "annotazione", "annotazioni") else ""),
                                Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                            if (b.n > 0) FlowRow(Modifier.padding(top = 10.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                                Tasto("In ordine di tempo", icona = Icons.Outlined.Schedule) { vm.apri(Schermata.Cronologia(b.giorno)) }
                                val s = vm.scarico
                                Tasto(if (s == null) "Leggi fuori rete" else "Scarico ${s.first} di ${s.second}", icona = Icons.Outlined.DownloadForOffline, attivo = s == null) { vm.scaricaBollettino() }
                            }
                        }
                    }
                    if (b.allerte.isNotEmpty()) item("allerte") {
                        Scheda {
                            Titoletto("Allerte del giorno")
                            b.allerte.forEach { a ->
                                Row(Modifier.fillMaxWidth().clickable { vm.vai(Scheda.NOVITA) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(a.nome, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    // cio' che si e' visto nel frattempo in «Novita'» non conta piu'
                                    val nuove = minOf(a.nuove, vm.novita.dati()?.let { n -> n.firstOrNull { it.id == a.id }?.nuove ?: 0 } ?: a.nuove)
                                    if (nuove > 0) Timbro(if (nuove == 1) "1 nuova" else "$nuove nuove", pieno = true) else Text(quanti(a.n, "articolo", "articoli"), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                                }
                            }
                        }
                    }
                    if (b.problemi.isNotEmpty()) item("problemi") {
                        Scheda(onClick = if (vm.sessione?.admin == true) ({ vm.apri(Schermata.Fonti) }) else null) {
                            Titoletto("Fonti da guardare")
                            b.problemi.forEach { p ->
                                Row(Modifier.padding(vertical = 4.dp)) {
                                    Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp).padding(top = 2.dp), tint = t.accento)
                                    Spacer(Modifier.width(8.dp))
                                    Column { Text(p.nome, fontWeight = FontWeight.SemiBold); Text(p.perche.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = t.tenue) }
                                }
                            }
                        }
                    }
                    b.sezioni.forEach { s ->
                        item("sezione-${s.chiave}") {
                            Scheda(interno = 0.dp, strisciata = true) {
                                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp)) {
                                    Titoletto(s.nome) { Text(numero(s.n), style = MaterialTheme.typography.labelLarge, color = t.tenue) }
                                    if (s.descr.isNotEmpty()) Text(s.descr, style = MaterialTheme.typography.bodySmall, color = t.tenue)
                                }
                                s.articoli.forEach { a -> Filo(); RigaArticolo(a, vm.sessione, conCategoria = false) { vm.apriArticolo(a, tutti) } }
                                if (s.n > s.articoli.size) {
                                    Filo()
                                    Text(quanti(s.n - s.articoli.size, "altro articolo", "altri articoli") + " ›",
                                        Modifier.fillMaxWidth().clickable { vm.apri(Schermata.Cronologia(b.giorno, categoria = s.chiave)) }.padding(16.dp), color = t.accento, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    if (b.ritmi.isNotEmpty()) item("ritmi") {
                        Scheda {
                            Titoletto("Ritmo delle fonti")
                            Row(Modifier.padding(bottom = 4.dp)) {
                                Text("", Modifier.weight(1f)); Intesta("giorno", 64); Intesta("settimana", 88)
                            }
                            b.ritmi.forEach { r ->
                                Row(Modifier.padding(vertical = 3.dp)) {
                                    Text(r.nome, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Cifra(r.giorno, 64); Cifra(r.settimana, 88)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (calendario) Calendario(g, { calendario = false }) { calendario = false; vm.caricaBollettino(it) }
}

@Composable
private fun Intesta(s: String, l: Int) = Text(s, Modifier.width(l.dp), style = MaterialTheme.typography.labelSmall, color = LocalTema.current.tenue, textAlign = androidx.compose.ui.text.style.TextAlign.End)
@Composable
private fun Cifra(n: Int, l: Int) = Text(numero(n), Modifier.width(l.dp), style = MaterialTheme.typography.bodyMedium,
    color = if (n == 0) LocalTema.current.tenue else LocalTema.current.inchiostro, textAlign = androidx.compose.ui.text.style.TextAlign.End)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Calendario(giorno: String, chiudi: () -> Unit, scelto: (String) -> Unit) {
    val t = LocalTema.current
    val fine = LocalDate.now()
    val st = rememberDatePickerState(giorno(giorno).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), yearRange = 2000..fine.year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isAfter(fine)
        })
    val colori = DatePickerDefaults.colors(containerColor = t.pannello, selectedDayContainerColor = t.timbro, selectedDayContentColor = t.suTimbro)
    DatePickerDialog(chiudi, { TextButton({ st.selectedDateMillis?.let { scelto(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()) } ?: chiudi() }) { Text(etichetta("Vai")) } },
        dismissButton = { TextButton(chiudi) { Text(etichetta("Annulla"), color = t.tenue) } }, colors = colori) {
        DatePicker(st, colors = colori, showModeToggle = false, title = null)
    }
}

/* ------------------------------------------------------------------ elenchi a pagine */

/** Le righe di un [Elenco], che chiede la pagina dopo quando manca poco alla fine. */
fun androidx.compose.foundation.lazy.LazyListScope.righe(vm: Rssintel, e: Elenco, conData: Boolean = true) {
    itemsIndexed(e.voci, key = { _, a -> a.id }) { i, a ->
        if (i >= e.voci.size - 8) LaunchedEffect(e.pagina) { e.avanti() }
        RigaArticolo(a, vm.sessione, conData = conData) { vm.apriArticolo(a, e.voci) }
        Filo()
    }
    // Chiave diversa finche' non c'e' niente: con la stessa, l'elenco resterebbe agganciato alla coda
    // e i risultati si aprirebbero dal fondo.
    item(if (e.voci.isEmpty()) "attesa" else "coda") {
        val g = e.guasto
        when {
            g != null -> Vuoto(if (e.voci.isEmpty()) "Non riuscito" else "Il resto non è arrivato", g.messaggio, Icons.Outlined.CloudOff, "Riprova") { e.avanti() }
            e.carica -> Attesa()
            !e.altre && e.voci.isNotEmpty() -> Text("— fine —", Modifier.fillMaxWidth().padding(20.dp), color = LocalTema.current.tenue,
                style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

private val MODI = listOf("day" to "Giorno", "week" to "Settimana", "month" to "Mese")

/** Tutti gli articoli in ordine di tempo: un giorno, una settimana o un mese, di una fonte o di una categoria. */
@Composable
fun SchermataCronologia(vm: Rssintel, s: Schermata.Cronologia) {
    val e = vm.cronologia(s)
    var calendario by remember { mutableStateOf(false) }
    val g = giorno(s.giorno)
    val passo: (Long) -> Unit = { d ->
        val n = when (s.modo) { "week" -> g.plusWeeks(d); "month" -> g.plusMonths(d); else -> g.plusDays(d) }
        vm.sostituisci(s.copy(giorno = minOf(n, LocalDate.now()).toString()))
    }
    val periodo = when { e.dal.isEmpty() -> giornoLungo(s.giorno); e.dal == e.al -> giornoLungo(e.dal); else -> giornoBreve(e.dal) + " – " + giornoBreve(e.al) }
    Column {
        Testata("In ordine di tempo", { vm.indietro() }, periodo) {
            Icona(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Periodo prima") { passo(-1) }
            Icona(Icons.Outlined.CalendarMonth, "Scegli il giorno") { calendario = true }
            Icona(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Periodo dopo", attiva = g < LocalDate.now()) { passo(1) }
        }
        FasciaCopia(e.salvata)
        FilaScorrevole(Modifier.background(LocalTema.current.cartaScura).padding(horizontal = 12.dp, vertical = 2.dp)) {
            MODI.forEach { (k, n) -> Gettone(n, s.modo == k) { vm.sostituisci(s.copy(modo = k)) } }
            FiltroFonte(vm, s.fonte) { vm.sostituisci(s.copy(fonte = it)) }
            FiltroCategoria(vm, s.categoria) { vm.sostituisci(s.copy(categoria = it)) }
        }
        LazyColumn(Modifier.fillMaxSize(), rememberLazyListState(), contentPadding = WindowInsets.navigationBars.asPaddingValues()) {
            if (e.totale >= 0) item("conto") {
                Text(quanti(e.totale, "articolo", "articoli"), Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge, color = LocalTema.current.tenue)
            }
            righe(vm, e)
            if (e.totale == 0) item("vuoto") { Vuoto("Nessun articolo", "In questo periodo, con questi filtri, non c'è niente.", Icons.Outlined.Inbox) }
        }
    }
    if (calendario) Calendario(s.giorno, { calendario = false }) { calendario = false; vm.sostituisci(s.copy(giorno = it)) }
}

/* ------------------------------------------------------------------ filtri comuni */

@Composable
fun FiltroFonte(vm: Rssintel, scelta: Int?, onScelta: (Int?) -> Unit) {
    var aperto by rememberSaveable { mutableStateOf(false) }
    val s = vm.sessione
    Gettone(s?.fonte(scelta)?.nome ?: "Tutte le fonti", scelta != null, Modifier.widthIn(max = 220.dp), Icons.Outlined.RssFeed) { aperto = true }
    if (aperto && s != null) Dialogo("Fonte", { aperto = false }, null, annulla = "Chiudi") {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            item { Scelta("Tutte le fonti", null, scelta == null) { aperto = false; onScelta(null) } }
            items(s.fonti, key = { it.id }) { f ->
                Scelta(f.nome, listOfNotNull(s.categoria(f.categoria), f.grado?.let { "affidabilità $it" }, if (f.attiva) null else "spenta").joinToString(" · ").ifEmpty { null }, scelta == f.id) { aperto = false; onScelta(f.id) }
            }
        }
    }
}

@Composable
fun FiltroCategoria(vm: Rssintel, scelta: String?, onScelta: (String?) -> Unit) {
    var aperto by rememberSaveable { mutableStateOf(false) }
    val s = vm.sessione
    Gettone(s?.categoria(scelta) ?: "Tutte le categorie", scelta != null, icona = Icons.Outlined.Category) { aperto = true }
    if (aperto && s != null) Dialogo("Categoria di fonte", { aperto = false }, null, annulla = "Chiudi") {
        LazyColumn(Modifier.heightIn(max = 420.dp)) {
            item { Scelta("Tutte le categorie", null, scelta == null) { aperto = false; onScelta(null) } }
            items(s.categorie, key = { it.chiave }) { c -> Scelta(c.nome, c.descr, scelta == c.chiave) { aperto = false; onScelta(c.chiave) } }
            item { Scelta("non classificate", null, scelta == "__none") { aperto = false; onScelta("__none") } }
        }
    }
}
