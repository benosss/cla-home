package app.clahome.system.sendtocar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The runtime topic loader (REQUIREMENTS C6): the provisioned file in device-protected storage, never the APK. */
class NtfyTopicStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val topic = "fake_topic_for_tests_0123456789a" // fake (32 chars): never the real one

    private val file: File get() = File(tmp.root, NtfyTopicStore.FILE_NAME)

    private fun store() = NtfyTopicStore { file }

    private fun loadText(text: String): TopicLoad {
        file.writeText(text, Charsets.ISO_8859_1)
        return store().load()
    }

    private fun loadBytes(bytes: ByteArray): TopicLoad {
        file.writeBytes(bytes)
        return store().load()
    }

    private fun TopicLoad.topicOrNull(): String? = (this as? TopicLoad.Valid)?.topic

    @Test
    fun validTopicIsLoaded() {
        assertEquals(topic, loadText(topic).topicOrNull())
        // The full 24..64 range.
        assertEquals("a".repeat(24), loadText("a".repeat(24)).topicOrNull())
        assertEquals("Az09_-".repeat(10) + "abcd", loadText("Az09_-".repeat(10) + "abcd").topicOrNull())
    }

    @Test
    fun surroundingWhitespaceIsTrimmed() {
        assertEquals(topic, loadText("$topic\n").topicOrNull()) // trailing newline (an editor, or `echo`)
        assertEquals(topic, loadText("$topic\r\n").topicOrNull()) // CRLF
        assertEquals(topic, loadText("  \t$topic \n\n").topicOrNull())
    }

    @Test
    fun missingFileIsMissing() {
        assertFalse(file.exists())
        assertSame(TopicLoad.Missing, store().load())
        // A context that can't even name the file (no data dir) is the same as never provisioned.
        assertSame(TopicLoad.Missing, NtfyTopicStore { throw IllegalStateException("no data dir") }.load())
    }

    @Test
    fun invalidCharactersAreInvalid() {
        assertSame(TopicLoad.Invalid, loadText("fake/topic/for/tests/0123456789"))
        assertSame(TopicLoad.Invalid, loadText("fake topic for tests 0123456789"))
        assertSame(TopicLoad.Invalid, loadText("fake.topic.for.tests.0123456789"))
        assertSame(TopicLoad.Invalid, loadText("https://ntfy.sh/fake_topic_0123456789"))
        // An inner line break is not trimmed away.
        assertSame(TopicLoad.Invalid, loadText("fake_topic_for_tests\n0123456789ab"))
        // Non-ASCII bytes (UTF-8 é) never pass.
        assertSame(TopicLoad.Invalid, loadBytes("fake_topic_for_tests_0123456789".toByteArray() + byteArrayOf(0xC3.toByte(), 0xA9.toByte())))
        assertSame(TopicLoad.Invalid, loadBytes(ByteArray(32) { 0 }))
    }

    @Test
    fun tooShortOrTooLongIsInvalid() {
        assertSame(TopicLoad.Invalid, loadText(""))
        assertSame(TopicLoad.Invalid, loadText("\n"))
        assertSame(TopicLoad.Invalid, loadText("a".repeat(23)))
        assertSame(TopicLoad.Invalid, loadText("a".repeat(23) + "\n"))
        assertSame(TopicLoad.Invalid, loadText("a".repeat(65)))
        // Larger than any topic file: rejected without reading it all.
        assertSame(TopicLoad.Invalid, loadText(" ".repeat(NtfyTopicStore.MAX_FILE_BYTES) + topic))
        assertSame(TopicLoad.Invalid, loadBytes(ByteArray(1 shl 20) { 'a'.code.toByte() }))
    }

    @Test
    fun aDirectoryIsInvalidAndAnUnreadableFileIsUnreadable() {
        assertTrue(file.mkdir())
        assertSame(TopicLoad.Invalid, store().load())
        assertTrue(file.delete())

        file.writeText(topic)
        assumeFalse("root reads any file", System.getProperty("user.name") == "root")
        assertTrue(file.setReadable(false, false))
        try {
            assertSame(TopicLoad.Unreadable, store().load())
        } finally {
            file.setReadable(true, true)
        }
    }

    @Test
    fun everyLoadReadsTheFileAgain() {
        val s = store()
        assertSame(TopicLoad.Missing, s.load())
        file.writeText(topic)
        assertEquals(topic, s.load().topicOrNull()) // provisioned later: no reinstall needed
        val rotated = "rotated_fake_topic_0123456789abcdef"
        file.writeText("$rotated\n")
        assertEquals(rotated, s.load().topicOrNull())
        assertTrue(file.delete())
        assertSame(TopicLoad.Missing, s.load())
    }

    @Test
    fun disabledReasonsAreFixedTextsThatNeverHoldTheTopic() {
        val valid = loadText(topic)
        assertNull(valid.disabledReason)
        assertFalse("Valid must not print its topic", valid.toString().contains(topic))
        assertEquals("valid", valid.kind)
        for (load in listOf(TopicLoad.Missing, TopicLoad.Invalid, TopicLoad.Unreadable)) {
            val reason = load.disabledReason
            assertNotNull(reason)
            assertTrue(reason!!.contains("deploy/provision-ntfy.sh"))
            assertFalse(reason.contains("ntfy.sh/"))
            assertEquals(load.kind, load.kind.lowercase())
        }
        assertEquals("Not set up: run deploy/provision-ntfy.sh", TopicLoad.Missing.disabledReason)
    }
}
