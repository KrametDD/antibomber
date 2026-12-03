package com.defense.antibomber.data

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.provider.ContactsContract.PhoneLookup
import android.util.Log
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.SmsDeliveryPolicy.ContactStatus
import com.defense.antibomber.domain.PhoneNormalizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

@Suppress("TooManyFunctions")
class AntiBomberRepository(
    context: Context,
    private val database: AntiBomberDatabase,
    private val prefs: SharedPreferences,
    private val inboxRestorer: SmsInboxRestorer,
    private val defaultRegion: String = PhoneNormalizer.resolveRegion(context),
    maxLogEntries: Int = DEFAULT_MAX_LOG_ENTRIES,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultContactLookup: (String) -> ContactStatus = { address ->
        lookupContactStatus(context.applicationContext ?: context, address)
    },
) {
    private val maxLogEntries: Int = maxLogEntries.coerceAtLeast(MIN_LOG_ENTRIES)
    private val filterLogDao: FilterLogDao = database.filterLogDao()
    private val senderRuleDao: SenderRuleDao = database.senderRuleDao()
    private val migrator: LegacyV28Migrator = LegacyV28Migrator(database, prefs, defaultRegion, clock)
    private val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val migrationLock = Any()
    private val cacheLock = Any()
    private val countLock = Any()
    private val restoreLock = Any()

    @Volatile
    private var senderCache: SenderCache? = null
    private val blockedCountFlow = MutableStateFlow(prefs.getInt(KEY_BLOCKED_COUNT, 0).coerceAtLeast(0))

    fun isShieldEnabled(): Boolean = prefs.getBoolean(FilterLog.KEY_SHIELD_ENABLED, false)

    fun setShieldEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(FilterLog.KEY_SHIELD_ENABLED, enabled).apply()
    }

    fun getDeliveryMode(): SmsDeliveryPolicy.Mode {
        return SmsDeliveryPolicy.readMode(prefs.getString(FilterLog.KEY_DELIVERY_MODE, null))
    }

    fun setDeliveryMode(mode: SmsDeliveryPolicy.Mode) {
        prefs.edit().putString(FilterLog.KEY_DELIVERY_MODE, mode.name).apply()
    }

    fun isKeepIntercepted(): Boolean {
        val storedMode = prefs.getString(FilterLog.KEY_DELIVERY_MODE, null)
        return prefs.getBoolean(
            FilterLog.KEY_KEEP_INTERCEPTED,
            SmsDeliveryPolicy.isLegacyHistoryMode(storedMode),
        )
    }

    fun setKeepIntercepted(keep: Boolean) {
        prefs.edit().putBoolean(FilterLog.KEY_KEEP_INTERCEPTED, keep).apply()
    }

    fun isAllowPhonebook(): Boolean = prefs.getBoolean(FilterLog.KEY_ALLOW_CONTACTS, true)

    fun setAllowPhonebook(allow: Boolean) {
        prefs.edit().putBoolean(FilterLog.KEY_ALLOW_CONTACTS, allow).apply()
    }

    fun getThemeMode(): String {
        return prefs.getString(KEY_THEME_MODE, THEME_MODE_SYSTEM) ?: THEME_MODE_SYSTEM
    }

    fun setThemeMode(mode: String) {
        prefs.edit().putString(KEY_THEME_MODE, mode).apply()
    }

    fun isMaskSendersInLog(): Boolean = prefs.getBoolean(KEY_MASK_SENDERS_IN_LOG, true)

    fun setMaskSendersInLog(mask: Boolean) {
        prefs.edit().putBoolean(KEY_MASK_SENDERS_IN_LOG, mask).apply()
    }

    fun ensureMigrated() {
        if (prefs.getBoolean(KEY_MIGRATED_TO_ROOM_V1, false)) return
        synchronized(migrationLock) {
            if (prefs.getBoolean(KEY_MIGRATED_TO_ROOM_V1, false)) return
            if (migrator.migrate()) {
                invalidateSenderCache()
            }
        }
    }

    fun evaluateIncoming(address: String): SmsDeliveryPolicy.Decision {
        return evaluateIncoming(address) { defaultContactLookup(address) }
    }

    fun evaluateIncoming(
        address: String,
        contactLookup: () -> ContactStatus,
    ): SmsDeliveryPolicy.Decision {
        if (!isShieldEnabled()) {
            return SmsDeliveryPolicy.Decision(
                SmsDeliveryPolicy.Delivery.NORMAL,
                SmsDeliveryPolicy.Reason.SHIELD_OFF,
            )
        }
        val cache = getSenderCache()
        val allowPhonebook = isAllowPhonebook()
        return SmsDeliveryPolicy.evaluate(
            true,
            getDeliveryMode(),
            isKeepIntercepted(),
            cache.allowSet,
            cache.blockSet,
            address,
            defaultRegion,
        ) {
            if (!allowPhonebook) ContactStatus.NOT_FOUND else contactLookup()
        }
    }

    fun hasAllowListEntries(): Boolean = getSenderCache().allowSet.isNotEmpty()

    @JvmOverloads
    fun recordEvent(
        senderRaw: String?,
        decision: SmsDeliveryPolicy.Delivery,
        reason: SmsDeliveryPolicy.Reason? = null,
        receivedAt: Long = clock.millis(),
        subscriptionId: Int = DEFAULT_SUBSCRIPTION_ID,
    ): Boolean {
        return insertLogEntry(
            senderRaw = senderRaw,
            decision = decision,
            reason = reason,
            body = null,
            subject = "",
            receivedAt = receivedAt,
            subscriptionId = subscriptionId,
        )
    }

    @JvmOverloads
    fun storeIntercepted(
        senderRaw: String?,
        body: String,
        subject: String? = "",
        receivedAt: Long = clock.millis(),
        subscriptionId: Int = DEFAULT_SUBSCRIPTION_ID,
        reason: SmsDeliveryPolicy.Reason? = null,
    ): Boolean {
        return insertLogEntry(
            senderRaw = senderRaw,
            decision = SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY,
            reason = reason,
            body = body,
            subject = subject,
            receivedAt = receivedAt,
            subscriptionId = subscriptionId,
        )
    }

    fun restoreToInbox(entryUuid: String): Boolean {
        ensureMigrated()
        if (entryUuid.isBlank()) return false

        return synchronized(restoreLock) {
            runCatching {
                restoreEntryLocked(entryUuid)
            }.onFailure { error ->
                Log.w(TAG, "Failed to restore intercepted SMS $entryUuid to inbox", error)
            }.getOrDefault(false)
        }
    }

    suspend fun restoreToInboxSuspend(entryUuid: String): Boolean = withContext(ioDispatcher) {
        restoreToInbox(entryUuid)
    }

    fun observeLog(
        filter: LogFilter = LogFilter.ALL,
        query: String = "",
    ): Flow<List<FilterLogEntity>> = flow {
        withContext(ioDispatcher) {
            ensureMigrated()
        }
        emitAll(
            filterLogDao.observeAll().map { entries ->
                entries.filter { entry ->
                    matchesLogFilter(entry, filter) &&
                        PhoneNormalizer.matchesSearch(query, entry.senderRaw, entry.senderDisplay, entry.body)
                }
            },
        )
    }.flowOn(ioDispatcher)

    fun observeStats(): Flow<FilterStats> = flow {
        withContext(ioDispatcher) {
            ensureMigrated()
        }
        emitAll(
            combine(filterLogDao.observeAll(), blockedCountFlow) { entries, _ ->
                val startOfDayMillis = LocalDate.now(clock)
                    .atStartOfDay(clock.zone)
                    .toInstant()
                    .toEpochMilli()
                val blockedCountPref = prefs.getInt(KEY_BLOCKED_COUNT, 0).coerceAtLeast(0)
                FilterStats(
                    todayCount = entries.count { it.receivedAt >= startOfDayMillis },
                    totalCount = maxOf(entries.size, blockedCountPref),
                    interceptedCount = entries.count { it.body != null && !it.isRestored },
                )
            },
        )
    }.flowOn(ioDispatcher)

    suspend fun deleteLogItem(id: Long): FilterLogEntity? = withContext(ioDispatcher) {
        ensureMigrated()
        var removed: FilterLogEntity? = null
        database.runInTransaction {
            val existing = filterLogDao.getById(id)
            if (existing != null && filterLogDao.deleteById(id) > 0) {
                removed = existing
            }
        }
        removed
    }

    suspend fun restoreDeletedLogItem(item: FilterLogEntity) = withContext(ioDispatcher) {
        ensureMigrated()
        filterLogDao.insertIgnore(item)
    }

    suspend fun clearLog() = withContext(ioDispatcher) {
        ensureMigrated()
        filterLogDao.clearAll()
        synchronized(countLock) {
            prefs.edit()
                .putInt(KEY_BLOCKED_COUNT, 0)
                .putString(KEY_BLOCKED_LOG, "[]")
                .apply()
            blockedCountFlow.value = 0
        }
    }

    fun observeSenders(
        listType: SenderListType,
        query: String = "",
    ): Flow<List<SenderRuleEntity>> = flow {
        withContext(ioDispatcher) {
            ensureMigrated()
        }
        emitAll(
            senderRuleDao.observeByType(listType).map { rules ->
                if (query.isBlank()) {
                    rules
                } else {
                    rules.filter { rule ->
                        PhoneNormalizer.matchesSearch(query, rule.normalizedKey, rule.displayLabel)
                    }
                }
            },
        )
    }.flowOn(ioDispatcher)

    fun observeSenderCounts(): Flow<SenderCounts> = flow {
        withContext(ioDispatcher) {
            ensureMigrated()
        }
        emitAll(
            senderRuleDao.observeCounts().map { rows ->
                var allowCount = 0
                var blockCount = 0
                rows.forEach { row ->
                    when (row.listType) {
                        SenderListType.ALLOW -> allowCount = row.count
                        SenderListType.BLOCK -> blockCount = row.count
                    }
                }
                SenderCounts(allowCount = allowCount, blockCount = blockCount)
            },
        )
    }.flowOn(ioDispatcher)

    suspend fun addSenders(
        listType: SenderListType,
        rawInput: String,
    ): SenderImportResult = withContext(ioDispatcher) {
        ensureMigrated()
        val lines = LINE_BREAK_REGEX.split(rawInput)
        val result = insertRawSenders(listType, lines)
        if (result.added > 0) {
            invalidateSenderCache()
        }
        result
    }

    suspend fun addSenderRule(rule: SenderRuleEntity): Boolean = withContext(ioDispatcher) {
        ensureMigrated()
        val inserted = senderRuleDao.insertIgnore(rule) > 0L
        if (inserted) {
            invalidateSenderCache()
        }
        inserted
    }

    suspend fun updateSender(
        id: Long,
        newRawValue: String,
    ): UpdateSenderResult = withContext(ioDispatcher) {
        ensureMigrated()
        val normalized = PhoneNormalizer.normalize(newRawValue, defaultRegion)
        if (normalized.key.isEmpty()) return@withContext UpdateSenderResult.INVALID

        var result = UpdateSenderResult.NOT_FOUND
        database.runInTransaction {
            val existing = senderRuleDao.getById(id) ?: return@runInTransaction
            val conflict = senderRuleDao.findByTypeAndKey(existing.listType, normalized.key)
            if (conflict != null && conflict.id != existing.id) {
                result = UpdateSenderResult.DUPLICATE
                return@runInTransaction
            }
            val updated = existing.copy(
                normalizedKey = normalized.key,
                displayLabel = normalized.displayLabel,
                kind = normalized.kind,
            )
            result = if (senderRuleDao.update(updated) > 0) {
                UpdateSenderResult.UPDATED
            } else {
                UpdateSenderResult.NOT_FOUND
            }
        }
        if (result == UpdateSenderResult.UPDATED) {
            invalidateSenderCache()
        }
        result
    }

    suspend fun deleteSender(id: Long): SenderRuleEntity? = withContext(ioDispatcher) {
        ensureMigrated()
        var removed: SenderRuleEntity? = null
        database.runInTransaction {
            val existing = senderRuleDao.getById(id)
            if (existing != null && senderRuleDao.deleteById(id) > 0) {
                removed = existing
            }
        }
        if (removed != null) {
            invalidateSenderCache()
        }
        removed
    }

    suspend fun exportSendersJson(): String = withContext(ioDispatcher) {
        ensureMigrated()
        val allowRules = senderRuleDao.getAllByType(SenderListType.ALLOW)
        val blockRules = senderRuleDao.getAllByType(SenderListType.BLOCK)
        SenderBackupCodec.encodeJson(allowRules, blockRules)
    }

    suspend fun exportSendersTxt(listType: SenderListType): String = withContext(ioDispatcher) {
        ensureMigrated()
        SenderBackupCodec.encodeTxt(senderRuleDao.getAllByType(listType))
    }

    suspend fun importSenders(
        content: String,
        listType: SenderListType,
    ): SenderImportResult = withContext(ioDispatcher) {
        ensureMigrated()
        if (!SenderBackupCodec.isJsonContent(content)) {
            val lines = LINE_BREAK_REGEX.split(content)
            val txtResult = insertRawSenders(listType, lines)
            if (txtResult.added > 0) {
                invalidateSenderCache()
            }
            return@withContext txtResult
        }

        val backup = SenderBackupCodec.decodeJson(content)
            ?: return@withContext SenderImportResult(
                added = 0,
                duplicates = 0,
                invalid = 0,
                formatError = true,
            )

        val result = importBackupPayload(backup)
        if (result.added > 0) {
            invalidateSenderCache()
        }
        result
    }

    private fun clearLogAsync() {
        backgroundScope.launch {
            runCatching {
                clearLog()
            }.onFailure { error ->
                Log.w(TAG, "Failed to clear Room filter log asynchronously", error)
            }
        }
    }

    private fun getSenderCache(): SenderCache {
        ensureMigrated()
        senderCache?.let { return it }
        return synchronized(cacheLock) {
            senderCache ?: SenderCache(
                allowSet = senderRuleDao.getKeysByType(SenderListType.ALLOW).toSet(),
                blockSet = senderRuleDao.getKeysByType(SenderListType.BLOCK).toSet(),
            ).also { senderCache = it }
        }
    }

    private fun invalidateSenderCache() {
        synchronized(cacheLock) {
            senderCache = null
        }
    }

    private fun insertLogEntry(
        senderRaw: String?,
        decision: SmsDeliveryPolicy.Delivery,
        reason: SmsDeliveryPolicy.Reason?,
        body: String?,
        subject: String?,
        receivedAt: Long,
        subscriptionId: Int,
    ): Boolean {
        ensureMigrated()
        val safeSender = senderRaw.orEmpty()
        val entity = FilterLogEntity(
            entryUuid = UUID.randomUUID().toString(),
            senderDisplay = PhoneNormalizer.maskSender(safeSender, defaultRegion),
            senderRaw = safeSender,
            decision = decision.name,
            reason = reason?.name.orEmpty(),
            body = body,
            subject = subject.orEmpty(),
            receivedAt = receivedAt,
            subscriptionId = subscriptionId,
        )
        return runCatching {
            filterLogDao.insertAndTrim(entity, maxLogEntries)
            incrementBlockedCount()
            true
        }.onFailure { error ->
            Log.w(TAG, "Failed to record filter log entry for decision ${decision.name}", error)
        }.getOrDefault(false)
    }

    private fun incrementBlockedCount() {
        synchronized(countLock) {
            val nextCount = prefs.getInt(KEY_BLOCKED_COUNT, 0).coerceAtLeast(0) + 1
            prefs.edit().putInt(KEY_BLOCKED_COUNT, nextCount).apply()
            blockedCountFlow.value = nextCount
        }
    }

    private fun restoreEntryLocked(entryUuid: String): Boolean {
        val entry = filterLogDao.getByUuid(entryUuid) ?: return false
        if (entry.isRestored || (entry.restoredSmsId != null && entry.restoredSmsId > 0L)) {
            return true
        }
        val body = entry.body
        val address = entry.senderRaw
        if (body == null || address.isBlank()) return false

        val finalSmsId = resolveOrInsertRestoredSms(entry, address, body)
        if (finalSmsId == null || finalSmsId <= 0L) return false

        filterLogDao.markRestored(entryUuid, finalSmsId)
        return true
    }

    private fun resolveOrInsertRestoredSms(
        entry: FilterLogEntity,
        address: String,
        body: String,
    ): Long? {
        val recoveredId = prepareOrRecoverRestore(entry, address, body) ?: return null
        return if (recoveredId > 0L) {
            inboxRestorer.syncExistingInboxSms(
                smsId = recoveredId,
                address = address,
                body = body,
                receivedAt = entry.receivedAt,
                subscriptionId = entry.subscriptionId,
            )
            recoveredId
        } else {
            inboxRestorer.insertUnreadAndSyncInbox(
                address = address,
                body = body,
                subject = entry.subject,
                receivedAt = entry.receivedAt,
                subscriptionId = entry.subscriptionId,
            )
        }
    }

    /**
     * Returns an existing recovered SMS `_id` (> 0) if a previous restore succeeded before Room was
     * updated, `0L` if we should proceed with inserting a new SMS, or `null` if the SMS provider is
     * unavailable.
     */
    private fun prepareOrRecoverRestore(
        entry: FilterLogEntity,
        address: String,
        body: String,
    ): Long? {
        val pendingAfterId = entry.restoreAfterSmsId
        if (pendingAfterId != null) {
            val restoredIds = filterLogDao.getAllRestoredSmsIds().toSet()
            return inboxRestorer.findExistingInboxSms(
                address = address,
                body = body,
                receivedAt = entry.receivedAt,
                afterSmsId = pendingAfterId,
                excludedIds = restoredIds,
            )
        }
        val previousId = inboxRestorer.findExistingInboxSms(
            address = address,
            body = body,
            receivedAt = entry.receivedAt,
            afterSmsId = 0L,
            excludedIds = emptySet(),
        ) ?: return null
        filterLogDao.setRestoreAfterSmsId(entry.entryUuid, previousId)
        return 0L
    }

    private fun matchesLogFilter(entry: FilterLogEntity, filter: LogFilter): Boolean {
        return when (filter) {
            LogFilter.ALL -> true
            LogFilter.INTERCEPTED -> entry.body != null && !entry.isRestored
            LogFilter.SILENCED -> entry.decision == SmsDeliveryPolicy.Delivery.STORE_WITHOUT_ALERT.name
            LogFilter.DISCARDED -> entry.decision == SmsDeliveryPolicy.Delivery.DISCARD.name
            LogFilter.RESTORED -> entry.isRestored
        }
    }

    private fun insertRawSenders(
        listType: SenderListType,
        lines: List<String>,
    ): SenderImportResult {
        var added = 0
        var duplicates = 0
        var invalid = 0
        val now = clock.millis()

        database.runInTransaction {
            lines.forEachIndexed { index, line ->
                if (line.isBlank()) return@forEachIndexed
                val normalized = PhoneNormalizer.normalize(line, defaultRegion)
                if (normalized.key.isEmpty()) {
                    invalid++
                    return@forEachIndexed
                }
                val rowId = senderRuleDao.insertIgnore(
                    SenderRuleEntity(
                        listType = listType,
                        normalizedKey = normalized.key,
                        displayLabel = normalized.displayLabel,
                        kind = normalized.kind,
                        createdAt = now + index,
                    ),
                )
                if (rowId > 0L) added++ else duplicates++
            }
        }
        return SenderImportResult(added = added, duplicates = duplicates, invalid = invalid)
    }

    private fun importBackupPayload(backup: SenderListsBackup): SenderImportResult {
        var added = 0
        var duplicates = 0
        var invalid = 0
        var sequence = 0L
        val now = clock.millis()

        fun insertEntries(targetList: SenderListType, entries: List<SenderBackupEntry>) {
            entries.forEach { entry ->
                val source = entry.key.ifBlank { entry.label }
                val normalized = PhoneNormalizer.normalize(source, defaultRegion)
                if (normalized.key.isEmpty()) {
                    invalid++
                } else {
                    val label = entry.label.trim().ifEmpty { normalized.displayLabel }
                    val rowId = senderRuleDao.insertIgnore(
                        SenderRuleEntity(
                            listType = targetList,
                            normalizedKey = normalized.key,
                            displayLabel = label,
                            kind = normalized.kind,
                            createdAt = now + sequence++,
                        ),
                    )
                    if (rowId > 0L) added++ else duplicates++
                }
            }
        }

        database.runInTransaction {
            insertEntries(SenderListType.ALLOW, backup.allow)
            insertEntries(SenderListType.BLOCK, backup.block)
        }
        return SenderImportResult(added = added, duplicates = duplicates, invalid = invalid)
    }

    private data class SenderCache(
        val allowSet: Set<String>,
        val blockSet: Set<String>,
    )

    companion object {
        const val DEFAULT_MAX_LOG_ENTRIES: Int = 500
        const val MIN_LOG_ENTRIES: Int = 100
        const val DEFAULT_SUBSCRIPTION_ID: Int = -1
        const val KEY_BLOCKED_COUNT: String = "blocked_count"
        const val KEY_BLOCKED_LOG: String = "blocked_log_json"
        const val KEY_ENTRY_ID: String = "entry_id"
        const val KEY_ENTRY_ADDRESS: String = "address"
        const val KEY_RESTORED_SMS_ID: String = "restored_sms_id"
        const val KEY_THEME_MODE: String = "theme_mode"
        const val KEY_MASK_SENDERS_IN_LOG: String = "mask_senders_in_log"
        const val KEY_MIGRATED_TO_ROOM_V1: String = "migrated_to_room_v1"
        const val THEME_MODE_SYSTEM: String = "system"
        const val THEME_MODE_LIGHT: String = "light"
        const val THEME_MODE_DARK: String = "dark"

        private const val TAG = "AntiBomber"
        private val LINE_BREAK_REGEX = Regex("\\R")

        @Volatile
        private var instance: AntiBomberRepository? = null

        @JvmStatic
        fun getInstance(context: Context): AntiBomberRepository {
            return instance ?: synchronized(this) {
                instance ?: buildDefaultInstance(context).also { instance = it }
            }
        }

        @JvmStatic
        fun clearLogAsyncIfInitialized() {
            instance?.clearLogAsync()
        }

        private fun buildDefaultInstance(context: Context): AntiBomberRepository {
            val appContext = context.applicationContext ?: context
            return AntiBomberRepository(
                context = appContext,
                database = AntiBomberDatabase.getInstance(appContext),
                prefs = appContext.getSharedPreferences(FilterLog.PREFS_NAME, Context.MODE_PRIVATE),
                inboxRestorer = AndroidSmsInboxRestorer(appContext),
            )
        }

        private fun lookupContactStatus(context: Context, address: String): ContactStatus {
            if (address.isBlank()) return ContactStatus.NOT_FOUND
            if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                return ContactStatus.UNAVAILABLE
            }
            val uri = PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(address).build()
            return runCatching {
                context.contentResolver.query(uri, arrayOf(PhoneLookup._ID), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) ContactStatus.ALLOWED else ContactStatus.NOT_FOUND
                } ?: ContactStatus.UNAVAILABLE
            }.onFailure { error ->
                Log.w(TAG, "Failed to query contacts for incoming sender", error)
            }.getOrDefault(ContactStatus.UNAVAILABLE)
        }
    }
}
