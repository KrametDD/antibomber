package com.defense.antibomber.data

import android.util.Log
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

internal object SenderBackupCodec {
    const val BACKUP_SCHEMA_VERSION: Int = 1
    private const val TAG = "AntiBomber"
    private const val KEY_ALLOW = "allow"
    private const val KEY_BLOCK = "block"

    private val json: Json = Json {
        encodeDefaults = true
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    fun encodeJson(
        allowRules: List<SenderRuleEntity>,
        blockRules: List<SenderRuleEntity>,
    ): String {
        val payload = SenderListsBackup(
            version = BACKUP_SCHEMA_VERSION,
            allow = allowRules.map { SenderBackupEntry(key = it.normalizedKey, label = it.displayLabel) },
            block = blockRules.map { SenderBackupEntry(key = it.normalizedKey, label = it.displayLabel) },
        )
        return json.encodeToString(SenderListsBackup.serializer(), payload)
    }

    fun encodeTxt(rules: List<SenderRuleEntity>): String {
        return rules.joinToString(separator = "\n") { it.displayLabel }
    }

    fun isJsonContent(content: String): Boolean {
        return content.trimStart('\uFEFF').trimStart().startsWith("{")
    }

    fun decodeJson(content: String): SenderListsBackup? {
        val trimmed = content.trimStart('\uFEFF').trim()
        return try {
            val element = json.parseToJsonElement(trimmed)
            if (element !is JsonObject || (!element.containsKey(KEY_ALLOW) && !element.containsKey(KEY_BLOCK))) {
                Log.w(TAG, "Backup JSON is missing allow/block fields")
                return null
            }
            val parsed = json.decodeFromString(SenderListsBackup.serializer(), trimmed)
            if (parsed.version != BACKUP_SCHEMA_VERSION) {
                Log.w(TAG, "Unsupported backup JSON version: ${parsed.version}")
                return null
            }
            parsed
        } catch (error: SerializationException) {
            Log.w(TAG, "Failed to parse sender backup JSON", error)
            null
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Invalid sender backup JSON structure", error)
            null
        }
    }
}
