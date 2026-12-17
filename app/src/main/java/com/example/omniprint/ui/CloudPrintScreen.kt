package com.example.omniprint.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.omniprint.model.CloudEndpointConfig
import com.example.omniprint.model.DiscoveredPrinter
import com.example.ui.theme.MonoLabelStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CloudPrintScreen(
    endpoints: List<CloudEndpointConfig>,
    cloudPrinters: List<DiscoveredPrinter>,
    cloudState: CloudUiState,
    onAddEndpoint: (
        name: String,
        url: String,
        authScheme: String,
        username: String,
        token: String,
        encryptPayloads: Boolean
    ) -> Unit,
    onSyncEndpoint: (String) -> Unit,
    onDeleteEndpoint: (String) -> Unit,
    onRegisterManualPrinter: (
        endpointId: String,
        remotePrinterId: String,
        printerName: String,
        supportsColor: Boolean,
        supportsDuplex: Boolean
    ) -> Unit,
    onSelectCloudPrinterInStudio: (DiscoveredPrinter) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    var authScheme by remember { mutableStateOf("Bearer") }
    var username by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var encryptPayloads by remember { mutableStateOf(true) }

    var manualPrinterTargetEndpointId by remember { mutableStateOf<String?>(null) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "cloud_header") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.cloud_title),
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(999.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_badge),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.cloud_subtitle),
                        style = MonoLabelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (cloudState.statusMessage != null) {
                item(key = "cloud_status_banner") {
                    Surface(
                        color = if (cloudState.isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = cloudState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (cloudState.isError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            item(key = "cloud_setup_card") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("Add Remote HTTPS Cloud Relay", style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            text = "Credentials are encrypted inside Android KeyStore AES-256-GCM. Remote jobs are distinct from local Wi-Fi/USB printers.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("Relay Name") },
                            placeholder = { Text("Office Headquarters Cloud") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_relay_name_input")
                        )
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("HTTPS Endpoint URL") },
                            placeholder = { Text("https://print.example.com") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_relay_url_input")
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = authScheme == "Bearer",
                                onClick = { authScheme = "Bearer" },
                                label = { Text("Bearer Token") }
                            )
                            FilterChip(
                                selected = authScheme == "Basic",
                                onClick = { authScheme = "Basic" },
                                label = { Text("Basic Auth") }
                            )
                        }

                        if (authScheme == "Basic") {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("Username") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text(if (authScheme == "Basic") "Password / Secret" else "API Bearer Token") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_relay_token_input")
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_encrypt_toggle),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = encryptPayloads,
                                onCheckedChange = { encryptPayloads = it },
                                modifier = Modifier.testTag("cloud_encrypt_switch")
                            )
                        }

                        Button(
                            onClick = {
                                onAddEndpoint(name, url, authScheme, username, token, encryptPayloads)
                                token = ""
                            },
                            enabled = !cloudState.isConnecting && url.startsWith("https://", ignoreCase = true) && url.length > 9,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cloud_connect_button")
                        ) {
                            if (cloudState.isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Connecting…")
                            } else {
                                Icon(Icons.Default.Cloud, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.cloud_add_relay))
                            }
                        }
                    }
                }
            }

            if (endpoints.isNotEmpty()) {
                item(key = "cloud_relays_title") {
                    Text("Configured Cloud Relays", style = MaterialTheme.typography.titleLarge)
                }

                items(endpoints, key = { it.id }) { ep ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(ep.name, style = MaterialTheme.typography.titleMedium)
                                    Text(ep.baseUrl, style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                                    Text(
                                        text = buildString {
                                            append(ep.authScheme)
                                            append(" · ")
                                            append(if (ep.hasToken) "KeyStore Token Saved" else "No Token")
                                            if (ep.encryptPayloads) append(" · AES-256-GCM")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onDeleteEndpoint(ep.id) }) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = "Remove cloud relay",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            ep.lastError?.let { err ->
                                Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { onSyncEndpoint(ep.id) }) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Sync Printers")
                                }
                                OutlinedButton(onClick = { manualPrinterTargetEndpointId = ep.id }) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Add Remote Printer ID")
                                }
                            }
                        }
                    }
                }
            }

            if (cloudPrinters.isNotEmpty()) {
                item(key = "cloud_printers_title") {
                    Text("Remote Cloud Printers", style = MaterialTheme.typography.titleLarge)
                }
                items(cloudPrinters, key = { it.id }) { printer ->
                    Card(
                        onClick = { onSelectCloudPrinterInStudio(printer) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.55f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(Icons.Default.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(printer.effectiveName, style = MaterialTheme.typography.titleMedium)
                                Text(printer.primaryAddressLabel(), style = MonoLabelStyle, color = MaterialTheme.colorScheme.primary)
                            }
                            Text("Print →", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    manualPrinterTargetEndpointId?.let { epId ->
        var remoteId by remember { mutableStateOf("") }
        var pName by remember { mutableStateOf("") }
        var colorSupported by remember { mutableStateOf(true) }
        var duplexSupported by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { manualPrinterTargetEndpointId = null },
            title = { Text("Register Remote Cloud Printer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = remoteId,
                        onValueChange = { remoteId = it },
                        label = { Text("Remote Printer ID") },
                        placeholder = { Text("hq-laser-floor3") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pName,
                        onValueChange = { pName = it },
                        label = { Text("Display Name") },
                        placeholder = { Text("HQ 3rd Floor Color Laser") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Supports Color")
                        Switch(checked = colorSupported, onCheckedChange = { colorSupported = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Supports Duplex")
                        Switch(checked = duplexSupported, onCheckedChange = { duplexSupported = it })
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onRegisterManualPrinter(epId, remoteId.trim(), pName.trim(), colorSupported, duplexSupported)
                        manualPrinterTargetEndpointId = null
                    },
                    enabled = remoteId.isNotBlank()
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { manualPrinterTargetEndpointId = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}
