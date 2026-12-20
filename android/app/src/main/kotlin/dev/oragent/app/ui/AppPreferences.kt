package dev.oragent.app.ui

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import java.util.Locale

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getLanguage(): AppLanguage {
        return when (prefs.getString(KEY_LANGUAGE, null)) {
            AppLanguage.JAPANESE.name -> AppLanguage.JAPANESE
            AppLanguage.ENGLISH.name -> AppLanguage.ENGLISH
            // First launch (or legacy "SYSTEM"): pick an explicit language from the system locale.
            else -> if (Locale.getDefault().language.startsWith("ja")) {
                AppLanguage.JAPANESE
            } else {
                AppLanguage.ENGLISH
            }
        }
    }

    fun setLanguage(language: AppLanguage) {
        prefs.edit().putString(KEY_LANGUAGE, language.name).apply()
    }

    fun getThemeMode(): ThemeMode {
        return when (prefs.getString(KEY_THEME, null)) {
            ThemeMode.DARK.name -> ThemeMode.DARK
            ThemeMode.LIGHT.name -> ThemeMode.LIGHT
            // First launch (or legacy "SYSTEM"): pick an explicit theme from the system setting.
            else -> {
                val nightMode = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (nightMode == Configuration.UI_MODE_NIGHT_YES) ThemeMode.DARK else ThemeMode.LIGHT
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
    }

    companion object {
        private const val PREFS_NAME = "or_agent_ui_prefs"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_THEME = "theme_mode"
    }
}

fun resolveStrings(language: AppLanguage): AppStrings {
    return when (language) {
        AppLanguage.JAPANESE -> JapaneseStrings
        AppLanguage.ENGLISH -> EnglishStrings
    }
}

const val RUST_DEFAULT_CONVERSATION_TITLE = "新しいチャット"
const val RUST_IMAGE_CHAT_TITLE = "画像チャット"

fun displayConversationTitle(rawTitle: String, strings: AppStrings): String {
    return when (rawTitle) {
        RUST_DEFAULT_CONVERSATION_TITLE -> strings.untitledChat
        RUST_IMAGE_CHAT_TITLE -> strings.imageChatTitle
        else -> rawTitle
    }
}
