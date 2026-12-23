package io.github.indr1dc0ld.rssintel

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Le segnalazioni delle allerte. Si scorre di lato per segnarle viste, con «Annulla». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchermataNovita(vm: Rssintel) {
    val t = LocalTema.current
    val c = vm.novita
    LaunchedEffect(Unit) { vm.caricaNovita() }
    Column {
        Testata("Novità", sotto = if (vm.nuove > 0) quanti(vm.nuove, "segnalazione nuova", "segnalazioni nuove") else null) {
            if (vm.nuove > 0) Icona(Icons.Outlined.DoneAll, "Segna tutte come viste") { vm.segnaTutte() }
            Icona(Icons.Outlined.Tune, "Ricerche e allerte") { vm.apri(Schermata.Allerte) }
        }
        FasciaCopia(c.salvata())
        FilaScorrevole(Modifier.background(t.cartaScura).padding(horizontal = 12.dp, vertical = 2.dp)) {
            Gettone("Nuove", !vm.tutteLeNovita) { vm.caricaNovita(false) }
            Gettone("Ultimi 7 giorni", vm.tutteLeNovita) { vm.caricaNovita(true) }
        }
        HorizontalDivider(color = t.bordoForte)
        Tirabile(vm, { vm.caricaNovita() }) {
            Esito(c, { vm.caricaNovita() }) { tutte ->
                // Le viste restano sullo schermo finche' non si ricarica solo se si guardano tutte.
                val elenco = tutte.map { w -> w to (if (vm.tutteLeNovita) w.articoli else w.articoli.filter { !it.visto }) }
                val sfoglia = elenco.flatMap { it.second }
                LazyColumn(Modifier.fillMaxSize(), statoElenco(vm), contentPadding = PaddingValues(bottom = 16.dp)) {
                    if (tutte.isEmpty()) item { Vuoto("Nessuna allerta accesa", "Un'allerta è una ricerca che il server ripete a ogni raccolta. Cerca qualcosa che ti interessa e tocca «Salva o avvisami».",
                        Icons.Outlined.NotificationAdd, "Vai alla ricerca") { vm.vai(Scheda.CERCA); vm.fuocoRicerca = true } }
                    else if (sfoglia.isEmpty()) item { Vuoto("Niente di nuovo", quanti(tutte.count { it.accesa }, "allerta accesa", "allerte accese") + ". Ultimo controllo: " + quando(tutte.maxOf { it.controllata }), Icons.Outlined.DoneAll,
                        if (vm.tutteLeNovita) null else "Ultimi 7 giorni") { vm.caricaNovita(true) } }
                    elenco.forEach { (w, articoli) ->
                        if (articoli.isEmpty() && w.errore.isEmpty()) return@forEach
                        item("w${w.id}") {
                            Row(Modifier.fillMaxWidth().background(t.cartaScura).padding(start = 16.dp, end = 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { vm.cerca(w.q, Filtri(fonte = w.fonteId)) }.padding(vertical = 8.dp)) {
                                    Text(w.nome, style = MaterialTheme.typography.titleMedium)
                                    if (w.errore.isNotEmpty()) Text(w.errore, style = MaterialTheme.typography.bodySmall, color = t.accento)
                                }
                                if (w.nuove > 0) { Timbro(if (w.nuove == 1) "1 nuova" else "${w.nuove} nuove", pieno = true); Icona(Icons.Outlined.Done, "Segna viste quelle di ${w.nome}") { vm.segnaTutte(w.id) } }
                            }
                            Filo()
                        }
                        items(articoli, key = { "h${it.hit}" }) { a ->
                            Column(Modifier.animateItem()) {
                                if (a.visto) RigaArticolo(a, vm.sessione) { vm.apriArticolo(a, sfoglia) }
                                else key(vm.ripristini) { Scorrevole({ vm.segna(listOf(a.hit), conAnnulla = true) }) { RigaArticolo(a, vm.sessione) { vm.apriArticolo(a, sfoglia) } } }
                                Filo()
                            }
                        }
                        if (w.n > w.articoli.size) item("altri${w.id}") {
                            Text("Altre ${w.n - w.articoli.size}: guardale nella ricerca ›", Modifier.fillMaxWidth().background(t.pannello).clickable { vm.cerca(w.q, Filtri(fonte = w.fonteId)) }.padding(16.dp), color = t.accento)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scorrevole(visto: () -> Unit, contenuto: @Composable RowScope.() -> Unit) {
    val t = LocalTema.current
    val st = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(st, backgroundContent = {
        Row(Modifier.fillMaxSize().background(t.timbroChiaro).padding(horizontal = 20.dp), if (st.dismissDirection == SwipeToDismissBoxValue.EndToStart) Arrangement.End else Arrangement.Start, Alignment.CenterVertically) {
            Icon(Icons.Outlined.Done, null, tint = t.accento); Spacer(Modifier.width(8.dp)); Text("Vista", color = t.accento, fontWeight = FontWeight.SemiBold)
        }
    }, onDismiss = { visto() }, content = contenuto)
}

/** Le ricerche salvate: accendere l'allerta, scegliere come avvisa, metterla in pausa, darle una scadenza. */
@Composable
fun SchermataAllerte(vm: Rssintel) {
    val t = LocalTema.current
    val c = vm.salvate
    var scelta by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { vm.caricaSalvate() }
    Column {
        Testata("Ricerche e allerte", { vm.indietro() })
        FasciaCopia(c.salvata())
        Tirabile(vm, { vm.caricaSalvate() }) {
            Esito(c, { vm.caricaSalvate() }) { elenco ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = marginiSopra(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (elenco.isEmpty()) item { Vuoto("Nessuna ricerca salvata", "Fai una ricerca e tocca «Salva o avvisami»: la ritrovi qui, sul portale e nel bot Telegram.", Icons.Outlined.BookmarkBorder, "Vai alla ricerca") { vm.vai(Scheda.CERCA); vm.fuocoRicerca = true } }
                    items(elenco, key = { it.id }) { s ->
                        Scheda(Modifier.animateItem(), onClick = { scelta = s.id }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(s.nome, style = MaterialTheme.typography.titleMedium)
                                    Text(s.q + (vm.sessione?.fonte(s.fonteId)?.let { " · ${it.nome}" } ?: ""), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                                }
                                Switch(s.accesa, { vm.allerta(s, it) }, colors = SwitchDefaults.colors(checkedTrackColor = t.timbro, checkedThumbColor = t.suTimbro, uncheckedTrackColor = t.cartaScura, uncheckedThumbColor = t.tenue, uncheckedBorderColor = t.bordoForte))
                            }
                            if (s.accesa) FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                                if (s.nuove > 0) Timbro(if (s.nuove == 1) "1 nuova" else "${s.nuove} nuove", pieno = true)
                                if (s.pausa != null) Timbro("in pausa fino al ${soloData(s.pausa)}")
                                else Timbro(MODI_ALLERTA.firstOrNull { it.first == s.modo }?.second?.first ?: s.modo)
                                if (s.scade != null) Timbro("scade il ${soloData(s.scade)}")
                            }
                            if (s.errore.isNotEmpty()) Text(s.errore, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = t.accento)
                        }
                    }
                }
            }
        }
    }
    c.dati()?.firstOrNull { it.id == scelta }?.let { DettaglioAllerta(vm, it) { scelta = null } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DettaglioAllerta(vm: Rssintel, s: Salvata, chiudi: () -> Unit) {
    val t = LocalTema.current
    var elimina by remember { mutableStateOf(false) }
    ModalBottomSheet(chiudi, containerColor = t.pannello, contentColor = t.inchiostro, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(s.nome, style = MaterialTheme.typography.headlineSmall)
            Text(s.q, color = t.tenue)
            if (s.accesa) Text("Ultimo controllo: " + quando(s.controllata), style = MaterialTheme.typography.bodySmall, color = t.tenue)
            if (s.accesa && vm.salvate.dati() != null && vm.sessione?.preferenzeAllerte == true) {
                Spacer(Modifier.height(12.dp))
                Titoletto("Come avvisa")
                MODI_ALLERTA.forEach { (k, v) -> Scelta(v.first, v.second, s.modo == k) { vm.preferenzeAllerta(s, "mode" to k) } }
                Titoletto("Pausa")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.pausa != null) Gettone("Riprendi ora", false) { vm.preferenzeAllerta(s, "pause_days" to 0) }
                    listOf(1 to "Un giorno", 7 to "Una settimana", 30 to "Un mese").forEach { (g, n) -> Gettone(n, false) { vm.preferenzeAllerta(s, "pause_days" to g) } }
                }
                if (s.pausa != null) Text("In pausa fino al ${dataOra(s.pausa)}", style = MaterialTheme.typography.bodySmall, color = t.accento)
                Titoletto("Scadenza", Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Gettone("Mai", s.scade == null) { vm.preferenzeAllerta(s, "expire_days" to 0) }
                    listOf(30 to "Fra 30 giorni", 90 to "Fra 90 giorni").forEach { (g, n) -> Gettone(n, false) { vm.preferenzeAllerta(s, "expire_days" to g) } }
                }
                if (s.scade != null) Text("Si spegne il ${dataOra(s.scade)}", style = MaterialTheme.typography.bodySmall, color = t.accento)
                Text("Valgono anche per il bot Telegram.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
            }
            Spacer(Modifier.height(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Tasto("Cerca adesso", icona = Icons.Outlined.Search, pieno = true) { chiudi(); vm.cerca(s.q, Filtri(fonte = s.fonteId)) }
                Tasto("Elimina", icona = Icons.Outlined.DeleteOutline) { elimina = true }
            }
        }
    }
    if (elimina) Dialogo("Eliminare «${s.nome}»?", { elimina = false }, "Elimina", onConferma = { elimina = false; chiudi(); vm.togliRicerca(s) }) {
        Text("Spariscono la ricerca salvata e le sue segnalazioni, anche dal portale e dal bot. Gli articoli restano.")
    }
}
