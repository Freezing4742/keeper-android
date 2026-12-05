package com.librecrate.app.keeper

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.librecrate.app.data.vault.VaultRepository
import com.librecrate.app.domain.BackupManager
import com.librecrate.app.sync.mega.MegaClient
import com.librecrate.app.sync.mega.MegaException
import com.librecrate.app.sync.mega.MegaNode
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
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Синхронизация через MEGA. В облако уходит только резервная копия LibreCrate (vault.lcv): база и файлы внутри уже
 * зашифрованы, а сам контейнер — ключом из пароля хранителя (Argon2id). MEGA сверху шифрует своим ключом.
 * Порядок: скачать чужую копию → слить (побеждает более свежая правка) → применить удаления → выгрузить свою.
 * Если пока шла выгрузка другое устройство успело обновить копию — повторяем слияние (до 3 раз).
 */
class KeeperSync(
    private val ctx: Context,
    private val vault: VaultRepository,
    private val backup: BackupManager,
    private val store: KeeperStore,
) {
    companion object {
        const val FOLDER = "Хранитель"
        const val VAULT_NAME = "vault.lcv"
        private const val DEV_PREFIX = "dev-"
        private const val SECRET_ALIAS = "keeper_sync_v1"
    }

    data class Device(val id: String, val name: String, val at: Long, val docs: Int, val self: Boolean)
    data class State(
        val connected: Boolean = false, val email: String = "", val busy: Boolean = false,
        val lastAt: Long = 0, val lastError: String? = null, val used: Long = 0, val total: Long = 0,
        val vaultBytes: Long = 0, val devices: List<Device> = emptyList(),
        val autoOnChange: Boolean = true, val intervalMin: Int = 15, val wifiOnly: Boolean = true,
    )

    private val p = ctx.getSharedPreferences("keeper_sync", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun loadState() = State(
        connected = p.contains("session"), email = p.getString("email", "") ?: "", lastAt = p.getLong("lastAt", 0),
        lastError = p.getString("lastError", null), used = p.getLong("used", 0), total = p.getLong("total", 0),
        vaultBytes = p.getLong("vaultBytes", 0), devices = parseDevices(p.getString("devices", null)),
        autoOnChange = p.getBoolean("autoOnChange", true), intervalMin = p.getInt("intervalMin", 15), wifiOnly = p.getBoolean("wifiOnly", true),
    )

    val deviceId: String get() = p.getString("deviceId", null) ?: UUID.randomUUID().toString().also { p.edit().putString("deviceId", it).apply() }
    var deviceName: String
        get() = p.getString("deviceName", null) ?: (Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + Build.MODEL)
        set(v) { p.edit().putString("deviceName", v.trim()).apply() }

    fun setOptions(autoOnChange: Boolean? = null, intervalMin: Int? = null, wifiOnly: Boolean? = null) {
        p.edit().apply {
            autoOnChange?.let { putBoolean("autoOnChange", it) }; intervalMin?.let { putInt("intervalMin", it) }; wifiOnly?.let { putBoolean("wifiOnly", it) }
        }.apply()
        _state.value = loadState()
    }

    fun markDirty() { p.edit().putBoolean("dirty", true).apply() }

    // ------------------------------------------------------------------ вход / выход

    /** Подключить MEGA. vaultPassword — пароль хранителя (нужен, чтобы шифровать копию без участия пользователя). */
    suspend fun connect(email: String, password: String, twoFa: String?, vaultPassword: String) = withContext(Dispatchers.IO) {
        val client = MegaClient()
        val s = client.login(email.trim(), password, twoFa?.trim()?.takeIf { it.isNotEmpty() })
        p.edit().putString("session", seal(s.toJson())).putString("vaultPw", seal(vaultPassword)).putString("email", email.trim())
            .remove("remoteHandle").putBoolean("dirty", true).remove("lastError").apply()
        _state.value = loadState()
    }

    suspend fun disconnect() = withContext(Dispatchers.IO) {
        runCatching { client()?.logout() }
        p.edit().remove("session").remove("vaultPw").remove("email").remove("remoteHandle").remove("devices")
            .remove("used").remove("total").remove("lastError").apply()
        _state.value = loadState()
    }

    /** Пароль хранителя сменили на этом телефоне — запомнить новый для синхронизации. */
    fun updateVaultPassword(newPassword: String) { if (p.contains("session")) p.edit().putString("vaultPw", seal(newPassword)).putBoolean("dirty", true).apply() }

    /** Новый телефон: скачать копию из MEGA и восстановить хранилище (локального ещё нет). */
    suspend fun restoreFromCloud(email: String, password: String, twoFa: String?, vaultPassword: String): String? = withContext(Dispatchers.IO) {
        try {
            val client = MegaClient()
            val s = client.login(email.trim(), password, twoFa?.trim()?.takeIf { it.isNotEmpty() })
            val folder = client.ensureFolder(FOLDER)
            val node = client.list(folder).firstOrNull { !it.isFolder && it.name == VAULT_NAME }
                ?: return@withContext "В MEGA нет копии хранителя (папка /$FOLDER пуста)"
            val tmp = File(Media.tmpDir(ctx), "restore-${UUID.randomUUID()}.lcv")
            try {
                tmp.writeBytes(client.download(node))
                if (!backup.importBackup(tmp, vaultPassword)) return@withContext "Не удалось открыть копию — проверьте пароль хранителя"
            } finally { tmp.delete() }
            p.edit().putString("session", seal(s.toJson())).putString("vaultPw", seal(vaultPassword)).putString("email", email.trim())
                .putString("remoteHandle", node.handle).putBoolean("dirty", false).apply()
            _state.value = loadState()
            null
        } catch (e: MegaException) { e.message ?: "Ошибка MEGA" } catch (e: Exception) { "Ошибка: ${e.message}" }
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
        if (!p.contains("session")) return@withLock "MEGA не подключена"
        if (!vault.isOpen()) return@withLock "Хранилище заблокировано"
        if (!manual && !canRunNow()) return@withLock null
        _state.value = _state.value.copy(busy = true)
        val err = withContext(Dispatchers.IO) { runCatching { doSync() }.fold({ null }, { e ->
            when (e) { is MegaException -> e.message ?: "Ошибка MEGA"; else -> "Ошибка синхронизации: ${e.message}" }
        }) }
        p.edit().apply { if (err == null) { putLong("lastAt", System.currentTimeMillis()); remove("lastError") } else putString("lastError", err) }.apply()
        _state.value = loadState()
        err
    }

    private suspend fun doSync() {
        val client = client() ?: throw IllegalStateException("MEGA не подключена")
        val pw = open(p.getString("vaultPw", null)) ?: throw IllegalStateException("Нет пароля хранителя для синхронизации — подключите MEGA заново")
        val folder = client.ensureFolder(FOLDER)
        repeat(3) { attempt ->
            val nodes = client.list(folder)
            val remote = nodes.firstOrNull { !it.isFolder && it.name == VAULT_NAME }
            val known = p.getString("remoteHandle", null)
            if (remote != null && remote.handle != known) {
                val data = client.download(remote)
                vault.mergeBackup(data, pw)
                    ?: throw IllegalStateException("Не удалось открыть копию из MEGA. Если пароль хранителя меняли на другом устройстве — введите здесь тот же новый пароль")
                store.applyTombstones()
                p.edit().putString("remoteHandle", remote.handle).apply()
            }
            val dirty = p.getBoolean("dirty", false) || remote == null
            if (dirty) {
                // не затираем копию, которую другое устройство обновило, пока мы сливали
                val again = client.list(folder).firstOrNull { !it.isFolder && it.name == VAULT_NAME }
                if (again != null && again.handle != p.getString("remoteHandle", null) && attempt < 2) return@repeat
                val tmp = File(Media.tmpDir(ctx), "export-${UUID.randomUUID()}.lcv")
                try {
                    if (!backup.exportBackup(tmp, pw)) throw IllegalStateException("Не удалось подготовить копию")
                    val node = client.upload(folder, VAULT_NAME, tmp.readBytes())
                    p.edit().putString("remoteHandle", node.handle).putBoolean("dirty", false).putLong("vaultBytes", tmp.length()).apply()
                } finally { tmp.delete() }
            } else remote?.let { p.edit().putLong("vaultBytes", it.size).apply() }
            publishDevice(client, folder, nodes)
            runCatching { client.quota() }.getOrNull()?.let { (u, t) -> p.edit().putLong("used", u).putLong("total", t).apply() }
            return
        }
    }

    private suspend fun publishDevice(client: MegaClient, folder: String, nodes: List<MegaNode>) {
        val docs = runCatching { store.current().cards.size }.getOrDefault(0)
        val me = JSONObject().put("id", deviceId).put("name", deviceName).put("at", System.currentTimeMillis()).put("docs", docs)
        runCatching { client.upload(folder, "$DEV_PREFIX$deviceId.json", me.toString().toByteArray()) }
        val list = nodes.filter { !it.isFolder && it.name.startsWith(DEV_PREFIX) && it.name != "$DEV_PREFIX$deviceId.json" && it.size < 4096 }
            .mapNotNull { n -> runCatching { JSONObject(String(client.download(n))) }.getOrNull() } + me
        p.edit().putString("devices", org.json.JSONArray(list).toString()).apply()
    }

    private fun parseDevices(s: String?): List<Device> = runCatching {
        val a = org.json.JSONArray(s ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            Device(it.optString("id"), it.optString("name"), it.optLong("at"), it.optInt("docs"), it.optString("id") == deviceId)
        }.sortedWith(compareBy({ !it.self }, { -it.at }))
    }.getOrDefault(emptyList())

    private fun client(): MegaClient? {
        val s = open(p.getString("session", null)) ?: return null
        return MegaClient().apply { resume(MegaSession.fromJson(s)) }
    }

    // ------------------------------------------------------------------ секреты синхронизации (ключ Keystore этого телефона)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(SECRET_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(SECRET_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val ct = c.doFinal(plain.toByteArray())
        return Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun open(sealed: String?): String? = runCatching {
        val (iv, ct) = sealed!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv)) }
        String(c.doFinal(ct))
    }.getOrNull()
}
