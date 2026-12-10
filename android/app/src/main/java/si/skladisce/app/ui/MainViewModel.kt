package si.skladisce.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import si.skladisce.app.BuildConfig
import si.skladisce.app.SkladisceApplication
import si.skladisce.app.ble.BleSyncEvent
import si.skladisce.app.ble.BleSyncStatus
import si.skladisce.app.cloud.AppUpdater
import si.skladisce.app.cloud.CloudSyncStatus
import si.skladisce.app.cloud.OtaUpdateUiState
import si.skladisce.app.data.SyncHeaderInfo
import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.data.db.MovementLogEntity
import si.skladisce.app.data.db.ReplenishmentEntity
import si.skladisce.app.data.db.WarehouseEntity
import si.skladisce.app.data.model.AuditBoxChoicePrompt
import si.skladisce.app.data.model.AuditDiffSummary
import si.skladisce.app.data.model.AuditEntry
import si.skladisce.app.data.model.AuditFinishShelfPrompt
import si.skladisce.app.data.model.AuditScanAction
import si.skladisce.app.data.model.AuditScanOutcome
import si.skladisce.app.data.model.AuditSessionLogic
import si.skladisce.app.data.model.AuditWrongShelfPrompt
import si.skladisce.app.data.model.DispatchBoxPick
import si.skladisce.app.data.model.DispatchItemState
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.data.model.MixedBoxItem
import si.skladisce.app.data.model.MixedBoxWithItems
import si.skladisce.app.data.model.MoveStep
import si.skladisce.app.data.model.MoveWorkflowLogic
import si.skladisce.app.data.model.MoveWorkflowState
import si.skladisce.app.data.model.RackMapLogic
import si.skladisce.app.data.model.RackMapSnapshot
import si.skladisce.app.data.model.ReceivingSessionModel
import si.skladisce.app.data.model.ScatteredItem
import si.skladisce.app.data.model.ShelfAuditSummary
import si.skladisce.app.data.model.ShelfLocEntry
import si.skladisce.app.data.model.WarehouseBusinessLogic
import si.skladisce.app.export.PdfReportGenerator
import si.skladisce.app.export.ShelfQrLayoutConfig
import si.skladisce.app.export.ShelfQrLayoutHelper
import si.skladisce.app.scanner.CameraOcrAnalyzer
import si.skladisce.app.scanner.ReceiptItem
import si.skladisce.app.scanner.ReceiptScanResult
import si.skladisce.app.scanner.ScanEvent
import si.skladisce.app.scanner.WarehouseOcrParser
import si.skladisce.app.scanner.WarehouseScanResult
import kotlin.math.max
import kotlin.random.Random

enum class AppTab(val label: String) {
    HOME("Domov"),
    INVENTORY("Zaloga"),
    SCANNER("Kamera"),
    AUDIT("Inventura"),
    RACK_MAP("Zemljevid"),
    REPLENISHMENT("Police"),
    HISTORY("Premiki"),
    SETTINGS("Nastavitve")
}

enum class ScannerMode(val label: String) {
    LOOKUP("Pregled"),
    RECEIVE("Prevzem"),
    MOVE("Premik"),
    AUDIT("Popis"),
    RECEIPT("Račun")
}

sealed class LookupResultState {
    data class ItemFound(
        val item: InventoryItem,
        val scannedBoxNum: Int? = null,
        val barcode: String = ""
    ) : LookupResultState()

    data class ShelfFound(
        val shelfCode: String,
        val displayName: String
    ) : LookupResultState()
}

enum class QuickScannerTarget {
    NONE,
    INVENTORY_SEARCH,
    REPLENISHMENT,
    AUDIT,
    MIXED_BOX_PACK,
    PAIR_BARCODE
}

data class PairBarcodeRequest(
    val prefillBarcode: String = "",
    val prefillSku: String = "",
    val prefillBoxNum: Int = 1
)

data class ActiveScanCardState(
    val sku: String,
    val primarySku: String,
    val secondarySku: String,
    val barcode: String,
    val ocrName: String,
    val nameInput: String,
    val boxCurrent: Int,
    val boxTotal: Int,
    val piecesPerBox: Int,
    val existingItem: InventoryItem?,
    val selectedWarehouse: String,
    val locationInput: String,
    val suggestedShelf: String?,
    val suggestedReason: String?,
    val multiplier: Int = 1,
    val mode: String = "ocr_0",
    val latencyMs: Long = 0L,
    val pairedBarcodeMatch: Boolean = false,
    val pendingPairOnConfirm: Boolean = false
)

data class AddEditModalRequest(
    val existingItem: InventoryItem? = null,
    val prefillSku: String = "",
    val prefillName: String = "",
    val prefillBoxTotal: Int = 1,
    val prefillWarehouse: String = "spodnje",
    val prefillLocation: String = "",
    val prefillBarcodeToPair: String = "",
    val prefillBarcodeBoxNum: Int = 1
)

data class QuickStockChangeRequest(
    val item: InventoryItem,
    val isReceive: Boolean
)

data class ReceiptDispatchUiState(
    val receiptNo: String,
    val receiptDate: String,
    val barcode: String,
    val items: List<DispatchItemState>
) {
    val allCompleted: Boolean get() = items.isNotEmpty() && items.all { it.isAllPicked }
    val pickedCount: Int get() = items.count { it.isAllPicked }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SkladisceApplication
    val repo = app.repository
    val ble = app.bleSyncManager
    val cloud = app.cloudSyncManager
    val feedback = app.feedback

    // Glavni podatkovni tokovi iz Room baze
    val allItems: StateFlow<List<InventoryItem>> = repo.inventoryItems
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val warehouses: StateFlow<List<WarehouseEntity>> = repo.warehouses
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val mixedBoxes: StateFlow<List<MixedBoxWithItems>> = repo.mixedBoxes
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val replenishments: StateFlow<List<ReplenishmentEntity>> = repo.replenishments
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val logs: StateFlow<List<MovementLogEntity>> = repo.logs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeReceivingSession: StateFlow<ReceivingSessionModel?> = repo.activeReceivingSession
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val archivedReceivingSessions: StateFlow<List<ReceivingSessionModel>> = repo.archivedReceivingSessions
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val allBarcodes: StateFlow<List<ArticleBarcodeEntity>> = repo.barcodes
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val syncHeader: StateFlow<SyncHeaderInfo> = repo.syncHeader
    val bleStatus: StateFlow<BleSyncStatus> = ble.status
    val cloudStatus: StateFlow<CloudSyncStatus> = cloud.status

    // Navigacija in sporočila
    private val _startScreen = MutableStateFlow(repo.prefs.startScreen)
    val startScreen: StateFlow<String> = _startScreen.asStateFlow()

    private val _currentTab = MutableStateFlow(
        if (repo.prefs.startScreen == "scanner") AppTab.SCANNER else AppTab.HOME
    )
    val currentTab: StateFlow<AppTab> = _currentTab.asStateFlow()

    private val _scannerMode = MutableStateFlow(ScannerMode.LOOKUP)
    val scannerMode: StateFlow<ScannerMode> = _scannerMode.asStateFlow()

    private val _lookupResult = MutableStateFlow<LookupResultState?>(null)
    val lookupResult: StateFlow<LookupResultState?> = _lookupResult.asStateFlow()

    private val _moveWorkflow = MutableStateFlow(MoveWorkflowState())
    val moveWorkflow: StateFlow<MoveWorkflowState> = _moveWorkflow.asStateFlow()

    private val _showStartReceivingDialog = MutableStateFlow(false)
    val showStartReceivingDialog: StateFlow<Boolean> = _showStartReceivingDialog.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    // Filtri na zavihku Zaloga
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _warehouseFilter = MutableStateFlow("all")
    val warehouseFilter: StateFlow<String> = _warehouseFilter.asStateFlow()

    private val _stockFilter = MutableStateFlow("all") // "all", "low", "incomplete"
    val stockFilter: StateFlow<String> = _stockFilter.asStateFlow()

    private val _categoryFilter = MutableStateFlow("all")
    val categoryFilter: StateFlow<String> = _categoryFilter.asStateFlow()

    val scatteredItems: StateFlow<List<ScatteredItem>> = combine(allItems) { (list) ->
        WarehouseBusinessLogic.findScatteredItems(list)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _shelfQrLayout = MutableStateFlow(loadShelfQrLayout())
    val shelfQrLayout: StateFlow<ShelfQrLayoutConfig> = _shelfQrLayout.asStateFlow()

    val rackMapSnapshot: StateFlow<RackMapSnapshot> = combine(
        allItems,
        allBarcodes,
        _shelfQrLayout
    ) { items, barcodes, layout ->
        RackMapLogic.buildSnapshot(items, barcodes, layout, searchQuery = "")
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        RackMapSnapshot(emptyList(), emptyList(), 0, 0, 0, 0, 0)
    )

    val filteredInventory: StateFlow<List<InventoryItem>> = combine(
        combine(allItems, allBarcodes, ::Pair),
        _searchQuery,
        _warehouseFilter,
        _stockFilter,
        _categoryFilter
    ) { (items, barcodeList), q, wh, stockF, cat ->
        val query = q.trim().lowercase()
        val barcodesBySku = barcodeList.groupBy { it.sku }
        items.filter { item ->
            val matchWh = when (wh) {
                "all" -> true
                "trgovina" -> item.storeQuantity > 0 || item.primaryWarehouse == "trgovina"
                "zgornje" -> item.zgornjeQuantity > 0 || item.primaryWarehouse == "zgornje" || item.categoryType == "soft"
                "spodnje" -> item.spodnjeQuantity > 0 || item.primaryWarehouse == "spodnje" || item.categoryType == "furniture"
                else -> item.breakdown.any { b -> b.locations.any { it.warehouse == wh && it.count > 0 } } || item.primaryWarehouse == wh
            }
            val matchStock = when (stockF) {
                "low" -> item.isLowStock
                "incomplete" -> item.hasIncomplete
                else -> true
            }
            val matchCat = (cat == "all") || item.category.equals(cat, ignoreCase = true)
            val matchQuery = if (query.isEmpty()) true else {
                item.sku.lowercase().contains(query) ||
                    item.name.lowercase().contains(query) ||
                    item.category.lowercase().contains(query) ||
                    item.primaryShelf.lowercase().contains(query) ||
                    item.notes.lowercase().contains(query) ||
                    item.breakdown.any { b -> b.location.lowercase().contains(query) } ||
                    barcodesBySku[item.sku].orEmpty().any { bc -> bc.barcode.lowercase().contains(query) }
            }
            matchWh && matchStock && matchCat && matchQuery
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // Skener (Zavihek Škatle) – privzeto Tap-to-Select Box namesto samodejnega skeniranja
    private val _isAutoScanEnabled = MutableStateFlow(false)
    val isAutoScanEnabled: StateFlow<Boolean> = _isAutoScanEnabled.asStateFlow()

    private val _isStaticScanBusy = MutableStateFlow(false)
    val isStaticScanBusy: StateFlow<Boolean> = _isStaticScanBusy.asStateFlow()

    private val _activeShelfCode = MutableStateFlow(repo.prefs.lastUsedShelf)
    val activeShelfCode: StateFlow<String> = _activeShelfCode.asStateFlow()

    private val _activeScannerWarehouse = MutableStateFlow(repo.prefs.activeScannerWarehouse)
    val activeScannerWarehouse: StateFlow<String> = _activeScannerWarehouse.asStateFlow()

    private val _currentScanResult = MutableStateFlow<ActiveScanCardState?>(null)
    val currentScanResult: StateFlow<ActiveScanCardState?> = _currentScanResult.asStateFlow()

    private val _pendingPairBarcode = MutableStateFlow<String?>(null)
    val pendingPairBarcode: StateFlow<String?> = _pendingPairBarcode.asStateFlow()

    private val _lastScanLatencyMs = MutableStateFlow(0L)
    val lastScanLatencyMs: StateFlow<Long> = _lastScanLatencyMs.asStateFlow()

    private var lastDetectedBoxKey: String = ""
    private var lastDetectedElapsedMs: Long = 0L
    private var lastShelfScannedCode: String = ""
    private var lastShelfScannedElapsedMs: Long = 0L

    // Police & Nabiranje
    private val _repLookupInput = MutableStateFlow("")
    val repLookupInput: StateFlow<String> = _repLookupInput.asStateFlow()

    private val _repHitItem = MutableStateFlow<InventoryItem?>(null)
    val repHitItem: StateFlow<InventoryItem?> = _repHitItem.asStateFlow()

    private val _repListWarehouseFilter = MutableStateFlow("all")
    val repListWarehouseFilter: StateFlow<String> = _repListWarehouseFilter.asStateFlow()

    // Inventura (voden, vztrajen popis z razveljavitvijo in predogledom razlik)
    private val _auditShelfFilter = MutableStateFlow("all")
    val auditShelfFilter: StateFlow<String> = _auditShelfFilter.asStateFlow()

    private val _auditItemFilter = MutableStateFlow("all") // "all", "diff", "uncounted", "matched"
    val auditItemFilter: StateFlow<String> = _auditItemFilter.asStateFlow()

    private val _auditEntries = MutableStateFlow<List<AuditEntry>>(emptyList())
    val auditEntries: StateFlow<List<AuditEntry>> = _auditEntries.asStateFlow()

    private val _auditScanInput = MutableStateFlow("")
    val auditScanInput: StateFlow<String> = _auditScanInput.asStateFlow()

    private val _auditCompletedShelves = MutableStateFlow<Set<String>>(emptySet())
    val auditCompletedShelves: StateFlow<Set<String>> = _auditCompletedShelves.asStateFlow()

    private val _auditUndoStack = MutableStateFlow<List<AuditScanAction>>(emptyList())
    val auditUndoStack: StateFlow<List<AuditScanAction>> = _auditUndoStack.asStateFlow()

    private val _auditLastFeedback = MutableStateFlow<AuditScanAction?>(null)
    val auditLastFeedback: StateFlow<AuditScanAction?> = _auditLastFeedback.asStateFlow()

    private val _auditWrongShelfPrompt = MutableStateFlow<AuditWrongShelfPrompt?>(null)
    val auditWrongShelfPrompt: StateFlow<AuditWrongShelfPrompt?> = _auditWrongShelfPrompt.asStateFlow()

    private val _auditBoxChoicePrompt = MutableStateFlow<AuditBoxChoicePrompt?>(null)
    val auditBoxChoicePrompt: StateFlow<AuditBoxChoicePrompt?> = _auditBoxChoicePrompt.asStateFlow()

    private val _auditFinishShelfPrompt = MutableStateFlow<AuditFinishShelfPrompt?>(null)
    val auditFinishShelfPrompt: StateFlow<AuditFinishShelfPrompt?> = _auditFinishShelfPrompt.asStateFlow()

    private val _auditConfirmApplyOpen = MutableStateFlow(false)
    val auditConfirmApplyOpen: StateFlow<Boolean> = _auditConfirmApplyOpen.asStateFlow()

    private val _auditConfirmResetOpen = MutableStateFlow(false)
    val auditConfirmResetOpen: StateFlow<Boolean> = _auditConfirmResetOpen.asStateFlow()

    val auditShelfSummaries: StateFlow<List<ShelfAuditSummary>> = combine(
        _auditEntries,
        _auditCompletedShelves
    ) { entries, completed ->
        AuditSessionLogic.computeShelfSummaries(entries, completed)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val auditDiffSummary: StateFlow<AuditDiffSummary> = combine(_auditEntries) { (entries) ->
        AuditSessionLogic.computeDiffSummary(entries)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        AuditDiffSummary(emptyList(), 0, 0, hasLargeDiff = false, uncountedCount = 0)
    )

    private var auditDraftRestored: Boolean = false

    // Modalna okna
    private val _addEditModal = MutableStateFlow<AddEditModalRequest?>(null)
    val addEditModal: StateFlow<AddEditModalRequest?> = _addEditModal.asStateFlow()

    private val _quickStockModal = MutableStateFlow<QuickStockChangeRequest?>(null)
    val quickStockModal: StateFlow<QuickStockChangeRequest?> = _quickStockModal.asStateFlow()

    private val _moveStockItem = MutableStateFlow<InventoryItem?>(null)
    val moveStockItem: StateFlow<InventoryItem?> = _moveStockItem.asStateFlow()

    private val _showConsolidationModal = MutableStateFlow(false)
    val showConsolidationModal: StateFlow<Boolean> = _showConsolidationModal.asStateFlow()

    private val _showReceivingBatchModal = MutableStateFlow(false)
    val showReceivingBatchModal: StateFlow<Boolean> = _showReceivingBatchModal.asStateFlow()

    private val _showReceivingArchiveModal = MutableStateFlow(false)
    val showReceivingArchiveModal: StateFlow<Boolean> = _showReceivingArchiveModal.asStateFlow()

    private val _dispatchModal = MutableStateFlow<ReceiptDispatchUiState?>(null)
    val dispatchModal: StateFlow<ReceiptDispatchUiState?> = _dispatchModal.asStateFlow()

    private val _mixedBoxesModalOpen = MutableStateFlow(false)
    val mixedBoxesModalOpen: StateFlow<Boolean> = _mixedBoxesModalOpen.asStateFlow()

    private val _mixedBoxesInitialTab = MutableStateFlow(0)
    val mixedBoxesInitialTab: StateFlow<Int> = _mixedBoxesInitialTab.asStateFlow()

    private val _mixedPackDraftItems = MutableStateFlow<List<MixedBoxItem>>(emptyList())
    val mixedPackDraftItems: StateFlow<List<MixedBoxItem>> = _mixedPackDraftItems.asStateFlow()

    private val _mixedPackPendingSku = MutableStateFlow("")
    val mixedPackPendingSku: StateFlow<String> = _mixedPackPendingSku.asStateFlow()

    private val _showBleModal = MutableStateFlow(false)
    val showBleModal: StateFlow<Boolean> = _showBleModal.asStateFlow()

    private val _showCloudModal = MutableStateFlow(false)
    val showCloudModal: StateFlow<Boolean> = _showCloudModal.asStateFlow()

    private val _pairBarcodeModal = MutableStateFlow<PairBarcodeRequest?>(null)
    val pairBarcodeModal: StateFlow<PairBarcodeRequest?> = _pairBarcodeModal.asStateFlow()

    private val _pairBarcodeScannedCode = MutableStateFlow("")
    val pairBarcodeScannedCode: StateFlow<String> = _pairBarcodeScannedCode.asStateFlow()

    private val _quickScannerTarget = MutableStateFlow(QuickScannerTarget.NONE)
    val quickScannerTarget: StateFlow<QuickScannerTarget> = _quickScannerTarget.asStateFlow()

    private val _quickScannerContinuous = MutableStateFlow(false)
    val quickScannerContinuous: StateFlow<Boolean> = _quickScannerContinuous.asStateFlow()

    private val _pendingBackupImportJson = MutableStateFlow<String?>(null)
    val pendingBackupImportJson: StateFlow<String?> = _pendingBackupImportJson.asStateFlow()

    private val _otaState = MutableStateFlow(OtaUpdateUiState())
    val otaState: StateFlow<OtaUpdateUiState> = _otaState.asStateFlow()

    init {
        viewModelScope.launch {
            ble.events.collectLatest { event ->
                when (event) {
                    is BleSyncEvent.AutoMerged -> {
                        feedback.playSuccessBeep()
                        feedback.vibrateSuccess()
                        showMessage("BLE Mesh: usklajeno z DEV-${event.peerId} (+${event.result.addedArticles} novih)")
                    }
                    is BleSyncEvent.ManualSent -> {
                        feedback.playSuccessBeep()
                        showMessage("Zaloga uspešno poslana preko BLE (${event.bytesSent} B).")
                    }
                    is BleSyncEvent.ManualReceived -> {
                        feedback.playSuccessBeep()
                        feedback.vibrateSuccess()
                        showMessage("BLE prejem zaključen (+${event.result.addedArticles} novih, ${event.result.updatedRecords} posodobljenih).")
                    }
                    is BleSyncEvent.Error -> showMessage(event.message)
                }
            }
        }

        // Samodejno osveži seznam inventure in varno obnovi shranjen osnutek popisa
        viewModelScope.launch {
            allItems.collectLatest { items ->
                if (items.isEmpty()) {
                    auditDraftRestored = true
                    if (_auditEntries.value.isNotEmpty()) {
                        _auditEntries.value = emptyList()
                    }
                    _lookupResult.value = null
                } else {
                    val draftToLoad = if (!auditDraftRestored) repo.prefs.auditDraftJson else null
                    val (merged, meta) = AuditSessionLogic.mergeEntriesWithInventory(
                        items = items,
                        existingEntries = _auditEntries.value,
                        draftJson = draftToLoad
                    )
                    _auditEntries.value = merged
                    if (!auditDraftRestored) {
                        auditDraftRestored = true
                        if (!draftToLoad.isNullOrBlank()) {
                            if (meta.activeShelf != "all") _auditShelfFilter.value = meta.activeShelf
                            if (meta.completedShelves.isNotEmpty()) _auditCompletedShelves.value = meta.completedShelves
                        }
                    }
                    val curLookup = _lookupResult.value
                    if (curLookup is LookupResultState.ItemFound) {
                        val refreshed = items.firstOrNull { it.sku == curLookup.item.sku }
                        if (refreshed != null) {
                            _lookupResult.value = curLookup.copy(item = refreshed)
                        }
                    }
                }
            }
        }

        // Počisti stare prenose in tiho preveri OTA posodobitve ob zagonu
        viewModelScope.launch {
            withContext(Dispatchers.IO) { AppUpdater.cleanupCachedApks(app) }
            delay(4000L)
            if (repo.prefs.isCloudLoggedIn && cloud.isCurrentlyOnline()) {
                checkForAppUpdate(silent = true)
            }
        }
    }

    fun checkForAppUpdate(silent: Boolean = false) {
        val url = repo.prefs.serverUrl
        val tok = repo.prefs.cloudToken
        if (url.isBlank() || tok.isBlank()) {
            if (!silent) showMessage("Najprej se poveži na cPanel strežnik.")
            return
        }
        viewModelScope.launch {
            _otaState.value = _otaState.value.copy(
                isChecking = true,
                errorMessage = null,
                statusMessage = "Preverjam posodobitve na strežniku..."
            )
            runCatching {
                AppUpdater.checkForUpdate(url, tok, BuildConfig.VERSION_CODE)
            }.onSuccess { res ->
                if (!res.hasRelease || res.release == null) {
                    _otaState.value = _otaState.value.copy(
                        isChecking = false,
                        updateAvailable = false,
                        availableRelease = null,
                        statusMessage = "Na strežniku še ni objavljene izdaje APK."
                    )
                    if (!silent) showMessage("Na strežniku še ni objavljenega APK-ja.")
                } else if (res.updateAvailable) {
                    val mbText = String.format(java.util.Locale.US, "%.1f MB", res.release.sizeBytes / 1048576.0)
                    _otaState.value = _otaState.value.copy(
                        isChecking = false,
                        updateAvailable = true,
                        availableRelease = res.release,
                        showPromptDialog = true,
                        statusMessage = "Na voljo: v${res.release.versionName} ($mbText)."
                    )
                } else {
                    _otaState.value = _otaState.value.copy(
                        isChecking = false,
                        updateAvailable = false,
                        availableRelease = res.release,
                        statusMessage = "Aplikacija je posodobljena (v${BuildConfig.VERSION_NAME})."
                    )
                    if (!silent) showMessage("Uporabljaš najnovejšo različico (${BuildConfig.VERSION_NAME}).")
                }
            }.onFailure { err ->
                _otaState.value = _otaState.value.copy(
                    isChecking = false,
                    errorMessage = err.message,
                    statusMessage = err.message ?: "Napaka pri preverjanju posodobitev."
                )
                if (!silent) showMessage("Napaka OTA: ${err.message}")
            }
        }
    }

    fun startAppUpdateDownloadAndInstall() {
        val rel = _otaState.value.availableRelease ?: return
        val existing = _otaState.value.pendingInstallFile
        if (existing != null && existing.exists() && AppUpdater.verifyFileSha256(existing, rel.sha256)) {
            triggerOtaInstall(existing)
            return
        }
        val url = repo.prefs.serverUrl
        val tok = repo.prefs.cloudToken
        if (url.isBlank() || tok.isBlank()) {
            showMessage("Manjka cPanel prijava za prenos.")
            return
        }
        viewModelScope.launch {
            _otaState.value = _otaState.value.copy(
                isDownloading = true,
                downloadProgress = 0,
                errorMessage = null,
                needsUnknownSourcesPermission = false,
                statusMessage = "Prenašam posodobitev v${rel.versionName}..."
            )
            runCatching {
                AppUpdater.downloadAndVerifyApk(app, url, tok, rel) { pct ->
                    _otaState.value = _otaState.value.copy(
                        downloadProgress = pct,
                        statusMessage = "Prenašanje APK: $pct %"
                    )
                }
            }.onSuccess { apkFile ->
                _otaState.value = _otaState.value.copy(
                    isDownloading = false,
                    downloadProgress = 100,
                    pendingInstallFile = apkFile,
                    statusMessage = "Prenos preverjen (SHA-256 OK). Pripravljen za namestitev."
                )
                triggerOtaInstall(apkFile)
            }.onFailure { err ->
                _otaState.value = _otaState.value.copy(
                    isDownloading = false,
                    errorMessage = err.message,
                    statusMessage = err.message ?: "Prenos posodobitve ni uspel."
                )
                showMessage("Prenos OTA ni uspel: ${err.message}")
            }
        }
    }

    private fun triggerOtaInstall(apkFile: java.io.File) {
        val launched = runCatching { AppUpdater.launchApkInstall(app, apkFile) }.getOrDefault(false)
        if (!launched) {
            _otaState.value = _otaState.value.copy(
                needsUnknownSourcesPermission = true,
                statusMessage = "Dovoli 'Namestitev iz neznanih virov', nato znova klikni Namesti."
            )
            showMessage("V nastavitvah dovoli namestitev iz tega vira, nato klikni Namesti.")
        } else {
            _otaState.value = _otaState.value.copy(
                needsUnknownSourcesPermission = false,
                showPromptDialog = false
            )
        }
    }

    fun dismissOtaPrompt() {
        val mandatory = _otaState.value.availableRelease?.mandatory == true
        if (!mandatory) {
            _otaState.value = _otaState.value.copy(showPromptDialog = false)
        }
    }

    fun selectTab(tab: AppTab) {
        _quickScannerTarget.value = QuickScannerTarget.NONE
        if (tab != AppTab.SCANNER) {
            _pendingPairBarcode.value = null
        }
        _currentTab.value = tab
        if (tab == AppTab.AUDIT && _auditEntries.value.isEmpty() && allItems.value.isNotEmpty()) {
            rebuildAuditSession(allItems.value)
        }
    }

    fun setStartScreen(mode: String) {
        val clean = if (mode == "scanner") "scanner" else "home"
        repo.prefs.startScreen = clean
        _startScreen.value = clean
        showMessage(
            if (clean == "scanner") "Ob zagonu se bo odprla Kamera." else "Ob zagonu se bo odprl zaslon Domov."
        )
    }

    fun setScannerMode(mode: ScannerMode) {
        _scannerMode.value = mode
        _pendingPairBarcode.value = null
        _currentScanResult.value = null
        _lookupResult.value = null
        lastDetectedBoxKey = ""
        lastDetectedElapsedMs = 0L
        if (mode == ScannerMode.AUDIT && _auditEntries.value.isEmpty() && allItems.value.isNotEmpty()) {
            rebuildAuditSession(allItems.value)
        }
    }

    fun openScanner(mode: ScannerMode = ScannerMode.LOOKUP, shelfCode: String? = null) {
        setScannerMode(mode)
        if (!shelfCode.isNullOrBlank()) {
            val clean = MoveWorkflowLogic.normalizeShelfCode(shelfCode)
            if (mode == ScannerMode.RECEIVE) {
                _activeShelfCode.value = clean
                repo.prefs.lastUsedShelf = clean
            } else if (mode == ScannerMode.AUDIT) {
                setAuditShelfFilter(clean)
            } else if (mode == ScannerMode.MOVE) {
                _moveWorkflow.value = MoveWorkflowLogic.onShelfScanned(MoveWorkflowState(), clean)
            }
        }
        selectTab(AppTab.SCANNER)
    }

    fun clearLookupResult() {
        _lookupResult.value = null
        lastDetectedBoxKey = ""
        lastDetectedElapsedMs = 0L
    }

    fun openStartReceivingDialog() { _showStartReceivingDialog.value = true }
    fun closeStartReceivingDialog() { _showStartReceivingDialog.value = false }

    fun openInventoryWithFilter(stockFilter: String = "all", query: String = "") {
        _stockFilter.value = stockFilter
        _warehouseFilter.value = "all"
        _categoryFilter.value = "all"
        _searchQuery.value = query
        selectTab(AppTab.INVENTORY)
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun clearMessage() {
        _snackbarMessage.value = null
    }

    // --- ZALOGA & FILTRI ---
    fun setSearchQuery(q: String) { _searchQuery.value = q }
    fun setWarehouseFilter(wh: String) { _warehouseFilter.value = wh }
    fun setStockFilter(f: String) { _stockFilter.value = f }
    fun setCategoryFilter(c: String) { _categoryFilter.value = c }

    fun openAddItemModal(prefill: AddEditModalRequest = AddEditModalRequest()) {
        _addEditModal.value = prefill
    }

    fun openEditItemModal(item: InventoryItem) {
        _addEditModal.value = AddEditModalRequest(existingItem = item)
    }

    fun closeAddEditModal() { _addEditModal.value = null }

    fun saveAddEditItem(
        isEdit: Boolean,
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
        viewModelScope.launch {
            runCatching {
                val modalReq = _addEditModal.value
                if (isEdit) {
                    repo.updateItem(sku, name, category, boxTotal, minQuantity, shelfCapacity, shelfLocation, categoryType, primaryWarehouse, unit, notes, boxes)
                    showMessage("Artikel $sku posodobljen.")
                } else {
                    val merged = repo.addOrMergeItem(sku, name, category, boxTotal, minQuantity, shelfCapacity, shelfLocation, categoryType, primaryWarehouse, unit, notes, boxes)
                    val prefillBc = modalReq?.prefillBarcodeToPair?.trim().orEmpty()
                    if (prefillBc.isNotEmpty()) {
                        repo.pairBarcode(prefillBc, sku, max(1, modalReq?.prefillBarcodeBoxNum ?: 1))
                        showMessage("Artikel $sku shranjen in povezan s črtno kodo $prefillBc.")
                    } else {
                        showMessage(if (merged) "Zaloga združena z obstoječim artiklom $sku." else "Artikel $sku uspešno dodan.")
                    }
                }
                _addEditModal.value = null
                refreshCurrentScanExistingItem()
            }.onFailure { showMessage(it.message ?: "Napaka pri shranjevanju") }
        }
    }

    fun deleteItem(sku: String) {
        viewModelScope.launch {
            runCatching {
                repo.deleteItem(sku)
                _addEditModal.value = null
                showMessage("Artikel $sku izbrisan.")
            }.onFailure { showMessage(it.message ?: "Napaka pri brisanju") }
        }
    }

    fun openQuickStockChange(item: InventoryItem, isReceive: Boolean) {
        _quickStockModal.value = QuickStockChangeRequest(item, isReceive)
    }

    fun closeQuickStockChange() { _quickStockModal.value = null }

    fun confirmQuickStockChange(item: InventoryItem, isReceive: Boolean, boxNum: Int, shelf: String, amount: Int, note: String) {
        viewModelScope.launch {
            runCatching {
                val delta = if (isReceive) max(1, amount) else -max(1, amount)
                val (updated, compBanner) = repo.adjustBoxStock(
                    sku = item.sku,
                    delta = delta,
                    boxNum = boxNum,
                    shelf = shelf,
                    note = note
                )
                _quickStockModal.value = null
                showMessage(compBanner ?: "Zaloga za ${updated.sku} posodobljena (${updated.completeSets} ${updated.unit}).")
            }.onFailure { showMessage(it.message ?: "Napaka pri spremembi zaloge") }
        }
    }

    fun openMoveStock(item: InventoryItem) { _moveStockItem.value = item }
    fun closeMoveStock() { _moveStockItem.value = null }

    fun confirmMoveStock(sku: String, boxNum: Int, fromShelf: String, toShelf: String, amount: Int, note: String) {
        viewModelScope.launch {
            runCatching {
                repo.moveStock(sku, boxNum, fromShelf, toShelf, amount, note)
                _moveStockItem.value = null
                showMessage("Premestitev uspešna ($amount kos: $fromShelf ➔ $toShelf).")
            }.onFailure { showMessage(it.message ?: "Napaka pri premestitvi") }
        }
    }

    fun openConsolidationModal() { _showConsolidationModal.value = true }
    fun closeConsolidationModal() { _showConsolidationModal.value = false }

    fun quickConsolidateItem(sku: String, targetShelf: String) {
        viewModelScope.launch {
            runCatching {
                repo.consolidateItemToShelf(sku, targetShelf)
                showMessage("Škatle artikla $sku združene na regal $targetShelf.")
            }.onFailure { showMessage(it.message ?: "Napaka pri konsolidaciji") }
        }
    }

    // --- PREVZEMNA SEJA ---
    fun startReceivingSession(name: String, warehouse: String) {
        viewModelScope.launch {
            val s = repo.startReceivingSession(name, warehouse)
            showMessage("Prevzem pošiljke \"${s.name}\" je zagnan.")
        }
    }

    fun updateReceivingWarehouse(wh: String) {
        viewModelScope.launch {
            repo.updateReceivingWarehouse(wh)
            if (wh != "all") _activeScannerWarehouse.value = wh
        }
    }

    fun openReceivingBatchModal() { _showReceivingBatchModal.value = true }
    fun closeReceivingBatchModal() { _showReceivingBatchModal.value = false }

    fun finishReceivingSession() {
        viewModelScope.launch {
            val finished = repo.finishReceivingSession()
            _showReceivingBatchModal.value = false
            if (finished != null) {
                showMessage("Pošiljka \"${finished.name}\" zaključena in shranjena v arhiv.")
            }
        }
    }

    fun openReceivingArchiveModal() { _showReceivingArchiveModal.value = true }
    fun closeReceivingArchiveModal() { _showReceivingArchiveModal.value = false }

    fun deleteArchivedReceivingSession(id: String) {
        viewModelScope.launch {
            repo.deleteArchivedReceivingSession(id)
            showMessage("Pošiljka odstranjena iz arhiva.")
        }
    }

    // --- SKENER (Zavihek Škatle + CameraX) ---
    fun toggleAutoScan() {
        _isAutoScanEnabled.value = !_isAutoScanEnabled.value
    }

    fun setActiveScannerWarehouse(wh: String) {
        _activeScannerWarehouse.value = wh
        repo.prefs.activeScannerWarehouse = wh
    }

    fun setManualActiveShelf(shelfRaw: String) {
        val trimmed = shelfRaw.trim()
        if (trimmed.isEmpty()) return
        val parsed = WarehouseOcrParser.parseShelfQR(trimmed)
        _activeShelfCode.value = parsed.code
        repo.prefs.lastUsedShelf = parsed.code
        _currentScanResult.value = _currentScanResult.value?.copy(locationInput = parsed.code)
        feedback.playShelfChime()
        feedback.vibrateShort()
        showMessage("Aktivni regal nastavljen: ${parsed.displayName}")
    }

    fun clearPendingPairBarcode() {
        _pendingPairBarcode.value = null
    }

    fun clearScanResult() {
        _currentScanResult.value = null
        lastDetectedBoxKey = ""
        lastDetectedElapsedMs = 0L
    }

    fun resolveCodeToSkuAndBox(rawCode: String): Pair<String, Int?> {
        val clean = rawCode.trim()
        if (clean.isEmpty()) return "" to null
        val mapped = allBarcodes.value.firstOrNull { it.barcode.equals(clean, ignoreCase = true) }
        return if (mapped != null) mapped.sku to mapped.boxNum else clean to null
    }

    fun onScannerEvent(event: ScanEvent) {
        if (_currentTab.value != AppTab.SCANNER) return

        when (_scannerMode.value) {
            ScannerMode.LOOKUP -> handleLookupScanEvent(event)
            ScannerMode.RECEIVE -> handleReceiveScanEvent(event)
            ScannerMode.MOVE -> handleMoveScanEvent(event)
            ScannerMode.AUDIT -> handleAuditScanEvent(event)
            ScannerMode.RECEIPT -> {
                // V načinu Račun se slikanje sproži s sprožilcem za HD/OCR ali iz galerije.
                if (event is ScanEvent.MixedBox) {
                    feedback.playSuccessBeep()
                    openMixedBoxesModal(tabIndex = 0)
                }
            }
        }
    }

    private fun handleLookupScanEvent(event: ScanEvent) {
        if (_currentScanResult.value != null || _lookupResult.value != null) return

        when (event) {
            is ScanEvent.ShelfQr -> {
                val now = SystemClock.elapsedRealtime()
                if (event.info.code == lastShelfScannedCode && now - lastShelfScannedElapsedMs < 2000L) return
                lastShelfScannedCode = event.info.code
                lastShelfScannedElapsedMs = now
                feedback.playShelfChime()
                feedback.vibrateShort()
                _lookupResult.value = LookupResultState.ShelfFound(event.info.code, event.info.displayName)
            }
            is ScanEvent.MixedBox -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                openMixedBoxesModal(tabIndex = 0)
                showMessage("Zaznana mešana škatla #${event.boxId}")
            }
            is ScanEvent.ProductBarcode -> {
                val now = SystemClock.elapsedRealtime()
                val key = "lk_${event.value}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1200L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(event.value)
                val existing = allItems.value.firstOrNull { it.sku == resolvedSku }
                if (mappedBox == null && existing == null) {
                    if (_pendingPairBarcode.value != event.value) {
                        _pendingPairBarcode.value = event.value
                        feedback.playShelfChime()
                        feedback.vibrateShort()
                    }
                    return
                }
                _pendingPairBarcode.value = null
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                if (existing != null) {
                    _lookupResult.value = LookupResultState.ItemFound(existing, mappedBox, event.value)
                }
            }
            is ScanEvent.BoxOcr -> {
                val now = SystemClock.elapsedRealtime()
                val key = "lk_${event.result.bestSku}_b${event.result.boxCurrent}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1200L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() }
                val existing = allItems.value.firstOrNull { it.sku == event.result.bestSku }
                    ?: event.result.secondarySku.takeIf { it.isNotBlank() }?.let { sec ->
                        allItems.value.firstOrNull { it.sku == sec }
                    }

                if (existing != null) {
                    _pendingPairBarcode.value = null
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                    if (pendingBc != null) {
                        viewModelScope.launch {
                            runCatching {
                                repo.pairBarcode(pendingBc, existing.sku, event.result.boxCurrent)
                                showMessage("🔗 Črtna koda $pendingBc povezana z ${existing.name} (Šk. ${event.result.boxCurrent}/${existing.boxTotal}).")
                            }
                        }
                    }
                    _lookupResult.value = LookupResultState.ItemFound(
                        item = existing,
                        scannedBoxNum = event.result.boxCurrent,
                        barcode = pendingBc ?: event.result.barcode
                    )
                } else {
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                    if (pendingBc != null) {
                        _pendingPairBarcode.value = null
                        openScanResultCard(
                            res = event.result.copy(barcode = pendingBc),
                            latencyMs = event.elapsedMs,
                            autoPairPendingBarcode = pendingBc
                        )
                    } else {
                        openScanResultCard(event.result, event.elapsedMs)
                    }
                }
            }
        }
    }

    private fun handleReceiveScanEvent(event: ScanEvent) {
        if (_currentScanResult.value != null) return

        when (event) {
            is ScanEvent.ShelfQr -> {
                val now = SystemClock.elapsedRealtime()
                if (event.info.code == lastShelfScannedCode && now - lastShelfScannedElapsedMs < 2500L) return
                lastShelfScannedCode = event.info.code
                lastShelfScannedElapsedMs = now
                setManualActiveShelf(event.info.code)
            }
            is ScanEvent.MixedBox -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                openMixedBoxesModal(tabIndex = 0)
                showMessage("Zaznana mešana škatla #${event.boxId}")
            }
            is ScanEvent.ProductBarcode -> {
                val now = SystemClock.elapsedRealtime()
                val key = "${event.value}_b1"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1200L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now
                _lastScanLatencyMs.value = event.elapsedMs

                val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(event.value)
                val directExisting = allItems.value.firstOrNull { it.sku == event.value }

                if (mappedBox == null && directExisting == null) {
                    if (_pendingPairBarcode.value != event.value) {
                        _pendingPairBarcode.value = event.value
                        feedback.playShelfChime()
                        feedback.vibrateShort()
                    }
                    return
                }

                _pendingPairBarcode.value = null
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()

                val primary = if (mappedBox != null) resolvedSku else event.value
                openScanResultCard(
                    WarehouseScanResult(
                        primarySku = primary,
                        barcode = event.value,
                        name = "",
                        boxCurrent = mappedBox ?: 1,
                        boxTotal = 1,
                        mode = "barcode"
                    ),
                    event.elapsedMs
                )
            }
            is ScanEvent.BoxOcr -> {
                val now = SystemClock.elapsedRealtime()
                val key = "${event.result.bestSku}_b${event.result.boxCurrent}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1200L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now
                _lastScanLatencyMs.value = event.elapsedMs
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()

                val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() }
                if (pendingBc != null) {
                    _pendingPairBarcode.value = null
                    openScanResultCard(
                        res = event.result.copy(barcode = pendingBc),
                        latencyMs = event.elapsedMs,
                        autoPairPendingBarcode = pendingBc
                    )
                } else {
                    openScanResultCard(event.result, event.elapsedMs)
                }
            }
        }
    }

    private fun handleMoveScanEvent(event: ScanEvent) {
        val state = _moveWorkflow.value
        if (state.step == MoveStep.CONFIRM) return

        when (event) {
            is ScanEvent.ShelfQr -> {
                val now = SystemClock.elapsedRealtime()
                if (event.info.code == lastShelfScannedCode && now - lastShelfScannedElapsedMs < 1800L) return
                lastShelfScannedCode = event.info.code
                lastShelfScannedElapsedMs = now
                val next = MoveWorkflowLogic.onShelfScanned(state, event.info.code)
                _moveWorkflow.value = next
                if (next.errorHint != null) {
                    feedback.playWarningTone()
                    feedback.vibrateWarning()
                } else {
                    feedback.playShelfChime()
                    feedback.vibrateShort()
                }
            }
            is ScanEvent.MixedBox -> {
                feedback.playWarningTone()
                showMessage("Mešane škatle premakni v meniju Več → Mešane škatle.")
            }
            is ScanEvent.ProductBarcode -> {
                val now = SystemClock.elapsedRealtime()
                val key = "mv_${event.value}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1400L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(event.value)
                val existing = allItems.value.firstOrNull { it.sku == resolvedSku }
                if (mappedBox == null && existing == null) {
                    if (state.step == MoveStep.SCAN_ITEM) {
                        if (_pendingPairBarcode.value != event.value) {
                            _pendingPairBarcode.value = event.value
                            feedback.playShelfChime()
                            feedback.vibrateShort()
                        }
                    } else {
                        val next = MoveWorkflowLogic.onItemScanned(state, null, null, event.value)
                        _moveWorkflow.value = next
                        feedback.playWarningTone()
                        feedback.vibrateWarning()
                    }
                    return
                }
                _pendingPairBarcode.value = null
                val next = MoveWorkflowLogic.onItemScanned(state, existing, mappedBox, event.value)
                _moveWorkflow.value = next
                if (next.errorHint != null) {
                    feedback.playWarningTone()
                    feedback.vibrateWarning()
                } else {
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                }
            }
            is ScanEvent.BoxOcr -> {
                val now = SystemClock.elapsedRealtime()
                val key = "mv_${event.result.bestSku}_b${event.result.boxCurrent}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < 1400L) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val existing = allItems.value.firstOrNull { it.sku == event.result.bestSku }
                    ?: event.result.secondarySku.takeIf { it.isNotBlank() }?.let { sec ->
                        allItems.value.firstOrNull { it.sku == sec }
                    }
                val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() }
                if (pendingBc != null && existing != null && state.step == MoveStep.SCAN_ITEM) {
                    _pendingPairBarcode.value = null
                    viewModelScope.launch {
                        runCatching {
                            repo.pairBarcode(pendingBc, existing.sku, event.result.boxCurrent)
                            showMessage("🔗 Koda $pendingBc povezana z ${existing.name}.")
                        }
                    }
                }
                val next = MoveWorkflowLogic.onItemScanned(
                    state = state,
                    item = existing,
                    explicitBoxNum = event.result.boxCurrent,
                    rawCode = event.result.bestSku
                )
                _moveWorkflow.value = next
                if (next.errorHint != null) {
                    feedback.playWarningTone()
                    feedback.vibrateWarning()
                } else {
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                }
            }
        }
    }

    private fun handleAuditScanEvent(event: ScanEvent) {
        if (_auditWrongShelfPrompt.value != null ||
            _auditBoxChoicePrompt.value != null ||
            _auditFinishShelfPrompt.value != null ||
            _auditConfirmApplyOpen.value ||
            _auditConfirmResetOpen.value
        ) return

        val cooldownMs = if (_isAutoScanEnabled.value) 2000L else 850L
        when (event) {
            is ScanEvent.ShelfQr -> {
                val now = SystemClock.elapsedRealtime()
                if (event.info.code == lastShelfScannedCode && now - lastShelfScannedElapsedMs < 2000L) return
                lastShelfScannedCode = event.info.code
                lastShelfScannedElapsedMs = now
                setAuditShelfFilter(event.info.code)
                feedback.playShelfChime()
                feedback.vibrateShort()
                showMessage("Polica zaklenjena za popis: ${event.info.code}")
            }
            is ScanEvent.MixedBox -> {
                feedback.playSuccessBeep()
                openMixedBoxesModal(tabIndex = 0)
            }
            is ScanEvent.ProductBarcode -> {
                val now = SystemClock.elapsedRealtime()
                val key = "au_${event.value}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < cooldownMs) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(event.value)
                val existing = allItems.value.firstOrNull { it.sku == resolvedSku }
                if (mappedBox == null && existing == null) {
                    if (_pendingPairBarcode.value != event.value) {
                        _pendingPairBarcode.value = event.value
                        feedback.playShelfChime()
                        feedback.vibrateShort()
                    }
                    return
                }
                _pendingPairBarcode.value = null
                handleAuditScannedItem(resolvedSku, mappedBox)
            }
            is ScanEvent.BoxOcr -> {
                val now = SystemClock.elapsedRealtime()
                val key = "au_${event.result.bestSku}_b${event.result.boxCurrent}"
                if (key == lastDetectedBoxKey && now - lastDetectedElapsedMs < cooldownMs) return
                lastDetectedBoxKey = key
                lastDetectedElapsedMs = now

                val existing = allItems.value.firstOrNull { it.sku == event.result.bestSku }
                    ?: event.result.secondarySku.takeIf { it.isNotBlank() }?.let { sec ->
                        allItems.value.firstOrNull { it.sku == sec }
                    }
                val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() }
                if (pendingBc != null && existing != null) {
                    _pendingPairBarcode.value = null
                    viewModelScope.launch {
                        runCatching {
                            repo.pairBarcode(pendingBc, existing.sku, event.result.boxCurrent)
                            showMessage("🔗 Koda $pendingBc povezana z ${existing.name}.")
                        }
                    }
                }
                handleAuditScannedItem(existing?.sku ?: event.result.bestSku, event.result.boxCurrent)
            }
        }
    }

    // --- 3-KORAČNI PREMIK S KAMERO ---
    fun moveSetManualShelf(codeRaw: String) {
        val clean = codeRaw.trim()
        if (clean.isEmpty()) return
        val next = MoveWorkflowLogic.onShelfScanned(_moveWorkflow.value, clean)
        _moveWorkflow.value = next
        if (next.errorHint != null) {
            feedback.playWarningTone()
            feedback.vibrateWarning()
        } else {
            feedback.playShelfChime()
            feedback.vibrateShort()
        }
    }

    fun moveSelectItemDirectly(skuOrCode: String, boxNum: Int? = null) {
        val clean = skuOrCode.trim()
        if (clean.isEmpty()) return
        val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(clean)
        val item = allItems.value.firstOrNull { it.sku == resolvedSku }
        val next = MoveWorkflowLogic.onItemScanned(
            state = _moveWorkflow.value,
            item = item,
            explicitBoxNum = boxNum ?: mappedBox,
            rawCode = clean
        )
        _moveWorkflow.value = next
        if (next.errorHint != null) {
            feedback.playWarningTone()
            feedback.vibrateWarning()
        } else {
            feedback.playSuccessBeep()
            feedback.vibrateSuccess()
        }
    }

    fun moveSelectBox(boxNum: Int) {
        _moveWorkflow.value = MoveWorkflowLogic.selectBox(_moveWorkflow.value, boxNum)
    }

    fun moveSetQuantity(qty: Int) {
        _moveWorkflow.value = MoveWorkflowLogic.setQuantity(_moveWorkflow.value, qty)
    }

    fun moveStepBack() {
        _moveWorkflow.value = MoveWorkflowLogic.stepBack(_moveWorkflow.value)
    }

    fun moveReset(keepLastSource: Boolean = false) {
        _moveWorkflow.value = MoveWorkflowLogic.reset(_moveWorkflow.value, keepLastSource)
    }

    fun moveUseLastSourceShelf() {
        val last = _moveWorkflow.value.lastSourceShelf
        if (last.isNotBlank()) {
            moveSetManualShelf(last)
        }
    }

    fun executeMoveWorkflow() {
        val state = _moveWorkflow.value
        if (state.step != MoveStep.CONFIRM) return
        viewModelScope.launch {
            runCatching {
                repo.moveStock(
                    sku = state.sku,
                    boxNum = state.boxNum,
                    fromShelf = state.sourceShelf,
                    toShelf = state.targetShelf,
                    amount = state.quantity,
                    note = "Hitri QR premik s kamero"
                )
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                val msg = "Premaknjeno ${state.quantity}x ${state.itemName}: ${state.sourceShelf} ➔ ${state.targetShelf}"
                _moveWorkflow.value = MoveWorkflowLogic.reset(state, keepLastSource = true)
                showMessage(msg)
            }.onFailure { err ->
                feedback.playWarningTone()
                showMessage(err.message ?: "Napaka pri premiku")
            }
        }
    }

    fun manualLookupSku(skuRaw: String) {
        val clean = skuRaw.trim()
        if (clean.isEmpty()) return
        if (WarehouseOcrParser.isShelfQRCode(clean)) {
            val info = WarehouseOcrParser.parseShelfQR(clean)
            when (_scannerMode.value) {
                ScannerMode.LOOKUP -> _lookupResult.value = LookupResultState.ShelfFound(info.code, info.displayName)
                ScannerMode.RECEIVE -> setManualActiveShelf(info.code)
                ScannerMode.MOVE -> moveSetManualShelf(info.code)
                ScannerMode.AUDIT -> setAuditShelfFilter(info.code)
                ScannerMode.RECEIPT -> Unit
            }
            return
        }
        val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(clean)
        when (_scannerMode.value) {
            ScannerMode.LOOKUP -> {
                val item = allItems.value.firstOrNull { it.sku == resolvedSku }
                if (item != null) {
                    _lookupResult.value = LookupResultState.ItemFound(item, mappedBox, if (mappedBox != null) clean else "")
                } else {
                    manualOpenScanCard(clean, resolvedSku, mappedBox)
                }
            }
            ScannerMode.MOVE -> moveSelectItemDirectly(clean, mappedBox)
            ScannerMode.AUDIT -> handleAuditScannedItem(resolvedSku, mappedBox)
            else -> manualOpenScanCard(clean, resolvedSku, mappedBox)
        }
    }

    private fun manualOpenScanCard(rawClean: String, resolvedSku: String, mappedBox: Int?) {
        val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() && it != rawClean }
        if (pendingBc != null) {
            _pendingPairBarcode.value = null
        }
        openScanResultCard(
            res = WarehouseScanResult(
                primarySku = resolvedSku,
                barcode = pendingBc ?: (if (mappedBox != null) rawClean else ""),
                name = "",
                boxCurrent = mappedBox ?: 1,
                boxTotal = 1,
                mode = "manual"
            ),
            latencyMs = 0L,
            autoPairPendingBarcode = pendingBc
        )
    }

    private fun openScanResultCard(
        res: WarehouseScanResult,
        latencyMs: Long,
        autoPairPendingBarcode: String? = null
    ) {
        val pendingBc = autoPairPendingBarcode?.trim()?.takeIf { it.isNotEmpty() }
        val (barcodeSku, barcodeBox) = if (res.barcode.isNotBlank() && pendingBc == null) {
            resolveCodeToSkuAndBox(res.barcode)
        } else {
            "" to null
        }
        val isKnownBarcodeMatch = barcodeBox != null && barcodeSku.isNotBlank()
        val lookupKey = if (isKnownBarcodeMatch) barcodeSku else res.bestSku

        val itemsList = allItems.value
        val existing = itemsList.firstOrNull { it.sku == lookupKey }
            ?: if (res.secondarySku.isNotEmpty()) itemsList.firstOrNull { it.sku == res.secondarySku } else null

        val boxNum = max(1, barcodeBox ?: res.boxCurrent)
        val boxTotal = max(1, max(res.boxTotal, existing?.boxTotal ?: 1))
        val existingBoxLoc = existing?.boxes?.get(boxNum)?.location ?: existing?.primaryShelf

        val selectedWh = when {
            existing != null && existing.primaryWarehouse.isNotBlank() -> existing.primaryWarehouse
            existing != null && existing.categoryType == "furniture" && _activeScannerWarehouse.value == "zgornje" -> "spodnje"
            else -> _activeScannerWarehouse.value
        }

        // Pametno usmerjanje na isti regal kot sorodne škatle garniture
        var suggestedShelf: String? = null
        var suggestedReason: String? = null
        if (existing != null && boxTotal > 1) {
            val siblingLocs = existing.breakdown
                .filter { it.boxNum != boxNum && it.count > 0 && it.location != "Brez lokacije" }
            val bestSibling = siblingLocs.firstOrNull()
            if (bestSibling != null) {
                suggestedShelf = bestSibling.locations.firstOrNull { it.count > 0 }?.name ?: bestSibling.location
                suggestedReason = "Škatla ${bestSibling.boxNum}/$boxTotal je na regalu $suggestedShelf (${bestSibling.count} kos)."
            }
        }

        val currentLoc = _activeShelfCode.value.takeIf { it.isNotBlank() }
            ?: existingBoxLoc?.takeIf { it.isNotBlank() && it != "Brez lokacije" }
            ?: suggestedShelf
            ?: "A0/0"

        val resolvedName = existing?.name?.takeIf { it.isNotBlank() }
            ?: res.name.takeIf { it.isNotBlank() }
            ?: "Artikel $lookupKey"

        var pairedMatch = isKnownBarcodeMatch
        var pairOnConfirm = false
        if (pendingBc != null) {
            if (existing != null) {
                pairedMatch = true
                viewModelScope.launch {
                    runCatching {
                        repo.pairBarcode(pendingBc, existing.sku, boxNum)
                        showMessage("🔗 Črtna koda $pendingBc povezana z ${existing.name} (Šk. $boxNum/$boxTotal).")
                    }
                }
            } else {
                pairOnConfirm = true
            }
        }

        _currentScanResult.value = ActiveScanCardState(
            sku = lookupKey,
            primarySku = res.primarySku.ifBlank { if (isKnownBarcodeMatch) barcodeSku else "" },
            secondarySku = res.secondarySku,
            barcode = pendingBc ?: res.barcode,
            ocrName = res.name,
            nameInput = resolvedName,
            boxCurrent = boxNum,
            boxTotal = boxTotal,
            piecesPerBox = max(1, res.quantityInBox),
            existingItem = existing,
            selectedWarehouse = selectedWh,
            locationInput = currentLoc,
            suggestedShelf = suggestedShelf,
            suggestedReason = suggestedReason,
            multiplier = 1,
            mode = res.mode,
            latencyMs = latencyMs,
            pairedBarcodeMatch = pairedMatch,
            pendingPairOnConfirm = pairOnConfirm
        )
    }

    private fun refreshCurrentScanExistingItem() {
        val cur = _currentScanResult.value ?: return
        val existing = allItems.value.firstOrNull { it.sku == cur.sku }
        if (existing != null) {
            val pairedNow = cur.barcode.isNotBlank() &&
                allBarcodes.value.any { it.barcode.equals(cur.barcode, ignoreCase = true) && it.sku == existing.sku }
            _currentScanResult.value = cur.copy(
                existingItem = existing,
                nameInput = existing.name,
                pairedBarcodeMatch = cur.pairedBarcodeMatch || pairedNow,
                pendingPairOnConfirm = if (pairedNow) false else cur.pendingPairOnConfirm
            )
        }
    }

    fun updateScanCardName(name: String) {
        _currentScanResult.value = _currentScanResult.value?.copy(nameInput = name)
    }

    fun updateScanCardBoxCurrent(newBox: Int) {
        val cur = _currentScanResult.value ?: return
        val clamped = newBox.coerceIn(1, max(1, cur.boxTotal))
        if (clamped == cur.boxCurrent) return
        val boxLoc = cur.existingItem?.boxes?.get(clamped)?.location?.takeIf { it.isNotBlank() && it != "Brez lokacije" }
        _currentScanResult.value = cur.copy(
            boxCurrent = clamped,
            locationInput = boxLoc ?: cur.locationInput
        )
        if (cur.pairedBarcodeMatch && cur.barcode.isNotBlank() && cur.existingItem != null) {
            viewModelScope.launch {
                runCatching {
                    repo.pairBarcode(cur.barcode, cur.existingItem.sku, clamped)
                    showMessage("🔗 Koda ${cur.barcode} posodobljena na Škatlo $clamped/${cur.boxTotal}.")
                }
            }
        }
    }

    fun updateScanCardWarehouse(wh: String) {
        _currentScanResult.value = _currentScanResult.value?.copy(selectedWarehouse = wh)
    }

    fun updateScanCardLocation(loc: String) {
        _currentScanResult.value = _currentScanResult.value?.copy(locationInput = loc)
    }

    fun updateScanCardPieces(pieces: Int) {
        _currentScanResult.value = _currentScanResult.value?.copy(piecesPerBox = max(1, pieces))
    }

    fun updateScanCardMultiplier(mult: Int) {
        _currentScanResult.value = _currentScanResult.value?.copy(multiplier = max(1, mult))
    }

    fun executeScannerStockChange(isReceive: Boolean) {
        val card = _currentScanResult.value ?: return
        val effectiveDelta = card.multiplier * max(1, card.piecesPerBox) * (if (isReceive) 1 else -1)
        val shelf = card.locationInput.trim().ifEmpty { "A/0/0" }

        viewModelScope.launch {
            runCatching {
                val (updatedItem, compBanner) = repo.adjustBoxStock(
                    sku = card.sku,
                    delta = effectiveDelta,
                    boxNum = card.boxCurrent,
                    shelf = shelf,
                    warehouse = card.selectedWarehouse,
                    note = if (isReceive) "Prevzem s skenerjem" else "Izdaja s skenerjem",
                    fallbackName = card.nameInput.trim(),
                    boxTotalIfNew = card.boxTotal
                )
                if (card.barcode.isNotBlank() && (card.pendingPairOnConfirm || !card.pairedBarcodeMatch)) {
                    repo.pairBarcode(card.barcode, updatedItem.sku, card.boxCurrent)
                }
                _activeShelfCode.value = shelf
                feedback.playSuccessBeep()
                feedback.vibrateShort()
                _currentScanResult.value = null
                showMessage(
                    compBanner ?: "${if (isReceive) "+" else ""}$effectiveDelta kos • ${updatedItem.name} (${updatedItem.completeSets} ${updatedItem.unit})"
                )
            }.onFailure { showMessage(it.message ?: "Napaka pri potrditvi") }
        }
    }

    fun openAddModalFromScanCard() {
        val card = _currentScanResult.value ?: return
        _addEditModal.value = AddEditModalRequest(
            prefillSku = card.sku,
            prefillName = card.nameInput,
            prefillBoxTotal = card.boxTotal,
            prefillWarehouse = card.selectedWarehouse,
            prefillLocation = card.locationInput,
            prefillBarcodeToPair = card.barcode,
            prefillBarcodeBoxNum = card.boxCurrent
        )
    }

    fun onHardwareVolumeKey(isUp: Boolean): Boolean {
        if (_currentTab.value != AppTab.SCANNER) return false
        if (_currentScanResult.value != null) {
            if (isUp) {
                executeScannerStockChange(isReceive = true)
            } else {
                clearScanResult()
                showMessage("Zaznava zavržena.")
            }
            return true
        }
        if (_scannerMode.value == ScannerMode.MOVE && _moveWorkflow.value.step == MoveStep.CONFIRM) {
            if (isUp) executeMoveWorkflow() else moveStepBack()
            return true
        }
        return false
    }

    fun processBitmapForScanner(bitmap: Bitmap, isReceipt: Boolean = false) {
        _isStaticScanBusy.value = true
        viewModelScope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val (boxRes, receiptRes) = withContext(Dispatchers.Default) {
                CameraOcrAnalyzer.analyzeStaticBitmap(bitmap, preferReceipt = isReceipt)
            }
            val elapsed = SystemClock.elapsedRealtime() - t0
            _isStaticScanBusy.value = false

            when {
                receiptRes != null -> {
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                    openReceiptDispatch(receiptRes)
                }
                boxRes != null -> {
                    when (_scannerMode.value) {
                        ScannerMode.MOVE -> {
                            val existing = allItems.value.firstOrNull { it.sku == boxRes.bestSku }
                            val next = MoveWorkflowLogic.onItemScanned(
                                _moveWorkflow.value,
                                existing,
                                boxRes.boxCurrent,
                                boxRes.bestSku
                            )
                            _moveWorkflow.value = next
                            if (next.errorHint != null) feedback.playWarningTone() else feedback.playSuccessBeep()
                        }
                        ScannerMode.AUDIT -> {
                            handleAuditScannedItem(boxRes.bestSku, boxRes.boxCurrent)
                        }
                        ScannerMode.LOOKUP -> {
                            val existing = allItems.value.firstOrNull { it.sku == boxRes.bestSku }
                            feedback.playSuccessBeep()
                            feedback.vibrateSuccess()
                            if (existing != null) {
                                _lookupResult.value = LookupResultState.ItemFound(existing, boxRes.boxCurrent, boxRes.barcode)
                            } else {
                                openScanResultCard(boxRes, elapsed)
                            }
                        }
                        else -> {
                            feedback.playSuccessBeep()
                            feedback.vibrateSuccess()
                            val pendingBc = _pendingPairBarcode.value?.trim()?.takeIf { it.isNotEmpty() }
                            if (pendingBc != null) {
                                _pendingPairBarcode.value = null
                                openScanResultCard(
                                    res = boxRes.copy(barcode = pendingBc),
                                    latencyMs = elapsed,
                                    autoPairPendingBarcode = pendingBc
                                )
                            } else {
                                openScanResultCard(boxRes, elapsed)
                            }
                        }
                    }
                }
                else -> showMessage("Na sliki ni bilo zaznane veljavne etikete ali računa.")
            }
        }
    }

    fun processGalleryUriForScanner(uri: Uri, isReceipt: Boolean = false) {
        _isStaticScanBusy.value = true
        viewModelScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                }.getOrNull()
            }
            if (bmp != null) {
                processBitmapForScanner(bmp, isReceipt = isReceipt)
            } else {
                _isStaticScanBusy.value = false
                showMessage("Slike ni bilo mogoče prebrati.")
            }
        }
    }

    // --- IZDAJA PO RAČUNU ---
    fun openSampleReceiptDispatch() {
        val sample = ReceiptScanResult(
            receiptNo = "0519-101-264866",
            receiptDate = "09.10.26 11:04",
            barcode = "00105190910261010370",
            items = listOf(
                ReceiptItem("3618930", "Predalnik LIMFJORDEN 4 predali bela", 1, "95.00"),
                ReceiptItem("3670619", "DIVERSES", 1, "315.00")
            ),
            rawText = ""
        )
        openReceiptDispatch(sample)
    }

    fun openReceiptDispatch(receipt: ReceiptScanResult) {
        val currentInventory = allItems.value
        val dispatchItems = receipt.items.map { ri ->
            val dbItem = currentInventory.firstOrNull { it.sku == ri.sku }
            val picks = if (dbItem != null) {
                dbItem.breakdown.map { b ->
                    val activeLoc = b.locations.firstOrNull { it.count > 0 } ?: b.locations.firstOrNull()
                    DispatchBoxPick(
                        boxNum = b.boxNum,
                        boxTotal = dbItem.boxTotal,
                        shelf = activeLoc?.name ?: b.location,
                        warehouse = activeLoc?.warehouse ?: "spodnje",
                        stockAvailable = b.count,
                        picked = false
                    )
                }
            } else {
                listOf(DispatchBoxPick(1, 1, "Artikel ni v bazi", "spodnje", 0, false))
            }
            DispatchItemState(
                sku = ri.sku,
                name = dbItem?.name ?: ri.name,
                qty = ri.qty,
                price = ri.price,
                existsInDb = dbItem != null,
                boxPicks = picks
            )
        }
        _dispatchModal.value = ReceiptDispatchUiState(
            receiptNo = receipt.receiptNo,
            receiptDate = receipt.receiptDate,
            barcode = receipt.barcode,
            items = dispatchItems
        )
    }

    fun toggleDispatchBoxPicked(sku: String, boxNum: Int) {
        val cur = _dispatchModal.value ?: return
        val updatedItems = cur.items.map { it ->
            if (it.sku != sku) it else it.copy(
                boxPicks = it.boxPicks.map { bp ->
                    if (bp.boxNum == boxNum) bp.copy(picked = !bp.picked) else bp
                }
            )
        }
        _dispatchModal.value = cur.copy(items = updatedItems)
        feedback.vibrateShort()
    }

    fun closeReceiptDispatch() { _dispatchModal.value = null }

    fun finishReceiptDispatch() {
        val state = _dispatchModal.value ?: return
        viewModelScope.launch {
            runCatching {
                for (it in state.items) {
                    if (it.existsInDb) {
                        repo.issueCompleteItem(it.sku, it.qty, "Izdaja po računu ${state.receiptNo}")
                    }
                }
                _dispatchModal.value = null
                feedback.playSuccessBeep()
                showMessage("Izdaja po računu ${state.receiptNo} je zaključena.")
            }.onFailure { showMessage(it.message ?: "Napaka pri izdaji po računu") }
        }
    }

    // --- POLICE & NABIRANJE ---
    fun setRepLookupInput(sku: String) { _repLookupInput.value = sku }
    fun setRepListWarehouseFilter(wh: String) { _repListWarehouseFilter.value = wh }

    fun lookupReplenishmentSku(skuOverride: String? = null) {
        val raw = (skuOverride ?: _repLookupInput.value).trim()
        if (raw.isEmpty()) return
        val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(raw)
        val clean = if (mappedBox != null) resolvedSku else raw
        _repLookupInput.value = clean
        val match = allItems.value.firstOrNull { it.sku == clean || it.name.contains(clean, ignoreCase = true) }
        _repHitItem.value = match
        if (match == null) showMessage("Artikla '$clean' ni v bazi.")
    }

    fun addToReplenishment(sku: String, cap: Int, currentShelfQty: Int, targetShelf: String) {
        viewModelScope.launch {
            runCatching {
                repo.addToReplenishment(sku, cap, currentShelfQty, targetShelf)
                _repHitItem.value = null
                _repLookupInput.value = ""
                showMessage("Artikel $sku dodan na nabiralni seznam.")
            }.onFailure { showMessage(it.message ?: "Napaka pri dodajanju") }
        }
    }

    fun completeReplenishmentItem(repId: Long) {
        viewModelScope.launch {
            runCatching {
                repo.completeReplenishmentItem(repId)
                feedback.playSuccessBeep()
                showMessage("Artikel prenešen na polico v trgovini.")
            }.onFailure { showMessage(it.message ?: "Napaka pri prenosu") }
        }
    }

    fun removeReplenishmentItem(repId: Long) {
        viewModelScope.launch { repo.removeReplenishmentItem(repId) }
    }

    fun clearCompletedReplenishments() {
        viewModelScope.launch {
            repo.clearCompletedReplenishments()
            showMessage("Opravljeni prenosi počiščeni.")
        }
    }

    // --- MEŠANE ŠKATLE ---
    fun openMixedBoxesModal(tabIndex: Int = 0) {
        _mixedBoxesInitialTab.value = tabIndex
        _mixedBoxesModalOpen.value = true
    }

    fun closeMixedBoxesModal() {
        _mixedBoxesModalOpen.value = false
    }

    fun addMixedDraftItem(sku: String, qty: Int) {
        val cleanSku = sku.trim()
        if (cleanSku.isEmpty()) return
        val dbItem = allItems.value.firstOrNull { it.sku == cleanSku }
        val cur = _mixedPackDraftItems.value.toMutableList()
        val idx = cur.indexOfFirst { it.sku == cleanSku }
        if (idx >= 0) {
            cur[idx] = cur[idx].copy(qty = cur[idx].qty + max(1, qty))
        } else {
            cur.add(MixedBoxItem(cleanSku, dbItem?.name ?: "Artikel $cleanSku", max(1, qty)))
        }
        _mixedPackDraftItems.value = cur
        _mixedPackPendingSku.value = ""
    }

    fun removeMixedDraftItem(sku: String) {
        _mixedPackDraftItems.value = _mixedPackDraftItems.value.filterNot { it.sku == sku }
    }

    fun clearMixedDraft() {
        _mixedPackDraftItems.value = emptyList()
    }

    fun saveAndPrintMixedBox(boxNumber: String, warehouse: String, shelf: String, notes: String) {
        val items = _mixedPackDraftItems.value
        viewModelScope.launch {
            runCatching {
                val boxId = repo.saveMixedBox(boxNumber, warehouse, shelf, notes, items)
                _mixedPackDraftItems.value = emptyList()
                _mixedBoxesInitialTab.value = 0
                showMessage("Mešana škatla #$boxNumber shranjena!")
                // Takoj pripravi in ponudi 6x6 nalepko za Citizen
                val savedBox = mixedBoxes.value.firstOrNull { it.boxId == boxId }
                    ?: MixedBoxWithItems(boxId, boxNumber, warehouse, shelf, notes, items.sumOf { it.qty }, items, WarehouseBusinessLogic.isoNow(), WarehouseBusinessLogic.isoNow())
                exportAndOpenMixedBox6x6(savedBox)
            }.onFailure { showMessage(it.message ?: "Napaka pri pakiranju mešane škatle") }
        }
    }

    fun unpackMixedBox(boxId: String) {
        viewModelScope.launch {
            runCatching {
                repo.unpackAndDeleteMixedBox(boxId)
                showMessage("Mešana škatla #$boxId razpakirana nazaj na polico.")
            }.onFailure { showMessage(it.message ?: "Napaka pri razpakiranju") }
        }
    }

    // --- INVENTURA ---
    private fun persistAuditDraft() {
        repo.prefs.auditDraftJson = AuditSessionLogic.encodeDraftJson(
            entries = _auditEntries.value,
            activeShelf = _auditShelfFilter.value,
            completedShelves = _auditCompletedShelves.value
        )
    }

    fun setAuditShelfFilter(shelf: String) {
        _auditShelfFilter.value = shelf
        persistAuditDraft()
    }

    fun setAuditItemFilter(f: String) { _auditItemFilter.value = f }
    fun setAuditScanInput(s: String) { _auditScanInput.value = s }

    fun requestResetAuditSession() {
        _auditConfirmResetOpen.value = true
    }

    fun dismissResetAuditSession() {
        _auditConfirmResetOpen.value = false
    }

    fun confirmResetAuditSession() {
        _auditConfirmResetOpen.value = false
        _auditCompletedShelves.value = emptySet()
        _auditUndoStack.value = emptyList()
        _auditLastFeedback.value = null
        _auditWrongShelfPrompt.value = null
        _auditBoxChoicePrompt.value = null
        _auditFinishShelfPrompt.value = null
        repo.prefs.auditDraftJson = ""
        rebuildAuditSession(allItems.value)
        showMessage("Inventurni popis ponastavljen na trenutno knjižno stanje.")
    }

    private fun rebuildAuditSession(items: List<InventoryItem>) {
        val (fresh, _) = AuditSessionLogic.mergeEntriesWithInventory(items, emptyList(), null)
        _auditEntries.value = fresh
    }

    fun handleAuditScannedItem(rawSkuOrCode: String, explicitBoxNum: Int? = null) {
        val clean = rawSkuOrCode.trim()
        if (clean.isEmpty()) return
        val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(clean)
        val boxNum = explicitBoxNum ?: mappedBox

        when (val outcome = AuditSessionLogic.processScan(
            entries = _auditEntries.value,
            items = allItems.value,
            resolvedSku = resolvedSku,
            explicitBoxNum = boxNum,
            lockedShelf = _auditShelfFilter.value,
            delta = 1
        )) {
            is AuditScanOutcome.Counted -> {
                _auditEntries.value = outcome.entries
                _auditUndoStack.value = (_auditUndoStack.value + outcome.undoAction).takeLast(30)
                _auditLastFeedback.value = outcome.undoAction
                _auditScanInput.value = ""
                persistAuditDraft()
                if (outcome.isSurplus) {
                    feedback.playWarningTone()
                    feedback.vibrateWarning()
                } else {
                    feedback.playSuccessBeep()
                    feedback.vibrateSuccess()
                }
            }
            is AuditScanOutcome.NeedsBoxChoice -> {
                feedback.playShelfChime()
                feedback.vibrateShort()
                _auditBoxChoicePrompt.value = outcome.prompt
            }
            is AuditScanOutcome.WrongShelf -> {
                feedback.playWarningTone()
                feedback.vibrateWarning()
                _auditWrongShelfPrompt.value = outcome.prompt
            }
            is AuditScanOutcome.UnknownItem -> {
                feedback.playWarningTone()
                showMessage("Šifre $clean ni v bazi.")
            }
        }
    }

    fun incrementAuditBySku(skuRaw: String, delta: Int = 1) {
        if (delta == 1) {
            handleAuditScannedItem(skuRaw, null)
            return
        }
        val clean = skuRaw.trim()
        if (clean.isEmpty()) return
        val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(clean)
        val shelfF = _auditShelfFilter.value
        val list = _auditEntries.value.toMutableList()
        val matchIdx = list.indexOfFirst {
            it.sku == resolvedSku &&
                (mappedBox == null || it.boxNum == mappedBox) &&
                (shelfF == "all" || it.shelf.equals(shelfF, ignoreCase = true))
        }
        if (matchIdx >= 0) {
            val e = list[matchIdx]
            val prevQty = e.countedQty
            val wasCounted = e.isCounted
            val next = max(0, (if (e.isCounted) e.countedQty else 0) + delta)
            list[matchIdx] = e.copy(countedQty = next, isCounted = true)
            _auditEntries.value = list
            val undo = AuditScanAction(e.key, prevQty, wasCounted, false, "✓ ${e.name}: $next kos")
            _auditUndoStack.value = (_auditUndoStack.value + undo).takeLast(30)
            _auditLastFeedback.value = undo
            _auditScanInput.value = ""
            persistAuditDraft()
            feedback.playSuccessBeep()
        } else {
            showMessage("Šifre $clean ni na izbranem regalu.")
        }
    }

    fun resolveAuditBoxChoice(boxNum: Int) {
        val prompt = _auditBoxChoicePrompt.value ?: return
        _auditBoxChoicePrompt.value = null
        handleAuditScannedItem(prompt.item.sku, boxNum)
    }

    fun dismissAuditBoxChoice() {
        _auditBoxChoicePrompt.value = null
    }

    fun resolveAuditWrongShelfAsSurplus() {
        val prompt = _auditWrongShelfPrompt.value ?: return
        _auditWrongShelfPrompt.value = null
        val (updatedList, action) = AuditSessionLogic.addUnexpectedSurplus(_auditEntries.value, prompt, qty = 1)
        _auditEntries.value = updatedList
        _auditUndoStack.value = (_auditUndoStack.value + action).takeLast(30)
        _auditLastFeedback.value = action
        persistAuditDraft()
        feedback.playShelfChime()
        feedback.vibrateShort()
    }

    fun resolveAuditWrongShelfByMoving(fromShelf: String, qty: Int = 1) {
        val prompt = _auditWrongShelfPrompt.value ?: return
        _auditWrongShelfPrompt.value = null
        viewModelScope.launch {
            runCatching {
                repo.moveStock(
                    sku = prompt.sku,
                    boxNum = prompt.boxNum,
                    fromShelf = fromShelf,
                    toShelf = prompt.lockedShelf,
                    amount = qty,
                    note = "Premik med inventuro"
                )
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                val updatedItems = withTimeoutOrNull(1500L) {
                    allItems.first { list ->
                        list.any { item ->
                            item.sku == prompt.sku && item.breakdown.any { b ->
                                b.boxNum == prompt.boxNum && b.locations.any { l ->
                                    l.boxId == null && l.name.equals(prompt.lockedShelf, ignoreCase = true) && l.count > 0
                                }
                            }
                        }
                    }
                } ?: allItems.value
                val (merged, _) = AuditSessionLogic.mergeEntriesWithInventory(updatedItems, _auditEntries.value, null)
                _auditEntries.value = merged
                handleAuditScannedItem(prompt.sku, prompt.boxNum)
                showMessage("Prestavljeno z $fromShelf → ${prompt.lockedShelf} in prešteto.")
            }.onFailure { err ->
                feedback.playWarningTone()
                showMessage(err.message ?: "Napaka pri premiku med inventuro")
            }
        }
    }

    fun dismissAuditWrongShelf() {
        _auditWrongShelfPrompt.value = null
    }

    fun undoLastAuditScan() {
        val stack = _auditUndoStack.value
        val last = stack.lastOrNull() ?: return
        _auditEntries.value = AuditSessionLogic.undoLastScan(_auditEntries.value, last)
        _auditUndoStack.value = stack.dropLast(1)
        _auditLastFeedback.value = _auditUndoStack.value.lastOrNull()
        persistAuditDraft()
        feedback.vibrateShort()
        showMessage("Zadnji sken razveljavljen.")
    }

    fun updateAuditEntryCount(key: String, newCount: Int) {
        _auditEntries.value = _auditEntries.value.map {
            if (it.key == key) it.copy(countedQty = max(0, newCount), isCounted = true) else it
        }
        persistAuditDraft()
    }

    fun matchAuditEntryToBook(key: String) {
        _auditEntries.value = _auditEntries.value.map {
            if (it.key == key) it.copy(countedQty = it.bookQty, isCounted = true) else it
        }
        persistAuditDraft()
    }

    fun requestFinishAuditShelf(shelf: String) {
        if (shelf.isBlank() || shelf == "all") return
        val uncounted = _auditEntries.value.filter {
            !it.isCounted && it.shelf.equals(shelf, ignoreCase = true)
        }
        if (uncounted.isEmpty()) {
            _auditCompletedShelves.value = _auditCompletedShelves.value + shelf
            persistAuditDraft()
            feedback.playShelfChime()
            feedback.vibrateSuccess()
            showMessage("✅ Polica $shelf zaključena.")
        } else {
            feedback.playWarningTone()
            _auditFinishShelfPrompt.value = AuditFinishShelfPrompt(shelf = shelf, uncountedEntries = uncounted)
        }
    }

    fun confirmFinishAuditShelf(markMissingAsZero: Boolean) {
        val prompt = _auditFinishShelfPrompt.value ?: return
        _auditFinishShelfPrompt.value = null
        _auditEntries.value = AuditSessionLogic.resolveUncountedOnShelf(
            entries = _auditEntries.value,
            shelf = prompt.shelf,
            markAsZero = markMissingAsZero
        )
        _auditCompletedShelves.value = _auditCompletedShelves.value + prompt.shelf
        persistAuditDraft()
        feedback.playShelfChime()
        feedback.vibrateSuccess()
        showMessage("✅ Polica ${prompt.shelf} zaključena (${prompt.uncountedEntries.size} nepreštetih urejenih).")
    }

    fun dismissFinishAuditShelf() {
        _auditFinishShelfPrompt.value = null
    }

    fun reopenAuditShelf(shelf: String) {
        _auditCompletedShelves.value = _auditCompletedShelves.value.filterNot {
            it.equals(shelf, ignoreCase = true)
        }.toSet()
        persistAuditDraft()
    }

    fun requestApplyAuditResults() {
        val summary = AuditSessionLogic.computeDiffSummary(_auditEntries.value)
        if (summary.changedEntries.isEmpty()) {
            showMessage("Ni odstopanj za uskladitev zaloge.")
            return
        }
        _auditConfirmApplyOpen.value = true
    }

    fun dismissApplyAuditResults() {
        _auditConfirmApplyOpen.value = false
    }

    fun confirmApplyAuditResults() {
        _auditConfirmApplyOpen.value = false
        viewModelScope.launch {
            runCatching {
                val adj = repo.applyAuditResults(_auditEntries.value)
                _auditCompletedShelves.value = emptySet()
                _auditUndoStack.value = emptyList()
                _auditLastFeedback.value = null
                repo.prefs.auditDraftJson = ""
                rebuildAuditSession(allItems.value)
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                showMessage("Inventura potrjena ($adj lokacij usklajenih).")
            }.onFailure { showMessage(it.message ?: "Napaka pri potrditvi inventure") }
        }
    }

    // --- HITRI KAMERSKI SKENER (Modal za Zalogo, Police, Inventuro, Mešane škatle) ---
    fun openQuickScanner(target: QuickScannerTarget, continuous: Boolean = false) {
        _quickScannerContinuous.value = continuous
        _quickScannerTarget.value = target
    }

    fun closeQuickScanner() {
        _quickScannerTarget.value = QuickScannerTarget.NONE
    }

    fun toggleQuickScannerContinuous() {
        _quickScannerContinuous.value = !_quickScannerContinuous.value
    }

    fun onQuickScannerDetected(code: String, explicitBoxNum: Int? = null) {
        val clean = code.trim()
        if (clean.isEmpty()) return

        when (_quickScannerTarget.value) {
            QuickScannerTarget.INVENTORY_SEARCH -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                val (resolvedSku, mappedBox) = resolveCodeToSkuAndBox(clean)
                _searchQuery.value = if (mappedBox != null) resolvedSku else clean
                closeQuickScanner()
            }
            QuickScannerTarget.REPLENISHMENT -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                lookupReplenishmentSku(clean)
                closeQuickScanner()
            }
            QuickScannerTarget.AUDIT -> {
                if (WarehouseOcrParser.isShelfQRCode(clean)) {
                    val info = WarehouseOcrParser.parseShelfQR(clean)
                    setAuditShelfFilter(info.code)
                    feedback.playShelfChime()
                    feedback.vibrateShort()
                    showMessage("Regal inventure: ${info.code}")
                } else {
                    handleAuditScannedItem(clean, explicitBoxNum)
                }
                if (!_quickScannerContinuous.value) {
                    closeQuickScanner()
                }
            }
            QuickScannerTarget.MIXED_BOX_PACK -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                val (resolvedSku, _) = resolveCodeToSkuAndBox(clean)
                _mixedPackPendingSku.value = resolvedSku
                closeQuickScanner()
            }
            QuickScannerTarget.PAIR_BARCODE -> {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                _pairBarcodeScannedCode.value = clean
                closeQuickScanner()
            }
            QuickScannerTarget.NONE -> Unit
        }
    }

    // --- PARJENJE ČRTNIH KOD ---
    fun openPairBarcodeModal(
        prefillBarcode: String = "",
        prefillSku: String = "",
        prefillBoxNum: Int = 1
    ) {
        _pairBarcodeModal.value = PairBarcodeRequest(
            prefillBarcode = prefillBarcode.trim(),
            prefillSku = prefillSku.trim(),
            prefillBoxNum = prefillBoxNum.coerceAtLeast(1)
        )
    }

    fun closePairBarcodeModal() { _pairBarcodeModal.value = null }
    fun clearPairBarcodeScannedCode() { _pairBarcodeScannedCode.value = "" }

    fun saveBarcodePairing(barcode: String, sku: String, boxNum: Int, label: String) {
        viewModelScope.launch {
            runCatching {
                repo.pairBarcode(barcode, sku, boxNum, label)
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                val clean = barcode.trim()
                val curCard = _currentScanResult.value
                if (curCard != null && curCard.barcode.equals(clean, ignoreCase = true)) {
                    val ex = allItems.value.firstOrNull { it.sku == sku.trim() }
                    _currentScanResult.value = curCard.copy(
                        sku = sku.trim(),
                        primarySku = sku.trim(),
                        boxCurrent = boxNum.coerceAtLeast(1),
                        boxTotal = ex?.boxTotal ?: curCard.boxTotal,
                        existingItem = ex,
                        nameInput = ex?.name ?: curCard.nameInput,
                        pairedBarcodeMatch = true
                    )
                }
                showMessage("Črtna koda $clean povezana z izdelkom $sku.")
            }.onFailure {
                feedback.vibrateShort()
                showMessage(it.message ?: "Napaka pri povezovanju črtne kode.")
            }
        }
    }

    fun removeBarcodePairing(barcode: String) {
        viewModelScope.launch {
            runCatching {
                repo.unpairBarcode(barcode)
                showMessage("Povezava kode $barcode odstranjena.")
            }.onFailure { showMessage(it.message ?: "Napaka pri brisanju povezave.") }
        }
    }

    // --- BLE MESH MODAL ---
    fun openBleModal() { _showBleModal.value = true }
    fun closeBleModal() { _showBleModal.value = false }
    fun forceBleSync() { ble.forceSyncNow() }
    fun startBleManualSend() { ble.startManualSending() }
    fun startBleManualReceive() { ble.startManualReceiving() }
    fun cancelBleManual() { ble.cancelManual() }

    // --- CLOUD CPANEL SINHRONIZACIJA MODAL ---
    fun openCloudModal() { _showCloudModal.value = true }
    fun closeCloudModal() { _showCloudModal.value = false }

    fun testCloudConnection(url: String) {
        viewModelScope.launch {
            val res = cloud.testConnection(url)
            showMessage(res.message)
        }
    }

    fun loginCloud(url: String, username: String, password: String) {
        viewModelScope.launch {
            val res = cloud.login(url, username, password)
            if (res.ok) {
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
            } else {
                feedback.vibrateShort()
            }
            showMessage(res.message)
        }
    }

    fun syncCloudNow() {
        viewModelScope.launch {
            val res = cloud.syncNow("manual")
            if (res.ok) {
                feedback.playSuccessBeep()
            }
            showMessage(res.message)
        }
    }

    fun logoutCloud() {
        viewModelScope.launch {
            cloud.logout()
            showMessage("Odjava s strežnika uspešna.")
        }
    }

    fun setCloudAutoSync(enabled: Boolean) {
        cloud.setAutoSyncEnabled(enabled)
    }

    // --- NASTAVITVE & IZVOZI (PDF / CSV / JSON) ---
    fun clearLogs() {
        viewModelScope.launch {
            repo.clearLogs()
            showMessage("Zgodovina premikov je počiščena.")
        }
    }

    fun wipeDatabaseWithAdminPassword(
        adminPassword: String,
        wipeServer: Boolean,
        onResult: (Boolean, String) -> Unit
    ) {
        viewModelScope.launch {
            val res = cloud.wipeDatabaseWithAdminPassword(adminPassword, wipeServer)
            if (res.ok) {
                resetUiStateAfterDatabaseWipe()
                feedback.playSuccessBeep()
                feedback.vibrateSuccess()
                showMessage(res.message)
            }
            onResult(res.ok, res.message)
        }
    }

    fun wipeLocalDatabaseStandalone(
        confirmPhrase: String,
        onResult: (Boolean, String) -> Unit
    ) {
        if (repo.prefs.serverUrl.isNotBlank()) {
            onResult(false, "Povezana aplikacija zahteva skrbniško geslo strežnika.")
            return
        }
        if (confirmPhrase.trim() != "IZBRIŠI") {
            onResult(false, "Za potrditev vpiši IZBRIŠI.")
            return
        }
        viewModelScope.launch {
            repo.clearAllWarehouseData(wipeTimestamp = null, notifyRemote = false)
            resetUiStateAfterDatabaseWipe()
            feedback.playSuccessBeep()
            val msg = "Lokalna baza je bila izbrisana."
            showMessage(msg)
            onResult(true, msg)
        }
    }

    private fun resetUiStateAfterDatabaseWipe() {
        _auditEntries.value = emptyList()
        _auditCompletedShelves.value = emptySet()
        _auditUndoStack.value = emptyList()
        _auditLastFeedback.value = null
        _auditWrongShelfPrompt.value = null
        _auditBoxChoicePrompt.value = null
        _auditFinishShelfPrompt.value = null
        _auditConfirmApplyOpen.value = false
        _auditConfirmResetOpen.value = false
        repo.prefs.auditDraftJson = ""
        _currentScanResult.value = null
        _lookupResult.value = null
        _moveWorkflow.value = MoveWorkflowState()
        _pendingPairBarcode.value = null
        _dispatchModal.value = null
        _mixedPackDraftItems.value = emptyList()
        _mixedPackPendingSku.value = ""
        _repHitItem.value = null
        _repLookupInput.value = ""
    }

    fun deduplicateItems() {
        viewModelScope.launch {
            val count = repo.deduplicateItems()
            showMessage(if (count > 0) "Združenih $count podvojenih vnosov." else "Ni podvojenih vnosov.")
        }
    }

    fun addWarehouse(name: String) {
        viewModelScope.launch {
            runCatching {
                repo.saveWarehouse(name, isStore = false)
                showMessage("Dodano skladišče \"$name\".")
            }.onFailure { showMessage(it.message ?: "Napaka pri dodajanju skladišča") }
        }
    }

    fun deleteWarehouse(id: String) {
        viewModelScope.launch {
            runCatching {
                repo.deleteWarehouse(id)
                showMessage("Skladišče odstranjeno.")
            }.onFailure { showMessage(it.message ?: "Napaka") }
        }
    }

    fun handleIncomingBackupUri(uri: Uri) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (!content.isNullOrBlank()) {
                _pendingBackupImportJson.value = content
            } else {
                showMessage("Datoteke ni bilo mogoče prebrati.")
            }
        }
    }

    fun confirmPendingBackupImport() {
        val json = _pendingBackupImportJson.value ?: return
        _pendingBackupImportJson.value = null
        viewModelScope.launch {
            runCatching {
                val res = repo.mergeSyncPayloadJson(json)
                feedback.playSuccessBeep()
                showMessage("Uvoz uspešen: +${res.addedArticles} novih artiklov, ${res.updatedRecords} posodobljenih lokacij.")
            }.onFailure { showMessage("Napaka pri uvozu JSON: ${it.message}") }
        }
    }

    fun dismissPendingBackupImport() { _pendingBackupImportJson.value = null }

    fun exportCompleteSetsPdf() = runExport { PdfReportGenerator.exportCompleteSetsPdf(app, allItems.value) }
    fun exportIncompleteBoxesPdf() = runExport { PdfReportGenerator.exportIncompleteBoxesPdf(app, allItems.value) }
    fun exportConsolidationPdf() = runExport { PdfReportGenerator.exportConsolidationPdf(app, scatteredItems.value) }
    fun exportReplenishmentPdf() = runExport { PdfReportGenerator.exportReplenishmentPdf(app, replenishments.value) }
    fun exportAuditReportPdf() = runExport { PdfReportGenerator.exportAuditReportPdf(app, _auditEntries.value, _auditShelfFilter.value) }
    fun loadShelfQrLayout(): ShelfQrLayoutConfig = ShelfQrLayoutHelper.fromJson(repo.prefs.shelfQrLayoutJson)
    fun saveShelfQrLayout(config: ShelfQrLayoutConfig) {
        val clean = ShelfQrLayoutHelper.sanitize(config)
        repo.prefs.shelfQrLayoutJson = ShelfQrLayoutHelper.toJson(clean)
        _shelfQrLayout.value = clean
    }
    fun exportShelfQrLabels6x6Pdf(config: ShelfQrLayoutConfig, onlyLetter: Char? = null) {
        val clean = ShelfQrLayoutHelper.sanitize(config)
        saveShelfQrLayout(clean)
        val codes = ShelfQrLayoutHelper.buildShelfCodes(clean, onlyLetter)
        if (codes.isEmpty()) {
            showMessage("Izberi vsaj eno polico za generiranje QR PDF.")
            return
        }
        runExport { PdfReportGenerator.exportShelfQrLabels6x6Pdf(app, codes) }
    }
    fun exportReceivingPdf(session: ReceivingSessionModel) = runExport { PdfReportGenerator.exportReceivingReportPdf(app, session) }
    fun exportAndOpenMixedBox6x6(box: MixedBoxWithItems) = runExport { PdfReportGenerator.exportCitizenMixedBoxLabel6x6Pdf(app, box) }
    fun exportInventoryCsv() = runExport { PdfReportGenerator.exportInventoryCsv(app, allItems.value) }
    fun exportBackupJson() = runExport {
        val json = repo.exportBackupJson()
        PdfReportGenerator.exportBackupJson(app, json)
    }

    private fun runExport(block: suspend () -> si.skladisce.app.export.ExportedFileResult) {
        viewModelScope.launch {
            runCatching {
                val res = withContext(Dispatchers.IO) { block() }
                showMessage("Shranjeno v Prenosi/Skladisce/${res.fileName}")
                PdfReportGenerator.launchShareOrViewIntent(app, res)
            }.onFailure {
                showMessage("Napaka pri izvozu: ${it.message}")
            }
        }
    }

    fun generateRandom7DigitSku(): String {
        val prefix = listOf("36", "37", "64").random()
        val tail = Random.nextInt(10000, 99999)
        return "$prefix$tail"
    }
}
