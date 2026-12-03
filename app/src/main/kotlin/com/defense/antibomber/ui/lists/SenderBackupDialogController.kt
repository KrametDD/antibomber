package com.defense.antibomber.ui.lists

import android.content.Intent
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.defense.antibomber.data.SenderListType
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fossify.messages.R

class SenderBackupDialogController(
    private val activity: FragmentActivity,
    private val nowMillisProvider: () -> Long = System::currentTimeMillis,
) {
    private var exportDialog: AlertDialog? = null

    fun showExportFormatDialog(
        activeList: SenderListType,
        onFormatSelected: (SenderBackupFormat) -> Unit,
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            dismiss()
            return
        }
        if (exportDialog?.isShowing == true) {
            return
        }

        val activeListName = activity.getString(
            when (activeList) {
                SenderListType.ALLOW -> R.string.ab_allow_list
                SenderListType.BLOCK -> R.string.ab_block_list
            },
        )
        val options = arrayOf(
            activity.getString(R.string.ab_senders_export_json),
            activity.getString(R.string.ab_senders_export_txt, activeListName),
        )

        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_senders_export_title)
            .setItems(options) { _, which ->
                when (which) {
                    OPTION_JSON_ALL -> onFormatSelected(SenderBackupFormat.JSON_ALL)
                    OPTION_TXT_ACTIVE -> onFormatSelected(SenderBackupFormat.TXT_ACTIVE)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnDismissListener { dismissed ->
            if (exportDialog === dismissed) {
                exportDialog = null
            }
        }
        exportDialog = dialog
        dialog.show()
    }

    fun createExportIntent(
        format: SenderBackupFormat,
        listType: SenderListType,
    ): Intent {
        return createExportIntent(
            format = format,
            listType = listType,
            nowMillis = nowMillisProvider(),
        )
    }

    fun createImportIntent(): Intent = Companion.createImportIntent()

    fun dismiss() {
        val current = exportDialog
        exportDialog = null
        if (current != null && current.isShowing) {
            try {
                current.dismiss()
            } catch (_: IllegalArgumentException) {
                // Window may already be detached during activity teardown.
            } catch (_: IllegalStateException) {
                // Dialog may already be dismissed.
            }
        }
    }

    companion object {
        private const val OPTION_JSON_ALL: Int = 0
        private const val OPTION_TXT_ACTIVE: Int = 1
        private const val IMPORT_BASE_MIME_TYPE: String = "*/*"

        private val IMPORT_MIME_TYPES: List<String> = listOf(
            "application/json",
            "text/plain",
            "application/octet-stream",
        )

        fun createExportIntent(
            format: SenderBackupFormat,
            listType: SenderListType,
            nowMillis: Long = System.currentTimeMillis(),
        ): Intent {
            return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = SenderBackupStorage.mimeType(format)
                putExtra(
                    Intent.EXTRA_TITLE,
                    SenderBackupStorage.suggestedFileName(format, listType, nowMillis),
                )
            }
        }

        fun createImportIntent(): Intent {
            return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = IMPORT_BASE_MIME_TYPE
                putExtra(Intent.EXTRA_MIME_TYPES, IMPORT_MIME_TYPES.toTypedArray())
            }
        }
    }
}
