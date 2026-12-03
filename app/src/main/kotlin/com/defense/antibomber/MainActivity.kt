package com.defense.antibomber

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.defense.antibomber.data.AntiBomberRepository
import com.defense.antibomber.security.AntiBomberActivity
import com.defense.antibomber.ui.dashboard.DashboardEvent
import com.defense.antibomber.ui.dashboard.DashboardHeaderAdapter
import com.defense.antibomber.ui.dashboard.DashboardHeaderCallbacks
import com.defense.antibomber.ui.dashboard.DashboardViewModel
import com.defense.antibomber.ui.dashboard.DashboardViewModelFactory
import com.defense.antibomber.ui.dashboard.DeliveryModeBottomSheet
import com.defense.antibomber.ui.dashboard.DiagnosticsUiController
import com.defense.antibomber.ui.dashboard.EmptyLogAdapter
import com.defense.antibomber.ui.dashboard.FilterLogAdapter
import com.defense.antibomber.ui.dashboard.LogDetailAction
import com.defense.antibomber.ui.dashboard.LogItemDetailBottomSheet
import com.defense.antibomber.ui.dashboard.ManagedPermission
import com.defense.antibomber.ui.dashboard.OnboardingStepId
import com.defense.antibomber.ui.dashboard.PermissionPromptAction
import com.defense.antibomber.ui.dashboard.PermissionPromptPolicy
import com.defense.antibomber.ui.dashboard.SenderCheckDialog
import com.defense.antibomber.ui.dashboard.SystemEnvironment
import com.defense.antibomber.ui.dashboard.UpdateDialogController
import com.defense.antibomber.ui.theme.AntiBomberInsets
import com.defense.antibomber.ui.theme.AntiBomberTheme
import com.defense.antibomber.ui.theme.AntiBomberThemeMode
import com.defense.antibomber.ui.theme.enableAntiBomberEdgeToEdge
import com.defense.antibomber.updater.UpdateManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import org.fossify.messages.R
import org.fossify.messages.databinding.ActivityAntibomberBinding

class MainActivity : AntiBomberActivity() {

    private lateinit var binding: ActivityAntibomberBinding
    private lateinit var prefs: SharedPreferences
    private lateinit var permissionPolicy: PermissionPromptPolicy
    private lateinit var headerAdapter: DashboardHeaderAdapter
    private lateinit var logAdapter: FilterLogAdapter
    private lateinit var emptyAdapter: EmptyLogAdapter
    private lateinit var updateDialogController: UpdateDialogController
    private lateinit var diagnosticsUiController: DiagnosticsUiController
    private lateinit var systemActions: DashboardSystemActions

    private val viewModel: DashboardViewModel by viewModels {
        DashboardViewModelFactory(this)
    }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in WATCHED_PREF_KEYS) {
            viewModel.refreshSettings()
        }
    }

    private val smsRoleLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshEnvironment()
            ShieldTileService.requestSync(this)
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
            refreshEnvironment()
        }

    private val notificationsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionPolicy.onPermissionResult(
                    permission = ManagedPermission.POST_NOTIFICATIONS,
                    granted = granted,
                    shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        this,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ),
                )
            }
            refreshEnvironment()
        }

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            viewModel.onInstallPermissionReturned()
        }

    private val saveDiagnosticsLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument(DIAGNOSTICS_MIME_TYPE)) { uri ->
            if (uri != null) {
                diagnosticsUiController.writeReportToUri(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        AntiBomberTheme.applySaved(this)
        enableAntiBomberEdgeToEdge(this)
        super.onCreate(savedInstanceState)

        binding = ActivityAntibomberBinding.inflate(layoutInflater)
        setContentView(binding.root)
        AntiBomberInsets.applyTopBarInsets(binding.dashboardAppBar)
        AntiBomberInsets.applyBottomContentInsets(binding.dashboardRecycler, includeIme = true)

        prefs = getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE)
        permissionPolicy = PermissionPromptPolicy(prefs)
        systemActions = DashboardSystemActions(
            activity = this,
            permissionPolicy = permissionPolicy,
            smsRoleLauncher = smsRoleLauncher,
            contactsPermissionLauncher = contactsPermissionLauncher,
            notificationsPermissionLauncher = notificationsPermissionLauncher,
            onRefreshEnvironment = ::refreshEnvironment,
        )
        updateDialogController = UpdateDialogController(
            activity = this,
            onDownload = viewModel::downloadUpdate,
            onCancel = viewModel::cancelUpdate,
            onDismissState = viewModel::dismissUpdateState,
            onConsumeReadyToInstall = viewModel::consumeReadyToInstall,
            onRequestInstallPermission = { intent -> installPermissionLauncher.launch(intent) },
        )
        diagnosticsUiController = DiagnosticsUiController(
            activity = this,
            onLaunchSaveFile = { fileName -> saveDiagnosticsLauncher.launch(fileName) },
        )

        setupRecyclerView()
        observeViewModel()
    }

    override fun onResume() {
        super.onResume()
        refreshEnvironment()
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        viewModel.onInstallPermissionReturned()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onPause()
    }

    override fun onStop() {
        updateDialogController.dismissAll()
        diagnosticsUiController.dismiss()
        systemActions.dismissDialogs()
        super.onStop()
    }

    override fun onDestroy() {
        updateDialogController.dismissAll()
        diagnosticsUiController.dismiss()
        systemActions.dismissDialogs()
        super.onDestroy()
    }

    private fun setupRecyclerView() {
        headerAdapter = DashboardHeaderAdapter(
            appVersionName = UpdateManager.getCurrentVersionName(this),
            callbacks = DashboardHeaderCallbacks(
                onShieldToggled = viewModel::setShieldEnabled,
                onPrimarySmsAction = {
                    if (SmsAppRole.isHeld(this)) {
                        startActivity(Intent(this, org.fossify.messages.activities.MainActivity::class.java))
                    } else {
                        systemActions.requestSmsRole()
                    }
                },
                onOnboardingStepClick = { stepId ->
                    when (stepId) {
                        OnboardingStepId.DEFAULT_SMS_APP -> systemActions.requestSmsRole()
                        OnboardingStepId.CONTACTS_PERMISSION -> systemActions.requestContactsPermission()
                        OnboardingStepId.NOTIFICATIONS -> systemActions.requestNotificationsPermission()
                        OnboardingStepId.ENABLE_SHIELD -> viewModel.setShieldEnabled(true)
                    }
                },
                onDeliveryModeClick = {
                    DeliveryModeBottomSheet.show(supportFragmentManager, viewModel.uiState.value.deliveryMode.mode)
                },
                onKeepInterceptedToggled = viewModel::setKeepIntercepted,
                onSenderListsClick = { startActivity(Intent(this, SenderListsActivity::class.java)) },
                onSenderCheckClick = { SenderCheckDialog.show(supportFragmentManager) },
                onCheckUpdatesClick = viewModel::checkForUpdates,
                onDiagnosticsClick = { diagnosticsUiController.showExportOptions() },
                onThemeModeClick = {
                    systemActions.showThemeDialog(
                        currentMode = viewModel.uiState.value.themeMode,
                        onSelected = viewModel::selectThemeMode,
                    )
                },
                onChangeDefaultSmsClick = systemActions::openDefaultAppsSettings,
                onToggleMaskSendersClick = viewModel::toggleMaskSenders,
                onClearLogClick = { systemActions.showClearLogDialog(viewModel::clearLog) },
                onFilterSelected = viewModel::selectFilter,
                onSearchQueryChanged = viewModel::onSearchQueryChanged,
            ),
        )
        logAdapter = FilterLogAdapter(
            onItemClick = { item ->
                val state = viewModel.uiState.value
                LogItemDetailBottomSheet.show(
                    fragmentManager = supportFragmentManager,
                    item = item,
                    maskSendersInLog = state.maskSendersInLog,
                    isRestoringSms = state.isRestoringSms,
                )
            },
            onDeleteClick = { item -> viewModel.deleteLogItem(item.entity.id) },
        )
        emptyAdapter = EmptyLogAdapter()

        binding.dashboardRecycler.layoutManager = LinearLayoutManager(this)
        binding.dashboardRecycler.adapter = ConcatAdapter(headerAdapter, logAdapter, emptyAdapter)
        ItemTouchHelper(createLogSwipeCallback(logAdapter, viewModel::deleteLogItem))
            .attachToRecyclerView(binding.dashboardRecycler)
    }

    private fun observeViewModel() {
        supportFragmentManager.setFragmentResultListener(DeliveryModeBottomSheet.REQUEST_KEY, this) { _, bundle ->
            DeliveryModeBottomSheet.parseResultMode(bundle)?.let(viewModel::selectDeliveryMode)
        }
        supportFragmentManager.setFragmentResultListener(LogItemDetailBottomSheet.REQUEST_KEY, this) { _, bundle ->
            val result = LogItemDetailBottomSheet.parseResult(bundle) ?: return@setFragmentResultListener
            when (result.action) {
                LogDetailAction.RESTORE -> viewModel.restoreSms(result.entryUuid, SmsAppRole.isHeld(this))
                LogDetailAction.ALLOW_SENDER -> viewModel.addSenderToAllowList(result.senderRaw)
                LogDetailAction.DELETE -> viewModel.deleteLogItem(result.entityId)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.uiState.collect { state ->
                        headerAdapter.submitState(state)
                        logAdapter.submitList(state.logItems)
                        emptyAdapter.submitState(
                            isListEmpty = state.logItems.isEmpty(),
                            hasAnyLogEntries = state.hasAnyLogEntries,
                        )
                    }
                }
                launch {
                    viewModel.events.collect(::handleEvent)
                }
                launch {
                    viewModel.updateState.collect(updateDialogController::render)
                }
            }
        }
    }

    private fun handleEvent(event: DashboardEvent) {
        when (event) {
            is DashboardEvent.ShowUndoDelete -> {
                Snackbar.make(binding.antibomberRoot, R.string.ab_log_entry_deleted, Snackbar.LENGTH_LONG)
                    .setAction(R.string.ab_action_undo) { viewModel.undoDelete(event.deleted) }
                    .show()
            }
            is DashboardEvent.SmsRestoreResult -> {
                val sheet = supportFragmentManager.findFragmentByTag(LogItemDetailBottomSheet.TAG)
                    as? LogItemDetailBottomSheet
                val messageRes = when {
                    event.missingSmsRole -> {
                        sheet?.updateRestoreState(isRestoring = false)
                        R.string.ab_role_description
                    }
                    event.restored -> {
                        sheet?.updateRestoreState(isRestoring = false, isRestored = true)
                        R.string.ab_sms_restored
                    }
                    else -> {
                        sheet?.updateRestoreState(isRestoring = false)
                        R.string.ab_sms_restore_failed
                    }
                }
                Toast.makeText(this, messageRes, Toast.LENGTH_LONG).show()
            }
            is DashboardEvent.SenderAllowResult -> {
                val messageRes = if (event.added) R.string.ab_sender_allowed else R.string.ab_sender_duplicate
                Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
            }
            DashboardEvent.LogCleared -> {
                val sheet = supportFragmentManager.findFragmentByTag(LogItemDetailBottomSheet.TAG)
                    as? LogItemDetailBottomSheet
                sheet?.dismissAllowingStateLoss()
            }
            DashboardEvent.RequestTileSync -> ShieldTileService.requestSync(this)
        }
    }

    private fun refreshEnvironment() {
        val environment = systemActions.readEnvironment()
        permissionPolicy.syncEnvironment(environment)
        viewModel.refreshEnvironment(environment)
    }

    companion object {
        private const val DIAGNOSTICS_MIME_TYPE: String = "text/plain"

        private val WATCHED_PREF_KEYS: Set<String> = setOf(
            FilterLog.KEY_SHIELD_ENABLED,
            FilterLog.KEY_DELIVERY_MODE,
            FilterLog.KEY_KEEP_INTERCEPTED,
            FilterLog.KEY_ALLOW_CONTACTS,
            AntiBomberRepository.KEY_THEME_MODE,
            AntiBomberRepository.KEY_MASK_SENDERS_IN_LOG,
        )
    }
}

private class DashboardSystemActions(
    private val activity: MainActivity,
    private val permissionPolicy: PermissionPromptPolicy,
    private val smsRoleLauncher: ActivityResultLauncher<Intent>,
    private val contactsPermissionLauncher: ActivityResultLauncher<String>,
    private val notificationsPermissionLauncher: ActivityResultLauncher<String>,
    private val onRefreshEnvironment: () -> Unit,
) {
    private var activeDialog: AlertDialog? = null

    fun readEnvironment(): SystemEnvironment {
        val notifications = activity.getSystemService(NotificationManager::class.java)
        val hasContacts = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        val hasPostNotifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                activity,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        return SystemEnvironment(
            isDefaultSmsApp = SmsAppRole.isHeld(activity),
            hasContactsPermission = hasContacts,
            notificationsEnabled = notifications?.areNotificationsEnabled() == true,
            hasPostNotificationsPermission = hasPostNotifications,
            sdkInt = Build.VERSION.SDK_INT,
        )
    }

    fun requestSmsRole() {
        val requestIntent: Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = activity.getSystemService(RoleManager::class.java)
            if (roleManager == null || !roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                Toast.makeText(activity, R.string.ab_role_unavailable, Toast.LENGTH_LONG).show()
                openDefaultAppsSettings()
                return
            }
            roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT)
                .putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, activity.packageName)
        }
        try {
            smsRoleLauncher.launch(requestIntent)
        } catch (_: ActivityNotFoundException) {
            openDefaultAppsSettings()
        }
    }

    fun requestContactsPermission() {
        val granted = ContextCompat.checkSelfPermission(
            activity,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        val rationale = ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.READ_CONTACTS,
        )
        when (permissionPolicy.decideContactsAction(granted, rationale)) {
            PermissionPromptAction.REQUEST_RUNTIME ->
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            PermissionPromptAction.OPEN_APP_SETTINGS,
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS,
            -> openSettingsWithFallback(appDetailsIntent())
            PermissionPromptAction.ALREADY_GRANTED -> onRefreshEnvironment()
        }
    }

    fun requestNotificationsPermission() {
        val env = readEnvironment()
        val rationale = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        val action = permissionPolicy.decideNotificationsAction(
            sdkInt = env.sdkInt,
            notificationsEnabled = env.notificationsEnabled,
            hasPostNotificationsPermission = env.hasPostNotificationsPermission,
            shouldShowRationale = rationale,
        )
        when (action) {
            PermissionPromptAction.REQUEST_RUNTIME -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationsPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            PermissionPromptAction.OPEN_NOTIFICATION_SETTINGS -> openSettingsWithFallback(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
                appDetailsIntent(),
            )
            PermissionPromptAction.OPEN_APP_SETTINGS -> openSettingsWithFallback(appDetailsIntent())
            PermissionPromptAction.ALREADY_GRANTED -> onRefreshEnvironment()
        }
    }

    fun openDefaultAppsSettings() {
        openSettingsWithFallback(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    fun showClearLogDialog(onConfirm: () -> Unit) {
        dismissDialogs()
        activeDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_clear_log_title)
            .setMessage(R.string.ab_clear_log_description)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ab_clear_log) { _, _ -> onConfirm() }
            .show()
    }

    fun showThemeDialog(currentMode: AntiBomberThemeMode, onSelected: (AntiBomberThemeMode) -> Unit) {
        dismissDialogs()
        val labels = THEME_MODES.map { mode -> activity.getString(THEME_LABELS.getValue(mode)) }.toTypedArray()
        val selectedIndex = THEME_MODES.indexOf(currentMode).coerceAtLeast(0)
        activeDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ab_theme_title)
            .setSingleChoiceItems(labels, selectedIndex) { dialog, which ->
                THEME_MODES.getOrNull(which)?.let(onSelected)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun dismissDialogs() {
        activeDialog?.dismiss()
        activeDialog = null
    }

    private fun appDetailsIntent(): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts(PACKAGE_SCHEME, activity.packageName, null),
    )

    private fun openSettingsWithFallback(primary: Intent, secondary: Intent? = null) {
        val candidates = listOfNotNull(primary, secondary, Intent(Settings.ACTION_SETTINGS))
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

        private val THEME_MODES: List<AntiBomberThemeMode> = listOf(
            AntiBomberThemeMode.SYSTEM,
            AntiBomberThemeMode.LIGHT,
            AntiBomberThemeMode.DARK,
        )

        private val THEME_LABELS: Map<AntiBomberThemeMode, Int> = mapOf(
            AntiBomberThemeMode.SYSTEM to R.string.ab_theme_system,
            AntiBomberThemeMode.LIGHT to R.string.ab_theme_light,
            AntiBomberThemeMode.DARK to R.string.ab_theme_dark,
        )
    }
}

private fun createLogSwipeCallback(
    logAdapter: FilterLogAdapter,
    onDeleteItem: (Long) -> Unit,
): ItemTouchHelper.Callback = object : ItemTouchHelper.Callback() {
    override fun getMovementFlags(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
    ): Int {
        if (viewHolder !is FilterLogAdapter.LogViewHolder) return 0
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
        val item = logAdapter.getItemAt(position) ?: return
        onDeleteItem(item.entity.id)
    }
}
