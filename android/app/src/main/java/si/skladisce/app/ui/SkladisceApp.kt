package si.skladisce.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AllInbox
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import si.skladisce.app.cloud.CloudSyncState
import si.skladisce.app.ui.modals.AddEditItemDialog
import si.skladisce.app.ui.modals.BleMeshDialog
import si.skladisce.app.ui.modals.CloudSyncDialog
import si.skladisce.app.ui.modals.ConsolidationDialog
import si.skladisce.app.ui.modals.MixedBoxesDialog
import si.skladisce.app.ui.modals.MoveStockDialog
import si.skladisce.app.ui.modals.PairBarcodeDialog
import si.skladisce.app.ui.modals.QuickCameraScannerDialog
import si.skladisce.app.ui.modals.QuickStockChangeDialog
import si.skladisce.app.ui.modals.ReceiptDispatchDialog
import si.skladisce.app.ui.modals.ReceivingArchiveDialog
import si.skladisce.app.ui.modals.ReceivingBatchDialog
import si.skladisce.app.ui.screens.AuditScreen
import si.skladisce.app.ui.screens.HistoryScreen
import si.skladisce.app.ui.screens.HomeScreen
import si.skladisce.app.ui.screens.InventoryScreen
import si.skladisce.app.ui.screens.RackMapScreen
import si.skladisce.app.ui.screens.ReplenishmentScreen
import si.skladisce.app.ui.screens.ScannerScreen
import si.skladisce.app.ui.screens.SettingsScreen
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkladisceApp(viewModel: MainViewModel) {
    val currentTab by viewModel.currentTab.collectAsState()
    val syncHeader by viewModel.syncHeader.collectAsState()
    val bleStatus by viewModel.bleStatus.collectAsState()
    val cloudStatus by viewModel.cloudStatus.collectAsState()
    val snackbarMsg by viewModel.snackbarMessage.collectAsState()
    val warehouses by viewModel.warehouses.collectAsState()
    val scatteredItems by viewModel.scatteredItems.collectAsState()
    val replenishments by viewModel.replenishments.collectAsState()
    val mixedBoxes by viewModel.mixedBoxes.collectAsState()
    val activeReceiving by viewModel.activeReceivingSession.collectAsState()
    val archivedReceiving by viewModel.archivedReceivingSessions.collectAsState()

    val auditEntries by viewModel.auditEntries.collectAsState()
    val auditDiffSummary by viewModel.auditDiffSummary.collectAsState()
    val auditWrongShelf by viewModel.auditWrongShelfPrompt.collectAsState()
    val auditBoxChoice by viewModel.auditBoxChoicePrompt.collectAsState()
    val auditFinishShelf by viewModel.auditFinishShelfPrompt.collectAsState()
    val auditConfirmApply by viewModel.auditConfirmApplyOpen.collectAsState()
    val auditConfirmReset by viewModel.auditConfirmResetOpen.collectAsState()

    val showStartReceiving by viewModel.showStartReceivingDialog.collectAsState()
    val addEditModal by viewModel.addEditModal.collectAsState()
    val quickStockModal by viewModel.quickStockModal.collectAsState()
    val moveStockItem by viewModel.moveStockItem.collectAsState()
    val showConsolidation by viewModel.showConsolidationModal.collectAsState()
    val showReceivingBatch by viewModel.showReceivingBatchModal.collectAsState()
    val showReceivingArchive by viewModel.showReceivingArchiveModal.collectAsState()
    val dispatchModal by viewModel.dispatchModal.collectAsState()
    val showMixedBoxes by viewModel.mixedBoxesModalOpen.collectAsState()
    val showBleModal by viewModel.showBleModal.collectAsState()
    val showCloudModal by viewModel.showCloudModal.collectAsState()
    val allItems by viewModel.allItems.collectAsState()
    val allBarcodes by viewModel.allBarcodes.collectAsState()
    val pairBarcodeReq by viewModel.pairBarcodeModal.collectAsState()
    val pairBarcodeScanned by viewModel.pairBarcodeScannedCode.collectAsState()
    val quickScannerTarget by viewModel.quickScannerTarget.collectAsState()
    val quickScannerContinuous by viewModel.quickScannerContinuous.collectAsState()
    val pendingImportJson by viewModel.pendingBackupImportJson.collectAsState()
    val otaState by viewModel.otaState.collectAsState()
    val rackMapSnapshot by viewModel.rackMapSnapshot.collectAsState()

    var showMoreSheet by remember { mutableStateOf(false) }
    var newReceivingName by remember { mutableStateOf("") }
    var newReceivingWh by remember { mutableStateOf("spodnje") }

    val pendingRepCount = remember(replenishments) { replenishments.count { it.status != "completed" } }
    val hasActiveAudit = remember(auditEntries) { auditEntries.any { it.isCounted } }
    val isSecondaryMoreTab = currentTab == AppTab.RACK_MAP || currentTab == AppTab.REPLENISHMENT || currentTab == AppTab.HISTORY || currentTab == AppTab.SETTINGS

    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(snackbarMsg) {
        val msg = snackbarMsg
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearMessage()
        }
    }

    Scaffold(
        containerColor = SkladisceColors.BgPrimary,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            if (currentTab != AppTab.SCANNER) {
                Surface(
                    color = SkladisceColors.BgHeader,
                    border = BorderStroke(0.5.dp, SkladisceColors.Border)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (isSecondaryMoreTab) {
                                IconButton(
                                    onClick = { viewModel.selectTab(AppTab.HOME) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Domov", tint = SkladisceColors.TextMain)
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF2563EB)))),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Inventory2, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                }
                            }
                            Text(
                                text = when (currentTab) {
                                    AppTab.HOME -> "Skladišče"
                                    AppTab.INVENTORY -> "Zaloga"
                                    AppTab.AUDIT -> "Popis zalog"
                                    AppTab.RACK_MAP -> "Zemljevid regalov"
                                    AppTab.REPLENISHMENT -> "Dopolnitev polic"
                                    AppTab.HISTORY -> "Zgodovina premikov"
                                    AppTab.SETTINGS -> "Nastavitve"
                                    AppTab.SCANNER -> "Kamera"
                                },
                                color = SkladisceColors.TextMain,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Enotna oznaka povezave (brez tehničnega hash-a)
                        val badge = when (cloudStatus.state) {
                            CloudSyncState.SYNCED -> if (cloudStatus.pendingChanges > 0) {
                                CloudBadgeStyle("Čaka ${cloudStatus.pendingChanges}", SkladisceColors.Warning, SkladisceColors.WarningBg, Icons.Default.CloudSync)
                            } else {
                                CloudBadgeStyle("Povezano", SkladisceColors.Success, SkladisceColors.SuccessBg, Icons.Default.CloudDone)
                            }
                            CloudSyncState.SYNCING -> CloudBadgeStyle("Sinhro...", SkladisceColors.Primary, Color(0x2238BDF8), Icons.Default.CloudSync)
                            CloudSyncState.OFFLINE_PENDING -> CloudBadgeStyle("Offline · ${cloudStatus.pendingChanges}", SkladisceColors.Warning, SkladisceColors.WarningBg, Icons.Default.CloudOff)
                            CloudSyncState.OFFLINE -> CloudBadgeStyle("Offline", SkladisceColors.Warning, SkladisceColors.WarningBg, Icons.Default.CloudOff)
                            CloudSyncState.AUTH_REQUIRED -> CloudBadgeStyle("Prijava", SkladisceColors.Warning, SkladisceColors.WarningBg, Icons.Default.Cloud)
                            CloudSyncState.ERROR -> CloudBadgeStyle("Napaka", SkladisceColors.Danger, SkladisceColors.DangerBg, Icons.Default.CloudOff)
                            CloudSyncState.NOT_CONFIGURED -> CloudBadgeStyle("Lokalno", SkladisceColors.TextMuted, SkladisceColors.BgCardElevated, Icons.Default.Cloud)
                        }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(badge.bg)
                                .clickable { viewModel.openCloudModal() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(badge.icon, contentDescription = null, tint = badge.color, modifier = Modifier.size(14.dp))
                            Text(badge.text, color = badge.color, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = SkladisceColors.BgHeader,
                tonalElevation = 0.dp,
                modifier = Modifier.navigationBarsPadding()
            ) {
                NavigationBarItem(
                    selected = currentTab == AppTab.HOME,
                    onClick = { viewModel.selectTab(AppTab.HOME) },
                    icon = { Icon(Icons.Default.Home, contentDescription = "Domov", modifier = Modifier.size(22.dp)) },
                    label = { Text("Domov", fontSize = 10.5.sp, maxLines = 1) },
                    colors = navColors()
                )
                NavigationBarItem(
                    selected = currentTab == AppTab.INVENTORY,
                    onClick = { viewModel.selectTab(AppTab.INVENTORY) },
                    icon = { Icon(Icons.Default.Inventory2, contentDescription = "Zaloga", modifier = Modifier.size(22.dp)) },
                    label = { Text("Zaloga", fontSize = 10.5.sp, maxLines = 1) },
                    colors = navColors()
                )

                // Glavni osrednji gumb za KAMERO
                NavigationBarItem(
                    selected = currentTab == AppTab.SCANNER,
                    onClick = { viewModel.selectTab(AppTab.SCANNER) },
                    icon = {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(
                                    if (currentTab == AppTab.SCANNER) Color(0xFF0EA5E9) else SkladisceColors.Primary
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.QrCodeScanner,
                                contentDescription = "Kamera",
                                tint = Color(0xFF042F2E),
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    },
                    label = {
                        Text(
                            "Kamera",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (currentTab == AppTab.SCANNER) SkladisceColors.Primary else SkladisceColors.TextMain,
                            maxLines = 1
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Color(0xFF042F2E),
                        unselectedIconColor = Color(0xFF042F2E),
                        indicatorColor = Color.Transparent
                    )
                )

                NavigationBarItem(
                    selected = currentTab == AppTab.AUDIT,
                    onClick = { viewModel.selectTab(AppTab.AUDIT) },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (hasActiveAudit) {
                                    Badge(containerColor = SkladisceColors.Primary)
                                }
                            }
                        ) {
                            Icon(Icons.Default.FactCheck, contentDescription = "Inventura", modifier = Modifier.size(22.dp))
                        }
                    },
                    label = { Text("Inventura", fontSize = 10.5.sp, maxLines = 1) },
                    colors = navColors()
                )

                NavigationBarItem(
                    selected = isSecondaryMoreTab,
                    onClick = { showMoreSheet = true },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (pendingRepCount > 0) {
                                    Badge(containerColor = SkladisceColors.Warning) {
                                        Text("$pendingRepCount", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Default.Menu, contentDescription = "Več", modifier = Modifier.size(22.dp))
                        }
                    },
                    label = { Text("Več", fontSize = 10.5.sp, maxLines = 1) },
                    colors = navColors()
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                AppTab.HOME -> HomeScreen(viewModel)
                AppTab.INVENTORY -> InventoryScreen(viewModel)
                AppTab.SCANNER -> ScannerScreen(viewModel)
                AppTab.AUDIT -> AuditScreen(viewModel)
                AppTab.RACK_MAP -> RackMapScreen(viewModel)
                AppTab.REPLENISHMENT -> ReplenishmentScreen(viewModel)
                AppTab.HISTORY -> HistoryScreen(viewModel)
                AppTab.SETTINGS -> SettingsScreen(viewModel)
            }
        }
    }

    // --- SPODNJI MENI "VEČ" ---
    if (showMoreSheet) {
        ModalBottomSheet(
            onDismissRequest = { showMoreSheet = false },
            containerColor = SkladisceColors.BgCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Dodatna orodja", color = SkladisceColors.TextMain, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                HorizontalDivider(color = SkladisceColors.Border)

                MoreSheetItem(
                    title = "Zemljevid regalov",
                    subtitle = "Zasedenost polic A/0/0–Z/5/5 (${rackMapSnapshot.occupiedGridShelves}/${rackMapSnapshot.totalGridShelves})",
                    icon = Icons.Default.GridView,
                    badge = if (rackMapSnapshot.totalGridShelves > 0) "${rackMapSnapshot.occupiedGridShelves}/${rackMapSnapshot.totalGridShelves}" else null,
                    accent = SkladisceColors.Primary
                ) {
                    showMoreSheet = false
                    viewModel.selectTab(AppTab.RACK_MAP)
                }

                MoreSheetItem(
                    title = "Dopolnitev polic",
                    subtitle = if (pendingRepCount > 0) "$pendingRepCount artiklov čaka na polico" else "Nabiralni seznam za trgovino",
                    icon = Icons.Default.ShoppingCart,
                    badge = if (pendingRepCount > 0) "$pendingRepCount" else null,
                    accent = SkladisceColors.Warning
                ) {
                    showMoreSheet = false
                    viewModel.selectTab(AppTab.REPLENISHMENT)
                }
                MoreSheetItem(
                    title = "Mešane škatle",
                    subtitle = "${mixedBoxes.size} pakiranih škatel in tisk 6×6 nalepk",
                    icon = Icons.Default.AllInbox,
                    badge = if (mixedBoxes.isNotEmpty()) "${mixedBoxes.size}" else null,
                    accent = SkladisceColors.Primary
                ) {
                    showMoreSheet = false
                    viewModel.openMixedBoxesModal(0)
                }
                MoreSheetItem(
                    title = "Poveži črtne kode",
                    subtitle = "${allBarcodes.size} povezanih črtnih kod s šiframi",
                    icon = Icons.Default.Link,
                    accent = SkladisceColors.Primary
                ) {
                    showMoreSheet = false
                    viewModel.openPairBarcodeModal()
                }
                MoreSheetItem(
                    title = "Združi razpršene artikle",
                    subtitle = if (scatteredItems.isNotEmpty()) "${scatteredItems.size} artiklov na več regalih" else "Konsolidacija na en regal",
                    icon = Icons.Default.SwapHoriz,
                    badge = if (scatteredItems.isNotEmpty()) "${scatteredItems.size}" else null,
                    accent = SkladisceColors.Accent
                ) {
                    showMoreSheet = false
                    viewModel.openConsolidationModal()
                }
                MoreSheetItem(
                    title = "Zgodovina premikov",
                    subtitle = "Vsi vnosi prevzemov, izdaj in prestavitev",
                    icon = Icons.Default.History,
                    accent = SkladisceColors.Success
                ) {
                    showMoreSheet = false
                    viewModel.selectTab(AppTab.HISTORY)
                }
                MoreSheetItem(
                    title = "Bluetooth prenos (BLE)",
                    subtitle = "Neposredna sinhronizacija med telefoni brez spleta",
                    icon = Icons.Default.Bluetooth,
                    accent = SkladisceColors.Primary
                ) {
                    showMoreSheet = false
                    viewModel.openBleModal()
                }
                MoreSheetItem(
                    title = "Nastavitve, QR nalepke & Izvozi",
                    subtitle = "Strežnik, posodobitve aplikacije, 6×6 QR PDF, CSV/JSON",
                    icon = Icons.Default.Settings,
                    accent = SkladisceColors.TextMain
                ) {
                    showMoreSheet = false
                    viewModel.selectTab(AppTab.SETTINGS)
                }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

    // --- HOST MODALNIH OKEN ---
    if (showStartReceiving) {
        AlertDialog(
            onDismissRequest = { viewModel.closeStartReceivingDialog() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Začni nov prevzem tovornjaka", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newReceivingName,
                        onValueChange = { newReceivingName = it },
                        label = { Text("Naziv pošiljke (opcijsko)") },
                        placeholder = { Text("npr. Jutranji tovornjak Poljska") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Ciljno skladišče prevzema:", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("all" to "Vsa", "spodnje" to "Pohištvo", "zgornje" to "Soft").forEach { (id, lbl) ->
                            FilterChip(
                                selected = newReceivingWh == id,
                                onClick = { newReceivingWh = id },
                                label = { Text(lbl, fontSize = 12.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.closeStartReceivingDialog()
                    viewModel.startReceivingSession(newReceivingName, newReceivingWh)
                    newReceivingName = ""
                }) { Text("Zaženi prevzem") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.closeStartReceivingDialog() }) { Text("Prekliči") }
            }
        )
    }

    // --- VAROVALKE ZA INVENTURO (delujejo tako na zavihku Inventura kot v načinu Kamera -> Popis) ---
    auditBoxChoice?.let { prompt ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissAuditBoxChoice() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Katera škatla artikla ${prompt.item.sku}?", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${prompt.item.name} ima komplet iz ${prompt.item.boxTotal} škatel. Izberi točno škatlo, ki jo držiš:",
                        color = SkladisceColors.TextMuted,
                        fontSize = 12.5.sp
                    )
                    for (b in 1..prompt.item.boxTotal) {
                        Button(
                            onClick = { viewModel.resolveAuditBoxChoice(b) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Škatla $b/${prompt.item.boxTotal}", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { viewModel.dismissAuditBoxChoice() }) { Text("Prekliči") }
            }
        )
    }

    auditWrongShelf?.let { prompt ->
        val boxTag = if (prompt.boxTotal > 1) " (Šk. ${prompt.boxNum}/${prompt.boxTotal})" else ""
        AlertDialog(
            onDismissRequest = { viewModel.dismissAuditWrongShelf() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Artikel na nepričakovani polici", color = SkladisceColors.Warning, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${prompt.itemName}$boxTag (${prompt.sku}) ni knjižen na zaklenjeni polici ${prompt.lockedShelf}.",
                        color = SkladisceColors.TextMain,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (prompt.otherLocations.isNotEmpty()) {
                        val locDesc = prompt.otherLocations.joinToString(", ") { "${it.first} (${it.second} kos)" }
                        Text("Knjiženo drugje: $locDesc", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    } else {
                        Text("Ta škatla trenutno nima knjižene zaloge na nobeni polici.", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    }

                    Button(
                        onClick = { viewModel.resolveAuditWrongShelfAsSurplus() },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Warning),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Preštej na ${prompt.lockedShelf} kot VIŠEK (+1)", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }

                    prompt.otherLocations.forEach { (fromShelf, availCount) ->
                        OutlinedButton(
                            onClick = { viewModel.resolveAuditWrongShelfByMoving(fromShelf, qty = 1) },
                            border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.6f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Prestavi 1 kos: $fromShelf ➔ ${prompt.lockedShelf} (tam: $availCount)",
                                color = SkladisceColors.Primary,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { viewModel.dismissAuditWrongShelf() }) { Text("Prekliči (pomota)") }
            }
        )
    }

    auditFinishShelf?.let { prompt ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissFinishAuditShelf() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Zaključi polico ${prompt.shelf}?", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${prompt.uncountedEntries.size} artiklov na polici ${prompt.shelf} še ni bilo preštetih:",
                        color = SkladisceColors.TextMuted,
                        fontSize = 12.5.sp
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        prompt.uncountedEntries.take(8).forEach { u ->
                            Text(
                                "• ${u.name} (Šk.${u.boxNum}/${u.boxTotal}) · sistem ${u.bookQty} kos",
                                color = SkladisceColors.TextMain,
                                fontSize = 11.5.sp
                            )
                        }
                        if (prompt.uncountedEntries.size > 8) {
                            Text("… in še ${prompt.uncountedEntries.size - 8}", color = SkladisceColors.TextMuted, fontSize = 11.sp)
                        }
                    }
                    Button(
                        onClick = { viewModel.confirmFinishAuditShelf(markMissingAsZero = true) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.DangerBg, contentColor = SkladisceColors.Danger),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Označi manjkajoče kot 0 kos (manjka)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    Button(
                        onClick = { viewModel.confirmFinishAuditShelf(markMissingAsZero = false) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Potrdi knjižno stanje (vse je tu)", color = Color(0xFF032E1E), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { viewModel.dismissFinishAuditShelf() }) { Text("Vrni se na štetje") }
            }
        )
    }

    if (auditConfirmApply) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissApplyAuditResults() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Predogled uskladitve zaloge", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill("${auditDiffSummary.changedEntries.size} sprememb", SkladisceColors.Primary, Color(0x2238BDF8))
                        if (auditDiffSummary.totalSurplus > 0) {
                            StatusPill("+${auditDiffSummary.totalSurplus} višek", SkladisceColors.Success, SkladisceColors.SuccessBg)
                        }
                        if (auditDiffSummary.totalShortage > 0) {
                            StatusPill("−${auditDiffSummary.totalShortage} manko", SkladisceColors.Danger, SkladisceColors.DangerBg)
                        }
                    }
                    if (auditDiffSummary.hasLargeDiff) {
                        Text(
                            "⚠ Pozor: zaznano je večje odstopanje (5+ kos). Preveri pred potrditvijo.",
                            color = SkladisceColors.Warning,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (auditDiffSummary.uncountedCount > 0) {
                        Text(
                            "Nepreštetih pozicij (${auditDiffSummary.uncountedCount}) ne bo spremenilo zaloge.",
                            color = SkladisceColors.TextMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        auditDiffSummary.changedEntries.forEach { e ->
                            val sign = if (e.diff > 0) "+${e.diff}" else "${e.diff}"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(SkladisceColors.BgPrimary)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${e.name} (Šk.${e.boxNum})", color = SkladisceColors.TextMain, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${e.shelf} • ${e.bookQty} ➔ ${e.countedQty} kos", color = SkladisceColors.TextMuted, fontSize = 10.5.sp)
                                }
                                StatusPill(
                                    sign,
                                    if (e.diff > 0) SkladisceColors.Success else SkladisceColors.Danger,
                                    if (e.diff > 0) SkladisceColors.SuccessBg else SkladisceColors.DangerBg
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmApplyAuditResults() },
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success)
                ) { Text("Potrdi in zapiši", color = Color(0xFF032E1E), fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissApplyAuditResults() }) { Text("Prekliči") }
            }
        )
    }

    if (auditConfirmReset) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissResetAuditSession() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Ponastavi popis inventure?", color = SkladisceColors.Danger, fontWeight = FontWeight.Bold) },
            text = { Text("Vsa doslej prešteta števila in zaključene police v tem osnutku bodo izbrisana.", color = SkladisceColors.TextMuted) },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmResetAuditSession() },
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Danger)
                ) { Text("Ponastavi") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissResetAuditSession() }) { Text("Prekliči") }
            }
        )
    }

    addEditModal?.let { req ->
        val itemBarcodes = req.existingItem?.let { ex -> allBarcodes.filter { it.sku == ex.sku } }.orEmpty()
        AddEditItemDialog(
            request = req,
            warehouses = warehouses.map { it.id to it.name },
            pairedBarcodes = itemBarcodes,
            onOpenPairForItem = {
                req.existingItem?.let { ex ->
                    viewModel.openPairBarcodeModal(prefillSku = ex.sku, prefillBoxNum = 1)
                }
            },
            onUnpairBarcode = { viewModel.removeBarcodePairing(it) },
            onGenerateSku = { viewModel.generateRandom7DigitSku() },
            onDismiss = { viewModel.closeAddEditModal() },
            onSave = { isEdit, sku, name, cat, bt, minQ, sc, sl, ct, pwh, unit, notes, boxes ->
                viewModel.saveAddEditItem(isEdit, sku, name, cat, bt, minQ, sc, sl, ct, pwh, unit, notes, boxes)
            },
            onDelete = { viewModel.deleteItem(it) }
        )
    }

    quickStockModal?.let { req ->
        QuickStockChangeDialog(
            req = req,
            onDismiss = { viewModel.closeQuickStockChange() },
            onConfirm = { boxNum, shelf, amount, note ->
                viewModel.confirmQuickStockChange(req.item, req.isReceive, boxNum, shelf, amount, note)
            }
        )
    }

    moveStockItem?.let { item ->
        MoveStockDialog(
            item = item,
            onDismiss = { viewModel.closeMoveStock() },
            onConfirm = { boxNum, fromShelf, toShelf, amount, note ->
                viewModel.confirmMoveStock(item.sku, boxNum, fromShelf, toShelf, amount, note)
            }
        )
    }

    if (showConsolidation) {
        ConsolidationDialog(
            scattered = scatteredItems,
            onDismiss = { viewModel.closeConsolidationModal() },
            onExportPdf = { viewModel.exportConsolidationPdf() },
            onQuickConsolidate = { sku, target -> viewModel.quickConsolidateItem(sku, target) }
        )
    }

    if (showReceivingBatch && activeReceiving != null) {
        ReceivingBatchDialog(
            session = activeReceiving!!,
            onDismiss = { viewModel.closeReceivingBatchModal() },
            onExportPdf = { viewModel.exportReceivingPdf(activeReceiving!!) },
            onFinish = { viewModel.finishReceivingSession() }
        )
    }

    if (showReceivingArchive) {
        ReceivingArchiveDialog(
            sessions = archivedReceiving,
            onDismiss = { viewModel.closeReceivingArchiveModal() },
            onExportPdf = { viewModel.exportReceivingPdf(it) },
            onDelete = { viewModel.deleteArchivedReceivingSession(it) }
        )
    }

    dispatchModal?.let { state ->
        ReceiptDispatchDialog(
            state = state,
            onToggleBoxPicked = { sku, boxNum -> viewModel.toggleDispatchBoxPicked(sku, boxNum) },
            onDismiss = { viewModel.closeReceiptDispatch() },
            onFinish = { viewModel.finishReceiptDispatch() }
        )
    }

    if (showMixedBoxes) {
        MixedBoxesDialog(viewModel = viewModel)
    }

    if (showBleModal) {
        BleMeshDialog(
            syncHeader = syncHeader,
            bleStatus = bleStatus,
            onDismiss = { viewModel.closeBleModal() },
            onForceSync = { viewModel.forceBleSync() },
            onManualSend = { viewModel.startBleManualSend() },
            onManualReceive = { viewModel.startBleManualReceive() },
            onCancelManual = { viewModel.cancelBleManual() }
        )
    }

    if (showCloudModal) {
        CloudSyncDialog(
            status = cloudStatus,
            onDismiss = { viewModel.closeCloudModal() },
            onTestConnection = { viewModel.testCloudConnection(it) },
            onLogin = { url, user, pass -> viewModel.loginCloud(url, user, pass) },
            onSyncNow = { viewModel.syncCloudNow() },
            onLogout = { viewModel.logoutCloud() },
            onToggleAutoSync = { viewModel.setCloudAutoSync(it) }
        )
    }

    pairBarcodeReq?.let { req ->
        PairBarcodeDialog(
            request = req,
            allItems = allItems,
            barcodes = allBarcodes,
            scannedCode = pairBarcodeScanned,
            onClearScannedCode = { viewModel.clearPairBarcodeScannedCode() },
            onRequestScanBarcode = { viewModel.openQuickScanner(QuickScannerTarget.PAIR_BARCODE, continuous = false) },
            onSave = { bc, sku, boxNum, label -> viewModel.saveBarcodePairing(bc, sku, boxNum, label) },
            onDelete = { viewModel.removeBarcodePairing(it) },
            onDismiss = { viewModel.closePairBarcodeModal() }
        )
    }

    if (quickScannerTarget != QuickScannerTarget.NONE) {
        QuickCameraScannerDialog(
            target = quickScannerTarget,
            continuousMode = quickScannerContinuous,
            onToggleContinuous = { viewModel.toggleQuickScannerContinuous() },
            onDetectedCode = { code, boxNum -> viewModel.onQuickScannerDetected(code, boxNum) },
            onDismiss = { viewModel.closeQuickScanner() }
        )
    }

    if (pendingImportJson != null) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingBackupImport() },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Uvoz varnostne kopije (JSON)?", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = { Text("Združim prejete podatke o zalogah in dnevnikih z lokalno SQLite bazo?", color = SkladisceColors.TextMuted) },
            confirmButton = {
                Button(onClick = { viewModel.confirmPendingBackupImport() }) {
                    Text("Uvozi in združi")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissPendingBackupImport() }) { Text("Prekliči") }
            }
        )
    }

    val otaRelease = otaState.availableRelease
    if (otaState.showPromptDialog && otaRelease != null) {
        val sizeMb = String.format(java.util.Locale.US, "%.1f MB", otaRelease.sizeBytes / 1048576.0)
        AlertDialog(
            onDismissRequest = { if (!otaRelease.mandatory && !otaState.isDownloading) viewModel.dismissOtaPrompt() },
            containerColor = SkladisceColors.BgCard,
            title = {
                Text(
                    text = if (otaRelease.mandatory) "Obvezna posodobitev v${otaRelease.versionName}" else "Nova različica v${otaRelease.versionName}",
                    color = SkladisceColors.TextMain,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Velikost paketa: $sizeMb (preverjeno s SHA-256)", color = SkladisceColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    if (otaRelease.changelog.isNotBlank()) {
                        Text(otaRelease.changelog, color = SkladisceColors.TextMain, fontSize = 13.sp)
                    }
                    if (otaState.isDownloading) {
                        LinearProgressIndicator(
                            progress = { (otaState.downloadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(otaState.statusMessage, color = SkladisceColors.TextMuted, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.startAppUpdateDownloadAndInstall() },
                    enabled = !otaState.isDownloading
                ) {
                    val label = when {
                        otaState.isDownloading -> "Prenašam..."
                        otaState.pendingInstallFile != null -> "Namesti zdaj"
                        else -> "Posodobi zdaj"
                    }
                    Text(label, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                if (!otaRelease.mandatory && !otaState.isDownloading) {
                    TextButton(onClick = { viewModel.dismissOtaPrompt() }) { Text("Kasneje") }
                }
            }
        )
    }
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = SkladisceColors.Primary,
    selectedTextColor = SkladisceColors.Primary,
    unselectedIconColor = SkladisceColors.TextMuted,
    unselectedTextColor = SkladisceColors.TextMuted,
    indicatorColor = Color(0x2238BDF8)
)

@Composable
private fun MoreSheetItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    badge: String? = null,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SkladisceColors.BgPrimary,
        border = BorderStroke(1.dp, SkladisceColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                Text(subtitle, color = SkladisceColors.TextMuted, fontSize = 11.5.sp)
            }
            if (!badge.isNullOrBlank()) {
                StatusPill(badge, accent, accent.copy(alpha = 0.18f))
            }
        }
    }
}

private data class CloudBadgeStyle(
    val text: String,
    val color: Color,
    val bg: Color,
    val icon: ImageVector
)
