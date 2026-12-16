package com.elymbot.android.data

import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.tool.GlobToolSource
import com.elymbot.core.tool.GrepToolSource
import com.elymbot.core.tool.ReadFileToolSource
import com.elymbot.core.tool.ReadOnlyTextFileRootResolver

/** Creates the host-owned registrations for the App-authorized read-only text tools. */
internal fun readOnlyTextFileToolRegistrations(
    rootResolver: ReadOnlyTextFileRootResolver,
): List<ToolRegistration> = listOf(
    ToolRegistration(ReadFileToolSource(rootResolver)),
    ToolRegistration(GlobToolSource(rootResolver)),
    ToolRegistration(GrepToolSource(rootResolver)),
)
