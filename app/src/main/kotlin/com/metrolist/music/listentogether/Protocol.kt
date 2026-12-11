package com.metrolist.music.listentogether

object MessageTypes {
    const val CREATE_ROOM = "create_room"
    const val JOIN_ROOM = "join_room"
    const val LEAVE_ROOM = "leave_room"
    const val APPROVE_JOIN = "approve_join"
    const val REJECT_JOIN = "reject_join"
    const val PLAYBACK_ACTION = "playback_action"
    const val BUFFER_READY = "buffer_ready"
    const val KICK_USER = "kick_user"
    const val TRANSFER_HOST = "transfer_host"
    const val PING = "ping"
    const val CHAT = "chat"
    const val REQUEST_SYNC = "request_sync"
    const val RECONNECT = "reconnect"
    const val SUGGEST_TRACK = "suggest_track"
    const val APPROVE_SUGGESTION = "approve_suggestion"
    const val REJECT_SUGGESTION = "reject_suggestion"
    const val ROOM_CREATED = "room_created"
    const val JOIN_REQUEST = "join_request"
    const val JOIN_APPROVED = "join_approved"
    const val JOIN_REJECTED = "join_rejected"
    const val USER_JOINED = "user_joined"
    const val USER_LEFT = "user_left"
    const val SYNC_PLAYBACK = "sync_playback"
    const val BUFFER_WAIT = "buffer_wait"
    const val BUFFER_COMPLETE = "buffer_complete"
    const val ERROR = "error"
    const val PONG = "pong"
    const val HOST_CHANGED = "host_changed"
    const val KICKED = "kicked"
    const val SYNC_STATE = "sync_state"
    const val RECONNECTED = "reconnected"
    const val USER_RECONNECTED = "user_reconnected"
    const val USER_DISCONNECTED = "user_disconnected"
    const val SUGGESTION_RECEIVED = "suggestion_received"
    const val SUGGESTION_APPROVED = "suggestion_approved"
    const val SUGGESTION_REJECTED = "suggestion_rejected"
}

object PlaybackActions {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val SEEK = "seek"
    const val SKIP_NEXT = "skip_next"
    const val SKIP_PREV = "skip_prev"
    const val CHANGE_TRACK = "change_track"
    const val QUEUE_ADD = "queue_add"
    const val QUEUE_REMOVE = "queue_remove"
    const val QUEUE_CLEAR = "queue_clear"
    const val SYNC_QUEUE = "sync_queue"
    const val SET_VOLUME = "set_volume"
}

typealias TrackInfo = com.metrolist.music.listentogether.proto.TrackInfo
typealias UserInfo = com.metrolist.music.listentogether.proto.UserInfo
typealias RoomState = com.metrolist.music.listentogether.proto.RoomState
typealias CreateRoomPayload = com.metrolist.music.listentogether.proto.CreateRoomPayload
typealias JoinRoomPayload = com.metrolist.music.listentogether.proto.JoinRoomPayload
typealias ApproveJoinPayload = com.metrolist.music.listentogether.proto.ApproveJoinPayload
typealias RejectJoinPayload = com.metrolist.music.listentogether.proto.RejectJoinPayload
typealias PlaybackActionPayload = com.metrolist.music.listentogether.proto.PlaybackActionPayload
typealias PingPayload = com.metrolist.music.listentogether.proto.PingPayload
typealias BufferReadyPayload = com.metrolist.music.listentogether.proto.BufferReadyPayload
typealias KickUserPayload = com.metrolist.music.listentogether.proto.KickUserPayload
typealias TransferHostPayload = com.metrolist.music.listentogether.proto.TransferHostPayload
typealias SuggestTrackPayload = com.metrolist.music.listentogether.proto.SuggestTrackPayload
typealias ApproveSuggestionPayload = com.metrolist.music.listentogether.proto.ApproveSuggestionPayload
typealias RejectSuggestionPayload = com.metrolist.music.listentogether.proto.RejectSuggestionPayload
typealias RoomCreatedPayload = com.metrolist.music.listentogether.proto.RoomCreatedPayload
typealias JoinRequestPayload = com.metrolist.music.listentogether.proto.JoinRequestPayload
typealias JoinApprovedPayload = com.metrolist.music.listentogether.proto.JoinApprovedPayload
typealias JoinRejectedPayload = com.metrolist.music.listentogether.proto.JoinRejectedPayload
typealias UserJoinedPayload = com.metrolist.music.listentogether.proto.UserJoinedPayload
typealias UserLeftPayload = com.metrolist.music.listentogether.proto.UserLeftPayload
typealias BufferWaitPayload = com.metrolist.music.listentogether.proto.BufferWaitPayload
typealias BufferCompletePayload = com.metrolist.music.listentogether.proto.BufferCompletePayload
typealias ErrorPayload = com.metrolist.music.listentogether.proto.ErrorPayload
typealias HostChangedPayload = com.metrolist.music.listentogether.proto.HostChangedPayload
typealias KickedPayload = com.metrolist.music.listentogether.proto.KickedPayload
typealias SyncStatePayload = com.metrolist.music.listentogether.proto.SyncStatePayload
typealias PongPayload = com.metrolist.music.listentogether.proto.PongPayload
typealias ReconnectPayload = com.metrolist.music.listentogether.proto.ReconnectPayload
typealias ReconnectedPayload = com.metrolist.music.listentogether.proto.ReconnectedPayload
typealias UserReconnectedPayload = com.metrolist.music.listentogether.proto.UserReconnectedPayload
typealias UserDisconnectedPayload = com.metrolist.music.listentogether.proto.UserDisconnectedPayload
typealias SuggestionReceivedPayload = com.metrolist.music.listentogether.proto.SuggestionReceivedPayload
typealias SuggestionApprovedPayload = com.metrolist.music.listentogether.proto.SuggestionApprovedPayload
typealias SuggestionRejectedPayload = com.metrolist.music.listentogether.proto.SuggestionRejectedPayload

fun TrackInfo(
    id: String,
    title: String,
    artist: String,
    album: String? = null,
    duration: Long,
    thumbnail: String? = null,
    suggestedBy: String? = null,
): TrackInfo =
    TrackInfo(
        id = id,
        title = title,
        artist = artist,
        album = album.orEmpty(),
        duration = duration,
        thumbnail = thumbnail.orEmpty(),
        suggested_by = suggestedBy.orEmpty(),
    )

fun UserInfo(
    userId: String,
    username: String,
    isHost: Boolean,
    isConnected: Boolean = true,
): UserInfo = UserInfo(user_id = userId, username = username, is_host = isHost, is_connected = isConnected)

fun RoomState(
    roomCode: String,
    hostId: String,
    users: List<UserInfo>,
    currentTrack: TrackInfo? = null,
    isPlaying: Boolean,
    position: Long,
    lastUpdate: Long,
    volume: Float = 1f,
    queue: List<TrackInfo> = emptyList(),
    revision: Long = 0L,
): RoomState =
    RoomState(
        room_code = roomCode,
        host_id = hostId,
        users = users,
        current_track = currentTrack,
        is_playing = isPlaying,
        position = position,
        last_update = lastUpdate,
        volume = volume,
        queue = queue,
        revision = revision,
    )

fun CreateRoomPayload(username: String): CreateRoomPayload =
    com.metrolist.music.listentogether.proto.CreateRoomPayload(username = username)

fun JoinRoomPayload(
    roomCode: String,
    username: String,
): JoinRoomPayload = JoinRoomPayload(room_code = roomCode, username = username)

fun ApproveJoinPayload(userId: String): ApproveJoinPayload = ApproveJoinPayload(user_id = userId)

fun RejectJoinPayload(
    userId: String,
    reason: String? = null,
): RejectJoinPayload = RejectJoinPayload(user_id = userId, reason = reason.orEmpty())

fun PlaybackActionPayload(
    action: String,
    trackId: String? = null,
    position: Long? = null,
    trackInfo: TrackInfo? = null,
    insertNext: Boolean? = null,
    queue: List<TrackInfo>? = null,
    queueTitle: String? = null,
    volume: Float? = null,
    serverTime: Long? = null,
    revision: Long = 0L,
    capturedAtServerTime: Long? = null,
): PlaybackActionPayload =
    PlaybackActionPayload(
        action = action,
        track_id = trackId.orEmpty(),
        position = position ?: 0L,
        track_info = trackInfo,
        insert_next = insertNext ?: false,
        queue = queue.orEmpty(),
        queue_title = queueTitle.orEmpty(),
        volume = volume ?: 1f,
        server_time = serverTime ?: 0L,
        revision = revision,
        captured_at_server_time = capturedAtServerTime ?: 0L,
    )

fun PingPayload(
    clientTime: Long,
    sequence: Long,
): PingPayload = PingPayload(client_time = clientTime, sequence = sequence)

fun BufferReadyPayload(trackId: String): BufferReadyPayload = BufferReadyPayload(track_id = trackId)

fun KickUserPayload(
    userId: String,
    reason: String? = null,
): KickUserPayload = KickUserPayload(user_id = userId, reason = reason.orEmpty())

fun TransferHostPayload(newHostId: String): TransferHostPayload = TransferHostPayload(new_host_id = newHostId)

fun SuggestTrackPayload(trackInfo: TrackInfo): SuggestTrackPayload = SuggestTrackPayload(track_info = trackInfo)

fun ApproveSuggestionPayload(suggestionId: String): ApproveSuggestionPayload = ApproveSuggestionPayload(suggestion_id = suggestionId)

fun RejectSuggestionPayload(
    suggestionId: String,
    reason: String? = null,
): RejectSuggestionPayload = RejectSuggestionPayload(suggestion_id = suggestionId, reason = reason.orEmpty())

fun ReconnectPayload(sessionToken: String): ReconnectPayload = ReconnectPayload(session_token = sessionToken)

fun SyncStatePayload(
    currentTrack: TrackInfo?,
    isPlaying: Boolean,
    position: Long,
    lastUpdate: Long,
    queue: List<TrackInfo>? = null,
    volume: Float? = null,
    revision: Long = 0L,
): SyncStatePayload =
    SyncStatePayload(
        current_track = currentTrack,
        is_playing = isPlaying,
        position = position,
        last_update = lastUpdate,
        queue = queue.orEmpty(),
        volume = volume ?: 0f,
        revision = revision,
    )

val TrackInfo.suggestedBy get() = suggested_by
val UserInfo.userId get() = user_id
val UserInfo.isHost get() = is_host
val UserInfo.isConnected get() = is_connected
val RoomState.roomCode get() = room_code
val RoomState.hostId get() = host_id
val RoomState.isPlaying get() = is_playing
val RoomState.lastUpdate get() = last_update
val PlaybackActionPayload.insertNext get() = insert_next
val RoomCreatedPayload.roomCode get() = room_code
val RoomCreatedPayload.userId get() = user_id
val RoomCreatedPayload.sessionToken get() = session_token
val JoinRequestPayload.userId get() = user_id
val JoinApprovedPayload.roomCode get() = room_code
val JoinApprovedPayload.userId get() = user_id
val JoinApprovedPayload.sessionToken get() = session_token
val UserJoinedPayload.userId get() = user_id
val UserLeftPayload.userId get() = user_id
val BufferWaitPayload.trackId get() = track_id
val BufferWaitPayload.waitingFor get() = waiting_for
val BufferCompletePayload.trackId get() = track_id
val HostChangedPayload.newHostId get() = new_host_id
val HostChangedPayload.newHostName get() = new_host_name
val SyncStatePayload.isPlaying get() = is_playing
val SyncStatePayload.lastUpdate get() = last_update
val PongPayload.clientTime get() = client_time
val PongPayload.serverReceiveTime get() = server_receive_time
val PongPayload.serverSendTime get() = server_send_time
val ReconnectedPayload.roomCode get() = room_code
val ReconnectedPayload.userId get() = user_id
val ReconnectedPayload.isHost get() = is_host
val UserReconnectedPayload.userId get() = user_id
val UserDisconnectedPayload.userId get() = user_id
val SuggestionReceivedPayload.suggestionId get() = suggestion_id
val SuggestionReceivedPayload.fromUsername get() = from_username
val SuggestionReceivedPayload.trackInfo: TrackInfo get() = track_info ?: TrackInfo()
val SuggestionApprovedPayload.suggestionId get() = suggestion_id
val SuggestionApprovedPayload.trackInfo: TrackInfo get() = track_info ?: TrackInfo()
val SuggestionRejectedPayload.suggestionId get() = suggestion_id
val RoomState.currentTrackOrNull: TrackInfo? get() = current_track
val SyncStatePayload.currentTrackOrNull: TrackInfo? get() = current_track
val PlaybackActionPayload.trackIdOrNull: String? get() = track_id.takeIf(String::isNotEmpty)
val PlaybackActionPayload.positionOrNull: Long?
    get() = position.takeIf { it != 0L || action in listOf(PlaybackActions.PLAY, PlaybackActions.PAUSE, PlaybackActions.SEEK) }
val PlaybackActionPayload.trackInfoOrNull: TrackInfo? get() = track_info
val PlaybackActionPayload.queueTitleOrNull: String? get() = queue_title.takeIf(String::isNotEmpty)
val PlaybackActionPayload.volumeOrNull: Float? get() = volume.takeIf { action == PlaybackActions.SET_VOLUME }
val PlaybackActionPayload.serverTimeOrNull: Long? get() = server_time.takeIf { it > 0L }
val PlaybackActionPayload.capturedAtServerTimeOrNull: Long? get() = captured_at_server_time.takeIf { it > 0L }
val PlaybackActionPayload.insertNextOrNull: Boolean? get() = insert_next.takeIf { it }
val SuggestionRejectedPayload.reasonOrNull: String? get() = reason.takeIf(String::isNotEmpty)

fun UserInfo.copy(
    userId: String = this.userId,
    username: String = this.username,
    isHost: Boolean = this.isHost,
    isConnected: Boolean = this.isConnected,
): UserInfo = UserInfo(userId, username, isHost, isConnected)

fun RoomState.copy(
    roomCode: String = this.roomCode,
    hostId: String = this.hostId,
    users: List<UserInfo> = this.users,
    currentTrack: TrackInfo? = currentTrackOrNull,
    isPlaying: Boolean = this.isPlaying,
    position: Long = this.position,
    lastUpdate: Long = this.lastUpdate,
    volume: Float = this.volume,
    queue: List<TrackInfo> = this.queue,
    revision: Long = this.revision,
): RoomState = RoomState(roomCode, hostId, users, currentTrack, isPlaying, position, lastUpdate, volume, queue, revision)

fun SyncStatePayload.copy(
    currentTrack: TrackInfo? = currentTrackOrNull,
    isPlaying: Boolean = this.isPlaying,
    position: Long = this.position,
    lastUpdate: Long = this.lastUpdate,
    queue: List<TrackInfo>? = this.queue,
    volume: Float? = this.volume,
    revision: Long = this.revision,
): SyncStatePayload = SyncStatePayload(currentTrack, isPlaying, position, lastUpdate, queue, volume, revision)
