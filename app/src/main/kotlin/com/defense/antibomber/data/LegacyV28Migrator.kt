package com.defense.antibomber.data

import android.content.SharedPreferences
import android.util.Log
import com.defense.antibomber.FilterLog
import com.defense.antibomber.SmsDeliveryPolicy
import com.defense.antibomber.domain.PhoneNormalizer
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Clock
import java.util.UUID

internal class LegacyV28Migrator(
    private val database: AntiBomberDatabase,
    private val prefs: SharedPreferences,
    private val defaultRegion: String,
    private val clock: Clock,
) {
    private val senderRuleDao: SenderRuleDao = database.senderRuleDao()
    private val filterLogDao: FilterLogDao = database.filterLogDao()

    fun migrate(): Boolean {
        val migrationTime = clock.millis()
        val allowRaw = prefs.getString(FilterLog.KEY_ALLOW_LIST, null)
        val blockRaw = prefs.getString(FilterLog.KEY_BLOCK_LIST, null)
        val logRaw = prefs.getString(AntiBomberRepository.KEY_BLOCKED_LOG, null)

        val allowRules = parseSenderList(SenderListType.ALLOW, allowRaw, migrationTime)
        val blockRules = parseSenderList(SenderListType.BLOCK, blockRaw, migrationTime)
        val logEntities = parseLegacyLog(logRaw, migrationTime)

        val migrated = runCatching {
            database.runInTransaction {
                if (allowRules.isNotEmpty()) {
                    senderRuleDao.insertAllIgnore(allowRules)
                }
                if (blockRules.isNotEmpty()) {
                    senderRuleDao.insertAllIgnore(blockRules)
                }
                logEntities.forEach { entity ->
                    filterLogDao.insertIgnore(entity)
                }
            }
            true
        }.onFailure { error ->
            Log.w(TAG, "Failed to migrate v2.8 data to Room database", error)
        }.getOrDefault(false)

        if (!migrated) return false

        markMigratedAndNormalizeMode()
        return true
    }

    private fun parseSenderList(
        listType: SenderListType,
        rawList: String?,
        baseTimestamp: Long,
    ): List<SenderRuleEntity> {
        if (rawList.isNullOrBlank()) return emptyList()
        val seenKeys = LinkedHashSet<String>()
        val result = ArrayList<SenderRuleEntity>()
        val lines = LINE_BREAK_REGEX.split(rawList)
        lines.forEachIndexed { index, line ->
            if (line.isNotBlank()) {
                val normalized = PhoneNormalizer.normalize(line, defaultRegion)
                if (normalized.key.isNotEmpty() && seenKeys.add(normalized.key)) {
                    result.add(
                        SenderRuleEntity(
                            listType = listType,
                            normalizedKey = normalized.key,
                            displayLabel = normalized.displayLabel,
                            kind = normalized.kind,
                            createdAt = baseTimestamp - index,
                        ),
                    )
                }
            }
        }
        return result
    }

    private fun parseLegacyLog(rawJson: String?, baseTimestamp: Long): List<FilterLogEntity> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val array = try {
            JSONArray(rawJson)
        } catch (error: JSONException) {
            Log.w(TAG, "Failed to parse legacy blocked_log_json during v2.8 migration", error)
            return emptyList()
        }

        val entities = ArrayList<FilterLogEntity>(array.length())
        var fallbackTimestamp = baseTimestamp
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val parsed = parseLogEntry(item, index, fallbackTimestamp)
            entities.add(parsed)
            fallbackTimestamp = minOf(fallbackTimestamp, parsed.receivedAt) - 1L
        }
        return entities
    }

    private fun parseLogEntry(
        obj: JSONObject,
        index: Int,
        fallbackTimestamp: Long,
    ): FilterLogEntity {
        val rawReasonField = obj.optNonNullString(FIELD_REASON).trim()
        val body = if (obj.has(FIELD_BODY) && !obj.isNull(FIELD_BODY)) {
            obj.optString(FIELD_BODY, "")
        } else {
            null
        }
        val decision = resolveLegacyDecision(rawReasonField, body)

        val address = obj.optNonNullString(AntiBomberRepository.KEY_ENTRY_ADDRESS)
        val legacySender = obj.optNonNullString(FIELD_SENDER)
        val senderRaw = address.ifBlank { legacySender }
        val senderDisplay = if (address.isNotBlank()) {
            PhoneNormalizer.maskSender(address, defaultRegion).ifBlank { legacySender }
        } else {
            legacySender
        }

        val rawReceivedAt = obj.optLong(FIELD_RECEIVED_AT, 0L)
        val receivedAt = if (rawReceivedAt > 0L) rawReceivedAt else fallbackTimestamp

        val explicitUuid = obj.optNonNullString(AntiBomberRepository.KEY_ENTRY_ID).trim()
        val entryUuid = explicitUuid.ifEmpty {
            buildDeterministicUuid(
                index = index,
                sender = legacySender,
                address = address,
                reasonField = rawReasonField,
                time = obj.optNonNullString(FIELD_TIME),
                rawReceivedAt = rawReceivedAt,
                body = body,
            )
        }

        val restoredIdRaw = obj.optLong(AntiBomberRepository.KEY_RESTORED_SMS_ID, 0L)
        val isRestored = restoredIdRaw > 0L
        val restoredSmsId = restoredIdRaw.takeIf { isRestored }
        val restoreAfterSmsId = if (
            !isRestored &&
            obj.has(FIELD_RESTORE_AFTER_SMS_ID) &&
            !obj.isNull(FIELD_RESTORE_AFTER_SMS_ID)
        ) {
            obj.optLong(FIELD_RESTORE_AFTER_SMS_ID, -1L).takeIf { it >= 0L }
        } else {
            null
        }

        return FilterLogEntity(
            entryUuid = entryUuid,
            senderDisplay = senderDisplay,
            senderRaw = senderRaw,
            decision = decision,
            reason = "",
            body = body,
            subject = obj.optNonNullString(FIELD_SUBJECT),
            receivedAt = receivedAt,
            subscriptionId = obj.optInt(FIELD_SUBSCRIPTION_ID, -1),
            restoredSmsId = restoredSmsId,
            isRestored = isRestored,
            restoreAfterSmsId = restoreAfterSmsId,
        )
    }

    private fun resolveLegacyDecision(rawReasonField: String, body: String?): String {
        val validDelivery = SmsDeliveryPolicy.Delivery.entries.firstOrNull { it.name == rawReasonField }
        return when {
            validDelivery != null -> validDelivery.name
            body != null -> SmsDeliveryPolicy.Delivery.STORE_IN_HISTORY.name
            else -> SmsDeliveryPolicy.Delivery.DISCARD.name
        }
    }

    private fun buildDeterministicUuid(
        index: Int,
        sender: String,
        address: String,
        reasonField: String,
        time: String,
        rawReceivedAt: Long,
        body: String?,
    ): String {
        val fingerprint = "v28|$index|$sender|$address|$reasonField|$time|$rawReceivedAt|${body.orEmpty()}"
        return UUID.nameUUIDFromBytes(fingerprint.toByteArray(Charsets.UTF_8)).toString()
    }

    private fun markMigratedAndNormalizeMode() {
        val editor = prefs.edit().putBoolean(AntiBomberRepository.KEY_MIGRATED_TO_ROOM_V1, true)
        val storedMode = prefs.getString(FilterLog.KEY_DELIVERY_MODE, null)
        if (SmsDeliveryPolicy.isLegacyHistoryMode(storedMode)) {
            editor.putString(
                FilterLog.KEY_DELIVERY_MODE,
                SmsDeliveryPolicy.Mode.DISCARD_OUTSIDE_ALLOWLIST.name,
            )
            if (!prefs.contains(FilterLog.KEY_KEEP_INTERCEPTED)) {
                editor.putBoolean(FilterLog.KEY_KEEP_INTERCEPTED, true)
            }
        }
        editor.apply()
    }

    private fun JSONObject.optNonNullString(key: String): String {
        return if (has(key) && !isNull(key)) optString(key, "") else ""
    }

    companion object {
        private const val TAG = "AntiBomber"
        private const val FIELD_SENDER = "sender"
        private const val FIELD_REASON = "reason"
        private const val FIELD_TIME = "time"
        private const val FIELD_BODY = "body"
        private const val FIELD_SUBJECT = "subject"
        private const val FIELD_RECEIVED_AT = "received_at"
        private const val FIELD_SUBSCRIPTION_ID = "subscription_id"
        private const val FIELD_RESTORE_AFTER_SMS_ID = "restore_after_sms_id"
        private val LINE_BREAK_REGEX = Regex("\\R")
    }
}
