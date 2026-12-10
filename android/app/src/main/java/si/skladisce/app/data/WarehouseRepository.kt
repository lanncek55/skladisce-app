package si.skladisce.app.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.data.db.ArticleEntity
import si.skladisce.app.data.db.MixedBoxEntity
import si.skladisce.app.data.db.MovementLogEntity
import si.skladisce.app.data.db.ReceivingSessionEntity
import si.skladisce.app.data.db.ReplenishmentEntity
import si.skladisce.app.data.db.StockLocationEntity
import si.skladisce.app.data.db.TombstoneEntity
import si.skladisce.app.data.db.WarehouseDao
import si.skladisce.app.data.db.WarehouseEntity
import si.skladisce.app.data.model.AuditEntry
import si.skladisce.app.data.model.BoxStockSummary
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.data.model.MixedBoxItem
import si.skladisce.app.data.model.MixedBoxWithItems
import si.skladisce.app.data.model.ReceivingEntry
import si.skladisce.app.data.model.ReceivingSessionModel
import si.skladisce.app.data.model.ShelfLocEntry
import si.skladisce.app.data.model.SyncMergeResult
import si.skladisce.app.data.model.WarehouseBusinessLogic
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class WarehouseRepository(
    private val dao: WarehouseDao,
    val prefs: SyncPrefs
) {
    private val gson: Gson = GsonBuilder().create()
    private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().create()

    private val _syncHeader = MutableStateFlow(prefs.getSyncHeaderInfo())
    val syncHeader: StateFlow<SyncHeaderInfo> = _syncHeader.asStateFlow()

    var onDatabaseMutated: ((SyncHeaderInfo) -> Unit)? = null
    var onExternalMergeForCloud: (() -> Unit)? = null

    private fun isDefaultWarehouseId(id: String): Boolean =
        id.trim() in setOf("trgovina", "zgornje", "spodnje")

    private suspend fun recordTombstone(
        entityType: String,
        entityId: String,
        deletedAt: String = WarehouseBusinessLogic.isoNow(),
        deletedBy: String = prefs.getDeviceId()
    ) {
        val type = entityType.trim()
        val id = entityId.trim()
        if (type.isEmpty() || id.isEmpty()) return
        if (type == "warehouse" && isDefaultWarehouseId(id)) return
        val existing = dao.getTombstone(type, id)
        if (existing == null || parseIsoMillis(deletedAt) >= parseIsoMillis(existing.deletedAt)) {
            dao.upsertTombstone(
                TombstoneEntity(
                    entityType = type.take(32),
                    entityId = id.take(190),
                    deletedAt = deletedAt.take(40),
                    deletedBy = deletedBy.take(64)
                )
            )
        }
    }

    private suspend fun clearTombstone(entityType: String, entityId: String) {
        val type = entityType.trim()
        val id = entityId.trim()
        if (type.isEmpty() || id.isEmpty()) return
        dao.deleteTombstone(type, id)
    }

    val inventoryItems: Flow<List<InventoryItem>> =
        combine(dao.observeArticles(), dao.observeAllStocks()) { articles, stocks ->
            val bySku = stocks.groupBy { it.sku.trim() }
            articles.map { art ->
                WarehouseBusinessLogic.buildInventoryItem(art, bySku[art.sku.trim()].orEmpty())
            }
        }

    val warehouses: Flow<List<WarehouseEntity>> = dao.observeWarehouses().map { list ->
        list.ifEmpty { DemoCatalogSeeder.defaultWarehouses() }
    }

    val mixedBoxes: Flow<List<MixedBoxWithItems>> = dao.observeMixedBoxes().map { entities ->
        entities.map { entity -> toMixedBoxModel(entity) }
    }

    val replenishments: Flow<List<ReplenishmentEntity>> = dao.observeReplenishments()

    val logs: Flow<List<MovementLogEntity>> = dao.observeLogs()

    val activeReceivingSession: Flow<ReceivingSessionModel?> =
        dao.observeActiveReceivingSession().map { it?.let(::toReceivingModel) }

    val archivedReceivingSessions: Flow<List<ReceivingSessionModel>> =
        dao.observeArchivedReceivingSessions().map { list -> list.map(::toReceivingModel) }

    val barcodes: Flow<List<ArticleBarcodeEntity>> = dao.observeAllBarcodes()

    suspend fun findBarcode(barcode: String): ArticleBarcodeEntity? {
        val clean = barcode.trim()
        if (clean.isEmpty()) return null
        return dao.getBarcode(clean)
    }

    suspend fun pairBarcode(barcode: String, sku: String, boxNum: Int = 1, label: String = "") {
        val cleanCode = barcode.trim()
        val cleanSku = sku.trim()
        require(cleanCode.isNotEmpty()) { "Vnesi ali poskeniraj črtno kodo." }
        require(cleanSku.isNotEmpty()) { "Izberi artikel za povezavo." }

        val now = WarehouseBusinessLogic.isoNow()
        dao.runInTransaction {
            val art = dao.getArticle(cleanSku)
                ?: throw IllegalArgumentException("Artikel $cleanSku ne obstaja v bazi.")
            clearTombstone("barcode", cleanCode)
            dao.upsertBarcode(
                ArticleBarcodeEntity(
                    barcode = cleanCode,
                    sku = cleanSku,
                    boxNum = max(1, min(art.boxTotal, boxNum)),
                    label = label.trim(),
                    createdAt = now
                )
            )
        }
        notifyMutated()
    }

    suspend fun unpairBarcode(barcode: String) {
        val clean = barcode.trim()
        if (clean.isEmpty()) return
        dao.runInTransaction {
            val ex = dao.getBarcode(clean)
            val delMs = max(parseIsoMillis(WarehouseBusinessLogic.isoNow()), ex?.let { parseIsoMillis(it.createdAt) + 1L } ?: 0L)
            val delAt = WarehouseBusinessLogic.formatIsoMillis(delMs)
            dao.deleteBarcode(clean)
            recordTombstone("barcode", clean, delAt)
        }
        notifyMutated()
    }

    suspend fun initializeAppDatabase() {
        DemoCatalogSeeder.ensureDefaultWarehouses(dao)
        if (!prefs.isInitialSeedDone) {
            prefs.isInitialSeedDone = true
        }
    }

    suspend fun getItemBySku(sku: String): InventoryItem? {
        val cleanSku = sku.trim()
        if (cleanSku.isEmpty()) return null
        val art = dao.getArticle(cleanSku) ?: return null
        val stocks = dao.getStocksForSku(cleanSku)
        return WarehouseBusinessLogic.buildInventoryItem(art, stocks)
    }

    suspend fun getAllItemsSnapshot(): List<InventoryItem> {
        val articles = dao.getAllArticles()
        val stocksBySku = dao.getAllStocks().groupBy { it.sku.trim() }
        return articles.map { WarehouseBusinessLogic.buildInventoryItem(it, stocksBySku[it.sku.trim()].orEmpty()) }
    }

    suspend fun addOrMergeItem(
        sku: String,
        name: String,
        category: String,
        boxTotal: Int,
        minQuantity: Int,
        shelfCapacity: Int,
        shelfLocation: String,
        categoryType: String,
        primaryWarehouse: String,
        unit: String,
        notes: String,
        boxes: Map<Int, List<ShelfLocEntry>>
    ): Boolean {
        val cleanSku = sku.trim()
        require(cleanSku.isNotEmpty()) { "Šifra artikla (SKU) je obvezna." }
        val now = WarehouseBusinessLogic.isoNow()
        var wasMerged = false
        var addedQty = 0

        dao.runInTransaction {
            val existing = dao.getArticle(cleanSku)
            wasMerged = existing != null
            val effectiveBoxTotal = max(max(1, boxTotal), existing?.boxTotal ?: 1)
            val resolvedName = name.trim().ifEmpty { existing?.name ?: "Artikel $cleanSku" }

            clearTombstone("article", cleanSku)
            val artRecord = ArticleEntity(
                sku = cleanSku,
                name = resolvedName,
                category = category.trim().ifEmpty { "Splošno" },
                boxTotal = effectiveBoxTotal,
                minQuantity = max(0, minQuantity),
                shelfCapacity = max(0, shelfCapacity),
                shelfLocation = shelfLocation.trim(),
                categoryType = categoryType.ifBlank { existing?.categoryType ?: "furniture" },
                primaryWarehouse = primaryWarehouse.ifBlank { existing?.primaryWarehouse ?: "" },
                unit = unit.trim().ifEmpty { if (effectiveBoxTotal > 1) "garnitura" else "kos" },
                notes = notes.trim(),
                lastUpdated = now
            )
            dao.upsertArticle(artRecord)

            val mergedShelfLogs = mutableListOf<Pair<StockLocationEntity, Int>>()
            for (b in 1..effectiveBoxTotal) {
                val locList = boxes[b].orEmpty().ifEmpty {
                    listOf(ShelfLocEntry("Brez lokacije", 0, isPrimary = true, warehouse = primaryWarehouse.ifBlank { "spodnje" }))
                }
                for ((idx, loc) in locList.withIndex()) {
                    val shelfName = loc.name.trim().ifEmpty { "Brez lokacije" }
                    val wh = loc.warehouse.ifBlank {
                        primaryWarehouse.ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(shelfName) }
                    }
                    val stockId = WarehouseBusinessLogic.buildStockId(cleanSku, b, shelfName, loc.boxId)
                    clearTombstone("stock_location", stockId)
                    val prev = dao.getStockById(stockId)
                    val addDelta = max(0, loc.count)
                    val newCount = max(0, (prev?.count ?: 0) + addDelta)
                    if (b == 1) addedQty += addDelta
                    val rowTs = WarehouseBusinessLogic.isoNow()
                    val savedStock = StockLocationEntity(
                        id = stockId,
                        sku = cleanSku,
                        boxNum = b,
                        shelf = shelfName,
                        warehouse = wh,
                        boxId = loc.boxId,
                        count = newCount,
                        isPrimary = loc.isPrimary || idx == 0,
                        lastUpdated = rowTs
                    )
                    dao.upsertStock(savedStock)
                    if (wasMerged && addDelta > 0 && loc.boxId == null) {
                        mergedShelfLogs.add(savedStock to addDelta)
                    }
                }
            }

            val finalStocks = dao.getStocksForSku(cleanSku)
            val resultingItem = WarehouseBusinessLogic.buildInventoryItem(artRecord, finalStocks)

            if (wasMerged && mergedShelfLogs.isNotEmpty()) {
                for ((st, deltaAmt) in mergedShelfLogs) {
                    dao.insertLog(
                        MovementLogEntity(
                            sku = cleanSku,
                            itemName = resolvedName,
                            boxNum = st.boxNum,
                            shelf = st.shelf,
                            changeType = "in",
                            changeAmount = deltaAmt,
                            resultingQty = st.count,
                            note = "Združitev zaloge ob ponovnem vnosu (Šk.${st.boxNum})",
                            deviceId = prefs.getDeviceId(),
                            timestamp = st.lastUpdated
                        )
                    )
                }
            } else {
                dao.insertLog(
                    MovementLogEntity(
                        sku = cleanSku,
                        itemName = resolvedName,
                        boxNum = 1,
                        shelf = resultingItem.primaryShelf,
                        changeType = if (wasMerged) "in" else "create",
                        changeAmount = addedQty,
                        resultingQty = resultingItem.completeSets,
                        note = if (wasMerged) "Združitev zaloge ob ponovnem vnosu" else "Začetni vnos ($effectiveBoxTotal škatel)",
                        deviceId = prefs.getDeviceId(),
                        timestamp = now
                    )
                )
            }
        }

        notifyMutated()
        return wasMerged
    }

    suspend fun updateItem(
        sku: String,
        name: String,
        category: String,
        boxTotal: Int,
        minQuantity: Int,
        shelfCapacity: Int,
        shelfLocation: String,
        categoryType: String,
        primaryWarehouse: String,
        unit: String,
        notes: String,
        boxes: Map<Int, List<ShelfLocEntry>>
    ) {
        val cleanSku = sku.trim()
        require(cleanSku.isNotEmpty()) { "Šifra artikla (SKU) je obvezna." }
        val effectiveBoxTotal = max(1, boxTotal)
        val now = WarehouseBusinessLogic.isoNow()

        dao.runInTransaction {
            clearTombstone("article", cleanSku)
            val artName = name.trim().ifEmpty { "Artikel $cleanSku" }
            val artRecord = ArticleEntity(
                sku = cleanSku,
                name = artName,
                category = category.trim().ifEmpty { "Splošno" },
                boxTotal = effectiveBoxTotal,
                minQuantity = max(0, minQuantity),
                shelfCapacity = max(0, shelfCapacity),
                shelfLocation = shelfLocation.trim(),
                categoryType = categoryType.ifBlank { "furniture" },
                primaryWarehouse = primaryWarehouse,
                unit = unit.trim().ifEmpty { if (effectiveBoxTotal > 1) "garnitura" else "kos" },
                notes = notes.trim(),
                lastUpdated = now
            )
            dao.upsertArticle(artRecord)

            // Ohranimo vrstice iz mešanih škatel; odstranjene navadne police dobijo tombstone, da se ne povrnejo s strežnika
            val existingById = dao.getStocksForSku(cleanSku)
                .filter { it.boxId == null }
                .associateBy { it.id }
            val keptIds = mutableSetOf<String>()

            for (b in 1..effectiveBoxTotal) {
                val locList = boxes[b].orEmpty().ifEmpty {
                    listOf(ShelfLocEntry("Brez lokacije", 0, isPrimary = true, warehouse = primaryWarehouse.ifBlank { "spodnje" }))
                }
                locList.filter { it.boxId == null }.forEachIndexed { idx, loc ->
                    val shelfName = loc.name.trim().ifEmpty { "Brez lokacije" }
                    val wh = loc.warehouse.ifBlank {
                        primaryWarehouse.ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(shelfName) }
                    }
                    val stockId = WarehouseBusinessLogic.buildStockId(cleanSku, b, shelfName, null)
                    keptIds.add(stockId)
                    clearTombstone("stock_location", stockId)

                    val prev = existingById[stockId]
                    val newCount = max(0, loc.count)
                    val newPrimary = loc.isPrimary || idx == 0
                    val changed = prev == null || prev.count != newCount || prev.warehouse != wh || prev.isPrimary != newPrimary
                    val rowTs = if (changed) WarehouseBusinessLogic.isoNow() else prev!!.lastUpdated

                    dao.upsertStock(
                        StockLocationEntity(
                            id = stockId,
                            sku = cleanSku,
                            boxNum = b,
                            shelf = shelfName,
                            warehouse = wh,
                            boxId = null,
                            count = newCount,
                            isPrimary = newPrimary,
                            lastUpdated = rowTs
                        )
                    )

                    if (prev == null || prev.count != newCount) {
                        val diff = newCount - (prev?.count ?: 0)
                        dao.insertLog(
                            MovementLogEntity(
                                sku = cleanSku,
                                itemName = artName,
                                boxNum = b,
                                shelf = shelfName,
                                changeType = "adjust",
                                changeAmount = diff,
                                resultingQty = newCount,
                                note = "Ročno urejanje artikla (${prev?.count ?: 0} ➔ $newCount)",
                                deviceId = prefs.getDeviceId(),
                                timestamp = rowTs
                            )
                        )
                    }
                }
            }

            val delTsBase = parseIsoMillis(WarehouseBusinessLogic.isoNow())
            for ((oldId, oldLoc) in existingById) {
                if (!keptIds.contains(oldId)) {
                    val delTs = WarehouseBusinessLogic.formatIsoMillis(max(delTsBase, parseIsoMillis(oldLoc.lastUpdated) + 1L))
                    dao.deleteStockById(oldId)
                    recordTombstone("stock_location", oldId, delTs)
                    if (oldLoc.count > 0) {
                        dao.insertLog(
                            MovementLogEntity(
                                sku = cleanSku,
                                itemName = artName,
                                boxNum = oldLoc.boxNum,
                                shelf = oldLoc.shelf,
                                changeType = "adjust",
                                changeAmount = -oldLoc.count,
                                resultingQty = 0,
                                note = "Odstranjena polica ob urejanju artikla (${oldLoc.shelf})",
                                deviceId = prefs.getDeviceId(),
                                timestamp = delTs
                            )
                        )
                    }
                }
            }
        }
        notifyMutated()
    }

    suspend fun deleteItem(sku: String) {
        val cleanSku = sku.trim()
        dao.runInTransaction {
            val art = dao.getArticle(cleanSku)
            val stocks = dao.getStocksForSku(cleanSku)
            val barcodes = dao.getBarcodesForSku(cleanSku)
            val reps = dao.getReplenishmentsForSku(cleanSku)

            var maxMs = max(parseIsoMillis(WarehouseBusinessLogic.isoNow()), art?.let { parseIsoMillis(it.lastUpdated) + 1L } ?: 0L)
            stocks.forEach { maxMs = max(maxMs, parseIsoMillis(it.lastUpdated) + 1L) }
            barcodes.forEach { maxMs = max(maxMs, parseIsoMillis(it.createdAt) + 1L) }
            reps.forEach { maxMs = max(maxMs, max(parseIsoMillis(it.createdAt), parseIsoMillis(it.completedAt.orEmpty())) + 1L) }
            val delAt = WarehouseBusinessLogic.formatIsoMillis(maxMs)

            recordTombstone("article", cleanSku, delAt)
            stocks.forEach { st -> recordTombstone("stock_location", st.id, delAt) }
            barcodes.forEach { bc -> recordTombstone("barcode", bc.barcode, delAt) }
            reps.forEach { rep ->
                val repUid = WarehouseBusinessLogic.canonicalRepSyncUid(rep.syncUid, cleanSku, rep.targetShelf, rep.createdAt)
                recordTombstone("replenishment", repUid, delAt)
            }

            if (art != null) {
                dao.insertLog(
                    MovementLogEntity(
                        sku = cleanSku,
                        itemName = art.name,
                        changeType = "delete",
                        changeAmount = 0,
                        resultingQty = 0,
                        note = "Izbris artikla iz zaloge",
                        deviceId = prefs.getDeviceId(),
                        timestamp = delAt
                    )
                )
                dao.deleteArticle(cleanSku)
            }
            dao.deleteStocksForSku(cleanSku)
            dao.deleteBarcodesForSku(cleanSku)
            dao.deleteReplenishmentsForSku(cleanSku)
        }
        notifyMutated()
    }

    /**
     * Spremeni zalogo posamezne škatle (in po potrebi avtomatsko ustvari nov artikel ob skeniranju!).
     * Če je aktivna seja prevzema tovora in je delta > 0, samodejno zabeleži prevzem in vrne obvestilo ob kompletiranju.
     */
    suspend fun adjustBoxStock(
        sku: String,
        delta: Int,
        boxNum: Int = 1,
        shelf: String? = null,
        warehouse: String? = null,
        note: String = "",
        type: String = if (delta >= 0) "in" else "out",
        fallbackName: String = "",
        boxTotalIfNew: Int = 1
    ): Pair<InventoryItem, String?> {
        val cleanSku = sku.trim()
        val bNum = max(1, boxNum)
        val now = WarehouseBusinessLogic.isoNow()
        var resultingItem: InventoryItem? = null
        var completionBannerMsg: String? = null
        var resolvedShelf = shelf?.trim().orEmpty()
        var resolvedWh = warehouse?.trim().orEmpty()

        dao.runInTransaction {
            var art = dao.getArticle(cleanSku)
            val preExistingStocks = dao.getStocksForSku(cleanSku)

            if (art == null) {
                require(delta > 0) { "Artikel s šifro $cleanSku ne obstaja." }
                val newTotal = max(boxTotalIfNew, bNum)
                val targetWh = resolvedWh.ifEmpty { "spodnje" }
                clearTombstone("article", cleanSku)
                art = ArticleEntity(
                    sku = cleanSku,
                    name = fallbackName.trim().ifEmpty { "Artikel $cleanSku" },
                    category = "Pohištvo",
                    boxTotal = newTotal,
                    primaryWarehouse = targetWh,
                    unit = if (newTotal > 1) "garnitura" else "kos",
                    lastUpdated = now
                )
                dao.upsertArticle(art!!)
            } else if (bNum > art!!.boxTotal) {
                clearTombstone("article", cleanSku)
                art = art!!.copy(boxTotal = bNum, lastUpdated = now)
                dao.upsertArticle(art!!)
            }

            val allStocks = dao.getStocksForSku(cleanSku).toMutableList()
            val boxStocks = allStocks.filter { it.boxNum == bNum }

            val targetStock: StockLocationEntity
            if (resolvedShelf.isNotEmpty()) {
                val existingAtShelf = boxStocks.firstOrNull {
                    it.shelf.equals(resolvedShelf, ignoreCase = true) && it.boxId == null
                }
                if (existingAtShelf != null) {
                    targetStock = existingAtShelf
                    if (resolvedWh.isEmpty()) resolvedWh = existingAtShelf.warehouse
                } else {
                    val wh = resolvedWh.ifEmpty { WarehouseBusinessLogic.inferWarehouseFromShelf(resolvedShelf) }
                    resolvedWh = wh
                    targetStock = StockLocationEntity(
                        id = WarehouseBusinessLogic.buildStockId(cleanSku, bNum, resolvedShelf),
                        sku = cleanSku,
                        boxNum = bNum,
                        shelf = resolvedShelf,
                        warehouse = wh,
                        count = 0,
                        isPrimary = boxStocks.isEmpty(),
                        lastUpdated = now
                    )
                    allStocks.add(targetStock)
                }
            } else {
                val existingPrimary = boxStocks.firstOrNull { it.isPrimary } ?: boxStocks.firstOrNull()
                if (existingPrimary != null) {
                    targetStock = existingPrimary
                    resolvedShelf = existingPrimary.shelf
                    if (resolvedWh.isEmpty()) resolvedWh = existingPrimary.warehouse
                } else {
                    resolvedShelf = "Regal Glavni"
                    val wh = resolvedWh.ifEmpty { "spodnje" }
                    resolvedWh = wh
                    targetStock = StockLocationEntity(
                        id = WarehouseBusinessLogic.buildStockId(cleanSku, bNum, resolvedShelf),
                        sku = cleanSku,
                        boxNum = bNum,
                        shelf = resolvedShelf,
                        warehouse = wh,
                        count = 0,
                        isPrimary = true,
                        lastUpdated = now
                    )
                    allStocks.add(targetStock)
                }
            }

            val boxTag = if (art!!.boxTotal > 1) " (Šk. $bNum/${art!!.boxTotal} @ $resolvedShelf)" else " (@ $resolvedShelf)"
            val baseNote = note.ifBlank { if (delta >= 0) "Prevzem škatle" else "Izdaja škatle" }

            if (delta >= 0) {
                clearTombstone("article", cleanSku)
                clearTombstone("stock_location", targetStock.id)
                val updated = targetStock.copy(
                    count = targetStock.count + delta,
                    warehouse = resolvedWh.ifEmpty { targetStock.warehouse },
                    lastUpdated = now
                )
                dao.upsertStock(updated)
                val idx = allStocks.indexOfFirst { it.id == targetStock.id }
                if (idx >= 0) allStocks[idx] = updated else allStocks.add(updated)

                val updatedItem = WarehouseBusinessLogic.buildInventoryItem(art!!, allStocks)
                resultingItem = updatedItem
                dao.insertLog(
                    MovementLogEntity(
                        sku = cleanSku,
                        itemName = art!!.name,
                        boxNum = bNum,
                        shelf = resolvedShelf,
                        changeType = type,
                        changeAmount = delta,
                        resultingQty = updatedItem.completeSets,
                        note = baseNote + boxTag,
                        deviceId = prefs.getDeviceId(),
                        timestamp = now
                    )
                )
            } else {
                var toRemove = -delta
                val updatedMainCount = max(0, targetStock.count - toRemove)
                val mainTaken = targetStock.count - updatedMainCount
                toRemove = max(0, toRemove - targetStock.count)
                val mainTs = WarehouseBusinessLogic.isoNow()
                val updatedMain = targetStock.copy(count = updatedMainCount, lastUpdated = mainTs)
                dao.upsertStock(updatedMain)
                val mainIdx = allStocks.indexOfFirst { it.id == targetStock.id }
                if (mainIdx >= 0) allStocks[mainIdx] = updatedMain

                val overflowPicks = mutableListOf<Triple<StockLocationEntity, Int, String>>()
                if (toRemove > 0) {
                    for (other in boxStocks) {
                        if (other.id != targetStock.id && other.count > 0 && toRemove > 0) {
                            val take = min(other.count, toRemove)
                            toRemove -= take
                            val pickTs = WarehouseBusinessLogic.isoNow()
                            val updOther = other.copy(count = other.count - take, lastUpdated = pickTs)
                            dao.upsertStock(updOther)
                            val oIdx = allStocks.indexOfFirst { it.id == other.id }
                            if (oIdx >= 0) allStocks[oIdx] = updOther
                            overflowPicks.add(Triple(updOther, take, pickTs))
                        }
                    }
                }

                val updatedItem = WarehouseBusinessLogic.buildInventoryItem(art!!, allStocks)
                resultingItem = updatedItem

                if (mainTaken > 0 || overflowPicks.isEmpty()) {
                    dao.insertLog(
                        MovementLogEntity(
                            sku = cleanSku,
                            itemName = art!!.name,
                            boxNum = bNum,
                            shelf = resolvedShelf,
                            changeType = type,
                            changeAmount = -mainTaken,
                            resultingQty = updatedMainCount,
                            note = baseNote + boxTag,
                            deviceId = prefs.getDeviceId(),
                            timestamp = mainTs
                        )
                    )
                }
                for ((updOther, take, pickTs) in overflowPicks) {
                    dao.insertLog(
                        MovementLogEntity(
                            sku = cleanSku,
                            itemName = art!!.name,
                            boxNum = bNum,
                            shelf = updOther.shelf,
                            changeType = type,
                            changeAmount = -take,
                            resultingQty = updOther.count,
                            note = "$baseNote (Šk. $bNum/${art!!.boxTotal} @ ${updOther.shelf})",
                            deviceId = prefs.getDeviceId(),
                            timestamp = pickTs
                        )
                    )
                }
            }

            // Če je aktivna seja prevzema pošiljke in gre za prevzem (+):
            if (delta > 0) {
                val activeSession = dao.getActiveReceivingSession()
                if (activeSession != null && activeSession.active) {
                    completionBannerMsg = recordReceivingEntryInTx(
                        sessionEntity = activeSession,
                        sku = cleanSku,
                        name = art!!.name,
                        boxNum = bNum,
                        boxTotal = art!!.boxTotal,
                        shelf = resolvedShelf,
                        warehouse = resolvedWh.ifEmpty { activeSession.warehouse.takeIf { it != "all" } ?: "spodnje" },
                        count = delta,
                        preExistingStocks = preExistingStocks,
                        now = now
                    )
                }
            }
        }

        if (resolvedShelf.isNotEmpty() && resolvedShelf != "Brez lokacije") {
            prefs.lastUsedShelf = resolvedShelf
        }
        notifyMutated()
        return resultingItem!! to completionBannerMsg
    }

    private suspend fun recordReceivingEntryInTx(
        sessionEntity: ReceivingSessionEntity,
        sku: String,
        name: String,
        boxNum: Int,
        boxTotal: Int,
        shelf: String,
        warehouse: String,
        count: Int,
        preExistingStocks: List<StockLocationEntity>,
        now: String
    ): String? {
        val initType = object : TypeToken<MutableMap<String, MutableMap<Int, Int>>>() {}.type
        val entriesType = object : TypeToken<MutableList<ReceivingEntry>>() {}.type

        val initMap: MutableMap<String, MutableMap<Int, Int>> =
            runCatching { gson.fromJson<MutableMap<String, MutableMap<Int, Int>>>(sessionEntity.initialStockJson, initType) }
                .getOrNull() ?: mutableMapOf()
        val entries: MutableList<ReceivingEntry> =
            runCatching { gson.fromJson<MutableList<ReceivingEntry>>(sessionEntity.entriesJson, entriesType) }
                .getOrNull() ?: mutableListOf()

        if (!initMap.containsKey(sku)) {
            val boxInit = mutableMapOf<Int, Int>()
            for (b in 1..boxTotal) {
                boxInit[b] = preExistingStocks.filter { it.boxNum == b }.sumOf { it.count }
            }
            initMap[sku] = boxInit
        }

        val prevCompleted = WarehouseBusinessLogic.calculateSkuCompletion(
            sku = sku,
            boxTotal = boxTotal,
            initialBoxCounts = initMap[sku].orEmpty(),
            entries = entries
        ).completedFromOld

        entries.add(
            ReceivingEntry(
                id = "entry_${System.currentTimeMillis()}_${Random.nextInt(1000)}",
                timestamp = now,
                sku = sku,
                name = name,
                boxNum = boxNum,
                boxTotal = boxTotal,
                shelf = shelf.ifBlank { "Glavni regal" },
                warehouse = warehouse,
                count = count
            )
        )

        val newCompleted = WarehouseBusinessLogic.calculateSkuCompletion(
            sku = sku,
            boxTotal = boxTotal,
            initialBoxCounts = initMap[sku].orEmpty(),
            entries = entries
        ).completedFromOld

        val totalBoxesCount = entries.sumOf { max(0, it.count) }
        val uniqueSkuCount = entries.map { it.sku.trim() }.filter { it.isNotEmpty() }.distinct().size
        dao.upsertReceivingSession(
            sessionEntity.copy(
                initialStockJson = gson.toJson(initMap),
                entriesJson = gson.toJson(entries),
                totalBoxes = totalBoxesCount,
                uniqueSkusCount = uniqueSkuCount
            )
        )

        return if (newCompleted > prevCompleted) {
            val diff = newCompleted - prevCompleted
            "Kompletirano: +$diff komplet artikla \"$name\" (dopolnjeno s predhodno zalogo)."
        } else null
    }

    suspend fun issueCompleteItem(sku: String, qty: Int = 1, note: String = "") {
        val cleanSku = sku.trim()
        val issueQty = max(1, qty)

        dao.runInTransaction {
            val art = dao.getArticle(cleanSku) ?: throw IllegalArgumentException("Artikel s šifro $cleanSku ne obstaja.")
            val boxTotal = max(1, art.boxTotal)
            val stocks = dao.getStocksForSku(cleanSku).toMutableList()
            val baseNote = note.ifBlank { "Izdaja po računu" }
            val pickEvents = mutableListOf<Triple<StockLocationEntity, Int, String>>()

            for (b in 1..boxTotal) {
                var remaining = issueQty
                for (i in stocks.indices) {
                    val s = stocks[i]
                    if (s.boxNum == b && s.count > 0 && remaining > 0) {
                        val take = min(s.count, remaining)
                        remaining -= take
                        val ts = WarehouseBusinessLogic.isoNow()
                        val updated = s.copy(count = s.count - take, lastUpdated = ts)
                        stocks[i] = updated
                        dao.upsertStock(updated)
                        pickEvents.add(Triple(updated, take, ts))
                    }
                }
            }

            val updatedItem = WarehouseBusinessLogic.buildInventoryItem(art, stocks)
            for ((upd, take, ts) in pickEvents) {
                dao.insertLog(
                    MovementLogEntity(
                        sku = cleanSku,
                        itemName = art.name,
                        boxNum = upd.boxNum,
                        shelf = upd.shelf,
                        changeType = "out",
                        changeAmount = -take,
                        resultingQty = upd.count,
                        note = "$baseNote – Šk.${upd.boxNum}/$boxTotal iz ${upd.shelf} (-${take}x, kompletov preostalo: ${updatedItem.completeSets})",
                        deviceId = prefs.getDeviceId(),
                        timestamp = ts
                    )
                )
            }
        }
        notifyMutated()
    }

    suspend fun moveStock(
        sku: String,
        boxNum: Int,
        fromShelf: String,
        toShelf: String,
        amount: Int,
        note: String = ""
    ) {
        val cleanSku = sku.trim()
        val bNum = max(1, boxNum)
        val moveQty = max(1, amount)
        val fromS = fromShelf.trim()
        val toS = toShelf.trim()
        require(fromS.isNotEmpty() && toS.isNotEmpty()) { "Izvorna in ciljna lokacija sta obvezni." }
        require(!fromS.equals(toS, ignoreCase = true)) { "Izvorna in ciljna lokacija ne moreta biti enaki." }

        val tOut = WarehouseBusinessLogic.isoNow()
        val tIn = WarehouseBusinessLogic.isoNow()
        dao.runInTransaction {
            val art = dao.getArticle(cleanSku) ?: throw IllegalArgumentException("Artikel s šifro $cleanSku ne obstaja.")
            val stocks = dao.getStocksForSku(cleanSku)
            val fromLoc = stocks.firstOrNull { it.boxNum == bNum && it.shelf.equals(fromS, ignoreCase = true) && it.boxId == null }
                ?: throw IllegalStateException("Lokacija \"$fromS\" za škatlo $bNum ne obstaja.")

            if (fromLoc.count < moveQty) {
                throw IllegalStateException("Na lokaciji \"$fromS\" ni dovolj zaloge (na voljo: ${fromLoc.count}, zahtevano: $moveQty).")
            }

            val srcAfter = fromLoc.count - moveQty
            dao.upsertStock(fromLoc.copy(count = srcAfter, lastUpdated = tOut))

            val toId = WarehouseBusinessLogic.buildStockId(cleanSku, bNum, toS)
            clearTombstone("stock_location", toId)
            val existingDest = dao.getStockById(toId)
            val inferredDestWh = WarehouseBusinessLogic.inferWarehouseFromShelf(toS)
            val toWh = existingDest?.warehouse ?: when {
                inferredDestWh == "trgovina" -> "trgovina"
                fromLoc.warehouse != "trgovina" -> fromLoc.warehouse
                art.primaryWarehouse.isNotBlank() && art.primaryWarehouse != "trgovina" -> art.primaryWarehouse
                else -> "zgornje"
            }
            val destAfter = (existingDest?.count ?: 0) + moveQty
            dao.upsertStock(
                StockLocationEntity(
                    id = toId,
                    sku = cleanSku,
                    boxNum = bNum,
                    shelf = toS,
                    warehouse = toWh,
                    count = destAfter,
                    isPrimary = existingDest?.isPrimary ?: false,
                    lastUpdated = tIn
                )
            )

            val baseNote = note.ifBlank { "Premestitev med regali" }
            val fullNote = "$baseNote (${moveQty}x Šk.$bNum: $fromS ➔ $toS)"
            dao.insertLog(
                MovementLogEntity(
                    sku = cleanSku,
                    itemName = art.name,
                    boxNum = bNum,
                    shelf = fromS,
                    changeType = "out",
                    changeAmount = -moveQty,
                    resultingQty = srcAfter,
                    note = fullNote,
                    deviceId = prefs.getDeviceId(),
                    timestamp = tOut
                )
            )
            dao.insertLog(
                MovementLogEntity(
                    sku = cleanSku,
                    itemName = art.name,
                    boxNum = bNum,
                    shelf = toS,
                    changeType = "in",
                    changeAmount = moveQty,
                    resultingQty = destAfter,
                    note = fullNote,
                    deviceId = prefs.getDeviceId(),
                    timestamp = tIn
                )
            )
        }
        notifyMutated()
    }

    suspend fun consolidateItemToShelf(sku: String, targetShelf: String) {
        val item = getItemBySku(sku) ?: return
        val scattered = WarehouseBusinessLogic.findScatteredItems(listOf(item)).firstOrNull() ?: return
        for (loc in scattered.boxesToMove) {
            if (loc.count > 0 && !loc.shelf.equals(targetShelf, ignoreCase = true)) {
                moveStock(
                    sku = sku,
                    boxNum = loc.boxNum,
                    fromShelf = loc.shelf,
                    toShelf = targetShelf,
                    amount = loc.count,
                    note = "Konsolidacija na en regal"
                )
            }
        }
    }

    suspend fun applyAuditResults(entries: List<AuditEntry>): Int {
        val countedChanged = entries.filter { it.isCounted && it.diff != 0 }
        if (countedChanged.isEmpty()) return 0
        val now = WarehouseBusinessLogic.isoNow()

        dao.runInTransaction {
            for (entry in countedChanged) {
                val stockId = WarehouseBusinessLogic.buildStockId(entry.sku, entry.boxNum, entry.shelf)
                clearTombstone("stock_location", stockId)
                val existing = dao.getStockById(stockId)
                val rowTs = WarehouseBusinessLogic.isoNow()
                dao.upsertStock(
                    StockLocationEntity(
                        id = stockId,
                        sku = entry.sku,
                        boxNum = entry.boxNum,
                        shelf = entry.shelf,
                        warehouse = existing?.warehouse
                            ?: entry.warehouse.ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(entry.shelf) },
                        count = max(0, entry.countedQty),
                        isPrimary = existing?.isPrimary ?: true,
                        lastUpdated = rowTs
                    )
                )
                val sign = if (entry.diff > 0) "+${entry.diff}" else "${entry.diff}"
                dao.insertLog(
                    MovementLogEntity(
                        sku = entry.sku,
                        itemName = entry.name,
                        boxNum = entry.boxNum,
                        shelf = entry.shelf,
                        changeType = "adjust",
                        changeAmount = entry.diff,
                        resultingQty = max(0, entry.countedQty),
                        note = "Inventurna izravnava (knjižno: ${entry.bookQty}, prešteto: ${entry.countedQty}, razlika: $sign)",
                        deviceId = prefs.getDeviceId(),
                        timestamp = rowTs
                    )
                )
            }
        }
        notifyMutated()
        return countedChanged.size
    }

    // --- MEŠANE ŠKATLE ---
    suspend fun nextMixedBoxNumber(): String {
        val existing = dao.getAllMixedBoxes()
        val maxNum = existing.mapNotNull { it.boxNumber.toIntOrNull() }.maxOrNull() ?: 100
        return (maxNum + 1).toString()
    }

    suspend fun saveMixedBox(
        boxNumber: String,
        warehouse: String,
        shelf: String,
        notes: String,
        items: List<MixedBoxItem>
    ): String {
        val cleanNum = boxNumber.trim()
        require(cleanNum.isNotEmpty()) { "Številka škatle je obvezna." }
        require(items.isNotEmpty()) { "Dodajte vsaj en artikel v škatlo." }

        val boxId = cleanNum
        val cleanShelf = shelf.trim().ifEmpty { "Brez lokacije" }
        val cleanWh = warehouse.ifBlank { "zgornje" }
        val now = WarehouseBusinessLogic.isoNow()

        dao.runInTransaction {
            val prevBox = dao.getMixedBox(boxId)
            val prevStocks = dao.getStocksForMixedBox(boxId)
            dao.deleteStocksForMixedBox(boxId)
            clearTombstone("mixed_box", boxId)

            val aggregated = items.groupBy { it.sku.trim() }.map { (s, list) ->
                MixedBoxItem(
                    sku = s,
                    name = list.first().name.ifBlank { "Artikel $s" },
                    qty = list.sumOf { max(1, it.qty) }
                )
            }

            val keptStockIds = mutableSetOf<String>()
            for (it in aggregated) {
                val stockId = WarehouseBusinessLogic.buildStockId(it.sku, 1, cleanShelf, boxId)
                keptStockIds.add(stockId)
                clearTombstone("stock_location", stockId)
                dao.upsertStock(
                    StockLocationEntity(
                        id = stockId,
                        sku = it.sku,
                        boxNum = 1,
                        shelf = cleanShelf,
                        warehouse = cleanWh,
                        boxId = boxId,
                        count = it.qty,
                        isPrimary = false,
                        lastUpdated = now
                    )
                )

                if (dao.getArticle(it.sku) == null) {
                    clearTombstone("article", it.sku)
                    dao.upsertArticle(
                        ArticleEntity(
                            sku = it.sku,
                            name = it.name.ifBlank { "Artikel ${it.sku}" },
                            category = "Tekstil / Soft",
                            boxTotal = 1,
                            categoryType = "soft",
                            primaryWarehouse = cleanWh,
                            unit = "kos",
                            notes = "Mešana škatla #$boxId",
                            lastUpdated = now
                        )
                    )
                }
            }
            for (prevSt in prevStocks) {
                if (!keptStockIds.contains(prevSt.id)) {
                    recordTombstone("stock_location", prevSt.id, now)
                }
            }

            val totalPcs = aggregated.sumOf { it.qty }
            dao.upsertMixedBox(
                MixedBoxEntity(
                    boxId = boxId,
                    boxNumber = cleanNum,
                    warehouse = cleanWh,
                    shelf = cleanShelf,
                    notes = notes.trim(),
                    totalItems = totalPcs,
                    itemsJson = gson.toJson(aggregated),
                    createdAt = prevBox?.createdAt ?: now,
                    updatedAt = now
                )
            )

            val whName = when (cleanWh) {
                "zgornje" -> "Zgornje skladišče"
                "spodnje" -> "Spodnje skladišče"
                else -> cleanWh
            }
            dao.insertLog(
                MovementLogEntity(
                    sku = "BOX-$boxId",
                    itemName = "Mešana škatla #$boxId (${aggregated.size} artiklov, $totalPcs kos)",
                    boxNum = 1,
                    shelf = "$whName - $cleanShelf",
                    changeType = "pack_mixed_box",
                    changeAmount = totalPcs,
                    resultingQty = totalPcs,
                    note = "Pakiranje mešane škatle #$boxId",
                    deviceId = prefs.getDeviceId(),
                    timestamp = now
                )
            )
        }
        notifyMutated()
        return boxId
    }

    suspend fun unpackAndDeleteMixedBox(boxId: String) {
        val cleanId = boxId.trim()
        dao.runInTransaction {
            val box = dao.getMixedBox(cleanId)
            val boxStocks = dao.getStocksForMixedBox(cleanId)
            var maxMs = max(
                parseIsoMillis(WarehouseBusinessLogic.isoNow()),
                box?.let { max(parseIsoMillis(it.updatedAt), parseIsoMillis(it.createdAt)) + 1L } ?: 0L
            )
            boxStocks.forEach { maxMs = max(maxMs, parseIsoMillis(it.lastUpdated) + 1L) }
            val delAt = WarehouseBusinessLogic.formatIsoMillis(maxMs)
            // Razpakiraj nazaj na posamične kose na isti regal (kot navaja NAVODILA.md), nato zabeleži tombstone
            for (st in boxStocks) {
                dao.deleteStockById(st.id)
                recordTombstone("stock_location", st.id, delAt)
                val looseId = WarehouseBusinessLogic.buildStockId(st.sku, 1, st.shelf, null)
                clearTombstone("stock_location", looseId)
                val existingLoose = dao.getStockById(looseId)
                val newLooseCount = (existingLoose?.count ?: 0) + st.count
                val tsIn = WarehouseBusinessLogic.isoNow()
                dao.upsertStock(
                    StockLocationEntity(
                        id = looseId,
                        sku = st.sku,
                        boxNum = 1,
                        shelf = st.shelf,
                        warehouse = st.warehouse,
                        boxId = null,
                        count = newLooseCount,
                        isPrimary = existingLoose?.isPrimary ?: true,
                        lastUpdated = tsIn
                    )
                )
                if (st.count > 0) {
                    val artName = dao.getArticle(st.sku)?.name ?: st.sku
                    dao.insertLog(
                        MovementLogEntity(
                            sku = st.sku,
                            itemName = artName,
                            boxNum = 1,
                            shelf = st.shelf,
                            changeType = "in",
                            changeAmount = st.count,
                            resultingQty = newLooseCount,
                            note = "Razpakiranje mešane škatle #${box?.boxNumber ?: cleanId}",
                            deviceId = prefs.getDeviceId(),
                            timestamp = tsIn
                        )
                    )
                }
            }
            dao.deleteMixedBox(cleanId)
            recordTombstone("mixed_box", cleanId, delAt)
            dao.insertLog(
                MovementLogEntity(
                    sku = "BOX-$cleanId",
                    itemName = "Razpakirana mešana škatla #${box?.boxNumber ?: cleanId}",
                    boxNum = 1,
                    shelf = box?.shelf ?: "Razpakirano",
                    changeType = "delete_mixed_box",
                    changeAmount = 0,
                    resultingQty = 0,
                    note = "Razpakiranje mešane škatle #$cleanId na posamične kose",
                    deviceId = prefs.getDeviceId(),
                    timestamp = delAt
                )
            )
        }
        notifyMutated()
    }

    // --- NABIRANJE ZA POLICE ---
    suspend fun addToReplenishment(
        sku: String,
        shelfCapacity: Int,
        currentShelfQty: Int,
        targetShelf: String
    ) {
        val cleanSku = sku.trim()
        require(cleanSku.isNotEmpty()) { "Šifra artikla (SKU) je obvezna." }
        val cap = max(1, shelfCapacity)
        val cur = max(0, currentShelfQty)
        val needed = max(1, cap - cur)
        val now = WarehouseBusinessLogic.isoNow()

        dao.runInTransaction {
            val art = dao.getArticle(cleanSku)
            if (art != null) {
                dao.upsertArticle(
                    art.copy(
                        shelfCapacity = cap,
                        shelfLocation = targetShelf.trim().ifBlank { art.shelfLocation },
                        lastUpdated = now
                    )
                )
            }

            val stocks = dao.getStocksForSku(cleanSku)
            val whStocks = stocks.filter { it.warehouse != "trgovina" && it.count > 0 }
            val best = whStocks.firstOrNull { it.warehouse == "zgornje" } ?: whStocks.firstOrNull()

            val effectiveTarget = targetShelf.trim()
                .ifBlank { art?.shelfLocation.orEmpty() }
                .ifBlank { "Prodajne police" }

            val syncUid = "rep_${prefs.getDeviceId()}_${System.currentTimeMillis()}_${Random.nextInt(1000, 9999)}"
            dao.upsertReplenishment(
                ReplenishmentEntity(
                    sku = cleanSku,
                    name = art?.name ?: "Artikel $cleanSku",
                    neededQty = needed,
                    currentShelfQty = cur,
                    targetShelf = effectiveTarget,
                    warehouse = best?.warehouse ?: "zgornje",
                    sourceLocation = best?.shelf ?: "Ni zaloge v skladišču",
                    boxId = best?.boxId,
                    status = "pending",
                    createdAt = now,
                    syncUid = syncUid
                )
            )
        }
        notifyMutated()
    }

    suspend fun completeReplenishmentItem(repId: Long, transferQty: Int? = null) {
        dao.runInTransaction {
            val item = dao.getReplenishmentById(repId) ?: throw IllegalArgumentException("Postavka ne obstaja.")
            if (item.status == "completed") return@runInTransaction
            val qtyToTransfer = transferQty?.let { max(1, it) } ?: max(1, item.neededQty)
            val targetShelf = item.targetShelf.ifBlank { "Prodajne police" }

            val stocks = dao.getStocksForSku(item.sku)
            var remaining = qtyToTransfer
            for (st in stocks) {
                if (st.warehouse != "trgovina" && st.count > 0 && remaining > 0) {
                    val deduct = min(st.count, remaining)
                    remaining -= deduct
                    val newSrc = st.count - deduct
                    val tsOut = WarehouseBusinessLogic.isoNow()
                    dao.upsertStock(st.copy(count = newSrc, lastUpdated = tsOut))
                    dao.insertLog(
                        MovementLogEntity(
                            sku = item.sku,
                            itemName = item.name,
                            boxNum = st.boxNum,
                            shelf = st.shelf,
                            changeType = "out",
                            changeAmount = -deduct,
                            resultingQty = newSrc,
                            note = "Dopolnitev police (${st.shelf} ➔ $targetShelf, -$deduct kos)",
                            deviceId = prefs.getDeviceId(),
                            timestamp = tsOut
                        )
                    )
                }
            }

            val storeLocId = WarehouseBusinessLogic.buildStockId(item.sku, 1, targetShelf)
            clearTombstone("stock_location", storeLocId)
            val storeLoc = dao.getStockById(storeLocId)
            val newStoreCount = (storeLoc?.count ?: 0) + qtyToTransfer
            val tsIn = WarehouseBusinessLogic.isoNow()
            dao.upsertStock(
                StockLocationEntity(
                    id = storeLocId,
                    sku = item.sku,
                    boxNum = 1,
                    shelf = targetShelf,
                    warehouse = "trgovina",
                    boxId = null,
                    count = newStoreCount,
                    isPrimary = true,
                    lastUpdated = tsIn
                )
            )

            dao.insertLog(
                MovementLogEntity(
                    sku = item.sku,
                    itemName = item.name,
                    boxNum = 1,
                    shelf = targetShelf,
                    changeType = "in",
                    changeAmount = qtyToTransfer,
                    resultingQty = newStoreCount,
                    note = "Dopolnitev police v prodajalni (+$qtyToTransfer kos)",
                    deviceId = prefs.getDeviceId(),
                    timestamp = tsIn
                )
            )

            dao.upsertReplenishment(
                item.copy(
                    status = "completed",
                    transferredQty = qtyToTransfer,
                    completedAt = WarehouseBusinessLogic.isoNow()
                )
            )
        }
        notifyMutated()
    }

    suspend fun removeReplenishmentItem(repId: Long) {
        val baseMs = parseIsoMillis(WarehouseBusinessLogic.isoNow())
        dao.runInTransaction {
            val item = dao.getReplenishmentById(repId)
            if (item != null) {
                val repUid = WarehouseBusinessLogic.canonicalRepSyncUid(item.syncUid, item.sku, item.targetShelf, item.createdAt)
                val delAt = WarehouseBusinessLogic.formatIsoMillis(
                    max(baseMs, max(parseIsoMillis(item.createdAt), parseIsoMillis(item.completedAt.orEmpty())) + 1L)
                )
                recordTombstone("replenishment", repUid, delAt)
            }
            dao.deleteReplenishment(repId)
        }
        notifyMutated()
    }

    suspend fun clearCompletedReplenishments() {
        val baseMs = parseIsoMillis(WarehouseBusinessLogic.isoNow())
        dao.runInTransaction {
            val completed = dao.getAllReplenishments().filter { it.status == "completed" }
            for (item in completed) {
                val repUid = WarehouseBusinessLogic.canonicalRepSyncUid(item.syncUid, item.sku, item.targetShelf, item.createdAt)
                val delAt = WarehouseBusinessLogic.formatIsoMillis(
                    max(baseMs, max(parseIsoMillis(item.createdAt), parseIsoMillis(item.completedAt.orEmpty())) + 1L)
                )
                recordTombstone("replenishment", repUid, delAt)
            }
            dao.clearCompletedReplenishments()
        }
        notifyMutated()
    }

    // --- PREVZEMNA SEJA TOVORNJAKA ---
    suspend fun startReceivingSession(customName: String = "", warehouse: String = "all"): ReceivingSessionModel {
        val dateStr = SimpleDateFormat("dd.MM.yyyy", Locale("sl", "SI")).format(Date())
        val now = WarehouseBusinessLogic.isoNow()
        val session = ReceivingSessionEntity(
            id = "rec_${System.currentTimeMillis()}",
            name = customName.trim().ifEmpty { "Prevzem $dateStr" },
            warehouse = warehouse.ifBlank { "all" },
            active = true,
            startedAt = now
        )
        dao.runInTransaction {
            dao.deactivateAllReceivingSessions()
            dao.upsertReceivingSession(session)
        }
        if (warehouse.isNotBlank() && warehouse != "all") {
            prefs.activeScannerWarehouse = warehouse
        }
        notifyMutated()
        return toReceivingModel(session)
    }

    suspend fun updateReceivingWarehouse(warehouse: String) {
        val active = dao.getActiveReceivingSession() ?: return
        dao.upsertReceivingSession(active.copy(warehouse = warehouse))
        if (warehouse != "all") prefs.activeScannerWarehouse = warehouse
        notifyMutated()
    }

    suspend fun finishReceivingSession(): ReceivingSessionModel? {
        val active = dao.getActiveReceivingSession() ?: return null
        val model = toReceivingModel(active)
        val totalBoxes = model.entries.sumOf { it.count }
        val uniqueSkus = model.entries.map { it.sku }.distinct()

        var totalCompleted = 0
        var missingCount = 0
        for (sku in uniqueSkus) {
            val firstEntry = model.entries.first { it.sku == sku }
            val comp = WarehouseBusinessLogic.calculateSkuCompletion(
                sku = sku,
                boxTotal = firstEntry.boxTotal,
                initialBoxCounts = model.initialStock[sku].orEmpty(),
                entries = model.entries
            )
            totalCompleted += comp.totalNewSets
            if (comp.missingInBatch.isNotEmpty()) missingCount++
        }

        val finished = active.copy(
            active = false,
            finishedAt = WarehouseBusinessLogic.isoNow(),
            totalBoxes = totalBoxes,
            uniqueSkusCount = uniqueSkus.size,
            totalCompletedSets = totalCompleted,
            incompleteItemsCount = missingCount
        )
        dao.upsertReceivingSession(finished)
        notifyMutated()
        return toReceivingModel(finished)
    }

    suspend fun deleteArchivedReceivingSession(id: String) {
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return
        val baseMs = parseIsoMillis(WarehouseBusinessLogic.isoNow())
        dao.runInTransaction {
            val ex = dao.getReceivingSessionById(cleanId)
            val delAt = WarehouseBusinessLogic.formatIsoMillis(
                max(baseMs, ex?.let { max(parseIsoMillis(it.startedAt), parseIsoMillis(it.finishedAt.orEmpty())) + 1L } ?: 0L)
            )
            dao.deleteReceivingSession(cleanId)
            recordTombstone("receiving_session", cleanId, delAt)
        }
        notifyMutated()
    }

    // --- SKLADIŠČA & ORODJA ---
    suspend fun saveWarehouse(name: String, isStore: Boolean = false) {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Naziv skladišča je obvezen." }
        val whId = "wh_${System.currentTimeMillis()}"
        val now = WarehouseBusinessLogic.isoNow()
        dao.runInTransaction {
            clearTombstone("warehouse", whId)
            dao.upsertWarehouse(
                WarehouseEntity(
                    id = whId,
                    name = cleanName,
                    isStore = isStore,
                    isDefault = false,
                    colorHex = if (isStore) "#38bdf8" else "#a78bfa",
                    updatedAt = now
                )
            )
        }
        notifyMutated()
    }

    suspend fun deleteWarehouse(id: String) {
        val cleanId = id.trim()
        if (cleanId in listOf("trgovina", "zgornje", "spodnje")) {
            throw IllegalArgumentException("Privzetih skladišč ni mogoče izbrisati.")
        }
        val baseMs = parseIsoMillis(WarehouseBusinessLogic.isoNow())
        dao.runInTransaction {
            val ex = dao.getAllWarehouses().firstOrNull { it.id == cleanId }
            val delAt = WarehouseBusinessLogic.formatIsoMillis(
                max(baseMs, ex?.let { parseIsoMillis(it.updatedAt) + 1L } ?: 0L)
            )
            dao.deleteWarehouse(cleanId)
            recordTombstone("warehouse", cleanId, delAt)
        }
        notifyMutated()
    }

    suspend fun clearLogs() {
        dao.clearLogs()
    }

    suspend fun clearAllWarehouseData(wipeTimestamp: String? = null, notifyRemote: Boolean = false) {
        dao.runInTransaction {
            dao.clearArticles()
            dao.clearStocks()
            dao.clearBarcodes()
            dao.clearLogs()
            dao.clearMixedBoxes()
            dao.clearReplenishments()
            dao.clearReceivingSessions()
            dao.clearTombstones()
            DemoCatalogSeeder.ensureDefaultWarehouses(dao)
        }
        if (!wipeTimestamp.isNullOrBlank()) {
            prefs.lastKnownWipeAt = wipeTimestamp
        }
        if (notifyRemote) {
            notifyMutated()
        } else {
            prefs.clearCloudPending()
            _syncHeader.value = prefs.bumpMutationVersion()
        }
    }

    suspend fun deduplicateItems(): Int {
        // Združi podvojene zaloge za isti SKU + škatlo + normalizirano ime regala (case-insensitive)
        val allStocks = dao.getAllStocks()
        val now = WarehouseBusinessLogic.isoNow()
        var mergedCount = 0
        val groups = allStocks.groupBy {
            "${it.sku.trim()}|${it.boxNum}|${it.shelf.trim().lowercase(Locale.ROOT)}|${it.boxId.orEmpty()}"
        }
        dao.runInTransaction {
            for ((_, group) in groups) {
                if (group.size > 1) {
                    mergedCount += group.size - 1
                    val primary = group.firstOrNull { it.isPrimary } ?: group.first()
                    val sum = group.sumOf { max(0, it.count) }
                    for (g in group) {
                        dao.deleteStockById(g.id)
                        if (g.id != primary.id) {
                            recordTombstone("stock_location", g.id, now)
                        }
                    }
                    clearTombstone("stock_location", primary.id)
                    dao.upsertStock(primary.copy(count = sum, lastUpdated = now))
                    if (primary.boxId == null) {
                        val artName = dao.getArticle(primary.sku)?.name ?: primary.sku
                        dao.insertLog(
                            MovementLogEntity(
                                sku = primary.sku,
                                itemName = artName,
                                boxNum = primary.boxNum,
                                shelf = primary.shelf,
                                changeType = "adjust",
                                changeAmount = 0,
                                resultingQty = sum,
                                note = "Združitev podvojenih zalog na polici ${primary.shelf} ($sum kos)",
                                deviceId = prefs.getDeviceId(),
                                timestamp = now
                            )
                        )
                    }
                }
            }
        }
        if (mergedCount > 0) notifyMutated()
        return mergedCount
    }

    // --- BACKUP & BLE MESH SINHRONIZACIJA (100% združljivo z v2 JSON shemo iz db.js) ---
    suspend fun exportBackupJson(): String {
        val header = prefs.getSyncHeaderInfo()
        val root = buildSyncJsonObject(header, includeAllLogs = true, includeLegacyItems = true)
        return prettyGson.toJson(root)
    }

    suspend fun getSyncPayloadJson(): String {
        val header = prefs.getSyncHeaderInfo()
        val root = buildSyncJsonObject(header, includeAllLogs = false, includeLegacyItems = false)
        return gson.toJson(root)
    }

    suspend fun getCloudSyncPayloadJson(): String {
        val header = prefs.getSyncHeaderInfo()
        val root = buildSyncJsonObject(header, includeAllLogs = false, includeLegacyItems = false)
        val lastSync = prefs.lastCloudSyncAt
        if (lastSync.isNotBlank()) {
            root.addProperty("clientLastSyncAt", lastSync)
        }
        val lastWipe = prefs.lastKnownWipeAt
        if (lastWipe.isNotBlank()) {
            root.addProperty("clientLastWipeAt", lastWipe)
        }
        return gson.toJson(root)
    }

    private suspend fun buildSyncJsonObject(
        header: SyncHeaderInfo,
        includeAllLogs: Boolean,
        includeLegacyItems: Boolean
    ): JsonObject {
        val warehouses = dao.getAllWarehouses()
        val articles = dao.getAllArticles()
        val stocks = dao.getAllStocks()
        val mixed = dao.getAllMixedBoxes()
        val reps = dao.getAllReplenishments()
        val recSessions = dao.getAllReceivingSessions()
        val barcodes = dao.getAllBarcodes()
        val allLogs = dao.getAllLogs()
        val logsToInclude = if (includeAllLogs) allLogs else allLogs.take(400)

        val root = JsonObject()
        root.addProperty("version", 2)
        root.addProperty("deviceId", header.deviceId)
        root.addProperty("dbVersion", header.dbVersion)
        root.addProperty("stateHash", header.stateHash)
        root.addProperty("exportedAt", WarehouseBusinessLogic.isoNow())
        root.addProperty("createdAt", WarehouseBusinessLogic.isoNow())
        root.add("warehouses", gson.toJsonTree(warehouses))
        root.add("articles", gson.toJsonTree(articles))
        root.add("stockLocations", gson.toJsonTree(stocks))
        root.add("receivingSessions", gson.toJsonTree(recSessions))
        root.add("barcodes", gson.toJsonTree(barcodes))

        val mixedJsonArr = JsonArray()
        for (m in mixed) {
            val obj = JsonObject()
            obj.addProperty("boxId", m.boxId)
            obj.addProperty("boxNumber", m.boxNumber)
            obj.addProperty("warehouse", m.warehouse)
            obj.addProperty("shelf", m.shelf)
            obj.addProperty("notes", m.notes)
            obj.addProperty("totalItems", m.totalItems)
            obj.add("items", JsonParser.parseString(m.itemsJson))
            obj.addProperty("createdAt", m.createdAt)
            obj.addProperty("updatedAt", m.updatedAt)
            mixedJsonArr.add(obj)
        }
        root.add("mixedBoxes", mixedJsonArr)

        val repArr = JsonArray()
        for (r in reps) {
            val obj = JsonObject()
            val syncUid = WarehouseBusinessLogic.canonicalRepSyncUid(r.syncUid, r.sku, r.targetShelf, r.createdAt)
            obj.addProperty("id", r.id)
            obj.addProperty("syncUid", syncUid)
            obj.addProperty("sku", r.sku)
            obj.addProperty("name", r.name)
            obj.addProperty("neededQty", r.neededQty)
            obj.addProperty("currentShelfQty", r.currentShelfQty)
            obj.addProperty("targetShelf", r.targetShelf)
            obj.addProperty("sourceWarehouse", r.warehouse)
            obj.addProperty("sourceLocation", r.sourceLocation)
            if (r.boxId != null) obj.addProperty("boxId", r.boxId)
            obj.addProperty("status", r.status)
            obj.addProperty("transferredQty", r.transferredQty)
            obj.addProperty("createdAt", r.createdAt)
            if (r.completedAt != null) obj.addProperty("completedAt", r.completedAt)
            repArr.add(obj)
        }
        root.add("replenishmentList", repArr)

        val tombArr = JsonArray()
        for (t in dao.getAllTombstones().take(2000)) {
            val obj = JsonObject()
            obj.addProperty("entityType", t.entityType)
            obj.addProperty("entityId", t.entityId)
            obj.addProperty("deletedAt", t.deletedAt)
            obj.addProperty("deletedBy", t.deletedBy)
            tombArr.add(obj)
        }
        root.add("tombstones", tombArr)
        root.add("logs", gson.toJsonTree(logsToInclude))

        if (includeLegacyItems) {
            val bySku = stocks.groupBy { it.sku }
            val legacyItems = articles.map { WarehouseBusinessLogic.buildInventoryItem(it, bySku[it.sku].orEmpty()) }
            root.add("items", gson.toJsonTree(legacyItems))
        }

        return root
    }

    suspend fun mergeSyncPayloadJson(jsonStr: String, fromCloudSync: Boolean = false): SyncMergeResult {
        val rootEl = JsonParser.parseString(jsonStr)
        if (!rootEl.isJsonObject) throw IllegalArgumentException("Neveljavna JSON datoteka za sinhronizacijo.")
        val root = rootEl.asJsonObject

        var addedArticles = 0
        var updatedRecords = 0
        var deletedRecords = 0
        var tombChanged = 0
        var addedLogs = 0
        var mixedCount = 0
        var repCount = 0
        var whCount = 0
        var recCount = 0
        var bcCount = 0

        val incTombstones = mutableListOf<TombstoneEntity>()
        val incWarehouses = mutableListOf<WarehouseEntity>()
        val incArticles = mutableListOf<ArticleEntity>()
        val incStocks = mutableListOf<StockLocationEntity>()

        root.getAsJsonArray("tombstones")?.forEach { el ->
            if (!el.isJsonObject) return@forEach
            val o = el.asJsonObject
            val type = o.str("entityType").trim()
            val id = o.str("entityId").trim()
            val deletedAt = o.str("deletedAt").trim()
            if (type.isNotEmpty() && id.isNotEmpty() && deletedAt.isNotEmpty() &&
                !(type == "warehouse" && isDefaultWarehouseId(id))
            ) {
                incTombstones.add(
                    TombstoneEntity(
                        entityType = type.take(32),
                        entityId = id.take(190),
                        deletedAt = deletedAt.take(40),
                        deletedBy = o.str("deletedBy").trim().take(64)
                    )
                )
            }
        }

        root.getAsJsonArray("warehouses")?.forEach { el ->
            val o = el.asJsonObject
            val wid = o.str("id").trim()
            val wname = o.str("name").trim()
            if (wid.isNotEmpty() && wname.isNotEmpty()) {
                incWarehouses.add(
                    WarehouseEntity(
                        id = wid,
                        name = wname,
                        isStore = o.bool("isStore", false),
                        isDefault = o.bool("isDefault", false),
                        colorHex = o.str("colorHex").ifBlank { "#38bdf8" },
                        updatedAt = o.str("updatedAt")
                    )
                )
            }
        }

        root.getAsJsonArray("articles")?.forEach { el ->
            val o = el.asJsonObject
            val sku = o.str("sku").trim()
            if (sku.isNotEmpty()) {
                incArticles.add(
                    ArticleEntity(
                        sku = sku,
                        name = o.str("name").ifBlank { "Artikel $sku" },
                        category = o.str("category").ifBlank { "Splošno" },
                        boxTotal = max(1, o.int("boxTotal", 1)),
                        minQuantity = o.int("minQuantity", 0),
                        shelfCapacity = o.int("shelfCapacity", 0),
                        shelfLocation = o.str("shelfLocation"),
                        categoryType = o.str("categoryType").ifBlank { "furniture" },
                        primaryWarehouse = o.str("primaryWarehouse"),
                        unit = o.str("unit").ifBlank { "kos" },
                        notes = o.str("notes"),
                        lastUpdated = o.str("lastUpdated").ifBlank { WarehouseBusinessLogic.isoNow() }
                    )
                )
            }
        }

        root.getAsJsonArray("stockLocations")?.forEach { el ->
            val o = el.asJsonObject
            val id = o.str("id").trim()
            val sku = o.str("sku").trim()
            if (id.isNotEmpty() && sku.isNotEmpty()) {
                val shelf = o.str("shelf").ifBlank { "Brez lokacije" }
                incStocks.add(
                    StockLocationEntity(
                        id = id,
                        sku = sku,
                        boxNum = max(1, o.int("boxNum", 1)),
                        shelf = shelf,
                        warehouse = o.str("warehouse").ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(shelf) },
                        boxId = o.strOrNull("boxId"),
                        count = max(0, o.int("count", 0)),
                        isPrimary = o.bool("isPrimary", false),
                        lastUpdated = o.str("lastUpdated").ifBlank { WarehouseBusinessLogic.isoNow() }
                    )
                )
            }
        }

        // Fallback za legacy backup format ("items")
        if (incArticles.isEmpty()) {
            root.getAsJsonArray("items")?.forEach { el ->
                val o = el.asJsonObject
                val sku = o.str("sku").trim()
                if (sku.isNotEmpty()) {
                    val boxTotal = max(1, o.int("boxTotal", 1))
                    val ts = o.str("lastUpdated").ifBlank { WarehouseBusinessLogic.isoNow() }
                    incArticles.add(
                        ArticleEntity(
                            sku = sku,
                            name = o.str("name").ifBlank { "Artikel $sku" },
                            category = o.str("category").ifBlank { "Splošno" },
                            boxTotal = boxTotal,
                            minQuantity = o.int("minQuantity", 0),
                            shelfCapacity = o.int("shelfCapacity", 0),
                            shelfLocation = o.str("shelfLocation"),
                            categoryType = o.str("categoryType").ifBlank { "furniture" },
                            primaryWarehouse = o.str("primaryWarehouse"),
                            unit = o.str("unit").ifBlank { if (boxTotal > 1) "garnitura" else "kos" },
                            notes = o.str("notes"),
                            lastUpdated = ts
                        )
                    )
                    val boxesObj = o.getAsJsonObject("boxes")
                    if (boxesObj != null) {
                        for (b in 1..boxTotal) {
                            val bObj = boxesObj.getAsJsonObject(b.toString()) ?: continue
                            val locs = bObj.getAsJsonArray("locations")
                            if (locs != null && locs.size() > 0) {
                                locs.forEach { locEl ->
                                    val lo = locEl.asJsonObject
                                    val shelfName = lo.str("name").ifBlank { lo.str("location").ifBlank { "Brez lokacije" } }
                                    val boxId = lo.strOrNull("boxId")
                                    incStocks.add(
                                        StockLocationEntity(
                                            id = WarehouseBusinessLogic.buildStockId(sku, b, shelfName, boxId),
                                            sku = sku,
                                            boxNum = b,
                                            shelf = shelfName,
                                            warehouse = lo.str("warehouse").ifBlank { WarehouseBusinessLogic.inferWarehouseFromShelf(shelfName) },
                                            boxId = boxId,
                                            count = max(0, lo.int("count", 0)),
                                            isPrimary = lo.bool("isPrimary", false),
                                            lastUpdated = ts
                                        )
                                    )
                                }
                            } else {
                                val shelfName = bObj.str("location").ifBlank { o.str("location").ifBlank { "Brez lokacije" } }
                                incStocks.add(
                                    StockLocationEntity(
                                        id = WarehouseBusinessLogic.buildStockId(sku, b, shelfName),
                                        sku = sku,
                                        boxNum = b,
                                        shelf = shelfName,
                                        warehouse = WarehouseBusinessLogic.inferWarehouseFromShelf(shelfName),
                                        count = max(0, bObj.int("count", 0)),
                                        isPrimary = b == 1,
                                        lastUpdated = ts
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        dao.runInTransaction {
            // 0a. Tombstones (združi in uveljavi PRED ostalimi tabelami, da se izbrisano ne povrne)
            val tombMap = mutableMapOf<String, TombstoneEntity>()
            for (t in dao.getAllTombstones()) {
                tombMap["${t.entityType}|${t.entityId}"] = t
            }
            for (t in incTombstones) {
                val tMs = parseIsoMillis(t.deletedAt)
                if (tMs <= 0L) continue
                val key = "${t.entityType}|${t.entityId}"
                val prev = tombMap[key]
                if (prev == null || tMs > parseIsoMillis(prev.deletedAt)) {
                    dao.upsertTombstone(t)
                    tombMap[key] = t
                    tombChanged++
                }
            }

            for (key in tombMap.keys.toList()) {
                val t = tombMap[key] ?: continue
                val tMs = parseIsoMillis(t.deletedAt)
                when (t.entityType) {
                    "article" -> {
                        val exArt = dao.getArticle(t.entityId)
                        if (exArt != null) {
                            if (parseIsoMillis(exArt.lastUpdated) <= tMs) {
                                for (st in dao.getStocksForSku(t.entityId)) {
                                    if (parseIsoMillis(st.lastUpdated) <= tMs) {
                                        dao.deleteStockById(st.id)
                                        recordTombstone("stock_location", st.id, t.deletedAt, t.deletedBy)
                                        tombMap["stock_location|${st.id}"] = TombstoneEntity("stock_location", st.id, t.deletedAt, t.deletedBy)
                                    }
                                }
                                for (bc in dao.getBarcodesForSku(t.entityId)) {
                                    if (parseIsoMillis(bc.createdAt) <= tMs) {
                                        dao.deleteBarcode(bc.barcode)
                                        recordTombstone("barcode", bc.barcode, t.deletedAt, t.deletedBy)
                                        tombMap["barcode|${bc.barcode}"] = TombstoneEntity("barcode", bc.barcode, t.deletedAt, t.deletedBy)
                                    }
                                }
                                for (rp in dao.getReplenishmentsForSku(t.entityId)) {
                                    val rMs = max(parseIsoMillis(rp.createdAt), parseIsoMillis(rp.completedAt.orEmpty()))
                                    if (rMs <= tMs) {
                                        val rUid = WarehouseBusinessLogic.canonicalRepSyncUid(rp.syncUid, t.entityId, rp.targetShelf, rp.createdAt)
                                        dao.deleteReplenishment(rp.id)
                                        recordTombstone("replenishment", rUid, t.deletedAt, t.deletedBy)
                                        tombMap["replenishment|$rUid"] = TombstoneEntity("replenishment", rUid, t.deletedAt, t.deletedBy)
                                    }
                                }
                                dao.deleteArticle(t.entityId)
                                deletedRecords++
                            } else {
                                clearTombstone("article", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "stock_location" -> {
                        val exSt = dao.getStockById(t.entityId)
                        if (exSt != null) {
                            if (parseIsoMillis(exSt.lastUpdated) <= tMs) {
                                dao.deleteStockById(t.entityId)
                                deletedRecords++
                            } else {
                                clearTombstone("stock_location", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "barcode" -> {
                        val exBc = dao.getBarcode(t.entityId)
                        if (exBc != null) {
                            if (parseIsoMillis(exBc.createdAt) <= tMs) {
                                dao.deleteBarcode(t.entityId)
                                deletedRecords++
                            } else {
                                clearTombstone("barcode", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "mixed_box" -> {
                        val exBox = dao.getMixedBox(t.entityId)
                        if (exBox != null) {
                            val exMs = max(parseIsoMillis(exBox.updatedAt), parseIsoMillis(exBox.createdAt))
                            if (exMs <= tMs) {
                                for (st in dao.getStocksForMixedBox(t.entityId)) {
                                    if (parseIsoMillis(st.lastUpdated) <= tMs) {
                                        dao.deleteStockById(st.id)
                                        recordTombstone("stock_location", st.id, t.deletedAt, t.deletedBy)
                                        tombMap["stock_location|${st.id}"] = TombstoneEntity("stock_location", st.id, t.deletedAt, t.deletedBy)
                                    }
                                }
                                dao.deleteMixedBox(t.entityId)
                                deletedRecords++
                            } else {
                                clearTombstone("mixed_box", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "replenishment" -> {
                        val exRep = dao.getReplenishmentBySyncUid(t.entityId)
                        if (exRep != null) {
                            val exMs = max(parseIsoMillis(exRep.createdAt), parseIsoMillis(exRep.completedAt.orEmpty()))
                            if (exMs <= tMs) {
                                dao.deleteReplenishment(exRep.id)
                                deletedRecords++
                            } else {
                                clearTombstone("replenishment", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "receiving_session" -> {
                        val exRec = dao.getReceivingSessionById(t.entityId)
                        if (exRec != null) {
                            val exMs = max(parseIsoMillis(exRec.startedAt), parseIsoMillis(exRec.finishedAt.orEmpty()))
                            if (exMs <= tMs) {
                                dao.deleteReceivingSession(t.entityId)
                                deletedRecords++
                            } else {
                                clearTombstone("receiving_session", t.entityId)
                                tombMap.remove(key)
                                tombChanged++
                            }
                        }
                    }
                    "warehouse" -> {
                        if (!isDefaultWarehouseId(t.entityId)) {
                            val exWh = dao.getAllWarehouses().firstOrNull { it.id == t.entityId }
                            if (exWh != null) {
                                if (parseIsoMillis(exWh.updatedAt) <= tMs) {
                                    dao.deleteWarehouse(t.entityId)
                                    deletedRecords++
                                } else {
                                    clearTombstone("warehouse", t.entityId)
                                    tombMap.remove(key)
                                    tombChanged++
                                }
                            }
                        }
                    }
                }
            }

            // 0b. Warehouses
            val existingWhMap = dao.getAllWarehouses().associateBy { it.id }
            for (wh in incWarehouses) {
                val whMs = parseIsoMillis(wh.updatedAt)
                if (!isDefaultWarehouseId(wh.id)) {
                    val tomb = tombMap["warehouse|${wh.id}"]
                    if (tomb != null) {
                        if (whMs <= parseIsoMillis(tomb.deletedAt)) continue
                        clearTombstone("warehouse", wh.id)
                        tombMap.remove("warehouse|${wh.id}")
                        tombChanged++
                    }
                }
                val exWh = existingWhMap[wh.id]
                if (exWh == null) {
                    dao.upsertWarehouse(wh)
                    whCount++
                } else {
                    val exMs = parseIsoMillis(exWh.updatedAt)
                    val differs = exWh.name != wh.name || exWh.isStore != wh.isStore || exWh.colorHex != wh.colorHex
                    if (whMs > exMs || (whMs == exMs && differs)) {
                        dao.upsertWarehouse(wh)
                        whCount++
                    }
                }
            }

            // 1. Articles LWW + tombstone zaščita
            for (art in incArticles) {
                val incMs = parseIsoMillis(art.lastUpdated)
                val tomb = tombMap["article|${art.sku}"]
                if (tomb != null) {
                    if (incMs <= parseIsoMillis(tomb.deletedAt)) continue
                    clearTombstone("article", art.sku)
                    tombMap.remove("article|${art.sku}")
                    tombChanged++
                }
                val existing = dao.getArticle(art.sku)
                if (existing == null) {
                    dao.upsertArticle(art)
                    addedArticles++
                } else {
                    val exMs = parseIsoMillis(existing.lastUpdated)
                    if (incMs > exMs || (incMs == exMs && existing != art)) {
                        dao.upsertArticle(art)
                        updatedRecords++
                    }
                }
            }

            // Preveri obstoječe in prihajajoče inventure ('adjust') pred obdelavo lokacij in dnevnikov
            val existingLogs = dao.getAllLogs()
            val latestAdjustByStock = mutableMapOf<String, Long>()
            for (el in existingLogs) {
                if (el.changeType == "adjust" && el.shelf.isNotBlank() && !el.shelf.contains("➔")) {
                    val sid = WarehouseBusinessLogic.buildStockId(el.sku, el.boxNum, el.shelf)
                    val ms = parseIsoMillis(el.timestamp)
                    if (ms > (latestAdjustByStock[sid] ?: 0L)) latestAdjustByStock[sid] = ms
                }
            }
            val parsedIncomingLogs = root.getAsJsonArray("logs")?.mapNotNull { it.takeIf { e -> e.isJsonObject }?.asJsonObject }.orEmpty()
            for (o in parsedIncomingLogs) {
                val ts = o.str("timestamp")
                if (ts.isBlank()) continue
                val cType = o.str("changeType").ifBlank { o.str("action").ifBlank { "adjust" } }
                val sku = o.str("sku").trim()
                val bNum = max(1, o.int("boxNum", 1))
                val shelf = o.str("shelf").ifBlank {
                    val loc = o.str("location")
                    if (loc.contains("➔")) "" else loc
                }
                if (cType == "adjust" && sku.isNotEmpty() && shelf.isNotEmpty() && !shelf.contains("➔")) {
                    val sid = WarehouseBusinessLogic.buildStockId(sku, bNum, shelf)
                    val ms = parseIsoMillis(ts)
                    if (ms > (latestAdjustByStock[sid] ?: 0L)) latestAdjustByStock[sid] = ms
                }
            }

            // 2. Stock locations LWW + sledenje lokacij, pokritih z oddaljenim posnetkom
            val overwrittenByRemote = mutableMapOf<String, Long>()
            for (st in incStocks) {
                val incMs = parseIsoMillis(st.lastUpdated)
                val artTombMs = tombMap["article|${st.sku}"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                val stkTombMs = tombMap["stock_location|${st.id}"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                val effTombMs = max(artTombMs, stkTombMs)
                if (effTombMs > 0L && incMs <= effTombMs) continue
                if (stkTombMs > 0L && incMs > stkTombMs && (artTombMs == 0L || incMs > artTombMs)) {
                    clearTombstone("stock_location", st.id)
                    tombMap.remove("stock_location|${st.id}")
                    tombChanged++
                }

                val existing = dao.getStockById(st.id)
                if (existing == null) {
                    dao.upsertStock(st)
                    overwrittenByRemote[st.id] = incMs
                    updatedRecords++
                } else {
                    val exMs = parseIsoMillis(existing.lastUpdated)
                    if (incMs >= exMs) {
                        val differs = existing.count != st.count ||
                            existing.warehouse != st.warehouse ||
                            existing.isPrimary != st.isPrimary ||
                            existing.boxId != st.boxId ||
                            existing.shelf != st.shelf
                        if (incMs > exMs || (incMs == exMs && differs)) {
                            dao.upsertStock(st)
                            updatedRecords++
                        }
                        overwrittenByRemote[st.id] = incMs
                    }
                }
            }

            // 3. Mixed boxes LWW + tombstone
            root.getAsJsonArray("mixedBoxes")?.forEach { el ->
                val o = el.asJsonObject
                val boxId = o.str("boxId").ifBlank { o.str("id") }.trim()
                if (boxId.isNotEmpty()) {
                    val itemsEl = o.get("items") ?: JsonArray()
                    val createdAt = o.str("createdAt").ifBlank { WarehouseBusinessLogic.isoNow() }
                    val updatedAt = o.str("updatedAt").ifBlank { createdAt }
                    val incMs = max(parseIsoMillis(updatedAt), parseIsoMillis(createdAt))
                    val tomb = tombMap["mixed_box|$boxId"]
                    if (tomb != null) {
                        if (incMs <= parseIsoMillis(tomb.deletedAt)) return@forEach
                        clearTombstone("mixed_box", boxId)
                        tombMap.remove("mixed_box|$boxId")
                        tombChanged++
                    }
                    val entity = MixedBoxEntity(
                        boxId = boxId,
                        boxNumber = o.str("boxNumber").ifBlank { boxId },
                        warehouse = o.str("warehouse").ifBlank { "zgornje" },
                        shelf = o.str("shelf").ifBlank { "Brez lokacije" },
                        notes = o.str("notes"),
                        totalItems = o.int("totalItems", 0),
                        itemsJson = gson.toJson(itemsEl),
                        createdAt = createdAt,
                        updatedAt = updatedAt
                    )
                    val existing = dao.getMixedBox(boxId)
                    if (existing == null) {
                        dao.upsertMixedBox(entity)
                        mixedCount++
                    } else {
                        val exMs = parseIsoMillis(existing.updatedAt)
                        if (incMs > exMs || (incMs == exMs && existing != entity)) {
                            dao.upsertMixedBox(entity)
                            mixedCount++
                        }
                    }
                }
            }

            // 4. Replenishment list merge (ujemanje po syncUid brez trkov lokalnih ID-jev!)
            root.getAsJsonArray("replenishmentList")?.forEach { el ->
                val o = el.asJsonObject
                val sku = o.str("sku").trim()
                if (sku.isNotEmpty()) {
                    val incStatus = o.str("status").ifBlank { "pending" }
                    val incCreated = o.str("createdAt").ifBlank { WarehouseBusinessLogic.isoNow() }
                    val incCompletedAt = o.strOrNull("completedAt")
                    val targetShelf = o.str("targetShelf").ifBlank { "Prodajne police" }
                    val syncUid = WarehouseBusinessLogic.canonicalRepSyncUid(o.str("syncUid"), sku, targetShelf, incCreated)
                    val repMs = max(parseIsoMillis(incCreated), parseIsoMillis(incCompletedAt.orEmpty()))

                    val artTombMs = tombMap["article|$sku"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                    val repTombMs = tombMap["replenishment|$syncUid"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                    val effTombMs = max(artTombMs, repTombMs)
                    if (effTombMs > 0L && repMs <= effTombMs) return@forEach
                    if (repTombMs > 0L && repMs > repTombMs && (artTombMs == 0L || repMs > artTombMs)) {
                        clearTombstone("replenishment", syncUid)
                        tombMap.remove("replenishment|$syncUid")
                        tombChanged++
                    }

                    val existing = dao.getReplenishmentBySyncUid(syncUid)
                        ?: dao.getReplenishmentsForSku(sku).firstOrNull { it.targetShelf == targetShelf && it.createdAt == incCreated }

                    val entity = ReplenishmentEntity(
                        id = existing?.id ?: 0L,
                        sku = sku,
                        name = o.str("name").ifBlank { "Artikel $sku" },
                        neededQty = max(1, o.int("neededQty", 1)),
                        currentShelfQty = max(0, o.int("currentShelfQty", 0)),
                        targetShelf = targetShelf,
                        warehouse = o.str("sourceWarehouse").ifBlank { o.str("warehouse").ifBlank { "zgornje" } },
                        sourceLocation = o.str("sourceLocation").ifBlank { "Ni zaloge v skladišču" },
                        boxId = o.strOrNull("boxId"),
                        status = incStatus,
                        transferredQty = o.int("transferredQty", 0),
                        createdAt = incCreated,
                        completedAt = incCompletedAt,
                        syncUid = syncUid
                    )
                    if (existing == null) {
                        dao.upsertReplenishment(entity)
                        repCount++
                    } else if (incStatus == "completed" && existing.status != "completed") {
                        dao.upsertReplenishment(entity)
                        repCount++
                    } else if (existing.status != "completed") {
                        val incMs = parseIsoMillis(incCreated)
                        val exMs = parseIsoMillis(existing.createdAt)
                        val differs = existing.syncUid != syncUid ||
                            existing.neededQty != entity.neededQty ||
                            existing.sourceLocation != entity.sourceLocation
                        if (incMs > exMs || (incMs == exMs && differs)) {
                            dao.upsertReplenishment(entity)
                            repCount++
                        }
                    }
                }
            }

            // 4b. Receiving sessions merge (združevanje vnosov po ID + končana seja zmaga nad aktivno)
            val initMapType = object : TypeToken<MutableMap<String, MutableMap<Int, Int>>>() {}.type
            val recEntriesType = object : TypeToken<List<ReceivingEntry>>() {}.type
            root.getAsJsonArray("receivingSessions")?.forEach { el ->
                val o = el.asJsonObject
                val rsId = o.str("id").trim()
                if (rsId.isNotEmpty()) {
                    val incActive = o.bool("active", false)
                    val incBoxes = max(0, o.int("totalBoxes", 0))
                    val incStarted = o.str("startedAt").ifBlank { WarehouseBusinessLogic.isoNow() }
                    val incFinished = o.strOrNull("finishedAt")
                    val recMs = max(parseIsoMillis(incStarted), parseIsoMillis(incFinished.orEmpty()))

                    val tomb = tombMap["receiving_session|$rsId"]
                    if (tomb != null) {
                        if (recMs <= parseIsoMillis(tomb.deletedAt)) return@forEach
                        clearTombstone("receiving_session", rsId)
                        tombMap.remove("receiving_session|$rsId")
                        tombChanged++
                    }

                    val initJson = o.str("initialStockJson").ifBlank {
                        o.get("initialStock")?.let { gson.toJson(it) } ?: "{}"
                    }
                    val entJson = o.str("entriesJson").ifBlank {
                        o.get("entries")?.let { gson.toJson(it) } ?: "[]"
                    }
                    val incName = o.str("name").ifBlank { "Prevzem" }
                    val incWh = o.str("warehouse").ifBlank { "all" }
                    val ex = dao.getReceivingSessionById(rsId)

                    if (ex == null) {
                        dao.upsertReceivingSession(
                            ReceivingSessionEntity(
                                id = rsId,
                                name = incName,
                                warehouse = incWh,
                                active = incActive,
                                startedAt = incStarted,
                                finishedAt = incFinished,
                                initialStockJson = initJson,
                                entriesJson = entJson,
                                totalBoxes = incBoxes,
                                uniqueSkusCount = max(0, o.int("uniqueSkusCount", 0)),
                                totalCompletedSets = max(0, o.int("totalCompletedSets", 0)),
                                incompleteItemsCount = max(0, o.int("incompleteItemsCount", 0))
                            )
                        )
                        recCount++
                    } else {
                        val exEntries = runCatching { gson.fromJson<List<ReceivingEntry>>(ex.entriesJson, recEntriesType) }.getOrNull().orEmpty()
                        val inEntries = runCatching { gson.fromJson<List<ReceivingEntry>>(entJson, recEntriesType) }.getOrNull().orEmpty()
                        val mergedMap = linkedMapOf<String, ReceivingEntry>()
                        for (ent in exEntries + inEntries) {
                            val ek = ent.id.ifBlank { "${ent.timestamp}|${ent.sku}|${ent.boxNum}|${ent.shelf}|${ent.count}" }
                            if (!mergedMap.containsKey(ek)) mergedMap[ek] = ent
                        }
                        val mergedEntries = mergedMap.values.sortedBy { it.timestamp }
                        val exInit: MutableMap<String, MutableMap<Int, Int>> =
                            runCatching { gson.fromJson<MutableMap<String, MutableMap<Int, Int>>>(ex.initialStockJson, initMapType) }
                                .getOrNull() ?: mutableMapOf()
                        val inInit: Map<String, MutableMap<Int, Int>> =
                            runCatching { gson.fromJson<Map<String, MutableMap<Int, Int>>>(initJson, initMapType) }
                                .getOrNull().orEmpty()
                        for ((kSku, bMap) in inInit) {
                            if (!exInit.containsKey(kSku)) exInit[kSku] = bMap
                        }

                        val mergedActive = ex.active && incActive
                        val mergedFinished = if (!incActive && incFinished != null) incFinished else (ex.finishedAt ?: incFinished)
                        val mergedEntJson = gson.toJson(mergedEntries)
                        val mergedInitJson = gson.toJson(exInit)
                        val calcBoxes = mergedEntries.sumOf { max(0, it.count) }
                        val calcSkus = mergedEntries.map { it.sku.trim() }.filter { it.isNotEmpty() }.distinct().size
                        val mergedBoxes = max(calcBoxes, max(incBoxes, ex.totalBoxes))
                        val mergedSkus = max(calcSkus, max(o.int("uniqueSkusCount", 0), ex.uniqueSkusCount))
                        val mergedComp = if (!incActive && ex.active) max(0, o.int("totalCompletedSets", 0)) else max(ex.totalCompletedSets, o.int("totalCompletedSets", 0))
                        val mergedInc = if (!incActive && ex.active) max(0, o.int("incompleteItemsCount", 0)) else max(ex.incompleteItemsCount, o.int("incompleteItemsCount", 0))

                        val differs = mergedActive != ex.active ||
                            (ex.finishedAt ?: "") != (mergedFinished ?: "") ||
                            mergedEntries.size != exEntries.size ||
                            mergedInitJson != ex.initialStockJson ||
                            mergedBoxes != ex.totalBoxes ||
                            (incWh != ex.warehouse && mergedActive)
                        if (differs) {
                            dao.upsertReceivingSession(
                                ReceivingSessionEntity(
                                    id = rsId,
                                    name = if (incName != "Prevzem") incName else ex.name,
                                    warehouse = incWh,
                                    active = mergedActive,
                                    startedAt = ex.startedAt,
                                    finishedAt = mergedFinished,
                                    initialStockJson = mergedInitJson,
                                    entriesJson = mergedEntJson,
                                    totalBoxes = mergedBoxes,
                                    uniqueSkusCount = mergedSkus,
                                    totalCompletedSets = mergedComp,
                                    incompleteItemsCount = mergedInc
                                )
                            )
                            recCount++
                        }
                    }
                }
            }

            // 4c. Article Barcodes merge (LWW po createdAt + tombstone)
            root.getAsJsonArray("barcodes")?.forEach { el ->
                val o = el.asJsonObject
                val code = o.str("barcode").trim()
                val sku = o.str("sku").trim()
                if (code.isNotEmpty() && sku.isNotEmpty()) {
                    val created = o.str("createdAt").ifBlank { WarehouseBusinessLogic.isoNow() }
                    val bcMs = parseIsoMillis(created)
                    val artTombMs = tombMap["article|$sku"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                    val bcTombMs = tombMap["barcode|$code"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                    val effTombMs = max(artTombMs, bcTombMs)
                    if (effTombMs > 0L && bcMs <= effTombMs) return@forEach
                    if (bcTombMs > 0L && bcMs > bcTombMs && (artTombMs == 0L || bcMs > artTombMs)) {
                        clearTombstone("barcode", code)
                        tombMap.remove("barcode|$code")
                        tombChanged++
                    }

                    val entity = ArticleBarcodeEntity(
                        barcode = code,
                        sku = sku,
                        boxNum = max(1, o.int("boxNum", 1)),
                        label = o.str("label"),
                        createdAt = created
                    )
                    val existing = dao.getBarcode(code)
                    if (existing == null) {
                        dao.upsertBarcode(entity)
                        bcCount++
                    } else {
                        val exMs = parseIsoMillis(existing.createdAt)
                        val differs = existing.sku != entity.sku || existing.boxNum != entity.boxNum || existing.label != entity.label
                        if (bcMs > exMs || (bcMs == exMs && differs)) {
                            dao.upsertBarcode(entity)
                            bcCount++
                        }
                    }
                }
            }

            // 5. Logs deduplication + varni CRDT delta replay brez dvojnega štetja in brez vstajanja izbrisanega
            val existingFullKeys = existingLogs.mapTo(HashSet()) {
                "${it.timestamp}|${it.sku}|${max(1, it.boxNum)}|${it.shelf}|${it.changeType}|${it.changeAmount}|${it.deviceId}"
            }
            val existingLegacyKeys = existingLogs.mapTo(HashSet()) { "${it.timestamp}_${it.sku}_${it.changeType}" }
            for (o in parsedIncomingLogs) {
                val ts = o.str("timestamp")
                if (ts.isNotEmpty()) {
                    val sku = o.str("sku").trim()
                    val changeType = o.str("changeType").ifBlank { o.str("action").ifBlank { "adjust" } }
                    val delta = if (o.has("delta") && !o.get("delta").isJsonNull) {
                        o.int("delta", 0)
                    } else {
                        o.int("changeAmount", 0)
                    }
                    val bNum = max(1, o.int("boxNum", 1))
                    val shelf = o.str("shelf").ifBlank {
                        val loc = o.str("location")
                        if (loc.contains("➔")) "" else loc
                    }
                    val devId = o.str("deviceId")
                    val fullKey = "${ts}|${sku}|${bNum}|${shelf}|${changeType}|${delta}|${devId}"
                    val legacyKey = "${ts}_${sku}_${changeType}"
                    val alreadyExists = existingFullKeys.contains(fullKey) ||
                        (existingLegacyKeys.contains(legacyKey) && shelf.isEmpty())
                    if (!alreadyExists) {
                        existingFullKeys.add(fullKey)
                        dao.insertLog(
                            MovementLogEntity(
                                sku = sku,
                                itemName = o.str("itemName").ifBlank { sku },
                                boxNum = bNum,
                                shelf = shelf,
                                changeType = changeType,
                                changeAmount = delta,
                                resultingQty = o.int("resultingQty", 0),
                                note = o.str("note"),
                                deviceId = devId,
                                timestamp = ts
                            )
                        )
                        addedLogs++

                        if (delta != 0 && sku.isNotEmpty() && shelf.isNotEmpty() &&
                            !shelf.contains("➔") && changeType in listOf("in", "out")
                        ) {
                            val stockId = WarehouseBusinessLogic.buildStockId(sku, bNum, shelf)
                            val logMs = parseIsoMillis(ts)
                            val artTombMs = tombMap["article|$sku"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                            val stkTombMs = tombMap["stock_location|$stockId"]?.let { parseIsoMillis(it.deletedAt) } ?: 0L
                            if (max(artTombMs, stkTombMs) > 0L && logMs <= max(artTombMs, stkTombMs)) {
                                continue
                            }

                            val overwrittenAt = overwrittenByRemote[stockId]
                            val lastAdjustAt = latestAdjustByStock[stockId] ?: 0L
                            val alreadyInRemoteSnapshot = overwrittenAt != null && logMs <= overwrittenAt + 2000L
                            val supersededByAudit = lastAdjustAt > 0L && logMs < lastAdjustAt

                            if (!alreadyInRemoteSnapshot && !supersededByAudit) {
                                val curr = dao.getStockById(stockId)
                                if (curr != null) {
                                    val convTs = WarehouseBusinessLogic.formatIsoMillis(
                                        max(parseIsoMillis(WarehouseBusinessLogic.isoNow()), max(parseIsoMillis(curr.lastUpdated), logMs)) + 1L
                                    )
                                    dao.upsertStock(
                                        curr.copy(
                                            count = max(0, curr.count + delta),
                                            lastUpdated = convTs
                                        )
                                    )
                                    updatedRecords++
                                }
                            }
                        }
                    }
                }
            }
        }

        val totalChanges = addedArticles + updatedRecords + deletedRecords + tombChanged +
            addedLogs + mixedCount + repCount + whCount + recCount + bcCount
        if (totalChanges > 0) {
            _syncHeader.value = prefs.bumpMutationVersion()
            if (!fromCloudSync) {
                onExternalMergeForCloud?.invoke()
            }
        }
        return SyncMergeResult(
            addedArticles = addedArticles,
            updatedRecords = updatedRecords + bcCount,
            deletedRecords = deletedRecords,
            addedLogs = addedLogs,
            mixedBoxes = mixedCount,
            replenishments = repCount
        )
    }

    private fun toMixedBoxModel(e: MixedBoxEntity): MixedBoxWithItems {
        val listType = object : TypeToken<List<Map<String, Any?>>>() {}.type
        val rawItems: List<Map<String, Any?>> =
            runCatching { gson.fromJson<List<Map<String, Any?>>>(e.itemsJson, listType) }.getOrNull().orEmpty()
        val parsedItems = rawItems.mapNotNull { m ->
            val sku = m["sku"]?.toString()?.trim().orEmpty()
            if (sku.isEmpty()) return@mapNotNull null
            val name = m["name"]?.toString()?.takeIf { it.isNotBlank() } ?: "Artikel $sku"
            val qtyNum = (m["qty"] as? Number)?.toInt()
                ?: (m["quantity"] as? Number)?.toInt()
                ?: (m["count"] as? Number)?.toInt()
                ?: 1
            MixedBoxItem(sku = sku, name = name, qty = max(1, qtyNum))
        }
        return MixedBoxWithItems(
            boxId = e.boxId,
            boxNumber = e.boxNumber,
            warehouse = e.warehouse,
            shelf = e.shelf,
            notes = e.notes,
            totalItems = if (e.totalItems > 0) e.totalItems else parsedItems.sumOf { it.qty },
            items = parsedItems,
            createdAt = e.createdAt,
            updatedAt = e.updatedAt
        )
    }

    private fun toReceivingModel(e: ReceivingSessionEntity): ReceivingSessionModel {
        val initType = object : TypeToken<Map<String, Map<Int, Int>>>() {}.type
        val entriesType = object : TypeToken<List<ReceivingEntry>>() {}.type
        val initMap: Map<String, Map<Int, Int>> =
            runCatching { gson.fromJson<Map<String, Map<Int, Int>>>(e.initialStockJson, initType) }.getOrNull().orEmpty()
        val entries: List<ReceivingEntry> =
            runCatching { gson.fromJson<List<ReceivingEntry>>(e.entriesJson, entriesType) }.getOrNull().orEmpty()
        return ReceivingSessionModel(
            id = e.id,
            name = e.name,
            warehouse = e.warehouse,
            active = e.active,
            startedAt = e.startedAt,
            finishedAt = e.finishedAt,
            initialStock = initMap,
            entries = entries,
            totalBoxes = e.totalBoxes,
            uniqueSkusCount = e.uniqueSkusCount,
            totalCompletedSets = e.totalCompletedSets,
            incompleteItemsCount = e.incompleteItemsCount
        )
    }

    private fun notifyMutated() {
        val next = prefs.bumpMutationVersion()
        _syncHeader.value = next
        onDatabaseMutated?.invoke(next)
    }

    private fun JsonObject.str(key: String): String {
        val el: JsonElement? = get(key)
        return if (el == null || el.isJsonNull) "" else runCatching { el.asString }.getOrDefault("")
    }

    private fun JsonObject.strOrNull(key: String): String? {
        val el = get(key)
        return if (el == null || el.isJsonNull) null else runCatching { el.asString }.getOrNull()
    }

    private fun JsonObject.int(key: String, default: Int): Int {
        val el = get(key)
        return if (el == null || el.isJsonNull) default else runCatching { el.asInt }.getOrDefault(default)
    }

    private fun JsonObject.long(key: String, default: Long): Long {
        val el = get(key)
        return if (el == null || el.isJsonNull) default else runCatching { el.asLong }.getOrDefault(default)
    }

    private fun JsonObject.bool(key: String, default: Boolean): Boolean {
        val el = get(key)
        return if (el == null || el.isJsonNull) default else runCatching { el.asBoolean }.getOrDefault(default)
    }

    companion object {
        fun parseIsoMillis(iso: String): Long {
            if (iso.isBlank()) return 0L
            return try {
                val clean = iso.replace("Z", "")
                val parser = SimpleDateFormat(
                    if (clean.contains(".")) "yyyy-MM-dd'T'HH:mm:ss.SSS" else "yyyy-MM-dd'T'HH:mm:ss",
                    Locale.US
                )
                parser.timeZone = TimeZone.getTimeZone("UTC")
                parser.parse(clean)?.time ?: 0L
            } catch (_: Exception) {
                0L
            }
        }
    }
}
