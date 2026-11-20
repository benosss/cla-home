package app.clahome.core

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Mobile (SIM) data used in the current monthly period, from NetworkStatsManager (docs/REQUIREMENTS.md H9).
 *
 * @property usedBytes received + transmitted over the SIM since [periodStartWallMs].
 * @property periodStartWallMs wall-clock start of the period (local midnight on the cycle day).
 * @property limitBytes the owner's monthly allowance, or null when not set (then there is no warning level).
 * @property updatedAtWallMs wall-clock time of the reading. The platform itself updates its counters only
 *   every ~30 min, so readings can lag by that much.
 */
@Immutable
data class DataUsage(
    val usedBytes: Long,
    val periodStartWallMs: Long,
    val limitBytes: Long? = null,
    val updatedAtWallMs: Long,
) {
    /** 0..1+ of the allowance, null without a limit. */
    val fraction: Float? get() = limitBytes?.takeIf { it > 0 }?.let { usedBytes.toFloat() / it }

    /** At or above [WARN_FRACTION] of the allowance: Settings shows the usage as a warning. */
    val warning: Boolean get() = (fraction ?: 0f) >= WARN_FRACTION

    /** At or above the allowance. */
    val exceeded: Boolean get() = (fraction ?: 0f) >= 1f

    companion object {
        const val WARN_FRACTION = 0.8f
    }
}

interface DataUsageProvider {
    /** null while unknown: no SIM, no stats access, or not read yet. Refreshes while collected. */
    val state: StateFlow<DataUsage?>

    fun refresh()

    /** Sets (or clears, with null) the monthly allowance used for [DataUsage.warning]. Persisted. */
    fun setMonthlyLimit(bytes: Long?)

    /** Inert implementation for fakes and previews. */
    object Unavailable : DataUsageProvider {
        override val state: StateFlow<DataUsage?> = MutableStateFlow(null)
        override fun refresh() = Unit
        override fun setMonthlyLimit(bytes: Long?) = Unit
    }
}
