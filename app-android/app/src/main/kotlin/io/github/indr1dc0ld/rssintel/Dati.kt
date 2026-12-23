package io.github.indr1dc0ld.rssintel

import org.json.JSONObject

/** Un articolo in elenco (item_row() in api.php), con i campi in piu' di ricerca e novita'. */
data class Articolo(
    val id: Int, val titolo: String, val link: String, val ora: Long, val fonteId: Int, val fonte: String,
    val categoria: String?, val grado: String?,
    val estratto: String = "", val hit: Int = 0, val trovato: Long = 0, val visto: Boolean = false,
    val nota: String = "", val aggiunto: Long = 0, val condivisi: Int = 0,
) {
    companion object {
        fun da(j: JSONObject) = Articolo(
            j.int("id"), j.str("title").ifEmpty { "(senza titolo)" }, j.str("link"), j.long("at"), j.int("feed_id"), j.str("feed"),
            j.strN("category"), j.strN("rel"), j.str("snippet"), j.int("hit"), j.long("found"), j.bool("seen"),
            j.str("note"), j.long("added"), j.int("shared"),
        )
        fun elenco(j: JSONObject, k: String = "items") = j.arr(k).oggetti().map { da(it) }
    }
}

data class Fonte(val id: Int, val nome: String, val attiva: Boolean, val categoria: String?, val grado: String?)
data class Voce3(val chiave: String, val nome: String, val descr: String)

data class Sessione(
    val utente: String, val ruolo: String, val annota: Boolean, val admin: Boolean,
    val fonti: List<Fonte>, val categorie: List<Voce3>, val gradi: List<Voce3>,
    val preferenzeAllerte: Boolean, val ultimaRaccolta: Long, val apk: String?, val oggi: String,
) {
    fun categoria(k: String?): String? = when (k) { null, "" -> null; "__none" -> "non classificate"; else -> categorie.firstOrNull { it.chiave == k }?.nome ?: k }
    fun fonte(id: Int?): Fonte? = fonti.firstOrNull { it.id == id }

    companion object {
        fun da(j: JSONObject): Sessione {
            val u = j.obj("user")
            return Sessione(u.str("name"), u.str("role"), u.bool("notes"), u.bool("admin"),
                j.arr("feeds").oggetti().map { Fonte(it.int("id"), it.str("name"), it.bool("enabled"), it.strN("category"), it.strN("rel")) },
                j.arr("categories").oggetti().map { Voce3(it.str("key"), it.str("label"), it.str("desc")) },
                j.arr("reliability").oggetti().map { Voce3(it.str("key"), it.str("key"), it.str("desc")) },
                j.bool("prefs"), j.long("last_fetch"), j.strN("apk"), j.str("today"))
        }
    }
}

data class Sezione(val chiave: String, val nome: String, val descr: String, val n: Int, val articoli: List<Articolo>)
data class AllertaDelGiorno(val id: Int, val nome: String, val n: Int, val nuove: Int)
data class Problema(val id: Int, val nome: String, val perche: List<String>)
data class Ritmo(val nome: String, val giorno: Int, val settimana: Int)

data class Bollettino(
    val giorno: String, val oggi: String, val n: Int, val fonti: Int, val ultimaRaccolta: Long, val annotazioni: Int,
    val sezioni: List<Sezione>, val allerte: List<AllertaDelGiorno>, val attive: Int, val problemi: List<Problema>, val ritmi: List<Ritmo>,
) {
    companion object {
        fun da(j: JSONObject) = Bollettino(
            j.str("day"), j.str("today"), j.int("n"), j.int("sources"), j.long("last_fetch"), j.int("notes"),
            j.arr("sections").oggetti().map { Sezione(it.str("key"), it.str("label"), it.str("desc"), it.int("n"), Articolo.elenco(it)) },
            j.arr("alerts").oggetti().map { AllertaDelGiorno(it.int("id"), it.str("name"), it.int("n"), it.int("unseen")) },
            j.int("watches"),
            j.arr("problems").oggetti().map { p -> Problema(p.int("id"), p.str("name"), p.arr("why").oggetti().map { it.str("text") }) },
            j.arr("health").oggetti().map { Ritmo(it.str("name"), it.int("day"), it.int("week")) },
        )
    }
}

data class Allerta(
    val id: Int, val nome: String, val q: String, val fonteId: Int?, val accesa: Boolean, val controllata: Long,
    val errore: String, val nuove: Int, val n: Int, val articoli: List<Articolo>,
) {
    companion object {
        fun da(j: JSONObject) = Allerta(j.int("id"), j.str("name"), j.str("q"), j.intN("feed_id"), j.bool("on"), j.long("checked"),
            j.str("error"), j.int("unseen"), j.int("n"), Articolo.elenco(j))
    }
}

data class Salvata(
    val id: Int, val nome: String, val q: String, val fonteId: Int?, val accesa: Boolean, val controllata: Long, val errore: String,
    val modo: String, val scade: Long?, val pausa: Long?, val nuove: Int,
) {
    companion object {
        fun da(j: JSONObject) = Salvata(j.int("id"), j.str("name"), j.str("q"), j.intN("feed_id"), j.bool("watch"), j.long("checked"),
            j.str("error"), j.str("mode"), j.longN("expires"), j.longN("paused"), j.int("unseen"))
    }
}

data class Annotazione(
    val id: Int, val nota: String, val citazione: String, val autore: String, val creata: Long, val modificata: Long?,
    val tag: List<String>, val mia: Boolean, val articolo: Articolo?,
) {
    companion object {
        fun da(j: JSONObject) = Annotazione(j.int("id"), j.str("note"), j.str("quote"), j.str("author"), j.long("created"), j.longN("updated"),
            j.arr("tags").stringhe(), j.bool("mine"), j.optJSONObject("item")?.let { Articolo.da(it) })
    }
}

data class Cattura(
    val id: Int, val stato: String, val etichetta: String, val ora: Long, val larga: Int, val alta: Int, val byte: Long,
    val sha256: String, val errore: String, val mia: Boolean,
) {
    val inAttesa get() = stato == "pending" || stato == "running"
    companion object {
        fun da(j: JSONObject) = Cattura(j.int("id"), j.str("status"), j.str("label"), j.long("at"), j.int("width"), j.int("height"),
            j.long("bytes"), j.str("sha256"), j.str("error"), j.bool("mine"))
        fun elenco(j: JSONObject) = j.arr("captures").oggetti().map { da(it) }
    }
}

data class Dettaglio(
    val a: Articolo, val autore: String, val pubblicato: Long, val raccolto: Long, val notaFonte: String, val guid: String,
    val testo: List<String>, val parole: List<String>, val preferito: Boolean, val notaPreferito: String,
    val note: List<Annotazione>, val correlati: List<Articolo>, val catture: List<Cattura>,
) {
    companion object {
        fun da(risposta: JSONObject): Dettaglio {
            val j = risposta.obj("item")
            // «note», «notes» e «favorite_note» sono cose diverse: qui la nota dell'elenco non serve
            return Dettaglio(Articolo.da(j), j.str("author"), j.long("published"), j.long("fetched"), j.str("src_note"), j.str("guid"),
                paragrafi(j.str("text")), j.arr("keywords").stringhe(), j.bool("favorite"), j.str("favorite_note"),
                j.arr("notes").oggetti().map { Annotazione.da(it) }, Articolo.elenco(j, "related"), Cattura.elenco(j))
        }
    }
}

data class FonteDettaglio(
    val id: Int, val url: String, val nome: String, val attiva: Boolean, val categoria: String?, val grado: String?, val nota: String,
    val controllata: Long, val stato: Int, val errore: String, val n: Int, val ultimo: Long,
) {
    companion object {
        fun da(j: JSONObject) = FonteDettaglio(j.int("id"), j.str("url"), j.str("name"), j.bool("enabled"), j.strN("category"), j.strN("rel"),
            j.str("note"), j.long("fetched"), j.int("status"), j.str("error"), j.int("n"), j.long("last_item"))
    }
}

data class Dispositivo(val id: Int, val nome: String, val versione: String, val creato: Long, val visto: Long, val questo: Boolean)
data class Barra(val etichetta: String, val n: Int)

data class Numeri(
    val articoli: Int, val fonti: Int, val note: Int, val tag: Int, val preferiti: Int, val ricerche: Int, val catture: Int,
    val giorno: Int, val settimana: Int, val primo: Long, val db: Long, val perGiorno: List<Barra>, val perMese: List<Barra>, val perFonte: List<Barra>,
) {
    companion object {
        fun da(j: JSONObject) = Numeri(j.int("items"), j.int("feeds"), j.int("notes"), j.int("tags"), j.int("favorites"), j.int("searches"), j.int("captures"),
            j.int("day"), j.int("week"), j.long("first"), j.long("db_bytes"),
            j.arr("by_day").oggetti().map { Barra(giornoBreve(it.str("d")), it.int("n")) },
            j.arr("by_month").oggetti().map { Barra(meseBreve(it.str("m")), it.int("n")) },
            j.arr("by_feed").oggetti().map { Barra(it.str("name"), it.int("n")) })
    }
}
