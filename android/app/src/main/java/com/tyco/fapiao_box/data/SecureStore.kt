package com.tyco.fapiao_box.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * 与 flutter_secure_storage 10.3.1 的 Android 存储格式兼容：
 * - 数据 prefs: FlutterSecureStorage；key 加前缀 + "_"
 * - 值: Base64(IV + AES 密文)，默认 RSA-OAEP + AES-GCM；无标记旧数据回退 RSA-PKCS1 + AES-CBC
 * - AES 包装密钥保存在 FlutterSecureKeyStorage，由 AndroidKeyStore RSA 密钥加密
 */
class SecureStore(context: Context) {
    private val app = context.applicationContext
    private val dataPrefs = app.getSharedPreferences("FlutterSecureStorage", Context.MODE_PRIVATE)
    private val keyPrefs = app.getSharedPreferences("FlutterSecureKeyStorage", Context.MODE_PRIVATE)

    private val keyPrefix = "VGhpcyBpcyB0aGUgcHJlZml4IGZvciBhIHNlY3VyZSBzdG9yYWdlCg_"
    private val keyStorageKey = "AESVGhpcyBpcyB0aGUga2V5IGZvciBhIHNlY3VyZSBzdG9yYWdlIEFFUyBLZXkK"
    private val kAlg = "FlutterSecureSAlgorithmKey"
    private val sAlg = "FlutterSecureSAlgorithmStorage"

    private fun prefKey(key: String) = "$keyPrefix$key"

    private fun oaepAlias() = "${app.packageName}.FlutterSecureStoragePluginKeyOAEP"
    private fun legacyAlias() = "${app.packageName}.FlutterSecureStoragePluginKey"

    fun read(key: String): String? {
        val raw = try { dataPrefs.getString(prefKey(key), null) } catch (_: Exception) { null } ?: return null
        return try { decrypt(raw) } catch (_: Exception) { null }
    }

    fun write(key: String, value: String) {
        try {
            val enc = encrypt(value)
            dataPrefs.edit().putString(prefKey(key), enc).apply()
            dataPrefs.edit()
                .putString(kAlg, "RSA_ECB_OAEPwithSHA_256andMGF1Padding")
                .putString(sAlg, "AES_GCM_NoPadding").apply()
        } catch (_: Exception) {
            // 安全存储失败不影响本地功能，仅表现为会话不可保存
        }
    }

    fun delete(key: String) {
        try { dataPrefs.edit().remove(prefKey(key)).apply() } catch (_: Exception) {}
    }

    // ---------- 加密 ----------

    private fun encrypt(plain: String): String {
        val aesKey = getOrCreateAesKey()
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, iv))
        val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    private fun decrypt(raw: String): String {
        val bytes = Base64.decode(raw, Base64.DEFAULT)
        // 先尝试 AES-GCM + RSA-OAEP（当前默认）
        try {
            val aesKey = getExistingAesKey(oaepAlias(), true)
            if (aesKey != null && bytes.size > 12) {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), GCMParameterSpec(128, bytes, 0, 12))
                return String(c.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
            }
        } catch (_: Exception) {}
        // 回退旧版 AES-CBC + RSA-PKCS1（IV 16 字节）
        try {
            val aesKey = getExistingAesKey(legacyAlias(), false)
            if (aesKey != null && bytes.size > 16) {
                val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(bytes, 0, 16))
                return String(c.doFinal(bytes, 16, bytes.size - 16), Charsets.UTF_8)
            }
        } catch (_: Exception) {}
        throw IllegalStateException("decrypt failed")
    }

    private fun getExistingAesKey(rsaAlias: String, oaep: Boolean): ByteArray? {
        val stored = keyPrefs.getString(keyStorageKey, null) ?: return null
        return try {
            val rsaCipher = Cipher.getInstance(if (oaep) "RSA/ECB/OAEPWithSHA-256AndMGF1Padding" else "RSA/ECB/PKCS1Padding")
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val priv = ks.getKey(rsaAlias, null) as? java.security.PrivateKey ?: return null
            if (oaep) rsaCipher.init(Cipher.DECRYPT_MODE, priv, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
            else rsaCipher.init(Cipher.DECRYPT_MODE, priv)
            val wrapped = Base64.decode(stored, Base64.DEFAULT)
            val dec = rsaCipher.doFinal(wrapped)
            if (dec.size == 32) dec else try { Base64.decode(String(dec), Base64.DEFAULT) } catch (_: Exception) { dec }
        } catch (_: Exception) { null }
    }

    private fun getOrCreateAesKey(): ByteArray {
        getExistingAesKey(oaepAlias(), true)?.let { return it }
        val kg = KeyGenerator.getInstance("AES")
        kg.init(256)
        val aesKey = kg.generateKey().encoded
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(oaepAlias())) {
            val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            kpg.initialize(KeyGenParameterSpec.Builder(oaepAlias(), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .build())
            kpg.generateKeyPair()
        }
        val pub = ks.getCertificate(oaepAlias()).publicKey
        val c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        c.init(Cipher.ENCRYPT_MODE, pub, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
        val wrapped = c.doFinal(aesKey)
        keyPrefs.edit().putString(keyStorageKey, Base64.encodeToString(wrapped, Base64.NO_WRAP)).apply()
        return aesKey
    }

    companion object {
        fun legacyKey(name: String) = name
    }
}