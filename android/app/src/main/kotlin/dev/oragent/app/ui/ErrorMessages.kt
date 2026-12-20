package dev.oragent.app.ui

import uniffi.or_core.CoreException

fun CoreException.displayMessage(strings: AppStrings): String = when (this) {
    is CoreException.MissingApiKey -> strings.errMissingApiKey
    is CoreException.InvalidApiKey -> strings.errInvalidApiKey
    is CoreException.ModelNotFound -> strings.errModelNotFound(modelId)
    is CoreException.SkillNotFound -> strings.errSkillNotFound(skillId)
    is CoreException.ConversationNotFound -> strings.errConversationNotFound(conversationId)
    is CoreException.InvalidSkillFormat -> strings.errInvalidSkillFormat(reason)
    is CoreException.InvalidMemory -> strings.errInvalidMemory(reason)
    is CoreException.MemoryNotFound -> strings.errMemoryNotFound(idOrKey)
    is CoreException.IncompatibleSkillTools -> strings.errIncompatibleSkillTools(modelId, skillId)
    is CoreException.ModelLacksVisionSupport -> strings.errModelLacksVisionSupport(modelId)
    is CoreException.InvalidImage -> strings.errInvalidImage(reason)
    is CoreException.MaxToolRoundsExceeded -> strings.errMaxToolRounds(maxRounds.toInt())
    is CoreException.ApiException -> strings.errApi(status.toInt(), detail)
    is CoreException.Network -> strings.errNetwork(reason)
    is CoreException.Storage -> strings.errStorage(reason)
    is CoreException.AuthRequired -> strings.errAuthRequired(provider, detail)
    is CoreException.OAuth -> strings.errOAuth(reason)
    is CoreException.Location -> strings.errLocation(reason)
}

fun Throwable.displayMessage(strings: AppStrings): String = when (this) {
    is CoreException -> displayMessage(strings)
    else -> message?.takeIf { it.isNotBlank() } ?: strings.errUnknown
}
