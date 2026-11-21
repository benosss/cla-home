package app.clahome.ui

import app.clahome.ui.theme.DinDigits
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * The bundled D-DIN fonts (docs/THIRD_PARTY.md): byte for byte the published files, shipped with their licence, and
 * in agreement with the digit widths the UI uses for fixed-width figures ([DinDigits]).
 */
class FontAssetsTest {

    private val fontDir = File("src/main/res/font")

    /** Bundled name → SHA-256 of the published file (Fedora d-din-fonts 1.0, Datto's D-DIN_complete-v1.0.zip). */
    private val published = mapOf(
        "d_din_regular.ttf" to "705bece88e33c8f86d0ace0c7d93ee143b745cba7a99643753a4f91c3c22e204",
        "d_din_bold.ttf" to "69cc46d24509802693a2a5f6e1b18bcad65f8baf5fd3c08b9bd364beb2a8bdd5",
        "d_din_condensed_regular.ttf" to "724b48d534dbcde7a9f039bddc3a7344d4913de43726f3b7d7a56f0770a8ea6b",
        "d_din_condensed_bold.ttf" to "664e694799db84a910f08edc717916763a2e3f23ee44b4530769968768b34293",
    )

    @Test
    fun theFontsAreThePublishedFilesUnmodified() {
        assertEquals(published.keys, fontDir.listFiles().orEmpty().map { it.name }.toSet())
        published.forEach { (name, sha) -> assertEquals(name, sha, sha256(File(fontDir, name).readBytes())) }
    }

    @Test
    fun theLicenceShipsWithTheFonts() {
        val ofl = File("src/main/assets/licenses/D-DIN-OFL-1.1.txt").readText()
        assertTrue(ofl.contains("SIL Open Font License, Version 1.1"))
        assertTrue(ofl.contains("Copyright (C) 2017 Datto Inc."))
        assertTrue(ofl.contains("Reserved Font Names \"D-DIN\""))
        assertTrue(File("src/main/assets/licenses/D-DIN-FONTLOG.txt").readText().contains("D-DIN"))
    }

    @Test
    fun theFixedWidthFigureTableMatchesTheFonts() {
        fun digits(name: String): IntArray {
            val font = Ttf(File(fontDir, name).readBytes())
            assertEquals(DinDigits.UNITS_PER_EM, font.unitsPerEm)
            return IntArray(10) { d -> font.advance('0' + d) }
        }
        assertArrayEquals(DinDigits.REGULAR, digits("d_din_regular.ttf"))
        assertArrayEquals(DinDigits.BOLD, digits("d_din_bold.ttf"))
        assertArrayEquals(DinDigits.CONDENSED, digits("d_din_condensed_regular.ttf"))
        assertArrayEquals(DinDigits.CONDENSED_BOLD, digits("d_din_condensed_bold.ttf"))
    }

    @Test
    fun theFontsAreOnlyRegularAndBold() {
        val weights = published.keys.associateWith { Ttf(File(fontDir, it).readBytes()).weightClass }
        assertEquals(mapOf("d_din_regular.ttf" to 400, "d_din_bold.ttf" to 700, "d_din_condensed_regular.ttf" to 400, "d_din_condensed_bold.ttf" to 700), weights)
    }

    @Test
    fun everyCharacterTheUiUsesIsInTheFont() {
        // Typographic marks the UI writes; a missing glyph would fall back to another font mid-word.
        val font = Ttf(File(fontDir, "d_din_regular.ttf").readBytes())
        "°—…’".forEach { c -> assertTrue("U+%04X".format(c.code), font.hasGlyph(c)) }
        (' '..'~').forEach { c -> assertTrue("'$c'", font.hasGlyph(c)) }
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Just enough of a TrueType reader for the head, OS/2, hhea, hmtx and cmap (format 4) tables. */
    private class Ttf(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes)
        private val tables: Map<String, Int> = (0 until u16(4)).associate { i ->
            val rec = 12 + 16 * i
            String(bytes, rec, 4, Charsets.US_ASCII) to b.getInt(rec + 8)
        }

        val unitsPerEm: Int get() = u16(table("head") + 18)
        val weightClass: Int get() = u16(table("OS/2") + 4)

        fun hasGlyph(c: Char) = glyph(c) != 0

        fun advance(c: Char): Int {
            val count = u16(table("hhea") + 34)
            val g = glyph(c).coerceAtMost(count - 1)
            return u16(table("hmtx") + 4 * g)
        }

        private fun glyph(c: Char): Int {
            val cmap = table("cmap")
            val sub = (0 until u16(cmap + 2)).map { i -> cmap + 4 + 8 * i }
                .first { r -> u16(r) in setOf(0, 3) && u16(cmap + b.getInt(r + 4)) == 4 }
                .let { r -> cmap + b.getInt(r + 4) }
            val segs = u16(sub + 6) / 2
            val ends = sub + 14
            val starts = ends + 2 * segs + 2
            val deltas = starts + 2 * segs
            val offsets = deltas + 2 * segs
            val code = c.code
            for (i in 0 until segs) {
                if (code > u16(ends + 2 * i)) continue
                val start = u16(starts + 2 * i)
                if (code < start) return 0
                val delta = b.getShort(deltas + 2 * i).toInt()
                val ro = u16(offsets + 2 * i)
                if (ro == 0) return (code + delta) and 0xFFFF
                val g = u16(offsets + 2 * i + ro + 2 * (code - start))
                return if (g == 0) 0 else (g + delta) and 0xFFFF
            }
            return 0
        }

        private fun table(tag: String) = requireNotNull(tables[tag]) { "no $tag table" }
        private fun u16(at: Int) = b.getShort(at).toInt() and 0xFFFF
    }
}
