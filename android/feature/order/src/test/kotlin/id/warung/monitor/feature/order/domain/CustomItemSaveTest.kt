package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CustomItemSaveTest {

    /** Mock of the catalog callback: records what the screen would save. */
    private class CatalogSinkMock {
        val saved = mutableListOf<String>()

        fun save(decision: CustomItemSaveDecision) {
            decision.catalogName?.let { saved += it }
        }
    }

    @Test
    fun unchecked_box_keeps_the_item_out_of_the_catalog() {
        val sink = CatalogSinkMock()
        val decision = decideCustomItemSave("Plastik", 2_000L, saveToCatalog = false)!!
        sink.save(decision)

        assertEquals("Plastik", decision.orderName)
        assertEquals(2_000L, decision.price)
        assertNull(decision.catalogName)
        assertEquals(0, sink.saved.size)
    }

    @Test
    fun checked_box_saves_the_item_to_the_catalog_once() {
        val sink = CatalogSinkMock()
        val decision = decideCustomItemSave("Es teh", 5_000L, saveToCatalog = true)!!
        sink.save(decision)

        assertEquals("Es teh", decision.catalogName)
        assertEquals(1, sink.saved.size)
        assertEquals("Es teh", sink.saved.single())
        assertEquals(5_000L, decision.price)
    }

    @Test
    fun incomplete_form_has_no_decision() {
        assertNull(decideCustomItemSave("", 5_000L, saveToCatalog = true))
        assertNull(decideCustomItemSave("Es teh", 0L, saveToCatalog = true))
        assertNull(decideCustomItemSave("   ", 1_000L, saveToCatalog = false))
    }

    @Test
    fun name_is_trimmed_before_saving() {
        val decision = decideCustomItemSave("  Es teh  ", 5_000L, saveToCatalog = true)!!
        assertEquals("Es teh", decision.orderName)
        assertEquals("Es teh", decision.catalogName)
    }
}
