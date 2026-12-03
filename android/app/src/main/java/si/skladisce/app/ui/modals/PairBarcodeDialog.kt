package si.skladisce.app.ui.modals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import si.skladisce.app.data.db.ArticleBarcodeEntity
import si.skladisce.app.data.model.InventoryItem
import si.skladisce.app.ui.PairBarcodeRequest
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@Composable
fun PairBarcodeDialog(
    request: PairBarcodeRequest,
    allItems: List<InventoryItem>,
    barcodes: List<ArticleBarcodeEntity>,
    scannedCode: String,
    onClearScannedCode: () -> Unit,
    onRequestScanBarcode: () -> Unit,
    onSave: (barcode: String, sku: String, boxNum: Int, label: String) -> Unit,
    onDelete: (barcode: String) -> Unit,
    onDismiss: () -> Unit
) {
    var barcodeText by remember(request) { mutableStateOf(request.prefillBarcode) }
    var selectedSku by remember(request) { mutableStateOf(request.prefillSku) }
    var itemSearch by remember { mutableStateOf("") }
    var boxNum by remember(request) { mutableIntStateOf(request.prefillBoxNum.coerceAtLeast(1)) }
    var labelText by remember { mutableStateOf("") }

    LaunchedEffect(scannedCode) {
        if (scannedCode.isNotBlank()) {
            barcodeText = scannedCode
            onClearScannedCode()
        }
    }

    val selectedItem = remember(selectedSku, allItems) {
        allItems.firstOrNull { it.sku == selectedSku }
    }
    val maxBox = (selectedItem?.boxTotal ?: 1).coerceAtLeast(1)
    val effectiveBoxNum = boxNum.coerceIn(1, maxBox)

    val filteredItems = remember(itemSearch, allItems) {
        val q = itemSearch.trim().lowercase()
        allItems.filter {
            q.isEmpty() || it.sku.lowercase().contains(q) || it.name.lowercase().contains(q)
        }.take(25)
    }

    val itemNameBySku = remember(allItems) {
        allItems.associate { it.sku to it.name }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = SkladisceColors.BgCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, SkladisceColors.Border),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Link, contentDescription = null, tint = SkladisceColors.Primary)
                        Text(
                            "Parjenje črtnih kod",
                            color = SkladisceColors.TextMain,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted)
                    }
                }

                // 1. Črtna koda + Skeniraj
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = barcodeText,
                        onValueChange = { barcodeText = it },
                        label = { Text("Črtna koda (EAN / Code128)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = onRequestScanBarcode,
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.BgCardElevated)
                    ) {
                        Icon(Icons.Default.QrCodeScanner, contentDescription = "Skeniraj", tint = SkladisceColors.Primary)
                    }
                }

                // 2. Izbira izdelka
                if (selectedItem != null) {
                    SkladisceCard(borderColor = SkladisceColors.Primary.copy(alpha = 0.55f)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(selectedItem.sku, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                Text(selectedItem.name, color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 2)
                            }
                            OutlinedButton(onClick = { selectedSku = "" }) {
                                Text("Zamenjaj", fontSize = 11.5.sp)
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = itemSearch,
                        onValueChange = { itemSearch = it },
                        label = { Text("Poišči izdelek (šifra ali naziv)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 150.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(filteredItems, key = { it.sku }) { item ->
                            SkladisceCard(
                                containerColor = SkladisceColors.BgPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedSku = item.sku
                                        boxNum = 1
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.name, color = SkladisceColors.TextMain, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("${item.sku} · ${item.boxTotal} šk.", color = SkladisceColors.TextMuted, fontSize = 11.sp)
                                    }
                                    StatusPill("Izberi", SkladisceColors.Primary, Color(0x2238BDF8))
                                }
                            }
                        }
                    }
                }

                // 3. Škatla in opomba + Shrani
                if (maxBox > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Škatla:", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                        for (b in 1..maxBox) {
                            FilterChip(
                                selected = effectiveBoxNum == b,
                                onClick = { boxNum = b },
                                label = { Text("Šk. $b/$maxBox", fontSize = 11.5.sp) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = labelText,
                    onValueChange = { labelText = it },
                    label = { Text("Opomba oznake (opcijsko)") },
                    placeholder = { Text("npr. Zunanja škatla dobavitelja") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Button(
                    onClick = {
                        onSave(barcodeText, selectedSku, effectiveBoxNum, labelText)
                        barcodeText = ""
                        labelText = ""
                    },
                    enabled = barcodeText.isNotBlank() && selectedSku.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color(0xFF042F2E))
                    Spacer(Modifier.width(6.dp))
                    Text("Poveži črtno kodo z izdelkom", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold)
                }

                HorizontalDivider(color = SkladisceColors.Border)

                // 4. Obstoječe povezave
                Text("Povezane kode (${barcodes.size})", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 175.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(barcodes, key = { it.barcode }) { bc ->
                        SkladisceCard(containerColor = SkladisceColors.BgPrimary) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(bc.barcode, color = SkladisceColors.Primary, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                                    val artName = itemNameBySku[bc.sku] ?: "Artikel ${bc.sku}"
                                    Text(
                                        "${bc.sku} · $artName (Šk. ${bc.boxNum})",
                                        color = SkladisceColors.TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { onDelete(bc.barcode) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Odstrani", tint = SkladisceColors.Danger, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
