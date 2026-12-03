package com.defense.antibomber.updater

import java.io.IOException

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val htmlUrl: String,
    val notes: String = "",
    val apkUrl: String? = null,
    val apkFileName: String? = null,
    val sizeBytes: Long = 0L,
    val sha256: String? = null,
    val sha256AssetUrl: String? = null,
)

enum class UpdateErrorCode {
    NO_RELEASES,
    NO_APK,
    CHECKSUM_MISSING,
    CHECKSUM_MISMATCH,
    RATE_LIMITED,
    UNTRUSTED_URL,
    SIZE_LIMIT_EXCEEDED,
    NETWORK,
    INSTALL_FAILED,
    UNKNOWN,
}

open class UpdateException(
    val code: UpdateErrorCode,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)
