package com.elymbot.android.session

import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformAccountReadAuthorizationTest {
    private val stable = ToolInstallationIdentity("telegram", "installation")
    private val owner = PlatformOwnerIdentity(stable, "bot", "owner")
    private val route = MessageRoute("telegram", "owner", "bot", "owner", stable, PlatformMessageScene.PRIVATE)

    @Test
    fun ownerRequiresTheCurrentInstallationAccountAndPrivateBinding() {
        fun matches(value: MessageRoute) = platformAccountReadSourceMatches(
            ToolPermissionSource.PLATFORM_OWNER, value, stable, "bot", owner,
        )
        assertTrue(matches(route))
        assertFalse(matches(route.copy(installationIdentity = stable.copy(instanceId = "runtime-or-old"))))
        assertFalse(matches(route.copy(installationIdentity = stable.copy(pluginId = "other"))))
        assertFalse(matches(route.copy(accountId = "other-bot")))
        assertFalse(matches(route.copy(actorId = "other-user")))
        assertFalse(matches(route.copy(scene = PlatformMessageScene.GROUP)))
        assertFalse(platformAccountReadSourceMatches(ToolPermissionSource.PLATFORM_OWNER, route, stable, "bot", null))
    }

    @Test
    fun otherSourcesStayScopedToTheCurrentInstallationAndAccount() {
        val group = route.copy(conversationId = "group", actorId = "member", scene = PlatformMessageScene.GROUP)
        fun matches(source: ToolPermissionSource, value: MessageRoute) =
            platformAccountReadSourceMatches(source, value, stable, "bot", owner)
        assertTrue(matches(ToolPermissionSource.PLATFORM_OTHER, group))
        assertFalse(matches(ToolPermissionSource.PLATFORM_OTHER, group.copy(accountId = "other-bot")))
        assertFalse(matches(ToolPermissionSource.PLATFORM_OTHER, group.copy(installationIdentity = stable.copy(instanceId = "old"))))
        assertFalse(matches(ToolPermissionSource.APP_MAIN, group))
        assertFalse(matches(ToolPermissionSource.PLATFORM_OWNER, group))
    }
}
