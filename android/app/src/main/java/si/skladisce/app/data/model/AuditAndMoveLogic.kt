package si.skladisce.app.data.model

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import si.skladisce.app.scanner.WarehouseOcrParser
import kotlin.math.abs
import kotlin.math.max

enum class MoveStep {
    SCAN_SOURCE_SHELF,
    SCAN_ITEM,
    SCAN_TARGET_SHELF,
    CONFIRM
}

data class MoveWorkflowState(
    val step: MoveStep = MoveStep.SCAN_SOURCE_SHELF,
    val sourceShelf: String = "",
    val sku: String = "",
    val itemName: String = "",
    val boxNum: Int = 1,
    val boxTotal: Int = 1,
    val availableQtyOnSource: Int = 0,
    val availableBoxesOnSource: Map<Int, Int> = emptyMap(),
    val targetShelf: String = "",
    val quantity: Int = 1,
    val errorHint: String? = null,
    val lastSourceShelf: String = ""
)

object MoveWorkflowLogic {

    fun normalizeShelfCode(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        return if (WarehouseOcrParser.isShelfQRCode(clean)) {
            WarehouseOcrParser.parseShelfQR(clean).code
        } else {
            clean
        }
    }

    fun onShelfScanned(state: MoveWorkflowState, rawShelfCode: String): MoveWorkflowState {
        val shelfCode = normalizeShelfCode(rawShelfCode)
        if (shelfCode.isEmpty()) return state

        return when (state.step) {
            MoveStep.SCAN_SOURCE_SHELF, MoveStep.SCAN_ITEM -> {
                state.copy(
                    step = MoveStep.SCAN_ITEM,
                    sourceShelf = shelfCode,
                    sku = "",
                    itemName = "",
                    boxNum = 1,
                    boxTotal = 1,
                    availableQtyOnSource = 0,
                    availableBoxesOnSource = emptyMap(),
                    targetShelf = "",
                    quantity = 1,
                    errorHint = null
                )
            }
            MoveStep.SCAN_TARGET_SHELF, MoveStep.CONFIRM -> {
                if (shelfCode.equals(state.sourceShelf, ignoreCase = true)) {
                    state.copy(
                        step = MoveStep.SCAN_TARGET_SHELF,
                        errorHint = "Končni regal ne sme biti enak začetnemu (${state.sourceShelf})."
                    )
                } else {
                    state.copy(
                        step = MoveStep.CONFIRM,
                        targetShelf = shelfCode,
                        errorHint = null
                    )
                }
            }
        }
    }

    fun onItemScanned(
        state: MoveWorkflowState,
        item: InventoryItem?,
        explicitBoxNum: Int?,
        rawCode: String
    ): MoveWorkflowState {
        if (state.step == MoveStep.SCAN_SOURCE_SHELF) {
            return state.copy(errorHint = "Najprej poskeniraj QR ZAČETNEGA regala (korak 1/3).")
        }
        if (state.step == MoveStep.SCAN_TARGET_SHELF) {
            return state.copy(errorHint = "Zdaj poskeniraj QR KONČNEGA regala (korak 3/3).")
        }
        if (state.step != MoveStep.SCAN_ITEM) {
            return state
        }
        if (item == null) {
            return state.copy(errorHint = "Artikel '$rawCode' ne obstaja v bazi.")
        }

        val boxesOnSource = linkedMapOf<Int, Int>()
        for (b in item.breakdown) {
            val qtyAtSource = b.locations
                .filter { it.boxId == null && it.count > 0 && it.name.equals(state.sourceShelf, ignoreCase = true) }
                .sumOf { it.count }
            if (qtyAtSource > 0) {
                boxesOnSource[b.boxNum] = qtyAtSource
            }
        }

        if (boxesOnSource.isEmpty()) {
            val otherShelves = item.breakdown
                .flatMap { it.locations }
                .filter { it.boxId == null && it.count > 0 && !it.name.equals(state.sourceShelf, ignoreCase = true) }
                .map { it.name }
                .distinct()
                .take(4)
            val extra = if (otherShelves.isNotEmpty()) {
                " (knjižen na: ${otherShelves.joinToString(", ")})"
            } else {
                " (zaloga je 0)"
            }
            return state.copy(errorHint = "${item.name} nima zaloge na regalu ${state.sourceShelf}$extra.")
        }

        val chosenBox = if (explicitBoxNum != null) {
            val qty = boxesOnSource[explicitBoxNum] ?: 0
            if (qty <= 0) {
                val present = boxesOnSource.keys.sorted().joinToString(", ") { "$it/${item.boxTotal}" }
                return state.copy(
                    errorHint = "Škatla $explicitBoxNum/${item.boxTotal} artikla ${item.name} ni na regalu ${state.sourceShelf} (tam so: $present)."
                )
            }
            explicitBoxNum
        } else {
            boxesOnSource.keys.min()
        }

        val avail = boxesOnSource[chosenBox] ?: 1
        return state.copy(
            step = MoveStep.SCAN_TARGET_SHELF,
            sku = item.sku,
            itemName = item.name,
            boxNum = chosenBox,
            boxTotal = max(1, item.boxTotal),
            availableQtyOnSource = avail,
            availableBoxesOnSource = boxesOnSource,
            quantity = 1.coerceIn(1, avail),
            errorHint = null
        )
    }

    fun selectBox(state: MoveWorkflowState, newBoxNum: Int): MoveWorkflowState {
        val avail = state.availableBoxesOnSource[newBoxNum] ?: return state
        return state.copy(
            boxNum = newBoxNum,
            availableQtyOnSource = avail,
            quantity = state.quantity.coerceIn(1, max(1, avail)),
            errorHint = null
        )
    }

    fun setQuantity(state: MoveWorkflowState, qty: Int): MoveWorkflowState {
        val maxAllowed = max(1, state.availableQtyOnSource)
        return state.copy(quantity = qty.coerceIn(1, maxAllowed), errorHint = null)
    }

    fun stepBack(state: MoveWorkflowState): MoveWorkflowState {
        return when (state.step) {
            MoveStep.CONFIRM -> state.copy(step = MoveStep.SCAN_TARGET_SHELF, targetShelf = "", errorHint = null)
            MoveStep.SCAN_TARGET_SHELF -> state.copy(
                step = MoveStep.SCAN_ITEM,
                sku = "",
                itemName = "",
                boxNum = 1,
                boxTotal = 1,
                availableQtyOnSource = 0,
                availableBoxesOnSource = emptyMap(),
                quantity = 1,
                errorHint = null
            )
            MoveStep.SCAN_ITEM -> state.copy(step = MoveStep.SCAN_SOURCE_SHELF, sourceShelf = "", errorHint = null)
            MoveStep.SCAN_SOURCE_SHELF -> state.copy(errorHint = null)
        }
    }

    fun reset(state: MoveWorkflowState, keepLastSource: Boolean = true): MoveWorkflowState {
        val last = if (keepLastSource && state.sourceShelf.isNotBlank()) state.sourceShelf else state.lastSourceShelf
        return MoveWorkflowState(
            step = MoveStep.SCAN_SOURCE_SHELF,
            lastSourceShelf = last
        )
    }
}

data class AuditScanAction(
    val entryKey: String,
    val previousQty: Int,
    val wasCounted: Boolean,
    val wasAddedUnexpected: Boolean,
    val summaryText: String,
    val isWarning: Boolean = false
)

data class AuditWrongShelfPrompt(
    val sku: String,
    val itemName: String,
    val boxNum: Int,
    val boxTotal: Int,
    val lockedShelf: String,
    val lockedWarehouse: String,
    val otherLocations: List<Pair<String, Int>>
)

data class AuditBoxChoicePrompt(
    val item: InventoryItem,
    val lockedShelf: String
)

data class AuditFinishShelfPrompt(
    val shelf: String,
    val uncountedEntries: List<AuditEntry>
)

data class ShelfAuditSummary(
    val shelf: String,
    val warehouse: String,
    val totalPositions: Int,
    val countedPositions: Int,
    val diffPositions: Int,
    val isCompleted: Boolean
)

data class AuditDiffSummary(
    val changedEntries: List<AuditEntry>,
    val totalSurplus: Int,
    val totalShortage: Int,
    val hasLargeDiff: Boolean,
    val uncountedCount: Int
)

sealed class AuditScanOutcome {
    data class Counted(
        val entries: List<AuditEntry>,
        val entry: AuditEntry,
        val undoAction: AuditScanAction,
        val isSurplus: Boolean
    ) : AuditScanOutcome()

    data class NeedsBoxChoice(val prompt: AuditBoxChoicePrompt) : AuditScanOutcome()
    data class WrongShelf(val prompt: AuditWrongShelfPrompt) : AuditScanOutcome()
    data class UnknownItem(val rawCode: String) : AuditScanOutcome()
}

data class AuditDraftMeta(
    val activeShelf: String = "all",
    val completedShelves: Set<String> = emptySet()
)

data class AuditDraftEntryJson(
    @SerializedName("key") val key: String = "",
    @SerializedName("sku") val sku: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("category") val category: String = "",
    @SerializedName("boxNum") val boxNum: Int = 1,
    @SerializedName("boxTotal") val boxTotal: Int = 1,
    @SerializedName("shelf") val shelf: String = "",
    @SerializedName("warehouse") val warehouse: String = "zgornje",
    @SerializedName("countedQty") val countedQty: Int = 0,
    @SerializedName("isUnexpected") val isUnexpected: Boolean = false
)

data class AuditDraftPayload(
    @SerializedName("activeShelf") val activeShelf: String = "all",
    @SerializedName("completedShelves") val completedShelves: List<String> = emptyList(),
    @SerializedName("countedEntries") val countedEntries: List<AuditDraftEntryJson> = emptyList()
)

object AuditSessionLogic {
    private val gson = Gson()

    fun encodeDraftJson(
        entries: List<AuditEntry>,
        activeShelf: String,
        completedShelves: Set<String>
    ): String {
        val counted = entries.filter { it.isCounted || it.isUnexpected }
        if (counted.isEmpty() && completedShelves.isEmpty() && activeShelf == "all") {
            return ""
        }
        val payload = AuditDraftPayload(
            activeShelf = activeShelf,
            completedShelves = completedShelves.sorted(),
            countedEntries = counted.map {
                AuditDraftEntryJson(
                    key = it.key,
                    sku = it.sku,
                    name = it.name,
                    category = it.category,
                    boxNum = it.boxNum,
                    boxTotal = it.boxTotal,
                    shelf = it.shelf,
                    warehouse = it.warehouse,
                    countedQty = max(0, it.countedQty),
                    isUnexpected = it.isUnexpected
                )
            }
        )
        return gson.toJson(payload)
    }

    fun decodeDraftJson(json: String): AuditDraftPayload? {
        if (json.isBlank()) return null
        return runCatching {
            gson.fromJson(json, AuditDraftPayload::class.java)
        }.getOrNull()
    }

    fun mergeEntriesWithInventory(
        items: List<InventoryItem>,
        existingEntries: List<AuditEntry>,
        draftJson: String?
    ): Pair<List<AuditEntry>, AuditDraftMeta> {
        val useDraft = existingEntries.isEmpty() && !draftJson.isNullOrBlank()
        val parsedDraft = if (useDraft) decodeDraftJson(draftJson!!) else null

        val preservedCountsByKey = mutableMapOf<String, Pair<Int, Boolean>>() // key -> (qty, isUnexpected)
        val extraUnexpected = mutableListOf<AuditEntry>()

        if (parsedDraft != null) {
            for (d in parsedDraft.countedEntries) {
                if (d.key.isBlank()) continue
                preservedCountsByKey[d.key] = max(0, d.countedQty) to d.isUnexpected
                if (d.isUnexpected) {
                    val art = items.firstOrNull { it.sku == d.sku }
                    extraUnexpected.add(
                        AuditEntry(
                            key = d.key,
                            sku = d.sku,
                            name = art?.name ?: d.name.ifBlank { "Artikel ${d.sku}" },
                            category = art?.category ?: d.category,
                            boxNum = max(1, d.boxNum),
                            boxTotal = max(1, art?.boxTotal ?: d.boxTotal),
                            shelf = d.shelf,
                            warehouse = d.warehouse.ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(d.shelf) },
                            bookQty = 0,
                            countedQty = max(0, d.countedQty),
                            isCounted = true,
                            isUnexpected = true
                        )
                    )
                }
            }
        } else {
            for (e in existingEntries) {
                if (e.isCounted) {
                    preservedCountsByKey[e.key] = max(0, e.countedQty) to e.isUnexpected
                    if (e.isUnexpected) {
                        val art = items.firstOrNull { it.sku == e.sku }
                        extraUnexpected.add(
                            e.copy(
                                name = art?.name ?: e.name,
                                category = art?.category ?: e.category,
                                boxTotal = max(1, art?.boxTotal ?: e.boxTotal),
                                bookQty = 0
                            )
                        )
                    }
                }
            }
        }

        val merged = mutableListOf<AuditEntry>()
        val seenKeys = hashSetOf<String>()

        for (item in items) {
            for (b in item.breakdown) {
                for (loc in b.locations) {
                    if (loc.boxId != null) continue
                    val shelfName = loc.name.ifBlank { "Brez lokacije" }
                    val key = WarehouseBusinessLogic.buildStockId(item.sku, b.boxNum, shelfName)
                    seenKeys.add(key)
                    val prev = preservedCountsByKey[key]
                    merged.add(
                        AuditEntry(
                            key = key,
                            sku = item.sku,
                            name = item.name,
                            category = item.category,
                            boxNum = b.boxNum,
                            boxTotal = item.boxTotal,
                            shelf = shelfName,
                            warehouse = loc.warehouse,
                            bookQty = loc.count,
                            countedQty = prev?.first ?: 0,
                            isCounted = prev != null,
                            isUnexpected = false
                        )
                    )
                }
            }
        }

        for (u in extraUnexpected) {
            if (seenKeys.add(u.key)) {
                merged.add(u)
            }
        }

        val sorted = merged.sortedWith(compareBy<AuditEntry>({ it.shelf.lowercase() }, { it.sku }, { it.boxNum }))
        val meta = if (parsedDraft != null) {
            AuditDraftMeta(
                activeShelf = parsedDraft.activeShelf.ifBlank { "all" },
                completedShelves = parsedDraft.completedShelves.toSet()
            )
        } else {
            AuditDraftMeta()
        }
        return sorted to meta
    }

    fun processScan(
        entries: List<AuditEntry>,
        items: List<InventoryItem>,
        resolvedSku: String,
        explicitBoxNum: Int?,
        lockedShelf: String,
        delta: Int = 1
    ): AuditScanOutcome {
        val cleanSku = resolvedSku.trim()
        val item = items.firstOrNull { it.sku == cleanSku }
            ?: return AuditScanOutcome.UnknownItem(cleanSku)

        val isAllShelves = lockedShelf.isBlank() || lockedShelf.equals("all", ignoreCase = true)

        val resolvedBox = if (explicitBoxNum != null) {
            explicitBoxNum.coerceIn(1, max(1, item.boxTotal))
        } else if (item.boxTotal > 1) {
            val candidates = entries.filter {
                it.sku == item.sku && (isAllShelves || it.shelf.equals(lockedShelf, ignoreCase = true))
            }
            val distinctBoxes = candidates.map { it.boxNum }.distinct()
            if (distinctBoxes.size == 1 && !isAllShelves) {
                distinctBoxes.first()
            } else {
                return AuditScanOutcome.NeedsBoxChoice(AuditBoxChoicePrompt(item = item, lockedShelf = lockedShelf))
            }
        } else {
            1
        }

        val matchIdx = entries.indexOfFirst {
            it.sku == item.sku &&
                it.boxNum == resolvedBox &&
                (isAllShelves || it.shelf.equals(lockedShelf, ignoreCase = true))
        }

        if (matchIdx >= 0) {
            val cur = entries[matchIdx]
            val prevCounted = cur.isCounted
            val prevQty = cur.countedQty
            val nextQty = max(0, (if (cur.isCounted) cur.countedQty else 0) + delta)
            val updated = cur.copy(countedQty = nextQty, isCounted = true)
            val updatedList = entries.toMutableList().apply { this[matchIdx] = updated }
            val isSurplus = updated.countedQty > updated.bookQty
            val boxTag = if (updated.boxTotal > 1) " Šk.${updated.boxNum}/${updated.boxTotal}" else ""
            val undo = AuditScanAction(
                entryKey = updated.key,
                previousQty = prevQty,
                wasCounted = prevCounted,
                wasAddedUnexpected = false,
                summaryText = if (isSurplus) {
                    "⚠ Višek: ${updated.name}$boxTag ($nextQty / ${updated.bookQty} kos)"
                } else {
                    "✓ ${updated.name}$boxTag · $nextQty / ${updated.bookQty} kos"
                },
                isWarning = isSurplus
            )
            return AuditScanOutcome.Counted(
                entries = updatedList,
                entry = updated,
                undoAction = undo,
                isSurplus = isSurplus
            )
        }

        if (isAllShelves) {
            return AuditScanOutcome.UnknownItem(cleanSku)
        }

        val boxBreakdown = item.breakdown.firstOrNull { it.boxNum == resolvedBox }
        val otherLocations = boxBreakdown?.locations
            .orEmpty()
            .filter { it.boxId == null && it.count > 0 && !it.name.equals(lockedShelf, ignoreCase = true) }
            .map { it.name to it.count }

        val lockedWh = entries.firstOrNull { it.shelf.equals(lockedShelf, ignoreCase = true) }?.warehouse
            ?: item.primaryWarehouse.takeIf { it.isNotBlank() }
            ?: WarehouseBusinessLogic.inferWarehouseFromShelf(lockedShelf)

        return AuditScanOutcome.WrongShelf(
            AuditWrongShelfPrompt(
                sku = item.sku,
                itemName = item.name,
                boxNum = resolvedBox,
                boxTotal = max(1, item.boxTotal),
                lockedShelf = lockedShelf,
                lockedWarehouse = lockedWh,
                otherLocations = otherLocations
            )
        )
    }

    fun addUnexpectedSurplus(
        entries: List<AuditEntry>,
        prompt: AuditWrongShelfPrompt,
        qty: Int = 1
    ): Pair<List<AuditEntry>, AuditScanAction> {
        val addQty = max(1, qty)
        val key = WarehouseBusinessLogic.buildStockId(prompt.sku, prompt.boxNum, prompt.lockedShelf)
        val existingIdx = entries.indexOfFirst { it.key == key }
        val boxTag = if (prompt.boxTotal > 1) " Šk.${prompt.boxNum}/${prompt.boxTotal}" else ""

        if (existingIdx >= 0) {
            val cur = entries[existingIdx]
            val prevQty = cur.countedQty
            val wasCounted = cur.isCounted
            val nextQty = (if (cur.isCounted) cur.countedQty else 0) + addQty
            val updated = cur.copy(countedQty = nextQty, isCounted = true)
            val list = entries.toMutableList().apply { this[existingIdx] = updated }
            val action = AuditScanAction(
                entryKey = key,
                previousQty = prevQty,
                wasCounted = wasCounted,
                wasAddedUnexpected = false,
                summaryText = "⚠ Višek na ${prompt.lockedShelf}: ${prompt.itemName}$boxTag ($nextQty kos)",
                isWarning = true
            )
            return list to action
        }

        val newEntry = AuditEntry(
            key = key,
            sku = prompt.sku,
            name = prompt.itemName,
            category = "",
            boxNum = prompt.boxNum,
            boxTotal = prompt.boxTotal,
            shelf = prompt.lockedShelf,
            warehouse = prompt.lockedWarehouse,
            bookQty = 0,
            countedQty = addQty,
            isCounted = true,
            isUnexpected = true
        )
        val list = (entries + newEntry)
            .sortedWith(compareBy<AuditEntry>({ it.shelf.lowercase() }, { it.sku }, { it.boxNum }))
        val action = AuditScanAction(
            entryKey = key,
            previousQty = 0,
            wasCounted = false,
            wasAddedUnexpected = true,
            summaryText = "⚠ Dodan višek na ${prompt.lockedShelf}: ${prompt.itemName}$boxTag ($addQty kos)",
            isWarning = true
        )
        return list to action
    }

    fun undoLastScan(entries: List<AuditEntry>, action: AuditScanAction): List<AuditEntry> {
        return if (action.wasAddedUnexpected) {
            entries.filterNot { it.key == action.entryKey }
        } else {
            entries.map {
                if (it.key == action.entryKey) {
                    it.copy(countedQty = action.previousQty, isCounted = action.wasCounted)
                } else {
                    it
                }
            }
        }
    }

    fun resolveUncountedOnShelf(
        entries: List<AuditEntry>,
        shelf: String,
        markAsZero: Boolean
    ): List<AuditEntry> {
        return entries.map { entry ->
            if (!entry.isCounted && entry.shelf.equals(shelf, ignoreCase = true)) {
                entry.copy(
                    countedQty = if (markAsZero) 0 else entry.bookQty,
                    isCounted = true
                )
            } else {
                entry
            }
        }
    }

    fun computeShelfSummaries(
        entries: List<AuditEntry>,
        completedShelves: Set<String>
    ): List<ShelfAuditSummary> {
        val completedLower = completedShelves.map { it.lowercase() }.toSet()
        return entries.groupBy { it.shelf }
            .entries
            .sortedBy { it.key.lowercase() }
            .map { (shelf, list) ->
                val counted = list.count { it.isCounted }
                val diffs = list.count { it.isCounted && it.diff != 0 }
                ShelfAuditSummary(
                    shelf = shelf,
                    warehouse = list.firstOrNull()?.warehouse ?: "zgornje",
                    totalPositions = list.size,
                    countedPositions = counted,
                    diffPositions = diffs,
                    isCompleted = shelf.lowercase() in completedLower
                )
            }
    }

    fun computeDiffSummary(entries: List<AuditEntry>): AuditDiffSummary {
        val changed = entries.filter { it.isCounted && it.diff != 0 }
        val surplus = changed.filter { it.diff > 0 }.sumOf { it.diff }
        val shortage = changed.filter { it.diff < 0 }.sumOf { abs(it.diff) }
        val largeDiff = changed.any { abs(it.diff) >= 5 }
        val uncounted = entries.count { !it.isCounted }
        return AuditDiffSummary(
            changedEntries = changed,
            totalSurplus = surplus,
            totalShortage = shortage,
            hasLargeDiff = largeDiff,
            uncountedCount = uncounted
        )
    }
}
