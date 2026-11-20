package app.clahome.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.RemoteException
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.clahome.core.AppServices
import app.clahome.core.DataUsage
import app.clahome.core.DataUsageProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.TimeZone

/** Billing-period maths, pure and unit-tested. */
internal object BillingPeriod {
    /**
     * Local midnight of the most recent [cycleDay] (1..28) at or before [nowWallMs]. Day 1 = calendar month.
     */
    fun start(nowWallMs: Long, zone: TimeZone, cycleDay: Int = 1): Long {
        val day = cycleDay.coerceIn(1, 28)
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = nowWallMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.get(Calendar.DAY_OF_MONTH) < day) cal.add(Calendar.MONTH, -1)
        cal.set(Calendar.DAY_OF_MONTH, day)
        return cal.timeInMillis
    }
}

/**
 * SIM data used this month (docs/REQUIREMENTS.md H9), from NetworkStatsManager.querySummaryForDevice over the
 * mobile networks. Needs READ_NETWORK_USAGE_HISTORY (signature|privileged, whitelisted in
 * deploy/privapp-permissions-clahome.xml) and READ_PHONE_STATE for the SIM's subscriber id (granted at deploy).
 * Reads only while collected (Settings), every [REFRESH_MS], on IO. Without access the state stays null.
 */
internal class DataUsageProviderImpl(private val graph: AppServices) : DataUsageProvider {

    private val context = graph.env.context
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val refreshes = MutableStateFlow(0)
    private val limit = MutableStateFlow<Long?>(null)
    private var limitLoaded = false
    private var reportedFailure = false

    override val state: StateFlow<DataUsage?> by lazy {
        channelFlow {
            withContext(graph.env.dispatchers.io) { loadLimit() }
            combine(refreshes, limit) { _, l -> l }.collectLatest { l ->
                while (true) {
                    send(withContext(graph.env.dispatchers.io) { read(l) })
                    delay(REFRESH_MS)
                }
            }
        }.stateIn(graph.env.scope, SharingStarted.WhileSubscribed(5_000), null)
    }

    override fun refresh() {
        refreshes.value++
    }

    override fun setMonthlyLimit(bytes: Long?) {
        val value = bytes?.takeIf { it > 0 }
        limit.value = value
        graph.env.scope.launch(graph.env.dispatchers.io) {
            prefs.edit().apply { if (value == null) remove(KEY_LIMIT) else putLong(KEY_LIMIT, value) }.apply()
        }
    }

    private fun loadLimit() {
        if (limitLoaded) return
        limitLoaded = true
        if (prefs.contains(KEY_LIMIT)) limit.value = prefs.getLong(KEY_LIMIT, 0L).takeIf { it > 0 }
    }

    @SuppressLint("MissingPermission", "HardwareIds") // READ_PHONE_STATE is checked; the id never leaves this call.
    private fun read(limitBytes: Long?): DataUsage? {
        val nsm = context.getSystemService(NetworkStatsManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val start = BillingPeriod.start(now, TimeZone.getDefault(), prefs.getInt(KEY_CYCLE_DAY, 1))
        val subscriberId = if (granted(Manifest.permission.READ_PHONE_STATE)) {
            runCatching { context.getSystemService(TelephonyManager::class.java)?.subscriberId }.getOrNull()
        } else {
            null // null = every mobile network (wildcard template)
        }
        return try {
            @Suppress("DEPRECATION") // TYPE_MOBILE is the documented argument on API 28.
            val bucket = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, subscriberId, start, now)
            reportedFailure = false
            DataUsage(
                usedBytes = (bucket.rxBytes + bucket.txBytes).coerceAtLeast(0L),
                periodStartWallMs = start,
                limitBytes = limitBytes,
                updatedAtWallMs = now,
            )
        } catch (e: SecurityException) {
            fail("no access to network stats (READ_NETWORK_USAGE_HISTORY)")
        } catch (e: RemoteException) {
            fail("stats service error")
        } catch (e: RuntimeException) {
            fail(e.javaClass.simpleName)
        }
    }

    private fun fail(why: String): DataUsage? {
        if (!reportedFailure) Log.w(TAG, "Data usage unavailable: $why")
        reportedFailure = true
        return null
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "DataUsage"
        const val PREFS = "data_usage"
        const val KEY_LIMIT = "limit_bytes"
        const val KEY_CYCLE_DAY = "cycle_day"
        const val REFRESH_MS = 5 * 60_000L
    }
}
