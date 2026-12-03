package com.defense.antibomber.ui.lists

import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SenderListsActivity
import com.defense.antibomber.data.AntiBomberDatabase
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.SenderListType
import com.defense.antibomber.security.AppLockHelper
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.runBlocking
import org.fossify.commons.activities.AppLockActivity
import org.fossify.commons.extensions.appLockManager
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.helpers.AppLockManager
import org.fossify.commons.helpers.REQUEST_APP_UNLOCK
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
class SenderListsActivityTest {

    private lateinit var context: Context
    private var previousNightMode: Int = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousNightMode = AppCompatDelegate.getDefaultNightMode()
        ShadowDialog.reset()
        resetAppLockState()
        resetSingletons()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        AppCompatDelegate.setDefaultNightMode(previousNightMode)
        ShadowDialog.reset()
        resetAppLockState()
        resetSingletons()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun launchesAppLockWhenProtectionEnabledAndLocked() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.appLockManager.lock()
        assertTrue(AppLockHelper.isLocked(context))

        val controller = Robolectric.buildActivity(SenderListsActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()

        val startedForResult = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Expected AppLockActivity launch when locked", startedForResult)
        assertEquals(
            AppLockActivity::class.java.name,
            startedForResult.intent.component?.className,
        )
        assertEquals(REQUEST_APP_UNLOCK, startedForResult.requestCode)

        controller.pause().stop().destroy()
    }

    @Test
    fun unlockedActivityRendersToolbarMenuLiveTabCountersConcatAdapterAndIdempotentInsets() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.appLockManager.unlock()
        assertFalse(AppLockHelper.isLocked(context))

        val repository = AntiBomberRepository.getInstance(context)
        runBlocking {
            repository.addSenders(SenderListType.ALLOW, "8 (999) 123-45-67\nSber")
            repository.addSenders(SenderListType.BLOCK, "+79990001122")
        }

        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        val activity = controller.get()
        val tabs = activity.findViewById<TabLayout>(R.id.senderListTabs)
        val expectedAllowTitle = activity.getString(
            R.string.ab_sender_tab_count,
            activity.getString(R.string.ab_allow_list),
            2,
        )
        val expectedBlockTitle = activity.getString(
            R.string.ab_sender_tab_count,
            activity.getString(R.string.ab_block_list),
            1,
        )
        waitForMainCondition("Expected Room counts to propagate to TabLayout") {
            tabs.getTabAt(0)?.text?.toString() == expectedAllowTitle &&
                tabs.getTabAt(1)?.text?.toString() == expectedBlockTitle
        }

        assertNull(shadowOf(activity).nextStartedActivityForResult)

        val toolbar = activity.findViewById<MaterialToolbar>(R.id.senderListsToolbar)
        assertNotNull(toolbar)
        assertEquals(activity.getString(R.string.ab_sender_lists), toolbar.title.toString())
        assertNotNull(toolbar.menu.findItem(R.id.actionExportSenders))
        assertNotNull(toolbar.menu.findItem(R.id.actionImportSenders))

        val recycler = activity.findViewById<RecyclerView>(R.id.senderListsRecycler)
        assertNotNull(recycler)
        val concatAdapter = recycler.adapter as? ConcatAdapter
        assertNotNull("Expected ConcatAdapter on senderListsRecycler", concatAdapter)
        val adapters = requireNotNull(concatAdapter).adapters
        assertEquals(EXPECTED_CONCAT_ADAPTER_COUNT, adapters.size)
        assertTrue(adapters[0] is SenderListControlsAdapter)
        assertTrue(adapters[1] is SenderEntriesAdapter)
        assertTrue(adapters[2] is SenderEmptyAdapter)
        waitForMainCondition("Expected 2 allow-list entries in SenderEntriesAdapter") {
            (adapters[1] as SenderEntriesAdapter).itemCount == 2
        }

        val appBar = activity.findViewById<AppBarLayout>(R.id.senderListsAppBar)
        val initialAppBarTop = appBar.paddingTop
        val initialAppBarBottom = appBar.paddingBottom
        val initialRecyclerTop = recycler.paddingTop
        val initialRecyclerBottom = recycler.paddingBottom

        val insets = WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.systemBars(),
                Insets.of(INSET_LEFT, INSET_TOP, INSET_RIGHT, INSET_BOTTOM),
            )
            .setInsets(
                WindowInsetsCompat.Type.ime(),
                Insets.of(0, 0, 0, INSET_IME_BOTTOM),
            )
            .build()

        ViewCompat.dispatchApplyWindowInsets(appBar, insets)
        ViewCompat.dispatchApplyWindowInsets(appBar, insets)
        assertEquals(initialAppBarTop + INSET_TOP, appBar.paddingTop)
        assertEquals(initialAppBarBottom, appBar.paddingBottom)

        ViewCompat.dispatchApplyWindowInsets(recycler, insets)
        ViewCompat.dispatchApplyWindowInsets(recycler, insets)
        assertEquals(initialRecyclerTop, recycler.paddingTop)
        assertEquals(initialRecyclerBottom + INSET_IME_BOTTOM, recycler.paddingBottom)

        controller.pause().stop().destroy()
    }

    @Test
    fun switchingToBlockTabSurvivesRecreateInLightTheme() {
        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        val original = controller.get()
        val originalTabs = original.findViewById<TabLayout>(R.id.senderListTabs)
        assertEquals(0, originalTabs.selectedTabPosition)

        originalTabs.getTabAt(1)?.select()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, originalTabs.selectedTabPosition)

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreated = controller.get()
        assertFalse(recreated.isFinishing)
        val recreatedTabs = recreated.findViewById<TabLayout>(R.id.senderListTabs)
        assertEquals(1, recreatedTabs.selectedTabPosition)
        assertTrue(recreated.findViewById<RecyclerView>(R.id.senderListsRecycler).adapter is ConcatAdapter)

        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "night")
    fun switchingToBlockTabSurvivesRecreateInDarkTheme() {
        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        val original = controller.get()
        assertEquals(DARK_BG_COLOR, ContextCompat.getColor(original, R.color.ab_background))
        original.findViewById<TabLayout>(R.id.senderListTabs).getTabAt(1)?.select()
        shadowOf(Looper.getMainLooper()).idle()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreated = controller.get()
        assertFalse(recreated.isFinishing)
        assertEquals(DARK_BG_COLOR, ContextCompat.getColor(recreated, R.color.ab_background))
        assertEquals(1, recreated.findViewById<TabLayout>(R.id.senderListTabs).selectedTabPosition)

        controller.pause().stop().destroy()
    }

    @Test
    fun deleteFromCardShowsUndoSnackbarAndUndoRestoresEntryAndTabCount() {
        val repository = AntiBomberRepository.getInstance(context)
        runBlocking {
            repository.addSenders(SenderListType.ALLOW, "Sber")
        }

        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        val activity = controller.get()
        val tabs = activity.findViewById<TabLayout>(R.id.senderListTabs)
        val recycler = activity.findViewById<RecyclerView>(R.id.senderListsRecycler)
        val entriesAdapter = (recycler.adapter as ConcatAdapter).adapters[1] as SenderEntriesAdapter

        val allowOneTitle = activity.getString(
            R.string.ab_sender_tab_count,
            activity.getString(R.string.ab_allow_list),
            1,
        )
        val allowZeroTitle = activity.getString(
            R.string.ab_sender_tab_count,
            activity.getString(R.string.ab_allow_list),
            0,
        )
        waitForMainCondition("Expected initial entry in RecyclerView and Allow tab count 1") {
            entriesAdapter.itemCount == 1 && tabs.getTabAt(0)?.text?.toString() == allowOneTitle
        }

        layoutRecycler(recycler)
        val entryHolder = recycler.findViewHolderForAdapterPosition(1)
        assertNotNull("Expected SenderEntryViewHolder at concat position 1", entryHolder)
        val deleteButton = requireNotNull(entryHolder).itemView.findViewById<View>(R.id.btnDeleteSender)
        deleteButton.performClick()

        val root = activity.findViewById<View>(R.id.senderListsRoot)
        waitForMainCondition("Expected entry deleted and Undo Snackbar shown") {
            entriesAdapter.itemCount == 0 &&
                tabs.getTabAt(0)?.text?.toString() == allowZeroTitle &&
                root.findViewById<Button>(com.google.android.material.R.id.snackbar_action) != null
        }

        val snackbarText = root.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
        val undoButton = root.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
        assertEquals(activity.getString(R.string.ab_sender_deleted), snackbarText.text.toString())
        assertEquals(activity.getString(R.string.ab_action_undo), undoButton.text.toString())

        undoButton.performClick()

        waitForMainCondition("Expected Undo to restore entry and Allow tab count 1") {
            entriesAdapter.itemCount == 1 && tabs.getTabAt(0)?.text?.toString() == allowOneTitle
        }

        controller.pause().stop().destroy()
    }

    @Test
    fun toolbarMenuOpensExportFormatDialogAndLaunchesImportDocumentPicker() {
        val controller = Robolectric.buildActivity(SenderListsActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        val activity = controller.get()
        val toolbar = activity.findViewById<MaterialToolbar>(R.id.senderListsToolbar)

        // Export opens format selection dialog and choosing JSON launches ACTION_CREATE_DOCUMENT
        toolbar.menu.performIdentifierAction(R.id.actionExportSenders, 0)
        shadowOf(Looper.getMainLooper()).idle()

        val exportDialog = ShadowDialog.getLatestDialog() as? AlertDialog
        assertNotNull("Expected export format AlertDialog", exportDialog)
        assertTrue(requireNotNull(exportDialog).isShowing)
        assertEquals(2, exportDialog.listView.adapter.count)

        shadowOf(exportDialog.listView).performItemClick(0)
        shadowOf(Looper.getMainLooper()).idle()

        val exportLaunch = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Expected ACTION_CREATE_DOCUMENT launch after selecting JSON", exportLaunch)
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, exportLaunch.intent.action)
        assertEquals(SenderBackupStorage.mimeType(SenderBackupFormat.JSON_ALL), exportLaunch.intent.type)

        // Import launches ACTION_OPEN_DOCUMENT directly
        toolbar.menu.performIdentifierAction(R.id.actionImportSenders, 0)
        shadowOf(Looper.getMainLooper()).idle()

        val importLaunch = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("Expected ACTION_OPEN_DOCUMENT launch for import menu item", importLaunch)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, importLaunch.intent.action)
        assertTrue(importLaunch.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", importLaunch.intent.type)
        assertArrayEquals(
            arrayOf("application/json", "text/plain", "application/octet-stream"),
            importLaunch.intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )

        controller.pause().stop().destroy()
    }

    private fun layoutRecycler(recycler: RecyclerView) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(RECYCLER_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(RECYCLER_HEIGHT_PX, View.MeasureSpec.EXACTLY)
        recycler.measure(widthSpec, heightSpec)
        recycler.layout(0, 0, RECYCLER_WIDTH_PX, RECYCLER_HEIGHT_PX)
    }

    private fun waitForMainCondition(
        failureMessage: String,
        timeoutMs: Long = WAIT_TIMEOUT_MS,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(POLL_INTERVAL_MS)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(failureMessage, condition())
    }

    private fun resetAppLockState() {
        context.baseConfig.isAppPasswordProtectionOn = false
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.baseConfig.appPasswordHash = ""
        context.appLockManager.unlock()
        val instanceField = AppLockManager::class.java.getDeclaredField("instance")
        instanceField.isAccessible = true
        instanceField.set(null, null)
    }

    private fun resetSingletons() {
        val repoField = AntiBomberRepository::class.java.getDeclaredField("instance")
        repoField.isAccessible = true
        repoField.set(null, null)

        val dbField = AntiBomberDatabase::class.java.getDeclaredField("instance")
        dbField.isAccessible = true
        (dbField.get(null) as? AntiBomberDatabase)?.close()
        dbField.set(null, null)
        context.deleteDatabase(AntiBomberDatabase.DATABASE_NAME)
    }

    companion object {
        private const val EXPECTED_CONCAT_ADAPTER_COUNT = 3
        private const val RECYCLER_WIDTH_PX = 1080
        private const val RECYCLER_HEIGHT_PX = 2400
        private const val INSET_LEFT = 4
        private const val INSET_TOP = 36
        private const val INSET_RIGHT = 6
        private const val INSET_BOTTOM = 48
        private const val INSET_IME_BOTTOM = 300
        private const val DARK_BG_COLOR = 0xFF121824.toInt()
        private const val WAIT_TIMEOUT_MS = 3_000L
        private const val POLL_INTERVAL_MS = 10L
    }
}
