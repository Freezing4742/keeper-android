package com.librecrate.app.keeper

import com.librecrate.app.data.model.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ModelTest {
    @Test fun dates() {
        assertEquals(LocalDate.of(2031, 3, 14), parseDate("14.03.2031"))
        assertEquals(LocalDate.of(2031, 3, 14), parseDate("2031-03-14"))
        assertNull(parseDate("31.02.2031"))
        assertNull(parseDate("абв"))
        assertEquals("14.03.2031", showDate("2031-03-14"))
        assertEquals("как есть", showDate("как есть"))
    }

    @Test fun dateInput() {
        assertEquals("14", dateMask("1", "14"))
        assertEquals("14.0", dateMask("14", "140"))
        assertEquals("14.03.2031", dateMask("14.03.203", "14.03.20311"))
        assertEquals("14.03.", dateMask("14.03.2", "14.03."))   // стирание не трогаем
    }

    @Test fun masking() {
        assertEquals("FA ••• 4521", mask("FA 1234521"))
        assertEquals("••• 4521", mask("1234567894521"))
        assertEquals("12345", mask("12345"))
    }

    @Test fun plurals() {
        assertEquals("1 документ", plural(1, "документ", "документа", "документов"))
        assertEquals("3 документа", plural(3, "документ", "документа", "документов"))
        assertEquals("11 документов", plural(11, "документ", "документа", "документов"))
        assertEquals("22 документа", plural(22, "документ", "документа", "документов"))
        assertEquals("истёк", leftText(-1))
        assertEquals("через 5 дней", leftText(5))
    }

    @Test fun cardsFromDocuments() {
        val card = Document(id = "c1", mimeType = MIME_CARD, collectionId = "k-pass",
            description = cardJson(mapOf("owner" to "Игорь", "number" to "FA 1234521", "expires" to LocalDate.now().plusDays(30).toString(), "empty" to " "),
                180, listOf("p2", "p1"), mapOf("p1" to "Разворот")))
        val p1 = Document(id = "p1", mimeType = "image/jpeg", author = PAGE_PREFIX + "c1", importedAt = 1)
        val p2 = Document(id = "p2", mimeType = "application/pdf", author = PAGE_PREFIX + "c1", importedAt = 2)
        val stray = Document(id = "x", mimeType = "image/jpeg", author = PAGE_PREFIX + "нет-такой")
        val broken = Document(id = "c2", mimeType = MIME_CARD, title = "Старый", description = "{не json")
        val cards = buildCards(listOf(card, p1, p2, stray, broken)).associateBy { it.id }
        val c = cards.getValue("c1")
        assertEquals("Игорь", c.title)
        assertEquals(listOf("p2", "p1"), c.pages.map { it.doc.id })
        assertEquals(listOf("PDF", "Разворот"), c.pages.map { it.label })
        assertFalse("пустые поля не сохраняются", c.fields.containsKey("empty"))
        assertTrue(c.isExpiringSoon)
        assertFalse(c.isExpired)
        assertEquals("Старый", cards.getValue("c2").title)
        assertTrue(cards.getValue("c2").pages.isEmpty())
    }

    @Test fun expiry() {
        fun card(exp: LocalDate, remind: Int) = buildCards(listOf(Document(id = "c", mimeType = MIME_CARD,
            description = cardJson(mapOf("expires" to exp.toString()), remind, emptyList(), emptyMap())))).single()
        assertTrue(card(LocalDate.now().minusDays(1), 90).isExpired)
        assertFalse(card(LocalDate.now().plusDays(200), 90).isExpiringSoon)
        assertFalse("напоминание выключено", card(LocalDate.now().plusDays(5), 0).isExpiringSoon)
    }

    @Test fun fieldStamps() {
        val old = mapOf("owner" to "Анна", "number" to "111")
        val t = stampFields(old, mapOf("owner" to "Анна", "number" to "222", "note" to ""), mapOf("owner" to 100L, "number" to 100L), now = 50L)
        // часы отстают (now=50), но правка всё равно новее прежних отметок
        assertEquals(101L, t["number"]); assertEquals(100L, t["owner"]); assertNull(t["note"])
        val cleared = stampFields(old, mapOf("owner" to "", "number" to "111"), emptyMap(), now = 500L)
        assertEquals(500L, cleared["owner"]); assertNull(cleared["number"])
    }

    @Test fun passwordStrength() {
        assertEquals(0, passwordScore("12345"))
        assertTrue(passwordScore("короткий") <= 1)
        assertTrue(passwordScore("Длинный-пароль-2026") >= 3)
        assertTrue(passwordScore("aaaaaaaaaaaaaaaa") < passwordScore("Kx9!mQ2#vL7@pR4z"))
    }
}
