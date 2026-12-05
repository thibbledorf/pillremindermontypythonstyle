package com.pillreminder.android.phrases

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/**
 * The Anthropic API key, entered by the user in Settings. Stored with
 * EncryptedSharedPreferences (Android Keystore-backed), the counterpart of the macOS/iOS
 * Keychain item. Falls back to plain private prefs only if the Keystore is unusable
 * on the device. No key is ever bundled with the app.
 */
object SecretStore {
    private const val TAG = "SecretStore"
    private const val FILE = "secrets"
    private const val KEY_ANTHROPIC = "anthropic_api_key"

    @Volatile private var prefs: SharedPreferences? = null
    @Volatile var usingFallback = false
        private set

    private fun prefs(context: Context): SharedPreferences {
        prefs?.let { return it }
        synchronized(this) {
            prefs?.let { return it }
            val p = try {
                val alias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
                EncryptedSharedPreferences.create(
                    FILE,
                    alias,
                    context.applicationContext,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            } catch (e: Exception) {
                Log.w(TAG, "Encrypted prefs unavailable, using private prefs: ${e.message}")
                usingFallback = true
                context.applicationContext.getSharedPreferences(FILE + "_plain", Context.MODE_PRIVATE)
            }
            prefs = p
            return p
        }
    }

    fun anthropicKey(context: Context): String? =
        prefs(context).getString(KEY_ANTHROPIC, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setAnthropicKey(context: Context, key: String?) {
        val e = prefs(context).edit()
        if (key.isNullOrBlank()) e.remove(KEY_ANTHROPIC) else e.putString(KEY_ANTHROPIC, key.trim())
        e.apply()
    }
}
