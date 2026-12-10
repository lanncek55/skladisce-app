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
import si.skladisce.app.data.db.TombstoneEntity
import si.skladisce.app.data.db.WarehouseDao
import si.skladisce.app.data.db.WarehouseEntity
import si.skladisce.app.data.model.MixedBoxItem
import si.skladisce.app.data.model.ShelfLocEntry
import si.skladisce.app.data.model.WarehouseBusinessLogic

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

    @Test
    fun `deleteItem creates tombstones and prevents resurrection on sync`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        val oldTs = "2026-12-01T08:00:00.000Z"
        dao.upsertArticle(ArticleEntity("3618930", "Predalnik LIMFJORDEN", boxTotal = 1, lastUpdated = oldTs))
        dao.upsertStock(StockLocationEntity("3618930_b1_Regal P-04", "3618930", 1, "Regal P-04", "spodnje", null, 5, true, oldTs))
        dao.upsertBarcode(ArticleBarcodeEntity("5708294361893", "3618930", 1, "EAN", oldTs))

        repo.deleteItem("3618930")
        assertEquals(null, dao.getArticle("3618930"))
        assertTrue(dao.getAllTombstones().any { it.entityType == "article" && it.entityId == "3618930" })
        assertTrue(dao.getAllTombstones().any { it.entityType == "stock_location" && it.entityId == "3618930_b1_Regal P-04" })
        assertTrue(dao.getAllTombstones().any { it.entityType == "barcode" && it.entityId == "5708294361893" })

        // Strežnik pošlje star posnetek artikla/zaloge/črtne kode pred izbrisom -> NE sme vstati!
        val staleRemotePayload = """
            {
              "version": 2,
              "articles": [{"sku":"3618930","name":"Predalnik LIMFJORDEN","boxTotal":1,"lastUpdated":"$oldTs"}],
              "stockLocations": [{"id":"3618930_b1_Regal P-04","sku":"3618930","boxNum":1,"shelf":"Regal P-04","warehouse":"spodnje","count":5,"isPrimary":true,"lastUpdated":"$oldTs"}],
              "barcodes": [{"barcode":"5708294361893","sku":"3618930","boxNum":1,"label":"EAN","createdAt":"$oldTs"}],
              "logs": [{"sku":"3618930","itemName":"Predalnik","boxNum":1,"shelf":"Regal P-04","changeType":"in","changeAmount":2,"resultingQty":7,"deviceId":"devB","timestamp":"$oldTs"}]
            }
        """.trimIndent()
        val mergeRes = repo.mergeSyncPayloadJson(staleRemotePayload, fromCloudSync = true)
        assertEquals(0, mergeRes.addedArticles)
        assertEquals(null, dao.getArticle("3618930"))
        assertEquals(null, dao.getStockById("3618930_b1_Regal P-04"))
        assertEquals(null, dao.getBarcode("5708294361893"))
    }

    @Test
    fun `recreating previously deleted sku with newer timestamp supersedes tombstone`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertTombstone(TombstoneEntity("article", "3655555", "2026-12-05T10:00:00.000Z", "dev1"))
        dao.upsertTombstone(TombstoneEntity("stock_location", "3655555_b1_Regal A-01", "2026-12-05T10:00:00.000Z", "dev1"))

        val newerRemote = """
            {
              "version": 2,
              "articles": [{"sku":"3655555","name":"Nova komoda","boxTotal":1,"lastUpdated":"2026-12-06T12:00:00.000Z"}],
              "stockLocations": [{"id":"3655555_b1_Regal A-01","sku":"3655555","boxNum":1,"shelf":"Regal A-01","warehouse":"spodnje","count":3,"isPrimary":true,"lastUpdated":"2026-12-06T12:00:00.000Z"}],
              "logs": []
            }
        """.trimIndent()
        val res = repo.mergeSyncPayloadJson(newerRemote, fromCloudSync = true)
        assertEquals(1, res.addedArticles)
        assertEquals("Nova komoda", dao.getArticle("3655555")?.name)
        assertEquals(3, dao.getStockById("3655555_b1_Regal A-01")?.count)
        assertEquals(null, dao.getTombstone("article", "3655555"))
        assertEquals(null, dao.getTombstone("stock_location", "3655555_b1_Regal A-01"))
    }

    @Test
    fun `updateItem tombstones removed shelves and emits adjust barrier so old shelves do not resurrect`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        val oldTs = "2026-12-01T09:00:00.000Z"
        dao.upsertArticle(ArticleEntity("3670001", "Omara VEDDE", boxTotal = 1, lastUpdated = oldTs))
        dao.upsertStock(StockLocationEntity("3670001_b1_Regal Stari", "3670001", 1, "Regal Stari", "spodnje", null, 4, true, oldTs))

        repo.updateItem(
            sku = "3670001",
            name = "Omara VEDDE",
            category = "Omare",
            boxTotal = 1,
            minQuantity = 1,
            shelfCapacity = 0,
            shelfLocation = "",
            categoryType = "furniture",
            primaryWarehouse = "spodnje",
            unit = "kos",
            notes = "",
            boxes = mapOf(1 to listOf(ShelfLocEntry("Regal Novi", 4, isPrimary = true, warehouse = "spodnje")))
        )

        assertEquals(null, dao.getStockById("3670001_b1_Regal Stari"))
        assertEquals(4, dao.getStockById("3670001_b1_Regal Novi")?.count)
        assertTrue(dao.getAllTombstones().any { it.entityType == "stock_location" && it.entityId == "3670001_b1_Regal Stari" })
        assertTrue(dao.getAllLogs().any { it.changeType == "adjust" && it.shelf == "Regal Novi" })

        val staleRemote = """
            {
              "version": 2,
              "stockLocations": [
                {"id":"3670001_b1_Regal Stari","sku":"3670001","boxNum":1,"shelf":"Regal Stari","warehouse":"spodnje","count":4,"isPrimary":true,"lastUpdated":"$oldTs"}
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(staleRemote, fromCloudSync = true)
        assertEquals(null, dao.getStockById("3670001_b1_Regal Stari"))
        assertEquals(4, dao.getStockById("3670001_b1_Regal Novi")?.count)
    }

    @Test
    fun `unpairBarcode creates tombstone and prevents barcode resurrection`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        val oldTs = "2026-12-01T08:00:00.000Z"
        dao.upsertArticle(ArticleEntity("3618930", "Limfjorden", lastUpdated = oldTs))
        dao.upsertBarcode(ArticleBarcodeEntity("5709998887771", "3618930", 1, "EAN", oldTs))

        repo.unpairBarcode("5709998887771")
        assertEquals(null, repo.findBarcode("5709998887771"))

        val staleRemote = """
            {
              "version": 2,
              "barcodes": [
                {"barcode":"5709998887771","sku":"3618930","boxNum":1,"label":"EAN","createdAt":"$oldTs"}
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(staleRemote, fromCloudSync = true)
        assertEquals(null, repo.findBarcode("5709998887771"))
    }

    @Test
    fun `unpackAndDeleteMixedBox tombstones mixed box and stocks without double counting on sync`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        repo.saveMixedBox("105", "zgornje", "M-01", "Mešana", listOf(MixedBoxItem("3610010", "Vzglavnik", 6)))
        val preJson = repo.getSyncPayloadJson()

        repo.unpackAndDeleteMixedBox("105")
        assertEquals(null, dao.getMixedBox("105"))
        assertEquals(0, dao.getStocksForMixedBox("105").size)
        assertEquals(6, dao.getStockById("3610010_b1_M-01")?.count)

        // Ponovna uveljavitev starega posnetka iz druge naprave NE sme vrniti mešane škatle ali podvojiti kosov
        repo.mergeSyncPayloadJson(preJson, fromCloudSync = true)
        assertEquals(null, dao.getMixedBox("105"))
        assertEquals(0, dao.getStocksForMixedBox("105").size)
        assertEquals(6, dao.getStockById("3610010_b1_M-01")?.count)
    }

    @Test
    fun `replenishments match by syncUid without integer id collision and deletions do not resurrect`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3600001", "Izdelek 1", lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertArticle(ArticleEntity("3600002", "Izdelek 2", lastUpdated = "2026-12-01T08:00:00.000Z"))
        repo.addToReplenishment("3600001", shelfCapacity = 5, currentShelfQty = 1, targetShelf = "Police A")
        val localRep = dao.getAllReplenishments().single()
        assertEquals(1L, localRep.id)

        // Oddaljena naprava ima POVSEM DRUG artikel pod id = 1, a z drugačnim syncUid
        val remotePayload = """
            {
              "version": 2,
              "replenishmentList": [
                {"id":1,"syncUid":"rep_web_other_999","sku":"3600002","name":"Izdelek 2","neededQty":3,"currentShelfQty":0,"targetShelf":"Police B","sourceWarehouse":"zgornje","sourceLocation":"R1","status":"pending","transferredQty":0,"createdAt":"2026-12-02T09:00:00.000Z"}
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(remotePayload, fromCloudSync = true)
        assertEquals(2, dao.getAllReplenishments().size)

        // Brisanje lokalne zahteve zabeleži tombstone in je stari paket ne povrne
        val tsBeforeDelete = localRep.createdAt
        repo.removeReplenishmentItem(localRep.id)
        assertEquals(1, dao.getAllReplenishments().size)
        val staleRepPayload = """
            {
              "version": 2,
              "replenishmentList": [
                {"id":1,"syncUid":"${localRep.syncUid}","sku":"3600001","name":"Izdelek 1","neededQty":4,"targetShelf":"Police A","status":"pending","createdAt":"$tsBeforeDelete"}
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(staleRepPayload, fromCloudSync = true)
        assertEquals(1, dao.getAllReplenishments().size)
        assertEquals("3600002", dao.getAllReplenishments().single().sku)
    }

    @Test
    fun `moveStock emits per-shelf out and in logs and infers store warehouse`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertArticle(ArticleEntity("3622222", "Stol", boxTotal = 1, lastUpdated = "2026-12-01T08:00:00.000Z"))
        dao.upsertStock(StockLocationEntity("3622222_b1_Regal Z-1", "3622222", 1, "Regal Z-1", "zgornje", null, 8, true, "2026-12-01T08:00:00.000Z"))

        repo.moveStock("3622222", 1, "Regal Z-1", "TRG-01", 3)

        assertEquals(5, dao.getStockById("3622222_b1_Regal Z-1")?.count)
        val trgLoc = dao.getStockById("3622222_b1_TRG-01")
        assertEquals(3, trgLoc?.count)
        assertEquals("trgovina", trgLoc?.warehouse)
        val moveLogs = dao.getAllLogs().filter { it.sku == "3622222" }
        assertTrue(moveLogs.any { it.changeType == "out" && it.shelf == "Regal Z-1" && it.changeAmount == -3 })
        assertTrue(moveLogs.any { it.changeType == "in" && it.shelf == "TRG-01" && it.changeAmount == 3 })
    }

    @Test
    fun `no-op sync with identical snapshot does not inflate updatedRecords or bump dbVersion`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        val ts = "2026-12-01T10:00:00.000Z"
        dao.upsertArticle(ArticleEntity("3633333", "Miza", lastUpdated = ts))
        dao.upsertStock(StockLocationEntity("3633333_b1_A-01", "3633333", 1, "A-01", "spodnje", null, 5, true, ts))
        val verBefore = prefs.getDbVersion()

        val identicalPayload = """
            {
              "version": 2,
              "articles": [{"sku":"3633333","name":"Miza","category":"Splošno","boxTotal":1,"minQuantity":0,"shelfCapacity":0,"shelfLocation":"","categoryType":"furniture","primaryWarehouse":"","unit":"kos","notes":"","lastUpdated":"$ts"}],
              "stockLocations": [{"id":"3633333_b1_A-01","sku":"3633333","boxNum":1,"shelf":"A-01","warehouse":"spodnje","count":5,"isPrimary":true,"lastUpdated":"$ts"}],
              "logs": []
            }
        """.trimIndent()
        val res = repo.mergeSyncPayloadJson(identicalPayload, fromCloudSync = true)
        assertEquals(0, res.addedArticles)
        assertEquals(0, res.updatedRecords)
        assertEquals(0, res.addedLogs)
        assertEquals(verBefore, prefs.getDbVersion())
    }

    @Test
    fun `receiving session merge unions entries from both devices and finished wins over active`() = runTest {
        val dao = InMemoryWarehouseDao()
        val prefs = SyncPrefs(InMemorySharedPreferences())
        val repo = WarehouseRepository(dao, prefs)

        dao.upsertReceivingSession(
            ReceivingSessionEntity(
                id = "rec_99",
                name = "Prevzem tovornjaka",
                warehouse = "spodnje",
                active = true,
                startedAt = "2026-12-05T08:00:00.000Z",
                entriesJson = """[{"id":"e1","timestamp":"2026-12-05T08:01:00.000Z","sku":"1001","name":"Art 1","boxNum":1,"boxTotal":1,"shelf":"A-1","warehouse":"spodnje","count":2}]""",
                totalBoxes = 2,
                uniqueSkusCount = 1
            )
        )

        val peerPayload = """
            {
              "version": 2,
              "receivingSessions": [
                {
                  "id": "rec_99",
                  "name": "Prevzem tovornjaka",
                  "warehouse": "spodnje",
                  "active": false,
                  "startedAt": "2026-12-05T08:00:00.000Z",
                  "finishedAt": "2026-12-05T09:00:00.000Z",
                  "initialStockJson": "{}",
                  "entriesJson": "[{\"id\":\"e2\",\"timestamp\":\"2026-12-05T08:02:00.000Z\",\"sku\":\"1002\",\"name\":\"Art 2\",\"boxNum\":1,\"boxTotal\":1,\"shelf\":\"B-1\",\"warehouse\":\"spodnje\",\"count\":3}]",
                  "totalBoxes": 3,
                  "uniqueSkusCount": 1
                }
              ]
            }
        """.trimIndent()
        repo.mergeSyncPayloadJson(peerPayload, fromCloudSync = true)

        val merged = dao.getReceivingSessionById("rec_99")!!
        assertFalse(merged.active)
        assertEquals(5, merged.totalBoxes)
        assertEquals(2, merged.uniqueSkusCount)
        assertTrue(merged.entriesJson.contains("\"e1\""))
        assertTrue(merged.entriesJson.contains("\"e2\""))
    }

    @Test
    fun `monotonic isoNow clock offset produces strictly increasing server-aligned timestamps`() {
        WarehouseBusinessLogic.resetClockForTests()
        try {
            WarehouseBusinessLogic.clockOffsetMs = 60_000L
            val t1 = WarehouseBusinessLogic.isoNow()
            val t2 = WarehouseBusinessLogic.isoNow()
            val m1 = WarehouseRepository.parseIsoMillis(t1)
            val m2 = WarehouseRepository.parseIsoMillis(t2)
            assertTrue("Expected strictly increasing timestamps: $m1 vs $m2", m2 > m1)
            assertTrue("Expected server offset applied (+60s)", m1 >= System.currentTimeMillis() + 50_000L)
        } finally {
            WarehouseBusinessLogic.resetClockForTests()
        }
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
    private val tombstones = linkedMapOf<String, TombstoneEntity>()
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
    override suspend fun getReplenishmentsForSku(sku: String): List<ReplenishmentEntity> = reps.values.filter { it.sku == sku }
    override suspend fun getReplenishmentBySyncUid(syncUid: String): ReplenishmentEntity? = reps.values.firstOrNull { it.syncUid == syncUid }
    override suspend fun deleteReplenishmentsForSku(sku: String) { reps.entries.removeIf { it.value.sku == sku } }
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
    override suspend fun getAllTombstones(): List<TombstoneEntity> = tombstones.values.toList()
    override suspend fun getTombstone(entityType: String, entityId: String): TombstoneEntity? =
        tombstones["$entityType|$entityId"]
    override suspend fun upsertTombstone(tombstone: TombstoneEntity) {
        tombstones["${tombstone.entityType}|${tombstone.entityId}"] = tombstone
    }
    override suspend fun deleteTombstone(entityType: String, entityId: String) {
        tombstones.remove("$entityType|$entityId")
    }
    override suspend fun clearTombstones() { tombstones.clear() }
    override suspend fun runInTransaction(block: suspend () -> Unit) { block() }
}
