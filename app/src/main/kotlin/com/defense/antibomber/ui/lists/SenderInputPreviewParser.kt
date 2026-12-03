package com.defense.antibomber.ui.lists

import com.defense.antibomber.domain.PhoneNormalizer
import com.defense.antibomber.domain.SenderKind

object SenderInputPreviewParser {
    const val DEFAULT_MAX_PREVIEW_ITEMS: Int = 5

    private val LINE_BREAK_REGEX = Regex("\\R")

    fun parse(
        rawInput: String,
        defaultRegion: String = PhoneNormalizer.DEFAULT_REGION,
        maxPreviewItems: Int = DEFAULT_MAX_PREVIEW_ITEMS,
    ): SenderInputPreview {
        val limit = maxPreviewItems.coerceAtLeast(0)
        val seenKeys = LinkedHashSet<String>()
        val items = ArrayList<SenderPreviewItem>(limit)
        var totalValidCount = 0
        var duplicateInInputCount = 0
        var invalidCount = 0

        for (line in LINE_BREAK_REGEX.split(rawInput)) {
            if (line.isBlank()) continue
            val normalized = PhoneNormalizer.normalize(line, defaultRegion)
            when {
                normalized.key.isEmpty() -> invalidCount++
                !seenKeys.add(normalized.key) -> duplicateInInputCount++
                else -> {
                    totalValidCount++
                    if (items.size < limit) {
                        items.add(
                            SenderPreviewItem(
                                rawDisplay = normalized.displayLabel,
                                normalizedKey = normalized.key,
                                kind = normalized.kind,
                                isTransformed = normalized.kind == SenderKind.PHONE &&
                                    normalized.key != normalized.displayLabel,
                            ),
                        )
                    }
                }
            }
        }

        val overflowCount = (totalValidCount - items.size).coerceAtLeast(0)
        return SenderInputPreview(
            items = items,
            totalValidCount = totalValidCount,
            duplicateInInputCount = duplicateInInputCount,
            invalidCount = invalidCount,
            overflowCount = overflowCount,
        )
    }
}
