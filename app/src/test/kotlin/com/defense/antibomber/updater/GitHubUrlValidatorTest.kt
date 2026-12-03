package com.defense.antibomber.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GitHubUrlValidatorTest {

    @Test
    fun acceptsTrustedGitHubHttpsUrls() {
        assertTrue(GitHubUrlValidator.isTrustedUrl("https://github.com/KrametDD/antibomber/releases"))
        assertTrue(GitHubUrlValidator.isTrustedUrl("HTTPS://API.GITHUB.COM/repos/KrametDD/antibomber/releases/latest"))
        assertTrue(GitHubUrlValidator.isTrustedUrl("https://github.com:443/KrametDD/antibomber"))
        assertTrue(
            GitHubUrlValidator.isTrustedUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/1",
            ),
        )
        assertTrue(GitHubUrlValidator.isTrustedUrl("https://release-assets.githubusercontent.com/asset.apk"))
    }

    @Test
    fun rejectsUntrustedSchemesHostsUserInfoPortsAndMalformedUrls() {
        val rejected = listOf(
            null,
            "",
            "   ",
            "not a url :::",
            "http://github.com/KrametDD/antibomber",
            "ftp://github.com/KrametDD/antibomber",
            "https://evil.com/antibomber.apk",
            "https://evilgithubusercontent.com/asset.apk",
            "https://githubusercontent.com/asset.apk",
            "https://.githubusercontent.com/asset.apk",
            "https://github.com.evil.com/KrametDD/antibomber",
            "https://github.com@evil.com/KrametDD/antibomber",
            "https://user:pass@github.com/KrametDD/antibomber",
            "https://github.com:8443/KrametDD/antibomber",
            "https://github.com/foo bar",
        )

        for (candidate in rejected) {
            assertFalse("Expected URL to be rejected: $candidate", GitHubUrlValidator.isTrustedUrl(candidate))
        }
    }

    @Test
    fun resolvesRelativeAndTrustedAbsoluteRedirects() {
        val relative = GitHubUrlValidator.resolveTrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = "/KrametDD/antibomber/releases/tag/v2.9",
        )
        assertEquals("https://github.com/KrametDD/antibomber/releases/tag/v2.9", relative)

        val absolute = GitHubUrlValidator.resolveTrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/download/v2.9/app.apk",
            location = "https://objects.githubusercontent.com/github-production-release-asset/app.apk",
        )
        assertEquals(
            "https://objects.githubusercontent.com/github-production-release-asset/app.apk",
            absolute,
        )
    }

    @Test
    fun rejectsRedirectsToUntrustedTargetsOrInsecureSchemes() {
        assertUntrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = "https://evil.com/antibomber.apk",
        )
        assertUntrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = "http://github.com/KrametDD/antibomber/releases/tag/v2.9",
        )
        assertUntrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = "//evil.com/hijack.apk",
        )
        assertUntrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = "   ",
        )
        assertUntrustedRedirect(
            currentUrl = "https://github.com/KrametDD/antibomber/releases/latest",
            location = null,
        )
        assertUntrustedRedirect(
            currentUrl = "https://evil.com/start",
            location = "https://github.com/KrametDD/antibomber",
        )
    }

    private fun assertUntrustedRedirect(currentUrl: String, location: String?) {
        try {
            GitHubUrlValidator.resolveTrustedRedirect(currentUrl, location)
            fail("Expected UpdateException for redirect '$location' from '$currentUrl'")
        } catch (e: UpdateException) {
            assertEquals(UpdateErrorCode.UNTRUSTED_URL, e.code)
        }
    }
}
