package io.github.indr1dc0ld.rssintel

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/** Una segnalazione nuova come la racconta ?a=pulse. */
data class Colpo(val hit: Int, val allertaId: Int, val allerta: String, val modo: String, val soloNumeri: Boolean, val inPausa: Boolean, val articolo: Articolo) {
    companion object {
        fun da(j: JSONObject) = Colpo(j.int("hit"), j.int("watch_id"), j.str("watch"), j.str("mode", "digest"), j.str("detail") == "counts", j.bool("paused"), Articolo.da(j.obj("item")))
    }
}

/** Che cosa notificare: le istantanee allerta per allerta, il resto in un riepilogo; niente per «novita» e per le pause. */
class Avvisi(val subito: Map<Int, List<Colpo>>, val riepilogo: List<Colpo>) {
    companion object {
        fun da(colpi: List<Colpo>): Avvisi {
            val vivi = colpi.filter { !it.inPausa && it.modo != "novita" }
            return Avvisi(vivi.filter { it.modo == "instant" }.groupBy { it.allertaId }, vivi.filter { it.modo != "instant" })
        }
    }
}

/**
 * Il controllo in secondo piano: una richiesta a ?a=pulse, che sul server non scrive niente.
 * Avvisa degli articoli trovati dalle allerte secondo il modo scelto per ognuna (lo stesso del
 * bot), delle fonti in difficolta' e di una versione nuova; aggiorna il widget. Ogni cosa una volta
 * sola: l'ultima segnalazione vista resta nelle preferenze.
 */
class Sentinella(ctx: Context, p: WorkerParameters) : CoroutineWorker(ctx, p) {
    override suspend fun doWork(): Result {
        val c = applicationContext
        val api = Api(c)
        if (!api.collegato) return Result.success()
        val pref = c.getSharedPreferences("sentinella", Context.MODE_PRIVATE)
        try {
            val prima = pref.getInt("hit", -1)
            val j = api.leggi("pulse", mapOf("after" to prima.coerceAtLeast(0).toString())).j
            val ultimo = j.int("last_hit")
            Widget.aggiorna(c, j)
            if (j.int("unseen") == 0) togliNotifiche(c)
            // Al primo giro si prende solo il segno: niente valanga di avvisi per cose gia' viste sul portale.
            if (prima >= 0 && !MainActivity.inPrimoPiano && Preferenze.si(c, "notifica_allerte", true)) avvisa(c, j.arr("hits").oggetti().map { Colpo.da(it) })
            pref.edit().putInt("hit", maxOf(ultimo, prima)).apply()

            val guai = j.arr("problems").oggetti().associate { it.int("id").toString() + ":" + it.arr("kinds").stringhe().sorted().joinToString("+") to (it.str("name") to it.str("text")) }
            val guaiPrima = pref.getStringSet("guai", null)
            val nuovi = guai.filterKeys { guaiPrima != null && it !in guaiPrima }
            if (nuovi.isNotEmpty() && Preferenze.si(c, "notifica_fonti", true)) {
                val (nome, testo) = nuovi.values.first()
                manda(c, FONTI, "fonti", if (nuovi.size == 1) "$nome: da guardare" else "${nuovi.size} fonti da guardare",
                    if (nuovi.size == 1) testo else nuovi.values.joinToString("\n") { it.first + ": " + it.second }, apri(c, FONTI) { putExtra("vai", "fonti") })
            }
            if (guai.isEmpty()) NotificationManagerCompat.from(c).cancel(FONTI)
            pref.edit().putStringSet("guai", guai.keys).apply()

            j.strN("apk")?.let { v ->
                if (versioneMaggiore(v, BuildConfig.VERSION_NAME) && pref.getString("apk", "") != v) {
                    manda(c, VERSIONE, "fonti", "RSSIntel $v per Android", "C'è una versione nuova dell'app sul tuo server.", apri(c, VERSIONE) { putExtra("vai", "impostazioni") })
                    pref.edit().putString("apk", v).apply()
                }
            }
            if (Preferenze.si(c, "fuori_rete", false) && !c.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered) {
                val b = Bollettino.da(api.leggi("bulletin", mapOf("day" to LocalDate.now().toString(), "auto" to "1"), copia = true).j)
                scaricaArticoli(api, b.sezioni.flatMap { it.articoli }.take(80))
                Archivio.sfoltisci(c)
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* server o rete giu': riprova il prossimo giro */ }
        return Result.success()
    }

    companion object {
        private const val GIRO = "sentinella"
        private const val RIEPILOGO = 2
        private const val FONTI = 3
        private const val VERSIONE = 4
        private const val BASE_ALLERTE = 1000

        fun programma(ctx: Context) {
            val rete = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(GIRO, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<Sentinella>(Preferenze.minuti(ctx).toLong(), TimeUnit.MINUTES).setConstraints(rete).build())
        }
        fun subito(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniqueWork("$GIRO-subito", ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<Sentinella>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
        /** All'uscita: niente piu' controlli, avvisi e memoria di cio' che si e' visto. */
        fun ferma(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(GIRO)
            NotificationManagerCompat.from(ctx).cancelAll()
            ctx.getSharedPreferences("sentinella", Context.MODE_PRIVATE).edit().clear().apply()
        }

        /** Le segnalazioni sono state viste (qui, sul portale o nel bot): via le notifiche delle allerte. */
        fun togliNotifiche(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.activeNotifications.filter { it.id == RIEPILOGO || it.id >= BASE_ALLERTE }.forEach { nm.cancel(it.id) }
        }

        fun avvisa(c: Context, colpi: List<Colpo>) {
            val a = Avvisi.da(colpi)
            a.subito.forEach { (id, elenco) -> mandaAllerta(c, BASE_ALLERTE + id, "allerte", elenco.first().allerta, elenco) }
            if (a.riepilogo.isNotEmpty()) {
                val nomi = a.riepilogo.map { it.allerta }.distinct()
                mandaAllerta(c, RIEPILOGO, "riepiloghi", if (nomi.size == 1) nomi[0] else "${nomi.size} allerte", a.riepilogo)
            }
        }

        private fun mandaAllerta(c: Context, id: Int, canale: String, nome: String, elenco: List<Colpo>) {
            val uno = elenco.singleOrNull()
            val soloNumeri = elenco.all { it.soloNumeri }
            val titolo = if (uno != null && !soloNumeri) nome else "$nome: ${quanti(elenco.size, "articolo nuovo", "articoli nuovi")}"
            val righe = elenco.filter { !it.soloNumeri }.map { it.articolo.titolo }
            val tocco = apri(c, id) {
                if (uno != null) putExtra("articolo", uno.articolo.id).putExtra("titolo", uno.articolo.titolo).putExtra("hit", uno.hit) else putExtra("vai", "novita")
            }
            val viste = PendingIntent.getBroadcast(c, id, Intent(c, Azioni::class.java).putExtra("hits", elenco.map { it.hit }.toIntArray()).putExtra("notifica", id),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manda(c, id, canale, titolo, uno?.takeIf { !soloNumeri }?.let { it.articolo.titolo + "\n" + it.articolo.fonte } ?: righe.joinToString("\n"), tocco) {
                if (righe.size > 1) setStyle(NotificationCompat.InboxStyle().also { s -> righe.take(6).forEach { s.addLine(it) }; if (righe.size > 6) s.setSummaryText("e altri ${righe.size - 6}") })
                setNumber(elenco.size); addAction(0, if (uno != null) "Vista" else "Viste", viste)
            }
        }

        private fun apri(c: Context, id: Int, f: Intent.() -> Unit) = PendingIntent.getActivity(c, id,
            Intent(c, MainActivity::class.java).setAction("notifica-$id").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(f),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        private fun canali(c: Context) {
            c.getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
                NotificationChannel("allerte", "Allerte immediate", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel("riepiloghi", "Riepiloghi delle allerte", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel("fonti", "Fonti e servizio", NotificationManager.IMPORTANCE_LOW)))
        }

        private fun manda(c: Context, id: Int, canale: String, titolo: String, testo: String, tocco: PendingIntent, altro: NotificationCompat.Builder.() -> Unit = {}) {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            canali(c)
            val n: Notification = NotificationCompat.Builder(c, canale).setSmallIcon(R.drawable.ic_notifica).setColor(0xFFB13B2D.toInt())
                .setContentTitle(titolo).setContentText(testo.substringBefore('\n')).setStyle(NotificationCompat.BigTextStyle().bigText(testo))
                // sul blocco schermo si legge che c'e' qualcosa, non che cosa
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(c, canale).setSmallIcon(R.drawable.ic_notifica).setContentTitle("RSSIntel").setContentText("Ci sono novità.").build())
                .setContentIntent(tocco).setAutoCancel(true).apply(altro).build()
            try { NotificationManagerCompat.from(c).notify(id, n) } catch (_: SecurityException) { }
        }
    }
}

/** «Viste» nella notifica: lo dice al server senza aprire l'app. */
class Azioni : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val hits = i.getIntArrayExtra("hits") ?: return
        val attesa = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val r = Api(ctx).scrivi("seen", JSONObject().put("hits", JSONArray(hits.toList())))
                NotificationManagerCompat.from(ctx).cancel(i.getIntExtra("notifica", 0))
                Widget.nuove(ctx, r.int("unseen"))
            } catch (_: ApiErrore) { /* la notifica resta: si riprova */ } finally { attesa.finish() }
        }
    }
}
