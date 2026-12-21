package com.librecrate.app.keeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.librecrate.app.data.model.Document
import java.time.LocalDate

class CatalogTest {
    @Test fun cardMonth() {
        assertEquals("31.08.2029", monthToDate("08/29"))
        assertEquals("29.02.2028", monthToDate("02/28"))
        assertNull(monthToDate("13/29"))
        assertNull(monthToDate("8/2"))
        assertEquals("08/29", dateToMonth("31.08.2029"))
        assertEquals("08/", monthMask("08", "080").let { it.take(3) })
        assertEquals("08/29", monthMask("08/2", "08/29"))
        assertEquals("08/2", monthMask("08/29", "08/2")) // стирание не трогаем
    }

    @Test fun secretsNotSearchable() {
        val f = mapOf("bank" to "Swedbank", "s.cvv" to "123", "~x.ab" to "{\"n\":\"Пин домофона\",\"k\":\"text\"}", "x.ab" to "4455")
        val v = searchableValues(f)
        assertTrue("Swedbank" in v); assertTrue("4455" in v)
        assertFalse("123" in v); assertFalse(v.any { it.contains("Пин домофона") })
    }

    @Test fun bankVariants() {
        val bank = knownCategory("k-bank")!!
        // старый документ без вида — счёт, его поля (владелец, номер, срок) остаются
        val old = mapOf("owner" to "Анна", "bank" to "SEB", "number" to "LV12", "expires" to "31.12.2030")
        val keys = documentFields(bank, null, old, forForm = true).map { it.key }
        assertTrue(keys.containsAll(listOf("owner", "bank", "number", "expires")))
        assertEquals("Анна", titleOf("k-bank", old))
        // счёт без срока — поля «до» в форме нет
        assertFalse("expires" in documentFields(bank, null, mapOf("owner" to "Анна"), forForm = true).map { it.key })
        val card = mapOf("type" to "card", "bank" to "Revolut", "name" to "Metal", "s.cvv" to "123")
        val ck = documentFields(bank, null, card, forForm = true)
        assertEquals(FieldKind.MONTH, ck.first { it.key == "expires" }.kind)
        assertTrue(ck.any { it.key == "s.cvv" && it.kind == FieldKind.SECRET })
        assertEquals("Revolut · Metal", titleOf("k-bank", card))
    }

    @Test fun customFields() {
        val cfg = CatConfig.parse(mapOf(
            "x.f1" to CustomField("f1", "Этаж", FieldKind.TEXT).descriptor(),
            "x.f2" to CustomField("f2", "Код двери", FieldKind.SECRET).descriptor(),
            "b.note" to "hide", "order" to "[\"x.f1\",\"owner\"]", "remind" to "7"))
        assertEquals(7, catRemind(knownCategory("k-home")!!, cfg))
        val home = knownCategory("k-home")!!
        val fields = categoryFields(home, cfg)
        assertEquals("x.f1", fields.first().key)
        assertTrue(fields.any { it.key == "s.x.f2" && it.kind == FieldKind.SECRET })
        assertFalse(fields.any { it.key == "note" })
        // скрытое поле категории, но у документа есть значение — показывается
        assertTrue(documentFields(home, cfg, mapOf("note" to "есть"), forForm = false).any { it.key == "note" })
        // своё поле одного документа
        val doc = mapOf("~x.z9" to CustomField("z9", "Ключ от подвала", FieldKind.TEXT).descriptor(), "x.z9" to "у соседа")
        assertTrue(documentFields(home, cfg, doc, forForm = true).any { it.key == "x.z9" && it.label == "Ключ от подвала" })
        assertEquals(30, catRemind(home, null))
    }

    @Test fun vaccinations() {
        val today = LocalDate.of(2027, 1, 10)
        val list = listOf(Vaccination("Бешенство", "01.02.2026", "01.02.2027"), Vaccination("Клещи", "", "01.06.2026"), Vaccination("", "", ""))
        val json = vaccinationsJson(list)
        assertEquals(2, parseVaccinations(json).size)
        assertEquals(LocalDate.of(2027, 2, 1), nearestNext(list, today))
        assertEquals(LocalDate.of(2027, 2, 1), nearestNext(list, LocalDate.of(2028, 1, 1))) // все прошли — самая поздняя
        assertTrue(parseVaccinations("{битый").isEmpty())
    }

    @Test fun small() {
        assertEquals("A+", bloodShort("A(II) Rh+"))
        assertEquals("0−", bloodShort("0(I) Rh−"))
        assertEquals("AB+", bloodShort("AB(IV) Rh+"))
        assertEquals("+1 555 0101", phoneIn("Марк, муж, +1 555 0101"))
        assertEquals("plane", tripIcon("Рейс"))
        assertEquals("Рига → Берлин", titleOf("k-trip", mapOf("from" to "Рига", "to" to "Берлин")))
        assertEquals("VISA", cardBrand("4111 1111 1111 1111"))
        assertEquals("4111 •••• •••• 1111", maskCard("4111 1111 1111 1111"))
        assertEquals("WIFI:T:WPA;S:Дом\\;5G;P:p\\:ss;;", wifiQrText(mapOf("ssid" to "Дом;5G", "s.pass" to "p:ss")))
        assertEquals("WIFI:T:nopass;S:Guest;;", wifiQrText(mapOf("ssid" to "Guest")))
    }

    /** Базовую категорию удалили в 1.2 (надгробие), вернули в 1.3, потом скрыли — она жива и остаётся в «Скрытых». */
    @Test fun revivedCategoryStaysWhenHidden() {
        val tomb = Document(id = "t-1", mimeType = MIME_TOMB, title = "col:k-auto", importedAt = 100)
        fun state(v: String, at: Long) = Document(id = CATSTATE_PREFIX + "k-auto", mimeType = MIME_CATSTATE, title = v, importedAt = 50, modifiedAt = at)
        assertTrue("k-auto" in revivedCategoryIds(listOf(tomb, state(STATE_SHOWN, 200))))
        assertTrue("скрытая после возврата — жива", "k-auto" in revivedCategoryIds(listOf(tomb, state(STATE_HIDDEN, 300))))
        assertTrue("k-auto" in revivedCategoryIds(listOf(tomb, state(STATE_REMOVED, 300))))
        assertFalse("удалили позже отметки — удалена", "k-auto" in revivedCategoryIds(listOf(tomb, state(STATE_HIDDEN, 90))))
        assertFalse("своя категория не оживает", "c-1" in revivedCategoryIds(listOf(
            Document(id = "t-2", mimeType = MIME_TOMB, title = "col:c-1", importedAt = 1),
            Document(id = CATSTATE_PREFIX + "c-1", mimeType = MIME_CATSTATE, title = STATE_SHOWN, importedAt = 5))))
    }
}
