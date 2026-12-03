package com.defense.antibomber.ui.dashboard

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.defense.antibomber.FilterLog
import com.defense.antibomber.MainActivity
import com.defense.antibomber.data.AntiBomberDatabase
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.data.LogFilter
import com.defense.antibomber.security.AppLockHelper
import com.defense.antibomber.updater.UpdateManager
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import org.fossify.commons.activities.AppLockActivity
import org.fossify.commons.extensions.appLockManager
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.helpers.AppLockManager
import org.fossify.commons.helpers.REQUEST_APP_UNLOCK
import org.fossify.messages.R
import org.junit.After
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "en")
class MainActivityTest {

    private lateinit var context: Context
    private var previousNightMode: Int = AppCompatDelegate.MODE_NIGHT_UNSPECIFIED

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousNightMode = AppCompatDelegate.getDefaultNightMode()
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
        resetAppLockState()
        resetSingletons()
        context.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun mainActivityLaunchesAppLockWhenProtectionEnabledAndLocked() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.baseConfig.lastUnlockTimestampMs = 0L
        context.appLockManager.lock()
        assertTrue(AppLockHelper.isLocked(context))

        val controller = Robolectric.buildActivity(MainActivity::class.java)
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
    fun unlockedMainActivityRendersToolbarConcatAdapterChecklistChipsEmptyStateAndInsets() {
        context.baseConfig.isAppPasswordProtectionOn = true
        context.appLockManager.unlock()
        assertFalse(AppLockHelper.isLocked(context))

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull(shadowOf(activity).nextStartedActivityForResult)

        val toolbar = activity.findViewById<MaterialToolbar>(R.id.dashboardToolbar)
        assertNotNull(toolbar)
        assertEquals(activity.getString(R.string.ab_app_name), toolbar.title.toString())

        val recycler = activity.findViewById<RecyclerView>(R.id.dashboardRecycler)
        assertNotNull(recycler)
        val concatAdapter = recycler.adapter as? ConcatAdapter
        assertNotNull("Expected ConcatAdapter on dashboardRecycler", concatAdapter)
        val adapters = requireNotNull(concatAdapter).adapters
        assertEquals(EXPECTED_CONCAT_ADAPTER_COUNT, adapters.size)
        assertTrue(adapters[0] is DashboardHeaderAdapter)
        assertTrue(adapters[1] is FilterLogAdapter)
        assertTrue(adapters[2] is EmptyLogAdapter)

        layoutRecycler(recycler)

        val headerHolder = recycler.findViewHolderForAdapterPosition(0)
        assertNotNull("Expected DashboardHeaderAdapter ViewHolder at position 0", headerHolder)
        val headerView = requireNotNull(headerHolder).itemView
        assertEquals(View.VISIBLE, headerView.findViewById<View>(R.id.onboardingCard).visibility)
        assertNotNull(headerView.findViewById<View>(R.id.stepDefaultSms))
        assertNotNull(headerView.findViewById<View>(R.id.stepContacts))
        assertNotNull(headerView.findViewById<View>(R.id.stepNotifications))
        assertNotNull(headerView.findViewById<View>(R.id.stepEnableShield))

        val chipGroup = headerView.findViewById<ChipGroup>(R.id.chipGroupLogFilter)
        assertEquals(EXPECTED_CHIP_COUNT, chipGroup.childCount)
        assertEquals(R.id.chipFilterAll, chipGroup.checkedChipId)

        val emptyHolder = recycler.findViewHolderForAdapterPosition(1)
        assertNotNull("Expected EmptyLogAdapter ViewHolder when log is empty", emptyHolder)
        val emptyMessage = requireNotNull(emptyHolder).itemView.findViewById<TextView>(R.id.tvEmptyLogMessage)
        assertEquals(activity.getString(R.string.ab_empty_log), emptyMessage.text.toString())

        val appBar = activity.findViewById<AppBarLayout>(R.id.dashboardAppBar)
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
    fun mainActivitySurvivesRecreateInLightConfiguration() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        val original = controller.get()
        assertNotNull(original.findViewById<MaterialToolbar>(R.id.dashboardToolbar))
        assertTrue(original.findViewById<RecyclerView>(R.id.dashboardRecycler).adapter is ConcatAdapter)

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreated = controller.get()
        assertFalse(recreated.isFinishing)
        assertNotNull(recreated.findViewById<MaterialToolbar>(R.id.dashboardToolbar))
        assertTrue(recreated.findViewById<RecyclerView>(R.id.dashboardRecycler).adapter is ConcatAdapter)

        controller.pause().stop().destroy()
    }

    @Test
    @Config(qualifiers = "night")
    fun mainActivityCreatesAndSurvivesRecreateInDarkConfiguration() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()

        val activity = controller.get()
        assertEquals(DARK_BG_COLOR, ContextCompat.getColor(activity, R.color.ab_background))
        assertNotNull(activity.findViewById<MaterialToolbar>(R.id.dashboardToolbar))
        assertTrue(activity.findViewById<RecyclerView>(R.id.dashboardRecycler).adapter is ConcatAdapter)

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        val recreated = controller.get()
        assertFalse(recreated.isFinishing)
        assertEquals(DARK_BG_COLOR, ContextCompat.getColor(recreated, R.color.ab_background))
        assertTrue(recreated.findViewById<RecyclerView>(R.id.dashboardRecycler).adapter is ConcatAdapter)

        controller.pause().stop().destroy()
    }

    @Test
    fun dashboardHeaderAdapterBindingDoesNotLoopCallbacksOrResetMatchingSearchText() {
        val host = Robolectric.buildActivity(AppCompatActivity::class.java).create().get()
        host.setTheme(R.style.Theme_AntiBomber)

        var shieldToggleCount = 0
        var keepToggleCount = 0
        var filterSelectCount = 0
        var searchChangeCount = 0

        val adapter = DashboardHeaderAdapter(
            appVersionName = "1.2.3",
            callbacks = DashboardHeaderCallbacks(
                onShieldToggled = { shieldToggleCount++ },
                onPrimarySmsAction = {},
                onOnboardingStepClick = {},
                onDeliveryModeClick = {},
                onKeepInterceptedToggled = { keepToggleCount++ },
                onSenderListsClick = {},
                onSenderCheckClick = {},
                onCheckUpdatesClick = {},
                onDiagnosticsClick = {},
                onThemeModeClick = {},
                onChangeDefaultSmsClick = {},
                onToggleMaskSendersClick = {},
                onClearLogClick = {},
                onFilterSelected = { filterSelectCount++ },
                onSearchQueryChanged = { searchChangeCount++ },
            ),
        )

        val holder = adapter.onCreateViewHolder(FrameLayout(host), 0)
        val firstState = DashboardUiState(
            hero = HeroShieldState(
                statusTone = HeroStatusTone.ACTIVE,
                isShieldEnabled = true,
                isDefaultSmsApp = true,
                descriptionKind = HeroDescriptionKind.ACTIVE_WITH_CONTACTS,
                showChangeDefaultSmsAction = true,
            ),
            deliveryMode = DeliveryModeOption.DISCARD_OUTSIDE_ALLOWLIST,
            keepIntercepted = true,
            showKeepIntercepted = true,
            selectedFilter = LogFilter.INTERCEPTED,
            searchQuery = "bank",
        )
        adapter.submitState(firstState)
        adapter.onBindViewHolder(holder, 0, mutableListOf("payload"))

        val searchInput = holder.itemView.findViewById<TextInputEditText>(R.id.historySearchInput)
        assertEquals("bank", searchInput.text?.toString())
        searchInput.setSelection(2)

        // Re-binding with the same search query must keep selection and not invoke callbacks.
        adapter.submitState(firstState.copy(maskSendersInLog = false))
        adapter.onBindViewHolder(holder, 0, mutableListOf("payload"))
        assertEquals(2, searchInput.selectionStart)
        assertEquals(0, shieldToggleCount)
        assertEquals(0, keepToggleCount)
        assertEquals(0, filterSelectCount)
        assertEquals(0, searchChangeCount)
    }

    private fun layoutRecycler(recycler: RecyclerView) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(RECYCLER_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(RECYCLER_HEIGHT_PX, View.MeasureSpec.EXACTLY)
        recycler.measure(widthSpec, heightSpec)
        recycler.layout(0, 0, RECYCLER_WIDTH_PX, RECYCLER_HEIGHT_PX)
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

        val updaterField = UpdateManager::class.java.getDeclaredField("instance")
        updaterField.isAccessible = true
        (updaterField.get(null) as? UpdateManager)?.cancel()
        updaterField.set(null, null)
    }

    companion object {
        private const val EXPECTED_CONCAT_ADAPTER_COUNT = 3
        private const val EXPECTED_CHIP_COUNT = 5
        private const val RECYCLER_WIDTH_PX = 1080
        private const val RECYCLER_HEIGHT_PX = 2400
        private const val INSET_LEFT = 4
        private const val INSET_TOP = 36
        private const val INSET_RIGHT = 6
        private const val INSET_BOTTOM = 48
        private const val INSET_IME_BOTTOM = 300
        private const val DARK_BG_COLOR = 0xFF121824.toInt()
    }
}
