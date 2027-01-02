package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.PluginEntrypoint
import com.elymbot.core.contract.PluginHandle
import com.elymbot.core.contract.PluginHostContext

class QqOfficialPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginHandle = QqOfficialPlatformHandle(context)
}
