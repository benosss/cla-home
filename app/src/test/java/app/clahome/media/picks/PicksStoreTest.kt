package app.clahome.media.picks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The on-disk cache of the last good lists, the refresh gate and the cover cache's pure rules. */
class PicksStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private val recent = PicksMapping.recent(PicksTestData.recent())
    private val playlists = PicksMapping.playlists(PicksTestData.playlists())

    @Test
    fun listsRoundTripThroughTheFile() {
        val file = tmp.root.resolve("nobackup/music_picks.json")
        val store = FilePicksStore { file }
        store.save(mapOf(PickTab.RECENT to recent, PickTab.PLAYLISTS to playlists))
        assertTrue(file.exists())
        val text = file.readText()
        assertFalse("never a token in the cache", text.contains("access", ignoreCase = true) || text.contains("Bearer"))
        val back = FilePicksStore { file }.load()
        assertEquals(recent, back[PickTab.RECENT])
        assertEquals(playlists, back[PickTab.PLAYLISTS])
    }

    @Test
    fun upNextIsNeverPersistedAndEmptyListsRemoveTheFile() {
        val file = tmp.root.resolve("music_picks.json")
        val store = FilePicksStore { file }
        val queue = PicksMapping.upNext(listOf(app.clahome.core.QueueItem("Night Drive", "Tidewater", id = 3)))
        store.save(mapOf(PickTab.UP_NEXT to queue, PickTab.RECENT to recent))
        assertEquals(setOf(PickTab.RECENT), store.load().keys)
        store.save(mapOf(PickTab.RECENT to emptyList()))
        assertFalse(file.exists())
        store.save(mapOf(PickTab.PLAYLISTS to playlists))
        store.clear()
        assertTrue(store.load().isEmpty())
    }

    @Test
    fun aMissingCorruptOrForeignFileReadsAsEmpty() {
        val file = tmp.root.resolve("music_picks.json")
        assertTrue(FilePicksStore { file }.load().isEmpty())
        file.writeText("{not json")
        assertTrue(FilePicksStore { file }.load().isEmpty())
        file.writeText("""{"version":99,"lists":{"RECENT":[{"key":"spotify:track:a","title":"Coastline","kind":"TRACK"}]}}""")
        assertTrue("another format version is ignored", FilePicksStore { file }.load().isEmpty())
        file.writeText(
            """{"version":1,"lists":{"RECENT":[
                {"key":"spotify:playlist:p","title":"Drive Home","kind":"PLAYLIST"},
                {"key":"javascript:x","title":"Night Drive","kind":"TRACK"},
                {"key":"spotify:track:a","title":"Coastline","art":"http://plain/x","kind":"TRACK"}],
               "SOMETHING":[]}}""",
        )
        val back = FilePicksStore { file }.load().getValue(PickTab.RECENT)
        assertEquals("only well-formed tracks come back", listOf("Coastline"), back.map { it.title })
        assertEquals(null, back.single().artUrl)
    }

    @Test
    fun theGateAllowsOneFetchPerMinutePerListAndHonoursRetryAfter() {
        val gate = RefreshGate()
        assertTrue(gate.admit(PickTab.RECENT, 0))
        assertFalse(gate.admit(PickTab.RECENT, 59_999))
        assertTrue("lists are independent", gate.admit(PickTab.PLAYLISTS, 10))
        assertTrue(gate.admit(PickTab.RECENT, 60_000))
        assertTrue("force skips the minute", gate.admit(PickTab.RECENT, 60_001, force = true))
        gate.backOff(PickTab.RECENT, 70_000, retryAfterSec = 120)
        assertFalse("but never a 429 back-off", gate.admit(PickTab.RECENT, 189_999, force = true))
        assertTrue(gate.admit(PickTab.RECENT, 190_000))
        assertFalse("a longer background interval", gate.admit(PickTab.PLAYLISTS, 120_000, intervalMs = 600_000))
    }

    @Test
    fun theCoverDiskCacheDropsTheLeastRecentlyUsedFirst() {
        val entries = listOf(
            CoverDisk.Entry("a", 6, lastUsedMs = 300),
            CoverDisk.Entry("b", 6, lastUsedMs = 100),
            CoverDisk.Entry("c", 6, lastUsedMs = 200),
        )
        assertEquals(emptyList<String>(), CoverDisk.toDelete(entries, capBytes = 18))
        assertEquals(listOf("b"), CoverDisk.toDelete(entries, capBytes = 12))
        assertEquals(listOf("b", "c"), CoverDisk.toDelete(entries, capBytes = 11))
    }

    @Test
    fun coversDecodeAtAboutTheDrawnSize() {
        assertEquals("300 px halves to 150, still at least 136", 2, CoverDisk.sampleSize(300, 300, 136))
        assertEquals(1, CoverDisk.sampleSize(250, 250, 136))
        assertEquals(4, CoverDisk.sampleSize(640, 640, 136))
        assertEquals(2, CoverDisk.sampleSize(640, 480, 300))
        assertEquals(1, CoverDisk.sampleSize(64, 64, 136))
        assertEquals("names reveal nothing about the url", 64, CoverLoader.fileName("https://i.example.test/x").length)
    }
}
