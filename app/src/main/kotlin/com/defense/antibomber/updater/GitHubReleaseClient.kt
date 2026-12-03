package com.defense.antibomber.updater

import android.content.Context
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

data class CachedRelease(
    val etag: String?,
    val release: ReleaseInfo,
)

interface ReleaseCache {
    fun get(): CachedRelease?
    fun put(entry: CachedRelease)
    fun clear()
}

class InMemoryReleaseCache : ReleaseCache {
    private val lock = Any()
    private var cached: CachedRelease? = null

    override fun get(): CachedRelease? = synchronized(lock) { cached }

    override fun put(entry: CachedRelease) {
        synchronized(lock) {
            cached = entry
        }
    }

    override fun clear() {
        synchronized(lock) {
            cached = null
        }
    }
}

class SharedPrefsReleaseCache(context: Context) : ReleaseCache {
    private val prefs = context.applicationContext.getSharedPreferences(
        GitHubReleaseClient.CACHE_PREFS_NAME,
        Context.MODE_PRIVATE,
    )
    private val lock = Any()
    private var memoryCache: CachedRelease? = null
    private var initialized: Boolean = false

    override fun get(): CachedRelease? = synchronized(lock) {
        if (!initialized) {
            memoryCache = readFromPrefs()
            initialized = true
        }
        memoryCache
    }

    override fun put(entry: CachedRelease) {
        synchronized(lock) {
            memoryCache = entry
            initialized = true
            val release = entry.release
            prefs.edit()
                .putString(KEY_ETAG, entry.etag)
                .putString(KEY_TAG_NAME, release.tagName)
                .putString(KEY_VERSION, release.version)
                .putString(KEY_HTML_URL, release.htmlUrl)
                .putString(KEY_NOTES, release.notes)
                .putString(KEY_APK_URL, release.apkUrl)
                .putString(KEY_APK_FILE_NAME, release.apkFileName)
                .putLong(KEY_SIZE_BYTES, release.sizeBytes)
                .putString(KEY_SHA256, release.sha256)
                .putString(KEY_SHA256_ASSET_URL, release.sha256AssetUrl)
                .apply()
        }
    }

    override fun clear() {
        synchronized(lock) {
            memoryCache = null
            initialized = true
            prefs.edit().clear().apply()
        }
    }

    private fun readFromPrefs(): CachedRelease? {
        val tagName = prefs.getString(KEY_TAG_NAME, null)?.takeIf { it.isNotBlank() } ?: return null
        val version = prefs.getString(KEY_VERSION, null)?.takeIf { it.isNotBlank() } ?: return null
        val htmlUrl = prefs.getString(KEY_HTML_URL, null)
            ?.takeIf(GitHubUrlValidator::isTrustedUrl)
            ?: GitHubReleaseClient.RELEASES_PAGE_URL
        val release = ReleaseInfo(
            tagName = tagName,
            version = version,
            htmlUrl = htmlUrl,
            notes = prefs.getString(KEY_NOTES, "").orEmpty(),
            apkUrl = prefs.getString(KEY_APK_URL, null)?.takeIf(GitHubUrlValidator::isTrustedUrl),
            apkFileName = prefs.getString(KEY_APK_FILE_NAME, null),
            sizeBytes = prefs.getLong(KEY_SIZE_BYTES, 0L).coerceAtLeast(0L),
            sha256 = prefs.getString(KEY_SHA256, null),
            sha256AssetUrl = prefs.getString(KEY_SHA256_ASSET_URL, null)
                ?.takeIf(GitHubUrlValidator::isTrustedUrl),
        )
        return CachedRelease(
            etag = prefs.getString(KEY_ETAG, null)?.takeIf { it.isNotBlank() },
            release = release,
        )
    }

    companion object {
        private const val KEY_ETAG = "etag"
        private const val KEY_TAG_NAME = "tag_name"
        private const val KEY_VERSION = "version"
        private const val KEY_HTML_URL = "html_url"
        private const val KEY_NOTES = "notes"
        private const val KEY_APK_URL = "apk_url"
        private const val KEY_APK_FILE_NAME = "apk_file_name"
        private const val KEY_SIZE_BYTES = "size_bytes"
        private const val KEY_SHA256 = "sha256"
        private const val KEY_SHA256_ASSET_URL = "sha256_asset_url"
    }
}

class GitHubReleaseClient(
    private val httpClient: UpdateHttpClient = HttpUrlConnectionUpdateClient(),
    private val cache: ReleaseCache = InMemoryReleaseCache(),
) {
    constructor(
        context: Context,
        httpClient: UpdateHttpClient = HttpUrlConnectionUpdateClient(),
    ) : this(
        httpClient = httpClient,
        cache = SharedPrefsReleaseCache(context),
    )

    suspend fun fetchLatestRelease(): ReleaseInfo {
        val cached = cache.get()
        val headers = LinkedHashMap<String, String>().apply {
            put(HEADER_ACCEPT, ACCEPT_GITHUB_JSON)
            val etag = cached?.etag
            if (!etag.isNullOrBlank()) {
                put(HEADER_IF_NONE_MATCH, etag)
            }
        }

        val response = httpClient.getText(RELEASES_API_URL, headers)
        return handleApiResponse(response, cached)
    }

    suspend fun fetchExpectedSha256(shaUrl: String): String? {
        if (!GitHubUrlValidator.isTrustedUrl(shaUrl)) {
            throw UpdateException(UpdateErrorCode.UNTRUSTED_URL, "Untrusted SHA-256 URL")
        }
        val response = httpClient.getText(shaUrl, mapOf(HEADER_ACCEPT to ACCEPT_TEXT_PLAIN))
        if (response.statusCode !in HTTP_OK_START..HTTP_OK_END) {
            throw UpdateException(UpdateErrorCode.NETWORK, "HTTP ${response.statusCode}")
        }
        return GitHubReleaseJsonParser.extractSha256FromText(response.body)
    }

    private suspend fun handleApiResponse(
        response: HttpTextResponse,
        cached: CachedRelease?,
    ): ReleaseInfo {
        return when (response.statusCode) {
            HTTP_NOT_MODIFIED -> cached?.release
                ?: throw UpdateException(UpdateErrorCode.NETWORK, "HTTP 304 without cached release")
            in HTTP_OK_START..HTTP_OK_END -> parseAndCacheRelease(response)
            HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS -> fetchLatestReleaseFallback(response.statusCode)
            else -> throw GitHubFallbackParser.apiError(response.statusCode)
        }
    }

    private fun parseAndCacheRelease(response: HttpTextResponse): ReleaseInfo {
        val release = GitHubReleaseJsonParser.parseReleaseJson(response.body)
        val etag = response.header(HEADER_ETAG)?.trim()?.takeIf { it.isNotEmpty() }
        cache.put(CachedRelease(etag = etag, release = release))
        return release
    }

    private suspend fun fetchLatestReleaseFallback(originalStatus: Int): ReleaseInfo {
        val resolvedUrl = resolveLatestReleaseUrl(originalStatus)
        val tagName = GitHubFallbackParser.extractTagFromReleaseUrl(resolvedUrl)
        val version = tagName?.let(VersionComparator::normalize).orEmpty()
        if (tagName.isNullOrEmpty() || version.isEmpty()) {
            throw UpdateException(UpdateErrorCode.NO_RELEASES, "Release tag not found")
        }

        val encodedTag = GitHubFallbackParser.encodePathSegment(tagName)
        val expandedAssetsUrl = "$EXPANDED_ASSETS_URL_PREFIX$encodedTag"
        val discovered = fetchExpandedAssetsOrNull(expandedAssetsUrl)

        return GitHubFallbackParser.buildFallbackReleaseInfo(
            tagName = tagName,
            encodedTag = encodedTag,
            version = version,
            htmlUrl = resolvedUrl,
            discovered = discovered,
        )
    }

    private suspend fun resolveLatestReleaseUrl(originalStatus: Int): String {
        val resolvedUrl = try {
            httpClient.resolveFinalUrl(RELEASES_LATEST_WEB_URL, mapOf(HEADER_ACCEPT to ACCEPT_HTML))
        } catch (e: UpdateException) {
            throw GitHubFallbackParser.mapFallbackError(e, originalStatus)
        } catch (e: IOException) {
            throw UpdateException(UpdateErrorCode.RATE_LIMITED, "Rate limited (HTTP $originalStatus)", e)
        }

        return GitHubFallbackParser.requireTrustedReleaseUrl(resolvedUrl)
    }

    private suspend fun fetchExpandedAssetsOrNull(expandedAssetsUrl: String): FallbackAssets? {
        if (!GitHubUrlValidator.isTrustedUrl(expandedAssetsUrl)) return null
        val response = try {
            httpClient.getText(expandedAssetsUrl, mapOf(HEADER_ACCEPT to ACCEPT_HTML))
        } catch (_: IOException) {
            return null
        }
        if (response.statusCode !in HTTP_OK_START..HTTP_OK_END) {
            return null
        }
        return GitHubFallbackParser.parseExpandedAssetsHtml(response.body, response.finalUrl)
    }

    companion object {
        const val REPO_OWNER: String = "KrametDD"
        const val REPO_NAME: String = "antibomber"
        const val RELEASES_API_URL: String =
            "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
        const val RELEASES_PAGE_URL: String =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases"
        const val RELEASES_LATEST_WEB_URL: String =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest"
        const val EXPANDED_ASSETS_URL_PREFIX: String =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/expanded_assets/"
        const val DOWNLOAD_URL_PREFIX: String =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/download/"
        const val CACHE_PREFS_NAME: String = "AntiBomberUpdateCache"

        private const val HEADER_ACCEPT = "Accept"
        private const val HEADER_IF_NONE_MATCH = "If-None-Match"
        private const val HEADER_ETAG = "ETag"
        private const val ACCEPT_GITHUB_JSON = "application/vnd.github+json"
        private const val ACCEPT_TEXT_PLAIN = "text/plain"
        private const val ACCEPT_HTML = "text/html"

        private const val HTTP_OK_START = 200
        private const val HTTP_OK_END = 299
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
    }
}

internal data class AssetLink(
    val fileName: String,
    val url: String,
)

internal data class FallbackAssets(
    val apk: AssetLink?,
    val sha256AssetUrl: String?,
)

internal object GitHubReleaseJsonParser {
    private const val JSON_TAG_NAME = "tag_name"
    private const val JSON_HTML_URL = "html_url"
    private const val JSON_BODY = "body"
    private const val JSON_ASSETS = "assets"
    private const val JSON_ASSET_NAME = "name"
    private const val JSON_ASSET_DOWNLOAD_URL = "browser_download_url"
    private const val JSON_ASSET_SIZE = "size"
    private const val JSON_ASSET_DIGEST = "digest"

    private const val APK_EXTENSION = ".apk"
    private const val SHA256_EXTENSION = ".sha256"
    private const val FOSS_MARKER = "foss"
    private const val SHA256_PREFIX = "sha256:"

    private val JSON = Json { ignoreUnknownKeys = true }
    private val EXACT_SHA256_REGEX = Regex("^[0-9a-f]{64}$")
    private val SHA256_FIND_REGEX = Regex("\\b([0-9a-fA-F]{64})\\b")

    fun parseReleaseJson(body: String): ReleaseInfo {
        val root = parseJsonObject(body)
        val tagName = root.stringOrEmpty(JSON_TAG_NAME).trim()
        val version = VersionComparator.normalize(tagName)
        if (tagName.isEmpty() || version.isEmpty()) {
            throw UpdateException(UpdateErrorCode.NO_RELEASES, "Release tag is missing")
        }

        val rawHtmlUrl = root.stringOrEmpty(JSON_HTML_URL).trim()
        val htmlUrl = if (GitHubUrlValidator.isTrustedUrl(rawHtmlUrl)) {
            rawHtmlUrl
        } else {
            GitHubReleaseClient.RELEASES_PAGE_URL
        }
        val notes = root.stringOrEmpty(JSON_BODY).trim()

        val assetObjects = (root[JSON_ASSETS] as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            .orEmpty()
        val selectedApk = selectApkAsset(assetObjects)
        val sha256AssetUrl = selectSha256AssetUrl(assetObjects, selectedApk?.fileName)

        return ReleaseInfo(
            tagName = tagName,
            version = version,
            htmlUrl = htmlUrl,
            notes = notes,
            apkUrl = selectedApk?.url,
            apkFileName = selectedApk?.fileName,
            sizeBytes = selectedApk?.sizeBytes ?: 0L,
            sha256 = selectedApk?.sha256,
            sha256AssetUrl = sha256AssetUrl,
        )
    }

    fun extractSha256FromText(text: String): String? {
        val match = SHA256_FIND_REGEX.find(text) ?: return null
        return match.groupValues[1].lowercase(Locale.ROOT)
    }

    fun extractSha256FromDigest(digest: String?): String? {
        if (digest.isNullOrBlank()) return null
        val trimmed = digest.trim().lowercase(Locale.ROOT)
        val candidate = if (trimmed.startsWith(SHA256_PREFIX)) {
            trimmed.removePrefix(SHA256_PREFIX).trim()
        } else {
            trimmed
        }
        return if (EXACT_SHA256_REGEX.matches(candidate)) candidate else null
    }

    private fun parseJsonObject(body: String): JsonObject {
        return try {
            JSON.parseToJsonElement(body).jsonObject
        } catch (e: SerializationException) {
            throw UpdateException(UpdateErrorCode.NETWORK, "Malformed release JSON", e)
        } catch (e: IllegalArgumentException) {
            throw UpdateException(UpdateErrorCode.NETWORK, "Malformed release JSON", e)
        }
    }

    private fun selectApkAsset(assets: List<JsonObject>): SelectedApk? {
        val candidates = assets.mapNotNull { asset ->
            val name = asset.stringOrEmpty(JSON_ASSET_NAME).trim()
            val url = asset.stringOrEmpty(JSON_ASSET_DOWNLOAD_URL).trim()
            val isTrustedApk = name.lowercase(Locale.ROOT).endsWith(APK_EXTENSION) &&
                GitHubUrlValidator.isTrustedUrl(url)
            if (isTrustedApk) {
                SelectedApk(
                    fileName = name,
                    url = url,
                    sizeBytes = asset.longOrZero(JSON_ASSET_SIZE).coerceAtLeast(0L),
                    sha256 = extractSha256FromDigest(asset.stringOrEmpty(JSON_ASSET_DIGEST)),
                )
            } else {
                null
            }
        }
        return candidates.firstOrNull {
            it.fileName.lowercase(Locale.ROOT).contains(FOSS_MARKER)
        } ?: candidates.firstOrNull()
    }

    private fun selectSha256AssetUrl(assets: List<JsonObject>, apkFileName: String?): String? {
        if (apkFileName.isNullOrBlank()) return null
        val shaAssets = assets.mapNotNull { asset ->
            val name = asset.stringOrEmpty(JSON_ASSET_NAME).trim()
            val url = asset.stringOrEmpty(JSON_ASSET_DOWNLOAD_URL).trim()
            val isTrustedSha = name.lowercase(Locale.ROOT).endsWith(SHA256_EXTENSION) &&
                GitHubUrlValidator.isTrustedUrl(url)
            if (isTrustedSha) AssetLink(fileName = name, url = url) else null
        }
        return GitHubFallbackParser.selectShaLink(shaAssets, apkFileName)
    }

    private fun JsonObject.stringOrEmpty(key: String): String {
        val primitive = this[key] as? JsonPrimitive ?: return ""
        return if (primitive.isString) primitive.content else ""
    }

    private fun JsonObject.longOrZero(key: String): Long {
        val primitive = this[key] as? JsonPrimitive ?: return 0L
        return primitive.longOrNull ?: 0L
    }

    private data class SelectedApk(
        val fileName: String,
        val url: String,
        val sizeBytes: Long,
        val sha256: String?,
    )
}

internal object GitHubFallbackParser {
    private const val APK_EXTENSION = ".apk"
    private const val SHA256_EXTENSION = ".sha256"
    private const val FOSS_MARKER = "foss"
    private const val RELEASE_TAG_PATH_MARKER = "/releases/tag/"
    private const val HTTP_NOT_FOUND = 404

    private val HREF_REGEX = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    fun apiError(statusCode: Int): UpdateException {
        val code = if (statusCode == HTTP_NOT_FOUND) {
            UpdateErrorCode.NO_RELEASES
        } else {
            UpdateErrorCode.NETWORK
        }
        return UpdateException(code, "HTTP $statusCode")
    }

    fun mapFallbackError(error: UpdateException, originalStatus: Int): UpdateException {
        return if (error.code == UpdateErrorCode.NO_RELEASES || error.code == UpdateErrorCode.UNTRUSTED_URL) {
            error
        } else {
            UpdateException(UpdateErrorCode.RATE_LIMITED, "Rate limited (HTTP $originalStatus)", error)
        }
    }

    fun requireTrustedReleaseUrl(url: String): String {
        if (!GitHubUrlValidator.isTrustedUrl(url)) {
            throw UpdateException(UpdateErrorCode.UNTRUSTED_URL, "Untrusted release redirect URL")
        }
        return url
    }

    fun parseExpandedAssetsHtml(html: String, baseUrl: String): FallbackAssets {
        val baseUri = try {
            URI(baseUrl)
        } catch (_: URISyntaxException) {
            return FallbackAssets(apk = null, sha256AssetUrl = null)
        }

        val links = HREF_REGEX.findAll(html).mapNotNull { match ->
            val rawHref = match.groupValues[1].replace("&amp;", "&").trim()
            resolveTrustedAssetLink(baseUri, rawHref)
        }.toList()

        val apkLinks = links.filter { it.fileName.lowercase(Locale.ROOT).endsWith(APK_EXTENSION) }
        val shaLinks = links.filter { it.fileName.lowercase(Locale.ROOT).endsWith(SHA256_EXTENSION) }

        val selectedApk = apkLinks.firstOrNull {
            it.fileName.lowercase(Locale.ROOT).contains(FOSS_MARKER)
        } ?: apkLinks.firstOrNull()

        val selectedSha = selectShaLink(shaLinks, selectedApk?.fileName)
        return FallbackAssets(apk = selectedApk, sha256AssetUrl = selectedSha)
    }

    fun buildFallbackReleaseInfo(
        tagName: String,
        encodedTag: String,
        version: String,
        htmlUrl: String,
        discovered: FallbackAssets?,
    ): ReleaseInfo {
        val discoveredApk = discovered?.apk
        if (discoveredApk != null) {
            return ReleaseInfo(
                tagName = tagName,
                version = version,
                htmlUrl = htmlUrl,
                notes = "",
                apkUrl = discoveredApk.url,
                apkFileName = discoveredApk.fileName,
                sizeBytes = 0L,
                sha256 = null,
                sha256AssetUrl = discovered.sha256AssetUrl,
            )
        }

        val canonicalApkName = "antibomber-$tagName-foss-release.apk"
        val encodedApkName = encodePathSegment(canonicalApkName)
        val canonicalApkUrl = "${GitHubReleaseClient.DOWNLOAD_URL_PREFIX}$encodedTag/$encodedApkName"
        val canonicalShaUrl = "$canonicalApkUrl$SHA256_EXTENSION"

        return ReleaseInfo(
            tagName = tagName,
            version = version,
            htmlUrl = htmlUrl,
            notes = "",
            apkUrl = canonicalApkUrl.takeIf(GitHubUrlValidator::isTrustedUrl),
            apkFileName = canonicalApkName,
            sizeBytes = 0L,
            sha256 = null,
            sha256AssetUrl = discovered?.sha256AssetUrl
                ?: canonicalShaUrl.takeIf(GitHubUrlValidator::isTrustedUrl),
        )
    }

    fun extractTagFromReleaseUrl(url: String): String? {
        val path = try {
            URI(url).path
        } catch (_: URISyntaxException) {
            null
        } ?: return null

        val markerIndex = path.indexOf(RELEASE_TAG_PATH_MARKER)
        if (markerIndex < 0) return null
        val tag = path.substring(markerIndex + RELEASE_TAG_PATH_MARKER.length).trimEnd('/')
        return tag.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains("..") }
    }

    fun selectShaLink(shaLinks: List<AssetLink>, apkFileName: String?): String? {
        if (shaLinks.isEmpty()) return null
        if (!apkFileName.isNullOrBlank()) {
            val expectedSidecar = (apkFileName + SHA256_EXTENSION).lowercase(Locale.ROOT)
            val exact = shaLinks.firstOrNull { it.fileName.lowercase(Locale.ROOT) == expectedSidecar }
            if (exact != null) return exact.url
        }
        return shaLinks.first().url
    }

    fun encodePathSegment(segment: String): String {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }

    private fun resolveTrustedAssetLink(baseUri: URI, rawHref: String): AssetLink? {
        if (rawHref.isEmpty()) return null
        val resolvedUri = try {
            baseUri.resolve(rawHref)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val resolvedUrl = resolvedUri.toString()
        if (!GitHubUrlValidator.isTrustedUrl(resolvedUrl)) return null
        val fileName = resolvedUri.path?.substringAfterLast('/')?.trim().orEmpty()
        return fileName.takeIf { it.isNotEmpty() }?.let { AssetLink(fileName = it, url = resolvedUrl) }
    }
}
