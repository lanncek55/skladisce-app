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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import si.skladisce.app.data.model.RackColumnData
import si.skladisce.app.data.model.RackMapLogic
import si.skladisce.app.data.model.ShelfCellData
import si.skladisce.app.data.model.ShelfCellStatus
import si.skladisce.app.ui.AppTab
import si.skladisce.app.ui.MainViewModel
import si.skladisce.app.ui.ScannerMode
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RackMapScreen(viewModel: MainViewModel) {
    val allItems by viewModel.allItems.collectAsState()
    val allBarcodes by viewModel.allBarcodes.collectAsState()
    val layout by viewModel.shelfQrLayout.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf("all") } // all | occupied | empty | attention
    var selectedRowKey by remember { mutableStateOf("") } // "" auto-picks first row, or "OTHER", or "A".."Z"
    var inspectedCellCode by remember { mutableStateOf<String?>(null) }

    val snapshot = remember(allItems, allBarcodes, layout, searchQuery) {
        RackMapLogic.buildSnapshot(allItems, allBarcodes, layout, searchQuery)
    }

    LaunchedEffect(snapshot.rows, snapshot.otherLocations) {
        val validKeys = snapshot.rows.map { it.letter.toString() } +
            (if (snapshot.otherLocations.isNotEmpty()) listOf("OTHER") else emptyList())
        if (selectedRowKey.isBlank() || selectedRowKey !in validKeys) {
            selectedRowKey = snapshot.rows.firstOrNull { it.occupiedShelves > 0 }?.letter?.toString()
                ?: snapshot.rows.firstOrNull()?.letter?.toString()
                ?: if (snapshot.otherLocations.isNotEmpty()) "OTHER" else ""
        }
    }

    val activeRow = remember(snapshot.rows, selectedRowKey) {
        snapshot.rows.firstOrNull { it.letter.toString() == selectedRowKey }
    }

    val allCellsFlat = remember(snapshot) {
        snapshot.rows.flatMap { it.racks }.flatMap { it.shelvesTopDown } + snapshot.otherLocations
    }
    val inspectedCell = remember(allCellsFlat, inspectedCellCode) {
        inspectedCellCode?.let { code -> allCellsFlat.firstOrNull { it.code == code } }
    }

    val occPct = if (snapshot.totalGridShelves > 0) {
        ((snapshot.occupiedGridShelves * 100f) / snapshot.totalGridShelves).toInt()
    } else 0

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 1. Iskanje na zemljevidu
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text("Najdi artikel, šifro, črtno kodo ali polico...", fontSize = 13.sp, color = SkladisceColors.TextDim)
                        },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = SkladisceColors.TextMuted) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Počisti", tint = SkladisceColors.TextMuted)
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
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
                        onClick = { viewModel.selectTab(AppTab.SETTINGS) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                        border = BorderStroke(1.dp, SkladisceColors.Border),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "Nastavi regale", tint = SkladisceColors.Primary)
                    }
                }
            }

            // 2. Zbirna statistika zasedenosti
            item {
                SkladisceCard(
                    borderColor = SkladisceColors.Primary.copy(alpha = 0.4f),
                    containerColor = Color(0xFF0E1B2E)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.GridView, null, tint = SkladisceColors.Primary, modifier = Modifier.size(18.dp))
                                Text(
                                    "Zasedeno ${snapshot.occupiedGridShelves} / ${snapshot.totalGridShelves} polic ($occPct %)",
                                    color = SkladisceColors.TextMain,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.5.sp
                                )
                            }
                            StatusPill("${snapshot.totalMappedBoxes} šk.", SkladisceColors.Primary, Color(0x2238BDF8))
                        }
                        LinearProgressIndicator(
                            progress = {
                                if (snapshot.totalGridShelves > 0) (snapshot.occupiedGridShelves.toFloat() / snapshot.totalGridShelves.toFloat()).coerceIn(0f, 1f) else 0f
                            },
                            color = SkladisceColors.Primary,
                            trackColor = SkladisceColors.BgCardElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val emptyCnt = (snapshot.totalGridShelves - snapshot.occupiedGridShelves).coerceAtLeast(0)
                            StatusPill("Praznih: $emptyCnt", SkladisceColors.TextMuted, SkladisceColors.BgCardElevated)
                            if (snapshot.attentionShelvesCount > 0) {
                                StatusPill("Opozorila: ${snapshot.attentionShelvesCount}", SkladisceColors.Warning, SkladisceColors.WarningBg)
                            }
                            if (searchQuery.isNotBlank()) {
                                StatusPill(
                                    "Zadeti: ${snapshot.matchedShelvesCount}",
                                    if (snapshot.matchedShelvesCount > 0) SkladisceColors.Success else SkladisceColors.Danger,
                                    if (snapshot.matchedShelvesCount > 0) SkladisceColors.SuccessBg else SkladisceColors.DangerBg
                                )
                            }
                        }
                    }
                }
            }

            // 3. Opozorilo o zadetkih v drugih vrstah med iskanjem
            if (searchQuery.isNotBlank() && snapshot.matchedShelvesCount > 0) {
                val matchingRows = snapshot.rows.filter { it.matchedCount > 0 && it.letter.toString() != selectedRowKey }
                val otherMatched = selectedRowKey != "OTHER" && snapshot.otherLocations.any { it.matchesSearch }
                if (matchingRows.isNotEmpty() || otherMatched) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Zadetki še v:", color = SkladisceColors.Primary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            matchingRows.forEach { r ->
                                FilterChip(
                                    selected = false,
                                    onClick = { selectedRowKey = r.letter.toString() },
                                    label = { Text("Vrsta ${r.letter} (${r.matchedCount})", fontSize = 11.5.sp) }
                                )
                            }
                            if (otherMatched) {
                                FilterChip(
                                    selected = false,
                                    onClick = { selectedRowKey = "OTHER" },
                                    label = { Text("Ostale lokacije", fontSize = 11.5.sp) }
                                )
                            }
                        }
                    }
                }
            }

            // 4. Izbira vrste (A..Z) in filtra stanja
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        snapshot.rows.forEach { row ->
                            val isSel = selectedRowKey == row.letter.toString()
                            val hasMatch = searchQuery.isNotBlank() && row.matchedCount > 0
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = when {
                                    isSel -> SkladisceColors.Primary
                                    hasMatch -> Color(0xFF0A362B)
                                    else -> SkladisceColors.BgCard
                                },
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        isSel -> SkladisceColors.Primary
                                        hasMatch -> SkladisceColors.Success
                                        else -> SkladisceColors.Border
                                    }
                                ),
                                modifier = Modifier.clickable { selectedRowKey = row.letter.toString() }
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        "${row.letter}",
                                        color = if (isSel) Color(0xFF042F2E) else SkladisceColors.TextMain,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                    Text(
                                        "${row.occupiedShelves}/${row.totalShelves}",
                                        color = if (isSel) Color(0xFF042F2E) else SkladisceColors.TextMuted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                        if (snapshot.otherLocations.isNotEmpty()) {
                            val isSel = selectedRowKey == "OTHER"
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSel) SkladisceColors.Accent else SkladisceColors.BgCard,
                                border = BorderStroke(1.dp, if (isSel) SkladisceColors.Accent else SkladisceColors.Border),
                                modifier = Modifier.clickable { selectedRowKey = "OTHER" }
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        "Ostale",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        "${snapshot.otherLocations.size} lok.",
                                        color = if (isSel) Color.White else SkladisceColors.TextMuted,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "all" to "Vse police",
                            "occupied" to "Zasedene",
                            "empty" to "Prazne",
                            "attention" to "Opozorila"
                        ).forEach { (id, lbl) ->
                            FilterChip(
                                selected = statusFilter == id,
                                onClick = { statusFilter = id },
                                label = { Text(lbl, fontSize = 11.5.sp) }
                            )
                        }
                    }
                }
            }

            // 5. Prikaz polic izbrane vrste ali ostalih lokacij
            if (selectedRowKey == "OTHER") {
                val filteredOther = snapshot.otherLocations.filter { cell ->
                    when (statusFilter) {
                        "occupied" -> cell.totalBoxes > 0
                        "empty" -> cell.totalBoxes == 0
                        "attention" -> cell.status == ShelfCellStatus.ATTENTION
                        else -> true
                    }
                }
                items(filteredOther, key = { it.code }) { cell ->
                    ShelfGridCellCard(
                        cell = cell,
                        hasSearchQuery = searchQuery.isNotBlank(),
                        onClick = { inspectedCellCode = cell.code }
                    )
                }
            } else if (activeRow != null) {
                items(activeRow.racks.chunked(2), key = { pair -> pair.joinToString("_") { it.rackKey } }) { rackPair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        rackPair.forEach { rackCol ->
                            RackColumnVisualCard(
                                column = rackCol,
                                statusFilter = statusFilter,
                                hasSearchQuery = searchQuery.isNotBlank(),
                                onSelectCell = { inspectedCellCode = it.code },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (rackPair.size == 1) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                item {
                    SkladisceCard(Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Zemljevid regalov še nima definiranih vrst.", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold)
                            Text("V Nastavitvah lahko nastaviš postavitev regalov (A/0/0–Z/5/5).", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }

    // Spodnji pregled vsebine police
    inspectedCell?.let { cell ->
        ModalBottomSheet(
            onDismissRequest = { inspectedCellCode = null },
            containerColor = SkladisceColors.BgCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0x2238BDF8)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.QrCode2, null, tint = SkladisceColors.Primary)
                        }
                        Column {
                            Text("Polica ${cell.code}", color = SkladisceColors.TextMain, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                            Text(
                                if (cell.totalBoxes == 0) "Trenutno prazna polica"
                                else "${cell.entries.size} pozicij • Skupaj ${cell.totalBoxes} škatel",
                                color = SkladisceColors.TextMuted,
                                fontSize = 12.sp
                            )
                        }
                    }
                    StatusPill(
                        text = when (cell.status) {
                            ShelfCellStatus.EMPTY -> "Prazno"
                            ShelfCellStatus.ATTENTION -> "Pozor"
                            ShelfCellStatus.OK -> "OK"
                        },
                        textColor = when (cell.status) {
                            ShelfCellStatus.EMPTY -> SkladisceColors.TextMuted
                            ShelfCellStatus.ATTENTION -> SkladisceColors.Warning
                            ShelfCellStatus.OK -> SkladisceColors.Success
                        },
                        bgColor = when (cell.status) {
                            ShelfCellStatus.EMPTY -> SkladisceColors.BgCardElevated
                            ShelfCellStatus.ATTENTION -> SkladisceColors.WarningBg
                            ShelfCellStatus.OK -> SkladisceColors.SuccessBg
                        }
                    )
                }

                HorizontalDivider(color = SkladisceColors.Border)

                if (cell.entries.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        cell.entries.forEach { entry ->
                            val fullItem = allItems.firstOrNull { it.sku == entry.sku }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = SkladisceColors.BgPrimary,
                                border = BorderStroke(1.dp, SkladisceColors.Border),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Text(entry.sku, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                            if (entry.boxTotal > 1) {
                                                StatusPill("Šk. ${entry.boxNum}/${entry.boxTotal}", SkladisceColors.TextMuted, SkladisceColors.BgCardElevated)
                                            }
                                            if (entry.isLowStock || entry.hasIncomplete) {
                                                StatusPill("!", SkladisceColors.Warning, SkladisceColors.WarningBg)
                                            }
                                        }
                                        Text(
                                            entry.itemName,
                                            color = SkladisceColors.TextMain,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text("Na tej polici: ${entry.count} kos", color = SkladisceColors.Success, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (fullItem != null) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            IconButton(
                                                onClick = {
                                                    inspectedCellCode = null
                                                    viewModel.openQuickStockChange(fullItem, isReceive = true)
                                                },
                                                modifier = Modifier.size(34.dp)
                                            ) {
                                                Icon(Icons.Default.Add, contentDescription = "Spremeni zalogo", tint = SkladisceColors.Success, modifier = Modifier.size(18.dp))
                                            }
                                            IconButton(
                                                onClick = {
                                                    inspectedCellCode = null
                                                    viewModel.openEditItemModal(fullItem)
                                                },
                                                modifier = Modifier.size(34.dp)
                                            ) {
                                                Icon(Icons.Default.Edit, contentDescription = "Uredi", tint = SkladisceColors.Primary, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Text("Hitra dejanja za polico ${cell.code}:", color = SkladisceColors.TextMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = {
                            val code = cell.code
                            inspectedCellCode = null
                            viewModel.openScanner(ScannerMode.RECEIVE, shelfCode = code)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Prevzem sem", color = Color(0xFF032E1E), fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                    Button(
                        onClick = {
                            val code = cell.code
                            inspectedCellCode = null
                            viewModel.openScanner(ScannerMode.MOVE, shelfCode = code)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.SwapHoriz, null, tint = Color(0xFF042F2E), modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Premik od tod", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                    }
                }
                OutlinedButton(
                    onClick = {
                        val code = cell.code
                        inspectedCellCode = null
                        viewModel.openScanner(ScannerMode.AUDIT, shelfCode = code)
                    },
                    border = BorderStroke(1.dp, SkladisceColors.Accent.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FactCheck, null, tint = SkladisceColors.Accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Inventura police ${cell.code}", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun RackColumnVisualCard(
    column: RackColumnData,
    statusFilter: String,
    hasSearchQuery: Boolean,
    onSelectCell: (ShelfCellData) -> Unit,
    modifier: Modifier = Modifier
) {
    SkladisceCard(
        borderColor = if (column.occupiedCount > 0) SkladisceColors.Border else SkladisceColors.Border.copy(alpha = 0.6f),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Regal ${column.rackKey}", color = SkladisceColors.TextMain, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                Text("${column.totalBoxes} šk.", color = SkladisceColors.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            column.shelvesTopDown.forEach { cell ->
                val passesFilter = when (statusFilter) {
                    "occupied" -> cell.totalBoxes > 0
                    "empty" -> cell.totalBoxes == 0
                    "attention" -> cell.status == ShelfCellStatus.ATTENTION
                    else -> true
                }
                if (passesFilter) {
                    ShelfGridCellCard(
                        cell = cell,
                        hasSearchQuery = hasSearchQuery,
                        onClick = { onSelectCell(cell) }
                    )
                } else {
                    // Zatemnjena vrstica ohrani fizični nivo police
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0x550B111F))
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(cell.code, color = SkladisceColors.TextDim.copy(alpha = 0.5f), fontSize = 10.5.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfGridCellCard(
    cell: ShelfCellData,
    hasSearchQuery: Boolean,
    onClick: () -> Unit
) {
    val bg = when {
        cell.matchesSearch -> Color(0xFF0A3A36)
        cell.status == ShelfCellStatus.ATTENTION -> Color(0xFF2B210B)
        cell.status == ShelfCellStatus.OK -> Color(0xFF10253A)
        else -> Color(0xFF0D1322)
    }
    val border = when {
        cell.matchesSearch -> SkladisceColors.Primary
        cell.status == ShelfCellStatus.ATTENTION -> SkladisceColors.Warning.copy(alpha = 0.7f)
        cell.status == ShelfCellStatus.OK -> SkladisceColors.Success.copy(alpha = 0.5f)
        else -> SkladisceColors.Border.copy(alpha = 0.5f)
    }
    val dimAlpha = if (hasSearchQuery && !cell.matchesSearch) 0.45f else 1f

    Surface(
        shape = RoundedCornerShape(9.dp),
        color = bg.copy(alpha = dimAlpha),
        border = BorderStroke(if (cell.matchesSearch) 1.5.dp else 1.dp, border.copy(alpha = dimAlpha)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    cell.code,
                    color = if (cell.matchesSearch) SkladisceColors.Primary else SkladisceColors.TextMain.copy(alpha = dimAlpha),
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 11.5.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (cell.status != ShelfCellStatus.EMPTY) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (cell.status == ShelfCellStatus.ATTENTION) SkladisceColors.Warning else SkladisceColors.Success
                                )
                        )
                    }
                    Text(
                        if (cell.totalBoxes > 0) "${cell.totalBoxes}" else "—",
                        color = if (cell.totalBoxes > 0) SkladisceColors.Success else SkladisceColors.TextDim,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 11.5.sp
                    )
                }
            }
            if (cell.entries.isNotEmpty()) {
                val preview = cell.entries.first().itemName +
                    if (cell.entries.size > 1) " (+${cell.entries.size - 1})" else ""
                Text(
                    preview,
                    color = SkladisceColors.TextMuted.copy(alpha = dimAlpha),
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
