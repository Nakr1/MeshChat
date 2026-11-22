package ru.sibsiu.meshchat.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object KeystoreVault {

    private const val TAG = "KeystoreVault"
    private const val KEY_ALIAS = "meshchat.identity.master"
    private const val PREFS = "meshchat_vault"
    private const val PREF_KEY = "identity_v1"
    private const val KEYSTORE = "AndroidKeyStore"

    private fun masterKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun save(context: Context, identity: Identity) {
        val blob = identity.x25519Private + identity.ed25519Private
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encoded = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, masterKey())
            val encrypted = cipher.doFinal(blob)
            Base64.getEncoder().encodeToString(cipher.iv + encrypted)
        } catch (e: Exception) {

            Log.w(TAG, "Android Keystore недоступен, ключи сохранены без обёртки", e)
            "plain:" + Base64.getEncoder().encodeToString(blob)
        }
        prefs.edit().putString(PREF_KEY, encoded).apply()
    }

    fun load(context: Context): Identity? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val encoded = prefs.getString(PREF_KEY, null) ?: return null
        return try {
            val blob = if (encoded.startsWith("plain:")) {
                Base64.getDecoder().decode(encoded.removePrefix("plain:"))
            } else {
                val raw = Base64.getDecoder().decode(encoded)
                val iv = raw.copyOfRange(0, 12)
                val body = raw.copyOfRange(12, raw.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(128, iv))
                cipher.doFinal(body)
            }
            if (blob.size != 64) return null
            Identity.fromPrivateKeys(
                x25519Private = blob.copyOfRange(0, 32),
                ed25519Private = blob.copyOfRange(32, 64),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Не удалось прочитать ключи профиля", e)
            null
        }
    }
}
