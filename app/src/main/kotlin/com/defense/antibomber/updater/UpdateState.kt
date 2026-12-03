package com.defense.antibomber.updater

import java.io.File

sealed interface UpdateState {
    data object Idle : UpdateState

    data object Checking : UpdateState

    data class UpToDate(
        val currentVersion: String,
    ) : UpdateState

    data class Available(
        val currentVersion: String,
        val release: ReleaseInfo,
    ) : UpdateState

    data class Downloading(
        val percent: Int,
        val release: ReleaseInfo,
    ) : UpdateState {
        val isIndeterminate: Boolean
            get() = percent < 0
    }

    data class Verifying(
        val release: ReleaseInfo,
    ) : UpdateState

    data class WaitingInstallPermission(
        val apkFile: File,
        val release: ReleaseInfo,
    ) : UpdateState

    data class ReadyToInstall(
        val apkFile: File,
        val release: ReleaseInfo? = null,
    ) : UpdateState

    data class Error(
        val message: String,
        val fallbackUrl: String = GitHubReleaseClient.RELEASES_PAGE_URL,
        val code: UpdateErrorCode = UpdateErrorCode.UNKNOWN,
    ) : UpdateState
}
