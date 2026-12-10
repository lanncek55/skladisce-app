package si.skladisce.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import si.skladisce.app.data.model.AuditEntry
import si.skladisce.app.ui.MainViewModel
import si.skladisce.app.ui.ScannerMode
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@Composable
fun AuditScreen(viewModel: MainViewModel) {
    val entries by viewModel.auditEntries.collectAsState()
    val shelfFilter by viewModel.auditShelfFilter.collectAsState()
    val itemFilter by viewModel.auditItemFilter.collectAsState()
    val scanInput by viewModel.auditScanInput.collectAsState()
    val shelfSummaries by viewModel.auditShelfSummaries.collectAsState()
    val diffSummary by viewModel.auditDiffSummary.collectAsState()
    val lastFeedback by viewModel.auditLastFeedback.collectAsState()

    val filteredByShelf = remember(entries, shelfFilter) {
        entries.filter { shelfFilter == "all" || it.shelf.equals(shelfFilter, ignoreCase = true) }
    }

    val displayed = remember(filteredByShelf, itemFilter) {
        when (itemFilter) {
            "diff" -> filteredByShelf.filter { it.isCounted && it.diff != 0 }
            "uncounted" -> filteredByShelf.filter { !it.isCounted }
            "matched" -> filteredByShelf.filter { it.isCounted && it.diff == 0 }
            else -> filteredByShelf
        }
    }

    val completedShelves = remember(shelfSummaries) { shelfSummaries.count { it.isCompleted } }
    val totalShelves = shelfSummaries.size
    val totalCountedPos = entries.count { it.isCounted }
    val progressFrac = if (entries.isNotEmpty()) (totalCountedPos.toFloat() / entries.size.toFloat()).coerceIn(0f, 1f) else 0f

    val activeShelfSummary = remember(shelfSummaries, shelfFilter) {
        if (shelfFilter == "all") null
        else shelfSummaries.firstOrNull { it.shelf.equals(shelfFilter, ignoreCase = true) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 92.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Glava in Ponastavi (varno s potrditvenim oknom)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Popis zalog po regalih", color = SkladisceColors.TextMain, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                        Text("Voden pregled z varovalom pred napakami", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { viewModel.requestResetAuditSession() },
                        border = BorderStroke(1.dp, SkladisceColors.Danger.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp), tint = SkladisceColors.Danger)
                        Spacer(Modifier.width(4.dp))
                        Text("Ponastavi", color = SkladisceColors.Danger, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Splošni napredek + gumb za deljen zaslon s kamero
            item {
                SkladisceCard(
                    borderColor = SkladisceColors.Primary.copy(alpha = 0.45f),
                    containerColor = Color(0xFF0E1B2D)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Preverjeno $completedShelves / $totalShelves polic",
                                color = SkladisceColors.TextMain,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.5.sp
                            )
                            Text(
                                "Prešteto $totalCountedPos/${entries.size} poz. · Razlik: ${diffSummary.changedEntries.size}",
                                color = if (diffSummary.changedEntries.isNotEmpty()) SkladisceColors.Warning else SkladisceColors.TextMuted,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progressFrac },
                            color = SkladisceColors.Primary,
                            trackColor = SkladisceColors.BgCardElevated,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Button(
                            onClick = {
                                viewModel.openScanner(
                                    mode = ScannerMode.AUDIT,
                                    shelfCode = shelfFilter.takeIf { it != "all" }
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth().height(44.dp)
                        ) {
                            Icon(Icons.Default.CameraAlt, null, tint = Color(0xFF042F2E), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Popis s kamero (deljen zaslon)",
                                color = Color(0xFF042F2E),
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            // Vodoraven trak polic s statusom (✅ / 🔄 / ⬜) + ročni vnos šifre
            item {
                SkladisceCard(Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Izberi regal ali polico:", color = SkladisceColors.TextMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = shelfFilter == "all",
                                onClick = { viewModel.setAuditShelfFilter("all") },
                                label = { Text("Vse police (${entries.size})", fontSize = 11.5.sp) }
                            )
                            shelfSummaries.forEach { sh ->
                                val icon = when {
                                    sh.isCompleted -> "✅ "
                                    sh.countedPositions > 0 -> "🔄 "
                                    else -> "⬜ "
                                }
                                FilterChip(
                                    selected = shelfFilter.equals(sh.shelf, ignoreCase = true),
                                    onClick = { viewModel.setAuditShelfFilter(sh.shelf) },
                                    label = {
                                        Text(
                                            "$icon${sh.shelf} (${sh.countedPositions}/${sh.totalPositions})",
                                            fontSize = 11.5.sp
                                        )
                                    }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = scanInput,
                                onValueChange = { viewModel.setAuditScanInput(it) },
                                label = { Text("Šifra (SKU) ali črtna koda") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = { viewModel.incrementAuditBySku(scanInput, 1) },
                                colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                                modifier = Modifier.height(52.dp)
                            ) {
                                Text("Štej (+1)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF032E1E))
                            }
                        }
                    }
                }
            }

            // Zadnji sken + gumb Razveljavi
            lastFeedback?.let { fb ->
                item {
                    SkladisceCard(
                        borderColor = if (fb.isWarning) SkladisceColors.Warning else SkladisceColors.Success,
                        containerColor = if (fb.isWarning) Color(0x22F59E0B) else Color(0x2210B981),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = fb.summaryText,
                                color = if (fb.isWarning) SkladisceColors.Warning else SkladisceColors.Success,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { viewModel.undoLastAuditScan() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Undo, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Razveljavi", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Zaključek izbrane police (z varovalko za nepreštete)
            if (shelfFilter != "all") {
                item {
                    val isDone = activeShelfSummary?.isCompleted == true
                    val uncountedCount = filteredByShelf.count { !it.isCounted }
                    SkladisceCard(
                        borderColor = if (isDone) SkladisceColors.Success else SkladisceColors.Border,
                        containerColor = if (isDone) Color(0xFF0D2820) else SkladisceColors.BgCardElevated
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (isDone) "✅ Polica $shelfFilter je zaključena" else "Polica $shelfFilter v delu",
                                    color = SkladisceColors.TextMain,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(
                                    if (uncountedCount == 0) "Vse pozicije na tej polici so preštete."
                                    else "Še $uncountedCount nepreštetih pozicij na tej polici.",
                                    color = SkladisceColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                            if (isDone) {
                                OutlinedButton(onClick = { viewModel.reopenAuditShelf(shelfFilter) }) {
                                    Text("Ponovno odpri", fontSize = 11.5.sp)
                                }
                            } else {
                                Button(
                                    onClick = { viewModel.requestFinishAuditShelf(shelfFilter) },
                                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success)
                                ) {
                                    Icon(Icons.Default.CheckCircle, null, tint = Color(0xFF032E1E), modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Zaključi polico", color = Color(0xFF032E1E), fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Filtri postavk
            item {
                val filterTotal = filteredByShelf.size
                val filterDiff = filteredByShelf.count { it.isCounted && it.diff != 0 }
                val filterUncounted = filteredByShelf.count { !it.isCounted }
                val filterMatched = filteredByShelf.count { it.isCounted && it.diff == 0 }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "all" to "Vse ($filterTotal)",
                        "uncounted" to "Neprešteto ($filterUncounted)",
                        "diff" to "Samo odstopanja ($filterDiff)",
                        "matched" to "Usklajeno ($filterMatched)"
                    ).forEach { (id, label) ->
                        FilterChip(
                            selected = itemFilter == id,
                            onClick = { viewModel.setAuditItemFilter(id) },
                            label = { Text(label, fontSize = 11.5.sp) }
                        )
                    }
                }
            }

            items(displayed, key = { it.key }) { entry ->
                AuditEntryRowCard(
                    entry = entry,
                    onCountChange = { viewModel.updateAuditEntryCount(entry.key, it) },
                    onMatchBook = { viewModel.matchAuditEntryToBook(entry.key) }
                )
            }
        }

        // Spodnja pripeta akcijska vrstica
        Surface(
            color = SkladisceColors.BgHeader,
            tonalElevation = 6.dp,
            border = BorderStroke(1.dp, SkladisceColors.Border),
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { viewModel.exportAuditReportPdf() },
                    modifier = Modifier.weight(0.85f)
                ) {
                    Icon(Icons.Default.PictureAsPdf, contentDescription = null, modifier = Modifier.size(16.dp), tint = SkladisceColors.Primary)
                    Spacer(Modifier.width(4.dp))
                    Text("PDF zapisnik", fontSize = 12.sp)
                }
                Button(
                    onClick = { viewModel.requestApplyAuditResults() },
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Success),
                    modifier = Modifier.weight(1.35f)
                ) {
                    val ch = diffSummary.changedEntries.size
                    Text(
                        if (ch > 0) "Preglej in potrdi ($ch)" else "Potrdi in uskladi zalogo",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        color = Color(0xFF032E1E)
                    )
                }
            }
        }
    }
}

@Composable
private fun AuditEntryRowCard(
    entry: AuditEntry,
    onCountChange: (Int) -> Unit,
    onMatchBook: () -> Unit
) {
    val borderCol = when {
        entry.isUnexpected -> SkladisceColors.Warning.copy(alpha = 0.75f)
        !entry.isCounted -> SkladisceColors.Border
        entry.diff == 0 -> SkladisceColors.Success.copy(alpha = 0.55f)
        else -> SkladisceColors.Danger.copy(alpha = 0.65f)
    }

    SkladisceCard(borderColor = borderCol) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.sku, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                        StatusPill("Šk. ${entry.boxNum}/${entry.boxTotal}", SkladisceColors.TextMuted, SkladisceColors.BgCardElevated)
                        StatusPill(entry.shelf, SkladisceColors.Accent, Color(0x226366F1))
                        if (entry.isUnexpected) {
                            StatusPill("Višek (nova lok.)", SkladisceColors.Warning, SkladisceColors.WarningBg)
                        }
                    }
                    Text(entry.name, color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                    Text("Knjižno stanje: ${entry.bookQty} kos", color = SkladisceColors.TextMuted, fontSize = 11.5.sp)
                }
                if (entry.isCounted) {
                    val badgeTxt = when {
                        entry.diff == 0 -> "OK (0)"
                        entry.diff > 0 -> "+${entry.diff}"
                        else -> "${entry.diff}"
                    }
                    StatusPill(
                        badgeTxt,
                        if (entry.diff == 0) SkladisceColors.Success else SkladisceColors.Danger,
                        if (entry.diff == 0) SkladisceColors.SuccessBg else SkladisceColors.DangerBg
                    )
                } else {
                    StatusPill("Neprešteto", SkladisceColors.Warning, SkladisceColors.WarningBg)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { onCountChange((if (entry.isCounted) entry.countedQty else 0) - 1) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(36.dp)
                    ) { Text("−", fontWeight = FontWeight.Bold) }

                    OutlinedTextField(
                        value = if (entry.isCounted) entry.countedQty.toString() else "",
                        onValueChange = { txt ->
                            val parsed = txt.filter { it.isDigit() }.toIntOrNull() ?: 0
                            onCountChange(parsed)
                        },
                        placeholder = { Text("0") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.width(84.dp)
                    )

                    Button(
                        onClick = { onCountChange((if (entry.isCounted) entry.countedQty else 0) + 1) },
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated),
                        contentPadding = PaddingValues(0.dp),
                        modifier = Modifier.size(36.dp)
                    ) { Text("+", fontWeight = FontWeight.Bold) }
                }

                if (!entry.isUnexpected) {
                    OutlinedButton(
                        onClick = onMatchBook,
                        border = BorderStroke(1.dp, SkladisceColors.Success.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp), tint = SkladisceColors.Success)
                        Spacer(Modifier.width(4.dp))
                        Text("Usklajeno (${entry.bookQty})", color = SkladisceColors.Success, fontSize = 11.5.sp)
                    }
                }
            }
        }
    }
}
