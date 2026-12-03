package com.defense.antibomber.diagnostics

object DiagnosticsSanitizer {
    const val REDACTED_NUMBER: String = "[REDACTED_NUM]"
    const val REDACTED_TOKEN: String = "[REDACTED_TOKEN]"
    const val MAX_MESSAGE_LENGTH: Int = 200
    private const val MIN_REDACTED_DIGITS: Int = 4
    private const val ELLIPSIS: String = "..."

    private val LINE_BREAK_REGEX = Regex("[\\r\\n\\u0085\\u2028\\u2029]+")
    private val AUTHORIZATION_HEADER_REGEX = Regex(
        pattern = """(?i)\bAuthorization\s*[:=]\s*(?:(?:Bearer|Basic|Token)\s+)?[^\s,;'"<>]+"""
    )
    private val BEARER_TOKEN_REGEX = Regex(
        pattern = """(?i)\bBearer\s+[^\s,;'"<>]+"""
    )
    private val GITHUB_CLASSIC_TOKEN_REGEX = Regex(
        pattern = """\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9_]+\b"""
    )
    private val GITHUB_FINE_GRAINED_TOKEN_REGEX = Regex(
        pattern = """\bgithub_pat_[A-Za-z0-9_]+\b"""
    )
    private val CREDENTIAL_KV_REGEX = Regex(
        pattern = """(?i)\b(?:access_token|refresh_token|auth_token|api_key|apikey|token|secret|password|passwd)""" +
            """\s*[:=]\s*[^\s&;,)'"<>]+"""
    )
    private val PHONE_OR_DIGITS_REGEX = Regex(
        pattern = """(?:\+\s*)?(?:\(\p{Nd}+\)|\p{Nd}+)(?:[\s()-]*\p{Nd}+)*"""
    )

    @JvmStatic
    @JvmOverloads
    fun sanitizeMessage(raw: String?, maxLength: Int = MAX_MESSAGE_LENGTH): String {
        if (raw.isNullOrBlank()) return ""
        val singleLine = LINE_BREAK_REGEX.replace(raw, " ").trim()
        val withoutTokens = redactTokens(singleLine)
        val withoutNumbers = redactNumbers(withoutTokens)
        return truncate(withoutNumbers, maxLength)
    }

    @JvmStatic
    fun sanitizeLabel(raw: String?): String {
        return sanitizeMessage(raw, MAX_MESSAGE_LENGTH)
    }

    private fun redactTokens(input: String): String {
        var result = AUTHORIZATION_HEADER_REGEX.replace(input, REDACTED_TOKEN)
        result = BEARER_TOKEN_REGEX.replace(result, REDACTED_TOKEN)
        result = GITHUB_CLASSIC_TOKEN_REGEX.replace(result, REDACTED_TOKEN)
        result = GITHUB_FINE_GRAINED_TOKEN_REGEX.replace(result, REDACTED_TOKEN)
        result = CREDENTIAL_KV_REGEX.replace(result, REDACTED_TOKEN)
        return result
    }

    private fun redactNumbers(input: String): String {
        return PHONE_OR_DIGITS_REGEX.replace(input) { match ->
            val digitCount = match.value.count { it.isDigit() }
            if (digitCount >= MIN_REDACTED_DIGITS) REDACTED_NUMBER else match.value
        }
    }

    private fun truncate(input: String, maxLength: Int): String {
        if (maxLength <= 0) return ""
        if (input.length <= maxLength) return input
        if (maxLength <= ELLIPSIS.length) return input.take(maxLength)
        return input.take(maxLength - ELLIPSIS.length) + ELLIPSIS
    }
}
