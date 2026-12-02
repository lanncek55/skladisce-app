package si.skladisce.app.ui.modals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import si.skladisce.app.cloud.CloudSyncState
import si.skladisce.app.cloud.CloudSyncStatus
import si.skladisce.app.data.model.WarehouseBusinessLogic
import si.skladisce.app.ui.theme.SkladisceCard
import si.skladisce.app.ui.theme.SkladisceColors
import si.skladisce.app.ui.theme.StatusPill

@Composable
fun CloudSyncDialog(
    status: CloudSyncStatus,
    onDismiss: () -> Unit,
    onTestConnection: (String) -> Unit,
    onLogin: (String, String, String) -> Unit,
    onSyncNow: () -> Unit,
    onLogout: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit
) {
    val isLoggedIn = status.serverUrl.isNotBlank() &&
        status.username.isNotBlank() &&
        status.state != CloudSyncState.AUTH_REQUIRED &&
        status.state != CloudSyncState.NOT_CONFIGURED

    var urlInput by remember(status.serverUrl) { mutableStateOf(status.serverUrl) }
    var userInput by remember(status.username) { mutableStateOf(status.username) }
    var passInput by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            color = SkladisceColors.BgCard,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, SkladisceColors.Border),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val headerIcon = when (status.state) {
                            CloudSyncState.SYNCING -> Icons.Default.CloudSync
                            CloudSyncState.OFFLINE, CloudSyncState.OFFLINE_PENDING, CloudSyncState.ERROR, CloudSyncState.AUTH_REQUIRED -> Icons.Default.CloudOff
                            else -> Icons.Default.CloudDone
                        }
                        Icon(headerIcon, contentDescription = null, tint = SkladisceColors.Primary)
                        Text(
                            "Strežniška sinhronizacija",
                            color = SkladisceColors.TextMain,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Zapri", tint = SkladisceColors.TextMuted)
                    }
                }

                // Statusna kartica
                SkladisceCard(containerColor = SkladisceColors.BgPrimary) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            StatusPill(
                                text = if (status.isOnline) "Signal aktiven" else "Brez signala (Offline)",
                                textColor = if (status.isOnline) SkladisceColors.Success else SkladisceColors.Warning,
                                bgColor = if (status.isOnline) SkladisceColors.SuccessBg else SkladisceColors.WarningBg
                            )
                            if (status.pendingChanges > 0) {
                                StatusPill(
                                    text = "Čaka: ${status.pendingChanges}",
                                    textColor = SkladisceColors.Warning,
                                    bgColor = SkladisceColors.WarningBg
                                )
                            }
                        }
                        Text(status.statusMessage, color = SkladisceColors.TextMain, fontSize = 12.5.sp)
                        if (status.lastSyncAt.isNotBlank()) {
                            Text(
                                "Zadnja sinhronizacija: ${WarehouseBusinessLogic.formatDisplayDateTime(status.lastSyncAt)}" +
                                    if (status.serverHash.isNotBlank()) " · ${status.serverHash}" else "",
                                color = SkladisceColors.TextMuted,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }

                if (isLoggedIn) {
                    SkladisceCard(containerColor = SkladisceColors.BgCardElevated) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Strežnik: ${status.serverUrl}", color = SkladisceColors.TextMain, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("Uporabnik: ${status.displayName.ifBlank { status.username }} (${status.username})", color = SkladisceColors.TextMuted, fontSize = 12.sp)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Samodejna sinhronizacija", color = SkladisceColors.TextMain, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            Text("Samodejno pošlje spremembe ob povrnitvi signala", color = SkladisceColors.TextMuted, fontSize = 11.sp)
                        }
                        Switch(
                            checked = status.autoSyncEnabled,
                            onCheckedChange = onToggleAutoSync
                        )
                    }

                    Button(
                        onClick = onSyncNow,
                        enabled = status.state != CloudSyncState.SYNCING,
                        colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp), tint = Color(0xFF042F2E))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (status.state == CloudSyncState.SYNCING) "Sinhroniziram..." else "Sinhroniziraj zdaj",
                            color = Color(0xFF042F2E),
                            fontWeight = FontWeight.Bold
                        )
                    }

                    OutlinedButton(
                        onClick = onLogout,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SkladisceColors.Danger),
                        border = BorderStroke(1.dp, SkladisceColors.Danger.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Odjava s strežnika")
                    }
                } else {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("URL strežnika (cPanel HTTPS)") },
                        placeholder = { Text("https://tvoja-domena.si/skladisce") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = userInput,
                        onValueChange = { userInput = it },
                        label = { Text("Uporabniško ime") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = passInput,
                        onValueChange = { passInput = it },
                        label = { Text("Geslo") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "Pokaži geslo",
                                    tint = SkladisceColors.TextMuted
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { onTestConnection(urlInput) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Preveri povezavo", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onLogin(urlInput, userInput, passInput) },
                            enabled = urlInput.isNotBlank() && userInput.isNotBlank() && passInput.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = SkladisceColors.Primary),
                            modifier = Modifier.weight(1.2f)
                        ) {
                            Text("Prijava in prenos", color = Color(0xFF042F2E), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }

                    Text(
                        "Aplikacija deluje tudi popolnoma offline brez prijave. Po prijavi se vse spremembe samodejno sinhronizirajo ob signalu.",
                        color = SkladisceColors.TextDim,
                        fontSize = 11.sp
                    )
                }
            }
        }
    }
}
