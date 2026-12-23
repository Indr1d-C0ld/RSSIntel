package io.github.indr1dc0ld.rssintel

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Una cattura nell'articolo: miniatura, stato, impronta; si tocca per vederla intera. */
@Composable
fun SchedaCattura(vm: Rssintel, k: Cattura, titolo: String, elimina: () -> Unit) {
    val t = LocalTema.current
    val pronta = k.stato == "done"
    val mini by produceState<ImageBitmap?>(null, k.id, k.stato) {
        if (pronta) value = try { val f = vm.fileCattura(k.id, true); withContext(Dispatchers.IO) { BitmapFactory.decodeFile(f.path)?.asImageBitmap() } } catch (_: ApiErrore) { null }
    }
    Scheda(Modifier.padding(bottom = 10.dp), onClick = if (pronta) ({ vm.apri(Schermata.VistaCattura(k, titolo)) }) else null) {
        Row {
            Box(Modifier.size(84.dp, 112.dp).background(t.cartaScura).border(1.dp, t.bordo), Alignment.Center) {
                val m = mini
                if (m != null) Image(m, "Miniatura della pagina", Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
                else androidx.compose.material3.Icon(if (k.stato == "error") Icons.Outlined.BrokenImage else Icons.Outlined.PhotoCamera, null, tint = t.tenue)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(k.etichetta, style = MaterialTheme.typography.titleSmall)
                Text(dataOra(k.ora), style = MaterialTheme.typography.bodySmall, color = t.tenue)
                if (pronta) Text("${k.larga} × ${k.alta} · ${mega(k.byte)}", style = MaterialTheme.typography.bodySmall, color = t.tenue)
                if (pronta && k.sha256.isNotEmpty()) Text("SHA-256 ${k.sha256.take(16)}…", style = MaterialTheme.typography.bodySmall, color = t.tenue)
                if (k.errore.isNotEmpty()) Text(k.errore, style = MaterialTheme.typography.bodySmall, color = t.accento, maxLines = 4)
            }
            if (k.mia && k.stato != "running") Icona(Icons.Outlined.DeleteOutline, "Elimina la cattura", colore = t.tenue, onClick = elimina)
        }
    }
}

/** Il lettore a fasce: una pagina intera e' alta anche 15.000 pixel, e tutta insieme non sta in memoria. */
private class Fasce(f: File) {
    @Suppress("DEPRECATION")
    private val d: BitmapRegionDecoder = (if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(f.path) else BitmapRegionDecoder.newInstance(f.path, false))
        ?: throw java.io.IOException("immagine")
    private val turno = Mutex()
    val larga = d.width; val alta = d.height
    val quante get() = (alta + ALTA - 1) / ALTA
    fun altezza(i: Int) = minOf(ALTA, alta - i * ALTA)
    suspend fun fascia(i: Int, riduci: Int): Bitmap? = withContext(Dispatchers.IO) {
        turno.withLock { if (d.isRecycled) null else d.decodeRegion(Rect(0, i * ALTA, larga, i * ALTA + altezza(i)), BitmapFactory.Options().apply { inSampleSize = riduci; inPreferredConfig = Bitmap.Config.RGB_565 }) }
    }
    suspend fun chiudi() = turno.withLock { d.recycle() }
    companion object { const val ALTA = 512 }
}

@Composable
fun SchermataCattura(vm: Rssintel, s: Schermata.VistaCattura) {
    val t = LocalTema.current
    val ctx = LocalContext.current
    val giro = rememberCoroutineScope()
    var file by remember { mutableStateOf<File?>(null) }
    var errore by remember { mutableStateOf("") }
    var tentativo by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val fasce by produceState<Fasce?>(null, tentativo) {
        errore = ""
        try { val f = vm.fileCattura(s.cattura.id, false); file = f; value = withContext(Dispatchers.IO) { Fasce(f) } }
        catch (e: ApiErrore) { errore = e.message!! } catch (_: java.io.IOException) { file?.delete(); errore = "L'immagine non si apre." }
        awaitDispose { value?.let { d -> @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class) kotlinx.coroutines.GlobalScope.launch { d.chiudi() } } }
    }
    Column {
        Testata("Cattura", { vm.indietro() }, s.titolo) {
            Icona(Icons.Outlined.ZoomOut, "Rimpicciolisci", attiva = zoom > 1f) { zoom = (zoom - .5f).coerceAtLeast(1f) }
            Icona(Icons.Outlined.ZoomIn, "Ingrandisci", attiva = zoom < 4f) { zoom = (zoom + .5f).coerceAtMost(4f) }
            Icona(Icons.Outlined.Share, "Condividi l'immagine", attiva = file != null) { file?.let { f -> giro.launch { condividiImmagine(ctx, f, s) } } }
        }
        val f = fasce
        when {
            errore.isNotEmpty() -> Vuoto("Non riuscito", errore, Icons.Outlined.BrokenImage, "Riprova") { tentativo++ }
            f == null -> Attesa()
            else -> BoxWithConstraints(Modifier.fillMaxSize().background(t.cartaScura)) {
                val larga = maxWidth * zoom
                val px = with(LocalDensity.current) { larga.toPx() }
                val riduci = if (f.larga >= px * 2) 2 else 1
                Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom = if (zoom > 1f) 1f else 2f }) }) {
                    LazyColumn(Modifier.width(larga).fillMaxHeight(), rememberLazyListState()) {
                        items(f.quante) { i ->
                            val b by produceState<ImageBitmap?>(null, i, riduci) { value = f.fascia(i, riduci)?.asImageBitmap() }
                            val alta = with(LocalDensity.current) { (px * f.altezza(i) / f.larga).toDp() }
                            Box(Modifier.width(larga).height(alta)) { b?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds) } }
                        }
                    }
                }
            }
        }
    }
}

/** Una copia col suo nome nella cartella condivisa, poi il menu di Android. */
private suspend fun condividiImmagine(ctx: Context, f: File, s: Schermata.VistaCattura) {
    val c = withContext(Dispatchers.IO) {
        val testa = f.inputStream().use { i -> ByteArray(4).also { i.read(it) } }
        val png = testa[1] == 'P'.code.toByte()
        val d = File(ctx.cacheDir, "condivise/cattura-${s.cattura.id}." + if (png) "png" else "jpg")
        d.parentFile!!.mkdirs(); f.copyTo(d, overwrite = true)
    }
    val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".file", c)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(if (c.extension == "png") "image/png" else "image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, u).putExtra(Intent.EXTRA_SUBJECT, s.titolo).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
}
