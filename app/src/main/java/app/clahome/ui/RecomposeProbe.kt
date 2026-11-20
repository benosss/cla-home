package app.clahome.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Counts recompositions of the Root and of each page, so tests can prove the background and the visualiser
 * animate without recomposing the tree (REQUIREMENTS J2). Off in the app: [Mark] then costs one volatile read.
 */
internal object RecomposeProbe {
    @Volatile
    var enabled = false

    private val counts = ConcurrentHashMap<String, AtomicInteger>()

    @Composable
    @NonRestartableComposable
    fun Mark(name: String) {
        if (enabled) SideEffect { counts.getOrPut(name) { AtomicInteger() }.incrementAndGet() }
    }

    fun count(name: String): Int = counts[name]?.get() ?: 0

    fun reset() = counts.clear()
}
