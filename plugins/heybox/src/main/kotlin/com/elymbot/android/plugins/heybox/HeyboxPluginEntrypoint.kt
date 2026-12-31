package com.elymbot.android.plugins.heybox

import com.elymbot.core.contract.PluginEntrypoint
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginHostContext

class HeyboxPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = HeyboxPlatformHandle(context.installationIdentity)
}
