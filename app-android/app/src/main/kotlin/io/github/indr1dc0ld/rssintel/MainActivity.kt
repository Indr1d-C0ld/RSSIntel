package io.github.indr1dc0ld.rssintel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity() {
    private val vm: Rssintel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) intent?.let { vm.intento(it) }
        setContent {
            val t = temaAttivo(isSystemInDarkTheme())
            LaunchedEffect(t) {
                WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = !t.scuro; isAppearanceLightNavigationBars = !t.scuro }
            }
            RssintelTema(t) {
                Surface(Modifier.fillMaxSize(), color = t.carta) { if (vm.collegato) Impalcatura(vm) else Accesso(vm) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); vm.intento(intent) }
    override fun onResume() { super.onResume(); inPrimoPiano = true; vm.risveglio() }
    override fun onPause() { inPrimoPiano = false; super.onPause() }

    companion object { @Volatile var inPrimoPiano = false }
}

private val Scheda.icona: ImageVector get() = when (this) {
    Scheda.OGGI -> Icons.Outlined.Newspaper; Scheda.CERCA -> Icons.Outlined.Search; Scheda.NOVITA -> Icons.Outlined.NotificationsActive
    Scheda.PREFERITI -> Icons.Outlined.StarBorder; Scheda.ALTRO -> Icons.Outlined.FolderOpen
}

/** Barra delle schede, avvisi e contenuto. Oltre gli 840 dp le schede vanno di lato e l'articolo si legge accanto all'elenco. */
@Composable
private fun Impalcatura(vm: Rssintel) {
    val t = LocalTema.current
    val avvisi = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        for (a in vm.avvisi) {
            avvisi.currentSnackbarData?.dismiss()
            if (avvisi.showSnackbar(a.testo, a.azione, duration = if (a.azione == null) SnackbarDuration.Short else SnackbarDuration.Long) == SnackbarResult.ActionPerformed) a.esegui?.invoke()
        }
    }
    ChiediNotifiche(vm)
    BackHandler(vm.pila.isNotEmpty() || vm.scheda != Scheda.OGGI) { vm.indietro() }
    val stati = rememberSaveableStateHolder()

    BoxWithConstraints(Modifier.fillMaxSize().carta(t)) {
        val largo = maxWidth >= 840.dp
        val cima = vm.pila.lastOrNull()
        val barra = cima == null || largo
        Row(Modifier.fillMaxSize()) {
            if (largo) NavigationRail(containerColor = t.cartaScura, contentColor = t.inchiostro) {
                Spacer(Modifier.weight(1f))
                Scheda.entries.forEach { s ->
                    NavigationRailItem(vm.scheda == s, { vm.vai(s) }, { IconaScheda(s, vm.nuove) }, label = { Text(s.nome, maxLines = 1) },
                        colors = NavigationRailItemDefaults.colors(selectedIconColor = t.accento, selectedTextColor = t.accento, indicatorColor = t.timbroChiaro, unselectedIconColor = t.tenue, unselectedTextColor = t.tenue))
                }
                Spacer(Modifier.weight(1f))
            }
            Column(Modifier.weight(1f)) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (largo && cima is Schermata.Articolo) {
                        // Due pannelli: a sinistra cio' che c'era sotto l'articolo.
                        val sotto = vm.pila.dropLast(1).lastOrNull { it !is Schermata.Articolo }
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(.42f)) { Contenuto(vm, sotto, stati) }
                            VerticalDivider(color = t.bordoForte)
                            Box(Modifier.weight(.58f)) { Contenuto(vm, cima, stati) }
                        }
                    } else Contenuto(vm, cima, stati)
                    SnackbarHost(avvisi, Modifier.align(Alignment.BottomCenter).then(if (barra && !largo) Modifier else Modifier.navigationBarsPadding()))
                }
                if (barra && !largo) {
                    HorizontalDivider(color = t.bordoForte)
                    NavigationBar(containerColor = t.cartaScura, contentColor = t.inchiostro) {
                        Scheda.entries.forEach { s ->
                            NavigationBarItem(vm.scheda == s, { vm.vai(s) }, { IconaScheda(s, vm.nuove) }, label = { Text(s.nome, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(selectedIconColor = t.accento, selectedTextColor = t.accento, indicatorColor = t.timbroChiaro, unselectedIconColor = t.tenue, unselectedTextColor = t.tenue))
                        }
                    }
                }
            }
        }
    }
}

/** Il permesso delle notifiche si chiede una volta sola, quando c'e' davvero un'allerta che le manderebbe. */
@Composable
private fun ChiediNotifiche(vm: Rssintel) {
    if (Build.VERSION.SDK_INT < 33) return
    val ctx = LocalContext.current
    val chiedi = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val serve = vm.nuove > 0 || vm.salvate.dati()?.any { it.accesa } == true
    LaunchedEffect(serve) {
        if (!serve || Preferenze.si(ctx, "chiesto", false)) return@LaunchedEffect
        Preferenze.si(ctx, "chiesto", true, Unit)
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) chiedi.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
private fun IconaScheda(s: Scheda, nuove: Int) {
    val t = LocalTema.current
    BadgedBox({ if (s == Scheda.NOVITA && nuove > 0) Badge(containerColor = t.timbro, contentColor = t.suTimbro) { Text(if (nuove > 99) "99+" else "$nuove") } }) {
        Icon(s.icona, null)
    }
}

@Composable
private fun Contenuto(vm: Rssintel, s: Schermata?, stati: androidx.compose.runtime.saveable.SaveableStateHolder) {
    val chiave = s?.chiave ?: "scheda-${vm.scheda}"
    stati.SaveableStateProvider(chiave) {
        Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 900.dp).fillMaxSize()) {
                when (s) {
                    null -> when (vm.scheda) {
                        Scheda.OGGI -> SchermataBollettino(vm)
                        Scheda.CERCA -> SchermataRicerca(vm)
                        Scheda.NOVITA -> SchermataNovita(vm)
                        Scheda.PREFERITI -> SchermataPreferiti(vm)
                        Scheda.ALTRO -> SchermataAltro(vm)
                    }
                    is Schermata.Cronologia -> SchermataCronologia(vm, s)
                    is Schermata.Articolo -> SchermataArticolo(vm, s)
                    is Schermata.VistaCattura -> SchermataCattura(vm, s)
                    is Schermata.Allerte -> SchermataAllerte(vm)
                    is Schermata.Annotazioni -> SchermataAnnotazioni(vm, s)
                    is Schermata.Numeri -> SchermataNumeri(vm)
                    is Schermata.Fonti -> SchermataFonti(vm)
                    is Schermata.Impostazioni -> SchermataImpostazioni(vm)
                }
            }
        }
    }
}

/** L'accesso: indirizzo del portale, utente e password. La password va al server e non resta sul telefono. */
@Composable
private fun Accesso(vm: Rssintel) {
    val t = LocalTema.current
    val ctx = LocalContext.current
    var server by rememberSaveable { mutableStateOf(Preferenze.server(ctx)) }
    var utente by rememberSaveable { mutableStateOf(Preferenze.utente(ctx)) }
    var password by remember { mutableStateOf("") }
    var mostra by remember { mutableStateOf(false) }
    val inCorso = vm.accesso == ""
    val pronto = server.isNotBlank() && utente.isNotBlank() && password.isNotEmpty() && !inCorso
    val entra = { if (pronto) vm.accedi(server, utente, password) }
    Box(Modifier.fillMaxSize().carta(t).safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()), Alignment.Center) {
        Scheda(Modifier.padding(20.dp).widthIn(max = 460.dp), strisciata = true, interno = 20.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("RSSIntel", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge, letterSpacing = if (t.macchina) .04.em else 0.em)
                Timbro("riservato", pieno = true)
            }
            Text("Le fonti, le allerte e l'archivio del tuo portale RSSIntel.", Modifier.padding(top = 6.dp, bottom = 16.dp), color = t.tenue)
            Campo(server, { server = it }, "Indirizzo del portale", aiuto = "Per esempio https://esempio.org/rssintel",
                tastiera = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Uri, ImeAction.Next))
            Spacer(Modifier.height(8.dp))
            Campo(utente, { utente = it }, "Utente", Modifier.semantics { contentType = ContentType.Username },
                tastiera = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Text, ImeAction.Next))
            Spacer(Modifier.height(8.dp))
            Campo(password, { password = it }, "Password", Modifier.semantics { contentType = ContentType.Password },
                tastiera = KeyboardOptions(KeyboardCapitalization.None, false, KeyboardType.Password, ImeAction.Go), azioni = KeyboardActions(onGo = { entra() }),
                trasforma = if (mostra) VisualTransformation.None else PasswordVisualTransformation(),
                coda = { Icona(if (mostra) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (mostra) "Nascondi la password" else "Mostra la password") { mostra = !mostra } })
            vm.accesso?.takeIf { it.isNotEmpty() }?.let { Text(it, Modifier.padding(top = 12.dp), color = t.accento, style = MaterialTheme.typography.bodyMedium) }
            Spacer(Modifier.height(18.dp))
            Tasto(if (inCorso) "Un momento…" else "Entra", Modifier.fillMaxWidth(), pieno = true, attivo = pronto) { entra() }
            Text("Si entra con l'utente del portale. La password non resta sul telefono: il server rilascia un gettone per questo dispositivo, che puoi revocare dal tuo profilo.",
                Modifier.padding(top = 14.dp), style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
    }
}
