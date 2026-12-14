package com.librecrate.app.sync.mega

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.SecureRandom

/**
 * Настоящий MEGA: вход, папка, загрузка малого и большого (несколько чанков) файла, список, скачивание со сверкой, удаление.
 * Учётка — из файла /root/.gradle/mega-test.env (MEGA_EMAIL, MEGA_PASSWORD); нет файла — тест пропускается.
 * Пароль не печатается.
 */
class MegaRealTest {
    private fun creds(): Pair<String, String>? {
        val f = File("/root/.gradle/mega-test.env")
        if (!f.exists()) return null
        val m = f.readLines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        return (m["MEGA_EMAIL"] ?: return null) to (m["MEGA_PASSWORD"] ?: return null)
    }
    private fun t0() = System.currentTimeMillis()

    @Test
    fun realMega() {
        val (email, pw) = creds().also { assumeTrue("нет учётки MEGA", it != null) }!!
        val c = MegaClient()
        var t = t0()
        val s = c.login(email, pw)
        println("✔ вход: ${t0() - t} мс")
        val q = c.quota(); println("✔ квота: занято ${q.first / 1048576} МБ из ${q.second / 1048576} МБ")
        t = t0()
        val folder = c.openFolder("LibreCrate-проверка")
        println("✔ папка: ${t0() - t} мс · файлов ${folder.children.size}")
        val rnd = SecureRandom()
        val small = ByteArray(10_000).also { rnd.nextBytes(it) }
        val big = File.createTempFile("mega", ".bin").apply { writeBytes(ByteArray(3 * 1024 * 1024 + 12345).also { rnd.nextBytes(it) }) }
        t = t0()
        val n1 = c.upload(folder.handle, "малый.bin", small)
        println("✔ загрузка 10 КБ: ${t0() - t} мс")
        t = t0()
        val n2 = c.uploadFile(folder, "большой.bin", big, emptyList())
        println("✔ загрузка 3 МБ: ${t0() - t} мс")
        val list = c.list(folder.handle)
        assertTrue("файлы в списке", list.any { it.handle == n1.handle } && list.any { it.handle == n2.handle })
        t = t0()
        assertArrayEquals("малый совпадает", small, c.download(list.first { it.handle == n1.handle }))
        val out = File.createTempFile("mega", ".out")
        c.downloadToFile(list.first { it.handle == n2.handle }, out)
        assertArrayEquals("большой совпадает", big.readBytes(), out.readBytes())
        println("✔ скачивание и сверка обоих: ${t0() - t} мс")
        // повторный вход по сохранённой сессии (как после перезапуска приложения)
        val c2 = MegaClient(); c2.resume(MegaSession.fromJson(s.toJson()))
        assertTrue("сессия восстанавливается", c2.list(folder.handle).any { it.handle == n1.handle })
        println("✔ вход по сохранённой сессии")
        c.delete(n1.handle); c.delete(n2.handle)
        assertTrue("удалены", c.list(folder.handle).none { it.handle == n1.handle || it.handle == n2.handle })
        c.delete(folder.handle)
        println("✔ уборка: тестовые файлы и папка удалены")
        big.delete(); out.delete()
    }
}
