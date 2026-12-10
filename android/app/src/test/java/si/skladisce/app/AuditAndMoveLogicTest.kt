package si.skladisce.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import si.skladisce.app.data.db.ArticleEntity
import si.skladisce.app.data.db.StockLocationEntity
import si.skladisce.app.data.model.AuditScanOutcome
import si.skladisce.app.data.model.AuditSessionLogic
import si.skladisce.app.data.model.AuditWrongShelfPrompt
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.data.model.MoveStep
import si.skladisce.app.data.model.MoveWorkflowLogic
import si.skladisce.app.data.model.MoveWorkflowState
import si.skladisce.app.data.model.WarehouseBusinessLogic

class AuditAndMoveLogicTest {

    private fun sampleMultiBoxItem(): InventoryItem {
        val art = ArticleEntity(
            sku = "3618930",
            name = "Predalnik LIMFJORDEN",
            category = "Pohištvo",
            boxTotal = 2,
            minQuantity = 1,
            primaryWarehouse = "spodnje",
            lastUpdated = "2026-12-10T10:00:00.000Z"
        )
        val stocks = listOf(
            StockLocationEntity("3618930_b1_A/0/0", "3618930", 1, "A/0/0", "spodnje", null, 4, true, "2026-12-10T10:00:00.000Z"),
            StockLocationEntity("3618930_b2_A/0/0", "3618930", 2, "A/0/0", "spodnje", null, 3, false, "2026-12-10T10:00:00.000Z"),
            StockLocationEntity("3618930_b1_B/1/0", "3618930", 1, "B/1/0", "spodnje", null, 2, false, "2026-12-10T10:00:00.000Z")
        )
        return WarehouseBusinessLogic.buildInventoryItem(art, stocks)
    }

    private fun sampleSingleBoxItem(): InventoryItem {
        val art = ArticleEntity(
            sku = "3650044",
            name = "Pisarniška miza ASTRUP",
            category = "Pohištvo",
            boxTotal = 1,
            minQuantity = 2,
            primaryWarehouse = "spodnje",
            lastUpdated = "2026-12-10T10:00:00.000Z"
        )
        val stocks = listOf(
            StockLocationEntity("3650044_b1_B/1/0", "3650044", 1, "B/1/0", "spodnje", null, 5, true, "2026-12-10T10:00:00.000Z")
        )
        return WarehouseBusinessLogic.buildInventoryItem(art, stocks)
    }

    @Test
    fun `move workflow follows strict 3-step QR flow and clamps quantity`() {
        val item = sampleMultiBoxItem()
        var st = MoveWorkflowState()

        // Guard: scanning item on step 1 gives clear error
        val blockedEarly = MoveWorkflowLogic.onItemScanned(st, item, 2, item.sku)
        assertEquals(MoveStep.SCAN_SOURCE_SHELF, blockedEarly.step)
        assertNotNull(blockedEarly.errorHint)

        // Step 1: source shelf QR
        st = MoveWorkflowLogic.onShelfScanned(st, "SKLADISCE:LOC:A/0/0")
        assertEquals(MoveStep.SCAN_ITEM, st.step)
        assertEquals("A/0/0", st.sourceShelf)
        assertNull(st.errorHint)

        // Step 2: item on another shelf gives helpful error instead of advancing
        val wrongItem = sampleSingleBoxItem()
        val missingOnSource = MoveWorkflowLogic.onItemScanned(st, wrongItem, 1, wrongItem.sku)
        assertEquals(MoveStep.SCAN_ITEM, missingOnSource.step)
        assertTrue(missingOnSource.errorHint!!.contains("B/1/0"))

        // Step 2: valid item (box 2/2 on A/0/0)
        st = MoveWorkflowLogic.onItemScanned(st, item, 2, item.sku)
        assertEquals(MoveStep.SCAN_TARGET_SHELF, st.step)
        assertEquals(2, st.boxNum)
        assertEquals(3, st.availableQtyOnSource)
        assertNull(st.errorHint)

        // Guard: scanning item on step 3 gives reminder to scan target QR
        val blockedStep3 = MoveWorkflowLogic.onItemScanned(st, item, 1, item.sku)
        assertEquals(MoveStep.SCAN_TARGET_SHELF, blockedStep3.step)
        assertNotNull(blockedStep3.errorHint)

        // Guard: scanning identical target shelf is rejected
        val sameShelf = MoveWorkflowLogic.onShelfScanned(st, "A/0/0")
        assertEquals(MoveStep.SCAN_TARGET_SHELF, sameShelf.step)
        assertTrue(sameShelf.errorHint!!.contains("enak"))

        // Step 3: valid target shelf -> CONFIRM
        st = MoveWorkflowLogic.onShelfScanned(st, "REGAL:C/2/1")
        assertEquals(MoveStep.CONFIRM, st.step)
        assertEquals("C/2/1", st.targetShelf)
        assertNull(st.errorHint)

        // Quantity clamping & switching box
        st = MoveWorkflowLogic.setQuantity(st, 99)
        assertEquals(3, st.quantity)
        st = MoveWorkflowLogic.selectBox(st, 1)
        assertEquals(4, st.availableQtyOnSource)

        // Reset preserves lastSourceShelf for rapid repeat moves
        val reset = MoveWorkflowLogic.reset(st, keepLastSource = true)
        assertEquals(MoveStep.SCAN_SOURCE_SHELF, reset.step)
        assertEquals("A/0/0", reset.lastSourceShelf)
    }

    @Test
    fun `audit scan targets exact boxNum and never increments wrong box`() {
        val items = listOf(sampleMultiBoxItem(), sampleSingleBoxItem())
        val (initialEntries, _) = AuditSessionLogic.mergeEntriesWithInventory(items, emptyList(), null)

        // Scan box 2/2 on A/0/0
        val out = AuditSessionLogic.processScan(
            entries = initialEntries,
            items = items,
            resolvedSku = "3618930",
            explicitBoxNum = 2,
            lockedShelf = "A/0/0"
        )
        assertTrue(out is AuditScanOutcome.Counted)
        val counted = out as AuditScanOutcome.Counted
        assertEquals(2, counted.entry.boxNum)
        assertEquals(1, counted.entry.countedQty)
        val box1 = counted.entries.first { it.sku == "3618930" && it.boxNum == 1 && it.shelf == "A/0/0" }
        assertFalse(box1.isCounted)
        assertEquals(0, box1.countedQty)

        // Scan without boxNum when both 1/2 and 2/2 sit on A/0/0 asks worker cleanly
        val ambiguous = AuditSessionLogic.processScan(
            entries = counted.entries,
            items = items,
            resolvedSku = "3618930",
            explicitBoxNum = null,
            lockedShelf = "A/0/0"
        )
        assertTrue(ambiguous is AuditScanOutcome.NeedsBoxChoice)
    }

    @Test
    fun `audit detects wrong shelf, adds surplus, and undoes cleanly`() {
        val items = listOf(sampleMultiBoxItem(), sampleSingleBoxItem())
        val (initialEntries, _) = AuditSessionLogic.mergeEntriesWithInventory(items, emptyList(), null)

        // Scanning single-box item (booked on B/1/0) while auditing A/0/0 -> WrongShelf
        val res = AuditSessionLogic.processScan(
            entries = initialEntries,
            items = items,
            resolvedSku = "3650044",
            explicitBoxNum = 1,
            lockedShelf = "A/0/0"
        )
        assertTrue(res is AuditScanOutcome.WrongShelf)
        val prompt: AuditWrongShelfPrompt = (res as AuditScanOutcome.WrongShelf).prompt
        assertEquals("A/0/0", prompt.lockedShelf)
        assertEquals(listOf("B/1/0" to 5), prompt.otherLocations)

        // Add as unexpected surplus on A/0/0
        val (withSurplus, undoAction) = AuditSessionLogic.addUnexpectedSurplus(initialEntries, prompt, qty = 1)
        val addedRow = withSurplus.firstOrNull { it.sku == "3650044" && it.shelf == "A/0/0" }
        assertNotNull(addedRow)
        assertTrue(addedRow!!.isUnexpected)
        assertEquals(0, addedRow.bookQty)
        assertEquals(1, addedRow.countedQty)
        assertEquals(1, addedRow.diff)

        // Undo removes the newly added unexpected row completely
        val afterUndo = AuditSessionLogic.undoLastScan(withSurplus, undoAction)
        assertFalse(afterUndo.any { it.sku == "3650044" && it.shelf == "A/0/0" })
    }

    @Test
    fun `audit finish shelf handles uncounted rows and draft round-trips via JSON`() {
        val items = listOf(sampleMultiBoxItem(), sampleSingleBoxItem())
        val (initialEntries, _) = AuditSessionLogic.mergeEntriesWithInventory(items, emptyList(), null)

        // Count box 1/2 on A/0/0 four times to match bookQty = 4
        var stateEntries = initialEntries
        repeat(4) {
            val out = AuditSessionLogic.processScan(stateEntries, items, "3618930", 1, "A/0/0") as AuditScanOutcome.Counted
            stateEntries = out.entries
        }
        // Resolve remaining uncounted on A/0/0 (box 2/2, book=3) as 0 (missing!)
        val resolvedZero = AuditSessionLogic.resolveUncountedOnShelf(stateEntries, "A/0/0", markAsZero = true)
        val box2 = resolvedZero.first { it.sku == "3618930" && it.boxNum == 2 && it.shelf == "A/0/0" }
        assertTrue(box2.isCounted)
        assertEquals(0, box2.countedQty)
        assertEquals(-3, box2.diff)

        // Encode & restore JSON draft (plus completed shelves)
        val json = AuditSessionLogic.encodeDraftJson(resolvedZero, activeShelf = "A/0/0", completedShelves = setOf("A/0/0"))
        assertTrue(json.isNotBlank())

        val (restored, meta) = AuditSessionLogic.mergeEntriesWithInventory(items, emptyList(), json)
        assertEquals("A/0/0", meta.activeShelf)
        assertTrue("A/0/0" in meta.completedShelves)
        val restoredBox2 = restored.first { it.sku == "3618930" && it.boxNum == 2 && it.shelf == "A/0/0" }
        assertTrue(restoredBox2.isCounted)
        assertEquals(0, restoredBox2.countedQty)

        val diffSummary = AuditSessionLogic.computeDiffSummary(restored)
        assertEquals(1, diffSummary.changedEntries.size)
        assertEquals(3, diffSummary.totalShortage)
        assertEquals(0, diffSummary.totalSurplus)
        assertFalse(diffSummary.hasLargeDiff)

        // Verify resolveUncountedOnShelf with markAsZero = false confirms book quantity
        val matchedMissing = AuditSessionLogic.resolveUncountedOnShelf(initialEntries, "B/1/0", markAsZero = false)
        val bShelfRow = matchedMissing.first { it.sku == "3650044" && it.shelf == "B/1/0" }
        assertTrue(bShelfRow.isCounted)
        assertEquals(5, bShelfRow.countedQty)
        assertEquals(0, bShelfRow.diff)
    }
}
