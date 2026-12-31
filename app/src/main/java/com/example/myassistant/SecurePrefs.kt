package com.example.myassistant

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keystore-encrypted SharedPreferences used for secret stores (llm_prefs, api_pool_prefs).
 * Values are encrypted with AES/GCM under an Android Keystore key.
 * Old plain values are migrated once when the store is opened.
 */
object SecurePrefs {
    private const val PREFIX = "enc1:"
    private const val KEYSTORE_ALIAS = "MaplePrefsMasterKey"
    private const val SET_SEP = "\u001F"

    fun get(context: Context, name: String): SharedPreferences {
        val app = context.applicationContext
        val delegate = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        migrate(delegate)
        return EncryptedSharedPreferences(delegate)
    }

    private fun getKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    internal fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        PREFIX + iv + ":" + ct
    } catch (ignored: Exception) {
        null
    }

    internal fun decrypt(stored: String): String? {
        if (!stored.startsWith(PREFIX)) return stored
        return try {
            val parts = stored.removePrefix(PREFIX).split(":", limit = 2)
            if (parts.size != 2) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                getKey(),
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (ignored: Exception) {
            null
        }
    }

    private fun migrate(delegate: SharedPreferences) {
        val all = try {
            delegate.all
        } catch (ignored: Exception) {
            return
        }
        if (all.isNullOrEmpty()) return
        val edit = delegate.edit()
        var changed = false
        for ((key, value) in all) {
            if (value is String && value.startsWith(PREFIX)) continue
            val encoded = when (value) {
                is String -> "s:$value"
                is Int -> "i:$value"
                is Long -> "l:$value"
                is Float -> "f:$value"
                is Boolean -> "b:$value"
                is Set<*> -> "set:" + value.joinToString(SET_SEP) { it.toString() }
                else -> continue
            }
            val enc = encrypt(encoded) ?: continue
            edit.putString(key, enc)
            changed = true
        }
        if (changed) {
            try {
                edit.apply()
            } catch (ignored: Exception) {
            }
        }
    }

    private class EncryptedSharedPreferences(private val delegate: SharedPreferences) : SharedPreferences {

        private fun decode(key: String): String? {
            val raw = try {
                delegate.getString(key, null)
            } catch (ignored: Exception) {
                null
            } ?: return null
            if (!raw.startsWith(PREFIX)) return "s:$raw"
            return SecurePrefs.decrypt(raw)?.takeIf { it.isNotEmpty() }
        }

        private fun decodeString(key: String): String? {
            val v = decode(key) ?: return null
            return if (v.startsWith("s:")) v.substring(2) else v
        }

        override fun getAll(): MutableMap<String, *> {
            val out = LinkedHashMap<String, Any>()
            val keys = try {
                delegate.all.keys
            } catch (ignored: Exception) {
                emptySet<String>()
            }
            for (key in keys) {
                val v = decode(key) ?: continue
                when {
                    v.startsWith("s:") -> out[key] = v.substring(2)
                    v.startsWith("i:") -> v.substring(2).toIntOrNull()?.let { out[key] = it }
                    v.startsWith("l:") -> v.substring(2).toLongOrNull()?.let { out[key] = it }
                    v.startsWith("f:") -> v.substring(2).toFloatOrNull()?.let { out[key] = it }
                    v.startsWith("b:") -> out[key] = v.substring(2).toBoolean()
                    v.startsWith("set:") -> out[key] = v.substring(4).split(SET_SEP).filter { it.isNotEmpty() }.toSet()
                }
            }
            return out
        }

        override fun getString(key: String, defValue: String?): String? = decodeString(key) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? {
            val v = decode(key) ?: return defValues
            if (!v.startsWith("set:")) return defValues
            return v.substring(4).split(SET_SEP).filter { it.isNotEmpty() }.toMutableSet()
        }

        override fun getInt(key: String, defValue: Int): Int =
            decode(key)?.takeIf { it.startsWith("i:") }?.substring(2)?.toIntOrNull() ?: defValue

        override fun getLong(key: String, defValue: Long): Long =
            decode(key)?.takeIf { it.startsWith("l:") }?.substring(2)?.toLongOrNull() ?: defValue

        override fun getFloat(key: String, defValue: Float): Float =
            decode(key)?.takeIf { it.startsWith("f:") }?.substring(2)?.toFloatOrNull() ?: defValue

        override fun getBoolean(key: String, defValue: Boolean): Boolean =
            decode(key)?.takeIf { it.startsWith("b:") }?.substring(2)?.toBoolean() ?: defValue

        override fun contains(key: String): Boolean = decode(key) != null

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val ed = delegate.edit()

            override fun putString(key: String, value: String?): SharedPreferences.Editor {
                if (value == null) ed.remove(key) else {
                    val enc = SecurePrefs.encrypt("s:$value")
                    if (enc != null) ed.putString(key, enc) else ed.remove(key)
                }
                return this
            }

            override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor {
                if (values == null) ed.remove(key) else {
                    val enc = SecurePrefs.encrypt("set:" + values.joinToString(SET_SEP))
                    if (enc != null) ed.putString(key, enc) else ed.remove(key)
                }
                return this
            }

            override fun putInt(key: String, value: Int): SharedPreferences.Editor {
                val enc = SecurePrefs.encrypt("i:$value")
                if (enc != null) ed.putString(key, enc)
                return this
            }

            override fun putLong(key: String, value: Long): SharedPreferences.Editor {
                val enc = SecurePrefs.encrypt("l:$value")
                if (enc != null) ed.putString(key, enc)
                return this
            }

            override fun putFloat(key: String, value: Float): SharedPreferences.Editor {
                val enc = SecurePrefs.encrypt("f:$value")
                if (enc != null) ed.putString(key, enc)
                return this
            }

            override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor {
                val enc = SecurePrefs.encrypt("b:$value")
                if (enc != null) ed.putString(key, enc)
                return this
            }

            override fun remove(key: String): SharedPreferences.Editor {
                ed.remove(key)
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                ed.clear()
                return this
            }

            override fun commit(): Boolean = ed.commit()

            override fun apply() {
                ed.apply()
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            delegate.registerOnSharedPreferenceChangeListener(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            delegate.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
}
