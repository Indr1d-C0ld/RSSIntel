package io.github.indr1dc0ld.rssintel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/* ------------------------------------------------------------------ preferiti */

@Composable
fun SchermataPreferiti(vm: Rssintel) {
    val c = vm.preferiti
    var azioni by remember { mutableStateOf<Articolo?>(null) }
    LaunchedEffect(Unit) { vm.caricaPreferiti() }
    Column {
        Testata("Preferiti", sotto = c.dati()?.size?.takeIf { it > 0 }?.let { quanti(it, "articolo", "articoli") })
        FasciaCopia(c.salvata())
        Tirabile(vm, { vm.caricaPreferiti() }) {
            Esito(c, { vm.caricaPreferiti() }) { elenco ->
                LazyColumn(Modifier.fillMaxSize(), statoElenco(vm)) {
                    if (elenco.isEmpty()) item { Vuoto("Nessun preferito", "Tocca la stella in un articolo per ritrovarlo qui, sul portale e nel bot.", Icons.Outlined.StarBorder) }
                    items(elenco, key = { it.id }) { a -> Column(Modifier.animateItem()) { RigaArticolo(a, vm.sessione, onLungo = { azioni = a }) { vm.apriArticolo(a, elenco) }; Filo() } }
                }
            }
        }
    }
    azioni?.let { a ->
        var nota by remember(a.id) { mutableStateOf(a.nota) }
        Dialogo(a.titolo, { azioni = null }, "Salva la nota", onConferma = { azioni = null; vm.preferito(a, true, nota.trim()) }) {
            Campo(nota, { nota = it }, "Nota", righe = 2)
            Spacer(Modifier.height(12.dp))
            Tasto("Togli dai preferiti", icona = Icons.Outlined.DeleteOutline) { azioni = null; vm.preferito(a, false) }
        }
    }
}

/* ------------------------------------------------------------------ altro */

@Composable
fun SchermataAltro(vm: Rssintel) {
    val t = LocalTema.current
    val s = vm.sessione
    Column {
        Testata("Altro")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(12.dp)) {
            Scheda(strisciata = true) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s?.utente ?: Preferenze.utente(LocalContext.current), style = MaterialTheme.typography.headlineSmall)
                        Text(vm.api.server.substringAfter("://"), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                    }
                    if (s != null) Timbro(when (s.ruolo) { "admin" -> "amministratore"; "collaborator" -> "collaboratore"; else -> "lettore" })
                }
            }
            Scheda(interno = 0.dp) {
                VoceMenu(Icons.Outlined.NotificationsActive, "Ricerche e allerte", "che cosa tenere d'occhio e come farsi avvisare") { vm.apri(Schermata.Allerte) }
                VoceMenu(Icons.Outlined.Schedule, "In ordine di tempo", "giorno, settimana o mese, per fonte o categoria") { vm.apri(Schermata.Cronologia(java.time.LocalDate.now().toString())) }
                VoceMenu(Icons.Outlined.EditNote, "Annotazioni", "note, citazioni e tag") { vm.caricaAnnotazioni("", ""); vm.apri(Schermata.Annotazioni()) }
                VoceMenu(Icons.Outlined.BarChart, "Numeri", "quanto si raccoglie, da chi, quando") { vm.apri(Schermata.Numeri) }
                if (s?.admin == true) VoceMenu(Icons.Outlined.RssFeed, "Fonti", "aggiungere, accendere, classificare") { vm.apri(Schermata.Fonti) }
                VoceMenu(Icons.Outlined.Settings, "Impostazioni", "tema, notifiche, dispositivi, archivio", ultima = true) { vm.apri(Schermata.Impostazioni) }
            }
            if (s?.apk != null && versioneMaggiore(s.apk, BuildConfig.VERSION_NAME)) SchedaAggiornamento(vm, s.apk)
            Text("RSSIntel per Android ${BuildConfig.VERSION_NAME}", Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
    }
}

@Composable
private fun VoceMenu(i: ImageVector, titolo: String, sotto: String, ultima: Boolean = false, onClick: () -> Unit) {
    val t = LocalTema.current
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(i, null, tint = t.accento)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(titolo, style = MaterialTheme.typography.titleMedium); Text(sotto, style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
        Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = t.tenue)
    }
    if (!ultima) Filo()
}

@Composable
private fun SchedaAggiornamento(vm: Rssintel, versione: String) {
    val ctx = LocalContext.current
    Scheda(strisciata = true) {
        Text("È uscita la versione $versione", style = MaterialTheme.typography.titleMedium)
        Text("Si scarica dal tuo server; la installa Android, che controlla che la firma sia la stessa.", Modifier.padding(top = 4.dp, bottom = 10.dp), style = MaterialTheme.typography.bodySmall, color = LocalTema.current.tenue)
        Tasto(if (vm.scaricaApk) "Scarico…" else "Scarica e installa", icona = Icons.Outlined.SystemUpdate, pieno = true, attivo = !vm.scaricaApk) {
            vm.aggiornamento(versione) { f ->
                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".file", f)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }
    }
}

/* ------------------------------------------------------------------ annotazioni */

@Composable
fun SchermataAnnotazioni(vm: Rssintel, s: Schermata.Annotazioni) {
    val t = LocalTema.current
    val c = vm.annotazioni
    var testo by remember { mutableStateOf(vm.testoNote) }
    LaunchedEffect(s.chiave) { vm.caricaAnnotazioni(s.tag.ifEmpty { vm.tagNote }, vm.testoNote) }
    LaunchedEffect(testo) { if (testo != vm.testoNote) { delay(400); vm.caricaAnnotazioni(testo = testo) } }
    Column {
        Testata("Annotazioni", { vm.indietro() }, vm.tagNote.takeIf { it.isNotEmpty() }?.let { "#$it" })
        FasciaCopia(c.salvata())
        Column(Modifier.background(t.cartaScura).padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
            Campo(testo, { testo = it }, "Cerca nelle annotazioni", testa = { Icon(Icons.Outlined.Search, null, tint = t.tenue) },
                coda = { if (testo.isNotEmpty()) Icona(Icons.Outlined.Close, "Cancella") { testo = "" } })
            val tag = c.dati()?.tag.orEmpty()
            if (tag.isNotEmpty() || vm.tagNote.isNotEmpty()) FilaScorrevole {
                if (vm.tagNote.isNotEmpty()) Gettone("#${vm.tagNote}", true, icona = Icons.Outlined.Close) { vm.caricaAnnotazioni(tag = "") }
                tag.filter { it.first != vm.tagNote }.forEach { (n, q) -> Gettone("#$n  $q", false) { vm.caricaAnnotazioni(tag = n) } }
            }
        }
        HorizontalDivider(color = t.bordoForte)
        Tirabile(vm, { vm.caricaAnnotazioni() }) {
            Esito(c, { vm.caricaAnnotazioni() }) { x ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = marginiSopra(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (x.note.isEmpty()) item { Vuoto("Nessuna annotazione", if (vm.tagNote.isEmpty() && testo.isEmpty()) "In un articolo tocca un paragrafo e scegli «Annota»." else "Prova con un altro tag o un'altra parola.", Icons.Outlined.EditNote) }
                    items(x.note, key = { it.id }) { n ->
                        Column {
                            n.articolo?.let { a -> Text(a.titolo, Modifier.fillMaxWidth().clickable { vm.apriArticolo(a) }.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall, color = t.accento, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            SchedaNota(vm, n, modifica = null, elimina = null)
                        }
                    }
                }
            }
        }
    }
}

/* ------------------------------------------------------------------ numeri */

@Composable
fun SchermataNumeri(vm: Rssintel) {
    val t = LocalTema.current
    val c = vm.numeri
    LaunchedEffect(Unit) { vm.caricaNumeri() }
    Column {
        Testata("Numeri", { vm.indietro() })
        FasciaCopia(c.salvata())
        Tirabile(vm, { vm.caricaNumeri() }) {
            Esito(c, { vm.caricaNumeri() }) { n ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = marginiSopra(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Scheda(strisciata = true) {
                            Text(numero(n.articoli), style = MaterialTheme.typography.displayMedium)
                            Text("articoli in archivio dal ${soloData(n.primo)}", color = t.tenue)
                            Spacer(Modifier.height(12.dp))
                            listOf(listOf("nelle ultime 24 ore" to numero(n.giorno), "negli ultimi 7 giorni" to numero(n.settimana)),
                                listOf("fonti" to numero(n.fonti), "ricerche salvate" to numero(n.ricerche)),
                                listOf("annotazioni" to numero(n.note), "preferiti" to numero(n.preferiti)),
                                listOf("catture" to numero(n.catture), "database" to mega(n.db))).forEach { riga ->
                                Row(Modifier.padding(vertical = 5.dp)) { riga.forEach { (k, v) -> Column(Modifier.weight(1f)) { Text(v, style = MaterialTheme.typography.titleLarge); Text(k, style = MaterialTheme.typography.bodySmall, color = t.tenue) } } }
                            }
                        }
                    }
                    item { Scheda { Titoletto("Articoli al giorno, ultimi 30 giorni"); Colonne(n.perGiorno) } }
                    item { Scheda { Titoletto("Articoli al mese, ultimi 12 mesi"); Colonne(n.perMese) } }
                    item { Scheda { Titoletto("Articoli per fonte"); Barre(n.perFonte) } }
                }
            }
        }
    }
}

/** Colonne di una sola serie: si tocca o si trascina per leggere il valore; senza tocco, il massimo e l'ultimo. */
@Composable
private fun Colonne(d: List<Barra>) {
    val t = LocalTema.current
    if (d.isEmpty()) { Text("Ancora niente.", color = t.tenue); return }
    var scelta by remember(d) { mutableIntStateOf(-1) }
    val max = d.maxOf { it.n }.coerceAtLeast(1)
    val b = d.getOrNull(scelta)
    Text(if (b != null) "${b.etichetta}: ${quanti(b.n, "articolo", "articoli")}" else "Massimo: ${numero(max)} (${d.first { it.n == max }.etichetta})",
        style = MaterialTheme.typography.bodyMedium, fontWeight = if (b != null) FontWeight.SemiBold else FontWeight.Normal, color = if (b != null) t.inchiostro else t.tenue)
    Spacer(Modifier.height(8.dp))
    fun indice(x: Float, l: Int) = (x / l * d.size).toInt().coerceIn(d.indices)
    Canvas(Modifier.fillMaxWidth().height(140.dp).semantics { contentDescription = d.joinToString("; ") { "${it.etichetta}: ${it.n}" } }
        .pointerInput(d) { detectTapGestures { o -> val i = indice(o.x, size.width); scelta = if (scelta == i) -1 else i } }) {
        val passo = size.width / d.size; val largo = (passo - 2.dp.toPx()).coerceAtMost(24.dp.toPx()); val r = CornerRadius(4.dp.toPx().coerceAtMost(largo / 2))
        for (k in 1..2) drawLine(t.bordo, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1f)
        d.forEachIndexed { i, x ->
            val h = size.height * x.n / max; val sx = i * passo + (passo - largo) / 2
            if (h > 0) drawPath(Path().apply { addRoundRect(RoundRect(sx, size.height - h, sx + largo, size.height, topLeftCornerRadius = r, topRightCornerRadius = r)) },
                t.accento.copy(alpha = if (scelta < 0 || scelta == i) 1f else .4f))
        }
        drawLine(t.bordoForte, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
    }
    Row(Modifier.padding(top = 4.dp)) {
        Text(d.first().etichetta, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = t.tenue); Text(d.last().etichetta, style = MaterialTheme.typography.labelSmall, color = t.tenue)
    }
}

@Composable
private fun Barre(d: List<Barra>) {
    val t = LocalTema.current
    val max = d.maxOfOrNull { it.n }?.coerceAtLeast(1) ?: 1
    d.forEach { b ->
        Column(Modifier.padding(vertical = 5.dp).semantics(mergeDescendants = true) {}) {
            Row { Text(b.etichetta, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium); Text(numero(b.n), style = MaterialTheme.typography.bodyMedium) }
            Canvas(Modifier.fillMaxWidth().padding(top = 3.dp).height(8.dp)) {
                drawRect(t.bordo, Offset(0f, size.height - 1f), Size(size.width, 1f))
                val l = size.width * b.n / max; val r = CornerRadius(4.dp.toPx().coerceAtMost(l / 2))
                if (l > 0) drawPath(Path().apply { addRoundRect(RoundRect(0f, 0f, l, size.height, topRightCornerRadius = r, bottomRightCornerRadius = r)) }, t.accento)
            }
        }
    }
}

/* ------------------------------------------------------------------ fonti */

@Composable
fun SchermataFonti(vm: Rssintel) {
    val t = LocalTema.current
    val c = vm.fonti
    var nuova by remember { mutableStateOf(false) }
    var scelta by remember { mutableStateOf<FonteDettaglio?>(null) }
    LaunchedEffect(Unit) { vm.caricaFonti() }
    Column {
        Testata("Fonti", { vm.indietro() }, c.dati()?.let { "${it.count { f -> f.attiva }} accese su ${it.size}" }) { Icona(Icons.Outlined.Add, "Aggiungi una fonte") { nuova = true } }
        FasciaCopia(c.salvata())
        Tirabile(vm, { vm.caricaFonti() }) {
            Esito(c, { vm.caricaFonti() }) { elenco ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = marginiSopra(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(elenco, key = { it.id }) { f ->
                        Scheda(Modifier.animateItem(), onClick = { scelta = f }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.nome, style = MaterialTheme.typography.titleMedium, color = if (f.attiva) t.inchiostro else t.tenue)
                                    Text(dominio(f.url), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                                }
                                Switch(f.attiva, { vm.fonteAccesa(f, it) }, colors = SwitchDefaults.colors(checkedTrackColor = t.timbro, checkedThumbColor = t.suTimbro, uncheckedTrackColor = t.cartaScura, uncheckedThumbColor = t.tenue, uncheckedBorderColor = t.bordoForte))
                            }
                            FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
                                Timbro(vm.sessione?.categoria(f.categoria) ?: "non classificata")
                                f.grado?.let { Timbro("affidabilità $it") }
                            }
                            Text("${quanti(f.n, "articolo", "articoli")} · ultimo ${quando(f.ultimo)} · controllata ${quando(f.controllata)}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                            if (f.attiva && (f.errore.isNotEmpty() || f.stato >= 400)) Text(listOfNotNull(if (f.stato > 0) "HTTP ${f.stato}" else null, f.errore.ifEmpty { null }).joinToString(" · "), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = t.accento, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    item { Text("Per eliminare una fonte con i suoi articoli si usa il portale.", Modifier.padding(4.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue) }
                }
            }
        }
    }
    if (nuova) {
        var url by remember { mutableStateOf("https://") }
        Dialogo("Nuova fonte", { nuova = false }, "Aggiungi", url.length > 10, { vm.fonteNuova(url.trim()) { nuova = false } }) {
            Campo(url, { url = it }, "Indirizzo del feed RSS o Atom", tastiera = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Uri))
        }
    }
    scelta?.let { DialogoClassifica(vm, it) { scelta = null } }
}

@Composable
private fun DialogoClassifica(vm: Rssintel, f: FonteDettaglio, chiudi: () -> Unit) {
    val s = vm.sessione ?: return
    var cat by remember { mutableStateOf(f.categoria ?: "") }
    var grado by remember { mutableStateOf(f.grado ?: "") }
    var nota by remember { mutableStateOf(f.nota) }
    Dialogo(f.nome, chiudi, "Salva", onConferma = { vm.classifica(f, cat, grado, nota.trim(), chiudi) }) {
        Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
            Text(f.url, style = MaterialTheme.typography.bodySmall, color = LocalTema.current.tenue)
            Titoletto("Categoria", Modifier.padding(top = 8.dp))
            Scelta("non classificata", null, cat.isEmpty()) { cat = "" }
            s.categorie.forEach { c -> Scelta(c.nome, c.descr, cat == c.chiave) { cat = c.chiave } }
            Titoletto("Affidabilità", Modifier.padding(top = 8.dp))
            Scelta("non valutata", null, grado.isEmpty()) { grado = "" }
            s.gradi.forEach { g -> Scelta(g.chiave, g.descr, grado == g.chiave) { grado = g.chiave } }
            Spacer(Modifier.height(8.dp))
            Campo(nota, { nota = it }, "Nota sulla fonte", righe = 2)
        }
    }
}

/* ------------------------------------------------------------------ impostazioni */

@Composable
fun SchermataImpostazioni(vm: Rssintel) {
    val t = LocalTema.current
    val ctx = LocalContext.current
    var peso by remember { mutableLongStateOf(-1L) }
    var esci by remember { mutableStateOf(false) }
    var scollega by remember { mutableStateOf<Dispositivo?>(null) }
    var giro by remember { mutableIntStateOf(0) }   // rilegge gli interruttori dopo un cambio
    LaunchedEffect(giro) { peso = withContext(Dispatchers.IO) { Archivio.peso(ctx) } }
    LaunchedEffect(Unit) { vm.caricaDispositivi() }
    var permesso by remember { mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val chiedi = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permesso = it
        if (!it) vm.avviso("Le notifiche sono spente nelle impostazioni di Android.", "Apri") { ctx.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)) } }
    fun opzione(nome: String, si: Boolean) { Preferenze.si(ctx, nome, si, Unit); if (si && nome.startsWith("notifica") && !permesso) chiedi.launch(Manifest.permission.POST_NOTIFICATIONS); Sentinella.programma(ctx); giro++ }

    Column {
        Testata("Impostazioni", { vm.indietro() })
        LazyColumn(Modifier.fillMaxSize(), contentPadding = marginiSopra(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Scheda(strisciata = true) {
                    Titoletto("Tema")
                    Scelta("Quello del portale", "ora ${tavolozza(Preferenze.temaSito).nome}", Preferenze.tema == "sito") { Preferenze.tema(ctx, "sito") }
                    TEMI.forEach { x -> Scelta(x.nome, x.descr, Preferenze.tema == x.chiave, { Campione(x) }) { Preferenze.tema(ctx, x.chiave) } }
                }
            }
            item {
                Scheda {
                    Titoletto("Quando il telefono è in modalità scura")
                    Scelta("Lo stesso tema", null, Preferenze.temaNotte.isEmpty()) { Preferenze.temaNotte(ctx, "") }
                    TEMI.filter { it.scuro }.forEach { x -> Scelta(x.nome, x.descr, Preferenze.temaNotte == x.chiave, { Campione(x) }) { Preferenze.temaNotte(ctx, x.chiave) } }
                }
            }
            item {
                Scheda {
                    var aspetto by remember { mutableStateOf(false) }
                    Titoletto("Lettura")
                    Row(Modifier.fillMaxWidth().clickable { aspetto = true }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Testo degli articoli", style = MaterialTheme.typography.bodyLarge)
                            Text(when (Preferenze.carattere) { "grazie" -> "con le grazie"; "lineare" -> "lineare"; else -> "a macchina" } + ", ${Preferenze.corpo.toInt()} punti", style = MaterialTheme.typography.bodySmall, color = t.tenue)
                        }
                        Icon(Icons.Outlined.FormatSize, null, tint = t.tenue)
                    }
                    Interruttore("Aprire segna come vista", "una segnalazione aperta non conta più fra le nuove", Preferenze.segnaAprendo) { Preferenze.segnaAprendo(ctx, it) }
                    if (aspetto) DialogoAspetto { aspetto = false }
                }
            }
            item {
                key(giro, permesso) {
                    Scheda {
                        Titoletto("Notifiche")
                        Interruttore("Allerte", "gli articoli nuovi delle tue ricerche, secondo il modo scelto per ognuna", permesso && Preferenze.si(ctx, "notifica_allerte", true)) { opzione("notifica_allerte", it) }
                        if (vm.sessione?.admin == true) Interruttore("Fonti in difficoltà", "un feed che dà errore o tace da troppo", permesso && Preferenze.si(ctx, "notifica_fonti", true)) { opzione("notifica_fonti", it) }
                        Titoletto("Ogni quanto controllare", Modifier.padding(top = 8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(15 to "15 min", 30 to "30 min", 60 to "1 ora", 180 to "3 ore").forEach { (m, n) ->
                                Gettone(n, Preferenze.minuti(ctx) == m) { Preferenze.minuti(ctx, m); Sentinella.programma(ctx); giro++ }
                            }
                        }
                        Text("Android può ritardare i controlli per risparmiare batteria.", style = MaterialTheme.typography.bodySmall, color = t.tenue)
                    }
                }
            }
            item {
                key(giro) {
                    Scheda {
                        Titoletto("Fuori rete")
                        Interruttore("Scarica da solo il bollettino di oggi", "solo con reti senza limiti di traffico", Preferenze.si(ctx, "fuori_rete", false)) { opzione("fuori_rete", it) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Sul telefono: " + if (peso < 0) "…" else mega(peso), Modifier.weight(1f), color = t.tenue)
                            TextButton({ Archivio.svuota(ctx); giro++; vm.avviso("Copie eliminate dal telefono.") }, enabled = peso > 0) { Text("Svuota") }
                        }
                    }
                }
            }
            item {
                Scheda {
                    Titoletto("Dispositivi collegati")
                    when (val d = vm.dispositivi) {
                        is Carico.Attesa -> Text("…", color = t.tenue)
                        is Carico.Guasto -> Text(d.messaggio, color = t.tenue)
                        is Carico.Pronto -> d.v.forEach { x ->
                            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(x.nome.ifEmpty { "Dispositivo" }, fontWeight = FontWeight.SemiBold)
                                    Text((if (x.questo) "questo telefono" else "visto ${quando(x.visto)}") + " · collegato il ${soloData(x.creato)}" + (if (x.versione.isNotEmpty()) " · app ${x.versione}" else ""), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                                }
                                if (!x.questo) TextButton({ scollega = x }) { Text("Scollega") }
                            }
                        }
                    }
                }
            }
            vm.sessione?.apk?.let { v -> if (versioneMaggiore(v, BuildConfig.VERSION_NAME)) item { SchedaAggiornamento(vm, v) } }
            item {
                Column {
                    Tasto("Esci da questo telefono", icona = Icons.Outlined.Logout) { esci = true }
                    Text("RSSIntel per Android ${BuildConfig.VERSION_NAME} · GPL-3.0", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                }
            }
        }
    }
    if (esci) Dialogo("Uscire?", { esci = false }, "Esci", onConferma = { esci = false; vm.esci() }) {
        Text("Il gettone di questo telefono viene revocato e le copie per leggere fuori rete si cancellano. Sul portale non cambia niente.")
    }
    scollega?.let { d -> Dialogo("Scollegare «${d.nome}»?", { scollega = null }, "Scollega", onConferma = { scollega = null; vm.scollega(d) }) { Text("Su quel dispositivo l'app chiederà di nuovo la password.") } }
}

/** Il campione di un tema: carta, pannello, timbro. */
@Composable
private fun Campione(x: Tavolozza) {
    Row(Modifier.border(1.dp, LocalTema.current.bordoForte)) { listOf(x.carta, x.pannello, x.inchiostro, x.timbro).forEach { Box(Modifier.size(14.dp, 24.dp).background(it)) } }
}
