package app.clahome.media

import app.clahome.media.spotify.AccountRules
import app.clahome.media.spotify.AccountsPersistence
import app.clahome.media.spotify.AccountsState
import app.clahome.media.spotify.ApiResult
import app.clahome.media.spotify.MemoryTokenStore
import app.clahome.media.spotify.OkHttpSpotifyApi
import app.clahome.media.spotify.SpotifyAccountInfo
import app.clahome.media.spotify.SpotifyAccountManager
import app.clahome.media.spotify.SpotifyTokens
import app.clahome.media.spotify.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several Spotify accounts, picked by the Bluetooth phone (owner request 2026-11-24). */
class SpotifyAccountsTest {

    private val owner = SpotifyAccountInfo("owner", "Bhavish", listOf("Bhavish's iPhone"))
    private val partner = SpotifyAccountInfo("partner", "Priya", listOf("Priya's iPhone"))
    private val two = AccountsState(listOf(owner, partner), activeId = "owner")

    // ---- Rules ----

    @Test
    fun aLinkedPhonePicksItsAccountAndAnyOtherPhoneTheFirst() {
        assertEquals("partner", AccountRules.forPhone(two, "Priya's iPhone").activeId)
        assertEquals("partner", AccountRules.forPhone(two, "  priya's IPHONE ").activeId)
        assertEquals("owner", AccountRules.forPhone(two.copy(activeId = "partner"), "Friend's Pixel").activeId)
        assertEquals("owner", AccountRules.forPhone(two.copy(activeId = "partner"), "Bhavish's iPhone").activeId)
    }

    @Test
    fun noPhoneOrThePlaceholderNameChangesNothing() {
        val onPartner = two.copy(activeId = "partner")
        assertEquals(onPartner, AccountRules.forPhone(onPartner, null))
        assertEquals(onPartner, AccountRules.forPhone(onPartner, " "))
        assertEquals(onPartner, AccountRules.forPhone(onPartner, AccountRules.PLACEHOLDER_PHONE))
        assertEquals(onPartner, AccountRules.link(onPartner, "owner", AccountRules.PLACEHOLDER_PHONE))
    }

    @Test
    fun theFirstSignInBecomesTheDefaultAndTakesTheConnectedPhone() {
        val s = AccountRules.signedIn(AccountsState(), "owner", "Bhavish", "Bhavish's iPhone")
        assertEquals(listOf(SpotifyAccountInfo("owner", "Bhavish", listOf("Bhavish's iPhone"))), s.accounts)
        assertEquals("owner", s.activeId)
    }

    @Test
    fun aLaterSignInIsLinkedToNoPhoneSoTheOwnersPhoneNeverMovesByAccident() {
        // The owner adds the partner's account while his own phone is connected.
        val one = AccountsState(listOf(owner), "owner")
        val s = AccountRules.signedIn(one, "partner", "Priya", "Bhavish's iPhone")
        assertEquals(listOf("Bhavish's iPhone"), s.accounts.first { it.id == "owner" }.phones)
        assertEquals(emptyList<String>(), s.accounts.first { it.id == "partner" }.phones)
        assertEquals("owner", s.activeId) // the connected phone still decides
    }

    @Test
    fun withNoPhoneConnectedTheAccountJustSignedInIsUsed() {
        val s = AccountRules.signedIn(AccountsState(listOf(owner), "owner"), "partner", "Priya", null)
        assertEquals("partner", s.activeId)
    }

    @Test
    fun signingInAgainKeepsTheLinksAndUpdatesTheName() {
        val s = AccountRules.signedIn(two, "partner", "Priya S", "Priya's iPhone")
        assertEquals(2, s.accounts.size)
        assertEquals(SpotifyAccountInfo("partner", "Priya S", listOf("Priya's iPhone")), s.accounts[1])
        assertEquals("partner", s.activeId)
    }

    @Test
    fun linkingMovesAPhoneToOneAccount() {
        val s = AccountRules.link(two, "partner", "bhavish's iphone")
        assertEquals(emptyList<String>(), s.accounts[0].phones)
        assertEquals(listOf("Priya's iPhone", "bhavish's iphone"), s.accounts[1].phones)
        assertEquals("owner", s.activeId) // link alone doesn't switch
        assertEquals("partner", AccountRules.forPhone(s, "Bhavish's iPhone").activeId)
        assertEquals(two, AccountRules.link(two, "nobody", "Bhavish's iPhone"))
    }

    @Test
    fun signingOutFallsBackToThePhonesAccountElseTheFirst() {
        val onPartner = two.copy(activeId = "partner")
        assertEquals(AccountsState(listOf(owner), "owner"), AccountRules.remove(onPartner, "partner", "Priya's iPhone"))
        val s = AccountRules.remove(onPartner, "owner", null)
        assertEquals("partner", s.activeId)
        assertNull(AccountRules.remove(AccountsState(listOf(owner), "owner"), "owner", null).activeId)
    }

    // ---- The manager (tokens per account, the old single sign-in, sign-in as another account) ----

    private val server = MockWebServer()
    private val stores = HashMap<String?, MemoryTokenStore>()
    private var saved = AccountsState()
    private var migratedTo: String? = null

    /** `/v1/me` answers with the user of the bearer token ("access-<user>"); the token endpoint issues them. */
    private var nextUser = "owner"

    @Before fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/api/token" -> MockResponse().setBody("""{"access_token":"access-$nextUser","expires_in":3600,"refresh_token":"refresh-$nextUser","scope":"a b"}""")
                "/v1/me" -> {
                    val user = request.getHeader("Authorization")!!.removePrefix("Bearer access-")
                    MockResponse().setBody("""{"id":"$user","display_name":"${user.replaceFirstChar { it.uppercase() }}"}""")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After fun tearDown() = server.shutdown()

    private fun manager() = SpotifyAccountManager(
        clientId = "test-client",
        io = Dispatchers.IO,
        persisted = object : AccountsPersistence {
            override fun load() = saved
            override fun save(state: AccountsState) { saved = state }
            override fun migrated(id: String) { migratedTo = id }
        },
        tokenStore = { id -> stores.getOrPut(id) { MemoryTokenStore() } },
        newClient = { store: TokenStore ->
            OkHttpSpotifyApi("test-client", store, Dispatchers.IO, apiBase = server.url("/v1/"), tokenUrl = server.url("/api/token"))
        },
    )

    private fun tokens(user: String) = SpotifyTokens("access-$user", "refresh-$user", System.currentTimeMillis() + 3_600_000, "a b")

    @Test
    fun theOldSingleSignInBecomesTheFirstAccountLinkedToTheConnectedPhone() = runTest {
        stores.getOrPut(null) { MemoryTokenStore() }.save(tokens("owner"))
        val m = manager()
        assertFalse(m.onPhone("Bhavish's iPhone")) // the active id was null before: no "switch" to report
        assertEquals(AccountsState(listOf(SpotifyAccountInfo("owner", "Owner", listOf("Bhavish's iPhone"))), "owner"), saved)
        assertEquals("access-owner", stores["owner"]!!.load()!!.accessToken)
        assertNull(stores[null]!!.load())
        assertEquals("owner", migratedTo)
    }

    @Test
    fun aSecondSignInAddsTheAccountWithItsOwnTokensAndThePhoneSwitchesBetweenThem() = runTest {
        stores.getOrPut(null) { MemoryTokenStore() }.save(tokens("owner"))
        val m = manager()
        nextUser = "partner"
        assertTrue(m.signIn("code", "verifier", "Bhavish's iPhone"))
        assertEquals(listOf("owner", "partner"), saved.accounts.map { it.id })
        assertEquals("access-partner", stores["partner"]!!.load()!!.accessToken)
        assertEquals("access-owner", stores["owner"]!!.load()!!.accessToken)
        assertEquals("owner", m.activeId) // his phone is still connected

        // Her phone connects: linked once on the Spotify page, then it switches by itself.
        assertTrue(m.link("partner", "Priya's iPhone"))
        assertEquals("partner", m.activeId)
        assertEquals("access-partner", m.activeTokens()!!.accessToken)
        assertTrue(m.onPhone("Bhavish's iPhone"))
        assertEquals("owner", m.activeId)
        assertTrue(m.onPhone("Priya's iPhone"))
        assertEquals("partner", m.activeId)
        assertFalse(m.onPhone(null)) // Bluetooth dropped: stays

        // The client in use talks as the active account.
        val me = (m.client().me() as ApiResult.Ok).value
        assertEquals("partner", me.id)
    }

    @Test
    fun signingOutForgetsOnlyTheAccountInUse() = runTest {
        saved = AccountsState(listOf(owner, partner), "partner")
        stores.getOrPut("owner") { MemoryTokenStore() }.save(tokens("owner"))
        stores.getOrPut("partner") { MemoryTokenStore() }.save(tokens("partner"))
        val m = manager()
        assertEquals("partner", m.signOutActive("Priya's iPhone"))
        assertNull(stores["partner"]!!.load())
        assertEquals(listOf("owner"), saved.accounts.map { it.id })
        assertEquals("owner", m.activeId)
        assertEquals("access-owner", m.activeTokens()!!.accessToken)
    }

    @Test
    fun aFailedSignInStoresNothing() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(400)
        }
        val m = manager()
        assertFalse(m.signIn("bad", "verifier", null))
        assertEquals(AccountsState(), saved)
    }
}
