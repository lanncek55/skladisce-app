package si.skladisce.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.data.model.MoveStep
import si.skladisce.app.data.model.MoveWorkflowState
import si.skladisce.app.scanner.NativeCameraController
import si.skladisce.app.scanner.NativeCameraPreview
import si.skladisce.app.ui.ActiveScanCardState
import si.skladisce.app.ui.LookupResultState
import si.skladisce.app.ui.MainViewModel
import si.skladisce.app.ui.ScannerMode
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill
import kotlin.math.max

@Composable
fun ScannerScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scannerMode by viewModel.scannerMode.collectAsState()
    val isAutoScan by viewModel.isAutoScanEnabled.collectAsState()
    val isStaticBusy by viewModel.isStaticScanBusy.collectAsState()
    val activeShelf by viewModel.activeShelfCode.collectAsState()
    val scanCard by viewModel.currentScanResult.collectAsState()
    val lookupResult by viewModel.lookupResult.collectAsState()
    val moveWorkflow by viewModel.moveWorkflow.collectAsState()
    val warehouses by viewModel.warehouses.collectAsState()
    val allItems by viewModel.allItems.collectAsState()
    val activeReceiving by viewModel.activeReceivingSession.collectAsState()
    val pendingPairBarcode by viewModel.pendingPairBarcode.collectAsState()

    val auditEntries by viewModel.auditEntries.collectAsState()
    val auditShelfFilter by viewModel.auditShelfFilter.collectAsState()
    val auditItemFilter by viewModel.auditItemFilter.collectAsState()
    val auditShelves by viewModel.auditShelfSummaries.collectAsState()
    val auditLastFeedback by viewModel.auditLastFeedback.collectAsState()
    val auditDiffSummary by viewModel.auditDiffSummary.collectAsState()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasCameraPermission = granted }

    var pickIsReceipt by remember { mutableStateOf(false) }
    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            viewModel.processGalleryUriForScanner(uri, isReceipt = pickIsReceipt)
        }
    }

    var showManualDialog by remember { mutableStateOf(false) }
    var manualInput by remember { mutableStateOf("") }
    var showShelfDialog by remember { mutableStateOf(false) }
    var shelfDialogInput by remember { mutableStateOf("") }

    val cameraController = remember { NativeCameraController() }

    val hasBottomSheetOverlay = scanCard != null ||
        lookupResult != null ||
        (scannerMode == ScannerMode.MOVE && moveWorkflow.step == MoveStep.CONFIRM)

    val analysisActive = !hasBottomSheetOverlay &&
        !isStaticBusy &&
        scannerMode != ScannerMode.RECEIPT

    val autoEnabledForPreview = isAutoScan &&
        analysisActive &&
        pendingPairBarcode == null

    if (scannerMode == ScannerMode.AUDIT) {
        // --- DELJENI ZASLON ZA INVENTURO (43% kamera + povratna vrstica + 57% polica) ---
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SkladisceColors.BgPrimary)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.43f)
                    .background(Color.Black)
            ) {
                if (hasCameraPermission) {
                    NativeCameraPreview(
                        modifier = Modifier.fillMaxSize(),
                        controller = cameraController,
                        isAutoScanEnabled = autoEnabledForPreview,
                        isAnalysisActive = analysisActive,
                        showIdleReticle = analysisActive,
                        pendingPairBarcode = pendingPairBarcode,
                        onScanEvent = { event -> viewModel.onScannerEvent(event) }
                    )
                } else {
                    CameraPermissionPrompt(onRequest = { cameraPermLauncher.launch(Manifest.permission.CAMERA) })
                }

                // Zgornji HUD v načinu Popis
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SmallCamChip(
                        icon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = Color.White, modifier = Modifier.size(14.dp)) },
                        text = if (auditShelfFilter == "all") "Vse police" else "Polica: $auditShelfFilter",
                        bgColor = Color(0xCC1E1B4B),
                        textColor = SkladisceColors.Primary,
                        onClick = {
                            if (auditShelfFilter != "all") viewModel.setAuditShelfFilter("all")
                        }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        SmallCamChip(
                            icon = {},
                            text = if (isAutoScan) "Auto" else "Tap",
                            bgColor = if (isAutoScan) Color(0xCC064E3B) else Color(0xCC0F172A),
                            textColor = Color.White,
                            onClick = { viewModel.toggleAutoScan() }
                        )
                        TorchAndZoomChips(cameraController)
                        SmallCamChip(
                            icon = { Icon(Icons.Default.Keyboard, null, tint = Color.White, modifier = Modifier.size(14.dp)) },
                            text = "",
                            bgColor = Color(0xCC0F172A),
                            textColor = Color.White,
                            onClick = {
                                manualInput = ""
                                showManualDialog = true
                            }
                        )
                    }
                }

                pendingPairBarcode?.let { code ->
                    PendingBarcodeMiniChip(
                        code = code,
                        onOpenList = {
                            viewModel.openPairBarcodeModal(prefillBarcode = code)
                            viewModel.clearPendingPairBarcode()
                        },
                        onDismiss = { viewModel.clearPendingPairBarcode() },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(8.dp)
                    )
                }
            }

            // Vrstica zadnjega skena z gumbom Razveljavi
            auditLastFeedback?.let { fb ->
                Surface(
                    color = if (fb.isWarning) Color(0xFF332309) else Color(0xFF0A2E23),
                    border = BorderStroke(
                        1.dp,
                        if (fb.isWarning) SkladisceColors.Warning.copy(alpha = 0.6f) else SkladisceColors.Success.copy(alpha = 0.6f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = fb.summaryText,
                            color = if (fb.isWarning) SkladisceColors.Warning else SkladisceColors.Success,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { viewModel.undoLastAuditScan() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Undo, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Razveljavi", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Spodnji del: izbira police ali seznam na zaklenjeni polici
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.57f)
            ) {
                if (auditShelfFilter == "all") {
                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            Text(
                                "Poskeniraj QR nalepko regala ali izberi polico spodaj:",
                                color = SkladisceColors.Primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp
                            )
                        }
                        items(auditShelves, key = { it.shelf }) { sh ->
                            val iconTxt = when {
                                sh.isCompleted -> "✅"
                                sh.countedPositions > 0 -> "🔄"
                                else -> "⬜"
                            }
                            SkladisceCard(
                                borderColor = if (sh.isCompleted) SkladisceColors.Success.copy(alpha = 0.5f) else SkladisceColors.Border,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.setAuditShelfFilter(sh.shelf) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("$iconTxt  ${sh.shelf}", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text("${sh.countedPositions}/${sh.totalPositions} poz.", color = SkladisceColors.TextMuted, fontSize = 11.5.sp)
                                        if (sh.diffPositions > 0) {
                                            StatusPill("${sh.diffPositions} razl.", SkladisceColors.Danger, SkladisceColors.DangerBg)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val shelfEntries = remember(auditEntries, auditShelfFilter, auditItemFilter) {
                        val byShelf = auditEntries.filter { it.shelf.equals(auditShelfFilter, ignoreCase = true) }
                        when (auditItemFilter) {
                            "uncounted" -> byShelf.filter { !it.isCounted }
                            "diff" -> byShelf.filter { it.isCounted && it.diff != 0 }
                            "matched" -> byShelf.filter { it.isCounted && it.diff == 0 }
                            else -> byShelf
                        }
                    }
                    val shelfSummary = auditShelves.firstOrNull { it.shelf.equals(auditShelfFilter, ignoreCase = true) }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "all" to "Vse",
                            "uncounted" to "Neprešteto",
                            "diff" to "Odstopanja",
                            "matched" to "OK"
                        ).forEach { (id, lbl) ->
                            FilterChip(
                                selected = auditItemFilter == id,
                                onClick = { viewModel.setAuditItemFilter(id) },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (shelfEntries.isEmpty()) {
                            item {
                                Text(
                                    "Na tej polici ni prikazanih pozicij za izbrani filter.",
                                    color = SkladisceColors.TextMuted,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        } else {
                            items(shelfEntries, key = { it.key }) { entry ->
                                CompactAuditRowCard(
                                    entry = entry,
                                    onDec = { viewModel.updateAuditEntryCount(entry.key, (if (entry.isCounted) entry.countedQty else 0) - 1) },
                                    onInc = { viewModel.updateAuditEntryCount(entry.key, (if (entry.isCounted) entry.countedQty else 0) + 1) },
                                    onMatch = { viewModel.matchAuditEntryToBook(entry.key) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(SkladisceColors.BgHeader)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isDone = shelfSummary?.isCompleted == true
                        Button(
                            onClick = {
                                if (isDone) viewModel.reopenAuditShelf(auditShelfFilter)
                                else viewModel.requestFinishAuditShelf(auditShelfFilter)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isDone) SkladisceColors.BgCardElevated else SkladisceColors.Success
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(1f).height(38.dp)
                        ) {
                            Text(
                                if (isDone) "Odpri polico" else "Zaključi $auditShelfFilter",
                                color = if (isDone) SkladisceColors.TextMain else Color(0xFF032E1E),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = { viewModel.requestApplyAuditResults() },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.weight(0.9f).height(38.dp)
                        ) {
                            Text("Preglej (${auditDiffSummary.changedEntries.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            ScannerModeSwitcherBar(
                activeMode = scannerMode,
                onSelectMode = { viewModel.setScannerMode(it) }
            )
        }
    } else {
        // --- CELOZASLONSKA KAMERA ZA PREGLED / PREVZEM / 3-KORAČNI PREMIK / RAČUN ---
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            if (hasCameraPermission) {
                NativeCameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    controller = cameraController,
                    isAutoScanEnabled = autoEnabledForPreview,
                    isAnalysisActive = analysisActive,
                    showIdleReticle = analysisActive && scannerMode != ScannerMode.RECEIPT,
                    pendingPairBarcode = pendingPairBarcode,
                    onScanEvent = { event -> viewModel.onScannerEvent(event) }
                )
            } else {
                CameraPermissionPrompt(onRequest = { cameraPermLauncher.launch(Manifest.permission.CAMERA) })
            }

            // Vizualni okvir za slikanje računa
            if (scannerMode == ScannerMode.RECEIPT && !isStaticBusy) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width * 0.84f
                    val h = size.height * 0.62f
                    val left = (size.width - w) / 2f
                    val top = (size.height - h) / 2.2f
                    drawRoundRect(
                        color = Color(0xFFF59E0B),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        cornerRadius = CornerRadius(18f, 18f),
                        style = Stroke(
                            width = 3f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(22f, 14f), 0f)
                        )
                    )
                }
            }

            // Zgornji HUD + Kontekst
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when (scannerMode) {
                        ScannerMode.RECEIVE -> {
                            SmallCamChip(
                                icon = { Icon(Icons.Default.QrCode2, null, tint = SkladisceColors.Primary, modifier = Modifier.size(14.dp)) },
                                text = if (activeShelf.isBlank()) "Regal: Izberi" else "Regal: $activeShelf",
                                bgColor = Color(0xCC0F172A),
                                textColor = Color.White,
                                onClick = {
                                    shelfDialogInput = activeShelf.ifBlank { "A/0/0" }
                                    showShelfDialog = true
                                }
                            )
                        }
                        ScannerMode.MOVE -> {
                            val stepLabel = when (moveWorkflow.step) {
                                MoveStep.SCAN_SOURCE_SHELF -> "Premik 1/3"
                                MoveStep.SCAN_ITEM -> "Premik 2/3"
                                MoveStep.SCAN_TARGET_SHELF -> "Premik 3/3"
                                MoveStep.CONFIRM -> "Potrditev"
                            }
                            SmallCamChip(
                                icon = { Icon(Icons.Default.SwapHoriz, null, tint = SkladisceColors.Primary, modifier = Modifier.size(14.dp)) },
                                text = stepLabel,
                                bgColor = Color(0xCC0B2239),
                                textColor = SkladisceColors.Primary,
                                onClick = { viewModel.moveStepBack() }
                            )
                        }
                        ScannerMode.RECEIPT -> {
                            SmallCamChip(
                                icon = { Icon(Icons.Default.ReceiptLong, null, tint = Color.Black, modifier = Modifier.size(14.dp)) },
                                text = "Izdaja po računu",
                                bgColor = SkladisceColors.Warning,
                                textColor = Color.Black,
                                onClick = {}
                            )
                        }
                        else -> {
                            SmallCamChip(
                                icon = {},
                                text = if (isAutoScan) "⚡ Auto sken" else "👆 Tap na škatlo",
                                bgColor = if (isAutoScan) Color(0xCC064E3B) else Color(0xCC0C4A6E),
                                textColor = Color.White,
                                onClick = { viewModel.toggleAutoScan() }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (scannerMode == ScannerMode.RECEIVE) {
                            SmallCamChip(
                                icon = {},
                                text = if (isAutoScan) "Auto" else "Tap",
                                bgColor = if (isAutoScan) Color(0xCC064E3B) else Color(0xCC0F172A),
                                textColor = Color.White,
                                onClick = { viewModel.toggleAutoScan() }
                            )
                        }
                        TorchAndZoomChips(cameraController)
                        SmallCamChip(
                            icon = { Icon(Icons.Default.Keyboard, null, tint = Color.White, modifier = Modifier.size(14.dp)) },
                            text = "Vnos",
                            bgColor = Color(0xCC0F172A),
                            textColor = Color.White,
                            onClick = {
                                manualInput = ""
                                showManualDialog = true
                            }
                        )
                    }
                }

                // Oznaka aktivnega prevzema tovornjaka (če teče v načinu Prevzem)
                if (scannerMode == ScannerMode.RECEIVE && activeReceiving != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xCC064E3B),
                        border = BorderStroke(1.dp, SkladisceColors.Success.copy(alpha = 0.6f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.openReceivingBatchModal() }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "🚚 Prevzem: ${activeReceiving!!.name} (${activeReceiving!!.totalBoxes} šk.)",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text("Pregled →", color = SkladisceColors.Success, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }

                // 3-KORAČNA PASICA ZA PREMIK
                if (scannerMode == ScannerMode.MOVE && moveWorkflow.step != MoveStep.CONFIRM) {
                    MoveWizardHeaderOverlay(
                        state = moveWorkflow,
                        allItems = allItems,
                        onBack = { viewModel.moveStepBack() },
                        onReset = { viewModel.moveReset(keepLastSource = false) },
                        onUseLastSource = { viewModel.moveUseLastSourceShelf() },
                        onPickFallbackItem = { item -> viewModel.moveSelectItemDirectly(item.sku, null) },
                        onOpenManual = {
                            manualInput = ""
                            showManualDialog = true
                        }
                    )
                }
            }

            if (isStaticBusy) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xAA0B0F19)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(color = SkladisceColors.Primary)
                        Text("Analiza slike...", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }

            // SPODNJA CONA (Nepovezana koda + gumbi načina + Mode Bar ALI spodnji predal rezultata)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
            ) {
                if (!hasBottomSheetOverlay) {
                    pendingPairBarcode?.let { unknownCode ->
                        PendingBarcodeMiniChip(
                            code = unknownCode,
                            onOpenList = {
                                viewModel.openPairBarcodeModal(prefillBarcode = unknownCode)
                                viewModel.clearPendingPairBarcode()
                            },
                            onDismiss = { viewModel.clearPendingPairBarcode() },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }

                    if (scannerMode == ScannerMode.RECEIVE) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    cameraController.captureHighResBitmap(
                                        onCaptured = { bmp -> viewModel.processBitmapForScanner(bmp, isReceipt = false) },
                                        onError = { err -> viewModel.showMessage("HD zajem ni uspel: ${err.message}") }
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xCC0284C7)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("HD zajem", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            OutlinedButton(
                                onClick = {
                                    pickIsReceipt = false
                                    galleryLauncher.launch("image/*")
                                },
                                colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0xCC0F172A)),
                                border = BorderStroke(1.dp, SkladisceColors.Border),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(0.8f),
                                contentPadding = PaddingValues(vertical = 8.dp)
                            ) {
                                Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(16.dp), tint = Color.White)
                                Spacer(Modifier.width(5.dp))
                                Text("Galerija", fontSize = 12.sp, color = Color.White)
                            }
                        }
                    } else if (scannerMode == ScannerMode.RECEIPT) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = {
                                    cameraController.captureHighResBitmap(
                                        onCaptured = { bmp -> viewModel.processBitmapForScanner(bmp, isReceipt = true) },
                                        onError = { err -> viewModel.showMessage("Napaka zajema: ${err.message}") }
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Warning),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1.3f).height(48.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, null, tint = Color.Black, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Slikaj račun", color = Color.Black, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    pickIsReceipt = true
                                    galleryLauncher.launch("image/*")
                                },
                                colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0xCC0F172A)),
                                border = BorderStroke(1.dp, SkladisceColors.Border),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(0.8f).height(48.dp)
                            ) {
                                Icon(Icons.Default.PhotoLibrary, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Galerija", color = Color.White, fontSize = 12.5.sp)
                            }
                        }
                    }

                    ScannerModeSwitcherBar(
                        activeMode = scannerMode,
                        onSelectMode = { viewModel.setScannerMode(it) }
                    )
                }

                // Spodnji predali rezultatov
                when {
                    scannerMode == ScannerMode.MOVE && moveWorkflow.step == MoveStep.CONFIRM -> {
                        MoveConfirmBottomSheet(
                            state = moveWorkflow,
                            onSelectBox = { viewModel.moveSelectBox(it) },
                            onChangeQty = { viewModel.moveSetQuantity(it) },
                            onBack = { viewModel.moveStepBack() },
                            onConfirm = { viewModel.executeMoveWorkflow() }
                        )
                    }
                    scanCard != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 520.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            ScanResultConfirmCard(
                                card = scanCard!!,
                                warehouses = warehouses.map { it.id to it.name },
                                onDismiss = { viewModel.clearScanResult() },
                                onNameChange = { viewModel.updateScanCardName(it) },
                                onBoxCurrentChange = { viewModel.updateScanCardBoxCurrent(it) },
                                onWarehouseChange = { viewModel.updateScanCardWarehouse(it) },
                                onLocationChange = { viewModel.updateScanCardLocation(it) },
                                onPiecesChange = { viewModel.updateScanCardPieces(it) },
                                onMultiplierChange = { viewModel.updateScanCardMultiplier(it) },
                                onReceive = { viewModel.executeScannerStockChange(isReceive = true) },
                                onIssue = { viewModel.executeScannerStockChange(isReceive = false) },
                                onOpenFullAdd = { viewModel.openAddModalFromScanCard() },
                                onPairBarcode = { viewModel.openPairBarcodeModal(prefillBarcode = scanCard!!.barcode) }
                            )
                        }
                    }
                    lookupResult != null -> {
                        LookupResultBottomSheet(
                            result = lookupResult!!,
                            allItems = allItems,
                            onDismiss = { viewModel.clearLookupResult() },
                            onQuickChange = { item, isReceive ->
                                viewModel.clearLookupResult()
                                viewModel.openQuickStockChange(item, isReceive = isReceive)
                            },
                            onStartMoveFromLookup = { shelfCode, item ->
                                viewModel.clearLookupResult()
                                viewModel.openScanner(ScannerMode.MOVE, shelfCode = shelfCode)
                                if (item != null) {
                                    viewModel.moveSelectItemDirectly(item.sku, null)
                                }
                            },
                            onEditItem = { item ->
                                viewModel.clearLookupResult()
                                viewModel.openEditItemModal(item)
                            },
                            onReplenishItem = { item ->
                                viewModel.clearLookupResult()
                                viewModel.lookupReplenishmentSku(item.sku)
                                viewModel.selectTab(si.skladisce.app.ui.AppTab.REPLENISHMENT)
                            },
                            onAuditShelf = { shelfCode ->
                                viewModel.clearLookupResult()
                                viewModel.openScanner(ScannerMode.AUDIT, shelfCode = shelfCode)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        val hintLabel = when (scannerMode) {
            ScannerMode.MOVE -> when (moveWorkflow.step) {
                MoveStep.SCAN_SOURCE_SHELF -> "Začetni regal (npr. A/0/0)"
                MoveStep.SCAN_ITEM -> "Šifra artikla (SKU) ali črtna koda"
                MoveStep.SCAN_TARGET_SHELF -> "Končni regal (npr. B/1/0)"
                MoveStep.CONFIRM -> "Šifra ali regal"
            }
            ScannerMode.AUDIT -> "Šifra artikla ali oznaka regala (A/0/0)"
            else -> "7-mestna šifra, črtna koda ali regal"
        }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Ročni vnos", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = manualInput,
                    onValueChange = { manualInput = it },
                    label = { Text(hintLabel) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    val v = manualInput.trim()
                    showManualDialog = false
                    if (v.isNotEmpty()) viewModel.manualLookupSku(v)
                }) { Text("Potrdi") }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) { Text("Prekliči") }
            }
        )
    }

    if (showShelfDialog) {
        AlertDialog(
            onDismissRequest = { showShelfDialog = false },
            containerColor = SkladisceColors.BgCard,
            title = { Text("Spremeni aktivni regal", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = shelfDialogInput,
                    onValueChange = { shelfDialogInput = it },
                    label = { Text("Oznaka regala (npr. A/0/0)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.setManualActiveShelf(shelfDialogInput)
                    showShelfDialog = false
                }) { Text("Nastavi") }
            },
            dismissButton = {
                TextButton(onClick = { showShelfDialog = false }) { Text("Prekliči") }
            }
        )
    }
}

@Composable
private fun ScannerModeSwitcherBar(
    activeMode: ScannerMode,
    onSelectMode: (ScannerMode) -> Unit
) {
    Surface(
        color = Color(0xEE0B1220),
        border = BorderStroke(0.5.dp, SkladisceColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ScannerMode.entries.forEach { mode ->
                val selected = mode == activeMode
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (selected) SkladisceColors.Primary else Color(0xFF172236),
                    border = BorderStroke(1.dp, if (selected) SkladisceColors.Primary else SkladisceColors.Border),
                    modifier = Modifier.clickable { onSelectMode(mode) }
                ) {
                    Text(
                        text = mode.label,
                        color = if (selected) Color(0xFF042F2E) else SkladisceColors.TextMain,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MoveWizardHeaderOverlay(
    state: MoveWorkflowState,
    allItems: List<InventoryItem>,
    onBack: () -> Unit,
    onReset: () -> Unit,
    onUseLastSource: () -> Unit,
    onPickFallbackItem: (InventoryItem) -> Unit,
    onOpenManual: () -> Unit
) {
    val shelfItems = remember(state.step, state.sourceShelf, allItems) {
        if (state.step != MoveStep.SCAN_ITEM || state.sourceShelf.isBlank()) emptyList()
        else allItems.filter { item ->
            item.breakdown.any { b ->
                b.locations.any { l -> l.boxId == null && l.count > 0 && l.name.equals(state.sourceShelf, ignoreCase = true) }
            }
        }
    }

    SkladisceCard(
        borderColor = if (state.errorHint != null) SkladisceColors.Warning else SkladisceColors.Primary.copy(alpha = 0.65f),
        containerColor = Color(0xDD0B1526),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StepBadge("1. ${state.sourceShelf.ifBlank { "Začetni QR" }}", active = state.step == MoveStep.SCAN_SOURCE_SHELF, done = state.sourceShelf.isNotBlank(), Modifier.weight(1f))
                StepBadge("2. ${state.sku.ifBlank { "Artikel" }}", active = state.step == MoveStep.SCAN_ITEM, done = state.sku.isNotBlank(), Modifier.weight(1f))
                StepBadge("3. ${state.targetShelf.ifBlank { "Končni QR" }}", active = state.step == MoveStep.SCAN_TARGET_SHELF, done = state.targetShelf.isNotBlank(), Modifier.weight(1f))
            }

            val instruction = when (state.step) {
                MoveStep.SCAN_SOURCE_SHELF -> "1. Poskeniraj QR ZAČETNEGA regala (od kod jemlješ)."
                MoveStep.SCAN_ITEM -> "2. Poskeniraj škatlo ali črtno kodo na ${state.sourceShelf}."
                MoveStep.SCAN_TARGET_SHELF -> "3. Poskeniraj QR KONČNEGA regala za ${state.itemName}."
                MoveStep.CONFIRM -> "Potrdi premik."
            }
            Text(instruction, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)

            state.errorHint?.let { err ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x55EF4444))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(err, color = Color(0xFFFCA5A5), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (state.step == MoveStep.SCAN_SOURCE_SHELF && state.lastSourceShelf.isNotBlank()) {
                    AssistMiniChip("Ponovi ${state.lastSourceShelf}", SkladisceColors.Primary) { onUseLastSource() }
                }
                if (state.step != MoveStep.SCAN_SOURCE_SHELF) {
                    AssistMiniChip("← Korak nazaj", SkladisceColors.TextMain) { onBack() }
                    AssistMiniChip("Začni znova", SkladisceColors.TextMuted) { onReset() }
                }
                AssistMiniChip("Vpiši ročno", SkladisceColors.Primary) { onOpenManual() }
            }

            if (shelfItems.isNotEmpty()) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    shelfItems.take(8).forEach { it ->
                        AssistMiniChip("${it.sku} • ${it.name.take(18)}", SkladisceColors.Success) {
                            onPickFallbackItem(it)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepBadge(text: String, active: Boolean, done: Boolean, modifier: Modifier = Modifier) {
    val bg = when {
        active -> SkladisceColors.Primary
        done -> SkladisceColors.SuccessBg
        else -> SkladisceColors.BgCardElevated
    }
    val fg = when {
        active -> Color(0xFF042F2E)
        done -> SkladisceColors.Success
        else -> SkladisceColors.TextMuted
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AssistMiniChip(text: String, color: Color, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xCC111C2E),
        border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun MoveConfirmBottomSheet(
    state: MoveWorkflowState,
    onSelectBox: (Int) -> Unit,
    onChangeQty: (Int) -> Unit,
    onBack: () -> Unit,
    onConfirm: () -> Unit
) {
    SkladisceCard(
        borderColor = SkladisceColors.Success,
        containerColor = Color(0xFF0F1B2E),
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("POTRDI PREMIK MED REGALI", color = SkladisceColors.Success, fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                TextButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                    Text("Nazaj", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF091221))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusPill(state.sourceShelf, SkladisceColors.Warning, SkladisceColors.WarningBg)
                Text("  ➔  ", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                StatusPill(state.targetShelf, SkladisceColors.Success, SkladisceColors.SuccessBg)
            }

            Column {
                Text("${state.sku} • Šk. ${state.boxNum}/${state.boxTotal}", color = SkladisceColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(state.itemName, color = SkladisceColors.TextMain, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                Text("Na voljo na ${state.sourceShelf}: ${state.availableQtyOnSource} kos", color = SkladisceColors.TextMuted, fontSize = 12.sp)
            }

            if (state.availableBoxesOnSource.size > 1) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Škatla:", color = SkladisceColors.TextMuted, fontSize = 11.5.sp)
                    state.availableBoxesOnSource.keys.sorted().forEach { b ->
                        FilterChip(
                            selected = state.boxNum == b,
                            onClick = { onSelectBox(b) },
                            label = { Text("$b/${state.boxTotal} (${state.availableBoxesOnSource[b]} kos)", fontSize = 11.sp) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = { onChangeQty(state.quantity - 1) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(38.dp)
                    ) { Text("−", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
                    Text("${state.quantity}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 20.sp)
                    OutlinedButton(
                        onClick = { onChangeQty(state.quantity + 1) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(38.dp)
                    ) { Text("+", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
                }
                OutlinedButton(
                    onClick = { onChangeQty(max(1, state.availableQtyOnSource)) },
                    border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.5f))
                ) {
                    Text("Vse (${state.availableQtyOnSource})", color = SkladisceColors.Primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Text(
                    "PREMAKNI ${state.quantity} KOS (${state.sourceShelf} ➔ ${state.targetShelf})",
                    color = Color(0xFF032E1E),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
private fun LookupResultBottomSheet(
    result: LookupResultState,
    allItems: List<InventoryItem>,
    onDismiss: () -> Unit,
    onQuickChange: (InventoryItem, Boolean) -> Unit,
    onStartMoveFromLookup: (String, InventoryItem?) -> Unit,
    onEditItem: (InventoryItem) -> Unit,
    onReplenishItem: (InventoryItem) -> Unit,
    onAuditShelf: (String) -> Unit
) {
    SkladisceCard(
        borderColor = SkladisceColors.Primary,
        containerColor = Color(0xFF0F1B2E),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .padding(8.dp)
    ) {
        when (result) {
            is LookupResultState.ItemFound -> {
                val item = result.item
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(item.sku, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                                if (result.scannedBoxNum != null && item.boxTotal > 1) {
                                    StatusPill("Šk. ${result.scannedBoxNum}/${item.boxTotal}", SkladisceColors.Primary, Color(0x2238BDF8))
                                }
                            }
                            Text(item.name, color = SkladisceColors.TextMain, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                            Text("Skupaj kompletov: ${item.completeSets} ${item.unit} • Glavni: ${item.primaryShelf}", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF0A1220))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        item.breakdown.forEach { b ->
                            val locsText = b.locations.filter { it.count > 0 }.joinToString(", ") { "${it.name} (${it.count})" }
                                .ifBlank { b.location }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Škatla ${b.boxNum}/${b.boxTotal}: $locsText", color = SkladisceColors.TextMuted, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                                Text("${b.count} kos", color = if (b.count == 0) SkladisceColors.Danger else SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = { onQuickChange(item, true) },
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.SuccessBg, contentColor = SkladisceColors.Success),
                            modifier = Modifier.weight(1f)
                        ) { Text("+ Prevzem", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        Button(
                            onClick = { onQuickChange(item, false) },
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.DangerBg, contentColor = SkladisceColors.Danger),
                            modifier = Modifier.weight(1f)
                        ) { Text("− Izdaja", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onStartMoveFromLookup(item.primaryShelf, item) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.SwapHoriz, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Premik", fontSize = 11.5.sp)
                        }
                        OutlinedButton(
                            onClick = { onReplenishItem(item) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ShoppingCart, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Dopolni", fontSize = 11.5.sp)
                        }
                        OutlinedButton(
                            onClick = { onEditItem(item) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Edit, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Uredi", fontSize = 11.5.sp)
                        }
                    }
                }
            }
            is LookupResultState.ShelfFound -> {
                val itemsOnShelf = remember(result.shelfCode, allItems) {
                    allItems.mapNotNull { item ->
                        val qty = item.breakdown.sumOf { b ->
                            b.locations.filter { l -> l.boxId == null && l.count > 0 && l.name.equals(result.shelfCode, ignoreCase = true) }
                                .sumOf { it.count }
                        }
                        if (qty > 0) item to qty else null
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text("VSEBINA REGALA", color = SkladisceColors.TextMuted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            Text("${result.shelfCode} (${result.displayName})", color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 17.sp)
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted)
                        }
                    }

                    if (itemsOnShelf.isEmpty()) {
                        Text("Na tem regalu trenutno ni knjižene zaloge.", color = SkladisceColors.TextMuted, fontSize = 12.5.sp)
                    } else {
                        itemsOnShelf.forEach { (item, qty) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFF0A1220))
                                    .clickable { onStartMoveFromLookup(result.shelfCode, item) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, color = SkladisceColors.TextMain, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                                    Text(item.sku, color = SkladisceColors.TextMuted, fontSize = 11.sp)
                                }
                                StatusPill("$qty kos", SkladisceColors.Primary, Color(0x2238BDF8))
                            }
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onAuditShelf(result.shelfCode) },
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Accent),
                            modifier = Modifier.weight(1f)
                        ) { Text("Popis te police", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = { onStartMoveFromLookup(result.shelfCode, null) },
                            modifier = Modifier.weight(1f)
                        ) { Text("Premik s police", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactAuditRowCard(
    entry: si.skladisce.app.data.model.AuditEntry,
    onDec: () -> Unit,
    onInc: () -> Unit,
    onMatch: () -> Unit
) {
    val border = when {
        entry.isUnexpected -> SkladisceColors.Warning.copy(alpha = 0.7f)
        !entry.isCounted -> SkladisceColors.Border
        entry.diff == 0 -> SkladisceColors.Success.copy(alpha = 0.55f)
        else -> SkladisceColors.Danger.copy(alpha = 0.7f)
    }
    SkladisceCard(borderColor = border) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(entry.sku, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    if (entry.boxTotal > 1) {
                        StatusPill("Šk.${entry.boxNum}/${entry.boxTotal}", SkladisceColors.TextMuted, SkladisceColors.BgCardElevated)
                    }
                    if (entry.isUnexpected) {
                        StatusPill("VIŠEK", SkladisceColors.Warning, SkladisceColors.WarningBg)
                    }
                }
                Text(entry.name, color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val statusStr = if (entry.isCounted) "Prešteto: ${entry.countedQty} / Sistem: ${entry.bookQty}" else "Sistem: ${entry.bookQty} kos"
                Text(statusStr, color = SkladisceColors.TextMuted, fontSize = 11.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onDec,
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp)
                ) { Text("−", fontWeight = FontWeight.Bold) }
                Button(
                    onClick = onInc,
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp)
                ) { Text("+", fontWeight = FontWeight.Bold) }
                OutlinedButton(
                    onClick = onMatch,
                    border = BorderStroke(1.dp, SkladisceColors.Success.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.Check, null, tint = SkladisceColors.Success, modifier = Modifier.size(15.dp))
                }
            }
        }
    }
}

@Composable
private fun TorchAndZoomChips(cameraController: NativeCameraController) {
    SmallCamChip(
        icon = {
            Icon(
                if (cameraController.isTorchOn) Icons.Default.FlashOn else Icons.Default.FlashOff,
                contentDescription = "Luč",
                tint = if (cameraController.isTorchOn) Color.Black else Color.White,
                modifier = Modifier.size(14.dp)
            )
        },
        text = if (cameraController.isTorchOn) "Luč" else "",
        bgColor = if (cameraController.isTorchOn) SkladisceColors.Warning else Color(0xCC0F172A),
        textColor = if (cameraController.isTorchOn) Color.Black else Color.White,
        onClick = { cameraController.toggleTorch() }
    )
    SmallCamChip(
        icon = { Icon(Icons.Default.ZoomIn, null, tint = Color.White, modifier = Modifier.size(14.dp)) },
        text = "${cameraController.zoomFactor}x",
        bgColor = if (cameraController.zoomFactor > 1f) Color(0xCC0369A1) else Color(0xCC0F172A),
        textColor = Color.White,
        onClick = { cameraController.cycleZoom() }
    )
}

@Composable
private fun PendingBarcodeMiniChip(
    code: String,
    onOpenList: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    SkladisceCard(
        borderColor = SkladisceColors.Primary,
        containerColor = Color(0xEE0C2239),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Link, contentDescription = null, tint = SkladisceColors.Primary, modifier = Modifier.size(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Koda $code še ni povezana", color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                Text("Tapni na okvir škatle za povezavo.", color = Color.White, fontSize = 10.5.sp)
            }
            TextButton(onClick = onOpenList, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                Text("Seznam", color = SkladisceColors.Primary, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(24.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted, modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun CameraPermissionPrompt(onRequest: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Za skeniranje je potrebno dovoljenje za kamero.", color = SkladisceColors.TextMain, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Button(onClick = onRequest) {
            Text("Dovoli kamero")
        }
    }
}

@Composable
private fun ScanResultConfirmCard(
    card: ActiveScanCardState,
    warehouses: List<Pair<String, String>>,
    onDismiss: () -> Unit,
    onNameChange: (String) -> Unit,
    onBoxCurrentChange: (Int) -> Unit,
    onWarehouseChange: (String) -> Unit,
    onLocationChange: (String) -> Unit,
    onPiecesChange: (Int) -> Unit,
    onMultiplierChange: (Int) -> Unit,
    onReceive: () -> Unit,
    onIssue: () -> Unit,
    onOpenFullAdd: () -> Unit,
    onPairBarcode: () -> Unit
) {
    val totalDelta = card.multiplier * card.piecesPerBox

    SkladisceCard(
        borderColor = SkladisceColors.Primary,
        containerColor = Color(0xFF101C30),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("ŠIFRA ARTIKLA", color = SkladisceColors.TextMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(card.sku, color = SkladisceColors.Primary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                        StatusPill("Šk. ${card.boxCurrent}/${card.boxTotal}", SkladisceColors.Primary, Color(0x2238BDF8))
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted)
                }
            }

            OutlinedTextField(
                value = card.nameInput,
                onValueChange = onNameChange,
                label = { Text(if (card.existingItem != null) "Naziv artikla (v bazi)" else "Naziv artikla (prebrano s škatle)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            if (card.suggestedShelf != null && card.suggestedReason != null) {
                SkladisceCard(
                    borderColor = SkladisceColors.Success,
                    containerColor = Color(0x2010B981)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Priporočeni regal: ${card.suggestedShelf}", color = SkladisceColors.Success, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            Text(card.suggestedReason, color = SkladisceColors.TextMain, fontSize = 11.sp)
                        }
                        Button(
                            onClick = { onLocationChange(card.suggestedShelf) },
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text("Izberi", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            card.existingItem?.let { ex ->
                StatusPill(
                    "Na zalogi: ${ex.completeSets} ${ex.unit} (${ex.primaryShelf})",
                    SkladisceColors.Success,
                    SkladisceColors.SuccessBg
                )
            }

            if (card.barcode.isNotBlank()) {
                if (card.pairedBarcodeMatch) {
                    StatusPill(
                        "🔗 Povezana koda: ${card.barcode} (Šk. ${card.boxCurrent}/${card.boxTotal})",
                        SkladisceColors.Primary,
                        Color(0x2238BDF8)
                    )
                } else if (card.pendingPairOnConfirm) {
                    StatusPill(
                        "🔗 Ob potrditvi se poveže koda: ${card.barcode} (Šk. ${card.boxCurrent}/${card.boxTotal})",
                        SkladisceColors.Primary,
                        Color(0x2238BDF8)
                    )
                } else {
                    OutlinedButton(
                        onClick = onPairBarcode,
                        border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp), tint = SkladisceColors.Primary)
                        Spacer(Modifier.width(6.dp))
                        Text("Poveži črtno kodo ${card.barcode} z izdelkom", color = SkladisceColors.Primary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            if (card.boxTotal > 1) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Škatla:", color = SkladisceColors.TextMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    for (b in 1..card.boxTotal) {
                        FilterChip(
                            selected = card.boxCurrent == b,
                            onClick = { onBoxCurrentChange(b) },
                            label = { Text("$b/${card.boxTotal}", fontSize = 11.5.sp) }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                warehouses.forEach { (id, name) ->
                    FilterChip(
                        selected = card.selectedWarehouse == id,
                        onClick = { onWarehouseChange(id) },
                        label = { Text(name, fontSize = 11.5.sp) }
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = card.locationInput,
                    onValueChange = onLocationChange,
                    label = { Text("Lokacija Škatle ${card.boxCurrent}/${card.boxTotal}") },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f)
                )
                OutlinedTextField(
                    value = card.piecesPerBox.toString(),
                    onValueChange = { onPiecesChange(it.filter(Char::isDigit).toIntOrNull() ?: 1) },
                    label = { Text("Kosov/šk.") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.weight(0.7f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { if (card.multiplier > 1) onMultiplierChange(card.multiplier - 1) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(34.dp)
                    ) { Text("−", fontWeight = FontWeight.Bold) }
                    Text("${card.multiplier}", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp)
                    OutlinedButton(
                        onClick = { onMultiplierChange(card.multiplier + 1) },
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(34.dp)
                    ) { Text("+", fontWeight = FontWeight.Bold) }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(1, 2, 5, 10).forEach { mult ->
                        FilterChip(
                            selected = card.multiplier == mult,
                            onClick = { onMultiplierChange(mult) },
                            label = { Text("${mult}x", fontSize = 11.sp) }
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onReceive,
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("PREVZEMI (+$totalDelta)", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, color = Color(0xFF042F2E))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                            Icon(Icons.Default.VolumeUp, contentDescription = null, modifier = Modifier.size(12.dp), tint = Color(0xFF042F2E))
                            Text("Tipka Glasnost GOR", fontSize = 10.sp, color = Color(0xFF042F2E))
                        }
                    }
                }
                OutlinedButton(
                    onClick = onIssue,
                    border = BorderStroke(1.dp, SkladisceColors.Border),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(0.85f).height(52.dp)
                ) {
                    Text("IZDAJ (−$totalDelta)", color = SkladisceColors.Danger, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            if (card.existingItem == null) {
                OutlinedButton(
                    onClick = onOpenFullAdd,
                    modifier = Modifier.fillMaxWidth(),
                    border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.4f))
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Odpri celoten obrazec za nov artikel", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun SmallCamChip(
    icon: @Composable () -> Unit,
    text: String,
    bgColor: Color,
    textColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .clickable { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        icon()
        if (text.isNotBlank()) {
            Text(text, color = textColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}
