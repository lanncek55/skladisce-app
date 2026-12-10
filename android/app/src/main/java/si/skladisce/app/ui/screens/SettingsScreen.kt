package si.skladisce.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import si.skladisce.app.BuildConfig
import si.skladisce.app.cloud.CloudSyncState
import si.skladisce.app.export.ShelfQrLayoutConfig
import si.skladisce.app.export.ShelfQrLayoutHelper
import si.skladisce.app.ui.MainViewModel
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill
import java.util.Locale

@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val warehouses by viewModel.warehouses.collectAsState()
    val syncHeader by viewModel.syncHeader.collectAsState()
    val bleStatus by viewModel.bleStatus.collectAsState()
    val cloudStatus by viewModel.cloudStatus.collectAsState()
    val scattered by viewModel.scatteredItems.collectAsState()
    val otaState by viewModel.otaState.collectAsState()
    val startScreen by viewModel.startScreen.collectAsState()

    var newWhName by remember { mutableStateOf("") }
    var showConfirmClearAll by remember { mutableStateOf(false) }
    var wipeAdminPassword by remember { mutableStateOf("") }
    var wipeServerChecked by remember { mutableStateOf(true) }
    var wipeOfflineConfirm by remember { mutableStateOf("") }
    var wipeError by remember { mutableStateOf<String?>(null) }
    var isWiping by remember { mutableStateOf(false) }

    var shelfQrConfig by remember { mutableStateOf(viewModel.loadShelfQrLayout()) }
    var showShelfQrDialog by remember { mutableStateOf(false) }
    val activeQrCount = remember(shelfQrConfig) { ShelfQrLayoutHelper.buildShelfCodes(shelfQrConfig).size }
    val activeQrRows = remember(shelfQrConfig) { ShelfQrLayoutHelper.activeLetters(shelfQrConfig).size }

    val importJsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.handleIncomingBackupUri(uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Nastavitve, Izvozi & Lokacije", color = SkladisceColors.TextMain, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
        }

        // Začetni zaslon ob zagonu
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Začetni zaslon ob odprtju", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    Text(
                        "Izberi, kateri zaslon naj se prikaže ob zagonu aplikacije.",
                        color = SkladisceColors.TextMuted,
                        fontSize = 12.sp
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = startScreen != "scanner",
                            onClick = { viewModel.setStartScreen("home") },
                            label = { Text("🏠 Domov (priporočeno)", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = startScreen == "scanner",
                            onClick = { viewModel.setStartScreen("scanner") },
                            label = { Text("📷 Kamera", fontSize = 12.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        // 0. Strežniška sinhronizacija (cPanel)
        item {
            val isLoggedIn = cloudStatus.serverUrl.isNotBlank() &&
                cloudStatus.username.isNotBlank() &&
                cloudStatus.state != CloudSyncState.NOT_CONFIGURED &&
                cloudStatus.state != CloudSyncState.AUTH_REQUIRED
            val statusColor = when (cloudStatus.state) {
                CloudSyncState.SYNCED -> SkladisceColors.Success
                CloudSyncState.SYNCING -> SkladisceColors.Primary
                CloudSyncState.OFFLINE, CloudSyncState.OFFLINE_PENDING, CloudSyncState.AUTH_REQUIRED -> SkladisceColors.Warning
                CloudSyncState.ERROR -> SkladisceColors.Danger
                CloudSyncState.NOT_CONFIGURED -> SkladisceColors.TextMuted
            }
            val statusBg = when (cloudStatus.state) {
                CloudSyncState.SYNCED -> SkladisceColors.SuccessBg
                CloudSyncState.SYNCING -> Color(0x2238BDF8)
                CloudSyncState.OFFLINE, CloudSyncState.OFFLINE_PENDING, CloudSyncState.AUTH_REQUIRED -> SkladisceColors.WarningBg
                CloudSyncState.ERROR -> SkladisceColors.DangerBg
                CloudSyncState.NOT_CONFIGURED -> SkladisceColors.BgCardElevated
            }
            val cloudIcon = when (cloudStatus.state) {
                CloudSyncState.SYNCING -> Icons.Default.CloudSync
                CloudSyncState.OFFLINE, CloudSyncState.OFFLINE_PENDING, CloudSyncState.ERROR, CloudSyncState.AUTH_REQUIRED -> Icons.Default.CloudOff
                else -> Icons.Default.CloudDone
            }

            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(cloudIcon, contentDescription = null, tint = statusColor)
                        Text("Strežniška sinhronizacija (cPanel)", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(
                            text = if (cloudStatus.isOnline) "Online" else "Offline",
                            textColor = if (cloudStatus.isOnline) SkladisceColors.Success else SkladisceColors.Warning,
                            bgColor = if (cloudStatus.isOnline) SkladisceColors.SuccessBg else SkladisceColors.WarningBg
                        )
                        if (isLoggedIn) {
                            StatusPill(
                                text = cloudStatus.displayName.ifBlank { cloudStatus.username },
                                textColor = statusColor,
                                bgColor = statusBg
                            )
                        }
                        if (cloudStatus.pendingChanges > 0) {
                            StatusPill(
                                text = "Čaka: ${cloudStatus.pendingChanges}",
                                textColor = SkladisceColors.Warning,
                                bgColor = SkladisceColors.WarningBg
                            )
                        }
                    }
                    Text(cloudStatus.statusMessage, color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (isLoggedIn) {
                            Button(
                                onClick = { viewModel.syncCloudNow() },
                                enabled = cloudStatus.state != CloudSyncState.SYNCING,
                                modifier = Modifier.weight(1f)
                            ) { Text("Sinhroniziraj zdaj", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                            OutlinedButton(
                                onClick = { viewModel.openCloudModal() },
                                modifier = Modifier.weight(1f)
                            ) { Text("Upravljaj", fontSize = 12.sp) }
                        } else {
                            Button(
                                onClick = { viewModel.openCloudModal() },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Nastavi / Prijava v cPanel", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
        }

        // 0b. OTA Posodobitve aplikacije
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Default.SystemUpdate,
                            contentDescription = null,
                            tint = if (otaState.updateAvailable) SkladisceColors.Success else SkladisceColors.Primary
                        )
                        Text("Posodobitve aplikacije (OTA)", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StatusPill(
                            text = "Nameščeno: v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                            textColor = SkladisceColors.Primary,
                            bgColor = Color(0x2238BDF8)
                        )
                        val rel = otaState.availableRelease
                        if (otaState.updateAvailable && rel != null) {
                            val mb = String.format(Locale.US, "%.1f MB", rel.sizeBytes / 1048576.0)
                            StatusPill(
                                text = "Novo: v${rel.versionName} ($mb)",
                                textColor = SkladisceColors.Success,
                                bgColor = SkladisceColors.SuccessBg
                            )
                        }
                    }
                    Text(otaState.statusMessage, color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    if (otaState.isDownloading) {
                        LinearProgressIndicator(
                            progress = { (otaState.downloadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.checkForAppUpdate(silent = false) },
                            enabled = !otaState.isChecking && !otaState.isDownloading,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (otaState.isChecking) "Preverjam..." else "Preveri posodobitve", fontSize = 12.sp)
                        }
                        if (otaState.updateAvailable) {
                            Button(
                                onClick = { viewModel.startAppUpdateDownloadAndInstall() },
                                enabled = !otaState.isDownloading,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    if (otaState.pendingInstallFile != null) "Namesti zdaj" else "Prenesi & namesti",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1. BLE Mesh Sinhronizacija
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Default.Bluetooth, contentDescription = null, tint = SkladisceColors.Primary)
                        Text("Bluetooth Mesh sinhronizacija", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    }
                    StatusPill("DEV-${syncHeader.deviceId} • ${syncHeader.hashHex}", SkladisceColors.Primary, Color(0x2238BDF8))
                    Text(bleStatus.statusMessage, color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                viewModel.openBleModal()
                                viewModel.startBleManualSend()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Pošlji zalogo", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        OutlinedButton(
                            onClick = {
                                viewModel.openBleModal()
                                viewModel.startBleManualReceive()
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Prejmi zalogo", fontSize = 12.sp) }
                    }
                }
            }
        }

        // 2. Poročila in izvoz podatkov
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Poročila in izvoz podatkov", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.exportCompleteSetsPdf() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(16.dp), tint = SkladisceColors.Success)
                            Spacer(Modifier.width(4.dp))
                            Text("Popolni (PDF)", fontSize = 11.5.sp)
                        }
                        OutlinedButton(onClick = { viewModel.exportIncompleteBoxesPdf() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.PictureAsPdf, null, modifier = Modifier.size(16.dp), tint = SkladisceColors.Warning)
                            Spacer(Modifier.width(4.dp))
                            Text("Nepopolne (PDF)", fontSize = 11.5.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.openConsolidationModal() }, modifier = Modifier.weight(1f)) {
                            Text("Konsolidacija (${scattered.size})", fontSize = 11.5.sp)
                        }
                        OutlinedButton(onClick = { viewModel.openReceivingArchiveModal() }, modifier = Modifier.weight(1f)) {
                            Text("Arhiv prevzemov", fontSize = 11.5.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.exportInventoryCsv() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Izvoz CSV (Excel)", fontSize = 11.5.sp)
                        }
                        OutlinedButton(onClick = { viewModel.exportBackupJson() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Backup JSON", fontSize = 11.5.sp)
                        }
                    }
                    Button(
                        onClick = { importJsonLauncher.launch(arrayOf("application/json", "*/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                        border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.UploadFile, null, tint = SkladisceColors.Primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Uvozi varnostno kopijo (JSON)", color = SkladisceColors.Primary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // 3. QR nalepke za regale (6x6 cm)
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.QrCode2, null, tint = SkladisceColors.Primary)
                        Text("QR nalepke za regale (6×6 cm)", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        "60 × 60 mm PDF (A/0/0 – Z/5/5, vsaka polica na svoji strani). Izbrano: $activeQrCount nalepk ($activeQrRows vrst).",
                        color = SkladisceColors.TextMuted,
                        fontSize = 12.sp
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showShelfQrDialog = true },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Nastavi regale...", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { viewModel.exportShelfQrLabels6x6Pdf(shelfQrConfig) },
                            enabled = activeQrCount > 0,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("📄 6×6 PDF ($activeQrCount)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 4. Skladišča in prodajalna
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Skladišča in prodajalna", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    warehouses.forEach { wh ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("• ${wh.name}", color = SkladisceColors.TextMain, fontSize = 13.sp)
                            if (!wh.isDefault) {
                                IconButton(onClick = { viewModel.deleteWarehouse(wh.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Izbriši", tint = SkladisceColors.Danger)
                                }
                            } else {
                                Text("Privzeto", color = SkladisceColors.TextDim, fontSize = 11.sp)
                            }
                        }
                        HorizontalDivider(color = SkladisceColors.Border)
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = newWhName,
                            onValueChange = { newWhName = it },
                            label = { Text("Novo skladišče / oddelek") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(onClick = {
                            if (newWhName.isNotBlank()) {
                                viewModel.addWarehouse(newWhName)
                                newWhName = ""
                            }
                        }) { Text("+ Dodaj") }
                    }
                }
            }
        }

        // 5. Upravljanje baze (Strežnik & Lokalna)
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Upravljanje baze (Strežnik & Lokalna)", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    OutlinedButton(onClick = { viewModel.deduplicateItems() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Združi podvojene zapise zaloge")
                    }
                    Button(
                        onClick = {
                            wipeAdminPassword = ""
                            wipeServerChecked = true
                            wipeOfflineConfirm = ""
                            wipeError = null
                            isWiping = false
                            showConfirmClearAll = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.DangerBg, contentColor = SkladisceColors.Danger),
                        border = BorderStroke(1.dp, SkladisceColors.Danger.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Izbriši celotno bazo (Strežnik & Lokalna)...", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showConfirmClearAll) {
        val hasServer = cloudStatus.serverUrl.isNotBlank()
        val isCloudLoggedIn = hasServer &&
            cloudStatus.username.isNotBlank() &&
            cloudStatus.state != CloudSyncState.NOT_CONFIGURED &&
            cloudStatus.state != CloudSyncState.AUTH_REQUIRED
        val isCloudAdmin = isCloudLoggedIn && cloudStatus.userRole.equals("admin", ignoreCase = true)

        AlertDialog(
            onDismissRequest = {
                if (!isWiping) {
                    wipeAdminPassword = ""
                    wipeOfflineConfirm = ""
                    wipeError = null
                    showConfirmClearAll = false
                }
            },
            containerColor = SkladisceColors.BgCard,
            title = {
                Text(
                    "Izbriši celotno bazo?",
                    color = SkladisceColors.Danger,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when {
                        hasServer && !isCloudAdmin -> {
                            Text(
                                "Za brisanje celotne baze se moraš v razdelku »Strežniška sinhronizacija (cPanel)« prijaviti s skrbniškim (admin) računom.",
                                color = SkladisceColors.TextMuted,
                                fontSize = 13.sp
                            )
                        }
                        hasServer && isCloudAdmin -> {
                            Text(
                                "To nepovratno izbriše vse artikle, zaloge na regalih, črtne kode, dnevnike premikov, mešane škatle, dopolnitve in prevzeme. Uporabniški računi in skladišča ostanejo.",
                                color = SkladisceColors.TextMuted,
                                fontSize = 13.sp
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = wipeServerChecked,
                                    onCheckedChange = { if (!isWiping) wipeServerChecked = it },
                                    enabled = !isWiping
                                )
                                Text(
                                    "Izbriši tudi na strežniku (in vseh povezanih napravah)",
                                    color = SkladisceColors.TextMain,
                                    fontSize = 13.sp
                                )
                            }
                            OutlinedTextField(
                                value = wipeAdminPassword,
                                onValueChange = {
                                    wipeAdminPassword = it
                                    wipeError = null
                                },
                                label = { Text("Geslo skrbnika (@${cloudStatus.username})") },
                                singleLine = true,
                                enabled = !isWiping,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        else -> {
                            Text(
                                "Aplikacija ni povezana s strežnikom. To dejanje nepovratno izbriše vse lokalne artikle, zaloge, črtne kode in zgodovino na tej napravi.",
                                color = SkladisceColors.TextMuted,
                                fontSize = 13.sp
                            )
                            OutlinedTextField(
                                value = wipeOfflineConfirm,
                                onValueChange = {
                                    wipeOfflineConfirm = it
                                    wipeError = null
                                },
                                label = { Text("Vpiši IZBRIŠI za potrditev") },
                                singleLine = true,
                                enabled = !isWiping,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    if (!wipeError.isNullOrBlank()) {
                        Text(wipeError.orEmpty(), color = SkladisceColors.Danger, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    if (isWiping) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                if (!hasServer || isCloudAdmin) {
                    val canSubmit = if (hasServer) {
                        wipeAdminPassword.isNotBlank() && !isWiping
                    } else {
                        wipeOfflineConfirm.trim() == "IZBRIŠI" && !isWiping
                    }
                    Button(
                        enabled = canSubmit,
                        onClick = {
                            wipeError = null
                            isWiping = true
                            if (hasServer) {
                                viewModel.wipeDatabaseWithAdminPassword(wipeAdminPassword, wipeServerChecked) { ok, msg ->
                                    isWiping = false
                                    if (ok) {
                                        wipeAdminPassword = ""
                                        wipeError = null
                                        showConfirmClearAll = false
                                    } else {
                                        wipeError = msg
                                    }
                                }
                            } else {
                                viewModel.wipeLocalDatabaseStandalone(wipeOfflineConfirm) { ok, msg ->
                                    isWiping = false
                                    if (ok) {
                                        wipeOfflineConfirm = ""
                                        wipeError = null
                                        showConfirmClearAll = false
                                    } else {
                                        wipeError = msg
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Danger)
                    ) { Text(if (hasServer && wipeServerChecked) "Izbriši strežnik & lokalno" else "Izbriši lokalno bazo") }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isWiping,
                    onClick = {
                        wipeAdminPassword = ""
                        wipeOfflineConfirm = ""
                        wipeError = null
                        showConfirmClearAll = false
                    }
                ) { Text(if (hasServer && !isCloudAdmin) "Zapri" else "Prekliči") }
            }
        )
    }

    if (showShelfQrDialog) {
        ShelfQrConfigDialog(
            initialConfig = shelfQrConfig,
            onDismiss = { current ->
                shelfQrConfig = ShelfQrLayoutHelper.sanitize(current)
                viewModel.saveShelfQrLayout(shelfQrConfig)
                showShelfQrDialog = false
            },
            onExportAll = { current ->
                val clean = ShelfQrLayoutHelper.sanitize(current)
                shelfQrConfig = clean
                viewModel.exportShelfQrLabels6x6Pdf(clean)
                showShelfQrDialog = false
            },
            onExportRow = { current, letter ->
                val clean = ShelfQrLayoutHelper.sanitize(current)
                shelfQrConfig = clean
                viewModel.exportShelfQrLabels6x6Pdf(clean, onlyLetter = letter)
            }
        )
    }
}

@Composable
private fun ShelfQrConfigDialog(
    initialConfig: ShelfQrLayoutConfig,
    onDismiss: (ShelfQrLayoutConfig) -> Unit,
    onExportAll: (ShelfQrLayoutConfig) -> Unit,
    onExportRow: (ShelfQrLayoutConfig, Char) -> Unit
) {
    var config by remember { mutableStateOf(ShelfQrLayoutHelper.sanitize(initialConfig)) }
    var rangeLetterFrom by remember { mutableStateOf(config.letterFrom) }
    var rangeLetterTo by remember { mutableStateOf(config.letterTo) }
    var rangeRackFrom by remember { mutableStateOf(config.rackFrom) }
    var rangeRackTo by remember { mutableStateOf(config.rackTo) }
    var rangeDefShelves by remember { mutableStateOf(config.defaultShelves) }

    val allCodes = remember(config) { ShelfQrLayoutHelper.buildShelfCodes(config) }
    val activeLetters = remember(config) { ShelfQrLayoutHelper.activeLetters(config) }

    Dialog(
        onDismissRequest = { onDismiss(config) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(12.dp),
            shape = RoundedCornerShape(16.dp),
            color = SkladisceColors.BgCard
        ) {
            Column(Modifier.fillMaxSize()) {
                // Glava
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "QR nalepke regalov (6×6 cm)",
                            color = SkladisceColors.TextMain,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 16.sp
                        )
                        Text(
                            "${allCodes.size} nalepk (${activeLetters.size} vrst) · A/0/0 – Z/5/5",
                            color = SkladisceColors.TextMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    TextButton(onClick = { onDismiss(config) }) {
                        Text("Zapri")
                    }
                }
                HorizontalDivider(color = SkladisceColors.Border)

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1. Hitra izbira obsega
                    item {
                        SkladisceCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Hitra izbira obsega", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CompactPickerField(
                                        label = "Vrsta od",
                                        currentLabel = rangeLetterFrom.toString(),
                                        options = ShelfQrLayoutHelper.LETTERS.map { ch ->
                                            ch.toString() to { rangeLetterFrom = ch }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    CompactPickerField(
                                        label = "Vrsta do",
                                        currentLabel = rangeLetterTo.toString(),
                                        options = ShelfQrLayoutHelper.LETTERS.map { ch ->
                                            ch.toString() to { rangeLetterTo = ch }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    CompactPickerField(
                                        label = "Regal od",
                                        currentLabel = rangeRackFrom.toString(),
                                        options = ShelfQrLayoutHelper.RACKS.map { r ->
                                            r.toString() to { rangeRackFrom = r }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    CompactPickerField(
                                        label = "Regal do",
                                        currentLabel = rangeRackTo.toString(),
                                        options = ShelfQrLayoutHelper.RACKS.map { r ->
                                            r.toString() to { rangeRackTo = r }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CompactPickerField(
                                        label = "Polic",
                                        currentLabel = "$rangeDefShelves pol.",
                                        options = (1..ShelfQrLayoutHelper.MAX_SHELVES).map { n ->
                                            "$n (0–${n - 1})" to { rangeDefShelves = n }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    Button(
                                        onClick = {
                                            config = ShelfQrLayoutHelper.applyRange(
                                                config,
                                                letterFrom = rangeLetterFrom,
                                                letterTo = rangeLetterTo,
                                                rackFrom = rangeRackFrom,
                                                rackTo = rangeRackTo,
                                                defaultShelves = rangeDefShelves
                                            )
                                        },
                                        modifier = Modifier.weight(1.2f)
                                    ) {
                                        Text("Uporabi obseg", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                    TextButton(onClick = { config = ShelfQrLayoutHelper.clearAll(config) }) {
                                        Text("Počisti", color = SkladisceColors.Danger, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }

                    // 2. Hitri vklop vrst A-Z
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Vklop / izklop vrst (A–Z):", color = SkladisceColors.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ShelfQrLayoutHelper.LETTERS.forEach { ch ->
                                    val isOn = ch in activeLetters
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (isOn) Color(0x3338BDF8) else SkladisceColors.BgCardElevated)
                                            .border(
                                                1.dp,
                                                if (isOn) SkladisceColors.Primary else SkladisceColors.Border,
                                                RoundedCornerShape(8.dp)
                                            )
                                            .clickable { config = ShelfQrLayoutHelper.toggleLetter(config, ch) }
                                            .padding(horizontal = 11.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            ch.toString(),
                                            color = if (isOn) SkladisceColors.Primary else SkladisceColors.TextMuted,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3. Posamezni regali po aktivnih vrstah
                    if (activeLetters.isEmpty()) {
                        item {
                            SkladisceCard(Modifier.fillMaxWidth()) {
                                Text(
                                    "Nobena polica ni izbrana. Izberi obseg zgoraj ali tapni črko vrste (A–Z).",
                                    color = SkladisceColors.TextMuted,
                                    fontSize = 12.5.sp,
                                    modifier = Modifier.padding(14.dp)
                                )
                            }
                        }
                    } else {
                        items(activeLetters, key = { it }) { letter ->
                            val rowCodes = ShelfQrLayoutHelper.buildShelfCodes(config, onlyLetter = letter)
                            SkladisceCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "Vrsta $letter • ${rowCodes.size} polic",
                                            color = SkladisceColors.TextMain,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 14.sp
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                            OutlinedButton(
                                                onClick = { onExportRow(config, letter) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                Text("PDF $letter", fontSize = 11.sp)
                                            }
                                            TextButton(
                                                onClick = { config = ShelfQrLayoutHelper.withLetterAllRacks(config, letter, 0) },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                            ) {
                                                Text("✕", color = SkladisceColors.Danger, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }

                                    // Hitri gumbi za vse aktivne regale v vrsti
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Vsi:", color = SkladisceColors.TextDim, fontSize = 11.sp, modifier = Modifier.padding(end = 4.dp))
                                        (1..ShelfQrLayoutHelper.MAX_SHELVES).forEach { n ->
                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(SkladisceColors.BgCardElevated)
                                                    .border(1.dp, SkladisceColors.Border, RoundedCornerShape(6.dp))
                                                    .clickable { config = ShelfQrLayoutHelper.withLetterAllRacks(config, letter, n) }
                                                    .padding(vertical = 4.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("$n pol.", color = SkladisceColors.TextMain, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }

                                    ShelfQrLayoutHelper.RACKS.forEach { rack ->
                                        val count = ShelfQrLayoutHelper.getRackCount(config, letter, rack)
                                        val rackCodes = ShelfQrLayoutHelper.getShelfCodesForRack(letter, rack, count)
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(SkladisceColors.BgCardElevated)
                                                .padding(8.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Row(
                                                Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "Regal $letter/$rack",
                                                    color = SkladisceColors.TextMain,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 12.5.sp
                                                )
                                                Text(
                                                    if (rackCodes.isNotEmpty()) rackCodes.joinToString(", ") else "Izključeno",
                                                    color = if (rackCodes.isNotEmpty()) SkladisceColors.Primary else SkladisceColors.TextDim,
                                                    fontSize = 11.sp
                                                )
                                            }
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                (0..ShelfQrLayoutHelper.MAX_SHELVES).forEach { n ->
                                                    val selected = count == n
                                                    Box(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .background(
                                                                when {
                                                                    selected && n == 0 -> SkladisceColors.DangerBg
                                                                    selected -> SkladisceColors.Primary
                                                                    else -> SkladisceColors.BgCard
                                                                }
                                                            )
                                                            .border(
                                                                1.dp,
                                                                when {
                                                                    selected && n == 0 -> SkladisceColors.Danger
                                                                    selected -> SkladisceColors.Primary
                                                                    else -> SkladisceColors.Border
                                                                },
                                                                RoundedCornerShape(6.dp)
                                                            )
                                                            .clickable { config = ShelfQrLayoutHelper.withRackCount(config, letter, rack, n) }
                                                            .padding(vertical = 6.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            n.toString(),
                                                            color = when {
                                                                selected && n == 0 -> SkladisceColors.Danger
                                                                selected -> Color.White
                                                                else -> SkladisceColors.TextMuted
                                                            },
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 12.sp
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = SkladisceColors.Border)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onDismiss(config) },
                        modifier = Modifier.weight(0.8f)
                    ) {
                        Text("Shrani")
                    }
                    Button(
                        onClick = { onExportAll(config) },
                        enabled = allCodes.isNotEmpty(),
                        modifier = Modifier.weight(1.4f)
                    ) {
                        Text("📄 6×6 cm PDF (${allCodes.size})", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactPickerField(
    label: String,
    currentLabel: String,
    options: List<Pair<String, () -> Unit>>,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(label, color = SkladisceColors.TextDim, fontSize = 9.5.sp)
                Text(currentLabel, color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (text, onPick) ->
                DropdownMenuItem(
                    text = { Text(text) },
                    onClick = {
                        expanded = false
                        onPick()
                    }
                )
            }
        }
    }
}
