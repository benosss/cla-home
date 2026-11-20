package app.clahome.car

import app.clahome.core.CarDataSource
import app.clahome.core.CarState
import app.clahome.core.SourceHealth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

/**
 * The plug-in point for a second car data source (REQUIREMENTS E5: the "data bridge", a fallback that is
 * not built yet). Sources are in priority order: the first one whose health is OK is used; if none is OK,
 * the first one that has ever delivered a frame; otherwise the primary. Consumers see one [CarDataSource].
 *
 * Today [CarModule] has a single source (logcat) and uses it directly; adding the bridge is
 * `FallbackCarDataSource(scope, listOf(logcat, bridge))`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FallbackCarDataSource(
    private val scope: CoroutineScope,
    private val sources: List<CarDataSource>,
) : CarDataSource {

    init {
        require(sources.isNotEmpty()) { "at least one source" }
    }

    private val active: StateFlow<Int> by lazy {
        combine(sources.map { it.health }) { pick(it.toList()) }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), pick(sources.map { it.health.value }))
    }

    override val state: StateFlow<CarState> by lazy {
        active.flatMapLatest { sources[it].state }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), sources[active.value].state.value)
    }

    override val health: StateFlow<SourceHealth> by lazy {
        active.flatMapLatest { sources[it].health }
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), sources[active.value].health.value)
    }

    companion object {
        /** Index of the source to use for these healths (same order as the sources). */
        fun pick(healths: List<SourceHealth>): Int {
            val ok = healths.indexOfFirst { it.status == SourceHealth.Status.OK }
            if (ok >= 0) return ok
            val seen = healths.indexOfFirst { it.lastFrameAtMs != null }
            return if (seen >= 0) seen else 0
        }
    }
}
