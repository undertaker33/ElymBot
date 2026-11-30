package com.elymbot.android.runtime.pluginpackage

import java.math.BigInteger

/** Compares numeric dotted versions and SemVer precedence without treating arbitrary labels as newer. */
internal fun isPluginVersionNewer(currentVersion: String, candidateVersion: String): Boolean {
    return comparePluginVersionPrecedence(candidateVersion, currentVersion)?.let { it > 0 } == true
}

internal fun comparePluginVersionPrecedence(leftVersion: String, rightVersion: String): Int? {
    val left = parsePluginVersion(leftVersion) ?: return null
    val right = parsePluginVersion(rightVersion) ?: return null
    return comparePluginVersions(left, right)
}

private data class ParsedPluginVersion(
    val components: List<BigInteger>,
    val prerelease: List<String>?,
)

private val semanticVersionPattern = Regex(
    """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$""",
)
private val numericVersionPattern = Regex("""^(0|[1-9]\d*)(?:\.(0|[1-9]\d*))*$""")

private fun parsePluginVersion(value: String): ParsedPluginVersion? {
    val semanticMatch = semanticVersionPattern.matchEntire(value)
    if (semanticMatch != null) {
        val prerelease = semanticMatch.groups[4]?.value?.split('.')
        if (prerelease?.any { it.matches(Regex("[0-9]+")) && it.length > 1 && it.startsWith('0') } == true) {
            return null
        }
        return ParsedPluginVersion(
            components = semanticMatch.groupValues.slice(1..3).map(::BigInteger),
            prerelease = prerelease,
        )
    }
    if (!numericVersionPattern.matches(value)) return null
    return ParsedPluginVersion(value.split('.').map(::BigInteger), prerelease = null)
}

private fun comparePluginVersions(left: ParsedPluginVersion, right: ParsedPluginVersion): Int {
    val componentCount = maxOf(left.components.size, right.components.size)
    for (index in 0 until componentCount) {
        val comparison = (left.components.getOrNull(index) ?: BigInteger.ZERO)
            .compareTo(right.components.getOrNull(index) ?: BigInteger.ZERO)
        if (comparison != 0) return comparison
    }
    return comparePrerelease(left.prerelease, right.prerelease)
}

private fun comparePrerelease(left: List<String>?, right: List<String>?): Int {
    if (left == null) return if (right == null) 0 else 1
    if (right == null) return -1
    for (index in 0 until maxOf(left.size, right.size)) {
        val leftIdentifier = left.getOrNull(index) ?: return -1
        val rightIdentifier = right.getOrNull(index) ?: return 1
        val leftNumeric = leftIdentifier.all(Char::isDigit)
        val rightNumeric = rightIdentifier.all(Char::isDigit)
        val comparison = when {
            leftNumeric && rightNumeric -> BigInteger(leftIdentifier).compareTo(BigInteger(rightIdentifier))
            leftNumeric -> -1
            rightNumeric -> 1
            else -> leftIdentifier.compareTo(rightIdentifier)
        }
        if (comparison != 0) return comparison
    }
    return 0
}
