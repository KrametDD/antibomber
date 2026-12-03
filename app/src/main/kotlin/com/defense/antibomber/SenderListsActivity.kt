package com.defense.antibomber

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.data.UpdateSenderResult
import com.defense.antibomber.security.AntiBomberActivity
import com.defense.antibomber.ui.dashboard.ManagedPermission
import com.defense.antibomber.ui.dashboard.PermissionPromptAction
import com.defense.antibomber.ui.dashboard.PermissionPromptPolicy
import com.defense.antibomber.ui.lists.ImportFailureReason
import com.defense.antibomber.ui.lists.SenderBackupDialogController
import com.defense.antibomber.ui.lists.SenderBackupFormat
import com.defense.antibomber.ui.lists.SenderEditAction
import com.defense.antibomber.ui.lists.SenderEditBottomSheet
import com.defense.antibomber.ui.lists.SenderEmptyAdapter
import com.defense.antibomber.ui.lists.SenderEntriesAdapter
import com.defense.antibomber.ui.lists.SenderListControlsAdapter
import com.defense.antibomber.ui.lists.SenderListControlsCallbacks
import com.defense.antibomber.ui.lists.SenderListsEvent
import com.defense.antibomber.ui.lists.SenderListsUiState
import com.defense.antibomber.ui.lists.SenderListsViewModel
import com.defense.antibomber.ui.lists.SenderListsViewModelFactory
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.defense.antibomber.ui.theme.AntiBomberTheme
import com.defense.antibomber.ui.theme.enableAntiBomberEdgeToEdge
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.launch
import org.fossify.messages.R
import org.fossify.messages.databinding.ActivitySenderListsBinding

class SenderListsActivity : AntiBomberActivity() {

    private lateinit var binding: ActivitySenderListsBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var permissionPolicy: PermissionPromptPolicy
    private lateinit var backupDialogController: SenderBackupDialogController
    private lateinit var systemActions: SenderListsSystemActions
    private lateinit var controlsAdapter: SenderListControlsAdapter
    private lateinit var entriesAdapter: SenderEntriesAdapter
    private lateinit var emptyAdapter: SenderEmptyAdapter

    private var isSyncingTabs: Boolean = false
    private var pendingContactList: SenderListType? = null
    private var pendingExportFormat: SenderBackupFormat? = null
    private var pendingExportList: SenderListType? = null
    private var pendingImportList: SenderListType? = null

    private val viewModel: SenderListsViewModel by viewModels {
        SenderListsViewModelFactory(this)
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == FilterLog.KEY_ALLOW_CONTACTS) {
            viewModel.refreshSettings()
        }
    }

    private val contactPickerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val targetList = pendingContactList
            pendingContactList = null
            val contactUri = result.data?.data
            if (targetList == null || result.resultCode != Activity.RESULT_OK || contactUri == null) {
                return@registerForActivityResult
            }
            val number = systemActions.readPickedContactNumber(contactUri)
            if (number == null) {
                showSnackbar(binding.senderListsRoot, getString(R.string.ab_picker_no_number))
            } else {
                viewModel.addContactNumber(targetList, number)
            }
        }

    private val contactsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionPolicy.onPermissionResult(
                permission = ManagedPermission.READ_CONTACTS,
                granted = granted,
                shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                    this,
                    Manifest.permission.READ_CONTACTS,
                ),
            )
            systemActions.syncContactsPermission(viewModel)
        }

    private val exportDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val format = pendingExportFormat
            val listType = pendingExportList
            pendingExportFormat = null
            pendingExportList = null
            val uri = result.data?.data
            if (result.resultCode != Activity.RESULT_OK || uri == null) {
                return@registerForActivityResult
            }
            if (format != null && listType != null) {
                viewModel.exportToUri(uri = uri, format = format, listType = listType)
            }
        }

    private val importDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val targetList = pendingImportList
            pendingImportList = null
            val uri = result.data?.data
            if (result.resultCode == Activity.RESULT_OK && uri != null && targetList != null) {
                viewModel.importFromUri(uri = uri, targetList = targetList)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        AntiBomberTheme.applySaved(this)
        enableAntiBomberEdgeToEdge(this)
        super.onCreate(savedInstanceState)

        binding = ActivitySenderListsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        AntiBomberInsets.applyTopBarInsets(binding.senderListsAppBar)
        AntiBomberInsets.applyBottomContentInsets(binding.senderListsRecycler, includeIme = true)

        prefs = getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        permissionPolicy = PermissionPromptPolicy(prefs)
        backupDialogController = SenderBackupDialogController(this)
        systemActions = SenderListsSystemActions(
            activity = this,
            permissionPolicy = permissionPolicy,
            contactsPermissionLauncher = contactsPermissionLauncher,
            contactPickerLauncher = contactPickerLauncher,
            exportDocumentLauncher = exportDocumentLauncher,
            importDocumentLauncher = importDocumentLauncher,
        )

        if (savedInstanceState != null) {
            pendingContactList = parseListTypeOrNull(savedInstanceState.getString(STATE_PENDING_CONTACT_LIST))
            pendingExportFormat = parseBackupFormatOrNull(savedInstanceState.getString(STATE_PENDING_EXPORT_FORMAT))
            pendingExportList = parseListTypeOrNull(savedInstanceState.getString(STATE_PENDING_EXPORT_LIST))
            pendingImportList = parseListTypeOrNull(savedInstanceState.getString(STATE_PENDING_IMPORT_LIST))
            parseListTypeOrNull(savedInstanceState.getString(STATE_SELECTED_TAB))?.let(viewModel::selectTab)
        }

        setupUi()
        observeViewModel()
        renderState(viewModel.uiState.value)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SELECTED_TAB, viewModel.uiState.value.selectedTab.name)
        pendingContactList?.let { outState.putString(STATE_PENDING_CONTACT_LIST, it.name) }
        pendingExportFormat?.let { outState.putString(STATE_PENDING_EXPORT_FORMAT, it.name) }
        pendingExportList?.let { outState.putString(STATE_PENDING_EXPORT_LIST, it.name) }
        pendingImportList?.let { outState.putString(STATE_PENDING_IMPORT_LIST, it.name) }
    }

    override fun onResume() {
        super.onResume()
        systemActions.syncContactsPermission(viewModel)
        viewModel.refreshSettings()
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    override fun onStop() {
        backupDialogController.dismiss()
        super.onStop()
    }

    override fun onDestroy() {
        backupDialogController.dismiss()
        super.onDestroy()
    }

    private fun setupUi() {
        binding.senderListsToolbar.setNavigationOnClickListener { finish() }
        binding.senderListsToolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.actionExportSenders -> {
                    val activeList = viewModel.uiState.value.selectedTab
                    backupDialogController.showExportFormatDialog(activeList) { format ->
                        pendingExportFormat = format
                        pendingExportList = activeList
                        val launched = systemActions.launchExportPicker(
                            backupDialogController.createExportIntent(format, activeList),
                        )
                        if (!launched) {
                            pendingExportFormat = null
                            pendingExportList = null
                            showSnackbar(binding.senderListsRoot, getString(R.string.ab_file_picker_unavailable))
                        }
                    }
                    true
                }
                R.id.actionImportSenders -> {
                    pendingImportList = viewModel.uiState.value.selectedTab
                    val launched = systemActions.launchImportPicker(
                        backupDialogController.createImportIntent(),
                    )
                    if (!launched) {
                        pendingImportList = null
                        showSnackbar(binding.senderListsRoot, getString(R.string.ab_file_picker_unavailable))
                    }
                    true
                }
                else -> false
            }
        }

        binding.senderListTabs.addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab) {
                    if (isSyncingTabs) return
                    val nextTab = if (tab.position == TAB_INDEX_BLOCK) {
                        SenderListType.BLOCK
                    } else {
                        SenderListType.ALLOW
                    }
                    viewModel.selectTab(nextTab)
                }

                override fun onTabUnselected(tab: TabLayout.Tab) = Unit

                override fun onTabReselected(tab: TabLayout.Tab) = Unit
            },
        )

        controlsAdapter = SenderListControlsAdapter(
            SenderListControlsCallbacks(
                onAllowPhonebookToggled = viewModel::setAllowPhonebook,
                onGrantContactsPermissionClick = { systemActions.requestContactsPermission(viewModel) },
                onSearchQueryChanged = viewModel::onSearchQueryChanged,
                onAddManualClick = {
                    SenderEditBottomSheet.showAdd(supportFragmentManager, viewModel.uiState.value.selectedTab)
                },
                onAddFromContactsClick = {
                    pendingContactList = viewModel.uiState.value.selectedTab
                    if (!systemActions.launchContactPicker()) {
                        pendingContactList = null
                        showSnackbar(binding.senderListsRoot, getString(R.string.ab_picker_unavailable))
                    }
                },
            ),
        )
        val openEditor: (SenderRuleEntity) -> Unit = { rule ->
            SenderEditBottomSheet.showEdit(supportFragmentManager, rule.listType, rule)
        }
        entriesAdapter = SenderEntriesAdapter(
            onItemClick = openEditor,
            onEditClick = openEditor,
            onDeleteClick = { rule -> viewModel.deleteSender(rule.id) },
        )
        emptyAdapter = SenderEmptyAdapter()

        binding.senderListsRecycler.layoutManager = LinearLayoutManager(this)
        binding.senderListsRecycler.adapter = ConcatAdapter(controlsAdapter, entriesAdapter, emptyAdapter)
        ItemTouchHelper(createSenderSwipeCallback(entriesAdapter, viewModel::deleteSender))
            .attachToRecyclerView(binding.senderListsRecycler)
    }

    private fun observeViewModel() {
        supportFragmentManager.setFragmentResultListener(SenderEditBottomSheet.REQUEST_KEY, this) { _, bundle ->
            val result = SenderEditBottomSheet.parseResult(bundle) ?: return@setFragmentResultListener
            when (result.action) {
                SenderEditAction.ADD -> viewModel.addSenders(result.listType, result.rawInput)
                SenderEditAction.EDIT -> viewModel.updateSender(result.ruleId, result.rawInput)
                SenderEditAction.DELETE -> viewModel.deleteSender(result.ruleId)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect(::renderState)
                }
                launch {
                    viewModel.events.collect(::handleEvent)
                }
            }
        }
    }

    private fun renderState(state: SenderListsUiState) {
        val allowTitle = getString(
            R.string.ab_sender_tab_count,
            getString(R.string.ab_allow_list),
            state.allowCount,
        )
        val blockTitle = getString(
            R.string.ab_sender_tab_count,
            getString(R.string.ab_block_list),
            state.blockCount,
        )
        binding.senderListTabs.getTabAt(TAB_INDEX_ALLOW)?.let { tab ->
            if (tab.text?.toString() != allowTitle) {
                tab.text = allowTitle
            }
        }
        binding.senderListTabs.getTabAt(TAB_INDEX_BLOCK)?.let { tab ->
            if (tab.text?.toString() != blockTitle) {
                tab.text = blockTitle
            }
        }
        val targetIndex = when (state.selectedTab) {
            SenderListType.ALLOW -> TAB_INDEX_ALLOW
            SenderListType.BLOCK -> TAB_INDEX_BLOCK
        }
        if (binding.senderListTabs.selectedTabPosition != targetIndex) {
            isSyncingTabs = true
            try {
                binding.senderListTabs.getTabAt(targetIndex)?.select()
            } finally {
                isSyncingTabs = false
            }
        }

        binding.senderListsToolbar.menu.findItem(R.id.actionExportSenders)?.isEnabled = !state.isBusy
        binding.senderListsToolbar.menu.findItem(R.id.actionImportSenders)?.isEnabled = !state.isBusy

        controlsAdapter.submitState(state)
        entriesAdapter.submitList(state.entries)
        emptyAdapter.submitState(
            isListEmpty = state.entries.isEmpty(),
            hasAnyEntriesInActiveTab = state.hasAnyEntriesInActiveTab,
        )
    }

    private fun handleEvent(event: SenderListsEvent) {
        when (event) {
            is SenderListsEvent.ShowUndoDelete -> {
                Snackbar.make(binding.senderListsRoot, R.string.ab_sender_deleted, Snackbar.LENGTH_LONG)
                    .setAction(R.string.ab_action_undo) { viewModel.undoDelete(event.deleted) }
                    .show()
            }
            is SenderListsEvent.AddCompleted -> {
                showSnackbar(binding.senderListsRoot, formatAddCompletedMessage(this, event))
            }
            SenderListsEvent.EditSucceeded -> {
                findEditSheet(supportFragmentManager)?.dismissAllowingStateLoss()
            }
            is SenderListsEvent.EditFailed -> {
                applyEditFailureToSheet(supportFragmentManager, event.reason)
            }
            is SenderListsEvent.ExportCompleted -> {
                showSnackbar(binding.senderListsRoot, getString(R.string.ab_senders_export_success))
            }
            SenderListsEvent.ExportFailed -> {
                showSnackbar(binding.senderListsRoot, getString(R.string.ab_senders_export_failed))
            }
            is SenderListsEvent.ImportCompleted -> {
                showSnackbar(binding.senderListsRoot, formatImportCompletedMessage(this, event))
            }
            is SenderListsEvent.ImportFailed -> {
                showSnackbar(binding.senderListsRoot, getString(importFailureMessageRes(event.reason)))
            }
        }
    }

    companion object {
        private const val TAB_INDEX_ALLOW: Int = 0
        private const val TAB_INDEX_BLOCK: Int = 1
        private const val STATE_SELECTED_TAB: String = "state_selected_tab"
        private const val STATE_PENDING_CONTACT_LIST: String = "state_pending_contact_list"
        private const val STATE_PENDING_EXPORT_FORMAT: String = "state_pending_export_format"
        private const val STATE_PENDING_EXPORT_LIST: String = "state_pending_export_list"
        private const val STATE_PENDING_IMPORT_LIST: String = "state_pending_import_list"
    }
}

private class SenderListsSystemActions(
    private val activity: SenderListsActivity,
    private val permissionPolicy: PermissionPromptPolicy,
    private val contactsPermissionLauncher: ActivityResultLauncher<String>,
    private val contactPickerLauncher: ActivityResultLauncher<Intent>,
    private val exportDocumentLauncher: ActivityResultLauncher<Intent>,
    private val importDocumentLauncher: ActivityResultLauncher<Intent>,
) {
    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun syncContactsPermission(viewModel: SenderListsViewModel) {
        val granted = hasContactsPermission()
        permissionPolicy.syncGranted(ManagedPermission.READ_CONTACTS, granted)
        viewModel.setHasContactsPermission(granted)
    }

    fun requestContactsPermission(viewModel: SenderListsViewModel) {
        val granted = hasContactsPermission()
        val rationale = ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.READ_CONTACTS,
        )
        when (permissionPolicy.decideContactsAction(granted, rationale)) {
            PermissionPromptAction.REQUEST_RUNTIME ->
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            PermissionPromptAction.OPEN_APP_SETTINGS,
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS,
            -> openAppSettingsWithFallback()
            PermissionPromptAction.ALREADY_GRANTED -> syncContactsPermission(viewModel)
        }
    }

    fun launchContactPicker(): Boolean {
        val intent = Intent(Intent.ACTION_PICK).setType(Phone.CONTENT_TYPE)
        return try {
            contactPickerLauncher.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun readPickedContactNumber(contactUri: Uri): String? {
        return try {
            activity.contentResolver.query(contactUri, arrayOf(Phone.NUMBER), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            null
        }
    }

    fun launchExportPicker(intent: Intent): Boolean {
        return launchDocumentPicker(exportDocumentLauncher, intent)
    }

    fun launchImportPicker(intent: Intent): Boolean {
        return launchDocumentPicker(importDocumentLauncher, intent)
    }

    private fun launchDocumentPicker(
        launcher: ActivityResultLauncher<Intent>,
        intent: Intent,
    ): Boolean {
        return try {
            launcher.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private fun openAppSettingsWithFallback() {
        val appDetailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts(PACKAGE_SCHEME, activity.packageName, null),
        )
        val candidates = listOf(appDetailsIntent, Intent(Settings.ACTION_SETTINGS))
        for (intent in candidates) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // Try the next fallback settings screen.
            } catch (_: SecurityException) {
                // Try the next fallback settings screen.
            }
        }
    }

    companion object {
        private const val PACKAGE_SCHEME: String = "package"
    }
}

private fun findEditSheet(fragmentManager: FragmentManager): SenderEditBottomSheet? {
    return fragmentManager.findFragmentByTag(SenderEditBottomSheet.TAG) as? SenderEditBottomSheet
}

private fun applyEditFailureToSheet(
    fragmentManager: FragmentManager,
    reason: UpdateSenderResult,
) {
    val sheet = findEditSheet(fragmentManager) ?: return
    when (reason) {
        UpdateSenderResult.DUPLICATE -> sheet.showValidationError(R.string.ab_sender_duplicate)
        UpdateSenderResult.INVALID -> sheet.showValidationError(R.string.ab_sender_missing)
        UpdateSenderResult.NOT_FOUND,
        UpdateSenderResult.UPDATED,
        -> sheet.dismissAllowingStateLoss()
    }
}

private fun showSnackbar(root: View, message: String) {
    Snackbar.make(root, message, Snackbar.LENGTH_LONG).show()
}

private fun formatAddCompletedMessage(
    context: Context,
    event: SenderListsEvent.AddCompleted,
): String {
    val result = event.result
    return when {
        event.isFromContact -> context.getString(
            if (result.added > 0) R.string.ab_sender_added else R.string.ab_sender_duplicate,
        )
        result.invalid > 0 -> context.getString(
            R.string.ab_senders_import_summary,
            result.added,
            result.duplicates,
            result.invalid,
        )
        result.added + result.duplicates > 1 || result.duplicates > 0 -> context.getString(
            R.string.ab_senders_add_summary,
            result.added,
            result.duplicates,
        )
        result.added == 1 -> context.getString(R.string.ab_sender_added)
        else -> context.getString(R.string.ab_sender_duplicate)
    }
}

private fun formatImportCompletedMessage(
    context: Context,
    event: SenderListsEvent.ImportCompleted,
): String {
    return if (event.wasEmptyFile) {
        context.getString(R.string.ab_senders_import_empty)
    } else {
        context.getString(
            R.string.ab_senders_import_summary,
            event.result.added,
            event.result.duplicates,
            event.result.invalid,
        )
    }
}

@StringRes
private fun importFailureMessageRes(reason: ImportFailureReason): Int = when (reason) {
    ImportFailureReason.FORMAT_ERROR -> R.string.ab_senders_import_format_error
    ImportFailureReason.FILE_TOO_LARGE -> R.string.ab_senders_import_too_large
    ImportFailureReason.READ_ERROR -> R.string.ab_senders_import_failed
}

private fun parseListTypeOrNull(raw: String?): SenderListType? = when (raw) {
    SenderListType.ALLOW.name -> SenderListType.ALLOW
    SenderListType.BLOCK.name -> SenderListType.BLOCK
    else -> null
}

private fun parseBackupFormatOrNull(raw: String?): SenderBackupFormat? = when (raw) {
    SenderBackupFormat.JSON_ALL.name -> SenderBackupFormat.JSON_ALL
    SenderBackupFormat.TXT_ACTIVE.name -> SenderBackupFormat.TXT_ACTIVE
    else -> null
}

private fun createSenderSwipeCallback(
    entriesAdapter: SenderEntriesAdapter,
    onDeleteItem: (Long) -> Unit,
): ItemTouchHelper.Callback = object : ItemTouchHelper.Callback() {
    override fun getMovementFlags(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
    ): Int {
        if (viewHolder !is SenderEntriesAdapter.SenderEntryViewHolder) return 0
        return makeMovementFlags(0, ItemTouchHelper.START or ItemTouchHelper.END)
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean = false

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val position = viewHolder.bindingAdapterPosition
        if (position == RecyclerView.NO_POSITION) return
        val item = entriesAdapter.getItemAt(position) ?: return
        onDeleteItem(item.id)
    }
}
