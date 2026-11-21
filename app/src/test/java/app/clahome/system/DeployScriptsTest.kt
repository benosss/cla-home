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
 * The deploy scripts (REQUIREMENTS H6, C6, I1), run through bash against the fake adb in `deploy/testing/adb`, never a
 * device. Above all: the Send-to-CLA topic reaches the unit only through adb's stdin, never on a command line or on
 * screen. Uses a fake topic; the real one is never read here (HOME points at a scratch folder).
 */
class DeployScriptsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val topic = "fake_topic_for_tests_0123456789a" // fake (32 chars): never the real one
    private lateinit var deploy: File
    private lateinit var home: File
    private lateinit var adbDir: File

    private class Run(val exit: Int, val output: String, val argv: List<List<String>>)

    @Before
    fun setUp() {
        deploy = listOf(File("../deploy"), File("deploy")).firstOrNull { File(it, "common.sh").isFile }?.canonicalFile
            ?: throw AssertionError("deploy/ not found from ${File(".").canonicalPath}")
        assumeTrue("bash is needed to run the deploy scripts", ok("bash", "-c", "true"))
        assumeTrue("shasum or sha1sum is needed", ok("bash", "-c", "command -v shasum || command -v sha1sum"))
        home = tmp.newFolder("home")
        adbDir = tmp.newFolder("adb")
    }

    private fun ok(vararg cmd: String): Boolean = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        p.inputStream.readBytes()
        p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0
    } catch (_: java.io.IOException) {
        false
    }

    private fun writeTopic(content: String) {
        val dir = File(home, ".config/cla-home").apply { mkdirs() }
        File(dir, "ntfy_topic").writeText(content)
    }

    private val deviceTopic: File get() = File(adbDir, "device/ntfy_topic")

    private fun run(script: String, vararg args: String, serial: String? = "10.0.0.2:5555", owner: String? = null): Run {
        val pb = ProcessBuilder(listOf("bash", File(deploy, script).path) + args).redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = home.path
        env["FAKE_ADB_DIR"] = adbDir.path
        env["PATH"] = File(deploy, "testing").path + File.pathSeparator + (System.getenv("PATH") ?: "/usr/bin:/bin")
        env.remove("ANDROID_SERIAL")
        if (serial != null) env["ANDROID_SERIAL"] = serial
        if (owner != null) env["FAKE_ADB_OWNER"] = owner
        val p = pb.start()
        p.outputStream.close() // no terminal: nothing may wait for input
        val output = p.inputStream.bufferedReader().readText()
        assertTrue("$script timed out", p.waitFor(60, TimeUnit.SECONDS))
        val log = File(adbDir, "argv.log")
        val argv = if (log.isFile) log.readLines().map { it.split('\u001f').dropLast(1) } else emptyList()
        return Run(p.exitValue(), output, argv)
    }

    /** No adb call carried the topic in its arguments, and nothing printed it. Never prints it on failure either. */
    private fun assertTopicNeverExposed(r: Run) {
        assertFalse("the topic appeared in an adb argument", r.argv.flatten().any { it.contains(topic) })
        assertFalse("the topic appeared in the script's output", r.output.contains(topic))
    }

    private fun Run.shellCommands(): List<String> = argv.filter { it.firstOrNull() == "shell" }.map { it.drop(1).joinToString(" ") }

    @Test
    fun everyDeployScriptParses() {
        val fakes = listOf("testing/adb", "testing/sdk/build-tools/34.0.0/apksigner", "testing/sdk/build-tools/34.0.0/aapt2")
        val scripts = (deploy.listFiles { f -> f.name.endsWith(".sh") }.orEmpty().toList() + fakes.map { File(deploy, it) })
            .sortedBy { it.name }
        assertTrue(
            scripts.map { it.name }.containsAll(
                listOf("install.sh", "rollback.sh", "provision-ntfy.sh", "common.sh", "preflight.sh", "update.sh", "collect.sh"),
            ),
        )
        for (f in fakes) assertTrue("$f must be executable", File(deploy, f).canExecute())
        for (s in scripts) assertTrue("bash -n ${s.name}", ok("bash", "-n", s.path))
    }

    @Test
    fun provisioningSendsTheTopicOnlyThroughStdin() {
        writeTopic("$topic\n")
        val r = run("provision-ntfy.sh", "--yes")
        assertEquals(r.output, 0, r.exit)
        assertTopicNeverExposed(r)
        // What reached the "device" is exactly the Mac file, delivered on stdin.
        assertEquals("$topic\n", deviceTopic.readText())
        val shell = r.shellCommands()
        val dir = "/data/user_de/0/app.clahome/files"
        assertTrue(shell.any { it == "umask 077 && mkdir -p $dir && cat > $dir/.ntfy_topic.tmp" })
        assertTrue(
            shell.any {
                it == "chown 10057:10057 $dir $dir/.ntfy_topic.tmp && chmod 700 $dir && chmod 600 $dir/.ntfy_topic.tmp && " +
                    "mv -f $dir/.ntfy_topic.tmp $dir/ntfy_topic"
            },
        )
        assertTrue(shell.contains("restorecon -R $dir"))
        assertTrue("verified on the device", r.output.contains("On-device check: OK"))
        assertTrue("restarted so the relay reads it", shell.contains("am force-stop app.clahome"))
        // The write comes before the restart.
        assertTrue(shell.indexOfFirst { it.contains("cat > ") } < shell.indexOf("am force-stop app.clahome"))
    }

    @Test
    fun aSecondRunWithTheSameTopicChangesNothing() {
        writeTopic(topic)
        assertEquals(0, run("provision-ntfy.sh", "--yes").exit)
        File(adbDir, "argv.log").delete()
        val again = run("provision-ntfy.sh", "--yes")
        assertEquals(again.output, 0, again.exit)
        assertTrue(again.output.contains("nothing to do"))
        assertFalse(again.shellCommands().any { it.contains("cat > ") || it.contains("force-stop") })
        assertTopicNeverExposed(again)

        // A rotated topic is written again.
        val rotated = "rotated_fake_topic_0123456789abcdef"
        writeTopic(rotated)
        val third = run("provision-ntfy.sh", "--yes")
        assertEquals(third.output, 0, third.exit)
        assertEquals(rotated, deviceTopic.readText())
        assertFalse(third.argv.flatten().any { it.contains(rotated) } || third.output.contains(rotated))
    }

    @Test
    fun dryRunChangesNothingAndShowsOnlyThePath() {
        writeTopic("$topic\n")
        val r = run("provision-ntfy.sh", "--dry-run")
        assertEquals(r.output, 0, r.exit)
        assertTopicNeverExposed(r)
        assertFalse("dry run wrote to the device", deviceTopic.exists() || File(adbDir, "device/.ntfy_topic.tmp").exists())
        val mutating = listOf("cat > ", "chown", "chmod", "restorecon", "rm -f", "force-stop", "am start")
        assertFalse(r.shellCommands().any { c -> mutating.any { c.contains(it) } })
        assertTrue(r.output.contains("[dry-run] adb shell 'umask 077 && mkdir -p /data/user_de/0/app.clahome/files && cat > "))
        assertTrue("the path is shown, not the value", r.output.contains("< ${File(home, ".config/cla-home/ntfy_topic").path}"))
    }

    @Test
    fun aMalformedTopicIsRefusedBeforeTheDeviceIsTouchedAndNeverPrinted() {
        val bad = listOf(
            "fake topic with spaces 0123456789",
            "short_fake_topic",
            "fake_topic_for_tests_0123456789a\nsecond_line",
            "https://ntfy.sh/fake_topic_for_tests_0123456789a",
            "a".repeat(65),
        )
        for (content in bad) {
            writeTopic(content)
            val r = run("provision-ntfy.sh", "--yes")
            assertNotEquals(0, r.exit)
            assertTrue(r.output.contains("value not shown"))
            assertFalse("a malformed topic was printed", r.output.contains(content.lines().first()))
            assertTrue("the device was contacted", r.argv.isEmpty())
        }
    }

    @Test
    fun missingTopicFileOrSerialStopsWithAClearMessage() {
        val noFile = run("provision-ntfy.sh", "--yes")
        assertNotEquals(0, noFile.exit)
        assertTrue(noFile.output.contains("No topic file"))
        assertTrue(noFile.argv.isEmpty())

        writeTopic(topic)
        val noSerial = run("provision-ntfy.sh", "--yes", serial = null)
        assertNotEquals(0, noSerial.exit)
        assertTrue(noSerial.output.contains("ANDROID_SERIAL"))
        assertTrue(noSerial.argv.isEmpty())
    }

    @Test
    fun refusesWhenTheAppIsNotInstalledOrTheOwnerIsNotAnAppUid() {
        writeTopic(topic)
        val notInstalled = run("provision-ntfy.sh", "--yes", owner = "")
        assertNotEquals(0, notInstalled.exit)
        assertTrue(notInstalled.output.contains("install CLA Home first"))
        assertFalse(deviceTopic.exists())

        val root = run("provision-ntfy.sh", "--yes", owner = "0:0")
        assertNotEquals(0, root.exit)
        assertFalse(deviceTopic.exists())
        assertFalse(root.shellCommands().any { it.contains("cat > ") })
    }

    @Test
    fun withoutShellV2TheTopicIsNotSent() {
        writeTopic(topic)
        val pb = ProcessBuilder("bash", File(deploy, "provision-ntfy.sh").path, "--yes").redirectErrorStream(true)
        pb.environment().apply {
            put("HOME", home.path)
            put("FAKE_ADB_DIR", adbDir.path)
            put("FAKE_ADB_FEATURES", "cmd,stat_v2")
            put("ANDROID_SERIAL", "10.0.0.2:5555")
            put("PATH", File(deploy, "testing").path + File.pathSeparator + System.getenv("PATH"))
        }
        val p = pb.start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue(p.waitFor(60, TimeUnit.SECONDS))
        assertNotEquals(0, p.exitValue())
        assertTrue(out.contains("shell_v2"))
        assertFalse(deviceTopic.exists())
    }

    @Test
    fun removeDeletesTheTopicFromTheUnit() {
        writeTopic(topic)
        assertEquals(0, run("provision-ntfy.sh", "--yes").exit)
        assertTrue(deviceTopic.exists())
        File(home, ".config/cla-home/ntfy_topic").delete() // --remove needs no topic file
        val r = run("provision-ntfy.sh", "--remove", "--yes")
        assertEquals(r.output, 0, r.exit)
        assertFalse(deviceTopic.exists())
        assertTrue(r.output.contains("On-device check: OK"))
    }

    @Test
    fun rollbackDeletesTheTopicExplicitly() {
        writeTopic(topic)
        assertEquals(0, run("provision-ntfy.sh", "--yes").exit)
        File(adbDir, "argv.log").delete()
        val dry = run("rollback.sh", "--dry-run", "--no-reboot")
        assertEquals(dry.output, 0, dry.exit)
        assertTopicNeverExposed(dry)
        assertTrue(dry.output.contains("[dry-run] adb shell rm -f /data/user_de/0/app.clahome/files/ntfy_topic"))
        assertTrue("dry run deleted it", deviceTopic.exists())
        // The rollback never copies the topic into its backup.
        assertFalse(dry.argv.any { it.firstOrNull() == "pull" && it.any { a -> a.contains("ntfy_topic") } })
    }
}
