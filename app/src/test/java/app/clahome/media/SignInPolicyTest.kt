package app.clahome.media

import app.clahome.media.spotify.SignInPolicy
import app.clahome.media.spotify.SignInPolicy.Callback
import app.clahome.media.spotify.SignInPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sign-in WebView lock-down (REQUIREMENTS D4/I2): only Spotify account pages, HTTPS, our own callback. */
class SignInPolicyTest {

    @Test
    fun topLevelPagesOnlyFromSpotifyAccountHostsOverHttps() {
        assertEquals(Decision.ALLOW, SignInPolicy.navigation("https://accounts.spotify.com/en/login?continue=x", mainFrame = true))
        assertEquals(Decision.ALLOW, SignInPolicy.navigation("https://challenge.spotify.com/c/abc", mainFrame = true))
        assertEquals(Decision.ALLOW, SignInPolicy.navigation("https://ACCOUNTS.spotify.com/authorize", mainFrame = true))
        for (url in listOf(
            "http://accounts.spotify.com/login",
            "https://accounts.spotify.com.evil.example/login",
            "https://evil.example/?accounts.spotify.com",
            "https://accounts.spotify.com@evil.example/",
            "https://www.spotify.com/signup",
            "https://accounts.google.com/o/oauth2/auth",
            "javascript:alert(1)",
            "file:///data/data/app.clahome/shared_prefs/spotify_tokens.xml",
            "content://app.clahome.provider/x",
            "intent://scan/#Intent;scheme=zxing;end",
            "data:text/html,<script>1</script>",
            "about:blank",
            "not a url",
        )) {
            assertEquals(url, Decision.BLOCK, SignInPolicy.navigation(url, mainFrame = true))
        }
    }

    @Test
    fun framesMayLoadHttpsOrInlineDocumentsOnly() {
        assertEquals(Decision.ALLOW, SignInPolicy.navigation("https://www.google.com/recaptcha/enterprise/anchor?k=x", mainFrame = false))
        assertEquals(Decision.ALLOW, SignInPolicy.navigation("about:blank", mainFrame = false))
        assertEquals(Decision.BLOCK, SignInPolicy.navigation("http://example.com/", mainFrame = false))
        assertEquals(Decision.BLOCK, SignInPolicy.navigation("file:///sdcard/x.html", mainFrame = false))
        assertEquals(Decision.BLOCK, SignInPolicy.navigation("intent://x#Intent;end", mainFrame = false))
        assertEquals("our callback only counts in the main frame", Decision.BLOCK, SignInPolicy.navigation("clahome://callback?code=x&state=s", mainFrame = false))
    }

    @Test
    fun subresourcesMustBeHttpsOrInline() {
        assertTrue(SignInPolicy.subresourceAllowed("https://accounts.scdn.co/sso/js/index.js"))
        assertTrue(SignInPolicy.subresourceAllowed("data:image/png;base64,AAAA"))
        assertTrue(SignInPolicy.subresourceAllowed("blob:https://accounts.spotify.com/1234"))
        assertFalse(SignInPolicy.subresourceAllowed("http://accounts.scdn.co/x.js"))
        assertFalse(SignInPolicy.subresourceAllowed("file:///system/etc/hosts"))
        assertFalse(SignInPolicy.subresourceAllowed("content://settings/system"))
    }

    @Test
    fun theCallbackIsCaughtAndItsStateChecked() {
        assertEquals(Decision.CALLBACK, SignInPolicy.navigation("clahome://callback?code=abc&state=s1", mainFrame = true))
        assertEquals(Decision.BLOCK, SignInPolicy.navigation("clahome://other?code=abc", mainFrame = true))
        assertEquals(Callback.Code("abc"), SignInPolicy.parseCallback("clahome://callback?code=abc&state=s1", "s1"))
        assertEquals(Callback.Code("a b/c"), SignInPolicy.parseCallback("clahome://callback?state=s1&code=a%20b%2Fc", "s1"))
        assertEquals(Callback.StateMismatch, SignInPolicy.parseCallback("clahome://callback?code=abc&state=forged", "s1"))
        assertEquals(Callback.StateMismatch, SignInPolicy.parseCallback("clahome://callback?code=abc", "s1"))
        assertEquals(Callback.StateMismatch, SignInPolicy.parseCallback("clahome://callback?code=abc&state=", ""))
        assertEquals(Callback.Denied("access_denied"), SignInPolicy.parseCallback("clahome://callback?error=access_denied&state=s1", "s1"))
        assertEquals(Callback.Invalid, SignInPolicy.parseCallback("clahome://callback?state=s1", "s1"))
        assertEquals(Callback.Invalid, SignInPolicy.parseCallback("https://accounts.spotify.com/?code=abc&state=s1", "s1"))
    }
}
