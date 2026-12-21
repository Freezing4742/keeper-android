package com.librecrate.app.keeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Синхронизация после смены пароля на другом устройстве. Моделируем цикл KeeperSync.doSync:
 * merge(копия) → true (открылась) / false (не тот пароль); пометки сохраняются между циклами как в prefs (JSON).
 */
class SyncPlanTest {
    private class Phone(var password: String) {
        var seen = "{}"; var skipped = "{}"; var needsPassword = false; val downloads = mutableListOf<String>()
        fun sync(folder: List<SyncPlan.Copy>, passwordOf: Map<String, String>) {
            val seenM = SyncPlan.parseSeen(seen)
            val sk = SyncPlan.cleanSkipped(folder, SyncPlan.parseSkipped(skipped))
            for (c in SyncPlan.toMerge(folder, seenM, sk)) {
                downloads += c.name
                if (passwordOf[c.handle] == password) { seenM[c.name] = c.handle; sk.remove(c.name) } else sk[c.name] = SyncPlan.Skip(c.handle, c.mtime)
                seen = SyncPlan.seenJson(seenM); skipped = SyncPlan.skippedJson(sk)
            }
            skipped = SyncPlan.skippedJson(sk)
            needsPassword = SyncPlan.needsPassword(folder, seenM, sk)
        }
        fun changePassword(p: String) { password = p; skipped = "{}" } // как updateVaultPassword
    }

    @Test fun passwordChangedElsewhere_twoSyncsInARow() {
        val a = Phone("old")
        val b1 = SyncPlan.Copy("vault2-B.lcv2", "h1", 100)
        a.sync(listOf(b1), mapOf("h1" to "old"))
        assertFalse(a.needsPassword)
        // на B сменили пароль и выгрузили новую копию
        val b2 = SyncPlan.Copy("vault2-B.lcv2", "h2", 200)
        val pw = mapOf("h1" to "old", "h2" to "new")
        a.sync(listOf(b2), pw)
        assertTrue("первая синхронизация — просим пароль", a.needsPassword)
        a.sync(listOf(b2), pw)
        assertTrue("вторая подряд — всё ещё просим (раньше сбрасывалось)", a.needsPassword)
        assertEquals("неоткрывшаяся копия не качается каждый цикл", 2, a.downloads.size)
        // ввели новый пароль: пропуски очищены, копия сливается
        a.changePassword("new")
        a.sync(listOf(b2), pw)
        assertFalse(a.needsPassword)
        a.sync(listOf(b2), pw)
        assertEquals(3, a.downloads.size)
    }

    @Test fun staleCopyUnderOldPassword_isSkippedWithoutPrompt() {
        // своя старая копия C (до смены пароля) старше слитой свежей копии B — пароль не просим, синхронизация идёт
        val a = Phone("new")
        val folder = listOf(SyncPlan.Copy("vault-C.lcv", "c1", 50), SyncPlan.Copy("vault2-B.lcv2", "b1", 300))
        val pw = mapOf("c1" to "old", "b1" to "new")
        a.sync(folder, pw); a.sync(folder, pw)
        assertFalse(a.needsPassword)
        assertTrue("vault-C.lcv" !in SyncPlan.parseSeen(a.seen))
        // копию C убрали из папки — пометка чистится
        a.sync(folder.drop(1), pw)
        assertTrue(SyncPlan.parseSkipped(a.skipped).isEmpty())
    }

    @Test fun adoptTriesSkippedFirst() {
        val folder = listOf(SyncPlan.Copy("x", "1", 500), SyncPlan.Copy("y", "2", 100), SyncPlan.Copy("z", "3", 300))
        val order = SyncPlan.adoptOrder(folder, mapOf("y" to SyncPlan.Skip("2", 100)))
        assertEquals(listOf("y", "x", "z"), order.map { it.name })
    }
}
