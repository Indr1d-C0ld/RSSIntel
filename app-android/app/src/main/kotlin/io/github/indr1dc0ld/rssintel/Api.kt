package io.github.indr1dc0ld.rssintel

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Il gettone del dispositivo, l'unico segreto che l'app conserva (la password no): cifrato da una
 * chiave AES del Keystore di Android, che non esce dal telefono. I backup dell'app sono disattivati.
 */
object Segreti {
    private const val ALIAS = "rssintel-segreti"
    private fun p(ctx: Context) = ctx.getSharedPreferences("segreti", Context.MODE_PRIVATE)

    fun gettone(ctx: Context): String? = p(ctx).getString("gettone", null)?.let {
        try { decifra(it) } catch (_: Exception) { null }
    }

    fun gettone(ctx: Context, v: String?) {
        p(ctx).edit().apply { if (v == null) remove("gettone") else putString("gettone", cifra(v)) }.apply()
    }

    private fun chiave(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return g.generateKey()
    }

    private fun cifra(testo: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, chiave())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(c.doFinal(testo.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun decifra(s: String): String {
        val (iv, dati) = s.split(":", limit = 2).map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, chiave(), GCMParameterSpec(128, iv))
        return String(c.doFinal(dati), Charsets.UTF_8)
    }
}

/** Un errore dell'API: [codice] e' quello del server («auth», «query»…) o «rete», «vecchia», «indirizzo». */
class ApiErrore(val codice: String, val http: Int, messaggio: String) : Exception(messaggio)

/** Una risposta: [salvata] e' l'ora della copia quando il server non risponde e si legge quella sul telefono. */
class Risposta(val j: JSONObject, val salvata: Long? = null)

/**
 * Le copie delle risposte, per leggere senza rete: file compressi nella cartella privata dell'app,
 * al massimo 60 MB, via le piu' vecchie. Le toglie l'uscita dall'account.
 */
object Archivio {
    private const val TETTO = 60L * 1024 * 1024
    private fun dir(ctx: Context) = File(ctx.filesDir, "archivio").apply { mkdirs() }
    private fun file(ctx: Context, chiave: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(chiave.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir(ctx), "$h.gz")
    }

    fun scrivi(ctx: Context, chiave: String, testo: String) {
        try {
            val f = file(ctx, chiave); val tmp = File(f.path + ".tmp")
            GZIPOutputStream(tmp.outputStream()).use { it.write(testo.toByteArray(Charsets.UTF_8)) }
            tmp.renameTo(f)
        } catch (_: IOException) { /* disco pieno: si resta senza copia */ }
    }

    fun leggi(ctx: Context, chiave: String): Risposta? {
        val f = file(ctx, chiave)
        if (!f.exists()) return null
        return try {
            Risposta(JSONObject(GZIPInputStream(f.inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }), f.lastModified() / 1000)
        } catch (_: Exception) { f.delete(); null }
    }

    fun ce(ctx: Context, chiave: String) = file(ctx, chiave).exists()
    fun peso(ctx: Context): Long = dir(ctx).listFiles()?.sumOf { it.length() } ?: 0
    fun svuota(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }

    fun sfoltisci(ctx: Context) {
        val f = dir(ctx).listFiles()?.sortedBy { it.lastModified() } ?: return
        var tot = f.sumOf { it.length() }
        for (x in f) { if (tot <= TETTO) break; tot -= x.length(); x.delete() }
    }
}

object Rete {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS)
            // Il gettone va solo al server scelto: un redirect non se lo porta dietro altrove.
            .followRedirects(false).followSslRedirects(false)
            .build()
    }
    val agente = "RSSIntelApp/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.RELEASE})"
    val dispositivo: String get() {
        val m = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        return if (Build.MODEL.startsWith(m, ignoreCase = true)) Build.MODEL else "$m ${Build.MODEL}"
    }
}

/** Il client di webapp/api.php. */
class Api(private val ctx: Context) {
    val server: String get() = Preferenze.server(ctx)
    val collegato: Boolean get() = server.isNotEmpty() && Segreti.gettone(ctx) != null

    /** Chiamata quando il server rifiuta il gettone: l'app torna alla schermata d'accesso. */
    var allUscita: (() -> Unit)? = null

    fun url(a: String, param: Map<String, String> = emptyMap(), base: String = server): String {
        val b = "$base/api.php".toHttpUrlOrNull()?.newBuilder() ?: throw ApiErrore("indirizzo", 0, "Indirizzo del server non valido.")
        b.addQueryParameter("a", a)
        param.forEach { (k, v) -> if (v.isNotEmpty()) b.addQueryParameter(k, v) }
        return b.build().toString()
    }

    private fun richiesta(url: String, corpo: JSONObject?, gettone: String?): Request =
        Request.Builder().url(url).header("User-Agent", Rete.agente).apply {
            if (corpo != null) {
                post(corpo.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                header("X-RSSIntel-App", "1")
            }
            if (gettone != null) {
                header("Authorization", "Bearer $gettone")
                header("X-RSSIntel-Token", gettone)   // Apache + PHP-FPM, di serie, toglie Authorization
            }
        }.build()

    private fun esegui(r: Request): JSONObject {
        val risposta = try { Rete.client.newCall(r).execute() } catch (e: IOException) {
            throw ApiErrore("rete", 0, "Il server non risponde: controlla la rete.")
        }
        risposta.use { rs ->
            val testo = try { rs.body.string() } catch (e: IOException) { throw ApiErrore("rete", 0, "Collegamento interrotto.") }
            val j = try { JSONObject(testo) } catch (_: Exception) {
                throw if (rs.code == 404) ApiErrore("vecchia", 404, "A questo indirizzo non c'è l'API dell'app: controlla la cartella, o aggiorna RSSIntel sul server.")
                else if (rs.isRedirect) ApiErrore("indirizzo", rs.code, "Il server rimanda altrove (${rs.header("Location") ?: "?"}): scrivi l'indirizzo definitivo.")
                else ApiErrore("http", rs.code, "Risposta inattesa dal server (HTTP ${rs.code}).")
            }
            if (!j.optBoolean("ok")) throw ApiErrore(j.str("code", "http"), rs.code, j.str("error", "Errore ${rs.code}"))
            return j
        }
    }

    private fun conGettone(url: String, corpo: JSONObject?): JSONObject {
        val g = Segreti.gettone(ctx) ?: throw ApiErrore("auth", 401, "Non sei collegato.")
        try { return esegui(richiesta(url, corpo, g)) } catch (e: ApiErrore) {
            // Solo se nel frattempo non si e' rientrati con un gettone nuovo.
            if (e.codice == "auth" && Segreti.gettone(ctx) == g) { Segreti.gettone(ctx, null); allUscita?.invoke() }
            throw e
        }
    }

    private fun chiave(a: String, param: Map<String, String>) =
        a + "?" + param.filter { it.key != "auto" && it.value.isNotEmpty() }.toSortedMap().entries.joinToString("&") { it.key + "=" + it.value }

    /** Lettura. Con [copia] la risposta resta sul telefono e fa da ripiego quando il server non risponde. */
    suspend fun leggi(a: String, param: Map<String, String> = emptyMap(), copia: Boolean = false): Risposta = withContext(Dispatchers.IO) {
        try {
            val j = try { conGettone(url(a, param), null) } catch (e: ApiErrore) {
                if (e.codice != "busy") throw e
                delay(1500); conGettone(url(a, param), null)   // la raccolta tiene il database per poco
            }
            if (copia) Archivio.scrivi(ctx, chiave(a, param), j.toString())
            Risposta(j)
        } catch (e: ApiErrore) {
            if (copia && e.codice != "auth" && (e.codice == "rete" || e.http >= 500)) Archivio.leggi(ctx, chiave(a, param)) ?: throw e
            else throw e
        }
    }

    /** La copia sul telefono, se c'e', senza chiedere al server. */
    suspend fun copia(a: String, param: Map<String, String> = emptyMap()): Risposta? =
        withContext(Dispatchers.IO) { Archivio.leggi(ctx, chiave(a, param)) }

    fun haCopia(a: String, param: Map<String, String>) = Archivio.ce(ctx, chiave(a, param))

    suspend fun scrivi(a: String, dati: JSONObject = JSONObject()): JSONObject = withContext(Dispatchers.IO) { conGettone(url(a), dati) }

    /** Accesso: prima si controlla che all'indirizzo ci sia RSSIntel, poi si manda la password. */
    suspend fun accedi(server: String, utente: String, password: String): JSONObject = withContext(Dispatchers.IO) {
        val info = esegui(richiesta(url("info", base = server), null, null))
        if (info.str("app") != "rssintel") throw ApiErrore("vecchia", 200, "A questo indirizzo non risponde RSSIntel.")
        val j = esegui(richiesta(url("login", base = server),
            JSONObject().put("username", utente).put("password", password).put("device", Rete.dispositivo), null))
        if (server != this@Api.server || utente != Preferenze.utente(ctx)) Archivio.svuota(ctx)
        Preferenze.server(ctx, server)
        Preferenze.utente(ctx, j.obj("user").str("name", utente))
        Segreti.gettone(ctx, j.str("token"))
        j
    }

    /** Scarica un file (una cattura) in [dove]. */
    suspend fun scarica(a: String, param: Map<String, String>, dove: File) = withContext(Dispatchers.IO) {
        val g = Segreti.gettone(ctx) ?: throw ApiErrore("auth", 401, "Non sei collegato.")
        try {
            Rete.client.newCall(richiesta(url(a, param), null, g)).execute().use { rs ->
                if (!rs.isSuccessful) throw ApiErrore("http", rs.code, "File non disponibile (HTTP ${rs.code}).")
                dove.parentFile?.mkdirs()
                val tmp = File(dove.path + ".tmp")
                rs.body.byteStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                if (!tmp.renameTo(dove)) throw IOException("rename")
            }
        } catch (e: IOException) { throw ApiErrore("rete", 0, "Scaricamento interrotto.") }
    }

    fun gettone(): String? = Segreti.gettone(ctx)
}
