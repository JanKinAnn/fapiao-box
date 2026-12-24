package com.tyco.fapiao_box.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 应用自有的安全存储：独立 SharedPreferences 文件 + AndroidKeyStore AES-256-GCM 密钥。
 *
 * 不再依赖 flutter_secure_storage 的内部 prefs 文件与包装格式，避免旧 Flutter 数据、
 * 插件版本差异或密钥算法标记不兼容导致新版本写入后读不到、登录态立即丢失。
 * 写入使用 commit() 并校验，失败会抛异常，由调用方提示用户而不是假装登录成功。
 */
class SecureStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("fapiao_native_secure", Context.MODE_PRIVATE)
    private val alias = "${app.packageName}.fapiao.native.secure.v1"
    private val transformation = "AES/GCM/NoPadding"
    private val gcmTagBits = 128
    private val ivLength = 12

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        } catch (_: Exception) {
            try { ks.deleteEntry(alias) } catch (_: Exception) {}
        }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun read(key: String): String? {
        val raw = try { prefs.getString(key, null) } catch (_: Exception) { null } ?: return null
        return try {
            val bytes = Base64.decode(raw, Base64.NO_WRAP)
            if (bytes.size <= ivLength) return null
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(gcmTagBits, bytes, 0, ivLength))
            String(cipher.doFinal(bytes, ivLength, bytes.size - ivLength), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun write(key: String, value: String) {
        val cipher = Cipher.getInstance(transformation)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ct = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        if (iv == null || iv.size != ivLength) throw IllegalStateException("安全存储加密初始化失败")
        val encoded = Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        if (!prefs.edit().putString(key, encoded).commit()) {
            throw IllegalStateException("无法保存登录信息，请检查设备存储空间后重试")
        }
        if (prefs.getString(key, null) != encoded) {
            throw IllegalStateException("登录信息写入校验失败，请重试")
        }
    }

    fun delete(key: String) {
        try { prefs.edit().remove(key).commit() } catch (_: Exception) {}
    }
}