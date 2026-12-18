package dev.oragent.app.bridge

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import uniffi.or_core.CoreException
import uniffi.or_core.HostToolExecutor
import uniffi.or_core.SecretStore

class KeystoreSecretStore(context: Context) : SecretStore {
    private val appContext = context.applicationContext

    private val prefs by lazy {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            appContext,
            "or_agent_secrets",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    override fun getSecret(key: String): String? = prefs.getString(key, null)

    override fun setSecret(key: String, value: String?) {
        prefs.edit().apply {
            if (value.isNullOrBlank()) remove(key)
            else putString(key, value.trim())
        }.apply()
    }

    fun getOpenrouterApiKey(): String? = getSecret(KEY_API_TOKEN)

    fun hasApiKey(): Boolean = !getOpenrouterApiKey().isNullOrBlank()

    fun saveOpenrouterApiKey(apiKey: String?) = setSecret(KEY_API_TOKEN, apiKey)

    companion object {
        private const val KEY_API_TOKEN = "openrouter_api_key"
    }
}

class AndroidHostToolExecutor(@Suppress("UNUSED_PARAMETER") context: Context) : HostToolExecutor {
    override fun executeHostTool(capability: String, argumentsJson: String): String {
        throw CoreException.HostBridge("Unsupported Android capability: $capability")
    }
}
