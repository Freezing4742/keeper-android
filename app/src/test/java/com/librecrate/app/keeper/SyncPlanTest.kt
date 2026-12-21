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
        var seen = "{}"; var skipped = "{}"; var needsPassword = false; var conflicts = listOf<String>(); val downloads = mutableListOf<String>()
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
            conflicts = SyncPlan.passwordConflicts(folder, seenM, sk).map { it.name }
        }
        fun changePassword(p: String) { password = p; skipped = "{}" } // как updateVaultPassword
        fun disconnect() { seen = "{}"; skipped = "{}" }                 // как disconnect
        fun connect() { seen = "{}"; skipped = "{}" }                    // как connect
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

    @Test fun thirdPhoneWithOldPasswordUploadedLast() {
        // A, B, C под паролем old; все копии слиты на A и на B
        val pw = mutableMapOf("a1" to "old", "b1" to "old", "c1" to "old")
        val a = Phone("old"); val b = Phone("old")
        a.sync(listOf(SyncPlan.Copy("vault2-B.lcv2", "b1", 100), SyncPlan.Copy("vault2-C.lcv2", "c1", 110)), pw)
        b.sync(listOf(SyncPlan.Copy("vault2-A.lcv2", "a1", 105), SyncPlan.Copy("vault2-C.lcv2", "c1", 110)), pw)
        // B сменил пароль (копия 200), C со старым выгрузился позже (300)
        b.changePassword("new"); pw["b2"] = "new"; pw["c2"] = "old"
        val forA = listOf(SyncPlan.Copy("vault2-B.lcv2", "b2", 200), SyncPlan.Copy("vault2-C.lcv2", "c2", 300))
        a.sync(forA, pw)
        assertTrue("на A просим пароль: копия B раньше открывалась, хотя C свежее", a.needsPassword)
        assertEquals(listOf("vault2-B.lcv2"), a.conflicts)
        // на B: свежая копия C под старым паролем — раньше открывалась, просим (назван телефон C)
        val forB = listOf(SyncPlan.Copy("vault2-A.lcv2", "a1", 105), SyncPlan.Copy("vault2-C.lcv2", "c2", 300))
        b.sync(forB, pw)
        assertEquals(listOf("vault2-C.lcv2"), b.conflicts)
        // A принял пароль B: B сливается; копия C (c2) уже слита — пока не просим
        a.changePassword("new"); a.sync(forA, pw)
        assertTrue(a.conflicts.isEmpty())
        // C снова выгрузился под старым паролем — копия раньше открывалась, A просит (назван C)
        pw["c3"] = "old"
        a.sync(listOf(SyncPlan.Copy("vault2-B.lcv2", "b2", 200), SyncPlan.Copy("vault2-C.lcv2", "c3", 400)), pw)
        assertEquals(listOf("vault2-C.lcv2"), a.conflicts)
    }

    @Test fun disconnectChangePasswordConnect() {
        val pw = mapOf("b1" to "old")
        val folder = listOf(SyncPlan.Copy("vault2-B.lcv2", "b1", 100))
        val a = Phone("old")
        a.sync(folder, pw); assertFalse(a.needsPassword)
        // отключили MEGA, сменили пароль здесь, подключили снова
        a.disconnect(); a.changePassword("new"); a.connect()
        a.sync(folder, pw)
        assertTrue("после подключения копия B под другим паролем — просим", a.needsPassword)
        assertEquals(listOf("vault2-B.lcv2"), a.conflicts)
        // старых пометок нет: копия пробовалась заново
        assertEquals(2, a.downloads.size)
    }

    @Test fun neverOpenedOlderCopy_onlyNoted() {
        val a = Phone("new")
        val folder = listOf(SyncPlan.Copy("vault-X.lcv", "x1", 10), SyncPlan.Copy("vault2-B.lcv2", "b1", 300))
        a.sync(folder, mapOf("x1" to "old", "b1" to "new"))
        assertFalse(a.needsPassword)
        assertEquals(setOf("vault-X.lcv"), SyncPlan.parseSkipped(a.skipped).keys)
    }

    @Test fun passwordChangedDuringUpload_nextCopyUnderNewPassword() {
        // как prefs KeeperSync: номер пароля, отметка «выгружено», пароль в sync.sec; облако — под каким паролем копия
        var epoch = 0L; var syncedGen = -1L; var syncPw = "old"; var cloudPw = ""; val gen = 7L
        fun changePassword(p: String) { syncPw = p; epoch++; syncedGen = -1 } // как updateVaultPassword — сразу
        fun sync(beforeUpload: () -> Unit = {}) {
            val e0 = epoch; val pw = syncPw
            if (syncedGen == gen) return                    // не грязно — не выгружаем
            beforeUpload()                                  // пароль меняют, пока копия снята и выгружается
            cloudPw = pw                                    // выгрузка копии, снятой под паролем начала
            if (SyncPlan.stillValid(e0, epoch)) syncedGen = gen
        }
        sync { changePassword("new") }
        assertEquals("ушла копия под старым паролем", "old", cloudPw)
        assertEquals("отметка «выгружено» не поставлена", -1L, syncedGen)
        // приложение закрыли и открыли: следующая синхронизация выгружает под новым
        sync()
        assertEquals("new", cloudPw)
        assertEquals(gen, syncedGen)
        sync()
        assertEquals("больше не выгружает", "new", cloudPw)
    }
}
