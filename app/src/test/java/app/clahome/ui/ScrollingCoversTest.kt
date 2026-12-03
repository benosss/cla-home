package app.clahome.ui

import app.clahome.ui.home.pagedForColumns
import org.junit.Assert.assertEquals
import org.junit.Test

/** The music card's covers scroll sideways (owner 2026-11-24); each screenful still reads row by row. */
class ScrollingCoversTest {
    @Test
    fun oneRowKeepsTheListAsItIs() {
        assertEquals(listOf(1, 2, 3, 4, 5, 6), pagedForColumns(listOf(1, 2, 3, 4, 5, 6), columns = 4, rows = 1))
    }

    @Test
    fun twoRowsFillColumnByColumnSoEachScreenfulReadsRowByRow() {
        // Screen 1 shows 1 2 3 over 4 5 6; screen 2 shows 7 8 9 over 10 11 12.
        val items = (1..12).toList()
        assertEquals(listOf(1, 4, 2, 5, 3, 6, 7, 10, 8, 11, 9, 12), pagedForColumns(items, columns = 3, rows = 2))
    }

    @Test
    fun aShortLastScreenfulKeepsItsOrder() {
        assertEquals(listOf(1, 4, 2, 5, 3, 6, 7, 8), pagedForColumns((1..8).toList(), columns = 3, rows = 2))
    }
}
