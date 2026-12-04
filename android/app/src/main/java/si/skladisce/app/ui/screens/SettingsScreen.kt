package si.skladisce.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import si.skladisce.app.BuildConfig
import si.skladisce.app.cloud.CloudSyncState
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

    var newWhName by remember { mutableStateOf("") }
    var showConfirmClearAll by remember { mutableStateOf(false) }
    var wipeAdminPassword by remember { mutableStateOf("") }
    var wipeServerChecked by remember { mutableStateOf(true) }
    var wipeOfflineConfirm by remember { mutableStateOf("") }
    var wipeError by remember { mutableStateOf<String?>(null) }
    var isWiping by remember { mutableStateOf(false) }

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

        // 3. QR Nalepke za 48 regalov in polic
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.QrCode2, null, tint = SkladisceColors.Primary)
                        Text("QR nalepke za regale in police", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                    }
                    Text("A4 PDF dokument z QR kodami za vseh 48 regalov in polic (R1–R6 + stenski regali SZ/SS/SL1/SL2).", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    Button(onClick = { viewModel.exportShelfQrLabelsPdf() }, modifier = Modifier.fillMaxWidth()) {
                        Text("📄 Prenesi QR nalepke za 48 polic (PDF)", fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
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
}
