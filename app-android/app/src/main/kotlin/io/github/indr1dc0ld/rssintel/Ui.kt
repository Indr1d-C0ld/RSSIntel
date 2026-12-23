package io.github.indr1dc0ld.rssintel

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/* ------------------------------------------------------------------ mattoni */

/** Le etichette d'ufficio: maiuscole nei temi a macchina, normali in «neutro». */
@Composable
fun etichetta(s: String): String = if (LocalTema.current.macchina) s.uppercase() else s

/** La testata di una schermata: titolo, eventuale freccia indietro, azioni a destra. */
@Composable
fun Testata(titolo: String, indietro: (() -> Unit)? = null, sotto: String? = null, azioni: @Composable RowScope.() -> Unit = {}) {
    val t = LocalTema.current
    Column(Modifier.fillMaxWidth().background(t.cartaScura).striscia(t).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = if (indietro == null) 16.dp else 4.dp, end = 4.dp, top = 5.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (indietro != null) Icona(Icons.AutoMirrored.Outlined.ArrowBack, "Indietro", onClick = indietro)
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(etichetta(titolo), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    letterSpacing = if (t.macchina) .06.em else 0.em, modifier = Modifier.semantics { heading() })
                if (!sotto.isNullOrEmpty()) Text(sotto, style = MaterialTheme.typography.bodySmall, color = t.tenue, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            azioni()
        }
        HorizontalDivider(color = t.bordoForte)
    }
}

@Composable
fun Icona(i: ImageVector, descr: String, modifier: Modifier = Modifier, attiva: Boolean = true, colore: Color = Color.Unspecified, onClick: () -> Unit) {
    IconButton(onClick, modifier, enabled = attiva) {
        Icon(i, descr, tint = if (!attiva) LocalTema.current.tenue.copy(alpha = .45f) else if (colore == Color.Unspecified) LocalContentColor.current else colore)
    }
}

/** Una scheda del fascicolo: pannello bordato, con la striscia in cima quando e' un capitolo. */
@Composable
fun Scheda(modifier: Modifier = Modifier, strisciata: Boolean = false, interno: Dp = 14.dp, onClick: (() -> Unit)? = null, contenuto: @Composable ColumnScope.() -> Unit) {
    val t = LocalTema.current
    val forma = RoundedCornerShape(t.raggio.dp)
    Column(modifier.fillMaxWidth().clip(forma).background(t.pannello).border(1.dp, t.bordo, forma)
        .then(if (strisciata) Modifier.striscia(t) else Modifier)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(interno).padding(top = if (strisciata && t.striscia != null) 4.dp else 0.dp), content = contenuto)
}

/** Un timbro: categoria, grado di affidabilita', stato. */
@Composable
fun Timbro(testo: String, modifier: Modifier = Modifier, pieno: Boolean = false, colore: Color = LocalTema.current.accento) {
    val t = LocalTema.current
    val forma = RoundedCornerShape(if (t.raggio > 0) 4.dp else 0.dp)
    Text(etichetta(testo), modifier.clip(forma).background(if (pieno) t.timbro else Color.Transparent)
        .border(1.dp, if (pieno) t.timbro else colore.copy(alpha = .75f), forma).padding(horizontal = 5.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, maxLines = 1,
        letterSpacing = if (t.macchina) .06.em else 0.em, color = if (pieno) t.suTimbro else colore)
}

@Composable
fun Tasto(testo: String, modifier: Modifier = Modifier, icona: ImageVector? = null, pieno: Boolean = false, attivo: Boolean = true, onClick: () -> Unit) {
    val t = LocalTema.current
    val interno: @Composable RowScope.() -> Unit = {
        if (icona != null) { Icon(icona, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(etichetta(testo), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    val spazi = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
    if (pieno) Button(onClick, modifier, attivo, contentPadding = spazi, shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.buttonColors(containerColor = t.timbro, contentColor = t.suTimbro), content = interno)
    else OutlinedButton(onClick, modifier, attivo, contentPadding = spazi, shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, if (attivo) t.bordoForte else t.bordo),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = t.inchiostro), content = interno)
}

/** Un filtro a gettone; il «selezionato» si legge anche senza colore (bordo, grassetto, stato per TalkBack). */
@Composable
fun Gettone(testo: String, acceso: Boolean, modifier: Modifier = Modifier, icona: ImageVector? = null, onClick: () -> Unit) {
    val t = LocalTema.current
    FilterChip(acceso, onClick, { Text(testo, maxLines = 1, fontWeight = if (acceso) FontWeight.SemiBold else FontWeight.Normal) }, modifier,
        leadingIcon = icona?.let { { Icon(it, null, Modifier.size(16.dp)) } }, shape = MaterialTheme.shapes.small,
        colors = FilterChipDefaults.filterChipColors(containerColor = t.pannello, labelColor = t.inchiostro, iconColor = t.tenue,
            selectedContainerColor = t.timbroChiaro, selectedLabelColor = t.accento, selectedLeadingIconColor = t.accento),
        border = FilterChipDefaults.filterChipBorder(true, acceso, borderColor = t.bordo, selectedBorderColor = t.accento, selectedBorderWidth = 1.dp))
}

@Composable
fun FilaScorrevole(modifier: Modifier = Modifier, contenuto: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp), Alignment.CenterVertically, contenuto)

@Composable
fun Campo(valore: String, onCambia: (String) -> Unit, nome: String, modifier: Modifier = Modifier, righe: Int = 1, aiuto: String? = null,
          errore: Boolean = false, tastiera: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
          azioni: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
          coda: (@Composable () -> Unit)? = null, testa: (@Composable () -> Unit)? = null,
          trasforma: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None) {
    val t = LocalTema.current
    OutlinedTextField(valore, onCambia, modifier.fillMaxWidth(), label = { Text(nome) }, singleLine = righe == 1, minLines = righe, maxLines = maxOf(righe, 8).let { if (righe == 1) 1 else it },
        supportingText = aiuto?.let { { Text(it) } }, isError = errore, keyboardOptions = tastiera, keyboardActions = azioni,
        trailingIcon = coda, leadingIcon = testa, visualTransformation = trasforma, shape = MaterialTheme.shapes.small,
        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = t.pannello, unfocusedContainerColor = t.pannello, errorContainerColor = t.pannello,
            unfocusedBorderColor = t.bordoForte, focusedBorderColor = t.accento))
}

/** Un interruttore con titolo e spiegazione: si tocca tutta la riga. */
@Composable
fun Interruttore(titolo: String, sotto: String?, acceso: Boolean, attivo: Boolean = true, onCambia: (Boolean) -> Unit) {
    val t = LocalTema.current
    Row(Modifier.fillMaxWidth().clickable(enabled = attivo, role = Role.Switch) { onCambia(!acceso) }.padding(vertical = 8.dp)
        .semantics { stateDescription = if (acceso) "acceso" else "spento" }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(titolo, style = MaterialTheme.typography.bodyLarge)
            if (sotto != null) Text(sotto, style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
        Switch(acceso, null, enabled = attivo, colors = SwitchDefaults.colors(checkedTrackColor = t.timbro, checkedThumbColor = t.suTimbro,
            uncheckedTrackColor = t.cartaScura, uncheckedThumbColor = t.tenue, uncheckedBorderColor = t.bordoForte))
    }
}

/** Una scelta fra tante, una per riga. */
@Composable
fun Scelta(titolo: String, sotto: String?, scelta: Boolean, testa: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val t = LocalTema.current
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (scelta) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked, if (scelta) "scelto" else null, Modifier.size(20.dp),
            tint = if (scelta) t.accento else t.tenue)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(titolo, style = MaterialTheme.typography.bodyLarge, fontWeight = if (scelta) FontWeight.SemiBold else FontWeight.Normal)
            if (sotto != null) Text(sotto, style = MaterialTheme.typography.bodySmall, color = t.tenue)
        }
        testa?.invoke()
    }
}

@Composable
fun Titoletto(testo: String, modifier: Modifier = Modifier, coda: (@Composable RowScope.() -> Unit)? = null) {
    val t = LocalTema.current
    Row(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(etichetta(testo), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = t.accento,
            letterSpacing = if (t.macchina) .08.em else 0.em)
        coda?.invoke(this)
    }
}

/* ------------------------------------------------------------------ stati */

@Composable
fun Attesa(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(48.dp), Alignment.Center) {
    CircularProgressIndicator(Modifier.size(32.dp), color = LocalTema.current.accento, strokeWidth = 3.dp)
}

@Composable
fun Vuoto(titolo: String, testo: String = "", icona: ImageVector? = null, azione: String? = null, onClick: () -> Unit = {}) {
    val t = LocalTema.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (icona != null) { Icon(icona, null, Modifier.size(40.dp), tint = t.tenue); Spacer(Modifier.height(12.dp)) }
        Text(titolo, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (testo.isNotEmpty()) { Spacer(Modifier.height(6.dp)); Text(testo, style = MaterialTheme.typography.bodyMedium, color = t.tenue, textAlign = TextAlign.Center) }
        if (azione != null) { Spacer(Modifier.height(16.dp)); Tasto(azione, onClick = onClick) }
    }
}

/** La fascia «copia sul telefono»: si legge quello che c'era, e si vede di quando e'. */
@Composable
fun FasciaCopia(salvata: Long?) {
    if (salvata == null) return
    val t = LocalTema.current
    Row(Modifier.fillMaxWidth().background(t.timbroChiaro).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CloudOff, null, Modifier.size(16.dp), tint = t.accento)
        Spacer(Modifier.width(8.dp))
        Text("Server non raggiunto: copia di " + quando(salvata).let { if (it.first().isDigit() && it.length == 5) "oggi alle $it" else it },
            style = MaterialTheme.typography.bodySmall, color = t.accento)
    }
}

/** Il contenuto di un [Carico]: attesa, errore con «Riprova», o i dati (con la fascia se sono la copia). */
@Composable
fun <T> Esito(c: Carico<T>, riprova: () -> Unit, contenuto: @Composable (T) -> Unit) {
    when (c) {
        is Carico.Attesa -> Attesa()
        is Carico.Guasto -> Vuoto(if (c.codice == "rete") "Nessun collegamento" else "Non riuscito", c.messaggio, Icons.Outlined.CloudOff, "Riprova", riprova)
        is Carico.Pronto -> contenuto(c.v)
    }
}

/* ------------------------------------------------------------------ righe d'articolo */

/** Lo snippet dell'indice: \u0002 e \u0003 racchiudono le parole trovate. */
fun conEvidenze(s: String, colore: Color, fondo: Color): AnnotatedString = buildAnnotatedString {
    var dentro = false
    for (pezzo in s.split(Regex("(?=[\\u0002\\u0003])"))) {
        val p = when { pezzo.startsWith('\u0002') -> { dentro = true; pezzo.drop(1) }; pezzo.startsWith('\u0003') -> { dentro = false; pezzo.drop(1) }; else -> pezzo }
        if (dentro) { pushStyle(SpanStyle(color = colore, background = fondo, fontWeight = FontWeight.SemiBold)); append(p); pop() } else append(p)
    }
}

/** Un articolo in elenco: titolo, fonte e ora, categoria e grado; attenuato se gia' aperto su questo telefono. */
@Composable
fun RigaArticolo(a: Articolo, s: Sessione?, conData: Boolean = true, conCategoria: Boolean = true, scelto: Boolean = false,
                 onLungo: (() -> Unit)? = null, onClick: () -> Unit) {
    val t = LocalTema.current
    val letto = a.id in Preferenze.letti
    Column(Modifier.fillMaxWidth().background(if (scelto) t.timbroChiaro else t.pannello)
        .combinedClickable(onLongClick = onLungo, onLongClickLabel = "Altre azioni", onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp)) {
        Text(a.titolo, style = MaterialTheme.typography.titleMedium, fontWeight = if (letto) FontWeight.Normal else FontWeight.SemiBold,
            color = if (letto) t.tenue else t.inchiostro, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (a.estratto.isNotEmpty()) Text(conEvidenze(a.estratto, t.accento, t.timbroChiaro), Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = t.tenue, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (a.nota.isNotEmpty()) Text("«${a.nota}»", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.padding(top = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(listOfNotNull(if (conData) quando(a.ora) else null, a.fonte).joinToString(" · "), Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodySmall, color = t.tenue, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (conCategoria) s?.categoria(a.categoria)?.let { Spacer(Modifier.width(8.dp)); Timbro(it + (a.grado?.let { g -> " · $g" } ?: "")) }
        }
    }
}

/** I margini di un elenco nelle schermate senza la barra delle schede: in fondo c'e' la barra dei gesti. */
@Composable
fun marginiSopra(): PaddingValues = PaddingValues(12.dp, 12.dp, 12.dp, 12.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())

@Composable
fun Filo() = HorizontalDivider(color = LocalTema.current.bordo)

/* ------------------------------------------------------------------ dialoghi */

@Composable
fun Dialogo(titolo: String, chiudi: () -> Unit, conferma: String?, attivo: Boolean = true, onConferma: () -> Unit = {}, annulla: String = "Annulla", contenuto: @Composable ColumnScope.() -> Unit) {
    val t = LocalTema.current
    AlertDialog(chiudi, containerColor = t.pannello, titleContentColor = t.inchiostro, textContentColor = t.inchiostro, shape = MaterialTheme.shapes.medium,
        title = { Text(titolo, style = MaterialTheme.typography.titleLarge) },
        text = { Column(content = contenuto) },
        confirmButton = { if (conferma != null) TextButton(onConferma, enabled = attivo) { Text(etichetta(conferma), color = if (attivo) t.accento else t.tenue) } },
        dismissButton = { TextButton(chiudi) { Text(etichetta(annulla), color = t.tenue) } })
}
