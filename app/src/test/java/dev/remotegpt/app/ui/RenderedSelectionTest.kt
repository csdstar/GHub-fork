package dev.remotegpt.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RenderedSelectionTest {
    @Test fun partialEndsPreserveInteriorListsCodeAndTablesInDocumentOrder() {
        val parts = listOf(
            RenderedRun(0, 0, "Before start"),
            RenderedRun(17, 15, "first", "- "),
            RenderedRun(25, 15, "second", "  - "),
            RenderedRun(40, 40, "def f():\n    pass\n"),
            RenderedRun(80, 79, "one", tableRow = 79),
            RenderedRun(86, 79, "two", tableRow = 79),
            RenderedRun(92, 79, "end after", tableRow = 91),
        )
        assertEquals("start\n\n- first\n  - second\n\ndef f():\n    pass\n\none\ttwo\nend",
            selectionText(parts.reversed(), TextPoint(0, 7), TextPoint(92, 3)))
    }

    @Test fun singleVisibleWordUsesRenderedIndicesAndDropsListMarkerOnPartialSelection() {
        val part = RenderedRun(3, 0, "one two three", "1. ")
        assertEquals("two", selectionText(listOf(part), TextPoint(3, 4), TextPoint(3, 7)))
    }
}
