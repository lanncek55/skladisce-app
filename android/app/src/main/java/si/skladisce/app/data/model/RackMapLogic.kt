package si.skladisce.app.data.model

import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.export.ShelfQrLayoutConfig
import si.skladisce.app.export.ShelfQrLayoutHelper
import kotlin.math.max

enum class ShelfCellStatus {
    EMPTY,
    OK,
    ATTENTION
}

data class ShelfOccupancyEntry(
    val sku: String,
    val itemName: String,
    val boxNum: Int,
    val boxTotal: Int,
    val count: Int,
    val warehouse: String,
    val isLowStock: Boolean,
    val hasIncomplete: Boolean
)

data class ShelfCellData(
    val code: String,
    val letter: Char?,
    val rack: Int?,
    val shelf: Int?,
    val entries: List<ShelfOccupancyEntry>,
    val totalBoxes: Int,
    val status: ShelfCellStatus,
    val matchesSearch: Boolean
)

data class RackColumnData(
    val letter: Char,
    val rack: Int,
    val rackKey: String,
    val shelvesTopDown: List<ShelfCellData>,
    val occupiedCount: Int,
    val totalBoxes: Int
)

data class RackRowSummary(
    val letter: Char,
    val racks: List<RackColumnData>,
    val totalShelves: Int,
    val occupiedShelves: Int,
    val totalBoxes: Int,
    val attentionCount: Int,
    val matchedCount: Int
)

data class RackMapSnapshot(
    val rows: List<RackRowSummary>,
    val otherLocations: List<ShelfCellData>,
    val totalGridShelves: Int,
    val occupiedGridShelves: Int,
    val totalMappedBoxes: Int,
    val attentionShelvesCount: Int,
    val matchedShelvesCount: Int
)

object RackMapLogic {

    fun buildSnapshot(
        items: List<InventoryItem>,
        barcodes: List<ArticleBarcodeEntity>,
        layout: ShelfQrLayoutConfig,
        searchQuery: String = ""
    ): RackMapSnapshot {
        val cleanLayout = ShelfQrLayoutHelper.sanitize(layout)
        val q = searchQuery.trim().lowercase()
        val barcodesBySku = barcodes.groupBy { it.sku }

        val gridStock = mutableMapOf<String, MutableList<ShelfOccupancyEntry>>()
        val maxObservedByRack = mutableMapOf<String, Int>()
        val otherStock = mutableMapOf<String, MutableList<ShelfOccupancyEntry>>()

        for (item in items) {
            for (b in item.breakdown) {
                for (loc in b.locations) {
                    if (loc.boxId != null || loc.count <= 0) continue
                    val entry = ShelfOccupancyEntry(
                        sku = item.sku,
                        itemName = item.name,
                        boxNum = b.boxNum,
                        boxTotal = item.boxTotal,
                        count = loc.count,
                        warehouse = loc.warehouse,
                        isLowStock = item.isLowStock,
                        hasIncomplete = item.hasIncomplete
                    )
                    val parsed = ShelfQrLayoutHelper.parseShelfCode(loc.name)
                    if (parsed != null) {
                        gridStock.getOrPut(parsed.code) { mutableListOf() }.add(entry)
                        val prevMax = maxObservedByRack[parsed.rackKey] ?: 0
                        maxObservedByRack[parsed.rackKey] = max(prevMax, parsed.shelf + 1)
                    } else {
                        val otherName = loc.name.ifBlank { "Brez lokacije" }
                        otherStock.getOrPut(otherName) { mutableListOf() }.add(entry)
                    }
                }
            }
        }

        fun cellMatches(code: String, entries: List<ShelfOccupancyEntry>): Boolean {
            if (q.isEmpty()) return false
            if (code.lowercase().contains(q)) return true
            return entries.any { e ->
                e.sku.lowercase().contains(q) ||
                    e.itemName.lowercase().contains(q) ||
                    barcodesBySku[e.sku].orEmpty().any { bc -> bc.barcode.lowercase().contains(q) }
            }
        }

        fun cellStatus(entries: List<ShelfOccupancyEntry>, totalBoxes: Int): ShelfCellStatus {
            if (totalBoxes <= 0) return ShelfCellStatus.EMPTY
            return if (entries.any { it.isLowStock || it.hasIncomplete }) {
                ShelfCellStatus.ATTENTION
            } else {
                ShelfCellStatus.OK
            }
        }

        val allRackKeys = linkedSetOf<String>()
        allRackKeys.addAll(cleanLayout.rackShelfCounts.keys)
        allRackKeys.addAll(maxObservedByRack.keys)

        val racksByLetter = mutableMapOf<Char, MutableList<RackColumnData>>()
        var totalGridShelves = 0
        var occupiedGridShelves = 0
        var totalMappedBoxes = 0
        var attentionShelves = 0
        var matchedShelves = 0

        for (ch in ShelfQrLayoutHelper.LETTERS) {
            for (rackNum in ShelfQrLayoutHelper.RACKS) {
                val rk = "$ch/$rackNum"
                if (rk !in allRackKeys) continue
                val shelfCount = max(
                    cleanLayout.rackShelfCounts[rk] ?: 0,
                    maxObservedByRack[rk] ?: 0
                ).coerceIn(0, ShelfQrLayoutHelper.MAX_SHELVES)
                if (shelfCount <= 0) continue

                val cellsTopDown = mutableListOf<ShelfCellData>()
                var rackOccupied = 0
                var rackBoxes = 0

                for (shelfNum in (shelfCount - 1) downTo 0) {
                    val code = "$ch/$rackNum/$shelfNum"
                    val list = gridStock[code].orEmpty()
                        .sortedWith(compareBy({ it.itemName.lowercase() }, { it.sku }, { it.boxNum }))
                    val boxSum = list.sumOf { it.count }
                    val st = cellStatus(list, boxSum)
                    val matched = cellMatches(code, list)

                    totalGridShelves++
                    if (boxSum > 0) {
                        occupiedGridShelves++
                        rackOccupied++
                    }
                    totalMappedBoxes += boxSum
                    rackBoxes += boxSum
                    if (st == ShelfCellStatus.ATTENTION) attentionShelves++
                    if (matched) matchedShelves++

                    cellsTopDown.add(
                        ShelfCellData(
                            code = code,
                            letter = ch,
                            rack = rackNum,
                            shelf = shelfNum,
                            entries = list,
                            totalBoxes = boxSum,
                            status = st,
                            matchesSearch = matched
                        )
                    )
                }

                racksByLetter.getOrPut(ch) { mutableListOf() }.add(
                    RackColumnData(
                        letter = ch,
                        rack = rackNum,
                        rackKey = rk,
                        shelvesTopDown = cellsTopDown,
                        occupiedCount = rackOccupied,
                        totalBoxes = rackBoxes
                    )
                )
            }
        }

        val rows = racksByLetter.entries
            .sortedBy { it.key }
            .map { (letter, cols) ->
                val allRowCells = cols.flatMap { it.shelvesTopDown }
                RackRowSummary(
                    letter = letter,
                    racks = cols.sortedBy { it.rack },
                    totalShelves = allRowCells.size,
                    occupiedShelves = allRowCells.count { it.totalBoxes > 0 },
                    totalBoxes = allRowCells.sumOf { it.totalBoxes },
                    attentionCount = allRowCells.count { it.status == ShelfCellStatus.ATTENTION },
                    matchedCount = allRowCells.count { it.matchesSearch }
                )
            }

        val otherLocations = otherStock.entries
            .sortedBy { it.key.lowercase() }
            .map { (name, list) ->
                val sortedList = list.sortedWith(compareBy({ it.itemName.lowercase() }, { it.sku }, { it.boxNum }))
                val sum = sortedList.sumOf { it.count }
                val st = cellStatus(sortedList, sum)
                val matched = cellMatches(name, sortedList)
                if (matched) matchedShelves++
                totalMappedBoxes += sum
                ShelfCellData(
                    code = name,
                    letter = null,
                    rack = null,
                    shelf = null,
                    entries = sortedList,
                    totalBoxes = sum,
                    status = st,
                    matchesSearch = matched
                )
            }

        return RackMapSnapshot(
            rows = rows,
            otherLocations = otherLocations,
            totalGridShelves = totalGridShelves,
            occupiedGridShelves = occupiedGridShelves,
            totalMappedBoxes = totalMappedBoxes,
            attentionShelvesCount = attentionShelves,
            matchedShelvesCount = matchedShelves
        )
    }
}
