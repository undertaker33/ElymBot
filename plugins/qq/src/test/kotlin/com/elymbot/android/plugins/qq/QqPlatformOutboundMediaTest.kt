package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformDeliveryFailure
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.outboundRejection
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.ToolInstallationIdentity
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class QqPlatformOutboundMediaTest {
    @Test
    fun unsupportedMediaReturnsControlledFailureForEveryMediaKind() = runBlocking {
        val directory = Files.createTempDirectory("qq-unsupported-outbound").toFile()
        val handle = QqPlatformPluginHandleImpl(
            context = PluginHostContext(
                installationIdentity = ToolInstallationIdentity("qq", "synthetic-instance"),
                dataDirectory = directory,
            ),
            runtimeAssetPreparationOverride = {},
            oneBotServerStartOverride = {},
        )
        val target = MessageRoute(
            channelId = "qq",
            conversationId = "private:2000",
            accountId = "1000",
            actorId = "2000",
            scene = PlatformMessageScene.PRIVATE,
        )
        val mediaSegments = listOf(
            AgentMessageSegment.Image(MediaResourceReference("image", "image/png")),
            AgentMessageSegment.Audio(MediaResourceReference("audio", "audio/ogg")),
            AgentMessageSegment.Video(MediaResourceReference("video", "video/mp4")),
            AgentMessageSegment.File(MediaResourceReference("file", "application/octet-stream")),
        )

        try {
            assertEquals(
                PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = false),
                handle.send(PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("hello")))),
            )
            mediaSegments.forEach { mediaSegment ->
                assertEquals(
                    PlatformDeliveryFailure.UNSUPPORTED_SEGMENT,
                    handle.capabilities.outboundRejection(
                        PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text("hello"), mediaSegment)),
                    ),
                )
                assertEquals(
                    PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, retryable = false),
                    handle.send(PlatformOutboundMessage(target, listOf(mediaSegment))),
                )
            }
        } finally {
            handle.close()
            directory.deleteRecursively()
        }
    }
}
