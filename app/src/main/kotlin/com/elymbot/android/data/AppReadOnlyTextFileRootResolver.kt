package com.elymbot.android.data

import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CancellationException
import com.elymbot.core.tool.AuthorizedReadOnlyTextRoots
import com.elymbot.core.tool.ReadOnlyTextFileRootResolver
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/**
 * App-owned resolver for the current session's actual ToolResultFileStore directory and the
 * private main workspace. The host supplies current persisted-session predicates; this resolver
 * never infers ownership from a route, platform name, or model argument.
 *
 * There is no text-attachment root in the current App data path, so [sessionTextRoot] stays null.
 * A missing result or workspace directory is treated as an empty domain and is never created here.
 */
internal class AppReadOnlyTextFileRootResolver(
    filesDirectory: File,
    private val sessionExists: suspend (String) -> Boolean,
    private val isWorkspaceAuthorized: suspend (ToolExecutionContext) -> Boolean,
) : ReadOnlyTextFileRootResolver {
    private val filesRoot = filesDirectory.absoluteFile.toPath().normalize()

    override suspend fun resolve(context: ToolExecutionContext): AuthorizedReadOnlyTextRoots {
        val empty = AuthorizedReadOnlyTextRoots(
            sessionId = context.sessionId,
            sessionTextRoot = null,
            mainWorkspaceRoot = null,
        )
        // A public view of the main session must never expose its private result files.
        if (context.publicScopeId != null || !SESSION_ID_PATTERN.matches(context.sessionId)) return empty
        if ((context.scope == ToolScope.MAIN_SESSION) != (context.sessionId == MAIN_SESSION_ID)) return empty
        val hasSession = try {
            sessionExists(context.sessionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!hasSession) return empty
        val isMain = context.scope == ToolScope.MAIN_SESSION && context.sessionId == MAIN_SESSION_ID &&
            try {
                isWorkspaceAuthorized(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        // Full conversation context does not grant a public or unbound actor access to main files.
        if (context.scope == ToolScope.MAIN_SESSION && !isMain) return empty
        val canonicalFilesRoot = existingDirectory(filesRoot, expectedParent = null) ?: return empty
        val sessionDirectory = existingChildDirectory(canonicalFilesRoot, context.sessionId, canonicalFilesRoot)
        val resultRoot = sessionDirectory?.let {
            existingChildDirectory(it, RESULTS_DIRECTORY, canonicalFilesRoot)
        }
        val workspaceRoot = if (isMain) {
            existingChildDirectory(canonicalFilesRoot, WORKSPACE_DIRECTORY, canonicalFilesRoot)
        } else {
            null
        }
        val roots = AuthorizedReadOnlyTextRoots(
            sessionId = context.sessionId,
            sessionTextRoot = null,
            mainWorkspaceRoot = workspaceRoot,
        )
        return resultRoot?.let(roots::withToolResultTextRoot) ?: roots
    }

    private fun existingDirectory(path: Path, expectedParent: Path?): Path? {
        val absolute = path.toAbsolutePath().normalize()
        if (expectedParent != null && !absolute.startsWith(expectedParent)) return null
        val attributes = try {
            Files.readAttributes(absolute, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        if (!attributes.isDirectory || attributes.isSymbolicLink) return null
        val canonical = try {
            absolute.toRealPath()
        } catch (_: Exception) {
            return null
        }
        return canonical.takeIf { expectedParent == null || it.startsWith(expectedParent) }
    }

    private fun existingChildDirectory(parent: Path, childName: String, privateRoot: Path): Path? {
        if (childName.isEmpty() || childName == "." || childName == ".." ||
            childName.any { it == '/' || it == '\\' || it.isISOControl() }
        ) return null
        val candidate = parent.resolve(childName).normalize()
        if (!candidate.startsWith(privateRoot)) return null
        val attributes = try {
            Files.readAttributes(candidate, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        if (!attributes.isDirectory || attributes.isSymbolicLink) return null
        val canonical = try {
            candidate.toRealPath()
        } catch (_: Exception) {
            return null
        }
        return canonical.takeIf { it.startsWith(privateRoot) }
    }

    private companion object {
        const val MAIN_SESSION_ID = "main"
        const val RESULTS_DIRECTORY = "tool-results"
        const val WORKSPACE_DIRECTORY = "workspace"
        val SESSION_ID_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    }
}
