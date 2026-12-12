package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.response.CommentsPage
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.SampleMode

// A song's YouTube comments, read only, through the same watch-page continuation Android's Comments sheet uses.

data class SongComment(
    val id: String,
    val author: String,
    val avatarUrl: String?,
    val text: String,
    val published: String?,
    /** As YouTube writes it ("76K"); null without likes. */
    val likes: String?,
    val replyCount: String?,
    /** Loads the replies with [moreComments]; null without replies. */
    val repliesToken: String?,
)

data class CommentPage(val comments: List<SongComment>, val continuation: String?)

/** Sample tracks and uploaded songs have no public video page to hold comments. */
fun hasComments(track: PlayerTrack): Boolean = !SampleMode.isEnabled && track.metadata?.uploadEntityId == null

@Throws(Throwable::class)
suspend fun comments(videoId: String): CommentPage = YouTube.commentsPage(videoId).getOrThrow().toCommentPage()

/** The next page of comments, or a comment's replies, behind [token]. */
@Throws(Throwable::class)
suspend fun moreComments(token: String): CommentPage = YouTube.commentsContinuation(token).getOrThrow().toCommentPage()

private fun CommentsPage.toCommentPage() =
    CommentPage(
        comments.mapNotNull { comment ->
            val id = comment.properties?.commentId ?: return@mapNotNull null
            SongComment(
                id = id,
                author = comment.author?.displayName.orEmpty(),
                avatarUrl = comment.author?.avatarThumbnailUrl,
                text = comment.properties?.content?.content.orEmpty(),
                published = comment.properties?.publishedTime,
                likes = comment.toolbar?.likeCountNotliked?.takeIf { it.isNotBlank() },
                replyCount = comment.toolbar?.replyCount?.takeIf { it.isNotBlank() && it != "0" },
                repliesToken = repliesTokens[id],
            )
        },
        continuation,
    )
