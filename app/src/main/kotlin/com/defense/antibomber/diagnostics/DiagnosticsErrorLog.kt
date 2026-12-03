package com.defense.antibomber.diagnostics

data class DiagnosticError(
    val timestampMs: Long,
    val tag: String,
    val exceptionClass: String,
    val sanitizedMessage: String,
)

class DiagnosticErrorBuffer(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val entries = ArrayDeque<DiagnosticError>(maxEntries.coerceAtLeast(1))

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    fun record(tag: String, throwable: Throwable) {
        val errorType = throwable.javaClass.simpleName.ifBlank { throwable.javaClass.name }
        record(tag = tag, errorType = errorType, message = throwable.message)
    }

    fun record(tag: String, errorType: String, message: String?) {
        val entry = DiagnosticError(
            timestampMs = clock(),
            tag = DiagnosticsSanitizer.sanitizeLabel(tag).ifBlank { UNKNOWN_TAG },
            exceptionClass = DiagnosticsSanitizer.sanitizeLabel(errorType).ifBlank { UNKNOWN_ERROR },
            sanitizedMessage = DiagnosticsSanitizer.sanitizeMessage(message),
        )
        synchronized(lock) {
            if (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(entry)
        }
    }

    fun snapshot(): List<DiagnosticError> = synchronized(lock) {
        entries.toList()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 50
        private const val UNKNOWN_TAG: String = "Unknown"
        private const val UNKNOWN_ERROR: String = "Error"
    }
}

object DiagnosticsErrorLog {
    const val MAX_ENTRIES: Int = DiagnosticErrorBuffer.DEFAULT_MAX_ENTRIES

    private val defaultBuffer = DiagnosticErrorBuffer(maxEntries = MAX_ENTRIES)

    @JvmStatic
    fun record(tag: String, throwable: Throwable) {
        defaultBuffer.record(tag, throwable)
    }

    @JvmStatic
    fun record(tag: String, errorType: String, message: String?) {
        defaultBuffer.record(tag, errorType, message)
    }

    @JvmStatic
    fun snapshot(): List<DiagnosticError> = defaultBuffer.snapshot()

    @JvmStatic
    fun clear() {
        defaultBuffer.clear()
    }
}
