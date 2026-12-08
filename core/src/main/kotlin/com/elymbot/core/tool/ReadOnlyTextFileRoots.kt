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
) {
    /**
     * Explicitly host-attested ToolResultFileStore directory for this session. This is deliberately
     * outside the primary constructor so existing JVM constructors and data-class copy calls retain
     * their ABI; a plain copy drops this additional authority.
     */
    var toolResultTextRoot: AuthorizedToolResultTextRoot? = null
        private set

    /**
     * Attaches the real result-store root after the host has checked session ownership and store
     * location. Core maps only `<ref>/content.bin` beneath this root to `tool-results/<ref>.txt`.
     */
    fun withToolResultTextRoot(root: Path): AuthorizedReadOnlyTextRoots = copy().also {
        it.toolResultTextRoot = AuthorizedToolResultTextRoot(root)
    }
}

/** Host-only marker separating the real ToolResultFileStore root from ordinary text directories. */
class AuthorizedToolResultTextRoot internal constructor(
    val directory: Path,
)

/**
 * Resolves current host-authorized roots for each invocation; implementations should not cache grants.
 * Returned roots must satisfy [AuthorizedReadOnlyTextRoots]'s private stable-directory requirements;
 * in particular, callers must not pass a concurrently user-writable shared or external directory.
 */
fun interface ReadOnlyTextFileRootResolver {
    suspend fun resolve(context: ToolExecutionContext): AuthorizedReadOnlyTextRoots
}
