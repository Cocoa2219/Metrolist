package com.metrolist.innertube.models.response

import kotlinx.serialization.Serializable

@Serializable
data class CommentsResponse(
    val frameworkUpdates: FrameworkUpdates?,
    val onResponseReceivedEndpoints: List<ReceivedEndpoint>? = null,
) {
    @Serializable
    data class FrameworkUpdates(
        val entityBatchUpdate: EntityBatchUpdate?,
    ) {
        @Serializable
        data class EntityBatchUpdate(
            val mutations: List<Mutation>?,
        ) {
            @Serializable
            data class Mutation(
                val payload: Payload?,
            ) {
                @Serializable
                data class Payload(
                    val commentEntityPayload: Comment?,
                )
            }
        }
    }

    @Serializable
    data class Comment(
        val properties: Properties?,
        val author: Author?,
        val toolbar: Toolbar?,
    ) {
        @Serializable
        data class Properties(
            val content: Content?,
            val publishedTime: String?,
            val commentId: String? = null,
        ) {
            @Serializable
            data class Content(
                val content: String?,
            )
        }

        @Serializable
        data class Author(
            val displayName: String?,
            val avatarThumbnailUrl: String?,
        )

        @Serializable
        data class Toolbar(
            val likeCountNotliked: String?,
            val replyCount: String? = null,
        )
    }

    /** The order of the page: the comment entities above come unordered. */
    @Serializable
    data class ReceivedEndpoint(
        val reloadContinuationItemsCommand: Items? = null,
        val appendContinuationItemsAction: Items? = null,
    ) {
        @Serializable
        data class Items(
            val continuationItems: List<Item>? = null,
        )
    }

    /** A comment with its replies, a reply, or the link to the next page. */
    @Serializable
    data class Item(
        val commentThreadRenderer: Thread? = null,
        val commentViewModel: CommentViewModel? = null,
        val continuationItemRenderer: Continuation? = null,
    )

    @Serializable
    data class Thread(
        val commentViewModel: Wrapper? = null,
        val replies: Replies? = null,
    ) {
        @Serializable
        data class Wrapper(
            val commentViewModel: CommentViewModel? = null,
        )

        @Serializable
        data class Replies(
            val commentRepliesRenderer: Renderer? = null,
        ) {
            @Serializable
            data class Renderer(
                val contents: List<Item>? = null,
            )
        }
    }

    @Serializable
    data class CommentViewModel(
        val commentId: String? = null,
    )

    /** Comment pages continue when shown; reply pages behind a "Show more replies" button. */
    @Serializable
    data class Continuation(
        val continuationEndpoint: Command? = null,
        val button: Button? = null,
    ) {
        val token: String? get() = continuationEndpoint?.continuationCommand?.token ?: button?.buttonRenderer?.command?.continuationCommand?.token

        @Serializable
        data class Command(
            val continuationCommand: Token? = null,
        )

        @Serializable
        data class Token(
            val token: String? = null,
        )

        @Serializable
        data class Button(
            val buttonRenderer: ButtonRenderer? = null,
        )

        @Serializable
        data class ButtonRenderer(
            val command: Command? = null,
        )
    }
}

/** One page of comments in YouTube's order (most popular first), or of one comment's replies. */
data class CommentsPage(
    val comments: List<CommentsResponse.Comment>,
    /** The token of each comment's replies, by comment id; a comment without replies has none. */
    val repliesTokens: Map<String, String>,
    /** Null on the last page. */
    val continuation: String?,
)

fun CommentsResponse.toPage(): CommentsPage {
    val entities = frameworkUpdates?.entityBatchUpdate?.mutations.orEmpty().mapNotNull { it.payload?.commentEntityPayload }
    val byId = entities.associateBy { it.properties?.commentId }
    val items =
        onResponseReceivedEndpoints.orEmpty().flatMap {
            (it.reloadContinuationItemsCommand ?: it.appendContinuationItemsAction)?.continuationItems.orEmpty()
        }
    val repliesTokens = mutableMapOf<String, String>()
    val ordered =
        items.mapNotNull { item ->
            val thread = item.commentThreadRenderer
            val id = thread?.commentViewModel?.commentViewModel?.commentId ?: item.commentViewModel?.commentId ?: return@mapNotNull null
            thread?.replies?.commentRepliesRenderer?.contents
                ?.firstNotNullOfOrNull { it.continuationItemRenderer?.token }
                ?.let { repliesTokens[id] = it }
            byId[id]
        }
    return CommentsPage(
        comments = ordered.ifEmpty { entities },
        repliesTokens = repliesTokens,
        continuation = items.firstNotNullOfOrNull { it.continuationItemRenderer?.token },
    )
}
