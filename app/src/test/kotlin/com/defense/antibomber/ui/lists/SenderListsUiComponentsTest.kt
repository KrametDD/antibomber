package com.defense.antibomber.ui.lists

import android.app.Application
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.fossify.messages.R
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class SenderListsUiComponentsTest {

    @Before
    fun setUp() {
        ShadowDialog.reset()
    }

    @After
    fun tearDown() {
        ShadowDialog.reset()
    }

    @Test
    fun controlsAdapterTogglesCardsContactsWarningAndActionCallbacks() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val toggledValues = mutableListOf<Boolean>()
        var grantClicks = 0
        var addManualClicks = 0
        var addContactsClicks = 0

        val adapter = SenderListControlsAdapter(
            SenderListControlsCallbacks(
                onAllowPhonebookToggled = { toggledValues.add(it) },
                onGrantContactsPermissionClick = { grantClicks++ },
                onSearchQueryChanged = {},
                onAddManualClick = { addManualClicks++ },
                onAddFromContactsClick = { addContactsClicks++ },
            ),
        )
        val holder = adapter.onCreateViewHolder(parent, 0)
        val phonebookCard = holder.itemView.findViewById<View>(R.id.phonebookCard)
        val switchAllowPhonebook = holder.itemView.findViewById<MaterialSwitch>(R.id.switchAllowPhonebook)
        val warningGroup = holder.itemView.findViewById<View>(R.id.contactsPermissionWarningGroup)
        val grantButton = holder.itemView.findViewById<MaterialButton>(R.id.btnGrantContactsPermission)
        val blockPriorityCard = holder.itemView.findViewById<View>(R.id.blockPriorityCard)
        val blockPriorityText = holder.itemView.findViewById<TextView>(R.id.tvBlockListPriority)
        val addManualButton = holder.itemView.findViewById<MaterialButton>(R.id.btnAddSender)
        val addContactsButton = holder.itemView.findViewById<MaterialButton>(R.id.btnAddFromContacts)

        // ALLOW + allowPhonebook=true + hasContactsPermission=true -> card visible, no warning
        adapter.submitState(
            SenderListsUiState(
                selectedTab = SenderListType.ALLOW,
                allowPhonebook = true,
                hasContactsPermission = true,
            ),
        )
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.VISIBLE, phonebookCard.visibility)
        assertTrue(switchAllowPhonebook.isChecked)
        assertEquals(activity.getString(R.string.ab_allow_phonebook), switchAllowPhonebook.text.toString())
        assertEquals(View.GONE, warningGroup.visibility)
        assertEquals(View.GONE, blockPriorityCard.visibility)
        assertTrue("Programmatic bind must not fire toggle callback", toggledValues.isEmpty())

        // ALLOW + allowPhonebook=true + hasContactsPermission=false -> warning visible
        adapter.submitState(
            SenderListsUiState(
                selectedTab = SenderListType.ALLOW,
                allowPhonebook = true,
                hasContactsPermission = false,
            ),
        )
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.VISIBLE, phonebookCard.visibility)
        assertEquals(View.VISIBLE, warningGroup.visibility)
        assertEquals(View.GONE, blockPriorityCard.visibility)
        grantButton.performClick()
        assertEquals(1, grantClicks)

        // ALLOW + allowPhonebook=false + hasContactsPermission=false -> warning hidden
        adapter.submitState(
            SenderListsUiState(
                selectedTab = SenderListType.ALLOW,
                allowPhonebook = false,
                hasContactsPermission = false,
            ),
        )
        adapter.onBindViewHolder(holder, 0)
        assertFalse(switchAllowPhonebook.isChecked)
        assertEquals(View.GONE, warningGroup.visibility)
        assertTrue("Programmatic switch change must not fire toggle callback", toggledValues.isEmpty())

        // User toggles switch -> callback fires once
        switchAllowPhonebook.isChecked = true
        assertEquals(listOf(true), toggledValues)

        // BLOCK tab -> phonebook card hidden, priority info card visible
        adapter.submitState(
            SenderListsUiState(
                selectedTab = SenderListType.BLOCK,
                allowPhonebook = true,
                hasContactsPermission = false,
            ),
        )
        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.GONE, phonebookCard.visibility)
        assertEquals(View.VISIBLE, blockPriorityCard.visibility)
        assertEquals(activity.getString(R.string.ab_block_list_priority), blockPriorityText.text.toString())

        addManualButton.performClick()
        addContactsButton.performClick()
        assertEquals(1, addManualClicks)
        assertEquals(1, addContactsClicks)
    }

    @Test
    fun controlsAdapterPreservesSearchCursorAndAvoidsCallbackLoopsOnRebind() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val queryEvents = mutableListOf<String>()

        val adapter = SenderListControlsAdapter(
            SenderListControlsCallbacks(
                onAllowPhonebookToggled = {},
                onGrantContactsPermissionClick = {},
                onSearchQueryChanged = { queryEvents.add(it) },
                onAddManualClick = {},
                onAddFromContactsClick = {},
            ),
        )
        val holder = adapter.onCreateViewHolder(parent, 0)
        val searchInput = holder.itemView.findViewById<TextInputEditText>(R.id.senderSearchInput)

        adapter.submitState(SenderListsUiState(searchQuery = ""))
        adapter.onBindViewHolder(holder, 0)
        assertTrue(queryEvents.isEmpty())

        // User types a search query and places cursor in the middle
        searchInput.setText("8999123")
        searchInput.setSelection(CURSOR_MIDDLE_INDEX)
        assertEquals(listOf("8999123"), queryEvents)

        // Rebind with the same query (e.g. updated counts) must keep cursor and not re-emit callback
        adapter.submitState(SenderListsUiState(searchQuery = "8999123", allowCount = COUNT_FIVE))
        adapter.onBindViewHolder(holder, 0)
        assertEquals("8999123", searchInput.text.toString())
        assertEquals(CURSOR_MIDDLE_INDEX, searchInput.selectionStart)
        assertEquals(CURSOR_MIDDLE_INDEX, searchInput.selectionEnd)
        assertEquals(listOf("8999123"), queryEvents)

        // Programmatic clear (e.g. after adding a sender) clears field without firing callback
        adapter.submitState(SenderListsUiState(searchQuery = "", allowCount = COUNT_SIX))
        adapter.onBindViewHolder(holder, 0)
        assertEquals("", searchInput.text.toString())
        assertEquals(listOf("8999123"), queryEvents)
    }

    @Test
    fun editBottomSheetAddModeRendersLivePreviewValidatesEmptyAndDispatchesResult() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager
        val results = mutableListOf<SenderEditResult>()
        fm.setFragmentResultListener(SenderEditBottomSheet.REQUEST_KEY, activity) { _, bundle ->
            SenderEditBottomSheet.parseResult(bundle)?.let(results::add)
        }

        SenderEditBottomSheet.showAdd(fm, SenderListType.ALLOW)
        fm.executePendingTransactions()

        val sheet = requireNotNull(
            fm.findFragmentByTag(SenderEditBottomSheet.TAG) as? SenderEditBottomSheet,
        )
        sheet.regionResolver = { PhoneNormalizer.DEFAULT_REGION }
        val root = requireNotNull(sheet.view)

        val titleView = root.findViewById<TextView>(R.id.tvSenderEditTitle)
        val inputLayout = root.findViewById<TextInputLayout>(R.id.senderEditInputLayout)
        val input = root.findViewById<TextInputEditText>(R.id.senderEditInput)
        val previewCard = root.findViewById<View>(R.id.senderPreviewCard)
        val previewItems = root.findViewById<TextView>(R.id.tvSenderPreviewItems)
        val previewMore = root.findViewById<TextView>(R.id.tvSenderPreviewMore)
        val previewInvalid = root.findViewById<TextView>(R.id.tvSenderPreviewInvalid)
        val saveButton = root.findViewById<MaterialButton>(R.id.btnSenderEditSave)
        val deleteButton = root.findViewById<MaterialButton>(R.id.btnSenderEditDelete)

        assertEquals(activity.getString(R.string.ab_sender_add_title), titleView.text.toString())
        assertEquals(activity.getString(R.string.ab_sender_hint), inputLayout.hint.toString())
        assertEquals(activity.getString(R.string.ab_add_sender), saveButton.text.toString())
        assertEquals(View.GONE, deleteButton.visibility)
        assertEquals(View.GONE, previewCard.visibility)

        // Empty input triggers missing-sender validation error and keeps sheet open
        saveButton.performClick()
        assertEquals(activity.getString(R.string.ab_sender_missing), inputLayout.error.toString())
        assertTrue(results.isEmpty())
        assertNotNull(fm.findFragmentByTag(SenderEditBottomSheet.TAG))

        // Multi-line input updates live preview with arrow, overflow, and invalid count
        val batchInput = listOf(
            "8 (999) 123-45-67",
            "Sber",
            "+79990001122",
            "89990001123",
            "89990001124",
            "89990001125",
            "89990001126",
            "---",
            " + ",
        ).joinToString(separator = "\n")
        input.setText(batchInput)

        assertNull(inputLayout.error)
        assertEquals(View.VISIBLE, previewCard.visibility)
        val previewText = previewItems.text.toString()
        assertTrue(previewText.contains("8 (999) 123-45-67 → +79991234567"))
        assertTrue(previewText.contains("sber"))
        assertTrue(previewText.contains("+79990001122"))
        assertEquals(View.VISIBLE, previewMore.visibility)
        assertEquals(activity.getString(R.string.ab_sender_preview_more, 2), previewMore.text.toString())
        assertEquals(View.VISIBLE, previewInvalid.visibility)
        assertEquals(activity.getString(R.string.ab_sender_preview_invalid_count, 2), previewInvalid.text.toString())

        // Submitting valid batch dispatches ADD FragmentResult and closes the sheet
        saveButton.performClick()
        fm.executePendingTransactions()

        assertEquals(1, results.size)
        val emitted = results.single()
        assertEquals(SenderEditAction.ADD, emitted.action)
        assertEquals(SenderListType.ALLOW, emitted.listType)
        assertEquals(batchInput, emitted.rawInput)
        assertNull(fm.findFragmentByTag(SenderEditBottomSheet.TAG))
    }

    @Test
    fun editBottomSheetEditModePrefillsValidatesSingleEntryShowsExternalErrorAndDeletes() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager
        val results = mutableListOf<SenderEditResult>()
        fm.setFragmentResultListener(SenderEditBottomSheet.REQUEST_KEY, activity) { _, bundle ->
            SenderEditBottomSheet.parseResult(bundle)?.let(results::add)
        }

        val rule = SenderRuleEntity(
            id = RULE_ID,
            listType = SenderListType.BLOCK,
            normalizedKey = "+79991234567",
            displayLabel = "8 (999) 123-45-67",
            kind = SenderKind.PHONE,
        )
        SenderEditBottomSheet.showEdit(fm, SenderListType.BLOCK, rule)
        fm.executePendingTransactions()

        val sheet = requireNotNull(
            fm.findFragmentByTag(SenderEditBottomSheet.TAG) as? SenderEditBottomSheet,
        )
        sheet.regionResolver = { PhoneNormalizer.DEFAULT_REGION }
        val root = requireNotNull(sheet.view)

        val titleView = root.findViewById<TextView>(R.id.tvSenderEditTitle)
        val inputLayout = root.findViewById<TextInputLayout>(R.id.senderEditInputLayout)
        val input = root.findViewById<TextInputEditText>(R.id.senderEditInput)
        val previewCard = root.findViewById<View>(R.id.senderPreviewCard)
        val saveButton = root.findViewById<MaterialButton>(R.id.btnSenderEditSave)
        val deleteButton = root.findViewById<MaterialButton>(R.id.btnSenderEditDelete)

        assertEquals(activity.getString(R.string.ab_edit_sender), titleView.text.toString())
        assertEquals(activity.getString(R.string.ab_sender_single_hint), inputLayout.hint.toString())
        assertEquals(activity.getString(R.string.ab_save_lists), saveButton.text.toString())
        assertEquals(View.VISIBLE, deleteButton.visibility)
        assertEquals("8 (999) 123-45-67", input.text.toString())
        assertEquals(View.VISIBLE, previewCard.visibility)

        // Multi-line input in EDIT mode is rejected with ab_sender_one_entry
        input.setText("89991112233\n89994445566")
        saveButton.performClick()
        assertEquals(activity.getString(R.string.ab_sender_one_entry), inputLayout.error.toString())
        assertTrue(results.isEmpty())

        // Valid single entry dispatches EDIT and keeps sheet open until Activity responds
        input.setText("  +79995556677  ")
        saveButton.performClick()
        fm.executePendingTransactions()

        assertEquals(1, results.size)
        assertEquals(SenderEditAction.EDIT, results[0].action)
        assertEquals(SenderListType.BLOCK, results[0].listType)
        assertEquals(RULE_ID, results[0].ruleId)
        assertEquals("+79995556677", results[0].rawInput)
        assertNotNull(
            "EDIT mode must wait for Activity validation before dismissing",
            fm.findFragmentByTag(SenderEditBottomSheet.TAG),
        )

        // Activity reports duplicate error directly into the sheet
        sheet.showValidationError(R.string.ab_sender_duplicate)
        assertEquals(activity.getString(R.string.ab_sender_duplicate), inputLayout.error.toString())

        // Delete action dispatches DELETE and dismisses the sheet
        deleteButton.performClick()
        fm.executePendingTransactions()

        assertEquals(2, results.size)
        assertEquals(SenderEditAction.DELETE, results[1].action)
        assertEquals(SenderListType.BLOCK, results[1].listType)
        assertEquals(RULE_ID, results[1].ruleId)
        assertNull(fm.findFragmentByTag(SenderEditBottomSheet.TAG))
    }

    @Test
    fun backupDialogControllerSelectsJsonAndTxtBuildsSafIntentsAndDismissesSafely() {
        val activity = createHostActivity()
        val controller = SenderBackupDialogController(
            activity = activity,
            nowMillisProvider = { FIXED_TIMESTAMP_MILLIS },
        )
        val selectedFormats = mutableListOf<SenderBackupFormat>()

        // Dialog on ALLOW tab: verify labels and pick JSON_ALL
        controller.showExportFormatDialog(SenderListType.ALLOW) { selectedFormats.add(it) }
        val allowDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(allowDialog.isShowing)
        val allowAdapter = allowDialog.listView.adapter
        assertEquals(2, allowAdapter.count)
        assertEquals(activity.getString(R.string.ab_senders_export_json), allowAdapter.getItem(0).toString())
        assertEquals(
            activity.getString(R.string.ab_senders_export_txt, activity.getString(R.string.ab_allow_list)),
            allowAdapter.getItem(1).toString(),
        )
        shadowOf(allowDialog.listView).performItemClick(0)
        shadowOf(activity.mainLooper).idle()
        assertEquals(listOf(SenderBackupFormat.JSON_ALL), selectedFormats)

        // Dialog on BLOCK tab: verify active list name substitution and pick TXT_ACTIVE
        controller.showExportFormatDialog(SenderListType.BLOCK) { selectedFormats.add(it) }
        val blockDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(blockDialog.isShowing)
        val blockAdapter = blockDialog.listView.adapter
        assertEquals(
            activity.getString(R.string.ab_senders_export_txt, activity.getString(R.string.ab_block_list)),
            blockAdapter.getItem(1).toString(),
        )
        shadowOf(blockDialog.listView).performItemClick(1)
        shadowOf(activity.mainLooper).idle()
        assertEquals(listOf(SenderBackupFormat.JSON_ALL, SenderBackupFormat.TXT_ACTIVE), selectedFormats)

        // Verify SAF export intents
        val jsonIntent = controller.createExportIntent(SenderBackupFormat.JSON_ALL, SenderListType.ALLOW)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, jsonIntent.action)
        assertTrue(jsonIntent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals(SenderBackupStorage.mimeType(SenderBackupFormat.JSON_ALL), jsonIntent.type)
        assertEquals(
            SenderBackupStorage.suggestedFileName(
                SenderBackupFormat.JSON_ALL,
                SenderListType.ALLOW,
                FIXED_TIMESTAMP_MILLIS,
            ),
            jsonIntent.getStringExtra(Intent.EXTRA_TITLE),
        )

        val txtIntent = controller.createExportIntent(SenderBackupFormat.TXT_ACTIVE, SenderListType.BLOCK)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, txtIntent.action)
        assertTrue(txtIntent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals(SenderBackupStorage.mimeType(SenderBackupFormat.TXT_ACTIVE), txtIntent.type)
        assertEquals(
            SenderBackupStorage.suggestedFileName(
                SenderBackupFormat.TXT_ACTIVE,
                SenderListType.BLOCK,
                FIXED_TIMESTAMP_MILLIS,
            ),
            txtIntent.getStringExtra(Intent.EXTRA_TITLE),
        )

        // Verify SAF import intent
        val importIntent = controller.createImportIntent()
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, importIntent.action)
        assertTrue(importIntent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", importIntent.type)
        assertArrayEquals(
            arrayOf("application/json", "text/plain", "application/octet-stream"),
            importIntent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )

        // Verify safe dismiss() without leaks
        controller.showExportFormatDialog(SenderListType.ALLOW) {}
        val activeDialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(activeDialog.isShowing)
        controller.dismiss()
        assertFalse(activeDialog.isShowing)
        controller.dismiss()

        // Finishing activity does not open a new dialog
        activity.finish()
        controller.showExportFormatDialog(SenderListType.ALLOW) {}
        assertFalse(activeDialog.isShowing)
    }

    private fun createHostActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_AntiBomber)
        return controller.setup().get()
    }

    companion object {
        private const val CURSOR_MIDDLE_INDEX = 3
        private const val COUNT_FIVE = 5
        private const val COUNT_SIX = 6
        private const val RULE_ID = 77L
        private const val FIXED_TIMESTAMP_MILLIS = 1_760_000_000_000L
    }
}
