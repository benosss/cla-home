package app.clahome.media.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The Spotify accounts CLA Home is signed in to (rules in [AccountRules]): their list in the private `spotify_accounts`
 * preferences, each account's tokens in its own encrypted blob ([EncryptedTokenStore.create] with its id), and one
 * [OkHttpSpotifyApi] per account. [client] is the account in use; [ActiveAccountApi] reads it per call.
 *
 * The single sign-in from before (blob `blob`, account unknown) keeps working as it is until [migrate] has asked
 * Spotify whose it is (`GET /me`, online): then it becomes the first account, under its own id.
 *
 * Blocking (Keystore, preferences): call off the main thread.
 */
internal class SpotifyAccountManager(
    private val clientId: String,
    private val io: CoroutineDispatcher,
    private val persisted: AccountsPersistence,
    private val tokenStore: (accountId: String?) -> TokenStore,
    private val newClient: (TokenStore) -> OkHttpSpotifyApi = { OkHttpSpotifyApi(clientId, it, io) },
) {

    private val _state = MutableStateFlow(persisted.load())
    val state: StateFlow<AccountsState> = _state.asStateFlow()

    private val clients = HashMap<String?, OkHttpSpotifyApi>()
    private val changes = Mutex()

    /** The id of the account in use; null = the single sign-in from before (or none). */
    val activeId: String? get() = _state.value.active?.id

    /** The client of the account in use. */
    fun client(): OkHttpSpotifyApi = clientFor(activeId)

    /** The stored tokens of the account in use; null = signed out. Throws [TokenStoreUnavailable]. */
    fun activeTokens(): SpotifyTokens? = store(activeId).load()

    /**
     * Makes the account [phone] uses the active one ([AccountRules.forPhone]). True when it changed. Also moves the
     * old single sign-in over first, when it is still there.
     */
    suspend fun onPhone(phone: String?): Boolean = changes.withLock {
        migrateLocked(phone)
        update { AccountRules.forPhone(it, phone) }
    }

    /**
     * Finishes a sign-in: exchanges [code], asks Spotify whose account it is, stores the tokens under that account and
     * adds it ([AccountRules.signedIn]). False when Spotify refused or the network failed; nothing is stored then.
     */
    suspend fun signIn(code: String, verifier: String, phone: String?): Boolean = changes.withLock {
        migrateLocked(phone)
        val pending = MemoryTokenStore()
        val api = newClient(pending)
        if (api.exchangeCode(code, verifier) !is ApiResult.Ok) return@withLock false
        val user = (api.me() as? ApiResult.Ok)?.value ?: return@withLock false
        val tokens = pending.load() ?: return@withLock false
        try {
            store(user.id).save(tokens)
        } catch (e: TokenStoreUnavailable) {
            return@withLock false
        }
        synchronized(clients) { clients.remove(user.id) } // a fresh client reads the new tokens
        update { AccountRules.signedIn(it, user.id, displayName(user), phone) }
        true
    }

    /** Links [phone] to account [id] ("Use for <phone>"); [phone] is the connected one, so it switches to [id]. */
    suspend fun link(id: String, phone: String): Boolean = changes.withLock {
        update { AccountRules.forPhone(AccountRules.link(it, id, phone), phone) }
    }

    /** Signs out of the account in use: its tokens are deleted and it is forgotten. Returns the id it had (null: the old sign-in). */
    suspend fun signOutActive(phone: String?): String? = changes.withLock {
        val id = activeId
        runCatching { store(id).clear() }
        synchronized(clients) { clients.remove(id) }
        if (id != null) update { AccountRules.remove(it, id, phone) }
        id
    }

    /** Moves the single sign-in from before (blob `blob`) to its own account. Online only; tried again on every [onPhone]. */
    private suspend fun migrateLocked(phone: String?) {
        if (_state.value.accounts.isNotEmpty()) return
        val legacy = store(null)
        val tokens = runCatching { legacy.load() }.getOrNull() ?: return
        val user = (clientFor(null).me() as? ApiResult.Ok)?.value ?: return
        // The client may have refreshed them during /me: take what is stored now.
        val current = runCatching { legacy.load() }.getOrNull() ?: tokens
        try {
            store(user.id).save(current)
        } catch (e: TokenStoreUnavailable) {
            return
        }
        update { AccountRules.signedIn(it, user.id, displayName(user), phone) }
        persisted.migrated(user.id)
        runCatching { legacy.clear() }
        synchronized(clients) { clients.remove(null) }
    }

    private fun update(change: (AccountsState) -> AccountsState): Boolean {
        val before = _state.value
        val after = change(before)
        if (after == before) return false
        persisted.save(after)
        _state.value = after
        return before.active?.id != after.active?.id
    }

    private fun store(accountId: String?): TokenStore = tokenStore(accountId)

    private fun clientFor(accountId: String?): OkHttpSpotifyApi = synchronized(clients) {
        clients.getOrPut(accountId) { newClient(store(accountId)) }
    }

    private fun displayName(user: SpotifyUser): String = user.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: user.id

    companion object {
        fun create(context: Context, clientId: String, io: CoroutineDispatcher): SpotifyAccountManager {
            val app = context.applicationContext
            return SpotifyAccountManager(clientId, io, PrefsAccountsPersistence(app), tokenStore = { id -> EncryptedTokenStore.create(app, id) })
        }
    }
}

/** Where the account list lives. Preferences on the device, a variable in tests. */
internal interface AccountsPersistence {
    fun load(): AccountsState
    fun save(state: AccountsState)

    /** The old single sign-in is now account [id]: per-account settings that were global move to it. */
    fun migrated(id: String) {}
}

/** The account list as JSON in the private `spotify_accounts` preferences (no tokens: those stay encrypted). */
private class PrefsAccountsPersistence(private val context: Context) : AccountsPersistence {
    private val prefs: SharedPreferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): AccountsState = prefs.getString(KEY, null)?.let {
        try {
            json.decodeFromString(AccountsState.serializer(), it)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    } ?: AccountsState()

    @SuppressLint("ApplySharedPref")
    override fun save(state: AccountsState) {
        prefs.edit().putString(KEY, json.encodeToString(AccountsState.serializer(), state)).commit()
    }

    override fun migrated(id: String) = SpotifyHandoffPrefs.moveToAccount(context, id)

    private companion object {
        const val FILE = "spotify_accounts"
        const val KEY = "state"
    }
}
