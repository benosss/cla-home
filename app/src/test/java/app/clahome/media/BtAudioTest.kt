package app.clahome.media

import app.clahome.media.bt.BtAudioSource
import app.clahome.media.bt.BtAudioState
import app.clahome.media.bt.BtAudioTracker
import app.clahome.media.bt.BtFrameAssembler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Bluetooth audio from the stock BT module's logged serial traffic (REQUIREMENTS B10/D5). */
class BtAudioTest {

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun hex(s: String) = hex(s.toByteArray(Charsets.UTF_8))

    private fun frames(vararg chunks: String): List<String> {
        val a = BtFrameAssembler()
        return chunks.flatMap { a.push(it) }.map { String(it, Charsets.UTF_8) }
    }

    @Test
    fun reassemblesFramesAcrossChunksLikeTheStockAnalyzer() {
        // The real capture: "\r\nIV\r\n\r\nMF10\r\n\r\nMG2\r\n".
        assertEquals(listOf("IV", "MF10", "MG2"), frames("0d0a49560d0a0d0a4d4631300d0a0d0a4d47320d0a"))
        // A frame split mid-way, and a CRLF split between chunks.
        assertEquals(listOf("MB", "MA"), frames(hex("\r\nM"), hex("B\r"), hex("\n\r\nMA\r\n")))
    }

    @Test
    fun garbledChunksDontGlueFramesTogether() {
        val a = BtFrameAssembler()
        assertTrue(a.push(hex("\r\nMIhalf")).isEmpty())
        assertTrue(a.push("zz-not-hex").isEmpty())
        assertEquals(listOf("MB"), a.push(hex("MB\r\n")).map { String(it) })
        val small = BtFrameAssembler(maxFrameBytes = 8)
        assertTrue(small.push(hex("MI0123456789ABCDEF")).isEmpty())
        assertEquals("the oversized frame is dropped whole", listOf("MA"), small.push(hex("GHIJ\r\nMA\r\n")).map { String(it) })
    }

    @Test
    fun followsPlayStateAndTrackInfo() {
        val t = BtAudioTracker()
        val info = "MI".toByteArray() + "Blinding Lights".toByteArray() + byteArrayOf(-1) + "The Weeknd".toByteArray() +
            byteArrayOf(-1) + "200040".toByteArray() + byteArrayOf(-1) + "3".toByteArray() + byteArrayOf(-1) + "12".toByteArray()
        assertTrue(t.apply("MB".toByteArray(), 1_000))
        assertTrue(t.apply(info, 1_001))
        assertEquals(BtAudioState(connected = true, playing = true, title = "Blinding Lights", artist = "The Weeknd", lastPlayingAtMs = 1_000), t.state)
        assertTrue(t.apply("MA".toByteArray(), 2_000))
        assertFalse(t.state.playing)
        assertEquals("paused keeps the track", "Blinding Lights", t.state.title)
        assertEquals("it played until it paused", 2_000L, t.state.lastPlayingAtMs)
        t.apply("MA".toByteArray(), 2_500)
        assertEquals("already paused: unchanged", 2_000L, t.state.lastPlayingAtMs)
        t.apply("MU3".toByteArray(), 3_000)
        assertTrue(t.state.playing)
        assertEquals(3_000L, t.state.lastPlayingAtMs)
        t.apply("MU2".toByteArray(), 4_000)
        assertFalse(t.state.playing)
    }

    @Test
    fun newlineSeparatedInfoAndUnknownFieldsAreHandled() {
        val t = BtAudioTracker()
        t.apply("MISong ✓\nArtist\n-1".toByteArray(Charsets.UTF_8), 0)
        assertEquals("Song ✓", t.state.title)
        assertEquals("Artist", t.state.artist)
        t.apply("MIUNKNOWN\nUNKNOWN".toByteArray(), 0)
        assertNull(t.state.title)
        assertFalse(t.state.hasTrack)
    }

    @Test
    fun stopDisconnectAndModuleRestartClearTheTrack() {
        for (end in listOf("MY", "MU0", "MU1", "MG1", "MG0", "IS")) {
            val t = BtAudioTracker()
            t.apply("MB".toByteArray(), 0)
            t.apply("MISong\nArtist".toByteArray(), 0)
            t.apply(end.toByteArray(), 1)
            assertFalse(end, t.state.playing)
            assertNull(end, t.state.title)
        }
        val t = BtAudioTracker()
        t.apply("MB".toByteArray(), 0)
        t.apply("MISong\nArtist".toByteArray(), 0)
        t.apply("MG2".toByteArray(), 1) // HFP reconnecting: the music goes on
        t.apply("IA".toByteArray(), 1) // HFP (calls) dropped: A2DP may still be up
        assertTrue(t.state.playing)
        assertEquals("Song", t.state.title)
    }

    @Test
    fun callAndPhonebookFramesAreIgnored() {
        val t = BtAudioTracker()
        for (f in listOf("ID+447700900123", "PBJane Doe\n+447700900123", "MXO001122334455Bhavish's iPhone", "IG", "OK")) {
            assertFalse(f, t.apply(f.toByteArray(), 0))
        }
        assertEquals(BtAudioState(), t.state)
    }

    @Test
    fun theRealCaptureHasNoMusicAndEndsDisconnected() {
        val dir = generateSequence(File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
            .map { File(it, "docs/fixtures/logs") }
            .first { it.isDirectory }
        val lines = File(dir, "raw-can-bt-session.log").readLines(Charsets.UTF_8)
        val recv = lines.filter { BtAudioSource.MARKER in it }
        assertEquals(29, recv.size)
        val assembler = BtFrameAssembler()
        val tracker = BtAudioTracker()
        val all = recv.flatMap { assembler.push(it.substringAfter(BtAudioSource.MARKER)) }
        assertTrue("every frame is a 2-letter command", all.all { it.size >= 2 && it[0] in 'A'.code..'Z'.code })
        all.forEach { tracker.apply(it, 0) }
        assertFalse(tracker.state.playing)
        assertFalse(tracker.state.hasTrack)
        assertFalse(tracker.state.connected)
    }
}
