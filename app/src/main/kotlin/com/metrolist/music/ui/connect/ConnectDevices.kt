/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.connect

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.metrolist.music.LocalConnectPlayback
import com.metrolist.music.LocalPlayerConnection
import com.metrolist.music.R
import com.metrolist.music.connect.ConnectPlayback
import com.metrolist.music.connect.proto.DeviceState
import com.metrolist.music.connect.proto.Track
import com.metrolist.music.constants.ConnectEnabledKey
import com.metrolist.music.extensions.metadata
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.makeTimeString
import com.metrolist.music.utils.rememberPreference
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Opens the Devices sheet. Shown only while Connect is enabled; names the device while playing on another one. */
@Composable
fun ConnectDevicesButton(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val playback = LocalConnectPlayback.current ?: return
    val (enabled) = rememberPreference(ConnectEnabledKey, false)
    if (!enabled) return
    val states by playback.remoteStates.collectAsStateWithLifecycle()
    val group by playback.group.collectAsStateWithLifecycle()
    val targetName = connectTargetName()
    var showSheet by remember { mutableStateOf(false) }
    if (targetName != null) {
        TextButton(onClick = { showSheet = true }, modifier = modifier) {
            PlayingOn(targetName, MaterialTheme.colorScheme.primary, MaterialTheme.typography.labelLarge)
        }
    } else {
        IconButton(onClick = { showSheet = true }, modifier = modifier) {
            Icon(
                painter = painterResource(R.drawable.devices),
                contentDescription = stringResource(R.string.connect_devices),
                tint = if (group != null || states.isNotEmpty()) MaterialTheme.colorScheme.primary else tint,
            )
        }
    }
    if (showSheet) ConnectDevicesSheet(playback, onDismiss = { showSheet = false })
}

/** The name of the device this device plays on, or null while it plays here. */
@Composable
fun connectTargetName(): String? {
    val playback = LocalConnectPlayback.current ?: return null
    val target by playback.target.collectAsStateWithLifecycle()
    val devices by playback.manager.devices.collectAsStateWithLifecycle()
    val id = target ?: return null
    return devices.firstOrNull { it.id == id }?.name ?: id
}

/** "Playing on [name]", as the mini player shows it in place of the artist. */
@Composable
fun PlayingOn(
    name: String,
    color: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.devices), contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.connect_playing_on, name), color = color, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Stands in for the mini player while nothing plays here and other devices are online, so playback
 * on them can be picked up without first playing something on this device.
 */
@Composable
fun ConnectDevicesBar(modifier: Modifier = Modifier) {
    val playback = LocalConnectPlayback.current ?: return
    val states by playback.remoteStates.collectAsStateWithLifecycle()
    val playing = states.values.count { it.playing }
    var showSheet by remember { mutableStateOf(false) }
    Surface(
        onClick = { showSheet = true },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.devices), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(
                if (playing > 0) {
                    pluralStringResource(R.plurals.connect_devices_playing, playing, playing)
                } else {
                    pluralStringResource(R.plurals.connect_devices_online, states.size, states.size)
                },
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Icon(painterResource(R.drawable.expand_less), contentDescription = null)
        }
    }
    if (showSheet) ConnectDevicesSheet(playback, onDismiss = { showSheet = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectDevicesSheet(
    playback: ConnectPlayback,
    onDismiss: () -> Unit,
) {
    val states by playback.remoteStates.collectAsStateWithLifecycle()
    val devices by playback.manager.devices.collectAsStateWithLifecycle()
    val ownGroup by playback.group.collectAsStateWithLifecycle()
    val target by playback.target.collectAsStateWithLifecycle()
    var remoteFor by remember { mutableStateOf<String?>(null) }
    val own = playback.ownId
    val thisDevice = stringResource(R.string.connect_this_device)
    val names = devices.associate { it.id to it.name } + (own to thisDevice)

    // Every group any device reports, keyed by id. Our own view of our group wins.
    val groups = LinkedHashMap<String, List<String>>()
    ownGroup?.let { groups[it.id] = it.memberIds }
    states.values.filter { it.group_id.isNotEmpty() }.forEach { groups.putIfAbsent(it.group_id, it.group_members) }
    val grouped = groups.values.flatten().toSet()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.connect_devices), style = MaterialTheme.typography.titleLarge)

            groups.forEach { (id, members) ->
                val leader = ownGroup?.takeIf { it.id == id }?.leaderId
                    ?: states.values.firstOrNull { it.group_id == id }?.group_leader
                    ?: members.first()
                GroupCard(playback, members, leader, states, names)
            }
            if (own !in grouped) LocalDeviceCard(playback, selected = target == null)
            states.keys.filter { it !in grouped }.forEach { id ->
                RemoteDeviceCard(playback, id, names[id] ?: id, states.getValue(id), selected = target == id, onOpenRemote = { remoteFor = id })
            }
            if (states.isEmpty()) {
                Text(
                    stringResource(R.string.connect_no_devices_online),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    remoteFor?.let { id -> ConnectRemotePlayer(playback, id, names[id] ?: id, onDismiss = { remoteFor = null }) }
}

@Composable
private fun DeviceCard(
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors =
        CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    val shape = RoundedCornerShape(20.dp)
    val body: @Composable ColumnScope.() -> Unit = {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
    if (onClick == null) {
        Card(colors = colors, shape = shape, modifier = Modifier.fillMaxWidth(), content = body)
    } else {
        Card(onClick = onClick, colors = colors, shape = shape, modifier = Modifier.fillMaxWidth(), content = body)
    }
}

/** What this device's own player holds; while it plays on another device the player UI shows that one instead. */
@Composable
private fun localNowPlaying(playback: ConnectPlayback): Pair<MediaMetadata?, Boolean> {
    val playerConnection = LocalPlayerConnection.current ?: return null to false
    val target by playback.target.collectAsStateWithLifecycle()
    val metadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()
    val playing by playerConnection.isPlaying.collectAsStateWithLifecycle()
    if (target == null) return metadata to playing
    val local = playerConnection.service.player
    return local.currentMediaItem?.metadata to local.playWhenReady
}

@Composable
private fun NowPlayingRow(
    title: String?,
    artist: String?,
    thumbnail: String?,
    playing: Boolean,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title ?: stringResource(R.string.connect_nothing_playing),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!artist.isNullOrEmpty()) {
                Text(
                    artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (title != null) {
            IconButton(onClick = onPlayPause) {
                Icon(painterResource(if (playing) R.drawable.pause else R.drawable.play), contentDescription = null)
            }
            IconButton(onClick = onNext) { Icon(painterResource(R.drawable.skip_next), contentDescription = null) }
        }
        trailing()
    }
}

@Composable
private fun DeviceName(name: String) =
    Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)

@Composable
private fun LocalDeviceCard(
    playback: ConnectPlayback,
    selected: Boolean,
) {
    val (metadata, playing) = localNowPlaying(playback)
    DeviceCard(selected, onClick = { playback.select(playback.ownId) }) {
        DeviceName(stringResource(R.string.connect_this_device))
        NowPlayingRow(
            title = metadata?.title,
            artist = metadata?.artists?.joinToString { it.name },
            thumbnail = metadata?.thumbnailUrl,
            playing = playing,
            onPlayPause = { if (playing) playback.pause(playback.ownId) else playback.play(playback.ownId) },
            onNext = { playback.next(playback.ownId) },
        )
    }
}

@Composable
private fun RemoteDeviceCard(
    playback: ConnectPlayback,
    id: String,
    name: String,
    state: DeviceState,
    selected: Boolean,
    onOpenRemote: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    DeviceCard(selected, onClick = { playback.select(id) }) {
        DeviceName(name)
        NowPlayingRow(
            title = state.track?.title,
            artist = state.track?.artist,
            thumbnail = state.track?.thumbnail,
            playing = state.playing,
            onPlayPause = { if (state.playing) playback.pause(id) else playback.play(id) },
            onNext = { playback.next(id) },
        ) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(painterResource(R.drawable.more_vert), contentDescription = null) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val items =
                        listOfNotNull(
                            stringResource(R.string.connect_open_remote) to onOpenRemote,
                            (stringResource(R.string.connect_play_here) to { playback.moveHere(id) }).takeIf { state.track != null },
                            stringResource(R.string.connect_move_to, name) to { playback.moveTo(id) },
                            stringResource(R.string.connect_copy_to, name) to { playback.copyTo(id) },
                            stringResource(R.string.connect_sync_with) to { playback.syncWith(playback.ownId, id) },
                        )
                    items.forEach { (text, action) ->
                        DropdownMenuItem(text = { Text(text) }, onClick = {
                            menu = false
                            action()
                        })
                    }
                }
            }
        }
        VolumeSlider(state.volume) { playback.setVolume(id, it) }
    }
}

@Composable
private fun GroupCard(
    playback: ConnectPlayback,
    members: List<String>,
    leader: String,
    states: Map<String, DeviceState>,
    names: Map<String, String>,
) {
    val own = playback.ownId
    val (localMetadata, localPlaying) = localNowPlaying(playback)
    val leaderState = states[leader]
    val playing = if (leader == own) localPlaying else leaderState?.playing == true
    DeviceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.group), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            DeviceName(stringResource(R.string.connect_group))
        }
        if (leader == own) {
            NowPlayingRow(
                title = localMetadata?.title,
                artist = localMetadata?.artists?.joinToString { it.name },
                thumbnail = localMetadata?.thumbnailUrl,
                playing = playing,
                onPlayPause = { if (playing) playback.pause(own) else playback.play(own) },
                onNext = { playback.next(own) },
            )
        } else {
            NowPlayingRow(
                title = leaderState?.track?.title,
                artist = leaderState?.track?.artist,
                thumbnail = leaderState?.track?.thumbnail,
                playing = playing,
                onPlayPause = { if (playing) playback.pause(leader) else playback.play(leader) },
                onNext = { playback.next(leader) },
            )
        }
        members.forEach { member ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(names[member] ?: member, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { playback.leaveGroup(member) }) {
                    Text(stringResource(if (member == own) R.string.connect_leave_group else R.string.connect_remove_from_group))
                }
            }
            SyncOffsetSlider(states[member]?.sync_offset_ms ?: 0, ownDevice = member == own) {
                playback.setSyncOffset(member, it)
            }
        }
    }
}

@Composable
private fun SyncOffsetSlider(
    remoteOffset: Int,
    ownDevice: Boolean,
    onChange: (Int) -> Unit,
) {
    val (ownOffset) = rememberPreference(com.metrolist.music.constants.ConnectSyncOffsetKey, 0)
    val current = if (ownDevice) ownOffset else remoteOffset
    var value by remember(current) { mutableFloatStateOf(current.toFloat()) }
    Text(
        stringResource(R.string.connect_sync_offset, value.roundToInt()),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Slider(
        value = value,
        onValueChange = { value = it },
        onValueChangeFinished = { onChange(value.roundToInt()) },
        valueRange = -ConnectPlayback.MAX_OFFSET_MS.toFloat()..ConnectPlayback.MAX_OFFSET_MS.toFloat(),
        steps = ConnectPlayback.MAX_OFFSET_MS * 2 / 10 - 1,
    )
}

@Composable
private fun VolumeSlider(
    volume: Float,
    onChange: (Float) -> Unit,
) {
    var value by remember(volume) { mutableFloatStateOf(volume) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.volume_up), contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onChange(value) })
    }
}

/** Full-screen player for another device. Works on whatever that device is playing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectRemotePlayer(
    playback: ConnectPlayback,
    deviceId: String,
    name: String,
    onDismiss: () -> Unit,
) {
    val states by playback.remoteStates.collectAsStateWithLifecycle()
    val state = states[deviceId]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding()) {
                TopAppBar(
                    title = { Text(stringResource(R.string.connect_controlling, name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(painterResource(R.drawable.arrow_back), contentDescription = null) }
                    },
                )
                if (state == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.connect_device_offline))
                    }
                } else {
                    RemotePlayerContent(playback, deviceId, state)
                }
            }
        }
    }
}

@Composable
private fun RemotePlayerContent(
    playback: ConnectPlayback,
    deviceId: String,
    state: DeviceState,
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.playing) {
        while (state.playing) {
            delay(500)
            now = System.currentTimeMillis()
        }
    }
    val track = state.track
    val duration = (track?.duration_ms ?: 0L).coerceAtLeast(1L)
    val position = remember(state, now) { ConnectPlayback.interpolatedPosition(state) }
    var dragging by remember { mutableStateOf<Float?>(null) }

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AsyncImage(
            model = track?.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.height(24.dp))
        Text(
            track?.title ?: stringResource(R.string.connect_nothing_playing),
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (track != null) {
            Text(track.artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(16.dp))
        Slider(
            value = dragging ?: (position.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { playback.seek(deviceId, (it * duration).toLong()) }
                dragging = null
            },
            enabled = track != null,
        )
        Row(Modifier.fillMaxWidth()) {
            Text(makeTimeString(dragging?.let { (it * duration).toLong() } ?: position), style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.weight(1f))
            Text(makeTimeString(track?.duration_ms ?: 0L), style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconButton(onClick = { playback.previous(deviceId) }) {
                Icon(painterResource(R.drawable.skip_previous), contentDescription = null)
            }
            FilledIconButton(
                onClick = { if (state.playing) playback.pause(deviceId) else playback.play(deviceId) },
                modifier = Modifier.size(72.dp),
            ) {
                Icon(painterResource(if (state.playing) R.drawable.pause else R.drawable.play), contentDescription = null, modifier = Modifier.size(36.dp))
            }
            IconButton(onClick = { playback.next(deviceId) }) {
                Icon(painterResource(R.drawable.skip_next), contentDescription = null)
            }
        }
        Spacer(Modifier.height(8.dp))
        VolumeSlider(state.volume) { playback.setVolume(deviceId, it) }

        if (state.group_id.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.connect_sync_offset_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SyncOffsetSlider(state.sync_offset_ms, ownDevice = false) { playback.setSyncOffset(deviceId, it) }
        }

        val upNext = state.queue.drop(1)
        if (upNext.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.connect_up_next),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth(),
            )
            upNext.forEach { track -> QueueRow(track) { playback.skipTo(deviceId, track) } }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun QueueRow(
    track: Track,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = track.thumbnail,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                track.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
