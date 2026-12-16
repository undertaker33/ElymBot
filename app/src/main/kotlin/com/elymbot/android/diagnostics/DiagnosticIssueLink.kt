package com.elymbot.android.diagnostics

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Builds a bounded prefilled Issue URL for one canonical GitHub repository endpoint. */
internal object DiagnosticIssueLink {
    private val ownerPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?")
    private val repositoryPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9._-]{0,98}[A-Za-z0-9])?")
    private const val ISSUE_TITLE_LIMIT = 120

    fun build(issueCreationPage: String, title: String, body: String): String {
        val uri = runCatching { URI(issueCreationPage) }.getOrNull()
            ?: throw IllegalArgumentException("Invalid GitHub Issue URL")
        require(uri.scheme == "https")
        require(uri.host == "github.com" && uri.rawUserInfo == null && uri.port == -1)
        require(uri.rawQuery == null && uri.rawFragment == null)
        val segments = uri.rawPath.removePrefix("/").split('/')
        require(segments.size == 4 && segments[2] == "issues" && segments[3] == "new")
        val owner = segments[0]
        val repository = segments[1]
        require(ownerPattern.matches(owner) && owner != "." && owner != "..")
        require(repositoryPattern.matches(repository) && repository != "." && repository != "..")
        val canonicalBase = "https://github.com/$owner/$repository/issues/new"
        require(issueCreationPage == canonicalBase)

        val safeTitle = DiagnosticTextRedactor.redact(title, ISSUE_TITLE_LIMIT)
        val safeBody = DiagnosticTextRedactor.redact(body, DiagnosticReportBuilder.MAX_ISSUE_BODY_CHARACTERS)
        return "$canonicalBase?title=${encode(safeTitle)}&body=${encode(safeBody)}"
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}
