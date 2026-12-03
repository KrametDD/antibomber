package com.defense.antibomber.updater

import kotlin.math.sign

object VersionComparator {
    private const val ZERO = "0"

    @JvmStatic
    fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw.trim()
        val plusIndex = cleaned.indexOf('+')
        if (plusIndex >= 0) {
            cleaned = cleaned.substring(0, plusIndex).trim()
        }
        if (cleaned.startsWith('v', ignoreCase = true)) {
            val withoutPrefix = cleaned.substring(1).trimStart()
            if (withoutPrefix.isEmpty() || withoutPrefix.first().isDigit()) {
                cleaned = withoutPrefix
            }
        }
        return cleaned.trim()
    }

    @JvmStatic
    fun compare(leftRaw: String?, rightRaw: String?): Int {
        val left = parse(leftRaw)
        val right = parse(rightRaw)

        val validityComparison = compareValidity(left, right)
        if (validityComparison != null) {
            return validityComparison
        }

        val coreComparison = compareCoreSegments(left.coreSegments, right.coreSegments)
        if (coreComparison != 0) {
            return coreComparison
        }

        return comparePreRelease(left.preReleaseIds, right.preReleaseIds)
    }

    @JvmStatic
    fun isNewer(candidate: String?, current: String?): Boolean {
        return compare(candidate, current) > 0
    }

    private fun parse(raw: String?): ParsedVersion {
        val normalized = normalize(raw)
        if (normalized.isEmpty()) {
            return ParsedVersion(
                normalized = "",
                coreSegments = emptyList(),
                preReleaseIds = emptyList(),
                isValid = false,
            )
        }

        val dashIndex = normalized.indexOf('-')
        val corePart = if (dashIndex >= 0) normalized.substring(0, dashIndex) else normalized
        val preReleasePart = if (dashIndex >= 0) normalized.substring(dashIndex + 1) else ""

        val coreSegments = corePart.split('.')
        val isCoreValid = coreSegments.isNotEmpty() && coreSegments.all(::isAsciiDigits)
        if (!isCoreValid) {
            return ParsedVersion(
                normalized = normalized,
                coreSegments = emptyList(),
                preReleaseIds = emptyList(),
                isValid = false,
            )
        }

        val preReleaseIds = if (preReleasePart.isEmpty()) {
            emptyList()
        } else {
            preReleasePart.split('.')
        }

        return ParsedVersion(
            normalized = normalized,
            coreSegments = coreSegments,
            preReleaseIds = preReleaseIds,
            isValid = true,
        )
    }

    private fun compareValidity(left: ParsedVersion, right: ParsedVersion): Int? {
        return when {
            left.isValid && right.isValid -> null
            left.isValid && !right.isValid -> 1
            !left.isValid && right.isValid -> -1
            else -> left.normalized.compareTo(right.normalized).sign
        }
    }

    private fun compareCoreSegments(left: List<String>, right: List<String>): Int {
        val maxLen = maxOf(left.size, right.size)
        for (index in 0 until maxLen) {
            val leftSeg = left.getOrElse(index) { ZERO }
            val rightSeg = right.getOrElse(index) { ZERO }
            val cmp = compareNumericStrings(leftSeg, rightSeg)
            if (cmp != 0) return cmp
        }
        return 0
    }

    private fun comparePreRelease(left: List<String>, right: List<String>): Int {
        if (left.isEmpty() && right.isEmpty()) return 0
        if (left.isEmpty()) return 1
        if (right.isEmpty()) return -1

        val minLen = minOf(left.size, right.size)
        for (index in 0 until minLen) {
            val cmp = comparePreReleaseIdentifier(left[index], right[index])
            if (cmp != 0) return cmp
        }
        return left.size.compareTo(right.size).sign
    }

    private fun comparePreReleaseIdentifier(left: String, right: String): Int {
        if (left == right) return 0
        val leftNumeric = isAsciiDigits(left)
        val rightNumeric = isAsciiDigits(right)
        return when {
            leftNumeric && rightNumeric -> compareNumericStrings(left, right)
            leftNumeric -> -1
            rightNumeric -> 1
            else -> left.compareTo(right).sign
        }
    }

    private fun compareNumericStrings(left: String, right: String): Int {
        val leftTrimmed = left.trimStart('0').ifEmpty { ZERO }
        val rightTrimmed = right.trimStart('0').ifEmpty { ZERO }
        val lenCmp = leftTrimmed.length.compareTo(rightTrimmed.length)
        val rawCmp = if (lenCmp != 0) lenCmp else leftTrimmed.compareTo(rightTrimmed)
        return rawCmp.sign
    }

    private fun isAsciiDigits(value: String): Boolean {
        return value.isNotEmpty() && value.all { ch -> ch in '0'..'9' }
    }

    private data class ParsedVersion(
        val normalized: String,
        val coreSegments: List<String>,
        val preReleaseIds: List<String>,
        val isValid: Boolean,
    )
}
