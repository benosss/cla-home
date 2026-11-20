package app.clahome.system

import android.content.Context
import android.content.Intent
import android.util.Log
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.system.waze.Hidden
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The A12 rule for whatever is in front, pure so it is unit-tested. */
internal object ParkedOnlyRules {
    /**
     * May stay in front while moving: our own screens, the driving interfaces Waze and CarPlay (owner decision A12,
     * B11, B12), the stock launcher (radio, phone, the original screen's controls) and system UI (dialogs, shade).
     */
    val ALLOWED_WHILE_MOVING = setOf(
        Packages.SELF,
        Packages.WAZE,
        Packages.ZLINK,
        Packages.STOCK_LAUNCHER,
        "android",
        "com.android.systemui",
    )

    /** True when [topPackage] is a full app screen that must give way to our Home now (unknown = leave it alone). */
    fun mustLeave(topPackage: String?, moving: Boolean): Boolean =
        moving && topPackage != null && topPackage !in ALLOWED_WHILE_MOVING
}

/**
 * Enforces "full app screens only when parked" (REQUIREMENTS A12, B17) for apps that were opened while parked: the
 * tiles lock at tap time, but YT Music, Google Maps or the Play Store (with its keyboard) opened before pulling away
 * would otherwise stay in front at any speed. While moving with our Home not in front, the focused task is checked
 * every [CHECK_MS] (one binder call; needs MANAGE_ACTIVITY_STACKS, which the panel already holds) and anything not
 * allowed is covered by our Home. If the ROM won't tell us the top task, nothing happens (logged once).
 */
internal class ParkedOnlyGuard(
    private val graph: AppServices,
    private val topPackage: () -> String? = Hidden::focusedTopPackage,
) {
    private var unknownLogged = false

    /** Off the main thread: the check is a binder call every [CHECK_MS] while moving. */
    fun start(scope: CoroutineScope) {
        scope.launch(graph.env.dispatchers.default) {
            combine(graph.driving.state.map { it.moving }.distinctUntilChanged(), graph.homeVisible) { moving, home -> moving && !home }
                .distinctUntilChanged()
                .collectLatest { check ->
                    if (!check) return@collectLatest
                    while (true) {
                        enforce(graph.env.context)
                        delay(CHECK_MS)
                    }
                }
        }
    }

    private fun enforce(context: Context) {
        val top = topPackage()
        if (top == null) {
            if (!unknownLogged) Log.w(TAG, "Can't read the focused task; full-screen apps opened while parked stay up")
            unknownLogged = true
            return
        }
        if (!ParkedOnlyRules.mustLeave(top, moving = true)) return
        Log.i(TAG, "A full-screen app is in front while moving; back to Home")
        try {
            context.startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(Packages.SELF)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION),
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't bring Home to the front: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "ParkedOnlyGuard"
        const val CHECK_MS = 2_000L
    }
}
