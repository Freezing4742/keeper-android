package com.librecrate.app
import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.librecrate.app.data.encryption.EncryptionManager
import com.librecrate.app.data.import.DocumentImporter
import com.librecrate.app.data.vault.VaultRepository
import com.librecrate.app.domain.BackupManager
import com.librecrate.app.util.ErrorLogger
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow


class LibreCrateApplication : Application() {
    lateinit var encryptionManager: EncryptionManager
        private set
    lateinit var vaultRepository: VaultRepository
        private set
    val documentImporter: DocumentImporter by lazy {
        DocumentImporter(this, vaultRepository)
    }
    val backupManager: BackupManager by lazy {
        BackupManager(this, encryptionManager, vaultRepository)
    }
    val keeperStore: com.librecrate.app.keeper.KeeperStore by lazy {
        com.librecrate.app.keeper.KeeperStore(this, vaultRepository, documentImporter)
    }
    val appUpdate: com.librecrate.app.keeper.AppUpdate by lazy { com.librecrate.app.keeper.AppUpdate(this) }
    val keeperSync: com.librecrate.app.keeper.KeeperSync by lazy {
        com.librecrate.app.keeper.KeeperSync(this, vaultRepository, backupManager, keeperStore, encryptionManager)
    }

    // True once the session has been locked (the app left the foreground) until
    // it is opened again. Observed by MainActivity to re-ask for the password:
    // the Activity is reused on return (launchMode="singleTop"), so it would
    // otherwise stay on the library screen with a closed vault.
    private val _sessionLocked = MutableStateFlow(false)
    val sessionLocked: StateFlow<Boolean> = _sessionLocked.asStateFlow()

    suspend fun openVault(): Boolean {
        val masterKey = encryptionManager.getMasterKeyForSession() ?: return false
        val opened = vaultRepository.open(masterKey)
        if (opened) _sessionLocked.value = false
        return opened
    }

    /**
     * Locks the session: zeroizes the master key, tears down the open SQLCipher
     * connection (PR 6) and marks the session as locked so the UI asks for the
     * password again when the app is brought back to the foreground.
     */
    fun lockSession() {
        beforeLock.toList().forEach { runCatching { it() } }
        encryptionManager.lock()
        vaultRepository.close()
        com.librecrate.app.keeper.Thumbs.clear()
        com.librecrate.app.keeper.Media.wipeTemp(this)
        com.librecrate.app.keeper.Media.wipeShareOld(this)
        _sessionLocked.value = true
    }

    /** keeper: вызываются перед блокировкой, пока ключ ещё в памяти (черновик редактора шифруется и сохраняется). */
    val beforeLock = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    /** keeper: открыто окно камеры/выбора файла — блокировка откладывается, но не дольше EXTERNAL_MAX_MS. */
    @Volatile var externalActivityOpen = false
        set(v) { field = v; if (v) externalSince = android.os.SystemClock.elapsedRealtime() }
    @Volatile private var externalSince = 0L
    /** keeper: идёт сохранение — блокировка ждёт его окончания (иначе страницы теряются посреди записи). */
    private val holds = AtomicInteger(0)
    fun hold() { holds.incrementAndGet() }
    fun release() { if (holds.decrementAndGet() <= 0) { holds.set(0); if (lockPending) { lockPending = false; maybeLock() } } }
    @Volatile private var lockPending = false
    private var backgroundAt = 0L
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Задачи приложения, переживающие экран (сохранение карточки). */
    val appScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main +
        // ошибка в задаче приложения (сохранение, слияние) не роняет приложение: в журнал и короткое сообщение
        kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            com.librecrate.app.util.ErrorLogger.logException(this, "appScope", "task failed", e)
            mainHandler.post { android.widget.Toast.makeText(this, com.librecrate.app.keeper.tr("Не удалось сохранить"), android.widget.Toast.LENGTH_LONG).show() }
        })

    /** Секунды в фоне до блокировки: 0 — сразу. */
    fun lockDelaySec(): Int = getSharedPreferences("keeper", MODE_PRIVATE).getInt("lockDelay", 60)

    private fun isOpen() = vaultRepository.isOpen() || encryptionManager.getMasterKeyForSession() != null

    /** «Заблокировать»: сразу, но если идёт сохранение — сразу после него (страницы не теряются). */
    fun requestLock() = maybeLock()

    private fun maybeLock() {
        if (!isOpen()) return
        if (holds.get() > 0) { lockPending = true; return }
        lockSession()
    }

    private val lockNow = Runnable {
        if (externalActivityOpen && android.os.SystemClock.elapsedRealtime() - externalSince < EXTERNAL_MAX_MS) {
            // камера/выбор файла ещё открыты — проверить снова, когда истечёт предел
            schedule(EXTERNAL_MAX_MS - (android.os.SystemClock.elapsedRealtime() - externalSince))
        } else maybeLock()
    }
    private fun schedule(ms: Long) { mainHandler.removeCallbacks(lockNow); mainHandler.postDelayed(lockNow, ms.coerceAtLeast(0)) }

    override fun onCreate() {
        super.onCreate()
        instance = this
        encryptionManager = EncryptionManager(this)
        vaultRepository = VaultRepository(this)
        registerActivityLifecycleCallbacks(ActivityLifecycleLockCallbacks(this))
        com.librecrate.app.keeper.Media.wipeTemp(this)
        com.librecrate.app.keeper.Media.wipeStale(this)
        // keeper: настоящая автоблокировка (в исходном LibreCrate lockSession нигде не вызывался)
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                backgroundAt = android.os.SystemClock.elapsedRealtime()
                schedule(lockDelaySec() * 1000L)
            }
            override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                mainHandler.removeCallbacks(lockNow)
                if (backgroundAt == 0L) return
                val away = android.os.SystemClock.elapsedRealtime() - backgroundAt
                val external = externalActivityOpen && android.os.SystemClock.elapsedRealtime() - externalSince < EXTERNAL_MAX_MS
                if (!external && away >= lockDelaySec() * 1000L) maybeLock()
            }
        })
        ErrorLogger.installGlobalHandler(this)
    }
    companion object {
        lateinit var instance: LibreCrateApplication
            private set
        private const val TAG = "LibreCrateApp"
        /** Камера и выбор файла держат хранилище открытым не дольше 5 минут. */
        private const val EXTERNAL_MAX_MS = 5 * 60_000L
    }
}
private class ActivityLifecycleLockCallbacks(
    private val app: LibreCrateApplication,
) : Application.ActivityLifecycleCallbacks {
    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
