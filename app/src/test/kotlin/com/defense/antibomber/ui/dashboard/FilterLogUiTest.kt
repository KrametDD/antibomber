package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.content.ClipboardManager
import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.data.FilterLogEntity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.radiobutton.MaterialRadioButton
import org.fossify.messages.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.Date
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class FilterLogUiTest {

    @Test
    fun logTimeFormatterHandlesZeroNegativeTodayAndPastDates() {
        val activity = createHostActivity()

        assertEquals("", LogTimeFormatter.formatShort(activity, 0L))
        assertEquals("", LogTimeFormatter.formatShort(activity, -1L))
        assertEquals("", LogTimeFormatter.formatFull(activity, 0L))
        assertEquals("", LogTimeFormatter.formatFull(activity, -NEGATIVE_MILLIS))

        val now = System.currentTimeMillis()
        SystemClock.setCurrentTimeMillis(now)
        val expectedTodayTime = DateFormat.getTimeFormat(activity).format(Date(now))
        val shortToday = LogTimeFormatter.formatShort(activity, now)
        val fullToday = LogTimeFormatter.formatFull(activity, now)

        assertEquals(expectedTodayTime, shortToday)
        assertTrue("Full timestamp should be non-empty", fullToday.isNotEmpty())
        assertNotEquals("Full timestamp should include date in addition to time", shortToday, fullToday)

        val pastMillis = now - TimeUnit.DAYS.toMillis(PAST_DAYS_OFFSET)
        val expectedPastShort = DateUtils.formatDateTime(
            activity,
            pastMillis,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME,
        )
        assertEquals(expectedPastShort, LogTimeFormatter.formatShort(activity, pastMillis))
        assertNotEquals(
            DateFormat.getTimeFormat(activity).format(Date(pastMillis)),
            LogTimeFormatter.formatShort(activity, pastMillis),
        )
    }

    @Test
    fun filterLogAdapterBindsAllStatusesMaskedAndFullSendersAndCallbacks() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val now = System.currentTimeMillis()
        val clickedItems = mutableListOf<Long>()
        val deletedItems = mutableListOf<Long>()
        val adapter = FilterLogAdapter(
            onItemClick = { clickedItems.add(it.entity.id) },
            onDeleteClick = { deletedItems.add(it.entity.id) },
        )

        val intercepted = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_INTERCEPTED,
                senderDisplay = "+7 ••• •• 67",
                senderRaw = "+79991234567",
                decision = SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY.name,
                body = "Code 123456",
                receivedAt = now,
            ),
            maskSendersInLog = true,
        )
        val interceptedEmptyBody = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_EMPTY_BODY,
                senderDisplay = "+7 ••• •• 67",
                senderRaw = "+79991234567",
                decision = SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY.name,
                body = "",
                receivedAt = now,
            ),
            maskSendersInLog = false,
        )
        val silenced = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_SILENCED,
                senderDisplay = "Promo",
                senderRaw = "Promo",
                decision = SmsDeliveryPolicy.Delivery.STORE_WITHOUT_ALERT.name,
                body = null,
                receivedAt = now,
            ),
            maskSendersInLog = true,
        )
        val discarded = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_DISCARDED,
                senderDisplay = "",
                senderRaw = "",
                decision = SmsDeliveryPolicy.Delivery.DISCARD.name,
                body = null,
                receivedAt = 0L,
            ),
            maskSendersInLog = true,
        )
        val restored = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_RESTORED,
                senderDisplay = "+7 ••• •• 00",
                senderRaw = "+79990000000",
                decision = SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY.name,
                body = "Restored text",
                receivedAt = now,
                isRestored = true,
            ),
            maskSendersInLog = true,
        )

        adapter.submitList(listOf(intercepted, interceptedEmptyBody, silenced, discarded, restored))
        shadowOf(activity.mainLooper).idle()

        assertEquals(ITEMS_COUNT, adapter.itemCount)
        assertEquals(ID_INTERCEPTED, adapter.getItemAt(0)?.entity?.id)
        assertNull(adapter.getItemAt(-1))
        assertNull(adapter.getItemAt(ITEMS_COUNT))

        val holder = adapter.onCreateViewHolder(parent, 0)

        // 0: INTERCEPTED with masked sender and body preview
        adapter.onBindViewHolder(holder, 0)
        assertBoundRow(
            holder = holder,
            expectedBadge = activity.getString(R.string.ab_log_badge_intercepted),
            expectedBadgeColor = ContextCompat.getColor(activity, R.color.ab_status_intercepted),
            expectedSender = "+7 ••• •• 67",
            expectedText = "Code 123456",
        )
        holder.itemView.performClick()
        holder.itemView.findViewById<View>(R.id.btnDeleteLogItem).performClick()
        assertEquals(listOf(ID_INTERCEPTED), clickedItems)
        assertEquals(listOf(ID_INTERCEPTED), deletedItems)

        // 1: INTERCEPTED with full sender and empty body fallback
        adapter.onBindViewHolder(holder, 1)
        assertBoundRow(
            holder = holder,
            expectedBadge = activity.getString(R.string.ab_log_badge_intercepted),
            expectedBadgeColor = ContextCompat.getColor(activity, R.color.ab_status_intercepted),
            expectedSender = "+79991234567",
            expectedText = activity.getString(R.string.ab_empty_sms),
        )

        // 2: SILENCED
        adapter.onBindViewHolder(holder, INDEX_SILENCED)
        assertBoundRow(
            holder = holder,
            expectedBadge = activity.getString(R.string.ab_log_badge_silenced),
            expectedBadgeColor = ContextCompat.getColor(activity, R.color.ab_status_silenced),
            expectedSender = "Promo",
            expectedText = activity.getString(R.string.ab_log_silenced),
        )

        // 3: DISCARDED with unknown sender and empty time
        adapter.onBindViewHolder(holder, INDEX_DISCARDED)
        assertBoundRow(
            holder = holder,
            expectedBadge = activity.getString(R.string.ab_log_badge_discarded),
            expectedBadgeColor = ContextCompat.getColor(activity, R.color.ab_status_discarded),
            expectedSender = activity.getString(R.string.ab_unknown_sender),
            expectedText = activity.getString(R.string.ab_log_discarded),
        )
        assertEquals(View.GONE, holder.itemView.findViewById<View>(R.id.tvLogTime).visibility)

        // 4: RESTORED
        adapter.onBindViewHolder(holder, INDEX_RESTORED)
        assertBoundRow(
            holder = holder,
            expectedBadge = activity.getString(R.string.ab_log_badge_restored),
            expectedBadgeColor = ContextCompat.getColor(activity, R.color.ab_status_restored),
            expectedSender = "+7 ••• •• 00",
            expectedText = "Restored text",
        )
    }

    @Test
    fun emptyLogAdapterTogglesVisibilityAndDistinguishesEmptyMessages() {
        val activity = createHostActivity()
        val parent = FrameLayout(activity)
        val adapter = EmptyLogAdapter()

        adapter.submitState(isListEmpty = false, hasAnyLogEntries = true)
        assertEquals(0, adapter.itemCount)
        assertEquals(EmptyLogState.HIDDEN, adapter.currentState)

        adapter.submitState(isListEmpty = true, hasAnyLogEntries = false)
        assertEquals(1, adapter.itemCount)
        assertEquals(EmptyLogState.NO_EVENTS_YET, adapter.currentState)

        val holder = adapter.onCreateViewHolder(parent, 0)
        adapter.onBindViewHolder(holder, 0)
        val messageView = holder.itemView.findViewById<TextView>(R.id.tvEmptyLogMessage)
        assertEquals(activity.getString(R.string.ab_empty_log), messageView.text.toString())

        adapter.submitState(isListEmpty = true, hasAnyLogEntries = true)
        assertEquals(1, adapter.itemCount)
        assertEquals(EmptyLogState.NO_MATCHES, adapter.currentState)
        adapter.onBindViewHolder(holder, 0)
        assertEquals(activity.getString(R.string.ab_senders_no_matches), messageView.text.toString())

        adapter.submitState(isListEmpty = false, hasAnyLogEntries = true)
        assertEquals(0, adapter.itemCount)
        assertEquals(EmptyLogState.HIDDEN, adapter.currentState)
    }

    @Test
    fun deliveryModeBottomSheetHighlightsSelectionAndEmitsFragmentResult() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager
        var selectedMode: SmsDeliveryPolicy.Mode? = null
        fm.setFragmentResultListener(DeliveryModeBottomSheet.REQUEST_KEY, activity) { _, bundle ->
            selectedMode = DeliveryModeBottomSheet.parseResultMode(bundle)
        }

        DeliveryModeBottomSheet.show(fm, SmsDeliveryPolicy.Mode.DISCARD_BLOCKED)
        fm.executePendingTransactions()

        val sheet = fm.findFragmentByTag(DeliveryModeBottomSheet.TAG) as? DeliveryModeBottomSheet
        assertNotNull(sheet)
        val root = requireNotNull(sheet?.view)

        assertFalse(root.findViewById<MaterialRadioButton>(R.id.optionSilentRadio).isChecked)
        assertTrue(root.findViewById<MaterialRadioButton>(R.id.optionDiscardBlockedRadio).isChecked)
        assertFalse(root.findViewById<MaterialRadioButton>(R.id.optionDiscardOutsideRadio).isChecked)

        root.findViewById<MaterialCardView>(R.id.optionDiscardOutsideCard).performClick()
        fm.executePendingTransactions()

        assertEquals(SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST, selectedMode)
        assertNull(fm.findFragmentByTag(DeliveryModeBottomSheet.TAG))
    }

    @Test
    fun logItemDetailBottomSheetSupportsMaskToggleCopyAndAdaptiveActions() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager
        val dispatchedActions = mutableListOf<LogDetailResult>()
        fm.setFragmentResultListener(LogItemDetailBottomSheet.REQUEST_KEY, activity) { _, bundle ->
            LogItemDetailBottomSheet.parseResult(bundle)?.let(dispatchedActions::add)
        }

        val intercepted = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_INTERCEPTED,
                senderDisplay = "+7 ••• •• 67",
                senderRaw = "+79991234567",
                decision = SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY.name,
                body = "One-time code 987654",
                subject = "Bank Alert",
                receivedAt = System.currentTimeMillis(),
            ),
            maskSendersInLog = true,
        )

        LogItemDetailBottomSheet.show(fm, intercepted, maskSendersInLog = true)
        fm.executePendingTransactions()

        val sheet = requireNotNull(
            fm.findFragmentByTag(LogItemDetailBottomSheet.TAG) as? LogItemDetailBottomSheet,
        )
        val root = requireNotNull(sheet.view)

        val senderView = root.findViewById<TextView>(R.id.tvLogDetailSender)
        val toggleSenderBtn = root.findViewById<ImageButton>(R.id.btnLogDetailToggleSender)
        val subjectGroup = root.findViewById<View>(R.id.logDetailSubjectGroup)
        val bodyView = root.findViewById<TextView>(R.id.tvLogDetailBody)
        val restoreBtn = root.findViewById<View>(R.id.btnLogDetailRestore)
        val allowBtn = root.findViewById<View>(R.id.btnLogDetailAllowSender)
        val copyBtn = root.findViewById<View>(R.id.btnLogDetailCopy)
        val deleteBtn = root.findViewById<View>(R.id.btnLogDetailDelete)

        assertEquals("+7 ••• •• 67", senderView.text.toString())
        assertEquals(View.VISIBLE, toggleSenderBtn.visibility)
        assertEquals(View.VISIBLE, subjectGroup.visibility)
        assertEquals("One-time code 987654", bodyView.text.toString())
        assertTrue(bodyView.isTextSelectable)
        assertEquals(View.VISIBLE, restoreBtn.visibility)
        assertTrue(restoreBtn.isEnabled)
        assertEquals(View.VISIBLE, allowBtn.visibility)
        assertEquals(View.VISIBLE, copyBtn.visibility)
        assertEquals(View.VISIBLE, deleteBtn.visibility)

        // Toggle masked -> full sender
        toggleSenderBtn.performClick()
        assertEquals("+79991234567", senderView.text.toString())

        // Copy body to clipboard
        copyBtn.performClick()
        val clipboard = activity.getSystemService(ClipboardManager::class.java)
        assertEquals("One-time code 987654", clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(
            activity.getString(R.string.ab_log_detail_text_copied),
            ShadowToast.getTextOfLatestToast(),
        )

        // Restore disables button while in progress and emits RESTORE
        restoreBtn.performClick()
        assertFalse(restoreBtn.isEnabled)
        allowBtn.performClick()
        deleteBtn.performClick()
        fm.executePendingTransactions()

        assertEquals(
            listOf(LogDetailAction.RESTORE, LogDetailAction.ALLOW_SENDER, LogDetailAction.DELETE),
            dispatchedActions.map { it.action },
        )
        assertNull(fm.findFragmentByTag(LogItemDetailBottomSheet.TAG))
    }

    @Test
    fun logItemDetailBottomSheetHidesUnavailableActionsForDiscardedUnknownSender() {
        val activity = createHostActivity()
        val fm = activity.supportFragmentManager

        val discardedUnknown = DashboardStateReducer.toLogItemUiModel(
            entry = sampleEntity(
                id = ID_DISCARDED,
                senderDisplay = "",
                senderRaw = "",
                decision = SmsDeliveryPolicy.Delivery.DISCARD.name,
                body = null,
                subject = "",
                receivedAt = System.currentTimeMillis(),
            ),
            maskSendersInLog = true,
        )

        LogItemDetailBottomSheet.show(fm, discardedUnknown, maskSendersInLog = true)
        fm.executePendingTransactions()

        val sheet = requireNotNull(
            fm.findFragmentByTag(LogItemDetailBottomSheet.TAG) as? LogItemDetailBottomSheet,
        )
        val root = requireNotNull(sheet.view)

        assertEquals(
            activity.getString(R.string.ab_unknown_sender),
            root.findViewById<TextView>(R.id.tvLogDetailSender).text.toString(),
        )
        assertEquals(View.GONE, root.findViewById<View>(R.id.btnLogDetailToggleSender).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.logDetailSubjectGroup).visibility)
        assertEquals(
            activity.getString(R.string.ab_log_discarded),
            root.findViewById<TextView>(R.id.tvLogDetailBody).text.toString(),
        )
        assertEquals(View.GONE, root.findViewById<View>(R.id.btnLogDetailRestore).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.btnLogDetailAllowSender).visibility)
        assertEquals(View.GONE, root.findViewById<View>(R.id.btnLogDetailCopy).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.btnLogDetailDelete).visibility)
    }

    private fun assertBoundRow(
        holder: FilterLogAdapter.LogViewHolder,
        expectedBadge: String,
        expectedBadgeColor: Int,
        expectedSender: String,
        expectedText: String,
    ) {
        val badgeView = holder.itemView.findViewById<TextView>(R.id.tvLogStatusBadge)
        val senderView = holder.itemView.findViewById<TextView>(R.id.tvLogSender)
        val textView = holder.itemView.findViewById<TextView>(R.id.tvLogText)
        assertEquals(expectedBadge, badgeView.text.toString())
        assertEquals(expectedBadgeColor, badgeView.currentTextColor)
        assertEquals(expectedSender, senderView.text.toString())
        assertEquals(expectedText, textView.text.toString())
    }

    private fun sampleEntity(
        id: Long,
        senderDisplay: String,
        senderRaw: String,
        decision: String,
        body: String?,
        subject: String = "",
        receivedAt: Long,
        isRestored: Boolean = false,
    ): FilterLogEntity = FilterLogEntity(
        id = id,
        entryUuid = "uuid-$id",
        senderDisplay = senderDisplay,
        senderRaw = senderRaw,
        decision = decision,
        body = body,
        subject = subject,
        receivedAt = receivedAt,
        isRestored = isRestored,
    )

    private fun createHostActivity(): AppCompatActivity {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_AntiBomber)
        return controller.setup().get()
    }

    companion object {
        private const val NEGATIVE_MILLIS = 500L
        private const val PAST_DAYS_OFFSET = 3L
        private const val ID_INTERCEPTED = 10L
        private const val ID_EMPTY_BODY = 11L
        private const val ID_SILENCED = 12L
        private const val ID_DISCARDED = 13L
        private const val ID_RESTORED = 14L
        private const val ITEMS_COUNT = 5
        private const val INDEX_SILENCED = 2
        private const val INDEX_DISCARDED = 3
        private const val INDEX_RESTORED = 4
    }
}
