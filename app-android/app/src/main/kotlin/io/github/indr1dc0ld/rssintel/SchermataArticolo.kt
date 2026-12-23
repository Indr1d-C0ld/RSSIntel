package io.github.indr1dc0ld.rssintel

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/* ------------------------------------------------------------------ uscite dall'app */

/** Apre una pagina in una scheda del browser: niente browser fatto in casa, valgono le difese di quello vero. */
fun apriPagina(ctx: Context, url: String, t: Tavolozza) {
    if (!url.startsWith("http://") && !url.startsWith("https://")) return
    try {
        CustomTabsIntent.Builder().setShowTitle(true)
            .setDefaultColorSchemeParams(CustomTabColorSchemeParams.Builder().setToolbarColor(t.cartaScura.toArgb()).build())
            .build().launchUrl(ctx, Uri.parse(url))
    } catch (_: ActivityNotFoundException) { copia(ctx, url) }
}
fun copia(ctx: Context, testo: String) = ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RSSIntel", testo))
fun condividi(ctx: Context, titolo: String, testo: String) = ctx.startActivity(Intent.createChooser(
    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, titolo).putExtra(Intent.EXTRA_TEXT, testo), null))

/** Passa il testo all'app di traduzione del telefono. */
fun traduci(ctx: Context, testo: String): Boolean {
    val prove = listOf(Intent(Intent.ACTION_TRANSLATE).putExtra(Intent.EXTRA_TEXT, testo),
        Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage("com.google.android.apps.translate").putExtra(Intent.EXTRA_PROCESS_TEXT, testo).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true))
    return prove.any { try { ctx.startActivity(it); true } catch (_: ActivityNotFoundException) { false } }
}

/* ------------------------------------------------------------------ schermata */

/** L'articolo, con quelli dell'elenco da cui viene a destra e a sinistra. */
@Composable
fun SchermataArticolo(vm: Rssintel, s: Schermata.Articolo) {
    val ctx = LocalContext.current
    val t = LocalTema.current
    val pager = rememberPagerState(s.indice.coerceIn(s.elenco.indices)) { s.elenco.size }
    val voce = remember { Voce(ctx) { vm.avviso(it) } }
    DisposableEffect(Unit) { onDispose { voce.chiudi() } }
    val a = s.elenco[pager.settledPage]
    LaunchedEffect(pager.settledPage) { voce.ferma(); vm.aperto(a) }
    val d = vm.dettaglio(a.id).value.dati()
    val art = d?.a ?: a
    var altro by remember { mutableStateOf(false) }
    var aspetto by remember { mutableStateOf(false) }
    var nota by remember { mutableStateOf<BozzaNota?>(null) }
    val annota = vm.sessione?.annota == true
    Column {
        Testata("Articolo", { vm.indietro() }, if (s.elenco.size > 1) "${pager.settledPage + 1} di ${s.elenco.size}" else null) {
            Icona(if (d?.preferito == true) Icons.Filled.Star else Icons.Outlined.StarBorder, if (d?.preferito == true) "Togli dai preferiti" else "Aggiungi ai preferiti",
                attiva = d != null, colore = if (d?.preferito == true) t.accento else androidx.compose.ui.graphics.Color.Unspecified) { vm.preferito(art, d?.preferito != true) }
            Icona(if (voce.attiva) Icons.Outlined.StopCircle else Icons.AutoMirrored.Outlined.VolumeUp, if (voce.attiva) "Ferma la lettura" else "Leggi ad alta voce", attiva = d?.testo?.isNotEmpty() == true) {
                if (voce.attiva) voce.ferma() else voce.leggi(d!!.testo, 0)
            }
            Icona(Icons.Outlined.FormatSize, "Carattere e corpo") { aspetto = true }
            Box {
                Icona(Icons.Outlined.MoreVert, "Altre azioni") { altro = true }
                DropdownMenu(altro, { altro = false }, containerColor = t.pannello) {
                    @Composable fun voceMenu(n: String, i: androidx.compose.ui.graphics.vector.ImageVector, f: () -> Unit) =
                        DropdownMenuItem({ Text(n) }, { altro = false; f() }, leadingIcon = { Icon(i, null) })
                    if (annota) voceMenu("Annota", Icons.Outlined.EditNote) { nota = BozzaNota() }
                    if (annota && art.link.isNotEmpty() && d != null) voceMenu("Cattura la pagina", Icons.Outlined.PhotoCamera) { vm.cattura(a.id) }
                    voceMenu("Condividi", Icons.Outlined.Share) { condividi(ctx, art.titolo, art.titolo + "\n" + art.link) }
                    if (art.link.isNotEmpty()) voceMenu("Copia il link", Icons.Outlined.ContentCopy) { copia(ctx, art.link) }
                    if (art.link.isNotEmpty()) voceMenu("Wayback Machine", Icons.Outlined.History) { apriPagina(ctx, "https://web.archive.org/web/*/" + art.link, t) }
                    voceMenu("Segna da leggere", Icons.Outlined.MarkEmailUnread) { Preferenze.letto(ctx, a.id, false); vm.avviso("Segnato da leggere su questo telefono.") }
                    voceMenu("Ricarica", Icons.Outlined.Refresh) { vm.caricaArticolo(a.id, forza = true) }
                }
            }
        }
        HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1, key = { "${s.elenco[it].id}-${s.elenco[it].hit}" }) { p ->
            Pagina(vm, s.elenco[p], voce.takeIf { p == pager.settledPage }) { nota = it }
        }
    }
    if (aspetto) DialogoAspetto { aspetto = false }
    nota?.let { DialogoNota(vm, a.id, it) { nota = null } }
}

/** Un'annotazione che si sta scrivendo: [id] null = nuova. */
class BozzaNota(val citazione: String = "", val nota: String = "", val id: Int? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Pagina(vm: Rssintel, a: Articolo, voce: Voce?, onNota: (BozzaNota) -> Unit) {
    val t = LocalTema.current
    val ctx = LocalContext.current
    val c = vm.dettaglio(a.id).value
    LaunchedEffect(a.id) { vm.caricaArticolo(a.id) }
    val d = c.dati()
    val art = d?.a ?: a
    val annota = vm.sessione?.annota == true
    // Le parole della ricerca restano evidenziate nell'articolo che si e' aperto da li'.
    val parole = remember(vm.cercata, a.estratto) { if (a.estratto.isNotEmpty()) paroleDaEvidenziare(vm.risultati?.effettiva?.ifEmpty { null } ?: vm.cercata) else emptyList() }
    var scelto by remember { mutableIntStateOf(-1) }
    var cancella by remember { mutableStateOf<(() -> Unit)?>(null) }
    val st = rememberLazyListState()
    LaunchedEffect(d?.catture?.any { it.inAttesa }) { if (d?.catture?.any { it.inAttesa } == true) vm.seguiCatture(a.id) }
    LaunchedEffect(voce?.paragrafo) { val p = voce?.paragrafo ?: -1; if (p >= 0 && st.layoutInfo.visibleItemsInfo.none { it.key == "p$p" }) st.animateScrollToItem(p + 1) }
    val corpo = TextStyle(fontFamily = famigliaTesto(Preferenze.carattere), fontSize = Preferenze.corpo.sp, lineHeight = (Preferenze.corpo * 1.55f).sp, color = t.inchiostro)
    Column {
        FasciaCopia(c.salvata())
        LazyColumn(Modifier.weight(1f).background(t.pannello), st, contentPadding = PaddingValues(bottom = 24.dp)) {
            item("testa") {
                Column(Modifier.padding(horizontal = 18.dp).padding(top = 18.dp, bottom = 10.dp)) {
                    SelectionContainer { Text(art.titolo, style = MaterialTheme.typography.headlineMedium) }
                    Spacer(Modifier.height(8.dp))
                    Text(art.fonte, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable(enabled = art.fonteId > 0) { vm.apri(Schermata.Cronologia(java.time.LocalDate.now().toString(), fonte = art.fonteId, modo = "month")) })
                    Text(listOf(d?.autore.orEmpty(), if (art.ora > 0) dataOra(art.ora) else "").filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                    FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                        vm.sessione?.categoria(art.categoria)?.let { Timbro(it) }
                        art.grado?.let { g -> Timbro("affidabilità $g") }
                        if (d?.preferito == true) Timbro("preferito", pieno = true)
                    }
                    if (d != null && d.notaFonte.isNotEmpty()) Text(d.notaFonte, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue, fontStyle = FontStyle.Italic)
                    if (d != null && d.preferito && d.notaPreferito.isNotEmpty()) Text("«${d.notaPreferito}»", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                    if (art.link.isNotEmpty()) Tasto("Apri su ${dominio(art.link)}", Modifier.padding(top = 12.dp), Icons.AutoMirrored.Outlined.OpenInNew) { apriPagina(ctx, art.link, t) }
                }
                Filo()
            }
            when {
                d == null && c is Carico.Guasto -> item("guasto") { Esito(c, { vm.caricaArticolo(a.id) }) {} }
                d == null -> item("attesa") { Attesa() }
                else -> {
                    if (d.testo.isEmpty()) item("senza") { Vuoto("Nessun testo estratto", "Di questo articolo l'archivio ha solo il titolo e il link: si legge sul sito della fonte.", Icons.Outlined.Article) }
                    itemsIndexed(d.testo, key = { i, _ -> "p$i" }) { i, p ->
                        val ev = remember(p, parole, t) { evidenze(p, parole) }
                        val fondo = when { i == scelto -> t.timbroChiaro; voce?.paragrafo == i -> t.cartaScura; else -> androidx.compose.ui.graphics.Color.Transparent }
                        Column(Modifier.fillMaxWidth().background(fondo).clickable(onClickLabel = "Azioni sul paragrafo") { scelto = if (scelto == i) -1 else i }.padding(horizontal = 18.dp, vertical = 7.dp)) {
                            SelectionContainer {
                                Text(if (ev.isEmpty()) androidx.compose.ui.text.AnnotatedString(p) else buildAnnotatedString {
                                    append(p); ev.forEach { addStyle(SpanStyle(color = t.accento, background = t.timbroChiaro, fontWeight = FontWeight.SemiBold), it.first, it.last + 1) }
                                }, style = corpo)
                            }
                            if (i == scelto) FilaScorrevole(Modifier.padding(top = 4.dp)) {
                                if (annota) Gettone("Annota", false, icona = Icons.Outlined.EditNote) { onNota(BozzaNota(citazione = p)); scelto = -1 }
                                Gettone("Copia", false, icona = Icons.Outlined.ContentCopy) { copia(ctx, p); scelto = -1 }
                                Gettone("Traduci", false, icona = Icons.Outlined.Translate) { if (!traduci(ctx, p)) vm.avviso("Su questo telefono non c'è un'app per tradurre.") }
                                Gettone("Ascolta da qui", false, icona = Icons.AutoMirrored.Outlined.VolumeUp) { scelto = -1; voce?.leggi(d.testo, i) }
                                Gettone("Condividi", false, icona = Icons.Outlined.Share) { condividi(ctx, art.titolo, "«$p»\n\n${art.titolo}\n${art.link}") }
                            }
                        }
                    }
                    if (d.parole.isNotEmpty()) item("parole") {
                        Column(Modifier.padding(horizontal = 18.dp).padding(top = 18.dp)) {
                            Titoletto("Parole chiave")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { d.parole.forEach { p -> Gettone(p, false) { vm.cerca(p) } } }
                        }
                    }
                    item("note") {
                        Column(Modifier.padding(horizontal = 18.dp).padding(top = 18.dp)) {
                            if (d.note.isNotEmpty() || annota) Titoletto("Annotazioni") { if (annota) TextButton({ onNota(BozzaNota()) }) { Text("Aggiungi") } }
                            d.note.forEach { n -> SchedaNota(vm, n, Modifier.padding(bottom = 10.dp), { onNota(BozzaNota(n.citazione, n.nota, n.id)) }) { cancella = { vm.togliNota(n, a.id) } } }
                        }
                    }
                    if (d.catture.isNotEmpty()) item("catture") {
                        Column(Modifier.padding(horizontal = 18.dp).padding(top = 12.dp)) {
                            Titoletto("Catture della pagina")
                            d.catture.forEach { k -> SchedaCattura(vm, k, art.titolo) { cancella = { vm.togliCattura(a.id, k) } } }
                        }
                    }
                    if (d.correlati.isNotEmpty()) item("correlati") {
                        Column(Modifier.padding(top = 18.dp)) {
                            Titoletto("Con gli stessi tag", Modifier.padding(horizontal = 18.dp))
                            d.correlati.forEach { r -> Filo(); RigaArticolo(r, vm.sessione) { vm.apriArticolo(r) } }
                            Filo()
                        }
                    }
                    item("scheda") {
                        Text("Raccolto il ${dataOra(d.raccolto)} · articolo n. ${a.id}", Modifier.padding(18.dp).navigationBarsPadding(), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                    }
                }
            }
        }
    }
    cancella?.let { f -> Dialogo("Eliminare?", { cancella = null }, "Elimina", onConferma = { cancella = null; f() }) { Text("Si elimina dal server, per tutti. Non si può annullare.") } }
}

@Composable
fun SchedaNota(vm: Rssintel, n: Annotazione, modifier: Modifier = Modifier, modifica: (() -> Unit)?, elimina: (() -> Unit)?) {
    val t = LocalTema.current
    Scheda(modifier) {
        if (n.citazione.isNotEmpty()) {
            Row(Modifier.height(IntrinsicSize.Min).padding(bottom = 8.dp)) {
                Box(Modifier.width(3.dp).fillMaxHeight().background(t.timbro))
                Text(n.citazione, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue, fontStyle = FontStyle.Italic)
            }
        }
        SelectionContainer { Text(n.nota) }
        if (n.tag.isNotEmpty()) FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp)) {
            n.tag.forEach { g -> Text("#$g", Modifier.clickable { vm.caricaAnnotazioni(g, ""); vm.apri(Schermata.Annotazioni(g)) }.padding(vertical = 6.dp), color = t.accento, style = MaterialTheme.typography.bodySmall) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(n.autore + " · " + quando(n.creata) + (if (n.modificata != null) " (modificata)" else ""), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = t.tenue)
            if (n.mia && modifica != null) Icona(Icons.Outlined.Edit, "Modifica l'annotazione", colore = t.tenue, onClick = modifica)
            if (n.mia && elimina != null) Icona(Icons.Outlined.DeleteOutline, "Elimina l'annotazione", colore = t.tenue, onClick = elimina)
        }
    }
}

@Composable
private fun DialogoNota(vm: Rssintel, articolo: Int, b: BozzaNota, chiudi: () -> Unit) {
    var nota by remember { mutableStateOf(b.nota) }
    var citazione by remember { mutableStateOf(b.citazione) }
    var tag by remember { mutableStateOf("") }
    Dialogo(if (b.id == null) "Nuova annotazione" else "Modifica l'annotazione", chiudi, "Salva", nota.isNotBlank(), { vm.annota(articolo, b.id, nota.trim(), citazione.trim(), tag, chiudi) }) {
        Column(Modifier.heightIn(max = 440.dp).then(Modifier)) {
            if (b.citazione.isNotEmpty()) { Campo(citazione, { citazione = it }, "Citazione", Modifier.heightIn(max = 150.dp), righe = 3); Spacer(Modifier.height(8.dp)) }
            Campo(nota, { nota = it }, "Nota", Modifier.heightIn(max = 200.dp), righe = 3)
            if (b.id == null) { Spacer(Modifier.height(8.dp)); Campo(tag, { tag = it }, "Tag", aiuto = "separati da virgola") }
        }
    }
}

@Composable
fun DialogoAspetto(chiudi: () -> Unit) {
    val ctx = LocalContext.current
    Dialogo("Testo degli articoli", chiudi, null, annulla = "Chiudi") {
        listOf("macchina" to "A macchina (IBM Plex Mono)", "grazie" to "Con le grazie", "lineare" to "Lineare").forEach { (k, n) ->
            Scelta(n, null, Preferenze.carattere == k) { Preferenze.carattere(ctx, k) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icona(Icons.Outlined.TextDecrease, "Più piccolo", attiva = Preferenze.corpo > 12f) { Preferenze.corpo(ctx, Preferenze.corpo - 1) }
            Text("${Preferenze.corpo.toInt()} punti", Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Icona(Icons.Outlined.TextIncrease, "Più grande", attiva = Preferenze.corpo < 26f) { Preferenze.corpo(ctx, Preferenze.corpo + 1) }
        }
        Text("Una notizia letta bene è metà del lavoro.", style = TextStyle(fontFamily = famigliaTesto(Preferenze.carattere), fontSize = Preferenze.corpo.sp, lineHeight = (Preferenze.corpo * 1.55f).sp))
    }
}
