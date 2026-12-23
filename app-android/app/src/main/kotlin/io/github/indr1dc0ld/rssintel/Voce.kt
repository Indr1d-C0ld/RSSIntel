package io.github.indr1dc0ld.rssintel

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale
import kotlin.concurrent.thread

/**
 * La lettura ad alta voce con la sintesi del telefono, un paragrafo alla volta. La lingua la
 * riconosce Android, sul dispositivo: le fonti sono quasi tutte in inglese, ma non tutte.
 */
class Voce(private val ctx: Context, private val avviso: (String) -> Unit) {
    var attiva by mutableStateOf(false); private set
    var paragrafo by mutableIntStateOf(-1); private set
    private var tts: TextToSpeech? = null
    private var pronta = false
    private var giro = 0
    private val mano = Handler(Looper.getMainLooper())

    fun leggi(testo: List<String>, da: Int) {
        ferma()
        attiva = true
        val g = ++giro
        thread {
            val lingua = lingua(testo.drop(da).joinToString(" ").take(1000))
            mano.post { if (g == giro) avvia(g) { parla(testo, da, lingua, g) } }
        }
    }

    private fun avvia(g: Int, poi: () -> Unit) {
        if (pronta) { poi(); return }
        tts?.shutdown()
        tts = TextToSpeech(ctx.applicationContext) { esito -> mano.post {
            if (g != giro) return@post
            if (esito == TextToSpeech.SUCCESS) { pronta = true; poi() } else { ferma(); avviso("Su questo telefono non c'è una voce per leggere.") }
        } }
    }

    private fun parla(testo: List<String>, da: Int, lingua: Locale, g: Int) {
        val v = tts ?: return
        if (v.setLanguage(lingua) < TextToSpeech.LANG_AVAILABLE) avviso("Manca la voce per «${lingua.getDisplayLanguage(Locale.ITALY)}»: uso quella predefinita.")
        v.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            private fun mio(id: String?) = id?.split(':')?.takeIf { it[0] == g.toString() }?.get(1)?.toInt()
            override fun onStart(id: String?) { mio(id)?.let { n -> mano.post { if (g == giro) paragrafo = n } } }
            override fun onDone(id: String?) { if (mio(id) == testo.lastIndex) mano.post { if (g == giro) ferma() } }
            @Deprecated("vecchia firma, ancora obbligatoria") override fun onError(id: String?) { mano.post { if (g == giro) ferma() } }
        })
        for (i in da..testo.lastIndex) {
            // Il motore rifiuta i testi oltre un limite: i paragrafi lunghissimi si leggono a pezzi.
            testo[i].chunked(TextToSpeech.getMaxSpeechInputLength() - 100).forEach { v.speak(it, TextToSpeech.QUEUE_ADD, null, "$g:$i") }
        }
    }

    private fun lingua(testo: String): Locale {
        if (Build.VERSION.SDK_INT < 29) return Locale.ENGLISH
        return try {
            val r = ctx.getSystemService(TextClassificationManager::class.java).textClassifier.detectLanguage(TextLanguage.Request.Builder(testo).build())
            if (r.localeHypothesisCount > 0) r.getLocale(0).toLocale() else Locale.ENGLISH
        } catch (_: Exception) { Locale.ENGLISH }
    }

    fun ferma() { giro++; tts?.stop(); attiva = false; paragrafo = -1 }
    fun chiudi() { ferma(); tts?.shutdown(); tts = null; pronta = false }
}
