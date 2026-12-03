package com.defense.antibomber.ui.lists

import android.app.Application
import android.os.Build
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.data.SenderRuleEntity
import com.defense.antibomber.domain.SenderKind
import org.fossify.messages.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class SenderEntriesAdapterTest {

    @Test
    fun senderEntriesAdapterBindsPhoneFormatsAlphanumericIconsCallbacksAndBounds() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val clickedIds = mutableListOf<Long>()
        val editedIds = mutableListOf<Long>()
        val deletedIds = mutableListOf<Long>()
        val adapter = SenderEntriesAdapter(
            onItemClick = { clickedIds.add(it.id) },
            onEditClick = { editedIds.add(it.id) },
            onDeleteClick = { deletedIds.add(it.id) },
        )

        val formattedPhone = SenderRuleEntity(
            id = ID_FORMATTED_PHONE,
            listType = SenderListType.ALLOW,
            normalizedKey = "+79991234567",
            displayLabel = "8 (999) 123-45-67",
            kind = SenderKind.PHONE,
        )
        val e164Phone = SenderRuleEntity(
            id = ID_E164_PHONE,
            listType = SenderListType.ALLOW,
            normalizedKey = "+79991234567",
            displayLabel = "+79991234567",
            kind = SenderKind.PHONE,
        )
        val alphaSender = SenderRuleEntity(
            id = ID_ALPHA_SENDER,
            listType = SenderListType.BLOCK,
            normalizedKey = "sber",
            displayLabel = "Sber",
            kind = SenderKind.ALPHANUMERIC,
        )

        adapter.submitList(listOf(formattedPhone, e164Phone, alphaSender))
        shadowOf(activity.mainLooper).idle()

        assertEquals(ENTRY_COUNT, adapter.itemCount)
        assertEquals(formattedPhone, adapter.getItemAt(0))
        assertEquals(e164Phone, adapter.getItemAt(1))
        assertEquals(alphaSender, adapter.getItemAt(INDEX_ALPHA))
        assertNull(adapter.getItemAt(-1))
        assertNull(adapter.getItemAt(ENTRY_COUNT))

        val holder = adapter.onCreateViewHolder(parent, 0)
        val iconView = holder.itemView.findViewById<ImageView>(R.id.ivSenderKindIcon)
        val displayView = holder.itemView.findViewById<TextView>(R.id.tvSenderDisplay)
        val normalizedView = holder.itemView.findViewById<TextView>(R.id.tvSenderNormalized)
        val editBtn = holder.itemView.findViewById<ImageButton>(R.id.btnEditSender)
        val deleteBtn = holder.itemView.findViewById<ImageButton>(R.id.btnDeleteSender)

        // 0: phone whose display label differs from E.164 -> normalized line visible + phone icon
        adapter.onBindViewHolder(holder, 0)
        assertEquals("8 (999) 123-45-67", displayView.text.toString())
        assertEquals(View.VISIBLE, normalizedView.visibility)
        assertEquals("+79991234567", normalizedView.text.toString())
        assertEquals(R.drawable.ab_ic_phone, shadowOf(iconView.drawable).createdFromResId)

        holder.itemView.performClick()
        editBtn.performClick()
        deleteBtn.performClick()
        assertEquals(listOf(ID_FORMATTED_PHONE), clickedIds)
        assertEquals(listOf(ID_FORMATTED_PHONE), editedIds)
        assertEquals(listOf(ID_FORMATTED_PHONE), deletedIds)

        // 1: phone already in E.164 -> normalized line hidden + phone icon
        adapter.onBindViewHolder(holder, 1)
        assertEquals("+79991234567", displayView.text.toString())
        assertEquals(View.GONE, normalizedView.visibility)
        assertEquals(R.drawable.ab_ic_phone, shadowOf(iconView.drawable).createdFromResId)

        // 2: alphanumeric sender -> normalized line hidden + alphanumeric icon
        adapter.onBindViewHolder(holder, INDEX_ALPHA)
        assertEquals("Sber", displayView.text.toString())
        assertEquals(View.GONE, normalizedView.visibility)
        assertEquals(R.drawable.ab_ic_alphanumeric, shadowOf(iconView.drawable).createdFromResId)

        holder.itemView.performClick()
        editBtn.performClick()
        deleteBtn.performClick()
        assertEquals(listOf(ID_FORMATTED_PHONE, ID_ALPHA_SENDER), clickedIds)
        assertEquals(listOf(ID_FORMATTED_PHONE, ID_ALPHA_SENDER), editedIds)
        assertEquals(listOf(ID_FORMATTED_PHONE, ID_ALPHA_SENDER), deletedIds)
    }

    @Test
    fun senderEmptyAdapterTransitionsAcrossStatesAndUpdatesMessageAndIcon() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val adapter = SenderEmptyAdapter()

        assertEquals(SenderEmptyState.HIDDEN, adapter.currentState)
        assertEquals(0, adapter.itemCount)

        adapter.submitState(isListEmpty = false, hasAnyEntriesInActiveTab = true)
        assertEquals(SenderEmptyState.HIDDEN, adapter.currentState)
        assertEquals(0, adapter.itemCount)

        adapter.submitState(isListEmpty = true, hasAnyEntriesInActiveTab = false)
        assertEquals(SenderEmptyState.LIST_EMPTY, adapter.currentState)
        assertEquals(1, adapter.itemCount)

        val holder = adapter.onCreateViewHolder(parent, 0)
        val iconView = holder.itemView.findViewById<ImageView>(R.id.ivEmptySendersIcon)
        val messageView = holder.itemView.findViewById<TextView>(R.id.tvEmptySendersMessage)

        adapter.onBindViewHolder(holder, 0)
        assertEquals(R.drawable.ab_ic_lists, shadowOf(iconView.drawable).createdFromResId)
        assertEquals(activity.getString(R.string.ab_senders_empty), messageView.text.toString())

        adapter.submitState(isListEmpty = true, hasAnyEntriesInActiveTab = true)
        assertEquals(SenderEmptyState.NO_MATCHES, adapter.currentState)
        assertEquals(1, adapter.itemCount)

        adapter.onBindViewHolder(holder, 0)
        assertEquals(R.drawable.ab_ic_search, shadowOf(iconView.drawable).createdFromResId)
        assertEquals(activity.getString(R.string.ab_senders_no_matches), messageView.text.toString())

        adapter.submitState(isListEmpty = false, hasAnyEntriesInActiveTab = true)
        assertEquals(SenderEmptyState.HIDDEN, adapter.currentState)
        assertEquals(0, adapter.itemCount)
    }

    @Test
    fun newVectorIconsAndToolbarMenuLoadCorrectly() {
        val activity = createHostActivity()
        val icons = listOf(
            R.drawable.ab_ic_arrow_back,
            R.drawable.ab_ic_add,
            R.drawable.ab_ic_contacts,
            R.drawable.ab_ic_edit,
            R.drawable.ab_ic_phone,
            R.drawable.ab_ic_alphanumeric,
            R.drawable.ab_ic_export,
            R.drawable.ab_ic_import,
            R.drawable.ab_ic_info,
        )

        icons.forEach { resId ->
            val drawable = AppCompatResources.getDrawable(activity, resId)
            assertNotNull("Icon drawable should load for resId=$resId", drawable)
        }
        val arrowBack = requireNotNull(AppCompatResources.getDrawable(activity, R.drawable.ab_ic_arrow_back))
        assertTrue("ab_ic_arrow_back should be autoMirrored", arrowBack.isAutoMirrored)

        val popup = PopupMenu(activity, FrameLayout(activity))
        popup.menuInflater.inflate(R.menu.menu_sender_lists, popup.menu)
        val exportItem = popup.menu.findItem(R.id.actionExportSenders)
        val importItem = popup.menu.findItem(R.id.actionImportSenders)
        assertNotNull(exportItem)
        assertNotNull(importItem)
        assertEquals(activity.getString(R.string.ab_senders_export), exportItem.title.toString())
        assertEquals(activity.getString(R.string.ab_senders_import), importItem.title.toString())
    }

    @Test
    @Config(qualifiers = "en")
    fun newEnglishStringsResolveWithExpectedFormatting() {
        val res = createHostActivity().resources
        assertEquals("Allow list (3)", res.getString(R.string.ab_sender_tab_count, "Allow list", COUNT_THREE))
        assertEquals("Add senders", res.getString(R.string.ab_sender_add_title))
        assertEquals(
            "Added 3, skipped duplicates 1",
            res.getString(R.string.ab_senders_add_summary, COUNT_THREE, 1),
        )
        assertEquals("Normalized preview", res.getString(R.string.ab_sender_preview_label))
        assertEquals("+4 more", res.getString(R.string.ab_sender_preview_more, COUNT_FOUR))
        assertEquals("Invalid lines: 2", res.getString(R.string.ab_sender_preview_invalid_count, 2))
        assertEquals("Sender removed", res.getString(R.string.ab_sender_deleted))
        assertEquals(
            "Contacts permission is required for this option to work.",
            res.getString(R.string.ab_contacts_permission_missing_hint),
        )
        assertEquals("Export lists", res.getString(R.string.ab_senders_export))
        assertEquals("Import lists", res.getString(R.string.ab_senders_import))
        assertEquals("Export lists", res.getString(R.string.ab_senders_export_title))
        assertEquals("JSON — both lists (recommended)", res.getString(R.string.ab_senders_export_json))
        assertEquals("TXT — Allow list only", res.getString(R.string.ab_senders_export_txt, "Allow list"))
        assertEquals("Lists exported", res.getString(R.string.ab_senders_export_success))
        assertEquals("Could not export lists", res.getString(R.string.ab_senders_export_failed))
        assertEquals(
            "Added 3, already existed 2, skipped invalid 1",
            res.getString(R.string.ab_senders_import_summary, COUNT_THREE, 2, 1),
        )
        assertEquals("Unsupported or damaged backup file", res.getString(R.string.ab_senders_import_format_error))
        assertEquals("No senders found in the selected file", res.getString(R.string.ab_senders_import_empty))
        assertEquals("Selected file is too large to import", res.getString(R.string.ab_senders_import_too_large))
        assertEquals("Could not read the selected file", res.getString(R.string.ab_senders_import_failed))
        assertEquals("No file manager available", res.getString(R.string.ab_file_picker_unavailable))
    }

    @Test
    @Config(qualifiers = "ru")
    fun newRussianStringsResolveWithExpectedFormatting() {
        val res = createHostActivity().resources
        assertEquals("Белый список (3)", res.getString(R.string.ab_sender_tab_count, "Белый список", COUNT_THREE))
        assertEquals("Добавить отправителей", res.getString(R.string.ab_sender_add_title))
        assertEquals(
            "Добавлено 3, пропущено дубликатов 1",
            res.getString(R.string.ab_senders_add_summary, COUNT_THREE, 1),
        )
        assertEquals("Предпросмотр после нормализации", res.getString(R.string.ab_sender_preview_label))
        assertEquals("и ещё 4", res.getString(R.string.ab_sender_preview_more, COUNT_FOUR))
        assertEquals("Некорректных строк: 2", res.getString(R.string.ab_sender_preview_invalid_count, 2))
        assertEquals("Отправитель удалён", res.getString(R.string.ab_sender_deleted))
        assertEquals(
            "Чтобы настройка работала, нужен доступ к контактам.",
            res.getString(R.string.ab_contacts_permission_missing_hint),
        )
        assertEquals("Экспорт списков", res.getString(R.string.ab_senders_export))
        assertEquals("Импорт списков", res.getString(R.string.ab_senders_import))
        assertEquals("Экспорт списков", res.getString(R.string.ab_senders_export_title))
        assertEquals("JSON — оба списка (рекомендуется)", res.getString(R.string.ab_senders_export_json))
        assertEquals(
            "TXT — только «Белый список»",
            res.getString(R.string.ab_senders_export_txt, "Белый список"),
        )
        assertEquals("Списки экспортированы", res.getString(R.string.ab_senders_export_success))
        assertEquals("Не удалось экспортировать списки", res.getString(R.string.ab_senders_export_failed))
        assertEquals(
            "Добавлено 3, уже было 2, пропущено некорректных 1",
            res.getString(R.string.ab_senders_import_summary, COUNT_THREE, 2, 1),
        )
        assertEquals(
            "Неподдерживаемый или повреждённый файл резервной копии",
            res.getString(R.string.ab_senders_import_format_error),
        )
        assertEquals(
            "В выбранном файле не найдено отправителей",
            res.getString(R.string.ab_senders_import_empty),
        )
        assertEquals(
            "Выбранный файл слишком большой для импорта",
            res.getString(R.string.ab_senders_import_too_large),
        )
        assertEquals("Не удалось прочитать выбранный файл", res.getString(R.string.ab_senders_import_failed))
        assertEquals("Не удалось открыть выбор файла", res.getString(R.string.ab_file_picker_unavailable))
    }

    private fun createHostActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_AntiBomber)
        return controller.setup().get()
    }

    companion object {
        private const val ID_FORMATTED_PHONE = 101L
        private const val ID_E164_PHONE = 102L
        private const val ID_ALPHA_SENDER = 103L
        private const val ENTRY_COUNT = 3
        private const val INDEX_ALPHA = 2
        private const val COUNT_THREE = 3
        private const val COUNT_FOUR = 4
    }
}
