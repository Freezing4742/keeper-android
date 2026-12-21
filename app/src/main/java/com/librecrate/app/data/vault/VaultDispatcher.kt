package com.librecrate.app.data.vault

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.Executors

/**
 * keeper: все вызовы ядра (libvault_native) — на одном своём потоке с большим стеком.
 *  - вызовы идут строго по одному: ядро никогда не работает из двух потоков сразу (SQLCipher, OpenSSL, mupdf);
 *  - стек 32 МБ вместо ~1 МБ у потоков Dispatchers.IO: глубокие вызовы ядра (шифрование, база, картинки)
 *    не упираются в защитную страницу — особенно при трансляции arm64 на x86-эмуляторах, где стек гостевого
 *    кода тратится быстрее (там и падало SIGSEGV при сохранении страниц).
 */
object VaultDispatcher {
    private const val STACK = 32L * 1024 * 1024
    private const val NAME = "keeper-vault"
    /** Исполнитель потока ядра (для вызовов не из корутин, например закрытия при блокировке). */
    val executor: java.util.concurrent.ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, NAME, STACK).apply { isDaemon = true }
    }
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    fun onVaultThread() = Thread.currentThread().name == NAME
}
