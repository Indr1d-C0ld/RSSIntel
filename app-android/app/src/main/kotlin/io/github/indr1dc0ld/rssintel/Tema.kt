package io.github.indr1dc0ld.rssintel

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/*
 * I sei temi del portale (webapp/style.css), con gli stessi colori, trame e bordi: il fascicolo
 * si riconosce sul telefono com'e' sullo schermo grande. Cambia solo cio' che serve a leggere su
 * un pannello piccolo: [accento] e' la versione del timbro abbastanza chiara da scriverci testo.
 */

enum class Trama { NESSUNA, PUNTINI, DIAGONALI, RIGHE, SCANSIONE }

data class Tavolozza(
    val chiave: String, val nome: String, val descr: String, val scuro: Boolean,
    val carta: Color, val cartaScura: Color, val pannello: Color, val inchiostro: Color, val tenue: Color,
    val timbro: Color, val timbroChiaro: Color, val bordo: Color, val bordoForte: Color,
    val accento: Color = timbro, val suTimbro: Color = Color.White,
    val trama: Trama = Trama.NESSUNA,
    /** Larghezza della tacca e passo della striscia in cima alle schede; null = niente striscia. */
    val striscia: Pair<Int, Int>? = null,
    val raggio: Int = 0, val macchina: Boolean = true,
)

private fun c(v: Long) = Color(0xFF000000 or v)

val TEMI: List<Tavolozza> = listOf(
    Tavolozza("dossier-vintage", "Dossier Vintage", "carta avorio e timbro rosso", false,
        c(0xf2e6d8), c(0xe2d4c2), c(0xfefaf2), c(0x2c2418), c(0x5c4f3a), c(0xb13b2d), c(0xf6e4e1), c(0xc9bbaa), c(0xa3927c),
        trama = Trama.PUNTINI, striscia = 10 to 20),
    Tavolozza("samizdat", "Samizdat", "copia clandestina a carta carbone", false,
        c(0xe7e4de), c(0xd7d3c9), c(0xf2f0ea), c(0x2a2733), c(0x5b5866), c(0x4c3f7a), c(0xe6e2f2), c(0xc3beb3), c(0x948d7c),
        trama = Trama.DIAGONALI, striscia = 4 to 9),
    Tavolozza("archivio-stato", "Archivio di Stato", "modulo protocollato, righe verdi", false,
        c(0xeee6cf), c(0xded1a7), c(0xf7f0dc), c(0x2a2a24), c(0x5b5644), c(0x1f5c52), c(0xdcece6), c(0xc7b98e), c(0x998a5c),
        trama = Trama.RIGHE, striscia = 14 to 16),
    Tavolozza("redacted", "Redacted", "scuro, omissis e barre nere", true,
        c(0x171410), c(0x0e0c09), c(0x1f1b14), c(0xe3d6a8), c(0x9c9172), c(0xc23b2e), c(0x3a1d1a), c(0x362f22), c(0x4d4330),
        accento = c(0xe8705f), striscia = 26 to 30),
    Tavolozza("telex", "Telex", "fosfori verdi da telescrivente", true,
        c(0x0a1410), c(0x050b08), c(0x0e1c15), c(0x8fe6ac), c(0x5fa378), c(0x39ff6a), c(0x123322), c(0x1d3a29), c(0x2c5940),
        suTimbro = c(0x05130a), trama = Trama.SCANSIONE, striscia = 6 to 11),
    Tavolozza("neutro", "Neutro", "chiaro, senza trame", false,
        c(0xffffff), c(0xf2f3f5), c(0xf7f7f8), c(0x1c1c1e), c(0x5f6672), c(0x2f6feb), c(0xe8f0fe), c(0xd9dade), c(0xb7b9c0),
        accento = c(0x2560d2), raggio = 6, macchina = false),
)

fun tavolozza(chiave: String): Tavolozza = TEMI.firstOrNull { it.chiave == chiave } ?: TEMI[0]

/** Il tema da mostrare: di notte quello scelto per la modalita' scura, altrimenti il proprio o quello del portale. */
fun temaAttivo(notte: Boolean): Tavolozza = tavolozza(
    if (notte && Preferenze.temaNotte.isNotEmpty()) Preferenze.temaNotte
    else if (Preferenze.tema == "sito") Preferenze.temaSito else Preferenze.tema)

val Plex = FontFamily(Font(R.font.ibm_plex_mono_regular), Font(R.font.ibm_plex_mono_semibold, FontWeight.SemiBold),
    Font(R.font.ibm_plex_mono_semibold, FontWeight.Bold))

fun famigliaTesto(k: String): FontFamily = when (k) { "grazie" -> FontFamily.Serif; "lineare" -> FontFamily.SansSerif; else -> Plex }

val LocalTema = staticCompositionLocalOf { TEMI[0] }

@Composable
fun RssintelTema(t: Tavolozza = temaAttivo(isSystemInDarkTheme()), contenuto: @Composable () -> Unit) {
    val schema = (if (t.scuro) darkColorScheme() else lightColorScheme()).copy(
        primary = t.accento, onPrimary = if (t.scuro && t.accento != t.timbro) t.carta else t.suTimbro,
        primaryContainer = t.timbroChiaro, onPrimaryContainer = t.accento,
        secondary = t.tenue, onSecondary = t.pannello, secondaryContainer = t.timbroChiaro, onSecondaryContainer = t.accento,
        tertiary = t.accento, onTertiary = t.suTimbro,
        background = t.carta, onBackground = t.inchiostro, surface = t.pannello, onSurface = t.inchiostro,
        surfaceVariant = t.cartaScura, onSurfaceVariant = t.tenue, surfaceTint = t.pannello,
        surfaceContainerLowest = t.pannello, surfaceContainerLow = t.pannello, surfaceContainer = t.pannello,
        surfaceContainerHigh = t.pannello, surfaceContainerHighest = t.cartaScura,
        outline = t.bordoForte, outlineVariant = t.bordo, error = t.accento, onError = t.suTimbro,
        inverseSurface = t.inchiostro, inverseOnSurface = t.pannello, inversePrimary = if (t.scuro) t.timbro else t.timbroChiaro,
    )
    val f = if (t.macchina) Plex else FontFamily.SansSerif
    fun s(sp: Int, riga: Int, peso: FontWeight = FontWeight.Normal, spazio: Double = 0.0) =
        TextStyle(fontFamily = f, fontSize = sp.sp, lineHeight = riga.sp, fontWeight = peso, letterSpacing = spazio.em)
    val tipi = Typography(
        displayLarge = s(40, 46, FontWeight.SemiBold), displayMedium = s(34, 40, FontWeight.SemiBold), displaySmall = s(28, 34, FontWeight.SemiBold),
        headlineLarge = s(26, 32, FontWeight.SemiBold), headlineMedium = s(22, 28, FontWeight.SemiBold), headlineSmall = s(19, 25, FontWeight.SemiBold),
        titleLarge = s(18, 24, FontWeight.SemiBold), titleMedium = s(15, 21, FontWeight.SemiBold), titleSmall = s(14, 19, FontWeight.SemiBold),
        bodyLarge = s(15, 22), bodyMedium = s(14, 20), bodySmall = s(12, 17),
        labelLarge = s(13, 18, FontWeight.SemiBold), labelMedium = s(12, 16), labelSmall = s(11, 14, FontWeight.Normal),
    )
    val r = RoundedCornerShape(t.raggio.dp)
    val forme = Shapes(extraSmall = r, small = r, medium = r, large = r, extraLarge = RoundedCornerShape((t.raggio * 2).dp))
    MaterialTheme(colorScheme = schema, typography = tipi, shapes = forme) {
        CompositionLocalProvider(LocalTema provides t, LocalContentColor provides t.inchiostro, content = contenuto)
    }
}

/** La trama della carta: un tassello ripetuto dallo shader, quindi un solo rettangolo da disegnare. */
fun Modifier.carta(t: Tavolozza): Modifier = background(t.carta).then(
    if (t.trama == Trama.NESSUNA) Modifier else Modifier.drawWithCache {
        val passo = when (t.trama) { Trama.PUNTINI -> 12; Trama.DIAGONALI -> 14; Trama.RIGHE -> 24; else -> 4 }
        val l = maxOf(2, (passo * density).toInt())
        val img = ImageBitmap(l, l)
        val cv = Canvas(img)
        val p = Paint().apply { isAntiAlias = true }
        val f = l.toFloat()
        when (t.trama) {
            Trama.PUNTINI -> { p.color = t.bordo.copy(alpha = .55f); cv.drawCircle(Offset(f / 2, f / 2), .8f * density, p) }
            Trama.DIAGONALI -> { p.color = t.bordo.copy(alpha = .45f); p.strokeWidth = density
                for (k in -1..1) cv.drawLine(Offset(k * f - 2, f + 2), Offset(k * f + f + 2, -2f), p) }
            Trama.RIGHE -> { p.color = t.bordo.copy(alpha = .5f); cv.drawRect(0f, f - density, f, f, p) }
            else -> { p.color = Color.Black.copy(alpha = .28f); cv.drawRect(0f, f / 2, f, f, p) }
        }
        val pennello = ShaderBrush(ImageShader(img, TileMode.Repeated, TileMode.Repeated))
        onDrawBehind { drawRect(pennello) }
    })

/** La striscia in cima alle schede: tacche del colore del timbro; per «redacted» una barra nera e un tratto rosso. */
fun Modifier.striscia(t: Tavolozza): Modifier = if (t.striscia == null) this else drawWithCache {
    val (tacca, passo) = t.striscia
    val h = 5 * density
    onDrawWithContent {
        drawContent()
        var x = 0f
        while (x < size.width) {
            if (t.chiave == "redacted") {
                drawRect(Color.Black, Offset(x, 0f), Size(minOf(tacca * density, size.width - x), h))
                val r = x + tacca * density
                if (r < size.width) drawRect(t.timbro, Offset(r, 0f), Size(minOf((passo - tacca) * density, size.width - r), h))
            } else drawRect(t.timbro, Offset(x, 0f), Size(minOf(tacca * density, size.width - x), h))
            x += passo * density
        }
    }
}
