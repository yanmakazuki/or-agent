package dev.oragent.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeUrlTest {

    @Test
    fun isSafeExternalUrl_acceptsHttpAndHttps() {
        assertTrue(isSafeExternalUrl("https://example.com"))
        assertTrue(isSafeExternalUrl("http://example.com"))
        assertTrue(isSafeExternalUrl("https://example.com/path/to/page?q=1&b=2#frag"))
        assertTrue(isSafeExternalUrl("http://example.com:8080/path?x=y"))
        assertTrue(isSafeExternalUrl("HTTPS://Example.COM/Path"))
        assertTrue(isSafeExternalUrl("  https://example.com/page  "))
    }

    @Test
    fun isSafeExternalUrl_rejectsDangerousSchemes() {
        assertFalse(isSafeExternalUrl("javascript:alert(1)"))
        assertFalse(isSafeExternalUrl("intent://scan/#Intent;end"))
        assertFalse(isSafeExternalUrl("file:///etc/hosts"))
        assertFalse(isSafeExternalUrl("content://com.android.contacts/data"))
        assertFalse(isSafeExternalUrl("tel:110"))
        assertFalse(isSafeExternalUrl("data:text/html,<script>alert(1)</script>"))
    }

    @Test
    fun isSafeExternalUrl_rejectsMalformedOrSpoofedUrls() {
        assertFalse(isSafeExternalUrl("https:///nohost"))
        assertFalse(isSafeExternalUrl("https://google.com@evil.com"))
        assertFalse(isSafeExternalUrl("https://user:pass@example.com"))
        assertFalse(isSafeExternalUrl("https://example.com\n"))
        assertFalse(isSafeExternalUrl("https://example.com\r\n.evil.com"))
        assertFalse(isSafeExternalUrl("java\nscript:alert(1)"))
        assertFalse(isSafeExternalUrl(""))
        assertFalse(isSafeExternalUrl("   "))
        assertFalse(isSafeExternalUrl("not a url"))
    }

    @Test
    fun isSafeOAuthUrl_acceptsGoogleAccountsHttps() {
        assertTrue(isSafeOAuthUrl("https://accounts.google.com/o/oauth2/v2/auth?client_id=1"))
        assertTrue(isSafeOAuthUrl("HTTPS://ACCOUNTS.GOOGLE.COM/o/oauth2/v2/auth"))
    }

    @Test
    fun isSafeOAuthUrl_rejectsNonGoogleOrInsecureUrls() {
        assertFalse(isSafeOAuthUrl("http://accounts.google.com/o/oauth2/v2/auth?client_id=1"))
        assertFalse(isSafeOAuthUrl("https://accounts.google.com.evil.com/o/oauth2/v2/auth"))
        assertFalse(isSafeOAuthUrl("https://evil.com/o/oauth2/v2/auth"))
        assertFalse(isSafeOAuthUrl("https://accounts.google.com@evil.com/o/oauth2/v2/auth"))
        assertFalse(isSafeOAuthUrl("javascript:alert(1)"))
        assertFalse(isSafeOAuthUrl(""))
    }
}
