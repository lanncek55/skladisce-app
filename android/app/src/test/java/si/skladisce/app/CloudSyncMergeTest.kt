package si.skladisce.app

import android.content.SharedPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import si.skladisce.app.cloud.CloudApiClient
import si.skladisce.app.data.SyncPrefs
import si.skladisce.app.data.WarehouseRepository
import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.data.db.ArticleEntity
import si.skladisce.app.data.db.MixedBoxEntity
import si.skladisce.app.data.db.MovementLogEntity
import si.skladisce.app.data.db.ReceivingSessionEntity
import si.skladisce.app.data.db.ReplenishmentEntity
import si.skladisce.app.data.db.StockLocationEntity
import si.skladisce.app.data.db.WarehouseDao
import si.skladisce.app.data.db.WarehouseEntity

class CloudSyncMergeTest {

    @Test
    fun `validateAndNormalizeServerUrl enforces HTTPS on remote hosts and allows localhost HTTP`() {
        assertEquals(
            "https://domena.si/skladisce",
            CloudApiClient.validateAndNormalizeServerUrl("https://domena.si/skladisce/")
        )
        assertEquals(
            "https://skladisce.domena.si/portal",
            CloudApiClient.validateAndNormalizeServerUrl("skladisce.domena.si/portal/api.php")
        )
        assertEquals(
            "http://127.0.0.1:18787",
            CloudApiClient.validateAndNormalizeServerUrl("http://127.0.0.1:18787/")
        )

        var rejectedCleartext = false
        try {
            CloudApiClient.validateAndNormalizeServerUrl("http://domena.si/skladisce")
        } catch (_: IllegalArgumentException) {
            rejectedCleartext = true
        }
        assertTrue(rejectedCleartext)
    }

    @Test
    fun `pulling newer remote dispatch snapshot and its log does not double count stock`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3650044", "Miza ASTRUP", lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertStock(
            StockLocationEntity(
                id = "3650044_b1_Regal M-01",
                sku = "3650044",
                boxNum = 1,
                shelf = "Regal M-01",
                warehouse = "spodnje",
                count = 4,
                isPrimary = true,
                lastUpdated = "2026-12-01T08:00:00.000Z"
            )
        )

        // Strežnik je opravil spletno izdajo (-2) in posodobil zalogo na 2 ter dodal 'out' log ob 09:00
        val serverPayload = """
            {
              "version": 2,
              "articles": [
                {"sku":"3650044","name":"Miza ASTRUP","boxTotal":1,"lastUpdated":"2026-12-01T08:00:00.000Z"}
              ],
              "stockLocations": [
                {"id":"3650044_b1_Regal M-01","sku":"3650044","boxNum":1,"shelf":"Regal M-01","warehouse":"spodnje","count":2,"isPrimary":true,"lastUpdated":"2026-12-01T09:00:00.000Z"}
              ],
              "logs": [
                {"sku":"3650044","itemName":"Miza ASTRUP","boxNum":1,"shelf":"Regal M-01","changeType":"out","changeAmount":-2,"resultingQty":2,"note":"Spletna izdaja","deviceId":"WEB:ana","timestamp":"2026-12-01T09:00:00.000Z"}
              ]
            }
        """.trimIndent()

        val res = repo.mergeSyncPayloadJson(serverPayload, fromCloudSync = true)
        assertEquals(2, dao.getStockById("3650044_b1_Regal M-01")?.count)
        assertEquals(1, res.addedLogs)

        // Ponovna sinhronizacija istega paketa mora biti popolnoma idempotentna
        val res2 = repo.mergeSyncPayloadJson(serverPayload, fromCloudSync = true)
        assertEquals(2, dao.getStockById("3650044_b1_Regal M-01")?.count)
        assertEquals(0, res2.addedLogs)
    }

    @Test
    fun `older offline delta is not replayed if location has newer physical audit`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3670619", "DIVERSES", lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertStock(
            StockLocationEntity(
                id = "3670619_b1_Regal D-01",
                sku = "3670619",
                boxNum = 1,
                shelf = "Regal D-01",
                warehouse = "zgornje",
                count = 10,
                isPrimary = true,
                lastUpdated = "2026-12-01T10:00:00.000Z"
            )
        )
        dao.insertLog(
            MovementLogEntity(
                sku = "3670619",
                itemName = "DIVERSES",
                boxNum = 1,
                shelf = "Regal D-01",
                changeType = "adjust",
                changeAmount = 2,
                resultingQty = 10,
                note = "Inventura (splet)",
                deviceId = "WEB:admin",
                timestamp = "2026-12-01T10:00:00.000Z"
            )
        )

        // Star pred-inventurni offline log (+5 ob 09:30) naj se zapiše v zgodovino, NE sme pa pokvariti inventurne vrednosti 10
        val payloadWithOldLog = """
            {
              "version": 2,
              "stockLocations": [
                {"id":"3670619_b1_Regal D-01","sku":"3670619","boxNum":1,"shelf":"Regal D-01","warehouse":"zgornje","count":13,"isPrimary":true,"lastUpdated":"2026-12-01T09:30:00.000Z"}
              ],
              "logs": [
                {"sku":"3670619","itemName":"DIVERSES","boxNum":1,"shelf":"Regal D-01","changeType":"in","changeAmount":5,"resultingQty":13,"note":"Stari vnos","deviceId":"a1b2","timestamp":"2026-12-01T09:30:00.000Z"}
              ]
            }
        """.trimIndent()

        val res = repo.mergeSyncPayloadJson(payloadWithOldLog, fromCloudSync = true)
        assertEquals(1, res.addedLogs)
        assertEquals(10, dao.getStockById("3670619_b1_Regal D-01")?.count)
    }

    @Test
    fun `unseen newer delta from another device is replayed cleanly when snapshot is older`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3640200", "Fotelj HVILSTED", lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertStock(
            StockLocationEntity(
                id = "3640200_b1_Regal F-01",
                sku = "3640200",
                boxNum = 1,
                shelf = "Regal F-01",
                warehouse = "spodnje",
                count = 5,
                isPrimary = true,
                lastUpdated = "2026-12-01T10:00:00.000Z"
            )
        )

        val payload = """
            {
              "version": 2,
              "stockLocations": [
                {"id":"3640200_b1_Regal F-01","sku":"3640200","boxNum":1,"shelf":"Regal F-01","warehouse":"spodnje","count":3,"isPrimary":true,"lastUpdated":"2026-12-01T09:50:00.000Z"}
              ],
              "logs": [
                {"sku":"3640200","itemName":"Fotelj HVILSTED","boxNum":1,"shelf":"Regal F-01","changeType":"in","changeAmount":3,"resultingQty":6,"note":"Naknadni prevzem","deviceId":"dev2","timestamp":"2026-12-01T10:05:00.000Z"}
              ]
            }
        """.trimIndent()

        repo.mergeSyncPayloadJson(payload, fromCloudSync = true)
        assertEquals(8, dao.getStockById("3640200_b1_Regal F-01")?.count)
    }

    @Test
    fun `pairing barcode saves mapping and sync round trip merges barcodes via LWW`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3618930", "Predalnik LIMFJORDEN", boxTotal = 2, lastUpdated = "2026-12-01T08:00:00.000Z"))
        repo.pairBarcode("5709386189301", "3618930", boxNum = 2, label = "Škatla 2")

        val paired = repo.findBarcode("5709386189301")
        assertEquals("3618930", paired?.sku)
        assertEquals(2, paired?.boxNum)

        val remotePayload = """
            {
              "version": 2,
              "barcodes": [
                {"barcode":"5709386189999","sku":"3618930","boxNum":1,"label":"Zunanja nalepka","createdAt":"2026-12-02T09:00:00.000Z"}
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(remotePayload, fromCloudSync = true)
        assertEquals(2, dao.getAllBarcodes().size)
        assertEquals("3618930", repo.findBarcode("5709386189999")?.sku)
    }

    @Test
    fun `multiple barcodes from different production batches map cleanly to identical sku and box`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3618930", "Predalnik LIMFJORDEN", boxTotal = 2, lastUpdated = "2026-12-01T08:00:00.000Z"))

        repo.pairBarcode("5708294000001", "3618930", boxNum = 2, label = "Proizvajalec A")
        repo.pairBarcode("5708294888999", "3618930", boxNum = 2, label = "Proizvajalec B")
        repo.pairBarcode("4009999111222", "3618930", boxNum = 2, label = "Nova serija")

        val box2Barcodes = dao.getBarcodesForSku("3618930").filter { it.boxNum == 2 }
        assertEquals(3, box2Barcodes.size)
        assertEquals("3618930", repo.findBarcode("5708294000001")?.sku)
        assertEquals("3618930", repo.findBarcode("5708294888999")?.sku)
        assertEquals("3618930", repo.findBarcode("4009999111222")?.sku)

        // Premik ene kode iz 1/2 na 2/2 ohrani vse ostale kode na tej škatli
        repo.pairBarcode("4009999111222", "3618930", boxNum = 1, label = "Premaknjena")
        assertEquals(1, repo.findBarcode("4009999111222")?.boxNum)
        assertEquals(2, dao.getBarcodesForSku("3618930").count { it.boxNum == 2 })

        // Vse 3 kode se izvozijo v JSON za sinhronizacijo
        val json = repo.exportBackupJson()
        val targetDao = InMemoryWarehouseDao()
        val targetRepo = WarehouseRepository(targetDao, SyncPrefs(InMemorySharedPreferences()))
        val stats = targetRepo.mergeSyncPayloadJson(json, fromCloudSync = true)
        assertEquals(3, stats.addedArticles + stats.updatedRecords + targetDao.getAllBarcodes().size - (stats.addedArticles + stats.updatedRecords))
        assertEquals(3, targetDao.getAllBarcodes().size)
    }

    @Test
    fun `initializeAppDatabase keeps catalog empty without auto demo data`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        repo.initializeAppDatabase()

        assertEquals(0, dao.getArticleCount())
        assertEquals(0, dao.getAllStocks().size)
        assertEquals(0, dao.getAllLogs().size)
        assertEquals(3, dao.getAllWarehouses().size)
        assertTrue(prefs.isInitialSeedDone)
    }

    @Test
    fun `clearAllWarehouseData wipes all data tables preserves default warehouses and tracks wipe timestamp`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)
        repo.initializeAppDatabase()

        dao.upsertArticle(ArticleEntity("3618930", "Predalnik LIMFJORDEN", boxTotal = 2, lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertStock(
            StockLocationEntity(
                id = "3618930_b1_Regal P-04",
                sku = "3618930",
                boxNum = 1,
                shelf = "Regal P-04",
                warehouse = "spodnje",
                count = 4,
                isPrimary = true,
                lastUpdated = "2026-12-01T08:00:00.000Z"
            )
        )
        repo.pairBarcode("5708294361893", "3618930", boxNum = 1, label = "EAN")
        dao.upsertMixedBox(
            MixedBoxEntity(
                boxId = "mb_1",
                boxNumber = "MIX-01",
                warehouse = "zgornje",
                shelf = "Regal M-1",
                notes = "",
                totalItems = 1,
                itemsJson = "[]",
                createdAt = "2026-12-01T08:00:00.000Z",
                updatedAt = "2026-12-01T08:00:00.000Z"
            )
        )
        dao.upsertReplenishment(
            ReplenishmentEntity(
                sku = "3618930",
                name = "Predalnik",
                neededQty = 1,
                currentShelfQty = 0,
                targetShelf = "Police",
                warehouse = "trgovina",
                sourceLocation = "Regal P-04",
                status = "pending",
                createdAt = "2026-12-01T08:00:00.000Z"
            )
        )
        dao.upsertReceivingSession(
            ReceivingSessionEntity(
                id = "rec_1",
                name = "Prevzem",
                warehouse = "spodnje",
                active = true,
                startedAt = "2026-12-01T08:00:00.000Z",
                finishedAt = null,
                initialStockJson = "{}",
                entriesJson = "[]"
            )
        )

        val wipeTs = "2026-12-04T20:00:00.000Z"
        repo.clearAllWarehouseData(wipeTimestamp = wipeTs, notifyRemote = false)

        assertEquals(0, dao.getArticleCount())
        assertEquals(0, dao.getAllStocks().size)
        assertEquals(0, dao.getAllBarcodes().size)
        assertEquals(0, dao.getAllLogs().size)
        assertEquals(0, dao.getAllMixedBoxes().size)
        assertEquals(0, dao.getAllReplenishments().size)
        assertEquals(0, dao.getAllReceivingSessions().size)
        assertEquals(3, dao.getAllWarehouses().size)
        assertEquals(wipeTs, prefs.lastKnownWipeAt)
        assertFalse(prefs.pendingCloudSync)
        assertEquals(0, prefs.pendingCloudCount)
        assertTrue(repo.getCloudSyncPayloadJson().contains("\"clientLastWipeAt\":\"$wipeTs\""))
    }
}

private class InMemorySharedPreferences : SharedPreferences {
    private val map = linkedMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        map[key] as? MutableSet<String> ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val pending = linkedMapOf<String, Any?>()
        private val removals = linkedSetOf<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
        override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
        override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
        override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
        override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
        override fun clear() = apply { clearAll = true }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() {
            if (clearAll) map.clear()
            removals.forEach { map.remove(it) }
            pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }
}

private class InMemoryWarehouseDao : WarehouseDao {
    private val articles = linkedMapOf<String, ArticleEntity>()
    private val stocks = linkedMapOf<String, StockLocationEntity>()
    private val warehouses = linkedMapOf<String, WarehouseEntity>()
    private val mixedBoxes = linkedMapOf<String, MixedBoxEntity>()
    private val reps = linkedMapOf<Long, ReplenishmentEntity>()
    private val logs = mutableListOf<MovementLogEntity>()
    private val receiving = linkedMapOf<String, ReceivingSessionEntity>()
    private val barcodes = linkedMapOf<String, ArticleBarcodeEntity>()
    private var logSeq = 1L
    private var repSeq = 1L

    override fun observeArticles(): Flow<List<ArticleEntity>> = MutableStateFlow(articles.values.toList())
    override fun observeAllStocks(): Flow<List<StockLocationEntity>> = MutableStateFlow(stocks.values.toList())
    override fun observeWarehouses(): Flow<List<WarehouseEntity>> = MutableStateFlow(warehouses.values.toList())
    override fun observeMixedBoxes(): Flow<List<MixedBoxEntity>> = MutableStateFlow(mixedBoxes.values.toList())
    override fun observeReplenishments(): Flow<List<ReplenishmentEntity>> = MutableStateFlow(reps.values.toList())
    override fun observeLogs(): Flow<List<MovementLogEntity>> = MutableStateFlow(logs.toList())
    override fun observeActiveReceivingSession(): Flow<ReceivingSessionEntity?> = MutableStateFlow(receiving.values.firstOrNull { it.active })
    override fun observeArchivedReceivingSessions(): Flow<List<ReceivingSessionEntity>> = MutableStateFlow(receiving.values.filter { !it.active })

    override suspend fun getAllArticles(): List<ArticleEntity> = articles.values.toList()
    override suspend fun getArticle(sku: String): ArticleEntity? = articles[sku]
    override suspend fun getArticleCount(): Int = articles.size
    override suspend fun getAllStocks(): List<StockLocationEntity> = stocks.values.toList()
    override suspend fun getStockById(id: String): StockLocationEntity? = stocks[id]
    override suspend fun getStocksForSku(sku: String): List<StockLocationEntity> = stocks.values.filter { it.sku == sku }
    override suspend fun getStocksForMixedBox(boxId: String): List<StockLocationEntity> = stocks.values.filter { it.boxId == boxId }
    override suspend fun getAllWarehouses(): List<WarehouseEntity> = warehouses.values.toList()
    override suspend fun getAllMixedBoxes(): List<MixedBoxEntity> = mixedBoxes.values.toList()
    override suspend fun getMixedBox(boxId: String): MixedBoxEntity? = mixedBoxes[boxId]
    override suspend fun getAllReplenishments(): List<ReplenishmentEntity> = reps.values.toList()
    override suspend fun getReplenishmentById(id: Long): ReplenishmentEntity? = reps[id]
    override suspend fun getAllLogs(): List<MovementLogEntity> = logs.toList()
    override suspend fun getActiveReceivingSession(): ReceivingSessionEntity? = receiving.values.firstOrNull { it.active }
    override suspend fun getAllReceivingSessions(): List<ReceivingSessionEntity> = receiving.values.toList()
    override suspend fun getReceivingSessionById(id: String): ReceivingSessionEntity? = receiving[id]

    override suspend fun upsertArticle(article: ArticleEntity) { articles[article.sku] = article }
    override suspend fun upsertArticles(articles: List<ArticleEntity>) { articles.forEach { this.articles[it.sku] = it } }
    override suspend fun deleteArticle(sku: String) { articles.remove(sku) }
    override suspend fun clearArticles() { articles.clear() }
    override suspend fun upsertStock(stock: StockLocationEntity) { stocks[stock.id] = stock }
    override suspend fun upsertStocks(stocks: List<StockLocationEntity>) { stocks.forEach { this.stocks[it.id] = it } }
    override suspend fun deleteStockById(id: String) { stocks.remove(id) }
    override suspend fun deleteStocksForSku(sku: String) { stocks.entries.removeIf { it.value.sku == sku } }
    override suspend fun deleteStocksForMixedBox(boxId: String) { stocks.entries.removeIf { it.value.boxId == boxId } }
    override suspend fun clearStocks() { stocks.clear() }
    override suspend fun insertLog(log: MovementLogEntity): Long {
        val id = if (log.id > 0) log.id else logSeq++
        logs.add(log.copy(id = id))
        return id
    }
    override suspend fun insertLogs(logs: List<MovementLogEntity>) { logs.forEach { insertLog(it) } }
    override suspend fun clearLogs() { logs.clear() }
    override suspend fun upsertWarehouse(warehouse: WarehouseEntity) { warehouses[warehouse.id] = warehouse }
    override suspend fun upsertWarehouses(warehouses: List<WarehouseEntity>) { warehouses.forEach { this.warehouses[it.id] = it } }
    override suspend fun deleteWarehouse(id: String) { warehouses.remove(id) }
    override suspend fun upsertMixedBox(box: MixedBoxEntity) { mixedBoxes[box.boxId] = box }
    override suspend fun deleteMixedBox(boxId: String) { mixedBoxes.remove(boxId) }
    override suspend fun clearMixedBoxes() { mixedBoxes.clear() }
    override suspend fun upsertReplenishment(rep: ReplenishmentEntity): Long {
        val id = if (rep.id > 0) rep.id else repSeq++
        reps[id] = rep.copy(id = id)
        return id
    }
    override suspend fun deleteReplenishment(id: Long) { reps.remove(id) }
    override suspend fun clearCompletedReplenishments() { reps.entries.removeIf { it.value.status == "completed" } }
    override suspend fun clearReplenishments() { reps.clear() }
    override suspend fun upsertReceivingSession(session: ReceivingSessionEntity) { receiving[session.id] = session }
    override suspend fun deleteReceivingSession(id: String) { receiving.remove(id) }
    override suspend fun clearReceivingSessions() { receiving.clear() }
    override suspend fun deactivateAllReceivingSessions() {
        receiving.replaceAll { _, v -> v.copy(active = false) }
    }
    override fun observeAllBarcodes(): Flow<List<ArticleBarcodeEntity>> = MutableStateFlow(barcodes.values.toList())
    override suspend fun getAllBarcodes(): List<ArticleBarcodeEntity> = barcodes.values.toList()
    override suspend fun getBarcode(barcode: String): ArticleBarcodeEntity? = barcodes[barcode]
    override suspend fun getBarcodesForSku(sku: String): List<ArticleBarcodeEntity> = barcodes.values.filter { it.sku == sku }
    override suspend fun upsertBarcode(entity: ArticleBarcodeEntity) { barcodes[entity.barcode] = entity }
    override suspend fun deleteBarcode(barcode: String) { barcodes.remove(barcode) }
    override suspend fun deleteBarcodesForSku(sku: String) { barcodes.entries.removeIf { it.value.sku == sku } }
    override suspend fun clearBarcodes() { barcodes.clear() }
    override suspend fun runInTransaction(block: suspend () -> Unit) { block() }
}
