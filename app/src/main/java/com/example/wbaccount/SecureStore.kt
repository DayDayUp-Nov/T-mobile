package com.example.wbaccount

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("wb_account_store", Context.MODE_PRIVATE)

    fun load(): MutableList<AccountProfile> {
        val cipherText = prefs.getString(KEY_ACCOUNTS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(decrypt(cipherText))
            (0 until arr.length()).map { AccountProfile.fromJson(arr.getJSONObject(it)) }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun save(accounts: List<AccountProfile>) {
        val arr = JSONArray()
        accounts.forEach { arr.put(it.toJson()) }
        putEncrypted(KEY_ACCOUNTS, arr.toString())
    }

    fun loadConfig(): OAuthConfig {
        val cipherText = prefs.getString(KEY_CONFIG, null) ?: return OAuthConfig.defaults()
        return try {
            OAuthConfig.fromJson(JSONObject(decrypt(cipherText)))
        } catch (e: Exception) {
            OAuthConfig.defaults()
        }
    }

    fun saveConfig(config: OAuthConfig) {
        putEncrypted(KEY_CONFIG, config.toJson().toString())
    }

    fun saveToken(accountId: String, token: TokenBundle) {
        putEncrypted(KEY_TOKEN_PREFIX + accountId, token.toJson().toString())
    }

    fun loadToken(accountId: String): TokenBundle? {
        val cipherText = prefs.getString(KEY_TOKEN_PREFIX + accountId, null) ?: return null
        return try {
            TokenBundle.fromJson(JSONObject(decrypt(cipherText)))
        } catch (e: Exception) {
            null
        }
    }

    fun deleteToken(accountId: String) {
        prefs.edit().remove(KEY_TOKEN_PREFIX + accountId).apply()
    }

    fun setPendingState(state: String) {
        putEncrypted(KEY_PENDING_STATE, state)
    }

    fun getPendingState(): String? {
        val cipherText = prefs.getString(KEY_PENDING_STATE, null) ?: return null
        return try {
            decrypt(cipherText)
        } catch (e: Exception) {
            null
        }
    }

    fun clearPendingState() {
        prefs.edit().remove(KEY_PENDING_STATE).apply()
    }

    fun setActiveAccount(id: String?) {
        prefs.edit().putString(KEY_ACTIVE_ACCOUNT, id ?: "").apply()
    }

    fun getActiveAccount(): String? = prefs.getString(KEY_ACTIVE_ACCOUNT, "")?.takeIf { it.isNotBlank() }

    // ---------- 豆包账号（独立凭据：doubao.com 会话 Cookie，与 WorkBuddy token 完全分开） ----------

    fun loadDoubao(): MutableList<DoubaoAccount> {
        val cipherText = prefs.getString(KEY_DOUBAO_ACCOUNTS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(decrypt(cipherText))
            (0 until arr.length()).map { DoubaoAccount.fromJson(arr.getJSONObject(it)) }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveDoubao(accounts: List<DoubaoAccount>) {
        val arr = JSONArray()
        accounts.forEach { arr.put(it.toJson()) }
        putEncrypted(KEY_DOUBAO_ACCOUNTS, arr.toString())
    }

    fun deleteDoubao(accountId: String) {
        val rest = loadDoubao().filterNot { it.id == accountId }
        saveDoubao(rest)
    }

    // ---------- TeleAgent 账号（独立凭据：X-Token，电信账号体系） ----------

    fun loadTeleagent(): MutableList<TeleagentAccount> {
        val cipherText = prefs.getString(KEY_TELEAGENT_ACCOUNTS, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(decrypt(cipherText))
            (0 until arr.length()).map { TeleagentAccount.fromJson(arr.getJSONObject(it)) }.toMutableList()
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun saveTeleagent(accounts: List<TeleagentAccount>) {
        val arr = JSONArray()
        accounts.forEach { arr.put(it.toJson()) }
        putEncrypted(KEY_TELEAGENT_ACCOUNTS, arr.toString())
    }

    fun deleteTeleagent(accountId: String) {
        saveTeleagent(loadTeleagent().filterNot { it.id == accountId })
    }

    fun exportBackup(): String {
        val root = JSONObject().apply {
            put(KEY_ACCOUNTS, prefs.getString(KEY_ACCOUNTS, "") ?: "")
            put(KEY_CONFIG, prefs.getString(KEY_CONFIG, "") ?: "")
            put(KEY_ACTIVE_ACCOUNT, prefs.getString(KEY_ACTIVE_ACCOUNT, "") ?: "")
            put(KEY_PENDING_STATE, prefs.getString(KEY_PENDING_STATE, "") ?: "")
            put(KEY_DOUBAO_ACCOUNTS, prefs.getString(KEY_DOUBAO_ACCOUNTS, "") ?: "")
            put(KEY_TELEAGENT_ACCOUNTS, prefs.getString(KEY_TELEAGENT_ACCOUNTS, "") ?: "")
        }
        val tokens = JSONObject()
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(KEY_TOKEN_PREFIX) && value is String) {
                tokens.put(key.removePrefix(KEY_TOKEN_PREFIX), value)
            }
        }
        root.put("tokens", tokens)
        return encrypt(root.toString())
    }

    fun importBackup(backup: String) {
        val root = JSONObject(decrypt(backup))
        val accountsCipher = root.optString(KEY_ACCOUNTS, "")
        val configCipher = root.optString(KEY_CONFIG, "")
        val activeAccount = root.optString(KEY_ACTIVE_ACCOUNT, "")
        val pendingState = root.optString(KEY_PENDING_STATE, "")
        val doubaoCipher = root.optString(KEY_DOUBAO_ACCOUNTS, "")
        val teleagentCipher = root.optString(KEY_TELEAGENT_ACCOUNTS, "")

        if (accountsCipher.isNotBlank()) decrypt(accountsCipher)
        if (configCipher.isNotBlank()) decrypt(configCipher)
        if (pendingState.isNotBlank()) decrypt(pendingState)
        if (doubaoCipher.isNotBlank()) decrypt(doubaoCipher)
        if (teleagentCipher.isNotBlank()) decrypt(teleagentCipher)

        val tokenCiphers = mutableMapOf<String, String>()
        val tokens = root.optJSONObject("tokens") ?: JSONObject()
        val keys = tokens.keys()
        while (keys.hasNext()) {
            val accountId = keys.next()
            val cipher = tokens.optString(accountId, "")
            if (cipher.isNotBlank()) {
                decrypt(cipher)
                tokenCiphers[accountId] = cipher
            }
        }

        val editor = prefs.edit().clear()
        if (accountsCipher.isNotBlank()) editor.putString(KEY_ACCOUNTS, accountsCipher)
        if (configCipher.isNotBlank()) editor.putString(KEY_CONFIG, configCipher)
        if (activeAccount.isNotBlank()) editor.putString(KEY_ACTIVE_ACCOUNT, activeAccount)
        if (pendingState.isNotBlank()) editor.putString(KEY_PENDING_STATE, pendingState)
        if (doubaoCipher.isNotBlank()) editor.putString(KEY_DOUBAO_ACCOUNTS, doubaoCipher)
        if (teleagentCipher.isNotBlank()) editor.putString(KEY_TELEAGENT_ACCOUNTS, teleagentCipher)
        tokenCiphers.forEach { (accountId, cipher) -> editor.putString(KEY_TOKEN_PREFIX + accountId, cipher) }
        editor.apply()
    }

    private fun putEncrypted(key: String, value: String) {
        prefs.edit().putString(key, encrypt(value)).apply()
    }

    // AndroidKeyStore 在部分机型上非线程安全：登录主线程写 token 与后台线程读 token
    // 会并发进入这里，触发 KeyStoreException/ConcurrentModification 并中断界面刷新。
    // 所有密钥访问串行化，避免并发读写。
    @Synchronized
    private fun getKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(spec)
        return generator.generateKey()
    }

    @Synchronized
    private fun encrypt(plainText: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // AndroidKeyStore 的 AES-GCM 密钥默认 randomizedEncryptionRequired=true：
        // 加密时禁止调用者自带 IV，必须由 KeyStore 生成，再从 cipher.iv 读回拼进密文。
        // 之前传 GCMParameterSpec(iv) 会抛 InvalidAlgorithmParameterException:
        // Caller-provided IV not permitted，导致所有 token/账号保存静默失败。
        cipher.init(Cipher.ENCRYPT_MODE, getKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    @Synchronized
    private fun decrypt(cipherText: String): String {
        val combined = Base64.decode(cipherText, Base64.NO_WRAP)
        if (combined.size <= 12) throw IllegalArgumentException("Invalid ciphertext")
        val iv = combined.copyOfRange(0, 12)
        val encrypted = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), StandardCharsets.UTF_8)
    }

    private companion object {
        const val KEY_ACCOUNTS = "accounts_v1"
        const val KEY_CONFIG = "oauth_config_v1"
        const val KEY_TOKEN_PREFIX = "token_"
        const val KEY_PENDING_STATE = "oauth_pending_state"
        const val KEY_ACTIVE_ACCOUNT = "active_account"
        const val KEY_DOUBAO_ACCOUNTS = "doubao_accounts_v1"
        const val KEY_TELEAGENT_ACCOUNTS = "teleagent_accounts_v1"
        const val KEY_ALIAS = "wb_account_aes_key"
    }
}
