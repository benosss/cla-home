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
 * ZLink (CarPlay) in deploy/install.sh and deploy/rollback.sh (REQUIREMENTS B12, H6; owner decision 2026-11-21:
 * CarPlay only when tapped). Dry runs through the fake adb in `deploy/testing`, never a device.
 */
class ZlinkDeployTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var deploy: File
    private lateinit var home: File
    private lateinit var adbDir: File
    private lateinit var apk: File

    private class Run(val exit: Int, val output: String, val argv: List<List<String>>)

    @Before
    fun setUp() {
        deploy = listOf(File("../deploy"), File("deploy")).firstOrNull { File(it, "common.sh").isFile }?.canonicalFile
            ?: throw AssertionError("deploy/ not found from ${File(".").canonicalPath}")
        assumeTrue("bash is needed to run the deploy scripts", ok("bash", "-c", "true"))
        assumeTrue("shasum or sha1sum is needed", ok("bash", "-c", "command -v shasum || command -v sha1sum"))
        home = tmp.newFolder("home") // no ntfy topic file: the install skips Send to CLA
        adbDir = tmp.newFolder("adb")
        apk = tmp.newFile("ClaHome-release.apk").apply { writeText("not a real apk") }
    }

    private fun ok(vararg cmd: String): Boolean = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        p.inputStream.readBytes()
        p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (_: java.io.IOException) {
        false
    }

    private fun run(script: String, vararg args: String, env: Map<String, String> = emptyMap()): Run {
        File(adbDir, "argv.log").delete()
        val pb = ProcessBuilder(listOf("bash", File(deploy, script).path) + args).redirectErrorStream(true)
        pb.environment().apply {
            put("HOME", home.path)
            put("FAKE_ADB_DIR", adbDir.path)
            put("ANDROID_HOME", File(deploy, "testing/sdk").path)
            put("PATH", File(deploy, "testing").path + File.pathSeparator + (System.getenv("PATH") ?: "/usr/bin:/bin"))
            put("ANDROID_SERIAL", "10.0.0.2:5555")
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

    private fun installBackup(zlinkHidden: String?): File = tmp.newFolder("20261121-101500-install").apply {
        File(this, "state.env").writeText("home=com.touchus.benchilauncher/.Launcher\n" + (zlinkHidden?.let { "zlink_hidden=$it\n" } ?: ""))
    }

    private val hide = "[dry-run] adb shell pm hide com.zjinnova.zlink"
    private val unhide = "[dry-run] adb shell pm unhide com.zjinnova.zlink"

    @Test
    fun installKeepsZlinkHiddenByDefaultAndRecordsItsState() {
        val r = run("install.sh", "--dry-run", "--apk", apk.path)
        assertEquals(r.output, 0, r.exit)
        assertTrue(r.output.contains("[dry-run] backup zlink_hidden=true"))
        assertTrue(r.output.contains("ZLink (CarPlay) already hidden"))
        assertFalse(r.output.contains(hide))
        assertFalse(r.output.contains(unhide))
        assertFalse("a dry run changes nothing", r.argv.any { call -> call.joinToString(" ").let { "pm hide" in it || "pm unhide" in it } })
    }

    @Test
    fun installHidesAVisibleZlink() {
        // E.g. a unit where an earlier install unhid it (the old default).
        val r = run("install.sh", "--dry-run", "--apk", apk.path, env = mapOf("FAKE_ADB_ZLINK_HIDDEN" to "false"))
        assertEquals(r.output, 0, r.exit)
        assertTrue(r.output.contains("[dry-run] backup zlink_hidden=false"))
        assertTrue(r.output, r.output.contains(hide))
        assertFalse(r.output.contains(unhide))
        // Before the reboot, with the other /system and window settings (step 4).
        assertTrue(r.output.indexOf(hide) < r.output.indexOf("[dry-run] adb reboot"))
    }

    @Test
    fun unhidingZlinkIsAnOptIn() {
        val r = run("install.sh", "--dry-run", "--apk", apk.path, "--unhide-zlink")
        assertEquals(r.output, 0, r.exit)
        assertTrue(r.output.contains(unhide))
        assertFalse(r.output.contains(hide))
        assertTrue(r.output.contains("may open CarPlay by itself"))
        assertTrue(run("install.sh", "--help").output.contains("--unhide-zlink"))
    }

    @Test
    fun theOldKeepHiddenOptionIsGoneAndStopsBeforeTheDevice() {
        val r = run("install.sh", "--dry-run", "--apk", apk.path, "--keep-zlink-hidden")
        assertNotEquals(0, r.exit)
        assertTrue(r.output.contains("Unknown option: --keep-zlink-hidden"))
        assertTrue(r.argv.isEmpty())
        val rb = run("rollback.sh", "--dry-run", "--restore-zlink-hidden")
        assertNotEquals(0, rb.exit)
        assertTrue(rb.argv.isEmpty())
    }

    @Test
    fun rollbackRestoresTheStateTheInstallBackupRecorded() {
        // CLA Home leaves ZLink visible after a tap: the stock state (hidden) comes back.
        val hidden = run(
            "rollback.sh", "--dry-run", "--no-reboot", "--backup", installBackup("true").path,
            env = mapOf("FAKE_ADB_ZLINK_HIDDEN" to "false"),
        )
        assertEquals(hidden.output, 0, hidden.exit)
        assertTrue(hidden.output.contains(hide))
        assertFalse(hidden.output.contains(unhide))
        assertTrue(hidden.output.contains("[dry-run] backup zlink_hidden=false")) // the pre-rollback state is kept too
        assertFalse("never touches the stock launcher", Regex("pm (uninstall|disable|hide)[^\\n]*com\\.touchus").containsMatchIn(hidden.output))
    }

    @Test
    fun rollbackUnhidesWhenTheUnitHadZlinkVisibleBeforeTheInstall() {
        val visible = run("rollback.sh", "--dry-run", "--no-reboot", "--backup", installBackup("false").path)
        assertEquals(visible.output, 0, visible.exit)
        assertTrue(visible.output.contains(unhide))
        assertFalse(visible.output.contains(hide))
    }

    @Test
    fun rollbackLeavesZlinkAloneWithoutARecordedState() {
        val r = run("rollback.sh", "--dry-run", "--no-reboot", "--backup", installBackup(null).path)
        assertEquals(r.output, 0, r.exit)
        assertFalse(r.output.contains(hide))
        assertFalse(r.output.contains(unhide))
        assertTrue(r.output.contains("The install backup has no ZLink state"))
    }
}
