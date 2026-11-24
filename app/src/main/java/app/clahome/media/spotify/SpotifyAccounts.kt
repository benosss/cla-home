package app.clahome.media.spotify

import kotlinx.serialization.Serializable

/**
 * One Spotify account CLA Home is signed in to, and the phones that use it: their names as the stock Bluetooth module
 * reports them ([app.clahome.core.CallSource.connectedPhone]). [id] is the Spotify user id (`GET /v1/me`).
 */
@Serializable
data class SpotifyAccountInfo(val id: String, val name: String, val phones: List<String> = emptyList())

/** Every account, in sign-in order, and the one in use. The first account is the default for phones linked to none. */
@Serializable
data class AccountsState(val accounts: List<SpotifyAccountInfo> = emptyList(), val activeId: String? = null) {
    val active: SpotifyAccountInfo? get() = accounts.firstOrNull { it.id == activeId } ?: accounts.firstOrNull()
}

/**
 * Several Spotify accounts, one per person; the phone connected over Bluetooth decides which one CLA Home uses (owner
 * request 2026-11-24). Pure rules, tested in `SpotifyAccountsTest`:
 *
 * - A connected phone uses the account it is linked to, else the first account (the default for other phones, e.g. a
 *   friend's). No phone connected changes nothing, so a Bluetooth drop at standby never flips the account.
 * - The first account signed in becomes the default and is linked to the phone connected at that moment. A later
 *   account is linked to nothing on its own: whoever adds it may be holding someone else's phone, so the owner links
 *   it on the Spotify page ("Use for <phone>") while that person's phone is connected.
 * - A phone is linked to one account at most: linking it moves it.
 */
object AccountRules {

    fun samePhone(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

    /**
     * A real phone name: not blank and not the car area's placeholder for a phone whose name hasn't arrived yet
     * (`CallTracker.DEFAULT_PHONE_NAME`). A placeholder never links or switches an account.
     */
    fun isNamed(phone: String?): Boolean = !phone.isNullOrBlank() && phone.trim() != PLACEHOLDER_PHONE

    /** The account [phone] uses: the one it is linked to, else the first; null with no accounts. */
    fun accountFor(state: AccountsState, phone: String): SpotifyAccountInfo? =
        state.accounts.firstOrNull { a -> a.phones.any { samePhone(it, phone) } } ?: state.accounts.firstOrNull()

    /** The state once [phone] is connected (null or unnamed: nothing changes). */
    fun forPhone(state: AccountsState, phone: String?): AccountsState {
        if (!isNamed(phone)) return state
        val id = accountFor(state, phone!!)?.id ?: return state
        return if (id == state.activeId) state else state.copy(activeId = id)
    }

    /**
     * After a sign-in as [id] ([name] its display name) with [phone] connected: a new account is added (an existing
     * one only gets its name updated). The first account is linked to [phone]; then [phone] decides the active account
     * as usual, and with no phone connected the account just signed in is used.
     */
    fun signedIn(state: AccountsState, id: String, name: String, phone: String?): AccountsState {
        val known = state.accounts.any { it.id == id }
        val accounts = if (known) state.accounts.map { if (it.id == id) it.copy(name = name) else it } else state.accounts + SpotifyAccountInfo(id, name)
        var next = state.copy(accounts = accounts)
        if (state.accounts.isEmpty() && isNamed(phone)) next = link(next, id, phone!!)
        return if (isNamed(phone)) forPhone(next, phone) else next.copy(activeId = id)
    }

    /** Links [phone] to [id] and to no other account. The active account doesn't change here (see [forPhone]). */
    fun link(state: AccountsState, id: String, phone: String): AccountsState {
        val clean = phone.trim()
        if (!isNamed(clean) || state.accounts.none { it.id == id }) return state
        val accounts = state.accounts.map { a ->
            val others = a.phones.filterNot { samePhone(it, clean) }
            if (a.id == id) a.copy(phones = others + clean) else a.copy(phones = others)
        }
        return state.copy(accounts = accounts)
    }

    /** Forgets [id] (signed out); the active account falls back to the one [phone] uses, else the first left. */
    fun remove(state: AccountsState, id: String, phone: String?): AccountsState {
        val left = state.accounts.filterNot { it.id == id }
        val kept = state.activeId?.takeIf { a -> a != id && left.any { it.id == a } }
        return forPhone(AccountsState(left, kept ?: left.firstOrNull()?.id), phone)
    }

    /** Must match `CallTracker.DEFAULT_PHONE_NAME` (car area). */
    const val PLACEHOLDER_PHONE = "Phone"
}
