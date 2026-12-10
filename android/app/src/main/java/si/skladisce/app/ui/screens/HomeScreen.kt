package si.skladisce.app.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInbox
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Inventory
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import si.skladisce.app.data.model.WarehouseBusinessLogic
import si.skladisce.app.ui.AppTab
import si.skladisce.app.ui.MainViewModel
import si.skladisce.app.ui.ScannerMode
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@Composable
fun HomeScreen(viewModel: MainViewModel) {
    val allItems by viewModel.allItems.collectAsState()
    val scattered by viewModel.scatteredItems.collectAsState()
    val mixedBoxes by viewModel.mixedBoxes.collectAsState()
    val replenishments by viewModel.replenishments.collectAsState()
    val activeReceiving by viewModel.activeReceivingSession.collectAsState()
    val auditEntries by viewModel.auditEntries.collectAsState()
    val auditShelves by viewModel.auditShelfSummaries.collectAsState()
    val rackMapSnapshot by viewModel.rackMapSnapshot.collectAsState()
    val logs by viewModel.logs.collectAsState()

    var quickSearch by remember { mutableStateOf("") }

    val lowCount = remember(allItems) { allItems.count { it.isLowStock } }
    val incompleteCount = remember(allItems) { allItems.count { it.hasIncomplete } }
    val pendingRepCount = remember(replenishments) { replenishments.count { it.status != "completed" } }

    val countedAuditPositions = remember(auditEntries) { auditEntries.count { it.isCounted } }
    val completedShelvesCount = remember(auditShelves) { auditShelves.count { it.isCompleted } }
    val hasActiveAudit = countedAuditPositions > 0 || completedShelvesCount > 0

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. HITRO ISKANJE IN KAMERA
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = quickSearch,
                    onValueChange = { quickSearch = it },
                    placeholder = {
                        Text(
                            "Išči šifro, naziv, regal ali črtno kodo...",
                            fontSize = 13.sp,
                            color = SkladisceColors.TextDim
                        )
                    },
                    leadingIcon = {
                        Icon(Icons.Default.Search, contentDescription = null, tint = SkladisceColors.TextMuted)
                    },
                    trailingIcon = {
                        if (quickSearch.isNotBlank()) {
                            TextButton(
                                onClick = {
                                    viewModel.openInventoryWithFilter(query = quickSearch)
                                    quickSearch = ""
                                }
                            ) {
                                Text("Najdi", fontWeight = FontWeight.Bold, color = SkladisceColors.Primary)
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            if (quickSearch.isNotBlank()) {
                                viewModel.openInventoryWithFilter(query = quickSearch)
                                quickSearch = ""
                            }
                        }
                    ),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = SkladisceColors.BgCard,
                        unfocusedContainerColor = SkladisceColors.BgCard,
                        focusedBorderColor = SkladisceColors.Primary,
                        unfocusedBorderColor = SkladisceColors.Border,
                        focusedTextColor = SkladisceColors.TextMain,
                        unfocusedTextColor = SkladisceColors.TextMain
                    ),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { viewModel.openScanner(ScannerMode.LOOKUP) },
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(14.dp),
                    modifier = Modifier.height(54.dp)
                ) {
                    Icon(
                        Icons.Default.QrCodeScanner,
                        contentDescription = "Odpri kamero",
                        tint = Color(0xFF042F2E)
                    )
                }
            }
        }

        // 2. AKTIVNI OPRAVILI (Prikažeta se samo, če kaj teče!)
        activeReceiving?.let { session ->
            item {
                SkladisceCard(
                    borderColor = SkladisceColors.Success.copy(alpha = 0.7f),
                    containerColor = Color(0xFF0D2922),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.LocalShipping, contentDescription = null, tint = SkladisceColors.Success)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Prevzem v teku: ${session.name}",
                                    color = SkladisceColors.TextMain,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${session.totalBoxes} razloženih škatel • ${session.uniqueSkusCount} artiklov",
                                    color = SkladisceColors.Success,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.openScanner(ScannerMode.RECEIVE) },
                                colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(16.dp), tint = Color(0xFF032E1E))
                                Spacer(Modifier.width(6.dp))
                                Text("Skeniraj naprej", color = Color(0xFF032E1E), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { viewModel.openReceivingBatchModal() },
                                border = BorderStroke(1.dp, SkladisceColors.Success.copy(alpha = 0.5f))
                            ) {
                                Text("Pregled", color = SkladisceColors.TextMain, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        if (hasActiveAudit) {
            item {
                val totalShelves = auditShelves.size.coerceAtLeast(1)
                val shelfFrac = (completedShelvesCount.toFloat() / totalShelves.toFloat()).coerceIn(0f, 1f)
                SkladisceCard(
                    borderColor = SkladisceColors.Primary.copy(alpha = 0.65f),
                    containerColor = Color(0xFF0D2038),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.FactCheck, null, tint = SkladisceColors.Primary)
                                Column {
                                    Text("Nedokončan popis zalog", color = SkladisceColors.TextMain, fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
                                    Text(
                                        "Zaključene police: $completedShelvesCount / ${auditShelves.size} • Prešteto: $countedAuditPositions/${auditEntries.size}",
                                        color = SkladisceColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { shelfFrac },
                            color = SkladisceColors.Primary,
                            trackColor = SkladisceColors.BgCardElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.openScanner(ScannerMode.AUDIT) },
                                colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(vertical = 6.dp)
                            ) {
                                Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(16.dp), tint = Color(0xFF042F2E))
                                Spacer(Modifier.width(6.dp))
                                Text("Nadaljuj s kamero", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = { viewModel.selectTab(AppTab.AUDIT) }) {
                                Text("Seznam", color = SkladisceColors.TextMain, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // 3. GLAVNA KARTICA ZA KAMERO
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, SkladisceColors.Primary.copy(alpha = 0.5f)),
                color = Color(0xFF0E1D33),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xFF102A45), Color(0xFF131C30))
                            )
                        )
                        .clickable { viewModel.openScanner(ScannerMode.LOOKUP) }
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(SkladisceColors.Primary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.CameraAlt,
                                contentDescription = null,
                                tint = Color(0xFF042F2E),
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Odpri skener kamere",
                                color = SkladisceColors.TextMain,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                "Usmeri na škatlo, črtno kodo ali QR regala",
                                color = SkladisceColors.TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ModeQuickChip("Prevzem (+)", SkladisceColors.Success) {
                            viewModel.openScanner(ScannerMode.RECEIVE)
                        }
                        ModeQuickChip("Premik (QR 3×)", SkladisceColors.Primary) {
                            viewModel.openScanner(ScannerMode.MOVE)
                        }
                        ModeQuickChip("Popis zalog", SkladisceColors.Accent) {
                            viewModel.openScanner(ScannerMode.AUDIT)
                        }
                        ModeQuickChip("Račun (Izdaja)", SkladisceColors.Warning) {
                            viewModel.openScanner(ScannerMode.RECEIPT)
                        }
                    }
                }
            }
        }

        // 4. 2x2 HITRA OPRAVILA
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Skladiščna opravila",
                    color = SkladisceColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeActionTile(
                        title = "Prevzem tovornjaka",
                        subtitle = if (activeReceiving != null) "Aktiven (${activeReceiving!!.totalBoxes} šk.)" else "Novo razkladanje",
                        icon = Icons.Default.LocalShipping,
                        accent = if (activeReceiving != null) SkladisceColors.Success else SkladisceColors.Primary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            if (activeReceiving != null) viewModel.openReceivingBatchModal()
                            else viewModel.openStartReceivingDialog()
                        }
                    )
                    HomeActionTile(
                        title = "Popis zalog",
                        subtitle = if (auditShelves.isEmpty()) "Ni lokacij" else "$completedShelvesCount/${auditShelves.size} polic OK",
                        icon = Icons.Default.FactCheck,
                        accent = SkladisceColors.Accent,
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.selectTab(AppTab.AUDIT) }
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeActionTile(
                        title = "Dopolnitev polic",
                        subtitle = if (pendingRepCount > 0) "$pendingRepCount čaka prenos" else "Vse dopolnjeno",
                        icon = Icons.Default.ShoppingCart,
                        accent = if (pendingRepCount > 0) SkladisceColors.Warning else SkladisceColors.Success,
                        badge = if (pendingRepCount > 0) "$pendingRepCount" else null,
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.selectTab(AppTab.REPLENISHMENT) }
                    )
                    HomeActionTile(
                        title = "Mešane škatle",
                        subtitle = "${mixedBoxes.size} zapakiranih",
                        icon = Icons.Default.AllInbox,
                        accent = SkladisceColors.Primary,
                        modifier = Modifier.weight(1f),
                        onClick = { viewModel.openMixedBoxesModal(0) }
                    )
                }
            }
        }

        // 4b. ZEMLJEVID REGALOV
        item {
            val totalShelvesMap = rackMapSnapshot.totalGridShelves.coerceAtLeast(1)
            val occShelvesMap = rackMapSnapshot.occupiedGridShelves
            val pctMap = if (rackMapSnapshot.totalGridShelves > 0) ((occShelvesMap * 100f) / totalShelvesMap).toInt() else 0
            SkladisceCard(
                borderColor = SkladisceColors.Primary.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.selectTab(AppTab.RACK_MAP) }
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Color(0x2238BDF8)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.GridView, null, tint = SkladisceColors.Primary, modifier = Modifier.size(19.dp))
                            }
                            Column {
                                Text("Zemljevid regalov (A/0/0–Z/5/5)", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                                Text("Zasedeno $occShelvesMap / ${rackMapSnapshot.totalGridShelves} polic ($pctMap %)", color = SkladisceColors.TextMuted, fontSize = 11.5.sp)
                            }
                        }
                        StatusPill("${rackMapSnapshot.totalMappedBoxes} šk.", SkladisceColors.Primary, Color(0x2238BDF8))
                    }
                    LinearProgressIndicator(
                        progress = {
                            if (rackMapSnapshot.totalGridShelves > 0) (occShelvesMap.toFloat() / totalShelvesMap.toFloat()).coerceIn(0f, 1f) else 0f
                        },
                        color = SkladisceColors.Primary,
                        trackColor = SkladisceColors.BgCardElevated,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                }
            }
        }

        // 5. POTREBUJE POZORNOST (klikabilna opozorila)
        if (lowCount > 0 || incompleteCount > 0 || scattered.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Potrebuje pozornost",
                        color = SkladisceColors.TextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (lowCount > 0) {
                            AlertStatCard(
                                label = "Nizka zaloga",
                                count = lowCount,
                                icon = Icons.Default.WarningAmber,
                                color = SkladisceColors.Danger,
                                bg = SkladisceColors.DangerBg
                            ) { viewModel.openInventoryWithFilter(stockFilter = "low") }
                        }
                        if (incompleteCount > 0) {
                            AlertStatCard(
                                label = "Nepopolne garniture",
                                count = incompleteCount,
                                icon = Icons.Default.Inventory,
                                color = SkladisceColors.Warning,
                                bg = SkladisceColors.WarningBg
                            ) { viewModel.openInventoryWithFilter(stockFilter = "incomplete") }
                        }
                        if (scattered.isNotEmpty()) {
                            AlertStatCard(
                                label = "Razpršeni artikli",
                                count = scattered.size,
                                icon = Icons.Default.SwapHoriz,
                                color = SkladisceColors.Primary,
                                bg = Color(0x2238BDF8)
                            ) { viewModel.openConsolidationModal() }
                        }
                    }
                }
            }
        }

        // 6. ZADNJI PREMIKI
        item {
            SkladisceCard(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.History, contentDescription = null, tint = SkladisceColors.Primary, modifier = Modifier.size(18.dp))
                            Text("Zadnji premiki", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        TextButton(
                            onClick = { viewModel.selectTab(AppTab.HISTORY) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("Vsi premiki →", color = SkladisceColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    if (logs.isEmpty()) {
                        Text("Še ni zabeleženih premikov zaloge.", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    } else {
                        logs.take(4).forEach { log ->
                            val sign = if (log.changeAmount > 0) "+${log.changeAmount}" else "${log.changeAmount}"
                            val col = when {
                                log.changeAmount > 0 -> SkladisceColors.Success
                                log.changeAmount < 0 -> SkladisceColors.Danger
                                else -> SkladisceColors.Warning
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(SkladisceColors.BgPrimary)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        log.itemName.ifBlank { log.sku },
                                        color = SkladisceColors.TextMain,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${log.shelf} • ${WarehouseBusinessLogic.formatDisplayDateTime(log.timestamp)}",
                                        color = SkladisceColors.TextMuted,
                                        fontSize = 10.5.sp
                                    )
                                }
                                StatusPill(sign, col, col.copy(alpha = 0.16f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeQuickChip(
    label: String,
    color: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF0B1424),
        border = BorderStroke(1.dp, color.copy(alpha = 0.55f)),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun HomeActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    badge: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    SkladisceCard(
        borderColor = accent.copy(alpha = 0.35f),
        modifier = modifier.clickable { onClick() }
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(19.dp))
                }
                if (!badge.isNullOrBlank()) {
                    StatusPill(badge, accent, accent.copy(alpha = 0.18f))
                }
            }
            Text(
                title,
                color = SkladisceColors.TextMain,
                fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                color = SkladisceColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AlertStatCard(
    label: String,
    count: Int,
    icon: ImageVector,
    color: Color,
    bg: Color,
    onClick: () -> Unit
) {
    SkladisceCard(
        borderColor = color.copy(alpha = 0.55f),
        containerColor = bg,
        modifier = Modifier.clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(20.dp))
            Column {
                Text("$count $label", color = color, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                Text("Tapni za pregled →", color = SkladisceColors.TextMain, fontSize = 10.5.sp)
            }
        }
    }
}
