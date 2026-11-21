package app.clahome.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The car-test kit (docs/CAR-TEST.md): deploy/preflight.sh, update.sh, collect.sh, and the additions to install.sh and
 * rollback.sh. Every script runs with --dry-run through the fake adb (`deploy/testing/adb`, which records every argv)
 * and the fake build tools (`deploy/testing/sdk`), never against a device. A fake ntfy topic sits in a scratch HOME so
 * the tests can prove it never reaches a command line (the real one is never read).
 */
class CarTestKitScriptsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val topic = "fake_topic_for_tests_0123456789a" // fake (32 chars): never the real one
    private lateinit var deploy: File
    private lateinit var home: File
    private lateinit var adbDir: File
    private lateinit var apk: File

    private class Run(val exit: Int, val output: String, val argv: List<List<String>>) {
        val shell: List<String> get() = argv.filter { it.firstOrNull() == "shell" }.map { it.drop(1).joinToString(" ") }
    }

    @Before
    fun setUp() {
        deploy = listOf(File("../deploy"), File("deploy")).firstOrNull { File(it, "common.sh").isFile }?.canonicalFile
            ?: throw AssertionError("deploy/ not found from ${File(".").canonicalPath}")
        assumeTrue("bash is needed to run the deploy scripts", ok("bash", "-c", "true"))
        assumeTrue("shasum or sha1sum is needed", ok("bash", "-c", "command -v shasum || command -v sha1sum"))
        home = tmp.newFolder("home")
        adbDir = tmp.newFolder("adb")
        apk = tmp.newFile("ClaHome-release.apk").apply { writeText("not a real apk") }
        File(home, ".config/cla-home").apply { mkdirs() }.resolve("ntfy_topic").writeText("$topic\n")
    }

    private fun ok(vararg cmd: String): Boolean = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        p.inputStream.readBytes()
        p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (_: java.io.IOException) {
        false
    }

    private fun run(script: String, vararg args: String, serial: String? = "10.0.0.2:5555", env: Map<String, String> = emptyMap()): Run {
        File(adbDir, "argv.log").delete()
        val pb = ProcessBuilder(listOf("bash", File(deploy, script).path) + args).redirectErrorStream(true)
        pb.environment().apply {
            put("HOME", home.path)
            put("FAKE_ADB_DIR", adbDir.path)
            put("ANDROID_HOME", File(deploy, "testing/sdk").path)
            put("PATH", File(deploy, "testing").path + File.pathSeparator + (System.getenv("PATH") ?: "/usr/bin:/bin"))
            remove("ANDROID_SERIAL")
            if (serial != null) put("ANDROID_SERIAL", serial)
            putAll(env)
        }
        val p = pb.start()
        p.outputStream.close() // no terminal: nothing may wait for input
        val output = p.inputStream.bufferedReader().readText()
        assertTrue("$script timed out", p.waitFor(60, TimeUnit.SECONDS))
        val log = File(adbDir, "argv.log")
        val argv = if (log.isFile) log.readLines().map { it.split('\u001f').dropLast(1) } else emptyList()
        return Run(p.exitValue(), output, argv)
    }

    // ---------------------------------------------------------------------------------------------------------
    // What counts as changing the unit.

    private val mutatingVerbs = setOf(
        "install", "install-multiple", "uninstall", "push", "reboot", "remount", "root", "unroot", "disable-verity",
        "enable-verity", "sideload", "tcpip", "usb", "sync", "restore", "emu",
    )
    private val mutatingShell = Regex(
        """(^|[;&|]\s*)(""" +
            """pm\s+(install|uninstall|disable|enable|grant|revoke|hide|unhide|clear|set-|reset-|suspend|trim)|""" +
            """cmd\s+package\s+(compile|install|uninstall|set-home-activity|disable|enable|clear|bg-dexopt|force-dex)|""" +
            """cmd\s+notification\s+(allow|disallow)|settings\s+(put|delete|reset)|mount\b|umount\b|rm\b|mv\b|cp\b|dd\b|""" +
            """reboot\b|setprop\b|am\s+(force-stop|start|kill|broadcast|stop|startservice|start-service)|appops\s+set|""" +
            """chown\b|chmod\b|restorecon\b|svc\b|input\b|touch\b|mkdir\b|kill\b|stop\b|start\b|wm\s+(size|density)\s+\S|""" +
            """dumpsys\s+battery\s+(set|unplug|reset)|logcat\b.*\s(-c|--clear|-G)\b)""",
    )

    private fun mutating(call: List<String>): Boolean {
        val verb = call.firstOrNull() ?: return false
        if (verb in mutatingVerbs) return true
        if (verb != "shell") return false
        val cmd = call.drop(1).joinToString(" ")
        return '>' in cmd || mutatingShell.containsMatchIn(cmd) || Regex("""gfxinfo\s+\S+\s+reset""").containsMatchIn(cmd)
    }

    private fun assertReadOnly(r: Run) {
        val bad = r.argv.filter(::mutating)
        assertTrue("mutating adb calls: $bad", bad.isEmpty())
    }

    /** True/False only: the fake topic never reached an adb argument or the script's output. */
    private fun topicExposed(r: Run): Boolean = r.argv.flatten().any { it.contains(topic) } || r.output.contains(topic)

    @Test
    fun theMutatingCheckItselfCatchesWhatItMust() {
        for (c in listOf(
            listOf("install", "-r", "x.apk"),
            listOf("shell", "pm grant app.clahome android.permission.X"),
            listOf("shell", "settings put global a 1"),
            listOf("shell", "cmd package compile -m speed -f app.clahome"),
            listOf("shell", "am force-stop app.clahome"),
            listOf("shell", "dumpsys gfxinfo app.clahome reset"),
            listOf("shell", "echo x > /data/f"),
            listOf("shell", "logcat -c"),
            listOf("shell", "[ -e x ] && rm -f x"),
            listOf("reboot"),
        )) {
            assertTrue("not caught: $c", mutating(c))
        }
        for (c in listOf(
            listOf("shell", "dumpsys package app.clahome"),
            listOf("shell", "cmd package resolve-activity --brief -a android.intent.action.MAIN"),
            listOf("shell", "logcat -d -b main,system,crash -v time -v uid -T '11-21 09:20:00.000'"),
            listOf("shell", "[ -d /system/priv-app/ClaHome ] && echo yes"),
            listOf("exec-out", "screencap", "-p"),
            listOf("pull", "/data/app/x/base.apk", "/tmp/a.apk"),
            listOf("connect", "10.0.0.2:5555"),
        )) {
            assertFalse("wrongly caught: $c", mutating(c))
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // preflight.sh

    @Test
    fun preflightIsReadOnlyAndSaysReadyForAHealthyUnit() {
        val r = run("preflight.sh", "--dry-run", "--apk", apk.path)
        assertEquals(r.output, 0, r.exit)
        assertTrue(r.output, r.output.contains("READY"))
        assertFalse(r.output, r.output.contains("FAIL "))
        assertReadOnly(r)
        assertFalse(topicExposed(r))
        for (line in listOf("OK    Android", "OK    adbd root", "OK    stock launcher", "OK    stock MainService", "OK    APK signer")) {
            assertTrue("missing '$line'", r.output.contains(line))
        }
        assertTrue(r.output.contains("system (1010)"))
        assertTrue(r.output.contains("1030 is newer than 1010"))
        assertTrue("secrets are True/False only", r.output.contains("secret: ntfy_topic     True"))
        assertTrue(r.output.contains("secret: spotify id     False"))
    }

    @Test
    fun preflightFailsWithoutASerialOrAnApkAndStillChangesNothing() {
        val noSerial = run("preflight.sh", "--apk", apk.path, serial = null)
        assertEquals(1, noSerial.exit)
        assertTrue(noSerial.output.contains("FAIL  ANDROID_SERIAL"))
        assertTrue(noSerial.output.contains("NOT READY"))
        assertTrue("no serial: the device is never contacted", noSerial.argv.isEmpty())

        val noApk = run("preflight.sh", "--apk", File(tmp.root, "missing.apk").path)
        assertEquals(1, noApk.exit)
        assertTrue(noApk.output.contains("FAIL  release APK"))
        assertReadOnly(noApk)

        val badSigner = run("preflight.sh", "--apk", apk.path, env = mapOf("FAKE_APK_SIGNER" to "0123456789abcdef0123456789abcdef01234567"))
        assertEquals(1, badSigner.exit)
        assertTrue(badSigner.output.contains("FAIL  APK signer"))
    }

    @Test
    fun preflightReportsThatInstallShAlsoReplacesADataUpdate() {
        val r = run("preflight.sh", "--apk", apk.path, env = mapOf("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1040"))
        assertEquals(r.output, 0, r.exit) // the downgrade is a warning, not a failure
        assertTrue(r.output.contains("system (1010) + data update (1040)"))
        assertTrue(r.output.contains("OK    install.sh"))
        assertTrue(r.output.contains("will also install this APK as the /data update"))
        assertFalse(r.output.contains("WARN  install.sh"))
        assertTrue(r.output.contains("OLDER than the installed 1040"))
        assertReadOnly(r)
    }

    // ---------------------------------------------------------------------------------------------------------
    // collect.sh

    @Test
    fun collectWritesTheCaptureAndNeverChangesTheUnit() {
        val out = File(tmp.root, "capture")
        val r = run("collect.sh", "--dry-run", "--out", out.path, "--minutes", "20")
        assertEquals(r.output, 0, r.exit)
        assertReadOnly(r)
        assertFalse(topicExposed(r))
        val files = out.list().orEmpty().toSet()
        for (f in listOf("README.txt", "summary.txt", "dump.txt", "logcat.txt", "gfxinfo.txt", "meminfo.txt", "top.txt",
            "activities.txt", "windows.txt", "package.txt", "listener.txt", "props.txt", "checks.txt")) {
            assertTrue("missing $f", f in files)
        }
        assertFalse("no screenshot without --screenshot", "screen.png" in files)
        assertTrue(File(out, "README.txt").readText().contains("phonebook lines"))

        val summary = File(out, "summary.txt").readText()
        assertTrue(summary, summary.contains("app.version: 0.1.20-fake0000 (1020)"))
        assertTrue(summary, summary.contains("crashes.logcat: 1 FATAL EXCEPTION(s) for app.clahome in the last 20 min"))
        assertTrue(summary, summary.contains("frames.janky: 12 (4.00%)"))
        assertTrue(summary, summary.contains("frames.p90: 14ms"))
        assertTrue(summary, summary.contains("can.fps: 3.1"))
        assertTrue(summary, summary.contains("can.0x36: 0.40/s"))
        assertTrue(summary, summary.contains("relay.state: LISTENING"))

        // The log window: our uid, the stock CAN/decoded tags, crashes, ActivityManager about us; nothing else.
        val log = File(out, "logcat.txt").readText()
        assertTrue(log.contains("driverlog_canbox") && log.contains("listenlogread") && log.contains("WazeHost(10057"))
        assertTrue(log.contains("Start proc 4321:app.clahome"))
        assertFalse(log.contains("unrelated line") || log.contains("com.example.other/u0a99"))
        assertTrue(r.shell.any { it.startsWith("logcat -d ") && it.contains("-v time -v uid -T '11-21 09:20:00.000'") })

        // A route's coordinates never land in the capture.
        val activities = File(out, "activities.txt").readText()
        assertTrue(activities.contains("dat=<redacted>"))
        assertFalse(activities.contains("ll=1.2345"))
        assertTrue(File(out, "package.txt").readText().contains("android.permission.READ_LOGS: granted=true"))
        assertTrue(File(out, "props.txt").readLines().all { it.startsWith("[ro.build.") })
        assertTrue(r.shell.contains("dumpsys gfxinfo app.clahome"))
    }

    @Test
    fun collectResetsFrameStatsOnlyWhenAskedAndOnlyPrintsItInADryRun() {
        val plain = run("collect.sh", "--dry-run", "--out", File(tmp.root, "a").path)
        assertFalse(plain.output.contains("gfxinfo app.clahome reset"))
        val reset = run("collect.sh", "--dry-run", "--reset-gfx", "--framestats", "--out", File(tmp.root, "b").path)
        assertEquals(reset.output, 0, reset.exit)
        assertTrue(reset.output.contains("[dry-run] adb shell dumpsys gfxinfo app.clahome reset"))
        assertReadOnly(reset)
        assertTrue(reset.shell.contains("dumpsys gfxinfo app.clahome framestats"))
    }

    @Test
    fun collectRefusesAScreenshotUnlessTheDumpSaysTheSetupCodeIsHidden() {
        for (state in listOf("revealed", "possible")) {
            val out = File(tmp.root, "shot-$state")
            val r = run("collect.sh", "--dry-run", "--screenshot", "--yes", "--out", out.path, env = mapOf("FAKE_ADB_SETUP_CODE" to state))
            assertEquals(r.output, 0, r.exit)
            assertTrue(r.output, r.output.contains("caller names and numbers, or the Send-to-CLA setup QR"))
            assertTrue(r.output, r.output.contains("Refused: the dump says setupCode='$state'"))
            assertFalse(r.argv.any { it.firstOrNull() == "exec-out" })
            assertFalse(File(out, "screen.png").exists())
        }
        val noDump = run("collect.sh", "--dry-run", "--screenshot", "--yes", "--out", File(tmp.root, "nodump").path, env = mapOf("FAKE_ADB_NO_DUMP" to "1"))
        assertTrue(noDump.output.contains("Refused: the dump says setupCode='unknown'"))
        assertTrue(noDump.output.contains("No CLA Home dump"))

        val hidden = run("collect.sh", "--dry-run", "--screenshot", "--out", File(tmp.root, "hidden").path)
        assertTrue(hidden.output.contains("[dry-run] adb exec-out screencap -p"))
        assertFalse("a dry run takes no screenshot", hidden.argv.any { it.firstOrNull() == "exec-out" })
    }

    @Test
    fun collectNeedsASerial() {
        val r = run("collect.sh", "--dry-run", "--out", File(tmp.root, "x").path, serial = null)
        assertNotEquals(0, r.exit)
        assertTrue(r.output.contains("ANDROID_SERIAL"))
        assertTrue(r.argv.isEmpty())
    }

    // ---------------------------------------------------------------------------------------------------------
    // update.sh

    @Test
    fun updateDryRunPlansAnUpdateOfTheSystemAppThenCompilesAndRestarts() {
        val r = run("update.sh", "--dry-run", "--apk", apk.path)
        assertEquals(r.output, 0, r.exit)
        assertReadOnly(r) // a dry run only prints the changes
        assertFalse(topicExposed(r))
        val o = r.output
        val steps = listOf(
            "[dry-run] adb pull /system/priv-app/ClaHome/ClaHome.apk ",
            "[dry-run] adb install -r -d ${apk.path}",
            "[dry-run] check versionCode 1030; SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED",
            "[dry-run] adb shell cmd package compile -m speed -f app.clahome",
            "[dry-run] adb shell am force-stop app.clahome",
            "[dry-run] adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME",
        )
        var at = -1
        for (s in steps) {
            val i = o.indexOf(s)
            assertTrue("missing or out of order: $s\n$o", i > at)
            at = i
        }
        assertTrue(o.contains("android.permission.READ_LOGS"))
        assertTrue(o.contains("[dry-run] backup version_code=1010"))
        val backup = Regex("Backup folder: (\\S+)").find(o)!!.groupValues[1]
        assertFalse("a dry run writes no backup", File(backup).exists())
    }

    @Test
    fun updateRevertReinstallsTheSavedApkTheSameWay() {
        val backup = tmp.newFolder("20261121-101500-update")
        File(backup, "state.env").writeText("version_code=1010\nactive_path=/system/priv-app/ClaHome/ClaHome.apk\n")
        File(backup, "active.apk").writeText("previous build")
        val r = run(
            "update.sh", "--dry-run", "--revert", backup.path,
            env = mapOf("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1030", "FAKE_APK_VERSION_CODE" to "1010"),
        )
        assertEquals(r.output, 0, r.exit)
        assertReadOnly(r)
        assertTrue(r.output.contains("Reverting to the APK saved in ${backup.path}"))
        assertTrue(r.output.contains("[dry-run] adb install -r -d ${File(backup, "active.apk").path}"))
        assertTrue(r.output.contains("OLDER than the installed 1030"))
        assertTrue(r.output.contains("[dry-run] adb pull /data/app/app.clahome-Zm9vYmFyZmFrZQ==/base.apk "))
        assertTrue(r.output.contains("[dry-run] adb shell cmd package compile -m speed -f app.clahome"))

        val notABackup = run("update.sh", "--dry-run", "--revert", tmp.newFolder("empty").path)
        assertNotEquals(0, notABackup.exit)
        assertTrue(notABackup.output.contains("Not an update backup"))
    }

    @Test
    fun updateRefusesWithoutASerial() {
        val r = run("update.sh", "--dry-run", "--apk", apk.path, serial = null)
        assertNotEquals(0, r.exit)
        assertTrue(r.output.contains("ANDROID_SERIAL"))
        assertTrue(r.argv.isEmpty())
    }

    @Test
    fun updateRefusesUntilInstallShHasPutTheAppOnSystem() {
        val r = run("update.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_INSTALL" to "none"))
        assertNotEquals(0, r.exit)
        assertTrue(r.output, r.output.contains("/system/priv-app/ClaHome is not on the unit"))
        assertTrue(r.output.contains("Run deploy/install.sh first"))
        assertFalse(r.output.contains("adb install"))
        assertReadOnly(r)
    }

    @Test
    fun updateRefusesWhenSystemFilesWouldHaveToChange() {
        val noXml = run("update.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_PRIVAPP_XML" to "missing"))
        assertNotEquals(0, noXml.exit)
        assertTrue(noXml.output.contains("run deploy/install.sh"))
        val wrongSigner = run("update.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_APK_SIGNER" to "0123456789abcdef0123456789abcdef01234567"))
        assertNotEquals(0, wrongSigner.exit)
        assertTrue(wrongSigner.output.contains("platform key"))
        assertTrue("the signer is checked before the device is contacted", wrongSigner.argv.isEmpty())
        val wrongPackage = run("update.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_APK_PACKAGE" to "com.example.other"))
        assertNotEquals(0, wrongPackage.exit)
        assertTrue(wrongPackage.output.contains("not app.clahome"))
    }

    @Test
    fun protectionLevelsComeFromDumpsysWithPmListAsTheFallback() {
        for (script in listOf("update.sh", "install.sh")) {
            val dumpsys = run(script, "--dry-run", "--apk", apk.path)
            assertEquals(dumpsys.output, 0, dumpsys.exit)
            assertTrue(dumpsys.shell.contains("dumpsys package permissions"))
            assertFalse("pm list permissions -f crashes on the unit: only a fallback", dumpsys.shell.contains("pm list permissions -f"))

            val fallback = run(script, "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_PERM_SOURCE" to "pm"))
            assertEquals(fallback.output, 0, fallback.exit)
            assertTrue(fallback.shell.contains("pm list permissions -f"))

            val none = run(script, "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_PERM_SOURCE" to "none"))
            assertNotEquals(0, none.exit)
            assertTrue(none.output.contains("refusing to install blind"))
            assertFalse(none.output.contains("[dry-run] adb install") || none.output.contains("[dry-run] adb push"))
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // install.sh and rollback.sh additions

    /** This unit keeps a /data update over a newer /system copy: install.sh goes on and installs the APK as the update. */
    @Test
    fun installPlansTheSameApkAsTheUpdateWhenTheUnitHoldsADataUpdate() {
        for (dataVc in listOf("1030", "1020", "1040")) {
            val r = run("install.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to dataVc))
            assertEquals(r.output, 0, r.exit)
            assertReadOnly(r)
            assertTrue(r.output, r.output.contains("The unit holds a /data copy of CLA Home (versionCode $dataVc; this APK is 1030)"))
            val reboot = r.output.indexOf("[dry-run] adb reboot")
            val install = r.output.indexOf("[dry-run] adb install -r -d ${apk.path}")
            val compile = r.output.indexOf("[dry-run] adb shell cmd package compile -m speed -f app.clahome")
            val home = r.output.indexOf("[dry-run] adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME")
            assertTrue(r.output, reboot in 0 until install && install < compile && compile < home)
            assertTrue(r.output.contains("SYSTEM, UPDATED_SYSTEM_APP and PRIVILEGED"))
        }
        val systemOnly = run("install.sh", "--dry-run", "--apk", apk.path)
        assertEquals(systemOnly.output, 0, systemOnly.exit)
        assertFalse(systemOnly.output.contains("adb install"))
    }

    @Test
    fun installCompilesAfterTheRebootAndKeepsTheTopicOffTheCommandLine() {
        val r = run("install.sh", "--dry-run", "--apk", apk.path)
        assertEquals(r.output, 0, r.exit)
        assertReadOnly(r)
        assertFalse(topicExposed(r))
        val reboot = r.output.indexOf("[dry-run] adb reboot")
        val compile = r.output.indexOf("[dry-run] adb shell cmd package compile -m speed -f app.clahome")
        val home = r.output.indexOf("[dry-run] adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME")
        assertTrue(r.output, reboot in 0 until compile && compile < home)
    }

    @Test
    fun rollbackResetsTheCompileAndRemovesADataUpdate() {
        val r = run("rollback.sh", "--dry-run", "--no-reboot", env = mapOf("FAKE_ADB_INSTALL" to "update"))
        assertEquals(r.output, 0, r.exit)
        assertReadOnly(r)
        val reset = r.output.indexOf("[dry-run] adb shell cmd package compile --reset app.clahome")
        val uninstall = r.output.indexOf("[dry-run] adb shell pm uninstall app.clahome")
        assertTrue(r.output, reset >= 0 && uninstall > reset)
        assertFalse("never touches the stock launcher", Regex("pm (uninstall|disable|hide)[^\\n]*com\\.touchus").containsMatchIn(r.output))

        val systemOnly = run("rollback.sh", "--dry-run", "--no-reboot")
        assertTrue(systemOnly.output.contains("cmd package compile --reset app.clahome"))
        assertFalse(systemOnly.output.contains("pm uninstall"))
        val notInstalled = run("rollback.sh", "--dry-run", "--no-reboot", env = mapOf("FAKE_ADB_INSTALL" to "none"))
        assertFalse(notInstalled.output.contains("compile --reset"))
    }

    @Test
    fun theTopicNeverAppearsInAnyRecordedArgvOrOutput() {
        val runs = listOf(
            run("preflight.sh", "--dry-run", "--apk", apk.path),
            run("collect.sh", "--dry-run", "--screenshot", "--reset-gfx", "--out", File(tmp.root, "t").path),
            run("update.sh", "--dry-run", "--apk", apk.path),
            run("install.sh", "--dry-run", "--apk", apk.path),
            run("rollback.sh", "--dry-run", "--no-reboot"),
        )
        assertEquals(listOf(false, false, false, false, false), runs.map(::topicExposed))
        assertFalse(File(tmp.root, "t").walk().filter { it.isFile }.any { it.readText().contains(topic) })
    }

    // ---------------------------------------------------------------------------------------------------------
    // The dumpsys parsers in common.sh, on Android 9-shaped text.

    private fun bash(script: String, vararg args: String): Pair<Int, String> {
        val pb = ProcessBuilder(listOf("bash", "-c", "set -euo pipefail; source \"$1\"; $script", "bash", File(deploy, "common.sh").path) + args)
            .redirectErrorStream(true)
        val p = pb.start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(30, TimeUnit.SECONDS))
        return p.exitValue() to out.trim()
    }

    private val updatedDump = """
        |Activity Resolver Table:
        |  Non-Data Actions:
        |      android.intent.action.MAIN:
        |        2b1e0c3 app.clahome/.HomeActivity filter 5d0a1f2
        |
        |Packages:
        |  Package [app.clahome] (8c1f2a4):
        |    userId=10057
        |    codePath=/data/app/app.clahome-abc==
        |    versionCode=1031 minSdk=28 targetSdk=28
        |    versionName=0.1.31-1a2b3c4d
        |    pkgFlags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA UPDATED_SYSTEM_APP ]
        |    privateFlags=[ PRIVATE_FLAG_ACTIVITIES_RESIZE_MODE_RESIZEABLE_VIA_SDK_VERSION PRIVILEGED ]
        |    install permissions:
        |      android.permission.READ_LOGS: granted=true
        |      android.permission.MEDIA_CONTENT_CONTROL: granted=true
        |
        |Hidden system packages:
        |  Package [app.clahome] (1d2e3f4):
        |    codePath=/system/priv-app/ClaHome
        |    versionCode=1024 minSdk=28 targetSdk=28
        |    pkgFlags=[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA ]
        |
        |Dexopt state:
        |  [app.clahome]
        |    versionCode=9999
    """.trimMargin()

    @Test
    fun packageDumpParsersReadTheActiveAndTheSystemCopy() {
        val dump = File(tmp.root, "dump.txt").apply { writeText(updatedDump) }
        assertEquals(0 to "system+update", bash("pkg_state \"$(cat \"$2\")\"", dump.path))
        assertEquals(0 to "1031", bash("pkg_field \"$(pkg_block \"$(cat \"$2\")\" Packages:)\" versionCode", dump.path))
        assertEquals(0 to "1024", bash("pkg_field \"$(pkg_block \"$(cat \"$2\")\" 'Hidden system packages:')\" versionCode", dump.path))
        val perms = "android.permission.READ_LOGS\nandroid.permission.MEDIA_CONTENT_CONTROL"
        assertEquals(0 to "", bash("pkg_verify_update \"$(cat \"$2\")\" 1031 \"$3\"", dump.path, perms))

        val (code, problems) = bash("pkg_verify_update \"$(cat \"$2\")\" 1032 \"$3\"", dump.path, "$perms\nandroid.permission.ACTIVITY_EMBEDDING")
        assertEquals(1, code)
        assertTrue(problems, problems.contains("versionCode is '1031', expected 1032"))
        assertTrue(problems, problems.contains("android.permission.ACTIVITY_EMBEDDING is not granted"))

        val notPrivileged = File(tmp.root, "plain.txt").apply { writeText(updatedDump.replace(" PRIVILEGED ]", " ]").replace(" UPDATED_SYSTEM_APP ]", " ]")) }
        val (c2, p2) = bash("pkg_verify_update \"$(cat \"$2\")\" 1031 ''", notPrivileged.path)
        assertEquals(1, c2)
        assertTrue(p2.contains("not flagged PRIVILEGED") && p2.contains("not flagged UPDATED_SYSTEM_APP"))
        assertEquals(0 to "system", bash("pkg_state \"$(cat \"$2\")\"", notPrivileged.path))
        assertEquals(0 to "none", bash("pkg_state ''"))
        val dataApp = File(tmp.root, "data.txt").apply { writeText(updatedDump.replace("[ SYSTEM HAS_CODE ALLOW_CLEAR_USER_DATA UPDATED_SYSTEM_APP ]", "[ HAS_CODE ]")) }
        assertEquals(0 to "data", bash("pkg_state \"$(cat \"$2\")\"", dataApp.path))
    }
}
