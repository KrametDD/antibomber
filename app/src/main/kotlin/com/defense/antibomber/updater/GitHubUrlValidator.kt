package com.defense.antibomber.updater

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

object GitHubUrlValidator {
    private const val HTTPS_SCHEME = "https"
    private const val HTTPS_DEFAULT_PORT = 443
    private const val GITHUB_HOST = "github.com"
    private const val API_GITHUB_HOST = "api.github.com"
    private const val USER_CONTENT_SUFFIX = ".githubusercontent.com"

    @JvmStatic
    fun isTrustedUrl(urlString: String?): Boolean {
        if (urlString.isNullOrBlank()) return false
        val trimmed = urlString.trim()
        val uri = parseUriOrNull(trimmed) ?: return false

        val isHttps = HTTPS_SCHEME.equals(uri.scheme, ignoreCase = true)
        val hasNoUserInfo = uri.rawUserInfo == null &&
            uri.userInfo == null &&
            uri.rawAuthority?.contains('@') != true
        val isAllowedPort = uri.port == -1 || uri.port == HTTPS_DEFAULT_PORT
        val host = uri.host

        return isHttps && hasNoUserInfo && isAllowedPort && isTrustedHost(host)
    }

    @JvmStatic
    @Throws(UpdateException::class)
    fun resolveTrustedRedirect(currentUrl: String, location: String?): String {
        if (!isTrustedUrl(currentUrl)) {
            throwUntrusted("Untrusted base URL")
        }
        val trimmedLocation = location?.trim()
        if (trimmedLocation.isNullOrEmpty()) {
            throwUntrusted("Empty redirect location")
        }
        val baseUri = parseUriOrNull(currentUrl.trim()) ?: throwUntrusted("Invalid base URL")

        val resolved = try {
            baseUri.resolve(trimmedLocation).toString()
        } catch (e: IllegalArgumentException) {
            throwUntrusted("Invalid redirect location", e)
        }

        if (!isTrustedUrl(resolved)) {
            throwUntrusted("Untrusted redirect target")
        }
        return resolved
    }

    private fun throwUntrusted(message: String, cause: Throwable? = null): Nothing {
        throw UpdateException(UpdateErrorCode.UNTRUSTED_URL, message, cause)
    }

    private fun isTrustedHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase(Locale.ROOT)
        if (lower == GITHUB_HOST || lower == API_GITHUB_HOST) {
            return true
        }
        if (!lower.endsWith(USER_CONTENT_SUFFIX)) {
            return false
        }
        val subdomain = lower.removeSuffix(USER_CONTENT_SUFFIX)
        return subdomain.isNotEmpty() &&
            !subdomain.startsWith('.') &&
            !subdomain.endsWith('.') &&
            !subdomain.contains("..")
    }

    private fun parseUriOrNull(raw: String): URI? {
        return try {
            URI(raw)
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
