package com.librecrate.app.keeper

import android.content.Context
import android.util.Base64
import com.librecrate.app.LibreCrateApplication
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Черновик формы документа: если хранилище блокируется, пока форма открыта с изменениями, поля и новые страницы
 * шифруются ключом хранилища (пока он ещё в памяти) и сохраняются; после входа их можно вернуть.
 * Без пароля или отпечатка черновик не прочитать. Лежит в noBackupFilesDir — в копии и MEGA не попадает.
 */
object Draft {
    class PageData(val mime: String, val label: String, val bytes: ByteArray)
    class Data(
        val cardId: String?, val catId: String?, val fields: Map<String, String>, val remind: Int,
        val labels: Map<String, String>, val removed: List<String>, val pages: List<PageData>,
        /** fields — только изменённые поля (с 1.3); false — черновик прежней версии со всеми полями формы. */
        val delta: Boolean = true,
    )

    private fun file(ctx: Context) = File(File(ctx.noBackupFilesDir, "keeper").apply { mkdirs() }, "draft.sec")
    fun exists(ctx: Context) = file(ctx).exists()
    fun discard(ctx: Context) = Media.wipeFile(file(ctx))

    private fun key(app: LibreCrateApplication): ByteArray? {
        val mk = app.encryptionManager.getMasterKeyForSession() ?: return null
        return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(mk, "HmacSHA256")) }.doFinal("keeper-draft-v1".toByteArray())
    }

    fun save(app: LibreCrateApplication, d: Data) {
        val k = key(app) ?: return
        try {
            val j = JSONObject().put("card", d.cardId ?: JSONObject.NULL).put("cat", d.catId ?: JSONObject.NULL).put("remind", d.remind)
                .put("f", JSONObject(d.fields)).put("d", 1).put("labels", JSONObject(d.labels)).put("removed", JSONArray(d.removed))
                .put("pages", JSONArray(d.pages.map { JSONObject().put("m", it.mime).put("l", it.label).put("b", Base64.encodeToString(it.bytes, Base64.NO_WRAP)) }))
            val plain = j.toString().toByteArray()
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val ct = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)) }.doFinal(plain)
            plain.fill(0)
            val f = file(app); val tmp = File(f.parentFile, "draft.sec.tmp")
            java.io.FileOutputStream(tmp).use { it.write(byteArrayOf(1) + iv + ct); it.fd.sync() }
            tmp.renameTo(f)
        } catch (_: Exception) {
        } finally { k.fill(0) }
    }

    /** Прочитать и удалить черновик. */
    fun take(app: LibreCrateApplication): Data? {
        val f = file(app); if (!f.exists()) return null
        val k = key(app) ?: return null
        return try {
            val b = f.readBytes()
            if (b.size < 29 || b[0] != 1.toByte()) return null
            val plain = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, b, 1, 12)) }.doFinal(b, 13, b.size - 13)
            val j = JSONObject(String(plain)); plain.fill(0)
            fun obj(o: JSONObject?) = buildMap { o?.keys()?.forEach { put(it, o.optString(it)) } }
            val ps = j.optJSONArray("pages") ?: JSONArray()
            Data(
                j.optString("card").takeIf { !j.isNull("card") && it.isNotEmpty() }, j.optString("cat").takeIf { !j.isNull("cat") && it.isNotEmpty() },
                obj(j.optJSONObject("f")), j.optInt("remind", -1), obj(j.optJSONObject("labels")),
                (0 until (j.optJSONArray("removed")?.length() ?: 0)).map { j.getJSONArray("removed").getString(it) },
                (0 until ps.length()).map { ps.getJSONObject(it) }.map { PageData(it.optString("m"), it.optString("l"), Base64.decode(it.optString("b"), Base64.NO_WRAP)) },
                delta = j.optInt("d", 0) == 1,
            )
        } catch (_: Exception) { null } finally { k.fill(0); Media.wipeFile(f) }
    }
}
