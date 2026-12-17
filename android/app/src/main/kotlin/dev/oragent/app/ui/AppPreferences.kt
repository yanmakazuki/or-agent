package dev.oragent.app.ui

import android.content.Context
import java.util.Locale

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getLanguage(): AppLanguage =
        enumValueOrDefault(prefs.getString(KEY_LANGUAGE, null), AppLanguage.SYSTEM)

    fun setLanguage(language: AppLanguage) {
        prefs.edit().putString(KEY_LANGUAGE, language.name).apply()
    }

    fun getThemeMode(): ThemeMode =
        enumValueOrDefault(prefs.getString(KEY_THEME, null), ThemeMode.SYSTEM)

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME, mode.name).apply()
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String?, default: T): T {
        if (raw == null) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    companion object {
        private const val PREFS_NAME = "or_agent_ui_prefs"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_THEME = "theme_mode"
    }
}

fun resolveStrings(language: AppLanguage, systemLanguageCode: String = Locale.getDefault().language): AppStrings {
    return when (language) {
        AppLanguage.JAPANESE -> JapaneseStrings
        AppLanguage.ENGLISH -> EnglishStrings
        AppLanguage.SYSTEM -> if (systemLanguageCode.startsWith("ja")) JapaneseStrings else EnglishStrings
    }
}

const val RUST_DEFAULT_CONVERSATION_TITLE = "新しいチャット"

fun displayConversationTitle(rawTitle: String, strings: AppStrings): String {
    return if (rawTitle == RUST_DEFAULT_CONVERSATION_TITLE) strings.untitledChat else rawTitle
}
