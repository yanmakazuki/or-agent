package dev.oragent.app.ui

import uniffi.or_core.isSafeExternalUrl as rustIsSafeExternalUrl
import uniffi.or_core.isSafeOAuthUrl as rustIsSafeOAuthUrl

fun isSafeExternalUrl(rawUrl: String): Boolean = rustIsSafeExternalUrl(rawUrl)

fun isSafeOAuthUrl(rawUrl: String): Boolean = rustIsSafeOAuthUrl(rawUrl)
