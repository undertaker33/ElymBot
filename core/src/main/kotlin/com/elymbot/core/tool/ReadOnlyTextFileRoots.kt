package com.elymbot.core.tool

import com.elymbot.core.contract.ToolExecutionContext
import java.nio.file.Path

/**
 * Roots admitted by the host for one actual execution session.
 *
 * The host must derive these paths from its current session and attachment/result records. It must
 * not derive them from a model argument, platform name, or untrusted message field. Core checks the
 * session binding again and only exposes [mainWorkspaceRoot] for a host-attested main session.
 *
 * The host must keep each root and every replaceable parent directory under private control, free of
 * symbolic links and junctions, and prevent untrusted concurrent rename or replacement. Where the
 * provider supports [java.nio.file.SecureDirectoryStream], Core opens each path component relative
 * to the pinned directory with no-follow semantics. Otherwise Core revalidates the path before open;
 * that fallback relies on the host-provided private, stable root. App wiring must not authorize a
 * user-writable shared or external directory as a root.
 */
data class AuthorizedReadOnlyTextRoots(
    val sessionId: String,
    val sessionTextRoot: Path?,
    val mainWorkspaceRoot: Path? = null,
)

/**
 * Resolves current host-authorized roots for each invocation; implementations should not cache grants.
 * Returned roots must satisfy [AuthorizedReadOnlyTextRoots]'s private stable-directory requirements;
 * in particular, callers must not pass a concurrently user-writable shared or external directory.
 */
fun interface ReadOnlyTextFileRootResolver {
    suspend fun resolve(context: ToolExecutionContext): AuthorizedReadOnlyTextRoots
}
