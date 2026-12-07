package com.librecrate.app.keeper

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.librecrate.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Обновление приложения с GitHub: ветка `release` открытого репозитория содержит version.json и keeper.apk.
 * Проверка — не чаще раза в сутки (или по кнопке), скачивание — по кнопке или само (по настройке, по умолчанию только Wi-Fi).
 * Файл сверяется по SHA-256 из version.json; установку подтверждает пользователь (Android иначе не позволяет),
 * и система ставит APK поверх только при той же подписи.
 */
class AppUpdate(private val ctx: Context) {
    data class Info(val version: String, val code: Long, val sha256: String, val size: Long)
    data class State(
        val available: Info? = null,      // новее установленной
        val downloaded: File? = null,      // скачан и проверен
        val busy: Boolean = false,
        val progress: Int = -1,            // % скачивания
        val error: String? = null,
        val checkedAt: Long = 0,
    )

    private val prefs = ctx.getSharedPreferences("keeper_update", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(State(checkedAt = prefs.getLong("checkedAt", 0)))
    val state: StateFlow<State> = _state
    private val lock = Mutex()

    var check: Boolean
        get() = prefs.getBoolean("check", true)
        set(v) { prefs.edit().putBoolean("check", v).apply() }
    var auto: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) { prefs.edit().putBoolean("auto", v).apply() }
    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi", true)
        set(v) { prefs.edit().putBoolean("wifi", v).apply() }
    /** Скрытая пользователем версия (крестик на полоске) — до следующей новее. */
    var dismissedCode: Long
        get() = prefs.getLong("dismissed", 0)
        set(v) { prefs.edit().putLong("dismissed", v).apply() }

    private val dir get() = File(ctx.cacheDir, "update").apply { mkdirs() }

    /** При открытии приложения: проверка раз в сутки, затем автоскачивание, если включено. */
    suspend fun onAppOpen() {
        if (!check) return
        if (System.currentTimeMillis() - prefs.getLong("checkedAt", 0) < DAY_MS && _state.value.available == null) {
            restoreCached(); return
        }
        checkNow()
        val a = _state.value.available ?: return
        if (auto && _state.value.downloaded == null && (!wifiOnly || onWifi())) download(a)
    }

    /** Сразу спросить GitHub. */
    suspend fun checkNow() = lock.withLock {
        _state.value = _state.value.copy(busy = true, error = null)
        val r = runCatching { fetchInfo() }
        val now = System.currentTimeMillis()
        prefs.edit().putLong("checkedAt", now).apply()
        r.onSuccess { info ->
            val newer = info.takeIf { it.code > BuildConfig.VERSION_CODE.toLong() }
            if (newer != null) prefs.edit().putString("info", JSONObject().put("version", newer.version).put("code", newer.code)
                .put("sha256", newer.sha256).put("size", newer.size).toString()).apply()
            else { prefs.edit().remove("info").apply(); clearFiles() }
            _state.value = State(available = newer, downloaded = newer?.let { readyFile(it) }, checkedAt = now)
        }.onFailure { e ->
            _state.value = _state.value.copy(busy = false, error = trf("Не удалось проверить обновление: {0}", e.message ?: e.javaClass.simpleName), checkedAt = now)
        }
    }

    suspend fun download(info: Info) = lock.withLock {
        readyFile(info)?.let { f -> _state.value = _state.value.copy(downloaded = f, busy = false, progress = -1); return@withLock }
        _state.value = _state.value.copy(busy = true, progress = 0, error = null)
        val r = runCatching {
            withContext(Dispatchers.IO) {
                clearFiles()
                val part = File(dir, "keeper-${info.code}.apk.part")
                val md = MessageDigest.getInstance("SHA-256")
                val c = open(APK_URL)
                try {
                    val total = c.contentLengthLong.takeIf { it > 0 } ?: info.size
                    c.inputStream.use { inp ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024); var done = 0L; var n: Int
                            while (inp.read(buf).also { n = it } >= 0) {
                                out.write(buf, 0, n); md.update(buf, 0, n); done += n
                                if (total > 0) _state.value = _state.value.copy(progress = (done * 100 / total).toInt())
                            }
                        }
                    }
                } finally { c.disconnect() }
                val sha = md.digest().joinToString("") { "%02x".format(it) }
                if (!sha.equals(info.sha256, ignoreCase = true)) { part.delete(); error(tr("файл обновления повреждён (контрольная сумма не совпала)")) }
                File(dir, "keeper-${info.code}.apk").also { part.renameTo(it) }
            }
        }
        r.onSuccess { f -> _state.value = _state.value.copy(downloaded = f, busy = false, progress = -1) }
            .onFailure { e -> _state.value = _state.value.copy(busy = false, progress = -1, error = trf("Не удалось скачать обновление: {0}", e.message ?: e.javaClass.simpleName)) }
    }

    /** Нужно ли сначала разрешить установку из этого приложения. */
    fun needsInstallPermission(): Boolean = Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()

    fun permissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun installIntent(f: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.update", f)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun restoreCached() {
        val s = prefs.getString("info", null) ?: return
        val j = runCatching { JSONObject(s) }.getOrNull() ?: return
        val info = Info(j.optString("version"), j.optLong("code"), j.optString("sha256"), j.optLong("size"))
        if (info.code <= BuildConfig.VERSION_CODE.toLong()) { prefs.edit().remove("info").apply(); clearFiles(); return }
        _state.value = _state.value.copy(available = info, downloaded = readyFile(info))
    }

    private fun readyFile(info: Info): File? = File(dir, "keeper-${info.code}.apk").takeIf { it.isFile && it.length() > 0 }

    private fun clearFiles() { dir.listFiles()?.forEach { it.delete() } }

    private suspend fun fetchInfo(): Info = withContext(Dispatchers.IO) {
        val c = open(INFO_URL)
        try {
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            Info(j.getString("version"), j.getLong("code"), j.getString("sha256"), j.optLong("size"))
        } finally { c.disconnect() }
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("Cache-Control", "no-cache")
        if (c.responseCode != 200) { c.disconnect(); error("HTTP ${c.responseCode}") }
        return c
    }

    private fun onWifi(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    companion object {
        private const val BASE = "https://raw.githubusercontent.com/Freezing4742/keeper-android/release/"
        const val INFO_URL = BASE + "version.json"
        const val APK_URL = BASE + "keeper.apk"
        private const val DAY_MS = 24 * 3600_000L
    }
}
