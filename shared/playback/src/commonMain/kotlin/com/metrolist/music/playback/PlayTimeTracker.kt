package com.metrolist.music.playback

/**
 * Adds up how long each track was really playing, pauses and loading left out. A listen starts with
 * the first [update] for a track and ends when another track follows or with [finish].
 *
 * [onThresholdReached] is called once per listen, when its play time reaches [thresholdMs];
 * [onFinished] when a listen with any play time ends. Not thread-safe; the times are any clock's
 * milliseconds that never run backwards.
 */
class PlayTimeTracker(
    private val thresholdMs: () -> Long,
    private val onThresholdReached: (mediaId: String) -> Unit,
    private val onFinished: (mediaId: String, playedMs: Long) -> Unit,
) {
    private var mediaId: String? = null
    private var playedMs = 0L
    private var playingSinceMs: Long? = null
    private var thresholdReported = false

    /** Call when the track or its playing state may have changed, and now and then while it plays so that the threshold is noticed. */
    fun update(mediaId: String?, isPlaying: Boolean, nowMs: Long) {
        if (mediaId != this.mediaId) {
            finish(nowMs)
            this.mediaId = mediaId
        }
        settle(nowMs)
        if (mediaId == null) return
        if (isPlaying) playingSinceMs = nowMs
        reportThreshold()
    }

    /** Ends the current listen. The next [update] starts a new one, also for the same track (a repeat). */
    fun finish(nowMs: Long) {
        settle(nowMs)
        reportThreshold()
        val id = mediaId
        val played = playedMs
        mediaId = null
        playedMs = 0
        thresholdReported = false
        if (id != null && played > 0) onFinished(id, played)
    }

    private fun reportThreshold() {
        val id = mediaId ?: return
        if (thresholdReported || playedMs <= 0 || playedMs < thresholdMs()) return
        thresholdReported = true
        onThresholdReached(id)
    }

    private fun settle(nowMs: Long) {
        playingSinceMs?.let { playedMs += (nowMs - it).coerceAtLeast(0) }
        playingSinceMs = null
    }
}
