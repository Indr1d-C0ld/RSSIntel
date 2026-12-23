package io.github.indr1dc0ld.rssintel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class BaseTest {
    private fun ts(s: String) = LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toEpochSecond()

    @Test fun `indirizzo del server`() {
        assertEquals("https://esempio.org/rssintel", normalizzaServer(" esempio.org/rssintel/ "))
        assertEquals("https://esempio.org/rssintel", normalizzaServer("https://esempio.org/rssintel/login.php?next=x#y"))
        assertEquals("https://esempio.org", normalizzaServer("esempio.org"))
        assertEquals("http://10.0.2.2:8191", normalizzaServer("http://10.0.2.2:8191/index.php"))
        assertNull(normalizzaServer("")); assertNull(normalizzaServer("ftp://esempio.org"))
        assertNull(normalizzaServer("https://utente:segreto@esempio.org")); assertNull(normalizzaServer("due parole"))
    }

    @Test fun `date relative a oggi`() {
        val oggi = LocalDate.of(2026, 1, 1)
        assertEquals("14:40", quando(ts("2026-01-01T14:40:00"), oggi))
        assertEquals("ieri 23:59", quando(ts("2025-12-31T23:59:00"), oggi))
        assertEquals("30/12/2025", quando(ts("2025-12-30T08:00:00"), oggi))
        assertEquals("—", quando(0, oggi))
    }

    @Test fun `parole da evidenziare`() {
        assertEquals(listOf("black sea", "nato"), paroleDaEvidenziare("nato AND \"black sea\""))
        assertEquals(listOf("ukraine"), paroleDaEvidenziare("title:ukraine"))
        assertEquals(listOf("ucrain"), paroleDaEvidenziare("ucrain*"))
        assertTrue(paroleDaEvidenziare("AND OR NOT").isEmpty())
    }

    @Test fun `evidenze dall'inizio di parola e senza badare alle maiuscole`() {
        val s = "Iran, iraniani e l'IRAN; Tehiran no"
        assertEquals(listOf("Iran", "iran", "IRAN"), evidenze(s, listOf("iran")).map { s.substring(it) })
        assertTrue(evidenze(s, emptyList()).isEmpty())
        assertEquals(1, evidenze("a (b.c) d", listOf("b.c")).size)
    }

    @Test fun `paragrafi senza righe vuote`() = assertEquals(listOf("Uno due", "Tre"), paragrafi("  Uno  due \n\n \n Tre\n"))

    @Test fun `versioni a confronto`() {
        assertTrue(versioneMaggiore("1.0.10", "1.0.9")); assertTrue(versioneMaggiore("1.1", "1.0.9"))
        assertFalse(versioneMaggiore("1.0.0", "1.0.0")); assertFalse(versioneMaggiore("0.9.9", "1.0.0"))
    }

    @Test fun `singolare e plurale`() {
        assertEquals("1 articolo", quanti(1, "articolo", "articoli")); assertEquals("0 articoli", quanti(0, "articolo", "articoli"))
        assertEquals("45.390 articoli", quanti(45390, "articolo", "articoli"))
    }

    @Test fun `le notifiche rispettano modo e pausa`() {
        val a = Articolo(1, "t", "", 0, 1, "f", null, null)
        fun c(hit: Int, id: Int, modo: String, pausa: Boolean = false) = Colpo(hit, id, "w$id", modo, false, pausa, a)
        val r = Avvisi.da(listOf(c(1, 1, "instant"), c(2, 1, "instant"), c(3, 2, "digest"), c(4, 3, "novita"), c(5, 4, "instant", true), c(6, 5, "digest", true)))
        assertEquals(mapOf(1 to listOf(1, 2)), r.subito.mapValues { e -> e.value.map { it.hit } })
        assertEquals(listOf(3), r.riepilogo.map { it.hit })
    }
}
