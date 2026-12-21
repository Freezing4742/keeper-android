package com.librecrate.app.keeper

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.librecrate.app.data.vault.VaultRepository
import com.librecrate.app.domain.BackupManager
import com.librecrate.app.sync.mega.MegaClient
import com.librecrate.app.sync.mega.MegaException
import com.librecrate.app.sync.mega.MegaNode
import com.librecrate.app.data.encryption.EncryptionManager
import com.librecrate.app.sync.mega.MegaSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Синхронизация через MEGA. У каждого устройства свой файл копии vault2-<id>.lcv2 (до 1.3 — vault-<id>.lcv):
 * устройство пишет только свой (1.3+ — только в новом имени, чтобы телефоны на старых версиях не получали полей,
 * которых не понимают), а чужие копии обоих видов скачивает и сливает,
 * а чужие скачивает и сливает (побеждает более свежая правка), затем применяет удаления. Два телефона больше
 * не затирают копии друг друга. В облако уходит резервная копия LibreCrate: база и файлы внутри уже зашифрованы,
 * сам контейнер — ключом из пароля хранителя (Argon2id); MEGA сверху шифрует своим ключом.
 * Прежние версии своей копии уходят в корзину MEGA (две последние сохраняются).
 *
 * Пароль хранителя (нужен, чтобы шифровать копию без участия человека) и сессия MEGA хранятся зашифрованными
 * ключом самого хранилища — без пароля или отпечатка их не прочитать, даже имея доступ к файлам приложения.
 * Лежат в noBackupFilesDir: в резервные копии и в MEGA не попадают.
 */
class KeeperSync(
    private val ctx: Context,
    private val vault: VaultRepository,
    private val backup: BackupManager,
    private val store: KeeperStore,
    private val keys: EncryptionManager,
) {
    companion object {
        const val FOLDER = "Хранитель"
        private const val LEGACY_NAME = "vault.lcv"
        private const val COPY_PREFIX = "vault-"
        private const val COPY_EXT = ".lcv"
        private const val COPY2_PREFIX = "vault2-"
        private const val COPY2_EXT = ".lcv2"
        private const val DEV_PREFIX = "dev-"
        /** Формат копии этой версии (в записке об устройстве): 2 — секретные и свои поля, каталог категорий. */
        const val FORMAT = 2
    }

    /** fmt < 2 — устройство на версии до 1.3: копий 1.3+ не видит, изменения дойдут до него после обновления. */
    data class Device(val id: String, val name: String, val at: Long, val docs: Int, val self: Boolean, val fmt: Int = 1)
    data class State(
        val connected: Boolean = false, val email: String = "", val busy: Boolean = false,
        val lastAt: Long = 0, val lastError: String? = null, val used: Long = 0, val total: Long = 0,
        val vaultBytes: Long = 0, val devices: List<Device> = emptyList(),
        val autoOnChange: Boolean = true, val intervalMin: Int = 15, val wifiOnly: Boolean = true,
        /** Телефоны, чьи копии не открываются здешним паролем, хотя раньше открывались или новее слитых. */
        val passwordDevices: List<String> = emptyList(),
        /** Сколько документов удалено здесь по удалению на другом устройстве (за последнюю синхронизацию). */
        val removedByOthers: Int = 0,
    ) {
        /** Пароль хранителя здесь и на другом телефоне разошёлся: просим ввести его или сменить там. */
        val needsCloudPassword: Boolean get() = passwordDevices.isNotEmpty()
    }

    private val p = ctx.getSharedPreferences("keeper_sync", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        // прежний формат хранил секреты под ключом Keystore без защиты — убрать
        if (p.contains("session") || p.contains("vaultPw")) p.edit().remove("session").remove("vaultPw").putBoolean("connected", false).apply()
    }

    private fun loadState(): State {
        val devices = parseDevices(p.getString("devices", null))
        return State(
            connected = p.getBoolean("connected", false) && secretFile().exists(), email = p.getString("email", "") ?: "", lastAt = p.getLong("lastAt", 0),
            lastError = p.getString("lastError", null), used = p.getLong("used", 0), total = p.getLong("total", 0),
            vaultBytes = p.getLong("vaultBytes", 0), devices = devices,
            autoOnChange = p.getBoolean("autoOnChange", true), intervalMin = p.getInt("intervalMin", 15), wifiOnly = p.getBoolean("wifiOnly", true),
            passwordDevices = conflictNames().map { copyLabel(it, devices) }.distinct(), removedByOthers = p.getInt("removedByOthers", 0),
        )
    }

    private fun conflictNames(): List<String> = runCatching {
        val a = org.json.JSONArray(p.getString("pwConflicts", null) ?: "[]"); (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())

    /** Имя телефона по имени файла копии (из записок устройств); общая копия прежней версии — своим названием. */
    private fun copyLabel(copy: String, devices: List<Device>): String {
        if (copy == LEGACY_NAME) return tr("общая копия прежней версии")
        val id = copy.removePrefix(COPY2_PREFIX).removePrefix(COPY_PREFIX).removeSuffix(COPY2_EXT).removeSuffix(COPY_EXT)
        return devices.firstOrNull { it.id == id }?.name ?: copy
    }

    val deviceId: String get() = p.getString("deviceId", null) ?: UUID.randomUUID().toString().also { p.edit().putString("deviceId", it).apply() }
    var deviceName: String
        get() = p.getString("deviceName", null) ?: (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL)
        set(v) { p.edit().putString("deviceName", v.trim()).putBoolean("devDirty", true).apply() }
    private val myName get() = "$COPY2_PREFIX$deviceId$COPY2_EXT"
    /** Своя копия прежней версии (до обновления): её содержимое уже здесь — не сливаем, не трогаем. */
    private val myLegacyName get() = "$COPY_PREFIX$deviceId$COPY_EXT"
    private fun isMine(name: String) = name == myName || name == myLegacyName

    fun setOptions(autoOnChange: Boolean? = null, intervalMin: Int? = null, wifiOnly: Boolean? = null) {
        p.edit().apply {
            autoOnChange?.let { putBoolean("autoOnChange", it) }; intervalMin?.let { putInt("intervalMin", it) }; wifiOnly?.let { putBoolean("wifiOnly", it) }
        }.apply()
        _state.value = loadState()
    }

    fun clearRemovedNotice() { p.edit().putInt("removedByOthers", 0).apply(); _state.value = loadState() }

    private fun dirty() = store.generation() != p.getLong("syncedGen", -1)

    // ------------------------------------------------------------------ вход / выход

    /** Подключить MEGA (хранилище открыто). vaultPassword — пароль хранителя (уже проверен вызывающим). */
    suspend fun connect(email: String, password: String, twoFa: String?, vaultPassword: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val client = MegaClient()
            val s = client.login(email.trim(), password, twoFa?.trim()?.takeIf { it.isNotEmpty() })
            saveSecrets(Secrets(s.toJson(), vaultPassword))
            // пометки о пропущенных копиях — от прошлого подключения (пароль мог смениться, пока MEGA была отключена)
            p.edit().putBoolean("connected", true).putString("email", email.trim()).remove("seen").remove("skipped").remove("pwConflicts")
                .putLong("syncedGen", -1).remove("lastError").apply()
            _state.value = loadState()
        }
    }

    suspend fun disconnect() = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { client(secrets())?.logout() }
            wipeSecrets()
            p.edit().putBoolean("connected", false).remove("email").remove("seen").remove("skipped").remove("pwConflicts").remove("devices")
                .remove("used").remove("total").remove("lastError").apply()
            _state.value = loadState()
        }
    }

    /**
     * Пароль хранителя сменили на этом телефоне — запомнить новый для синхронизации и выгрузить копию под ним.
     * Сразу, без ожидания идущей синхронизации (приложение могут закрыть в любой момент): новый пароль — в sync.sec,
     * отметки — на диск (commit). Номер пароля pwEpoch растёт: синхронизация, начатая со старым паролем, видит это
     * и не ставит отметку «выгружено» и пометки о пропусках (SyncPlan.stillValid) — следующая выгрузит под новым.
     */
    @Synchronized
    fun updateVaultPassword(newPassword: String) {
        // MEGA отключена — секретов нет, но отметки ставим: при подключении копия уйдёт под новым паролем
        secrets()?.let { saveSecrets(it.copy(vaultPw = newPassword)) }
        // своя копия уходит заново под новым паролем; своя копия прежней версии (под старым паролем) — в корзину MEGA;
        // пропущенные из-за пароля чужие копии — попробовать снова
        p.edit().putLong("pwEpoch", p.getLong("pwEpoch", 0) + 1).putLong("syncedGen", -1).putBoolean("trashLegacyMine", true)
            .remove("skipped").remove("pwConflicts").commit()
        _state.value = loadState()
    }

    /**
     * Пароль хранителя сменили на другом устройстве: копии в облаке под новым паролем. Проверяем его на одной из
     * чужих копий, затем меняем пароль здесь (oldLocal — текущий пароль этого телефона) и запоминаем для синхронизации.
     */
    suspend fun adoptCloudPassword(oldLocal: String, newPassword: String): String? = mutex.withLock { withContext(Dispatchers.IO) {
        val sec = secrets() ?: return@withContext tr("MEGA не подключена")
        if (!keys.checkPassword(oldLocal)) return@withContext tr("Неверный текущий пароль этого телефона")
        try {
            val client = client(sec) ?: return@withContext tr("MEGA не подключена")
            val folder = client.openFolder(FOLDER)
            // пробуем все чужие копии: сначала пропущенные из-за пароля, потом остальные (свежие первыми);
            // первая открывшаяся новым паролем сливается, остальные сольёт следующая синхронизация
            val others = copies(folder).filter { !isMine(it.name) }
            if (others.isEmpty()) return@withContext tr("В MEGA нет копий других устройств")
            val order = SyncPlan.adoptOrder(others.map { SyncPlan.Copy(it.name, it.handle, it.mtime) }, SyncPlan.parseSkipped(p.getString("skipped", null)))
            var opened: SyncPlan.Copy? = null
            var failed: String? = null
            for (c in order) {
                val node = others.first { it.name == c.name }
                val tmp = File(Media.tmpDir(ctx), "probe-${UUID.randomUUID()}.lcv")
                try {
                    client.downloadToFile(node, tmp)
                    when (val r = store.exclusive { vault.mergeBackupFile(tmp, newPassword) }) {
                        is VaultRepository.MergeOutcome.Ok -> { opened = c }
                        VaultRepository.MergeOutcome.WrongPassword -> {}
                        // повреждённая копия не обрывает перебор — пробуем следующую
                        is VaultRepository.MergeOutcome.Failed -> { failed = r.reason }
                    }
                } finally { Media.wipeFile(tmp) }
                if (opened != null) break
            }
            val got = opened ?: return@withContext failed?.let { trf("Не удалось открыть копию: {0}", it) } ?: tr("Этот пароль не подходит и к копии в облаке")
            if (!keys.changePassword(oldLocal, newPassword)) return@withContext tr("Не удалось сменить пароль на этом телефоне")
            // слитая копия — в seen; удаления с того телефона применяются сразу
            p.edit().putString("seen", SyncPlan.seenJson(SyncPlan.parseSeen(p.getString("seen", null)).also { it[got.name] = got.handle }))
                .putBoolean("tombPending", true).apply()
            updateVaultPassword(newPassword)
            applyPendingTombstones()
            null
        } catch (e: MegaException) { e.message ?: tr("Ошибка MEGA") }
    } }

    /**
     * Новый телефон: скачать самую свежую копию из MEGA, восстановить хранилище, открыть его (onRestored — проверка
     * пароля и открытие базы вызывающим), затем слить копии остальных устройств и запомнить вход в MEGA.
     */
    suspend fun restoreFromCloud(email: String, password: String, twoFa: String?, vaultPassword: String, onRestored: suspend () -> Boolean): String? = withContext(Dispatchers.IO) {
        val client = MegaClient()
        try {
            val s = client.login(email.trim(), password, twoFa?.trim()?.takeIf { it.isNotEmpty() })
            val folder = client.openFolder(FOLDER)
            val all = copies(folder).sortedByDescending { it.mtime }
            if (all.isEmpty()) return@withContext trf("В MEGA нет копии хранителя (папка /{0} пуста)", FOLDER)
            // свежие первыми, пока одна не откроется этим паролем (самая свежая может быть под другим паролем
            // или повреждена); копия под другим паролем ничего не записывает — следующая пробуется с чистого места
            var first: MegaNode? = null
            for (n in all) {
                val tmp = File(Media.tmpDir(ctx), "restore-${UUID.randomUUID()}.lcv")
                try {
                    client.downloadToFile(n, tmp)
                    if (backup.restoreBackupFile(tmp, vaultPassword)) { first = n; break }
                } finally { Media.wipeFile(tmp) }
            }
            if (first == null) return@withContext tr("Не удалось открыть копию — проверьте пароль хранителя")
            if (!onRestored()) return@withContext tr("Копия восстановлена, но пароль не подошёл")
            saveSecrets(Secrets(s.toJson(), vaultPassword))
            p.edit().putBoolean("connected", true).putString("email", email.trim()).putString("seen", JSONObject().put(first.name, first.handle).toString())
                .putLong("syncedGen", -1).apply()
            _state.value = loadState()
            null
        } catch (e: MegaException) {
            runCatching { client.logout() }
            e.message ?: tr("Ошибка MEGA")
        } catch (e: Exception) {
            runCatching { client.logout() }
            trf("Ошибка: {0}", e.javaClass.simpleName)
        }
    }

    // ------------------------------------------------------------------ синхронизация

    fun canRunNow(): Boolean = !state.value.wifiOnly || onUnmetered()

    private fun onUnmetered(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** Возвращает текст ошибки или null. manual = нажата кнопка (игнорирует «только Wi-Fi»). */
    suspend fun syncNow(manual: Boolean = false): String? = mutex.withLock {
        if (!state.value.connected) return@withLock tr("MEGA не подключена")
        if (!vault.isOpen()) return@withLock tr("Хранилище заблокировано")
        if (!manual && !canRunNow()) return@withLock null
        _state.value = _state.value.copy(busy = true)
        var err: String? = null
        try {
            withContext(Dispatchers.IO) { doSync() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: MegaException) {
            err = e.message ?: tr("Ошибка MEGA")
        } catch (e: SyncProblem) {
            err = e.message
        } catch (e: PasswordChanged) {
            // пароль сменили во время синхронизации — не ошибка: следующая синхронизация пойдёт под новым
        } catch (e: OutOfMemoryError) {
            err = tr("Не хватило памяти для копии — освободите память телефона")
        } catch (e: Throwable) { // не только Exception: NoClassDefFoundError/UnsatisfiedLinkError/StackOverflowError из ядра не должны ронять экран
            com.librecrate.app.util.ErrorLogger.logException(ctx, "KeeperSync", "sync failed", e)
            err = trf("Ошибка синхронизации: {0}", e.javaClass.simpleName)
        } finally {
            p.edit().apply { if (err == null) { putLong("lastAt", System.currentTimeMillis()); remove("lastError") } else putString("lastError", err) }.apply()
            _state.value = loadState()
        }
        err
    }

    private class SyncProblem(msg: String) : Exception(msg)
    private class PasswordChanged : Exception()

    /** Копии всех версий: общая vault.lcv (самые ранние), vault-<id>.lcv (до 1.3), vault2-<id>.lcv2 (1.3+). */
    private fun copies(f: MegaClient.Folder) = f.children.filter {
        !it.isFolder && (it.name == LEGACY_NAME || (it.name.startsWith(COPY_PREFIX) && it.name.endsWith(COPY_EXT)) ||
            (it.name.startsWith(COPY2_PREFIX) && it.name.endsWith(COPY2_EXT)))
    }

    private suspend fun doSync() {
        // номер пароля — до чтения пароля: смена после этого места будет замечена
        val epoch0 = p.getLong("pwEpoch", 0)
        fun valid() = SyncPlan.stillValid(epoch0, p.getLong("pwEpoch", 0))
        val sec = secrets() ?: throw SyncProblem(tr("Нет данных входа в MEGA — подключите заново"))
        val client = client(sec) ?: throw SyncProblem(tr("MEGA не подключена"))
        val folder = client.openFolder(FOLDER)
        val seen = SyncPlan.parseSeen(p.getString("seen", null))

        // 1. Чужие копии, изменившиеся с прошлого раза: скачать и слить (под замком хранителя — правки ждут).
        //    Копия, которая не открывается текущим паролем, пропускается с пометкой (в seen не попадает) и не качается
        //    снова, пока не обновится или пароль здесь не сменят. Пароль просим, если такая копия раньше здесь открывалась
        //    или она новее всех слитых (SyncPlan.passwordConflicts); остальные пропущенные — строкой в разделе.
        //    Пометки сохраняются сразу: обрыв посреди цикла их не теряет.
        val others = copies(folder).filter { !isMine(it.name) }.map { SyncPlan.Copy(it.name, it.handle, it.mtime) }
        val skipped = SyncPlan.cleanSkipped(others, SyncPlan.parseSkipped(p.getString("skipped", null)))
        synchronized(this) {
            if (!valid()) throw PasswordChanged()
            p.edit().putString("skipped", SyncPlan.skippedJson(skipped)).commit()
        }
        try {
            for (c in SyncPlan.toMerge(others, seen, skipped)) {
                if (!vault.isOpen()) throw SyncProblem(tr("Хранилище заблокировано")) // заблокировали посреди синхронизации
                val n = folder.children.first { it.handle == c.handle }
                val tmp = File(Media.tmpDir(ctx), "in-${UUID.randomUUID()}.lcv")
                var merged = false
                try {
                    client.downloadToFile(n, tmp)
                    when (val r = store.exclusive { vault.mergeBackupFile(tmp, sec.vaultPw) }) {
                        is VaultRepository.MergeOutcome.Ok -> {
                            merged = r.stats.documentsAdded + r.stats.documentsUpdated > 0u || r.stats.collectionsAdded > 0u
                            seen[c.name] = c.handle; skipped.remove(c.name)
                        }
                        VaultRepository.MergeOutcome.WrongPassword -> { skipped[c.name] = SyncPlan.Skip(c.handle, c.mtime) }
                        is VaultRepository.MergeOutcome.Failed -> throw SyncProblem(trf("Не удалось слить копию устройства ({0})", r.reason))
                    }
                } finally { Media.wipeFile(tmp) }
                // слитое ждёт применения удалений — отметка сразу, до проверки пароля: даже если синхронизация
                // дальше прервётся (смена пароля, обрыв сети), finally применит удаления
                if (merged) p.edit().putBoolean("tombPending", true).commit()
                // пароль сменили посреди цикла — пометки о пропусках (по старому паролю) не пишем, слитое сольётся снова.
                // Проверка и запись — под тем же замком, что смена пароля: между ними смена не вклинится.
                synchronized(this) {
                    if (!valid()) throw PasswordChanged()
                    p.edit().putString("seen", SyncPlan.seenJson(seen)).putString("skipped", SyncPlan.skippedJson(skipped)).commit()
                }
            }
        } finally {
            // удаления с других телефонов — сразу после слияния, даже если дальше синхронизация оборвалась
            runCatching { applyPendingTombstones() }
            val conflicts = SyncPlan.passwordConflicts(others, seen, skipped).map { it.name }
            synchronized(this) {
                if (valid()) p.edit().putString("pwConflicts", org.json.JSONArray(conflicts).toString()).commit()
            }
        }

        // 2. Своя копия: выгрузить, если данные новее выгруженного. Номер поколения запоминается ДО снятия копии:
        //    правка во время выгрузки поднимет номер, и следующий цикл выгрузит снова — правка не теряется.
        val mine = folder.children.filter { !it.isFolder && it.name == myName }
        if (!vault.isOpen()) throw SyncProblem(tr("Хранилище заблокировано"))
        if (dirty() || mine.isEmpty()) {
            val tmp = File(Media.tmpDir(ctx), "out-${UUID.randomUUID()}.lcv")
            try {
                val gen = store.exclusive {
                    val g = store.generation()
                    vault.exportBackupFile(tmp, sec.vaultPw) ?: throw SyncProblem(tr("Не удалось подготовить копию"))
                    g
                }
                if (!valid()) throw PasswordChanged() // копия снята под старым паролем — не выгружаем
                client.uploadFile(folder, myName, tmp, mine)
                // пароль сменили, пока шла выгрузка: ушла копия под старым — отметку «выгружено» не ставим,
                // следующая синхронизация выгрузит под новым (проверка и запись — под тем же замком, что смена)
                synchronized(this) {
                    if (!valid()) throw PasswordChanged()
                    p.edit().putLong("syncedGen", gen).putLong("vaultBytes", tmp.length()).commit()
                }
            } finally { Media.wipeFile(tmp) }
        }
        // старая общая копия прежней версии больше не нужна, когда своя уже лежит
        // (только если именно эта версия была успешно слита сюда — неоткрывшуюся не трогаем)
        folder.children.filter { it.name == LEGACY_NAME && seen[LEGACY_NAME] == it.handle }.forEach { n -> runCatching { folder.rubbish?.let { client.trash(n.handle, it) } } }
        // после смены пароля: своя копия прежней версии (под старым паролем) — в корзину MEGA, когда новая уже выгружена
        if (p.getBoolean("trashLegacyMine", false) && !dirty()) {
            folder.children.filter { !it.isFolder && it.name == myLegacyName }.forEach { n -> runCatching { folder.rubbish?.let { client.trash(n.handle, it) } } }
            p.edit().putBoolean("trashLegacyMine", false).apply()
        }

        publishDevice(client, folder)
        runCatching { client.quota() }.getOrNull()?.let { (u, t) -> p.edit().putLong("used", u).putLong("total", t).apply() }
    }

    /** Применить удаления, пришедшие со слитыми копиями (отметка tombPending), и выгрузить своё заново. */
    private suspend fun applyPendingTombstones() {
        if (!p.getBoolean("tombPending", false) || !vault.isOpen()) return
        val removed = store.applyTombstones()
        if (removed > 0) p.edit().putInt("removedByOthers", p.getInt("removedByOthers", 0) + removed).apply()
        store.touched() // своя копия должна содержать слитое (если другое устройство пропадёт)
        p.edit().putBoolean("tombPending", false).apply()
    }

    /** Записка об устройстве (имя, время, число документов); чужие записки скачиваются, только если изменились. */
    private suspend fun publishDevice(client: MegaClient, folder: MegaClient.Folder) {
        val name = "$DEV_PREFIX$deviceId.json"
        val docs = runCatching { store.current().cards.size }.getOrDefault(0)
        val me = JSONObject().put("id", deviceId).put("name", deviceName).put("at", System.currentTimeMillis()).put("docs", docs).put("fmt", FORMAT)
        runCatching { client.upload(folder.handle, name, me.toString().toByteArray(), folder.children.filter { !it.isFolder && it.name == name }) }
        p.edit().putBoolean("devDirty", false).apply()
        val cache = runCatching { JSONObject(p.getString("devCache", "{}")!!) }.getOrDefault(JSONObject())
        val fresh = JSONObject()
        val list = folder.children.filter { !it.isFolder && it.name.startsWith(DEV_PREFIX) && it.name != name && it.size < 4096 }.mapNotNull { n ->
            val cached = cache.optJSONObject(n.handle)
            (cached ?: runCatching { JSONObject(String(client.download(n))) }.getOrNull())?.also { fresh.put(n.handle, it) }
        } + me
        p.edit().putString("devCache", fresh.toString()).putString("devices", org.json.JSONArray(list).toString()).apply()
    }

    /** Копии, которые не открылись текущим паролем, но пароль из-за них не просим (давние, здесь не открывались). */
    fun skippedDevices(): List<String> {
        val conflicts = conflictNames().toSet()
        val devs = state.value.devices
        return SyncPlan.parseSkipped(p.getString("skipped", null)).keys.filter { it !in conflicts }.map { copyLabel(it, devs) }.distinct()
    }

    private fun parseDevices(s: String?): List<Device> = runCatching {
        val a = org.json.JSONArray(s ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Device(it.optString("id"), it.optString("name"), it.optLong("at"), it.optInt("docs"), it.optString("id") == deviceId, it.optInt("fmt", 1))
        }.sortedWith(compareBy({ !it.self }, { -it.at }))
    }.getOrDefault(emptyList())

    private fun client(sec: Secrets?): MegaClient? {
        sec ?: return null
        return MegaClient().apply { resume(MegaSession.fromJson(sec.session)) }
    }

    // ------------------------------------------------------------------ секреты синхронизации (ключ хранилища)

    private data class Secrets(val session: String, val vaultPw: String)

    private fun secretFile() = File(File(ctx.noBackupFilesDir, "keeper").apply { mkdirs() }, "sync.sec")

    /** Ключ секретов — производный от мастер-ключа хранилища (HMAC), отдельный от ключей базы и файлов. */
    private fun secretKey(): ByteArray? {
        val mk = keys.getMasterKeyForSession() ?: return null
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(mk, "HmacSHA256")) }
        return mac.doFinal("keeper-sync-secrets-v1".toByteArray())
    }

    private fun saveSecrets(sec: Secrets) {
        val k = secretKey() ?: throw IllegalStateException(tr("хранилище заблокировано"))
        try {
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)) }
            val plain = JSONObject().put("s", sec.session).put("v", sec.vaultPw).toString().toByteArray()
            val ct = c.doFinal(plain); plain.fill(0)
            val f = secretFile(); val tmp = File(f.parentFile, "sync.sec.tmp")
            java.io.FileOutputStream(tmp).use { it.write(byteArrayOf(1) + iv + ct); it.fd.sync() }
            tmp.renameTo(f)
        } finally { k.fill(0) }
    }

    private fun secrets(): Secrets? {
        val f = secretFile(); if (!f.exists()) return null
        val k = secretKey() ?: return null
        return try {
            val b = f.readBytes()
            if (b.size < 1 + 12 + 16 || b[0] != 1.toByte()) return null
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, b, 1, 12)) }
            val plain = c.doFinal(b, 13, b.size - 13)
            val j = JSONObject(String(plain)); plain.fill(0)
            Secrets(j.getString("s"), j.getString("v"))
        } catch (e: Exception) { null } finally { k.fill(0) }
    }

    private fun wipeSecrets() { Media.wipeFile(secretFile()) }
}
