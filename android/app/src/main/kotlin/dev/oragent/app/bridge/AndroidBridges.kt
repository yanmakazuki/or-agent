package dev.oragent.app.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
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

    override fun getOpenrouterApiKey(): String? = prefs.getString(KEY_API_TOKEN, null)

    fun hasApiKey(): Boolean = !getOpenrouterApiKey().isNullOrBlank()

    fun saveOpenrouterApiKey(apiKey: String?) {
        prefs.edit().apply {
            if (apiKey.isNullOrBlank()) remove(KEY_API_TOKEN)
            else putString(KEY_API_TOKEN, apiKey.trim())
        }.apply()
    }

    companion object {
        private const val KEY_API_TOKEN = "openrouter_api_key"
    }
}

class AndroidHostToolExecutor(context: Context) : HostToolExecutor {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun executeHostTool(capability: String, argumentsJson: String): String {
        return when (capability) {
            "clipboard.read" -> runOnMainSync {
                val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                manager.primaryClip?.getItemAt(0)?.coerceToText(appContext)?.toString().orEmpty()
            }
            "clipboard.write" -> {
                val textToCopy = runCatching {
                    JSONObject(argumentsJson).optString("text", argumentsJson)
                }.getOrDefault(argumentsJson)
                runOnMainSync {
                    val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    manager.setPrimaryClip(ClipData.newPlainText("or-agent", textToCopy))
                    "Copied ${textToCopy.length} characters to clipboard."
                }
            }
            else -> throw CoreException.HostBridge("Unsupported Android capability: $capability")
        }
    }

    private fun <T> runOnMainSync(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return block()
        }
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<Result<T>>()
        mainHandler.post {
            resultRef.set(runCatching(block))
            latch.countDown()
        }
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw CoreException.HostBridge("Timed out waiting for Android main thread")
        }
        return resultRef.get().getOrElse { err ->
            throw CoreException.HostBridge(err.message ?: "Host execution error")
        }
    }
}
