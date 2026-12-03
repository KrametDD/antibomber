package com.defense.antibomber.data

interface SmsInboxRestorer {
    /**
     * Searches the Telephony inbox for a matching SMS with `_id > afterSmsId`, ignoring [excludedIds].
     * Returns the matching SMS `_id` (> 0), `0L` if none exists, or `null` when the provider is
     * unavailable or the address/thread cannot be resolved.
     */
    fun findExistingInboxSms(
        address: String,
        body: String,
        receivedAt: Long,
        afterSmsId: Long = 0L,
        excludedIds: Set<Long> = emptySet(),
    ): Long?

    /**
     * Inserts the SMS into Telephony inbox as unread (`read = 0`), synchronizes Fossify caches
     * (`conversationsDB`, `messagesDB`, archive status) and posts UI refresh events.
     * Returns the inserted SMS `_id` (> 0), or `null` on failure.
     */
    fun insertUnreadAndSyncInbox(
        address: String,
        body: String,
        subject: String,
        receivedAt: Long,
        subscriptionId: Int,
    ): Long?

    /**
     * Synchronizes Fossify caches and posts UI refresh events for an already-inserted SMS recovered
     * after a crash.
     */
    fun syncExistingInboxSms(
        smsId: Long,
        address: String,
        body: String,
        receivedAt: Long,
        subscriptionId: Int,
    ) {
        // Default no-op for unit test fakes without Fossify Room caches.
    }
}
