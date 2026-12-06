/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.screens.settings.integrations

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.metrolist.music.LocalConnectPlayback
import com.metrolist.music.LocalPlayerAwareWindowInsets
import com.metrolist.music.R
import com.metrolist.music.connect.ConnectDevice
import com.metrolist.music.connect.ConnectManager
import com.metrolist.music.constants.ConnectDeviceNameKey
import com.metrolist.music.constants.ConnectEnabledKey
import com.metrolist.music.constants.ConnectRelayEnabledKey
import com.metrolist.music.constants.ConnectRelayUrlKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.ui.component.IconButton
import com.metrolist.music.ui.component.InfoLabel
import com.metrolist.music.ui.component.Material3SettingsGroup
import com.metrolist.music.ui.component.Material3SettingsItem
import com.metrolist.music.ui.component.TextFieldDialog
import com.metrolist.music.ui.utils.backToMain
import com.metrolist.music.utils.rememberPreference

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectSettings(navController: NavController) {
    val manager = LocalConnectPlayback.current?.manager ?: return
    val (enabled, onEnabledChange) = rememberPreference(ConnectEnabledKey, false)
    val (deviceName, onDeviceNameChange) = rememberPreference(ConnectDeviceNameKey, "")
    val (relayEnabled, onRelayEnabledChange) = rememberPreference(ConnectRelayEnabledKey, false)
    val (relayUrl, onRelayUrlChange) = rememberPreference(ConnectRelayUrlKey, "")
    val (dataSyncId) = rememberPreference(DataSyncIdKey, "")
    var showRelayDialog by remember { mutableStateOf(false) }
    val devices by manager.devices.collectAsStateWithLifecycle()
    var showNameDialog by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ConnectDevice?>(null) }
    val shownName = deviceName.ifBlank { Build.MODEL }

    Column(
        Modifier
            .windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Bottom))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.windowInsetsPadding(LocalPlayerAwareWindowInsets.current.only(WindowInsetsSides.Top)))

        Material3SettingsGroup(
            items =
                listOf(
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.link),
                        title = { Text(stringResource(R.string.connect_enable)) },
                        description = { Text(stringResource(R.string.connect_enable_desc)) },
                        trailingContent = {
                            Switch(
                                checked = enabled,
                                onCheckedChange = onEnabledChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(if (enabled) R.drawable.check else R.drawable.close),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize),
                                    )
                                },
                            )
                        },
                        onClick = { onEnabledChange(!enabled) },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.edit),
                        title = { Text(stringResource(R.string.connect_device_name)) },
                        description = { Text(shownName) },
                        onClick = { showNameDialog = true },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.sync),
                        title = { Text(stringResource(R.string.connect_relay)) },
                        description = {
                            Text(
                                stringResource(
                                    if (relayEnabled && dataSyncId.isBlank()) R.string.connect_relay_needs_login else R.string.connect_relay_desc,
                                ),
                            )
                        },
                        trailingContent = {
                            Switch(
                                checked = relayEnabled,
                                onCheckedChange = onRelayEnabledChange,
                                thumbContent = {
                                    Icon(
                                        painter = painterResource(if (relayEnabled) R.drawable.check else R.drawable.close),
                                        contentDescription = null,
                                        modifier = Modifier.size(SwitchDefaults.IconSize),
                                    )
                                },
                            )
                        },
                        onClick = { onRelayEnabledChange(!relayEnabled) },
                    ),
                    Material3SettingsItem(
                        icon = painterResource(R.drawable.link),
                        title = { Text(stringResource(R.string.connect_relay_url)) },
                        description = { Text(relayUrl.ifBlank { stringResource(R.string.connect_relay_not_set) }) },
                        onClick = { showRelayDialog = true },
                    ),
                ),
        )

        val linked = devices.filter(ConnectDevice::linked)
        if (linked.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Material3SettingsGroup(
                title = stringResource(R.string.connect_linked_devices),
                items = linked.map { device -> linkedItem(device, manager, enabled) { removing = device } },
            )
        }

        if (enabled) {
            val nearby = devices.filterNot(ConnectDevice::linked)
            Spacer(Modifier.height(8.dp))
            if (nearby.isEmpty()) {
                InfoLabel(stringResource(R.string.connect_no_devices))
            } else {
                Material3SettingsGroup(
                    title = stringResource(R.string.connect_nearby_devices),
                    items =
                        nearby.map { device ->
                            Material3SettingsItem(
                                icon = painterResource(R.drawable.link),
                                title = { Text(device.name) },
                                trailingContent = {
                                    OutlinedButton(onClick = { manager.requestLink(device.id) }) {
                                        Text(stringResource(R.string.connect_link))
                                    }
                                },
                            )
                        },
                )
            }
        }
    }

    TopAppBar(
        title = { Text(stringResource(R.string.connect_title)) },
        navigationIcon = {
            IconButton(onClick = navController::navigateUp, onLongClick = navController::backToMain) {
                Icon(painterResource(R.drawable.arrow_back), contentDescription = null)
            }
        },
    )

    if (showRelayDialog) {
        TextFieldDialog(
            title = { Text(stringResource(R.string.connect_relay_url)) },
            initialTextFieldValue = TextFieldValue(relayUrl),
            placeholder = { Text("wss://relay.example.com/connect") },
            isInputValid = { it.isBlank() || it.trim().startsWith("wss://") || it.trim().startsWith("ws://") },
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
            onDone = { onRelayUrlChange(it.trim()) },
            onDismiss = { showRelayDialog = false },
        )
    }

    if (showNameDialog) {
        TextFieldDialog(
            title = { Text(stringResource(R.string.connect_device_name)) },
            initialTextFieldValue = TextFieldValue(shownName),
            isInputValid = { it.isNotBlank() && it.length <= 40 },
            onDone = { onDeviceNameChange(it.trim()) },
            onDismiss = { showNameDialog = false },
        )
    }

    removing?.let { device ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.connect_remove_title, device.name)) },
            text = { Text(stringResource(R.string.connect_remove_message)) },
            confirmButton = {
                TextButton(onClick = {
                    manager.unlink(device.id)
                    removing = null
                }) { Text(stringResource(R.string.connect_remove)) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun linkedItem(
    device: ConnectDevice,
    manager: ConnectManager,
    enabled: Boolean,
    onRemove: () -> Unit,
) = Material3SettingsItem(
    icon = painterResource(R.drawable.link),
    title = { Text(device.name) },
    description = {
        Text(
            stringResource(
                when {
                    device.needsRelink -> R.string.connect_needs_relink
                    device.online -> R.string.connect_online
                    else -> R.string.connect_offline
                },
            ),
        )
    },
    trailingContent = {
        if (device.needsRelink && enabled) {
            OutlinedButton(onClick = { manager.requestLink(device.id) }) {
                Text(stringResource(R.string.connect_link_again))
            }
        } else {
            IconButton(onClick = onRemove, onLongClick = {}) {
                Icon(painterResource(R.drawable.delete), contentDescription = stringResource(R.string.connect_remove))
            }
        }
    },
)

/** Shown app-wide so a link request can be approved from any screen. */
@Composable
fun ConnectLinkDialog(manager: ConnectManager) {
    val context = LocalContext.current
    LaunchedEffect(manager) {
        manager.linkFailures.collect { failure ->
            val message =
                context.getString(
                    if (failure.reachable) R.string.connect_link_declined else R.string.connect_link_unreachable,
                    failure.deviceName,
                )
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val prompt by manager.linkPrompt.collectAsStateWithLifecycle()
    val current = prompt ?: return
    AlertDialog(
        onDismissRequest = manager::cancelLink,
        title = {
            Text(
                stringResource(
                    if (current.incoming) R.string.connect_link_request_title else R.string.connect_linking_title,
                    current.deviceName,
                ),
            )
        },
        text = {
            Column {
                Text(
                    text = current.code.chunked(3).joinToString(" "),
                    style = MaterialTheme.typography.displaySmall,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 4.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                )
                Text(
                    stringResource(
                        if (current.incoming) R.string.connect_link_request_message else R.string.connect_linking_message,
                        current.deviceName,
                    ),
                )
            }
        },
        confirmButton = {
            if (current.incoming) {
                TextButton(onClick = manager::confirmLink) { Text(stringResource(R.string.connect_link)) }
            }
        },
        dismissButton = {
            TextButton(onClick = manager::cancelLink) { Text(stringResource(R.string.cancel)) }
        },
    )
}
