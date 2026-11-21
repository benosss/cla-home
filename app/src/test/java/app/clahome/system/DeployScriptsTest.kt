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
 * device. Above all: the Send-to-CLA topic reaches the unit only as a file (adb's stdin, or `adb push` when adbd has no
 * shell_v2), never on a command line or on screen. Uses a fake topic; the real one is never read here (HOME points at a scratch folder).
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

    /** provision-ntfy.sh against an adbd WITHOUT shell_v2 (like the head unit's), plus any extra fake-adb settings. */
    private fun runWithoutShellV2(vararg args: String, extraEnv: Map<String, String> = emptyMap()): Run {
        val pb = ProcessBuilder(listOf("bash", File(deploy, "provision-ntfy.sh").path) + args).redirectErrorStream(true)
        pb.environment().apply {
            put("HOME", home.path)
            put("FAKE_ADB_DIR", adbDir.path)
            put("FAKE_ADB_FEATURES", "cmd,stat_v2")
            put("ANDROID_SERIAL", "10.0.0.2:5555")
            put("PATH", File(deploy, "testing").path + File.pathSeparator + (System.getenv("PATH") ?: "/usr/bin:/bin"))
            putAll(extraEnv)
        }
        val p = pb.start()
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        assertTrue("provision-ntfy.sh timed out", p.waitFor(60, TimeUnit.SECONDS))
        val log = File(adbDir, "argv.log")
        val argv = if (log.isFile) log.readLines().map { it.split('\u001f').dropLast(1) } else emptyList()
        return Run(p.exitValue(), out, argv)
    }

    private val pushedLeftovers: List<String> get() = File(adbDir, "device/localtmp").list().orEmpty().toList()

    private val pushTarget = Regex("/data/local/tmp/clahome-ntfy-[0-9a-f]{32}")

    @Test
    fun withoutShellV2TheTopicGoesThroughAdbPushNeverOnACommandLine() {
        writeTopic("$topic\n")
        val r = runWithoutShellV2("--yes")
        assertEquals(r.output, 0, r.exit)
        assertTopicNeverExposed(r)
        assertEquals("$topic\n", deviceTopic.readText())
        assertTrue("the pushed copy was left behind", pushedLeftovers.isEmpty())

        // The Mac FILE is pushed (its path, never its value) to a random name in /data/local/tmp.
        val push = r.argv.single { it.firstOrNull() == "push" }
        assertEquals(File(home, ".config/cla-home/ntfy_topic").path, push[1])
        assertTrue(push[2], pushTarget.matches(push[2]))
        val shell = r.shellCommands()
        assertFalse("no stdin write without shell_v2", shell.any { it.contains("cat > ") })

        // Leftovers of an interrupted run go first; then one device command moves it in, with a trap for the temp files.
        val cleanup = r.argv.indexOfFirst { it == listOf("shell", "rm -f /data/local/tmp/clahome-ntfy-*") }
        assertTrue("leftover cleanup before the push", cleanup in 0 until r.argv.indexOf(push))
        val dir = "/data/user_de/0/app.clahome/files"
        val place = shell.single { it.startsWith("t=${push[2]};") }
        assertTrue(place, place.contains("trap 'rm -f \"\$t\" \"\$s\"' EXIT"))
        assertTrue(place, place.contains("s=$dir/.ntfy_topic.tmp; f=$dir/ntfy_topic;"))
        assertTrue(place, place.contains("chmod 600 \"\$t\" && mkdir -p \"\$d\" && mv -f \"\$t\" \"\$s\" && chown 10057:10057 \"\$d\" \"\$s\""))
        assertTrue(place, place.contains("chmod 700 \"\$d\" && chmod 600 \"\$s\" && mv -f \"\$s\" \"\$f\" && echo PLACED"))
        assertTrue(place, place.contains("restorecon -R \"\$d\" && echo LABELED"))
        assertTrue("verified on the device", r.output.contains("On-device check: OK"))
        assertTrue(r.output.contains("Matches the Mac file"))
        assertTrue(shell.indexOf(place) < shell.indexOf("am force-stop app.clahome"))

        // A rotated topic goes the same way, under a new random name.
        val rotated = "rotated_fake_topic_0123456789abcdef"
        writeTopic(rotated)
        File(adbDir, "argv.log").delete()
        val again = runWithoutShellV2("--yes")
        assertEquals(again.output, 0, again.exit)
        assertEquals(rotated, deviceTopic.readText())
        assertFalse(again.argv.flatten().any { it.contains(rotated) } || again.output.contains(rotated))
        assertNotEquals(push[2], again.argv.single { it.firstOrNull() == "push" }[2])
    }

    @Test
    fun withShellV2TheTopicStillGoesThroughStdinAndNothingIsPushed() {
        writeTopic(topic)
        val r = run("provision-ntfy.sh", "--yes")
        assertEquals(r.output, 0, r.exit)
        assertFalse(r.argv.any { it.firstOrNull() == "push" })
        assertTrue(r.shellCommands().any { it.contains("cat > /data/user_de/0/app.clahome/files/.ntfy_topic.tmp") })
    }

    @Test
    fun withoutShellV2AFailedPushOrMoveLeavesNothingBehind() {
        writeTopic(topic)
        val pushFails = runWithoutShellV2("--yes", extraEnv = mapOf("FAKE_ADB_PUSH_FAIL" to "1"))
        assertNotEquals(0, pushFails.exit)
        assertTrue(pushFails.output, pushFails.output.contains("adb push of the topic file failed"))
        assertFalse(deviceTopic.exists())
        assertFalse(pushFails.shellCommands().any { it.startsWith("t=") })
        assertTopicNeverExposed(pushFails)

        File(adbDir, "argv.log").delete()
        val moveFails = runWithoutShellV2("--yes", extraEnv = mapOf("FAKE_ADB_PLACE_FAIL" to "1"))
        assertNotEquals(0, moveFails.exit)
        assertTrue(moveFails.output, moveFails.output.contains("not put in place"))
        assertFalse(deviceTopic.exists())
        assertTrue("the pushed copy was left behind", pushedLeftovers.isEmpty())
        // A dropped connection could skip the device's trap: the script removes its own copy from here too.
        val pushed = moveFails.argv.single { it.firstOrNull() == "push" }[2]
        assertTrue(moveFails.shellCommands().any { it.startsWith("rm -f $pushed ") })
        assertFalse("never restarted after a failure", moveFails.shellCommands().contains("am force-stop app.clahome"))
        assertTopicNeverExposed(moveFails)
    }

    @Test
    fun withoutShellV2DryRunPushesNothing() {
        writeTopic("$topic\n")
        val r = runWithoutShellV2("--dry-run")
        assertEquals(r.output, 0, r.exit)
        assertTopicNeverExposed(r)
        assertFalse(r.argv.any { it.firstOrNull() == "push" })
        assertFalse(deviceTopic.exists())
        assertFalse(r.shellCommands().any { it.startsWith("t=") || it.startsWith("rm -f") })
        assertTrue(r.output, r.output.contains("[dry-run] adb push ${File(home, ".config/cla-home/ntfy_topic").path} /data/local/tmp/clahome-ntfy-"))
        assertTrue(r.output.contains("no shell_v2"))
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

    // ---------------------------------------------------------------------------------------------------------
    // install.sh over a /data update (seen on the car: the 1028 update stayed active over a 1039 /system copy).

    /**
     * A full (not dry) install.sh run against the fake adb, from a scratch copy of deploy/ so its backups never land in
     * the repo. The fake emulates the pushes, the reboot's package scan and `adb install`.
     */
    private fun realInstall(vararg env: Pair<String, String>): Run {
        val copy = File(tmp.root, "repo/deploy")
        if (!copy.exists()) {
            deploy.copyRecursively(copy)
            copy.walk().filter { it.isFile && (it.parentFile.name == "testing" || it.parentFile.name == "34.0.0") }
                .forEach { it.setExecutable(true) }
        }
        val apk = File(tmp.root, "ClaHome-release.apk").apply { if (!exists()) writeText("fake apk for tests") }
        val pb = ProcessBuilder(listOf("bash", File(copy, "install.sh").path, "--yes", "--apk", apk.path)).redirectErrorStream(true)
        pb.environment().apply {
            put("HOME", home.path)
            put("FAKE_ADB_DIR", adbDir.path)
            put("ANDROID_HOME", File(copy, "testing/sdk").path)
            put("PATH", File(copy, "testing").path + File.pathSeparator + (System.getenv("PATH") ?: "/usr/bin:/bin"))
            put("ANDROID_SERIAL", "10.0.0.2:5555")
            putAll(env)
        }
        val p = pb.start()
        p.outputStream.close()
        val output = p.inputStream.bufferedReader().readText()
        assertTrue("install.sh timed out", p.waitFor(120, TimeUnit.SECONDS))
        val log = File(adbDir, "argv.log")
        val argv = if (log.isFile) log.readLines().map { it.split('\u001f').dropLast(1) } else emptyList()
        return Run(p.exitValue(), output, argv)
    }

    private val installApkPath: String get() = File(tmp.root, "ClaHome-release.apk").path

    @Test
    fun installKeepsGoingOverAStaleDataUpdateAndInstallsTheSameApkAsTheUpdate() {
        val r = realInstall("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1028", "FAKE_APK_VERSION_CODE" to "1039")
        assertEquals(r.output, 0, r.exit)
        assertTrue(r.output, r.output.contains("The unit holds a /data copy of CLA Home (versionCode 1028; this APK is 1039)"))
        assertTrue(r.output, r.output.contains("A /data update (versionCode 1028) is still the active CLA Home"))
        assertTrue(r.output, r.output.contains("versionCode 1039, SYSTEM + UPDATED_SYSTEM_APP + PRIVILEGED, privileged permissions granted"))
        // Order: pushed to /system, rebooted, then the same APK as the update, then compile, grants and HOME (steps 6-8).
        val calls = r.argv.map { it.joinToString(" ") }
        val push = calls.indexOf("push $installApkPath /system/priv-app/ClaHome/ClaHome.apk")
        val reboot = calls.indexOf("reboot")
        val install = calls.indexOf("install -r -d $installApkPath")
        val compile = calls.indexOf("shell cmd package compile -m speed -f app.clahome")
        val grant = calls.indexOfFirst { it.startsWith("shell pm grant app.clahome ") }
        val home = calls.indexOf("shell am start -a android.intent.action.MAIN -c android.intent.category.HOME")
        assertTrue(calls.joinToString("\n"), push in 0 until reboot && reboot < install && install < compile && compile < grant && grant < home)
        assertTrue(r.output.contains("8/8 Verify"))
        assertTrue(r.output.contains("Done. Backup: "))

        // A second run: /system and the update already hold this APK; nothing is installed again.
        File(adbDir, "argv.log").delete()
        val again = realInstall("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1028", "FAKE_APK_VERSION_CODE" to "1039")
        assertEquals(again.output, 0, again.exit)
        assertTrue(again.output, again.output.contains("Active: a /data update that is already this APK"))
        assertFalse(again.argv.any { it.firstOrNull() == "install" || it.firstOrNull() == "reboot" })
    }

    @Test
    fun installWithoutAStaleUpdateInstallsNoUpdate() {
        // Stock Android 9 behaviour: the reboot drops the older update; the /system copy runs.
        val dropped = realInstall(
            "FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1028", "FAKE_APK_VERSION_CODE" to "1039",
            "FAKE_ADB_DROPS_STALE_UPDATE" to "1",
        )
        assertEquals(dropped.output, 0, dropped.exit)
        assertTrue(dropped.output, dropped.output.contains("Active: the /system copy (/system/priv-app/ClaHome/ClaHome.apk)"))
        assertFalse(dropped.argv.any { it.firstOrNull() == "install" })

        File(adbDir, "argv.log").delete()
        File(adbDir, "device").deleteRecursively()
        val fresh = realInstall("FAKE_ADB_INSTALL" to "none")
        assertEquals(fresh.output, 0, fresh.exit)
        assertTrue(fresh.output.contains("CLA Home is not installed yet"))
        assertFalse(fresh.argv.any { it.firstOrNull() == "install" })
    }

    @Test
    fun aFailedUpdateInstallStopsBeforeTheGrantsAndHome() {
        val r = realInstall("FAKE_ADB_INSTALL" to "update", "FAKE_ADB_DATA_VC" to "1028", "FAKE_APK_VERSION_CODE" to "1039", "FAKE_ADB_INSTALL_FAIL" to "1")
        assertNotEquals(0, r.exit)
        assertTrue(r.output, r.output.contains("adb install failed: adb: failed to install $installApkPath: Failure [INSTALL_FAILED_FAKE]"))
        assertFalse(r.output.contains("6/8"))
        assertFalse(r.argv.any { it.joinToString(" ").startsWith("shell pm grant") })
    }
}
