package dev.oragent.app.ui

import android.content.Context
import android.content.Intent

internal const val MAX_SHARED_TEXT_CHARS = 32_768

internal fun formatSharedContent(subject: String?, text: String?): String? {
    val trimmedSubject = subject?.trim()?.takeIf { it.isNotEmpty() }
    val trimmedText = text?.trim()?.takeIf { it.isNotEmpty() }

    if (trimmedSubject == null && trimmedText == null) return null
    val combined = if (trimmedText == null) {
        trimmedSubject ?: return null
    } else if (trimmedSubject == null || trimmedText.contains(trimmedSubject, ignoreCase = true)) {
        trimmedText
    } else {
        "$trimmedSubject\n$trimmedText"
    }
    return combined.take(MAX_SHARED_TEXT_CHARS)
}

internal fun mergeIntoPrompt(existingPrompt: String, sharedContent: String): String {
    val trimmedShared = sharedContent.trim()
    if (trimmedShared.isEmpty()) return existingPrompt
    if (existingPrompt.isBlank()) return "$trimmedShared\n"
    return "${existingPrompt.trimEnd()}\n$trimmedShared\n"
}

fun extractSharedText(intent: Intent?, context: Context): String? {
    if (intent == null || intent.action != Intent.ACTION_SEND) return null

    val type = intent.type
    val isTextType = type?.startsWith("text/") == true
    if (!isTextType && type != null) return null

    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
    val rawText = intent.getStringExtra(Intent.EXTRA_TEXT)
        ?.takeIf { it.isNotBlank() }
        ?: intent.clipData
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            ?.takeIf { it.isNotBlank() }

    if (type == null && subject.isNullOrBlank() && rawText == null) return null

    return formatSharedContent(subject, rawText)
}
