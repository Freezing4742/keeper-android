package com.librecrate.app.keeper

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Вход по отпечатку. Мастер-ключ хранилища шифруется ключом из Android Keystore, который выдаётся только после
 * подтверждения отпечатком (BIOMETRIC_STRONG) и сбрасывается при добавлении нового отпечатка в телефон.
 * Без отпечатка расшифровать сохранённый ключ нельзя даже с доступом к файлам приложения.
 */
object Bio {
    private const val ALIAS = "keeper_bio_v1"
    // вне папки encryption: её ядро целиком кладёт в резервную копию (и в MEGA), а этот ключ привязан к чипу телефона
    private fun file(ctx: Context) = File(File(ctx.noBackupFilesDir, "keeper").apply { mkdirs() }, "bio_wrapped_master_key")

    fun available(ctx: Context) = BiometricManager.from(ctx).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    fun enabled(ctx: Context) = file(ctx).isFile

    fun disable(ctx: Context) {
        file(ctx).let { if (it.exists()) { it.writeBytes(ByteArray(it.length().toInt())); it.delete() } }
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun key(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 30) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)
            }.build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run { init(spec); generateKey() }
    }

    private fun prompt(act: FragmentActivity, title: String, cipher: Cipher, onOk: (Cipher) -> Unit, onErr: (String?) -> Unit) {
        BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                val c = r.cryptoObject?.cipher
                if (c == null) onErr(tr("Отпечаток не подтверждён")) else onOk(c)
            }
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                onErr(if (code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON || code == BiometricPrompt.ERROR_CANCELED) null else msg.toString())
            }
        }).authenticate(
            BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(tr("Приложите палец"))
                .setNegativeButtonText(tr("Ввести пароль")).setAllowedAuthenticators(BIOMETRIC_STRONG).build(),
            BiometricPrompt.CryptoObject(cipher),
        )
    }

    /**
     * Подтвердить человека отпечатком (без ключа) — перед показом фразы восстановления. Если отпечатков в телефоне
     * нет, onOk сразу (хранилище и так открыто паролем). onErr(null) — отмена.
     */
    fun confirm(act: FragmentActivity, title: String, onOk: () -> Unit, onErr: (String?) -> Unit) {
        val weak = androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
        if (BiometricManager.from(act).canAuthenticate(weak) != BiometricManager.BIOMETRIC_SUCCESS) { onOk(); return }
        BiometricPrompt(act, ContextCompat.getMainExecutor(act), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) = onOk()
            override fun onAuthenticationError(code: Int, msg: CharSequence) {
                onErr(if (code == BiometricPrompt.ERROR_USER_CANCELED || code == BiometricPrompt.ERROR_NEGATIVE_BUTTON || code == BiometricPrompt.ERROR_CANCELED) null else msg.toString())
            }
        }).authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(tr("Приложите палец"))
            .setNegativeButtonText(tr("Отмена")).setAllowedAuthenticators(weak).build())
    }

    /** Включить: подтвердить отпечатком и сохранить мастер-ключ, зашифрованный ключом Keystore. */
    fun enable(act: FragmentActivity, masterKey: ByteArray, done: (String?) -> Unit) {
        val masterCopy = masterKey.copyOf()
        val c = try {
            disable(act)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }
        } catch (e: Exception) { masterCopy.fill(0); done(trf("Не удалось включить отпечаток: {0}", e.message)); return }
        prompt(act, tr("Включить вход по отпечатку"), c, { ok ->
            try {
                val ct = ok.doFinal(masterCopy)
                file(act).writeBytes(byteArrayOf(ok.iv.size.toByte()) + ok.iv + ct)
                done(null)
            } catch (e: Exception) { done(trf("Не удалось сохранить ключ: {0}", e.message)) } finally { masterCopy.fill(0) }
        }, { err -> masterCopy.fill(0); done(err ?: tr("Отменено")) })
    }

    /** Разблокировать: отпечаток → мастер-ключ. onKey получает копию ключа, вызывающий обязан её затереть. */
    fun unlock(act: FragmentActivity, onKey: (ByteArray) -> Unit, onErr: (String?) -> Unit) {
        val data = runCatching { file(act).readBytes() }.getOrNull()
        if (data == null || data.isEmpty()) { onErr(tr("Отпечаток не настроен")); return }
        val ivLen = data[0].toInt()
        if (ivLen <= 0 || data.size <= 1 + ivLen) { disable(act); onErr(tr("Сохранённый ключ повреждён — войдите паролем")); return }
        val c = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(false) ?: throw KeyPermanentlyInvalidatedException(), GCMParameterSpec(128, data.copyOfRange(1, 1 + ivLen)))
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            disable(act); onErr(tr("В телефоне изменились отпечатки — войдите паролем и включите вход по отпечатку заново")); return
        } catch (e: Exception) { onErr(trf("Отпечаток недоступен: {0}", e.message)); return }
        prompt(act, tr("Хранитель"), c, { ok ->
            try { onKey(ok.doFinal(data, 1 + ivLen, data.size - 1 - ivLen)) } catch (e: Exception) { onErr(tr("Не удалось открыть ключ")) }
        }, onErr)
    }
}
