package app.clahome.media

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.provider.Browser
import app.clahome.media.spotify.BrowserSignIn
import app.clahome.media.spotify.BrowserSignIn.Chrome
import app.clahome.media.spotify.PendingBrowserSignIn
import app.clahome.media.spotify.PendingBrowserSignIn.Outcome
import app.clahome.media.spotify.Pkce
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog

/**
 * The Chrome sign-in for units whose system WebView is too old: Chrome is used only when present, on and at least
 * Chromium [app.clahome.media.spotify.SignInPolicy.MIN_WEBVIEW_MAJOR]; the authorize page opens in Chrome only; the
 * exported redirect receiver acts only on the pending sign-in's state, within 10 minutes, once.
 */
@RunWith(RobolectricTestRunner::class)
class BrowserSignInTest {

    private var now = 1_000L
    private val pending = PendingBrowserSignIn(ttlMs = 600_000L) { now }
    private fun begin() = pending.start(newState = { "state-1" }, newVerifier = { "verifier-1" })

    @After
    fun tearDown() {
        BrowserSignIn.pending.clear()
    }

    // --- Chrome present / absent / too old ---

    @Test
    fun chromeIsUsedOnlyWhenInstalledEnabledAndNewEnough() {
        assertEquals(Chrome.MISSING, BrowserSignIn.chrome(installed = false, enabled = true, versionName = "138.0.7204.179"))
        assertEquals(Chrome.DISABLED, BrowserSignIn.chrome(installed = true, enabled = false, versionName = "138.0.7204.179"))
        assertEquals(Chrome.TOO_OLD, BrowserSignIn.chrome(installed = true, enabled = true, versionName = "66.0.3359.158"))
        assertEquals(Chrome.TOO_OLD, BrowserSignIn.chrome(installed = true, enabled = true, versionName = "79.0.3945.136"))
        assertEquals(Chrome.READY, BrowserSignIn.chrome(installed = true, enabled = true, versionName = "80.0.3987.99"))
        assertEquals(Chrome.READY, BrowserSignIn.chrome(installed = true, enabled = true, versionName = "138.0.7204.179"))
        assertEquals("unreadable version: not trusted", Chrome.TOO_OLD, BrowserSignIn.chrome(installed = true, enabled = true, versionName = null))
        assertEquals(Chrome.TOO_OLD, BrowserSignIn.chrome(installed = true, enabled = true, versionName = "dev"))
    }

    @Test
    fun chromeIsReadFromThePackageManager() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        assertEquals(Chrome.MISSING, BrowserSignIn.chrome(pm))
        shadowOf(pm).installPackage(chromePackage("66.0.3359.158", enabled = true))
        assertEquals(Chrome.TOO_OLD, BrowserSignIn.chrome(pm))
        shadowOf(pm).installPackage(chromePackage("138.0.7204.179", enabled = false))
        assertEquals(Chrome.DISABLED, BrowserSignIn.chrome(pm))
        shadowOf(pm).installPackage(chromePackage("138.0.7204.179", enabled = true))
        assertEquals(Chrome.READY, BrowserSignIn.chrome(pm))
    }

    // --- The authorize intent targets Chrome ---

    @Test
    fun theAuthorizePageOpensInChromeOnlyWithThePkceRequest() {
        val url = Pkce.authorizeUrl("test-client", "verifier-1", "state-1")
        val intent = BrowserSignIn.authorizeIntent(url, "app.clahome")
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("com.android.chrome", intent.`package`)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals("app.clahome", intent.getStringExtra(Browser.EXTRA_APPLICATION_ID))
        val uri = intent.data!!
        assertEquals("https", uri.scheme)
        assertEquals("accounts.spotify.com", uri.host)
        assertEquals("/authorize", uri.path)
        assertEquals("state-1", uri.getQueryParameter("state"))
        assertEquals(Pkce.REDIRECT_URI, uri.getQueryParameter("redirect_uri"))
        assertEquals(Pkce.SCOPES, uri.getQueryParameter("scope"))
        assertEquals("S256", uri.getQueryParameter("code_challenge_method"))
        assertEquals(Pkce.challenge("verifier-1"), uri.getQueryParameter("code_challenge"))
        assertFalse("the verifier never leaves the app", uri.toString().contains("verifier-1"))
    }

    @Test
    fun missingChromeOpensItsPlayStorePage() {
        val intent = BrowserSignIn.chromeStoreIntent()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("com.android.vending", intent.`package`)
        assertEquals(Uri.parse("market://details?id=com.android.chrome"), intent.data)
    }

    // --- The pending sign-in: match, mismatch, expired, reused, error ---

    @Test
    fun aMatchingRedirectYieldsTheCodeAndThePendingVerifierOnce() {
        begin()
        assertTrue(pending.isPending())
        val outcome = pending.receive("clahome://callback?code=abc&state=state-1")
        outcome as Outcome.Code
        assertEquals("abc", outcome.code)
        assertEquals("verifier-1", outcome.verifier)
        assertFalse("secrets stay out of toString", outcome.toString().contains("abc") || outcome.toString().contains("verifier-1"))
        assertFalse(pending.isPending())
        assertEquals("single use", Outcome.NoPending, pending.receive("clahome://callback?code=abc&state=state-1"))
    }

    @Test
    fun aWrongStateIsRejectedAndLeavesTheRealSignInPending() {
        begin()
        assertEquals(Outcome.StateMismatch, pending.receive("clahome://callback?code=forged&state=other"))
        assertEquals(Outcome.StateMismatch, pending.receive("clahome://callback?code=forged"))
        assertEquals("a forged error can't cancel it", Outcome.StateMismatch, pending.receive("clahome://callback?error=access_denied&state=x"))
        assertEquals(Outcome.Invalid, pending.receive("https://accounts.spotify.com/?code=abc&state=state-1"))
        assertEquals(Outcome.Invalid, pending.receive("clahome://callback?state=state-1"))
        assertTrue(pending.isPending())
        assertTrue(pending.receive("clahome://callback?code=abc&state=state-1") is Outcome.Code)
    }

    @Test
    fun aRedirectAfterTenMinutesIsExpiredAndUsedUp() {
        begin()
        now += 600_000L
        assertFalse(pending.isPending())
        assertEquals(Outcome.StateMismatch, pending.receive("clahome://callback?code=abc&state=other"))
        assertEquals(Outcome.Expired, pending.receive("clahome://callback?code=abc&state=state-1"))
        assertEquals(Outcome.NoPending, pending.receive("clahome://callback?code=abc&state=state-1"))
    }

    @Test
    fun justInsideTenMinutesStillCounts() {
        begin()
        now += 599_999L
        assertTrue(pending.receive("clahome://callback?code=abc&state=state-1") is Outcome.Code)
    }

    @Test
    fun anErrorRedirectIsACancelAndUsesTheSignInUp() {
        begin()
        assertEquals(Outcome.Denied("access_denied"), pending.receive("clahome://callback?error=access_denied&state=state-1"))
        assertEquals(Outcome.NoPending, pending.receive("clahome://callback?code=abc&state=state-1"))
    }

    @Test
    fun nothingPendingMeansNothingAccepted() {
        assertEquals(Outcome.NoPending, pending.receive("clahome://callback?code=abc&state=state-1"))
    }

    @Test
    fun reopeningChromeReusesTheLiveSignInAndStartsAFreshOneAfterExpiry() {
        val first = begin()
        val again = pending.start(newState = { "state-2" }, newVerifier = { "verifier-2" })
        assertSame("a tab already opened keeps working", first, again)
        now += 600_000L
        val fresh = pending.start(newState = { "state-2" }, newVerifier = { "verifier-2" })
        assertEquals("state-2", fresh.state)
        assertEquals(Outcome.StateMismatch, pending.receive("clahome://callback?code=abc&state=state-1"))
        assertTrue(pending.receive("clahome://callback?code=abc&state=state-2") is Outcome.Code)
    }

    @Test
    fun theResultIsHandedOverOnce() {
        begin()
        pending.deliver(pending.receive("clahome://callback?error=access_denied&state=state-1"))
        assertEquals(Outcome.Denied("access_denied"), pending.takeResult())
        assertNull(pending.takeResult())
    }

    // --- The exported redirect receiver ---

    @Test
    fun onlyAViewOfTheCallbackIsRead() {
        BrowserSignIn.pending.start(newState = { "state-1" }, newVerifier = { "verifier-1" })
        val notView = Intent(Intent.ACTION_SEND, Uri.parse("clahome://callback?code=abc&state=state-1"))
        assertEquals(Outcome.Invalid, SpotifyCallbackActivity.outcomeOf(notView, BrowserSignIn.pending))
        assertEquals(Outcome.Invalid, SpotifyCallbackActivity.outcomeOf(Intent(Intent.ACTION_VIEW), BrowserSignIn.pending))
        assertEquals(Outcome.Invalid, SpotifyCallbackActivity.outcomeOf(null, BrowserSignIn.pending))
        assertTrue(BrowserSignIn.pending.isPending())
        assertTrue(SpotifyCallbackActivity.opensSignIn(Outcome.Denied("access_denied")))
        assertTrue(SpotifyCallbackActivity.opensSignIn(Outcome.Expired))
        for (o in listOf(Outcome.NoPending, Outcome.StateMismatch, Outcome.Invalid)) assertFalse(SpotifyCallbackActivity.opensSignIn(o))
    }

    @Test
    fun aForgedRedirectOpensNothing() {
        BrowserSignIn.pending.start(newState = { "state-1" }, newVerifier = { "verifier-1" })
        val activity = launchCallback("clahome://callback?code=forged-code&state=forged-state")
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
        assertNull(BrowserSignIn.pending.takeResult())
        assertTrue(BrowserSignIn.pending.isPending())
        assertNoSecretsLogged("forged-code", "forged-state", "state-1", "verifier-1")
    }

    @Test
    fun theRealRedirectBringsTheSignInScreenBackWithTheCodeInMemoryOnly() {
        BrowserSignIn.pending.start(newState = { "state-1" }, newVerifier = { "verifier-1" })
        val activity = launchCallback("clahome://callback?code=real-code&state=state-1")
        val started = shadowOf(activity).nextStartedActivity
        assertEquals(SpotifyAuthActivity::class.java.name, started.component?.className)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertNull("no code or url in the forwarding intent", started.data)
        assertFalse(started.toUri(Intent.URI_INTENT_SCHEME).contains("real-code"))
        val result = BrowserSignIn.pending.takeResult() as Outcome.Code
        assertEquals("real-code", result.code)
        assertEquals("verifier-1", result.verifier)
        assertTrue(activity.isFinishing)
        assertNoSecretsLogged("real-code", "state-1", "verifier-1")

        // Replaying the same redirect does nothing.
        val replay = launchCallback("clahome://callback?code=real-code&state=state-1")
        assertNull(shadowOf(replay).nextStartedActivity)
        assertNull(BrowserSignIn.pending.takeResult())
    }

    private fun launchCallback(url: String): SpotifyCallbackActivity {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setClassName(RuntimeEnvironment.getApplication(), SpotifyCallbackActivity::class.java.name)
        return Robolectric.buildActivity(SpotifyCallbackActivity::class.java, intent).create().get()
    }

    private fun assertNoSecretsLogged(vararg secrets: String) {
        val lines = ShadowLog.getLogs().map { "${it.tag} ${it.msg}" }
        for (s in secrets) assertTrue("logged: $s", lines.none { it.contains(s) })
        assertTrue(lines.none { it.contains("clahome://") })
    }

    private fun chromePackage(version: String, enabled: Boolean) = PackageInfo().apply {
        packageName = "com.android.chrome"
        versionName = version
        applicationInfo = ApplicationInfo().apply {
            packageName = "com.android.chrome"
            this.enabled = enabled
        }
    }

    @Test
    fun aNewSignInGetsANewState() {
        val a = PendingBrowserSignIn(ttlMs = 1L) { now }.start()
        now += 5
        val b = PendingBrowserSignIn(ttlMs = 1L) { now }.start()
        assertNotEquals(a.state, b.state)
        assertNotEquals(a.verifier, b.verifier)
    }
}
