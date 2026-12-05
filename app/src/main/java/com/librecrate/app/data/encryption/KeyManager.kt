package com.librecrate.app.data.encryption

interface KeyManager {
    fun isPasswordSet(): Boolean
    fun isFirstLaunch(): Boolean
    fun initializeDeviceKeyMode()
    fun initializeWithPassword(password: String): Boolean
    fun getMasterKeyForSession(): ByteArray?
    fun setPassword(password: String): Boolean
    fun verifyPassword(password: String): Boolean
    /** Проверить пароль, не трогая сессию (ключ в памяти не меняется ни при успехе, ни при ошибке). */
    fun checkPassword(password: String): Boolean
    fun changePassword(oldPassword: String, newPassword: String): Boolean
    fun disablePassword(): Boolean
    fun lock()

    /** Ensure the vault's KDF params are recorded on disk (`params.toml`). */
    fun ensureParamsToml() {}
}
