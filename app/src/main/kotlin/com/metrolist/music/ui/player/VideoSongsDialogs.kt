/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.player

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Column
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.R
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.SplitOffer
import com.metrolist.music.playback.VideoSongs
import com.metrolist.music.ui.component.DefaultDialog

/** The question whether the playing video is split, asked only while [asks], and the editor of a video's songs. */
@Composable
fun VideoSongsDialogs(
    videoSongs: VideoSongs,
    asks: Boolean,
) {
    val offer by videoSongs.offer.collectAsStateWithLifecycle()
    val editing by videoSongs.editing.collectAsStateWithLifecycle()
    val video = editing
    if (video != null) {
        VideoSongsEditor(videoSongs, video, onDismiss = { videoSongs.editing.value = null })
    } else if (asks) {
        offer?.let { SplitOfferDialog(it) { split, remember -> videoSongs.answer(it, split, remember) } }
    }
}

@Composable
private fun SplitOfferDialog(
    offer: SplitOffer,
    onAnswer: (split: Boolean, remember: Boolean) -> Unit,
) {
    var remember by rememberSaveable(offer) { mutableStateOf(false) }
    DefaultDialog(
        onDismiss = { onAnswer(false, false) },
        title = { Text(stringResource(R.string.split_offer_title)) },
        buttons = {
            TextButton(onClick = { onAnswer(false, remember) }) { Text(stringResource(R.string.split_offer_keep)) }
            TextButton(onClick = { onAnswer(true, remember) }) { Text(stringResource(R.string.video_split)) }
        },
    ) {
        Text(
            text = stringResource(R.string.split_offer_message, offer.title, offer.songs.toString()),
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .toggleable(value = remember, role = Role.Checkbox, onValueChange = { remember = it }),
        ) {
            Checkbox(checked = remember, onCheckedChange = null)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(stringResource(R.string.split_offer_remember), style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = stringResource(R.string.split_offer_remember_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The songs of [video] as text, a timed line each: written where none were found, or put right. */
@Composable
private fun VideoSongsEditor(
    videoSongs: VideoSongs,
    video: MediaMetadata,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(video.id) { mutableStateOf(videoSongs.songsText(video)) }
    var isInvalid by remember { mutableStateOf(false) }
    DefaultDialog(
        onDismiss = onDismiss,
        title = { Text(stringResource(R.string.video_edit_songs)) },
        buttons = {
            TextButton(
                onClick = {
                    videoSongs.detect(video.id)
                    onDismiss()
                },
            ) { Text(stringResource(R.string.video_detect_songs)) }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { if (videoSongs.write(video, text)) onDismiss() else isInvalid = true },
            ) { Text(stringResource(R.string.save)) }
        },
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                isInvalid = false
            },
            isError = isInvalid,
            supportingText = { Text(stringResource(if (isInvalid) R.string.video_songs_invalid else R.string.video_songs_hint)) },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 360.dp),
        )
    }
}
