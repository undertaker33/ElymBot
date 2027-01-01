package com.elymbot.core.contract

/** A host-normalized route identity. Values are supplied by the trusted host adapter. */
data class MessageRoute(
    val channelId: String,
    val conversationId: String,
    val accountId: String? = null,
    val actorId: String? = null,
    val installationIdentity: ToolInstallationIdentity? = null,
    val scene: PlatformMessageScene = PlatformMessageScene.UNSPECIFIED,
    val contentId: String? = null,
    val threadId: String? = null,
)

/** The platform location of a message. Identifiers are opaque within the installation and account. */
enum class PlatformMessageScene {
    UNSPECIFIED, PRIVATE, GROUP, CHANNEL, CONTENT, COMMENT, DISCUSSION,
}

/** A stable reference to a message on a route. */
data class MessageReference(
    val route: MessageRoute,
    val messageId: String,
    val rootMessageId: String? = null,
    val parentMessageId: String? = null,
)

/**
 * Public post context observed by the platform adapter. The root is absent only
 * for a new top-level comment. Identifiers must come from the platform.
 */
data class CommunityMessageContext(
    val postAuthorId: String,
    val postBody: String,
    val rootCommentId: String? = null,
)

/** Opaque reference to media held by the host, without Android or plugin SDK types. */
data class MediaResourceReference(
    val resourceId: String,
    val mediaType: String,
    val displayName: String? = null,
    val sizeBytes: Long? = null,
    /** Host-normalized ownership boundary for an opaque resource. */
    val scope: MessageRoute? = null,
)

/** Typed, host-normalized content segments accepted at the Agent boundary. */
sealed interface AgentMessageSegment {
    data class Text(val value: String) : AgentMessageSegment

    data class Image(val resource: MediaResourceReference) : AgentMessageSegment

    data class Audio(val resource: MediaResourceReference) : AgentMessageSegment

    data class Video(val resource: MediaResourceReference) : AgentMessageSegment

    data class File(val resource: MediaResourceReference) : AgentMessageSegment

    /** A real platform mention. A display name alone never identifies the recipient. */
    data class Mention(
        val accountId: String,
        val displayName: String? = null,
        /** A platform-provided mention of all members, valid only in a group. */
        val all: Boolean = false,
    ) : AgentMessageSegment

    data class Emoji(val code: String, val displayName: String? = null) : AgentMessageSegment

    data class Link(val url: String, val title: String? = null) : AgentMessageSegment

    data class Card(
        val title: String,
        val url: String? = null,
        val description: String? = null,
        val resource: MediaResourceReference? = null,
    ) : AgentMessageSegment

    data class Location(val latitude: Double, val longitude: Double, val label: String? = null) : AgentMessageSegment

    /** Nested forwarded messages preserve their own origin and order. */
    data class Forward(val messages: List<AgentMessage>) : AgentMessageSegment

    /** Unsupported platform content remains visible without retaining its raw payload. */
    data class Unknown(val kind: String) : AgentMessageSegment
}

/**
 * Normalized inbound message metadata. The application or platform adapter creates
 * origin and target identities after validating them; model and plugin payloads do
 * not supply trusted routing or actor identity.
 */
data class AgentMessage(
    val messageId: String? = null,
    val createdAtEpochMillis: Long? = null,
    val origin: MessageRoute,
    val target: MessageRoute? = null,
    val reference: MessageReference? = null,
    val segments: List<AgentMessageSegment>,
) {
    /** Optional public context for a comment. Older adapters can omit it. */
    var communityContext: CommunityMessageContext? = null
        private set

    fun withCommunityContext(context: CommunityMessageContext?): AgentMessage =
        copy().also { it.communityContext = context }
}
