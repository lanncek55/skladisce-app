package si.skladisce.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.data.db.ArticleEntity
import si.skladisce.app.data.db.StockLocationEntity
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.data.model.RackMapLogic
import si.skladisce.app.data.model.ShelfCellStatus
import si.skladisce.app.data.model.WarehouseBusinessLogic
import si.skladisce.app.export.ShelfQrLayoutConfig
import si.skladisce.app.export.ShelfQrLayoutHelper

class RackMapLogicTest {

    private fun makeItem(
        sku: String,
        name: String,
        boxTotal: Int,
        minQty: Int,
        locs: List<StockLocationEntity>
    ): InventoryItem {
        val art = ArticleEntity(
            sku = sku,
            name = name,
            category = "Pohištvo",
            boxTotal = boxTotal,
            minQuantity = minQty,
            primaryWarehouse = "spodnje",
            lastUpdated = "2026-12-10T10:00:00.000Z"
        )
        return WarehouseBusinessLogic.buildInventoryItem(art, locs)
    }

    @Test
    fun `buildSnapshot renders shelves top down and classifies empty ok and attention`() {
        val layout: ShelfQrLayoutConfig = ShelfQrLayoutHelper.applyRange(
            ShelfQrLayoutHelper.createDefault(),
            letterFrom = 'A',
            letterTo = 'A',
            rackFrom = 0,
            rackTo = 1,
            defaultShelves = 3
        )
        // Normal OK item on A/0/2
        val okItem = makeItem(
            sku = "3600001",
            name = "Miza NORD",
            boxTotal = 1,
            minQty = 1,
            locs = listOf(
                StockLocationEntity("3600001_b1_A/0/2", "3600001", 1, "A/0/2", "spodnje", null, 5, true, "2026-12-10T10:00:00.000Z")
            )
        )
        // Incomplete/Low item on A/1/0 -> ATTENTION
        val warnItem = makeItem(
            sku = "3600002",
            name = "Omara LIM",
            boxTotal = 2,
            minQty = 2,
            locs = listOf(
                StockLocationEntity("3600002_b1_A/1/0", "3600002", 1, "A/1/0", "spodnje", null, 1, true, "2026-12-10T10:00:00.000Z")
            )
        )

        val snap = RackMapLogic.buildSnapshot(listOf(okItem, warnItem), emptyList(), layout, searchQuery = "")
        assertEquals(1, snap.rows.size)
        val rowA = snap.rows[0]
        assertEquals('A', rowA.letter)
        assertEquals(6, rowA.totalShelves)
        assertEquals(2, rowA.occupiedShelves)
        assertEquals(6, rowA.totalBoxes)
        assertEquals(1, rowA.attentionCount)

        val rack0 = rowA.racks[0]
        // Top-down order: 2, 1, 0
        assertEquals(listOf("A/0/2", "A/0/1", "A/0/0"), rack0.shelvesTopDown.map { it.code })
        assertEquals(ShelfCellStatus.OK, rack0.shelvesTopDown[0].status)
        assertEquals(ShelfCellStatus.EMPTY, rack0.shelvesTopDown[1].status)
        assertEquals(ShelfCellStatus.EMPTY, rack0.shelvesTopDown[2].status)

        val rack1 = rowA.racks[1]
        assertEquals(ShelfCellStatus.ATTENTION, rack1.shelvesTopDown.last().status)
    }

    @Test
    fun `buildSnapshot auto expands stock outside saved layout and buckets non-grid shelves`() {
        val layout = ShelfQrLayoutHelper.applyRange(
            ShelfQrLayoutHelper.createDefault(),
            letterFrom = 'A',
            letterTo = 'B',
            rackFrom = 0,
            rackTo = 0,
            defaultShelves = 2
        )
        val extraItem = makeItem(
            sku = "3618930",
            name = "Predalnik",
            boxTotal = 1,
            minQty = 0,
            locs = listOf(
                StockLocationEntity("3618930_b1_S/2/3", "3618930", 1, "S/2/3", "spodnje", null, 4, true, "2026-12-10T10:00:00.000Z"),
                StockLocationEntity("3618930_b1_Polica T-01", "3618930", 1, "Polica T-01", "trgovina", null, 2, false, "2026-12-10T10:00:00.000Z")
            )
        )
        val barcodes = listOf(
            ArticleBarcodeEntity(barcode = "5701234567890", sku = "3618930", boxNum = 1, createdAt = "2026-12-10T10:00:00.000Z")
        )

        val snap = RackMapLogic.buildSnapshot(listOf(extraItem), barcodes, layout, searchQuery = "57012345")
        val rowS = snap.rows.firstOrNull { it.letter == 'S' }
        assertNotNull(rowS)
        val cellS23 = rowS!!.racks.first().shelvesTopDown.firstOrNull { it.code == "S/2/3" }
        assertNotNull(cellS23)
        assertEquals(4, cellS23!!.totalBoxes)
        assertTrue(cellS23.matchesSearch)

        assertEquals(1, snap.otherLocations.size)
        assertEquals("Polica T-01", snap.otherLocations[0].code)
        assertEquals(2, snap.otherLocations[0].totalBoxes)
        assertTrue(snap.otherLocations[0].matchesSearch)
        assertEquals(2, snap.matchedShelvesCount)

        // Ensure unmatched shelf stays false
        val emptyA = snap.rows.first { it.letter == 'A' }.racks.first().shelvesTopDown.first()
        assertFalse(emptyA.matchesSearch)
    }
}
