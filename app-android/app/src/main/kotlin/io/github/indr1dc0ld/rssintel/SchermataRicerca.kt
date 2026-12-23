package io.github.indr1dc0ld.rssintel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val PERIODI = listOf(0 to "Sempre", 1 to "24 ore", 7 to "7 giorni", 30 to "30 giorni", 365 to "Un anno")

/** La ricerca nel testo integrale di tutto l'archivio, con i filtri del portale e l'allerta a un tocco. */
@Composable
fun SchermataRicerca(vm: Rssintel) {
    val t = LocalTema.current
    val fuoco = remember { FocusRequester() }
    val tastiera = LocalFocusManager.current
    val ctx = LocalContext.current
    var aiuto by remember { mutableStateOf(false) }
    var salva by remember { mutableStateOf(false) }
    val tasti = LocalSoftwareKeyboardController.current
    val cerca = { tasti?.hide(); tastiera.clearFocus(); vm.esegui() }
    LaunchedEffect(vm.fuocoRicerca) { if (vm.fuocoRicerca) { delay(150); runCatching { fuoco.requestFocus() }; vm.fuocoRicerca = false } }
    Column {
        Testata("Ricerca") {
            if (vm.cercata.isNotEmpty()) Icona(Icons.Outlined.NotificationAdd, "Salva la ricerca o crea un'allerta") { salva = true }
            Icona(Icons.AutoMirrored.Outlined.HelpOutline, "Come si scrive una ricerca") { aiuto = true }
        }
        Column(Modifier.background(t.cartaScura).padding(horizontal = 12.dp)) {
            Campo(vm.testoRicerca, { vm.testoRicerca = it }, "Cerca nell'archivio", Modifier.focusRequester(fuoco),
                tastiera = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.Search), azioni = KeyboardActions(onSearch = { cerca() }),
                testa = { Icon(Icons.Outlined.Search, null, tint = t.tenue) },
                coda = { if (vm.testoRicerca.isNotEmpty()) Icona(Icons.Outlined.Close, "Cancella") { vm.pulisciRicerca() } })
            FilaScorrevole(Modifier.padding(vertical = 2.dp)) {
                var periodo by remember { mutableStateOf(false) }
                Box {
                    Gettone(PERIODI.firstOrNull { it.first == vm.filtri.giorni }?.second ?: "Sempre", vm.filtri.giorni > 0, icona = Icons.Outlined.DateRange) { periodo = true }
                    DropdownMenu(periodo, { periodo = false }, containerColor = t.pannello) {
                        PERIODI.forEach { (g, n) -> DropdownMenuItem({ Text(n) }, { periodo = false; vm.filtra(vm.filtri.copy(giorni = g)) }) }
                    }
                }
                Gettone(if (vm.filtri.pertinenza) "Per pertinenza" else "Dal più recente", vm.filtri.pertinenza, icona = Icons.AutoMirrored.Outlined.Sort) { vm.filtra(vm.filtri.copy(pertinenza = !vm.filtri.pertinenza)) }
                FiltroFonte(vm, vm.filtri.fonte) { vm.filtra(vm.filtri.copy(fonte = it)) }
                FiltroCategoria(vm, vm.filtri.categoria) { vm.filtra(vm.filtri.copy(categoria = it)) }
            }
        }
        HorizontalDivider(color = t.bordoForte)
        val e = vm.risultati
        FasciaCopia(e?.salvata)
        val st = statoElenco(vm)
        LaunchedEffect(e) { if (e != null && e.voci.isEmpty()) st.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize(), st) {
            if (e == null) {
                val salvate = vm.salvate.dati().orEmpty()
                if (salvate.isNotEmpty()) {
                    item { Titoletto("Ricerche salvate", Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) }
                    items(salvate, key = { "s${it.id}" }) { s ->
                        VoceRicerca(s.nome, s.q, if (s.accesa) Icons.Outlined.NotificationsActive else Icons.Outlined.BookmarkBorder, null) { vm.cerca(s.q, Filtri(fonte = s.fonteId)) }
                    }
                }
                if (Preferenze.cercati.isNotEmpty()) {
                    item { Titoletto("Cercate da poco", Modifier.padding(horizontal = 16.dp).padding(top = 12.dp)) }
                    items(Preferenze.cercati, key = { "c$it" }) { q -> VoceRicerca(q, null, Icons.Outlined.History, { Preferenze.dimenticaCercato(ctx, q) }) { vm.cerca(q, vm.filtri) } }
                }
                if (salvate.isEmpty() && Preferenze.cercati.isEmpty()) item {
                    Vuoto("Tutto l'archivio, testo compreso", "Scrivi una o più parole. Una ricerca che ti interessa può diventare un'allerta: l'app ti avvisa quando esce qualcosa.", Icons.Outlined.ManageSearch)
                }
            } else {
                if (e.totale >= 0) item("conto") {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(quanti(e.totale, "articolo", "articoli"), style = MaterialTheme.typography.labelLarge, color = t.tenue)
                            if (e.effettiva.isNotEmpty() && e.effettiva != vm.cercata) Text("cercato come: ${e.effettiva}", style = MaterialTheme.typography.bodySmall, color = t.tenue)
                        }
                        if (vm.sessione != null) TextButton({ salva = true }) { Icon(Icons.Outlined.NotificationAdd, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Salva o avvisami") }
                    }
                    Filo()
                }
                righe(vm, e)
                if (e.totale == 0) item("vuoto") {
                    Vuoto("Nessun articolo", if (vm.filtri.attivi) "Prova a togliere i filtri." else "Prova con meno parole o con un asterisco: ucrain*", Icons.Outlined.SearchOff,
                        if (vm.filtri.attivi) "Togli i filtri" else null) { vm.filtra(Filtri(pertinenza = vm.filtri.pertinenza)) }
                }
            }
        }
    }
    LaunchedEffect(Unit) { if (vm.salvate !is Carico.Pronto) vm.caricaSalvate() }
    if (aiuto) Dialogo("Come si cerca", { aiuto = false }, null, annulla = "Chiudi") {
        listOf("nato baltic" to "tutte e due le parole", "\"black sea\"" to "la frase esatta", "drone OR missile" to "una delle due", "iran NOT israel" to "la prima senza la seconda",
            "ucrain*" to "tutto ciò che comincia così", "title:ukraine" to "solo nel titolo", "NEAR(kiev missile, 10)" to "vicine, entro 10 parole").forEach { (q, d) ->
            Column(Modifier.fillMaxWidth().clickable { aiuto = false; vm.cerca(q, vm.filtri) }.padding(vertical = 6.dp)) {
                Text(q, color = t.accento, style = MaterialTheme.typography.titleSmall); Text(d, style = MaterialTheme.typography.bodySmall, color = t.tenue)
            }
        }
    }
    if (salva) DialogoSalva(vm, vm.risultati?.effettiva?.ifEmpty { null } ?: vm.cercata, vm.cercata, vm.filtri.fonte) { salva = false }
}

@Composable
private fun VoceRicerca(titolo: String, sotto: String?, icona: androidx.compose.ui.graphics.vector.ImageVector, togli: (() -> Unit)?, onClick: () -> Unit) {
    val t = LocalTema.current
    Row(Modifier.fillMaxWidth().background(t.pannello).clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icona, null, Modifier.size(20.dp), tint = t.tenue)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(titolo, style = MaterialTheme.typography.bodyLarge)
            if (sotto != null && sotto != titolo) Text(sotto, style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
        if (togli != null) Icona(Icons.Outlined.Close, "Togli dall'elenco", colore = t.tenue, onClick = togli)
    }
    Filo()
}

val MODI_ALLERTA = listOf("instant" to ("Subito" to "una notifica appena il controllo la trova"), "digest" to ("Nel riepilogo" to "un avviso silenzioso che le raccoglie"),
    "novita" to ("Solo in Novità" to "nessuna notifica, le trovi nell'app"))

/** Salva la ricerca; con l'allerta accesa dice prima quanti avvisi al giorno avrebbe dato. */
@Composable
fun DialogoSalva(vm: Rssintel, q: String, mostrata: String, fonte: Int?, chiudi: () -> Unit) {
    val t = LocalTema.current
    var nome by remember { mutableStateOf(mostrata.replace("\"", "").take(80)) }
    var allerta by remember { mutableStateOf(true) }
    var modo by remember { mutableStateOf<String?>(null) }
    var esiste by remember { mutableStateOf(false) }
    var stima by remember { mutableStateOf<String?>(null) }
    var consigliato by remember { mutableStateOf("digest") }
    val preferenze = vm.sessione?.preferenzeAllerte == true
    LaunchedEffect(q, fonte) {
        stima = try {
            val j = vm.stima(q, fonte); consigliato = j.str("mode", "digest")
            val n = j.int("recent"); val g = j.optDouble("per_day", 0.0)
            "Negli ultimi ${j.int("days")} giorni avrebbe segnalato ${quanti(n, "articolo", "articoli")}" + (if (g >= 1) ", circa ${decimale(g)} al giorno." else ".")
        } catch (e: ApiErrore) { e.message }
    }
    Dialogo("Salva la ricerca", chiudi, if (esiste) "Sostituisci" else "Salva", nome.isNotBlank(), {
        vm.salvaRicerca(nome.trim(), q, fonte, allerta, if (preferenze) modo ?: consigliato else "", esiste, { esiste = true }, chiudi)
    }) {
        Text(q + (vm.sessione?.fonte(fonte)?.let { " · ${it.nome}" } ?: ""), color = t.accento, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Campo(nome, { nome = it; esiste = false }, "Nome", errore = esiste, aiuto = if (esiste) "C'è già una ricerca con questo nome e parole diverse: «Sostituisci» la riscrive." else null)
        Interruttore("Avvisami", "conta gli articoli raccolti da ora in poi", allerta) { allerta = it }
        if (allerta) {
            Text(stima ?: "Calcolo quanti avvisi darebbe…", Modifier.padding(bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
            if (preferenze) MODI_ALLERTA.forEach { (k, v) -> Scelta(v.first, v.second, (modo ?: consigliato) == k) { modo = k } }
        }
    }
}
