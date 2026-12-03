package app.clahome.system.diag

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import app.clahome.BuildConfig
import app.clahome.CrashGuard
import app.clahome.car.BootId
import app.clahome.core.AppServices
import app.clahome.core.Packages
import app.clahome.core.Page
import app.clahome.core.StockHooks
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Whether the UI has the secret Send-to-CLA setup QR on screen. The UI reports it with [report] when it reveals or
 * hides the code (docs/requests/ui.md); until it does, [current] is null and the dump falls back to "possible" while
 * Settings is in front (see [setupCodeExposure]). Holds a flag only, never the code.
 */
object SetupCodeReport {
    private val revealed = AtomicReference<Boolean?>(null)

    fun report(isRevealed: Boolean) = revealed.set(isRevealed)

    fun current(): Boolean? = revealed.get()

    /** Back to "the UI doesn't report" (tests). */
    internal fun clear() = revealed.set(null)
}

/**
 * The service dump (docs/CAR-TEST.md): gathers a [DiagnosticsSnapshot] from the app graph and the platform and prints
 * it with [DiagnosticsDump.format]. Reached only through `dumpsys`, which requires android.permission.DUMP (adb shell,
 * system): nothing new is exported.
 */
internal object DiagnosticsCollector {

    /** The facts that come from the platform rather than the graph (so the graph part is testable with fakes). */
    class Platform(
        val versionName: String,
        val versionCode: Long,
        val buildType: String,
        val install: String,
        val sdk: Int,
        val otherVersions: Map<String, String?>,
        val deviceUptimeMs: Long,
        val processUptimeMs: Long,
        val crashCount: Int,
        val safeMode: Boolean,
        val frames: CanFrameStats.Result?,
        val framesError: String?,
    )

    /** `dumpsys activity service app.clahome/.system.CarCoreService [--no-frames]`. Never throws. */
    fun dump(context: Context, graph: AppServices, args: Array<out String>?, writer: PrintWriter) {
        try {
            val withFrames = args?.contains("--no-frames") != true
            val platform = platform(context, withFrames)
            val secrets = listOfNotNull(runCatching { graph.sendToCar.publishUrl() }.getOrNull())
            writer.print(DiagnosticsDump.format(snapshot(graph, platform), secrets))
        } catch (e: RuntimeException) {
            // The class name only: an exception message could carry anything.
            writer.println(DiagnosticsDump.HEADER)
            writer.println("error: ${e.javaClass.simpleName}")
        }
        writer.flush()
    }

    /** The graph part of the snapshot: current values only, no subscriptions, nothing started. */
    fun snapshot(graph: AppServices, p: Platform): DiagnosticsSnapshot {
        val car = graph.carData.state.value
        val driving = graph.driving.state.value
        val stock = graph.stockEvents.status.value
        val overlays = graph.overlays.state.value
        val waze = graph.waze.diagnostics.value
        val media = graph.media.state.value
        val connectivity = graph.connectivity.state.value
        val homeVisible = graph.homeVisible.value
        val page = runCatching { graph.navigator.page.value }.getOrNull()
        val qrAvailable = runCatching { graph.sendToCar.publishUrl() != null }.getOrDefault(true)
        return DiagnosticsSnapshot(
            versionName = p.versionName,
            versionCode = p.versionCode,
            buildType = p.buildType,
            install = p.install,
            sdk = p.sdk,
            otherVersions = p.otherVersions,
            canboxVersion = car.canboxVersion,
            deviceUptimeMs = p.deviceUptimeMs,
            processUptimeMs = p.processUptimeMs,
            car = graph.carData.health.value,
            carStale = car.stale,
            carHasData = car.hasData,
            nowMs = graph.env.clock.nowMs(),
            frames = p.frames,
            framesError = p.framesError,
            speedSource = driving.speedSource,
            speedKmh = driving.speedKmh,
            moving = driving.moving,
            night = driving.night,
            standby = stock.standby,
            standbyRestored = stock.restored,
            homeVisible = homeVisible,
            page = page,
            overlayVisible = overlays.visible,
            overlayWaiting = overlays.waiting,
            overlaySuppressed = overlays.suppressed,
            wazePreferred = waze.preferred,
            wazeActive = waze.active,
            wazeStrategy = graph.waze.strategy.value,
            wazeLastError = waze.lastError,
            wazeEvents = waze.log,
            nextTurnShown = graph.nextTurn.nextTurn.value != null,
            relayState = graph.sendToCar.status.value.state,
            mediaPackage = media?.appPackage,
            mediaPlaying = media?.isPlaying,
            visualizer = graph.visualizer.mode.value,
            handoff = graph.spotify.status.value,
            call = graph.calls.state.value,
            phoneConnected = graph.calls.connectedPhone.value != null,
            connection = connectivity.kind,
            internet = connectivity.internet,
            crashCount = p.crashCount,
            safeMode = p.safeMode,
            stockServiceProblem = (graph.stockLauncher as? StockHooks)?.stockServiceProblem?.value,
            setupCode = setupCodeExposure(SetupCodeReport.current(), homeVisible, page, qrAvailable),
        )
    }

    /**
     * The setup QR exists only on Settings and only with a provisioned topic; the UI hides it when Settings goes or the
     * car moves. Without a report from the UI, Settings in front with a topic counts as "possible" (fail safe).
     */
    fun setupCodeExposure(reported: Boolean?, homeVisible: Boolean, page: Page?, qrAvailable: Boolean): SetupCodeExposure = when {
        reported == true -> SetupCodeExposure.REVEALED
        !qrAvailable || !homeVisible || page != Page.SETTINGS -> SetupCodeExposure.HIDDEN
        reported == false -> SetupCodeExposure.HIDDEN
        else -> SetupCodeExposure.POSSIBLE
    }

    fun platform(context: Context, withFrames: Boolean): Platform {
        val pm = context.packageManager
        val self = runCatching { pm.getPackageInfo(context.packageName, 0) }.getOrNull()
        val (frames, framesError) = if (withFrames) canFrameStats() else null to "skipped (--no-frames)"
        return Platform(
            versionName = self?.versionName ?: BuildConfig.VERSION_NAME,
            versionCode = self?.longVersionCode ?: BuildConfig.VERSION_CODE.toLong(),
            buildType = BuildConfig.BUILD_TYPE,
            install = installKind(context.applicationInfo.flags),
            sdk = Build.VERSION.SDK_INT,
            otherVersions = linkedMapOf(
                "waze" to versionOf(pm, Packages.WAZE),
                "spotify" to versionOf(pm, Packages.SPOTIFY),
                "zlink" to versionOf(pm, Packages.ZLINK),
                "stock" to versionOf(pm, Packages.STOCK_LAUNCHER),
                "webview" to runCatching { WebView.getCurrentWebViewPackage()?.versionName }.getOrNull(),
            ),
            deviceUptimeMs = SystemClock.elapsedRealtime(),
            processUptimeMs = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime(),
            crashCount = crashCount(context),
            safeMode = CrashGuard.isTripped(context),
            frames = frames,
            framesError = framesError,
        )
    }

    /** From the ApplicationInfo flags: a /system app, a /data update of one, or a plain /data app. */
    fun installKind(flags: Int): String = when {
        flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0 -> "system+update"
        flags and ApplicationInfo.FLAG_SYSTEM != 0 -> "system"
        else -> "data"
    }

    private fun versionOf(pm: PackageManager, pkg: String): String? =
        runCatching { pm.getPackageInfo(pkg, 0).versionName ?: "?" }.getOrNull()

    /**
     * Crashes recorded by [CrashGuard] in this boot for any build (its record in device-protected storage holds
     * `boot=` and `times=` lines: timestamps only).
     */
    private fun crashCount(context: Context): Int = try {
        val f = File(context.createDeviceProtectedStorageContext().filesDir, CRASH_GUARD_FILE)
        if (!f.isFile) {
            0
        } else {
            val map = f.readLines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            if (map["boot"] != BootId.current) 0 else map["times"].orEmpty().split(',').count { it.toLongOrNull() != null }
        }
    } catch (_: IOException) {
        0
    } catch (_: RuntimeException) {
        0
    }

    /** Runs `logcat -d` for the CAN tag (READ_LOGS, privileged) with a hard time limit, and computes the rates. */
    private fun canFrameStats(): Pair<CanFrameStats.Result?, String?> {
        val process = try {
            ProcessBuilder(LOGCAT, "-d", "-b", "main", "-v", "time", "-v", "uid", "-s", "${CanFrameStats.TAG}:D")
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            return null to "logcat failed: ${e.javaClass.simpleName}"
        }
        val watchdog = Thread {
            try {
                if (!process.waitFor(LOGCAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) process.destroyForcibly()
            } catch (_: InterruptedException) {
                process.destroyForcibly()
            }
        }.apply {
            isDaemon = true
            start()
        }
        return try {
            process.outputStream.close()
            val lines = process.inputStream.bufferedReader().lineSequence().take(MAX_LOG_LINES).toList()
            CanFrameStats.compute(lines.asSequence(), System.currentTimeMillis(), ZoneId.systemDefault()) to null
        } catch (e: IOException) {
            null to "logcat read failed: ${e.javaClass.simpleName}"
        } finally {
            process.destroy()
            watchdog.interrupt()
        }
    }

    private const val LOGCAT = "/system/bin/logcat"
    private const val LOGCAT_TIMEOUT_MS = 3_000L
    private const val MAX_LOG_LINES = 50_000

    /** CrashGuard's record file name in device-protected storage (app.clahome.CrashGuard). */
    private const val CRASH_GUARD_FILE = "crash_guard"
}
